//! Android SurfaceControl output transport. Owns a small compute device
//! for players whose Android output is a compositor surface, not a
//! renderer-owned Vulkan device (VLC). No CPU pixel copies.
use ash::vk;
use crate::vulkan_memory::{OrdinaryMemoryTypes,local_image_budget};
use crate::vulkan_idle_pool::ByteBudget;
use crate::{ahb_vulkan::*,mediacodec_reader::{Frame,Crop,Desc,AHardwareBuffer_acquire,AHardwareBuffer_release},
    resident_vulkan::*};
use std::{ffi::c_void,ptr,panic::{catch_unwind,AssertUnwindSafe},sync::{Arc,Mutex},time::{Duration,Instant}};
type Result<T>=std::result::Result<T,String>;
type ReleaseSource=unsafe extern "C" fn(*mut c_void,i32);
const HANDLE:vk::ExternalSemaphoreHandleTypeFlags=vk::ExternalSemaphoreHandleTypeFlags::SYNC_FD;
const MEMORY:vk::ExternalMemoryHandleTypeFlags=vk::ExternalMemoryHandleTypeFlags::ANDROID_HARDWARE_BUFFER_ANDROID;
const MAX_PHASES:usize=8;
const MAX_BATCHES:usize=3;
const MAX_RECYCLED_BUFFERS:usize=8;
const OUTPUT_BUDGET_CAP:u64=512*1024*1024;

// Charge a physical AHB once while a library-owned import, callback lease
// or optional recycled reference retains it. No device in this token.
struct OutputCharge{budget:Arc<Mutex<ByteBudget>>,bytes:u64}
impl OutputCharge{
    fn new(budget:&Arc<Mutex<ByteBudget>>,bytes:u64)->Option<Arc<Self>>{
        if !budget.lock().unwrap_or_else(|e|e.into_inner()).reserve(bytes){return None;}
        Some(Arc::new(Self{budget:budget.clone(),bytes}))
    }
}
impl Drop for OutputCharge{
    fn drop(&mut self){self.budget.lock().unwrap_or_else(|e|e.into_inner()).release(self.bytes);}
}
fn output_limit(adaptive:u64,preflight_bytes:u64)->Option<u64>{
    // Preserve capacity for the existing three-batch/eight-phase limit,
    // based on measured preflight allocation size, not estimated pixels.
    Some(adaptive.max(preflight_bytes.checked_mul((MAX_BATCHES*MAX_PHASES) as u64)?))
}

// A compositor callback can outlive the stream. Its lease owns only
// an AHB reference, sync_file descriptors and a CPU accounting token,
// never a Vulkan object or a pointer to the stream.
struct RecycledBuffer{buffer:usize,producer:i32,consumer:i32,ready_proofs:u8,charge:Option<Arc<OutputCharge>>}
impl Drop for RecycledBuffer{
    fn drop(&mut self){unsafe{
        if self.producer>=0{libc::close(self.producer);}
        if self.consumer>=0{libc::close(self.consumer);}
        if self.buffer!=0{AHardwareBuffer_release(self.buffer as *mut c_void);}
    }}
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
enum FenceState{Pending,Ready,Failed}
impl FenceState{
    fn both(self,other:Self)->Self{
        match (self,other){
            (Self::Failed,_)|(_,Self::Failed)=>Self::Failed,
            (Self::Ready,Self::Ready)=>Self::Ready,
            _=>Self::Pending,
        }
    }
}
// Linux sync_file UAPI (linux/sync_file.h): a completed error fence
// can also be readable. Require an actual successful sync_file status.
#[repr(C)]
struct SyncFileInfo{name:[u8;32],status:i32,flags:u32,num_fences:u32,pad:u32,sync_fence_info:u64}
fn fence_state(fd:i32)->FenceState{
    if fd<0{return if fd== -1{FenceState::Ready}else{FenceState::Failed};}
    let mut p=libc::pollfd{fd,events:libc::POLLIN,revents:0};
    let polled=unsafe{libc::poll(&mut p,1,0)};
    // A syscall interruption does not establish completion or fence error.
    if polled<=0{return FenceState::Pending;}
    // An error, invalid descriptor or hangup is never a successful fence.
    if p.revents!=libc::POLLIN{return FenceState::Failed;}
    let mut info=SyncFileInfo{name:[0;32],status:0,flags:0,num_fences:0,pad:0,sync_fence_info:0};
    // _IOWR('>', 4, struct sync_file_info), fixed 56-byte UAPI.
    const REQUEST:u32=(3<<30)|(56<<16)|((b'>' as u32)<<8)|4;
    if unsafe{libc::ioctl(fd,REQUEST as _,&mut info)}!=0{
        // A readable non-sync_file or failed query cannot safely be reused.
        // Discard the optional cache reference; do not claim GPU completion.
        return FenceState::Failed;
    }
    match info.status{1=>FenceState::Ready,0=>FenceState::Pending,_=>FenceState::Failed}
}
#[cfg(test)]
fn fence_ready(fd:i32)->bool{fence_state(fd)==FenceState::Ready}
impl RecycledBuffer{
    fn state_with(&mut self,state:impl Fn(i32)->FenceState)->FenceState{
        if self.consumer<0{return FenceState::Failed;}
        // Successful sync_file completion is immutable for this owned FD.
        // Never memoize a pending/error result. Keep both descriptors owned
        // until removal; no FD number can be recycled while proofs exist.
        fn checked(proofs:&mut u8,bit:u8,fd:i32,state:&impl Fn(i32)->FenceState)->FenceState{
            if *proofs&bit!=0{return FenceState::Ready;}
            let result=state(fd);
            if result==FenceState::Ready{*proofs|=bit;}
            result
        }
        let producer=checked(&mut self.ready_proofs,1,self.producer,&state);
        let consumer=checked(&mut self.ready_proofs,2,self.consumer,&state);
        producer.both(consumer)
    }
    fn take(mut self)->(*mut c_void,Option<Arc<OutputCharge>>){
        (std::mem::take(&mut self.buffer) as *mut c_void,self.charge.take())
    }
}
// A batch can request at most eight returned buffers. Keep the temporary
// ownership list on the stack, including rollback on allocation failure.
struct RecycledSelection{
    entries:[Option<RecycledBuffer>;MAX_RECYCLED_BUFFERS],
    len:usize,
}
impl RecycledSelection{
    fn new()->Self{Self{entries:std::array::from_fn(|_|None),len:0}}
    fn len(&self)->usize{self.len}
    #[cfg(test)]
    fn is_empty(&self)->bool{self.len==0}
    fn push(&mut self,buffer:RecycledBuffer){
        assert!(self.len<MAX_RECYCLED_BUFFERS);
        self.entries[self.len]=Some(buffer);
        self.len+=1;
    }
    fn pop(&mut self)->Option<RecycledBuffer>{
        if self.len==0{return None;}
        self.len-=1;
        self.entries[self.len].take()
    }
}
#[derive(Default)]
struct OutputPool{closed:bool,buffers:Vec<RecycledBuffer>,byte_target:u64}
impl OutputPool{
    fn cache_returned(&mut self,buffer:RecycledBuffer){
        if self.closed||self.buffers.len()>=MAX_RECYCLED_BUFFERS{return;}
        // This is a soft pressure target for optional references, not an
        // admission limit for active compositor outputs. A late release
        // callback must not cause VLC's permanent SVP fallback.
        let Some(charge)=buffer.charge.as_ref()else{return;};
        let used=charge.budget.lock().unwrap_or_else(|e|e.into_inner()).used();
        if used<=self.byte_target{self.buffers.push(buffer);}
    }
    fn take_ready(&mut self,needed:usize,busy:impl Fn(&RecycledBuffer)->bool,
        state:impl Fn(&mut RecycledBuffer)->FenceState)->RecycledSelection{
        let mut ready=RecycledSelection::new();
        let needed=needed.min(MAX_RECYCLED_BUFFERS);
        if self.closed{return ready;}
        let mut i=0;
        // Continue pruning failed entries even after satisfying this batch.
        // Otherwise a steady one-output workload can leave errors behind
        // the first ready entry and permanently lose most of its cache.
        while i<self.buffers.len(){
            match state(&mut self.buffers[i]){
                // Only discard the optional cache ref and descriptors.
                // The batch/compositor retain their independent references.
                FenceState::Failed=>drop(self.buffers.swap_remove(i)),
                FenceState::Ready if ready.len()<needed&&!busy(&self.buffers[i])=>
                    ready.push(self.buffers.swap_remove(i)),
                _=>i+=1,
            }
        }
        ready
    }
}
pub struct OutputLease{pool:Arc<Mutex<OutputPool>>,buffer:RecycledBuffer}

#[link(name="android")]
unsafe extern "C"{
    fn AHardwareBuffer_allocate(desc:*const Desc,out:*mut *mut c_void)->i32;
}
fn err(e:vk::Result)->String{format!("Vulkan result {}",e.as_raw())}
fn range()->vk::ImageSubresourceRange{
    vk::ImageSubresourceRange::default().aspect_mask(vk::ImageAspectFlags::COLOR).level_count(1).layer_count(1)
}
// Exactly two immutable query tuples per device generation. Only cache
// successful IMPORTABLE answers; a failed/unsupported query is retried.
// AHB-specific allocation size, native format, features and bits are NOT cached.
#[derive(Default)]
struct OutputFormatCapabilities(std::sync::atomic::AtomicU8);
impl OutputFormatCapabilities{
    fn ensure(&self,high:bool,query:impl FnOnce()->Result<()>)->Result<()>{
        use std::sync::atomic::Ordering;
        let bit=if high{2}else{1};
        if self.0.load(Ordering::Acquire)&bit!=0{return Ok(());}
        query()?;
        self.0.fetch_or(bit,Ordering::Release);
        Ok(())
    }
}
const OUTPUT_USAGE:vk::ImageUsageFlags=vk::ImageUsageFlags::from_raw(
    vk::ImageUsageFlags::STORAGE.as_raw()|vk::ImageUsageFlags::SAMPLED.as_raw()|
    vk::ImageUsageFlags::COLOR_ATTACHMENT.as_raw());
fn output_format(high:bool)->vk::Format{
    if high{vk::Format::R16G16B16A16_SFLOAT}else{vk::Format::R8G8B8A8_UNORM}
}
struct DeviceOwner{
    _entry:ash::Entry,instance:ash::Instance,device:Option<ash::Device>,
    physical:vk::PhysicalDevice,queue:vk::Queue,family:u32,
    memory:OrdinaryMemoryTypes,
    ahb:Option<ash::android::external_memory_android_hardware_buffer::Device>,
    semaphore_fd:Option<ash::khr::external_semaphore_fd::Device>,
    output_caps:OutputFormatCapabilities,
    lost:std::sync::atomic::AtomicBool,
    output_budget:Arc<Mutex<ByteBudget>>,adaptive_output_limit:u64,
}
impl Drop for DeviceOwner{
    fn drop(&mut self){unsafe{
        if let Some(d)=self.device.take(){d.destroy_device(None);}
        self.instance.destroy_instance(None);
    }}
}
impl DeviceOwner{
    fn d(&self)->&ash::Device{self.device.as_ref().unwrap()}
    fn device_lost(&self)->bool{self.lost.load(std::sync::atomic::Ordering::Acquire)}
    fn mark_device_lost(&self){self.lost.store(true,std::sync::atomic::Ordering::Release);}
    fn vk_error(&self,e:vk::Result)->String{
        if e==vk::Result::ERROR_DEVICE_LOST{self.mark_device_lost();}
        err(e)
    }
    fn ahb(&self)->&ash::android::external_memory_android_hardware_buffer::Device{self.ahb.as_ref().unwrap()}
    fn semaphore_fd(&self)->&ash::khr::external_semaphore_fd::Device{self.semaphore_fd.as_ref().unwrap()}
    fn ensure_output_format(&self,high:bool)->Result<()>{
        if self.device_lost(){return Err("compositor device generation lost".into());}
        self.output_caps.ensure(high,||{
            let mut ext_in=vk::PhysicalDeviceExternalImageFormatInfo::default().handle_type(MEMORY);
            let info=vk::PhysicalDeviceImageFormatInfo2::default().format(output_format(high))
                .ty(vk::ImageType::TYPE_2D).tiling(vk::ImageTiling::OPTIMAL)
                .usage(OUTPUT_USAGE).push_next(&mut ext_in);
            let mut external=vk::ExternalImageFormatProperties::default();
            let mut format_props=vk::ImageFormatProperties2::default().push_next(&mut external);
            unsafe{self.instance.get_physical_device_image_format_properties2(self.physical,&info,&mut format_props)}.map_err(|e|self.vk_error(e))?;
            if !external.external_memory_properties.external_memory_features.contains(vk::ExternalMemoryFeatureFlags::IMPORTABLE){
                return Err("compositor AHB external format cannot be imported".into());
            }
            Ok(())
        })
    }
    fn new()->Result<Arc<Self>>{
        let entry=unsafe{ash::Entry::load()}.map_err(|e|e.to_string())?;
        let app=vk::ApplicationInfo::default().api_version(vk::API_VERSION_1_1);
        let instance=unsafe{entry.create_instance(&vk::InstanceCreateInfo::default().application_info(&app),None)}.map_err(err)?;
        let mut owner=Self{_entry:entry,instance,device:None,physical:vk::PhysicalDevice::null(),queue:vk::Queue::null(),family:0,memory:OrdinaryMemoryTypes::new(&vk::PhysicalDeviceMemoryProperties::default()),
            ahb:None,semaphore_fd:None,output_caps:OutputFormatCapabilities::default(),
            lost:std::sync::atomic::AtomicBool::new(false),
            output_budget:Arc::new(Mutex::new(ByteBudget::new(u64::MAX))),adaptive_output_limit:0};
        let names=[c"VK_ANDROID_external_memory_android_hardware_buffer",c"VK_EXT_queue_family_foreign",c"VK_KHR_external_semaphore_fd"];
        let (p,family)=unsafe{owner.instance.enumerate_physical_devices()}.map_err(err)?.into_iter().find_map(|p|unsafe{
            let props=owner.instance.get_physical_device_properties(p);
            if props.api_version<vk::API_VERSION_1_1 || props.device_type==vk::PhysicalDeviceType::CPU{return None;}
            let ext=owner.instance.enumerate_device_extension_properties(p).ok()?;
            if !names.iter().all(|n|ext.iter().any(|e|std::ffi::CStr::from_ptr(e.extension_name.as_ptr())==*n)){return None;}
            let mut y=vk::PhysicalDeviceSamplerYcbcrConversionFeatures::default();
            let mut f=vk::PhysicalDeviceFeatures2::default().push_next(&mut y);
            owner.instance.get_physical_device_features2(p,&mut f);
            if y.sampler_ycbcr_conversion==0{return None;}
            owner.instance.get_physical_device_queue_family_properties(p).iter().position(|q|
                q.queue_count>0&&q.queue_flags.contains(vk::QueueFlags::COMPUTE)).map(|i|(p,i as u32))
        }).ok_or("no compatible Android compute device")?;
        let pointers=names.map(|n|n.as_ptr());
        let priority=[1.0];
        let queues=[vk::DeviceQueueCreateInfo::default().queue_family_index(family).queue_priorities(&priority)];
        let mut y=vk::PhysicalDeviceSamplerYcbcrConversionFeatures::default().sampler_ycbcr_conversion(true);
        let device=unsafe{owner.instance.create_device(p,&vk::DeviceCreateInfo::default().queue_create_infos(&queues)
            .enabled_extension_names(&pointers).push_next(&mut y),None)}.map_err(err)?;
        owner.queue=unsafe{device.get_device_queue(family,0)};
        owner.physical=p;owner.family=family;owner.device=Some(device);
        // Extension dispatch tables contain device-specific function pointers.
        // Load once per owner, never across a device generation.
        owner.ahb=Some(ash::android::external_memory_android_hardware_buffer::Device::new(&owner.instance,owner.d()));
        owner.semaphore_fd=Some(ash::khr::external_semaphore_fd::Device::new(&owner.instance,owner.d()));
        // Memory types are immutable for this physical-device generation.
        let properties=unsafe{owner.instance.get_physical_device_memory_properties(p)};
        owner.memory=OrdinaryMemoryTypes::new(&properties);
        owner.adaptive_output_limit=local_image_budget(&properties,8,OUTPUT_BUDGET_CAP);
        Ok(Arc::new(owner))
    }
}
struct DisplayImage{
    owner:Arc<DeviceOwner>,buffer:*mut c_void,image:vk::Image,view:vk::ImageView,
    memory:vk::DeviceMemory,signal:vk::Semaphore,signal_exported:bool,leased:bool,
    charge:Option<Arc<OutputCharge>>,
}
impl Drop for DisplayImage{
    fn drop(&mut self){unsafe{
        let d=self.owner.d();
        d.destroy_semaphore(self.signal,None);
        d.destroy_image_view(self.view,None);d.destroy_image(self.image,None);d.free_memory(self.memory,None);
        if !self.buffer.is_null(){AHardwareBuffer_release(self.buffer);}
    }}
}
impl DisplayImage{
    fn new(owner:Arc<DeviceOwner>,width:u32,height:u32,recycled:Option<RecycledBuffer>,high:bool,signal:vk::Semaphore)->Result<Self>{
        let format=output_format(high);
        let (buffer,charge)=recycled.map_or((ptr::null_mut(),None),RecycledBuffer::take);
        let mut s=Self{owner,buffer,image:vk::Image::null(),view:vk::ImageView::null(),
            memory:vk::DeviceMemory::null(),signal,signal_exported:false,leased:false,charge};
        if s.owner.device_lost(){return Err("compositor device generation lost".into());}
        // GPU_SAMPLED_IMAGE | GPU_COLOR_OUTPUT | COMPOSER_OVERLAY.
        // Never request CPU-readable/writable allocations.
        let desc=Desc{width,height,layers:1,format:if high{0x16}else{1},usage:(1<<8)|(1<<9)|(1<<11),..Default::default()};
        if s.buffer.is_null() && (unsafe{AHardwareBuffer_allocate(&desc,&mut s.buffer)}!=0||s.buffer.is_null()){return Err("compositor AHB allocation unsupported".into());}
        let d=s.owner.d();
        let ahb=s.owner.ahb();
        let mut fmt=vk::AndroidHardwareBufferFormatPropertiesANDROID::default();
        let mut props=vk::AndroidHardwareBufferPropertiesANDROID::default().push_next(&mut fmt);
        unsafe{ahb.get_android_hardware_buffer_properties(s.buffer.cast_const(),&mut props)}.map_err(|e|s.owner.vk_error(e))?;
        let (size,bits)=(props.allocation_size,props.memory_type_bits);
        if size==0 || fmt.format!=format ||
            !fmt.format_features.contains(vk::FormatFeatureFlags::STORAGE_IMAGE){
            return Err("compositor AHB is not a storage image".into());
        }
        // AHB allocationSize is authoritative. Count the library-owned
        // reference before Vulkan import, but do not deny an active output
        // merely because independent compositor callbacks are delayed.
        if let Some(charge)=s.charge.as_ref(){
            if charge.bytes!=size || !Arc::ptr_eq(&charge.budget,&s.owner.output_budget){
                return Err("compositor recycled allocation contract changed".into());
            }
        }else{
            s.charge=Some(OutputCharge::new(&s.owner.output_budget,size)
                .ok_or("compositor output byte accounting overflow")?);
        }
        let mut ext=vk::ExternalMemoryImageCreateInfo::default().handle_types(MEMORY);
        s.owner.ensure_output_format(high)?;
        unsafe{
            s.image=d.create_image(&vk::ImageCreateInfo::default().push_next(&mut ext)
                .image_type(vk::ImageType::TYPE_2D).format(format)
                .extent(vk::Extent3D{width,height,depth:1}).mip_levels(1).array_layers(1)
                .samples(vk::SampleCountFlags::TYPE_1).tiling(vk::ImageTiling::OPTIMAL)
                .usage(OUTPUT_USAGE).sharing_mode(vk::SharingMode::EXCLUSIVE).initial_layout(vk::ImageLayout::UNDEFINED),None).map_err(|e|s.owner.vk_error(e))?;
            let index=s.owner.memory.prefer_device_local(bits)
                .ok_or("no compositor AHB memory type")?;
            let mut dedicated=vk::MemoryDedicatedAllocateInfo::default().image(s.image);
            let mut import=vk::ImportAndroidHardwareBufferInfoANDROID::default().buffer(s.buffer);
            s.memory=d.allocate_memory(&vk::MemoryAllocateInfo::default().allocation_size(size).memory_type_index(index)
                .push_next(&mut dedicated).push_next(&mut import),None).map_err(|e|s.owner.vk_error(e))?;
            d.bind_image_memory(s.image,s.memory,0).map_err(|e|s.owner.vk_error(e))?;
            s.view=d.create_image_view(&vk::ImageViewCreateInfo::default().image(s.image)
                .view_type(vk::ImageViewType::TYPE_2D).format(format).subresource_range(range()),None).map_err(|e|s.owner.vk_error(e))?;
            if s.signal==vk::Semaphore::null(){
                let mut export=vk::ExportSemaphoreCreateInfo::default().handle_types(HANDLE);
                s.signal=d.create_semaphore(&vk::SemaphoreCreateInfo::default().push_next(&mut export),None).map_err(|e|s.owner.vk_error(e))?;
            }
        }
        Ok(s)
    }
    // A successful SYNC_FD export consumes the binary signal payload.
    // The semaphore still belongs to the submitted batch until its fence
    // retires; the compositor owns only the exported FD and AHB reference.
    fn export_signal(&mut self,fd:&ash::khr::external_semaphore_fd::Device)->Result<i32>{
        if self.owner.device_lost(){return Err("compositor device generation lost".into());}
        if self.signal_exported||self.signal==vk::Semaphore::null(){
            return Err("display signal already exported or missing".into());
        }
        let fence=unsafe{fd.get_semaphore_fd(&vk::SemaphoreGetFdInfoKHR::default()
            .semaphore(self.signal).handle_type(HANDLE))}.map_err(|e|self.owner.vk_error(e))?;
        if fence< -1{return Err("invalid display sync_file".into());}
        self.signal_exported=true;
        Ok(fence)
    }
}
#[repr(C)]
#[derive(Clone,Copy)]
pub struct DisplayOutput{pub buffer:*mut c_void,pub fence_fd:i32}
impl Default for DisplayOutput{fn default()->Self{Self{buffer:ptr::null_mut(),fence_fd:-1}}}
// These objects are never exposed to SurfaceControl. Only the exact
// GPU fence is needed to recycle them, unlike compositor-owned images.
struct BatchCommands{
    owner:Arc<DeviceOwner>,pool:vk::CommandPool,command:vk::CommandBuffer,fence:vk::Fence,
    // At most MAX_PHASES exported, retired binary semaphores per bundle.
    // No AHB reference, consumer fence or SurfaceControl object is cached.
    idle_signals:Vec<vk::Semaphore>,
    // Empty while idle: retain allocation capacity, not GPU images.
    spare_images:Vec<DisplayImage>,
}
impl Drop for BatchCommands{
    fn drop(&mut self){unsafe{
        self.owner.d().destroy_command_pool(self.pool,None);
        self.owner.d().destroy_fence(self.fence,None);
        for signal in self.idle_signals.drain(..){self.owner.d().destroy_semaphore(signal,None);}
    }}
}
impl BatchCommands{
    fn new(owner:Arc<DeviceOwner>)->Result<Self>{
        if owner.device_lost(){return Err("compositor device generation lost".into());}
        let mut s=Self{owner,pool:vk::CommandPool::null(),command:vk::CommandBuffer::null(),fence:vk::Fence::null(),
            idle_signals:Vec::with_capacity(MAX_PHASES),spare_images:Vec::with_capacity(MAX_PHASES)};
        let d=s.owner.d();
        unsafe{
            s.pool=d.create_command_pool(&vk::CommandPoolCreateInfo::default().queue_family_index(s.owner.family)
                .flags(vk::CommandPoolCreateFlags::TRANSIENT),None).map_err(|e|s.owner.vk_error(e))?;
            s.command=d.allocate_command_buffers(&vk::CommandBufferAllocateInfo::default().command_pool(s.pool)
                .level(vk::CommandBufferLevel::PRIMARY).command_buffer_count(1)).map_err(|e|s.owner.vk_error(e))?[0];
            s.fence=d.create_fence(&Default::default(),None).map_err(|e|s.owner.vk_error(e))?;
        }
        Ok(s)
    }
    fn take_signal(&mut self)->vk::Semaphore{
        self.idle_signals.pop().unwrap_or(vk::Semaphore::null())
    }
    // The exact batch fence must prove completion (device loss is not
    // completion). Failed or unattempted exports may retain a signaled
    // payload and must be destroyed, not signaled again.
    fn cache_exported_signals(&mut self,images:&mut[DisplayImage])->bool{
        if self.owner.device_lost(){return false;}
        match unsafe{self.owner.d().get_fence_status(self.fence)}{
            Ok(true)=>{},Ok(false)=>return false,
            Err(e)=>{self.owner.vk_error(e);return false;}
        }
        for img in images{
            if self.idle_signals.len()>=MAX_PHASES{break;}
            if img.signal_exported&&img.signal!=vk::Semaphore::null(){
                self.idle_signals.push(std::mem::replace(&mut img.signal,vk::Semaphore::null()));
                img.signal_exported=false;
            }
        }
        true
    }
    fn reset(&self)->Result<()>{
        if self.owner.device_lost(){return Err("compositor device generation lost".into());}
        let d=self.owner.d();
        unsafe{
            if !d.get_fence_status(self.fence).map_err(|e|self.owner.vk_error(e))?{return Err("compositor command bundle still active".into());}
            d.reset_command_pool(self.pool,vk::CommandPoolResetFlags::empty()).map_err(|e|self.owner.vk_error(e))?;
            d.reset_fences(&[self.fence]).map_err(|e|self.owner.vk_error(e))?;
        }
        Ok(())
    }
}
// Submission and output publication are different ownership milestones.
// In particular, a failed seal cannot undo a successful queue submission.
#[derive(Clone,Copy,PartialEq,Eq)]
enum BatchState{Recording,SubmittedUnsealed,Sealed,Published}
impl BatchState{
    fn retire_with(self,pair:*mut VulkanPair,fence:vk::Fence,
        sealed:impl FnOnce(*mut VulkanPair)->i32,
        unsealed:impl FnOnce(*mut VulkanPair,vk::Fence)->i32)->i32{
        match self{
            Self::Recording=>-1,
            Self::SubmittedUnsealed=>unsealed(pair,fence),
            Self::Sealed|Self::Published=>sealed(pair),
        }
    }
    fn can_recycle_commands(self)->bool{matches!(self,Self::Sealed|Self::Published)}
}
struct Batch{
    owner:Arc<DeviceOwner>,commands:Option<BatchCommands>,
    pair:*mut VulkanPair,images:Vec<DisplayImage>,state:BatchState,
}
impl Drop for Batch{
    fn drop(&mut self){unsafe{
        // Discard the unsubmitted command buffer before canceling its
        // pair. Submitted batches only reach Drop after retirement.
        drop(self.commands.take());
        if !self.pair.is_null()&&self.state==BatchState::Recording{
            if self.owner.device_lost(){(&*self.pair).mark_device_lost();}
            ambient_svp_vk_cancel(self.pair);
        }
    }}
}
impl Batch{
    fn record(owner:Arc<DeviceOwner>,resident:*mut VulkanResident,a:*mut Job,b:*mut Job,
        past:*mut Job,next:*mut Job,width:u32,height:u32,phases:&[f32],cached:Option<BatchCommands>,
        preflight:Option<DisplayImage>,mut recycled:RecycledSelection,high:bool)->Result<Self>{
        // The fixed submission scratch below is bounded by the existing phase ABI.
        if phases.is_empty() || phases.len()>MAX_PHASES{return Err("invalid compositor phase count".into());}
        if owner.device_lost(){return Err("compositor device generation lost".into());}
        let mut commands=if let Some(cached)=cached{cached.reset()?;cached}
            else{BatchCommands::new(owner.clone())?};
        let cmd=commands.command;let fence=commands.fence;
        let images=std::mem::take(&mut commands.spare_images);
        debug_assert!(images.is_empty()&&images.capacity()>=MAX_PHASES);
        let mut s=Self{owner,commands:Some(commands),
            pair:ptr::null_mut(),images,state:BatchState::Recording};
        // The preflight image has never been submitted or exposed to
        // any consumer. Subsequent output images remain fresh.
        if let Some(img)=preflight{s.images.push(img);}
        while s.images.len()<phases.len(){
            let signal=s.commands.as_mut().unwrap().take_signal();
            s.images.push(DisplayImage::new(s.owner.clone(),width,height,recycled.pop(),high,signal)?);
        }
        let d=s.owner.d();
        unsafe{
            d.begin_command_buffer(cmd,&vk::CommandBufferBeginInfo::default().flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT)).map_err(|e|s.owner.vk_error(e))?;
            let mut barriers=[vk::ImageMemoryBarrier::default();MAX_PHASES];
            let count=s.images.len();
            for (barrier,img) in barriers.iter_mut().zip(&s.images){
                *barrier=vk::ImageMemoryBarrier::default().image(img.image)
                    .subresource_range(range()).old_layout(vk::ImageLayout::UNDEFINED).new_layout(vk::ImageLayout::GENERAL)
                    .src_queue_family_index(vk::QUEUE_FAMILY_FOREIGN_EXT).dst_queue_family_index(s.owner.family)
                    .dst_access_mask(vk::AccessFlags::SHADER_WRITE);
            }
            d.cmd_pipeline_barrier(cmd,vk::PipelineStageFlags::TOP_OF_PIPE,vk::PipelineStageFlags::COMPUTE_SHADER,
                vk::DependencyFlags::empty(),&[],&[],&barriers[..count]);
            if !past.is_null()&&!next.is_null(){s.pair=begin_ahb_extended(resident,cmd,s.owner.queue,past,a,b,next);}
            if s.pair.is_null(){s.pair=ambient_svp_vk_begin_ahb(resident,cmd,s.owner.queue,a,b);}
            if s.pair.is_null(){return Err("resident pair rejected".into());}
            for (&phase,img) in phases.iter().zip(&s.images){
                if ambient_svp_vk_render(s.pair,phase,3,img.view)!=0{return Err("resident synthesis rejected".into());}
            }
            let mut signals=[vk::Semaphore::null();MAX_PHASES];
            for ((barrier,signal),img) in barriers.iter_mut().zip(signals.iter_mut()).zip(&s.images){
                *barrier=vk::ImageMemoryBarrier::default().image(img.image)
                    .subresource_range(range()).old_layout(vk::ImageLayout::GENERAL).new_layout(vk::ImageLayout::GENERAL)
                    .src_queue_family_index(s.owner.family).dst_queue_family_index(vk::QUEUE_FAMILY_FOREIGN_EXT)
                    .src_access_mask(vk::AccessFlags::SHADER_WRITE);
                *signal=img.signal;
            }
            d.cmd_pipeline_barrier(cmd,vk::PipelineStageFlags::COMPUTE_SHADER,vk::PipelineStageFlags::BOTTOM_OF_PIPE,
                vk::DependencyFlags::empty(),&[],&[],&barriers[..count]);
            d.end_command_buffer(cmd).map_err(|e|s.owner.vk_error(e))?;
            d.queue_submit(s.owner.queue,&[vk::SubmitInfo::default().command_buffers(&[cmd]).signal_semaphores(&signals[..count])],fence).map_err(|e|s.owner.vk_error(e))?;
            s.state=BatchState::SubmittedUnsealed;
            // The exact submit fence remains authoritative on failed seal.
            // Do not cancel or discard a submitted pair on a seal failure.
            if ambient_svp_vk_seal(s.pair,fence)==0{s.state=BatchState::Sealed;}
        }
        Ok(s)
    }
    fn outputs(&mut self,out:&mut[DisplayOutput])->Result<()>{
        if self.state!=BatchState::Sealed{return Err("compositor pair was not sealed".into());}
        if out.len()!=self.images.len(){return Err("invalid compositor output count".into());}
        let fd=self.owner.semaphore_fd();
        for (i,img) in self.images.iter_mut().enumerate(){
            match img.export_signal(fd){
                Ok(fence)=>{
                    unsafe{AHardwareBuffer_acquire(img.buffer);}
                    out[i]=DisplayOutput{buffer:img.buffer,fence_fd:fence};
                }
                _=>{
                    // No output without a valid producer fence. Earlier
                    // exported handles can be discarded without reuse.
                    for x in &mut out[..i]{discard_output(x);}
                    return Err("could not export display fence".into());
                }
            }
        }
        self.state=BatchState::Published;
        Ok(())
    }
    fn reap(&mut self)->bool{
        if self.pair.is_null(){return true;}
        let Some(commands)=self.commands.as_ref()else{return false;};
        let result=self.state.retire_with(self.pair,commands.fence,
            |pair|unsafe{ambient_svp_vk_release(pair)},
            |pair,fence|unsafe{ambient_svp_vk_release_unsealed(pair,fence)});
        if result==1{self.pair=ptr::null_mut();true}else{false}
    }
    fn take_retired_commands(&mut self)->Option<BatchCommands>{
        if !self.state.can_recycle_commands() || !self.pair.is_null(){return None;}
        let commands=self.commands.as_mut()?;
        // Pair release also accepts confirmed device loss. Cache only on
        // a genuinely signaled fence; no exported or unexported signal is
        // transferred to idle storage on a status error.
        if !commands.cache_exported_signals(&mut self.images){return None;}
        // Preserve the original retirement boundary: the pair and GPU
        // fence have retired. Drop every Vulkan/AHB image, then retain only
        // the vector's allocation. SurfaceControl still owns its own refs.
        self.images.clear();
        commands.spare_images=std::mem::take(&mut self.images);
        self.commands.take()
    }
}
fn discard_output(out:&mut DisplayOutput){
    unsafe{
        if out.fence_fd>=0{libc::close(out.fence_fd);}
        if !out.buffer.is_null(){AHardwareBuffer_release(out.buffer);}
    }
    *out=DisplayOutput::default();
}
pub struct Stream{
    owner:Arc<DeviceOwner>,importer:*mut Importer,resident:*mut VulkanResident,
    width:u32,height:u32,mode:u32,previous:*mut Job,older:*mut Job,lookahead:*mut Job,extended:bool,
    retired:Vec<*mut Job>,batches:Vec<Batch>,
    idle_commands:Vec<BatchCommands>,preflight:Option<DisplayImage>,output_pool:Arc<Mutex<OutputPool>>,
    output_bytes_hint:u64,
}
impl Stream{
    fn new(width:u32,height:u32,mode:u32,quality:Option<ResidentOptions>)->Result<Self>{
        if !matches!(mode,0|4|6){return Err("unsupported compositor mode".into());}
        let owner=DeviceOwner::new()?;
        let names=[c"VK_ANDROID_external_memory_android_hardware_buffer",c"VK_EXT_queue_family_foreign",c"VK_KHR_external_semaphore_fd"];
        let pointers=names.map(|n|n.as_ptr());
        let get=Some(owner._entry.static_fn().get_instance_proc_addr);
        let importer=unsafe{ambient_svp_ahb_importer_create(owner.instance.handle(),owner.physical,owner.d().handle(),
            get,owner.queue,owner.family,pointers.as_ptr(),pointers.len() as u32,1)};
        if importer.is_null(){return Err("Android importer rejected device".into());}
        let extended=quality.is_some_and(|q|q.algorithm==23||q.algorithm==0&&q.preset==3);
        if extended{unsafe{(&*importer).enable_extended_budget();}}
        let format=if mode==0{0}else{3};
        let resident=unsafe{if let Some(q)=quality{
            ambient_svp_vk_create_quality(owner.instance.handle(),owner.physical,owner.d().handle(),get,width,height,format,&q)
        }else{ambient_svp_vk_create_format(owner.instance.handle(),owner.physical,owner.d().handle(),get,width,height,format)}};
        if resident.is_null(){unsafe{ambient_svp_ahb_importer_destroy(importer)};return Err("resident device rejected geometry".into());}
        // Preallocate private motion fields while the decoder displays originals.
        unsafe{ambient_svp_vk_prewarm(resident,owner.family,0);}
        let first_commands=BatchCommands::new(owner.clone()).ok();
        // Preflight real compositor-format output before consuming frames.
        let mut s=Self{owner,importer,resident,width,height,mode,previous:ptr::null_mut(),older:ptr::null_mut(),
            lookahead:ptr::null_mut(),extended,retired:Vec::new(),
            batches:Vec::with_capacity(MAX_BATCHES),idle_commands:first_commands.into_iter().collect(),preflight:None,
            output_pool:Arc::new(Mutex::new(OutputPool::default())),output_bytes_hint:0};
        match DisplayImage::new(s.owner.clone(),width,height,None,mode!=0,vk::Semaphore::null()){
            Ok(img)=>{
                s.output_bytes_hint=img.charge.as_ref().unwrap().bytes;
                let Some(limit)=output_limit(s.owner.adaptive_output_limit,s.output_bytes_hint)else{
                    drop(img);s.dispose();return Err("compositor output capacity overflow".into());
                };
                // Active batch/phase admission is unchanged. The ledger
                // is checked against u64 overflow; the adaptive pressure
                // target applies only to optional returned-buffer refs.
                s.output_pool.lock().unwrap_or_else(|e|e.into_inner()).byte_target=limit;
                s.preflight=Some(img);
            },
            Err(e)=>{s.dispose();return Err(e);}
        }
        Ok(s)
    }
    // All three owners were constructed from this exact VkDevice. A
    // confirmed device loss in any one is terminal for the entire stream.
    // Other errors never establish retirement or trigger this transition.
    fn sync_device_loss(&mut self)->bool{
        let importer=unsafe{self.importer.as_ref()};
        let resident=unsafe{self.resident.as_ref()};
        if !self.owner.device_lost()&&!importer.is_some_and(|x|x.device_lost())&&
            !resident.is_some_and(|x|x.device_lost()){return false;}
        self.owner.mark_device_lost();
        if let Some(x)=importer{x.mark_device_lost();}
        if let Some(x)=resident{x.mark_device_lost();}
        // No cache callback may publish another reference after loss.
        {let mut pool=self.output_pool.lock().unwrap_or_else(|e|e.into_inner());pool.closed=true;pool.buffers.clear();}
        self.idle_commands.clear();
        drop(self.preflight.take());
        true
    }
    fn reap(&mut self){
        self.sync_device_loss();
        let mut i=0;
        while i<self.batches.len(){
            if !self.batches[i].reap(){i+=1;continue;}
            let mut batch=self.batches.swap_remove(i);
            // Pair retirement can itself discover loss. Propagate before
            // any compositor resource can enter the idle command cache.
            if !self.sync_device_loss()&&self.idle_commands.len()<MAX_BATCHES{
                if let Some(commands)=batch.take_retired_commands(){self.idle_commands.push(commands);}
                // The positive fence check may itself discover loss.
                self.sync_device_loss();
            }
        }
        self.retired.retain(|&p|unsafe{ambient_svp_ahb_release(p,vk::Fence::null())}!=1);
        // Current history/lookahead outputs remain needed for interpolation,
        // but their decoder imports need not occupy active slots/bytes.
        for job in [self.previous,self.older,self.lookahead]{
            if !job.is_null(){let _=unsafe{(&mut *job).reap_source()};}
        }
        self.sync_device_loss();
    }
    fn reset(&mut self){
        for slot in [&mut self.previous,&mut self.older,&mut self.lookahead]{
            if !slot.is_null(){self.retired.push(std::mem::replace(slot,ptr::null_mut()));}
        }
        self.reap();
    }
    fn dispose(&mut self){
        {let mut pool=self.output_pool.lock().unwrap_or_else(|e|e.into_inner());pool.closed=true;pool.buffers.clear();}
        unsafe{ambient_svp_vk_destroy(self.resident);ambient_svp_ahb_importer_destroy(self.importer);}
        self.resident=ptr::null_mut();self.importer=ptr::null_mut();
    }
    fn render(&mut self,a:*mut Job,b:*mut Job,past:*mut Job,next:*mut Job,phases:&[f32],out:&mut[DisplayOutput])->Result<()>{
        if phases.is_empty() || phases.len()>MAX_PHASES || phases.iter().any(|p|!p.is_finite()||!(0.0..=1.0).contains(p)){
            return Err("invalid compositor phases".into());
        }
        if self.sync_device_loss(){return Err("compositor device generation lost".into());}
        if self.batches.len()>=MAX_BATCHES{return Err("compositor GPU backpressure".into());}
        let recycled={
            let mut pool=self.output_pool.lock().unwrap_or_else(|e|e.into_inner());
            let needed=phases.len()-usize::from(self.preflight.is_some());
            // Check live Vulkan images only for genuinely ready entries.
            // Failed fences cannot permanently consume the bounded cache.
            // A successful consumer proof still does not retire the old VkImage.
            let ready=pool.take_ready(needed,|b|self.batches.iter().any(|batch|
                batch.images.iter().any(|img|img.buffer as usize==b.buffer)),
                |b|b.state_with(fence_state));
            let fresh=needed-ready.len();
            let wanted=self.output_bytes_hint.saturating_mul(fresh as u64);
            // Never hold the byte-ledger lock while dropping a cache token.
            // Dropping optional refs is safe even if a separate consumer
            // still owns the allocation; it does not assert fence completion.
            while wanted!=0&&!pool.buffers.is_empty(){
                let used=self.owner.output_budget.lock().unwrap_or_else(|e|e.into_inner()).used();
                if pool.byte_target.saturating_sub(used)>=wanted{break;}
                drop(pool.buffers.pop());
            }
            ready
        };
        let batch=match Batch::record(self.owner.clone(),self.resident,a,b,past,next,self.width,self.height,phases,
            self.idle_commands.pop(),self.preflight.take(),recycled,self.mode!=0){
            Ok(batch)=>batch,
            Err(e)=>{self.sync_device_loss();return Err(e);}
        };
        // Capacity is reserved at stream creation and bounded above. Record
        // ownership before FD export; a publication failure must not drop
        // the successfully submitted GPU work or its retained picture leases.
        self.batches.push(batch);
        let result=self.batches.last_mut().unwrap().outputs(out);
        if result.is_err(){self.sync_device_loss();}
        if result.is_ok(){
            crate::ANDROID_RESIDENT_OUTPUTS.fetch_add(phases.len() as u64,std::sync::atomic::Ordering::Relaxed);
        }
        result
    }
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_create(width:u32,height:u32)->*mut Stream{
    unsafe{ambient_svp_android_stream_create_format(width,height,0)}
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_create_format(width:u32,height:u32,mode:u32)->*mut Stream{
    if width<32||height<32||(width|height)&1!=0||u64::from(width)*u64::from(height)>1920*1080{return ptr::null_mut();}
    catch_unwind(AssertUnwindSafe(||Stream::new(width,height,mode,None).map_or(ptr::null_mut(),|s|Box::into_raw(Box::new(s))))).unwrap_or(ptr::null_mut())
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_create_quality(width:u32,height:u32,mode:u32,
    quality:*const ResidentOptions)->*mut Stream{
    if quality.is_null()||width<32||height<32||(width|height)&1!=0||u64::from(width)*u64::from(height)>1920*1080{return ptr::null_mut();}
    catch_unwind(AssertUnwindSafe(||Stream::new(width,height,mode,Some(unsafe{*quality}))
        .map_or(ptr::null_mut(),|s|Box::into_raw(Box::new(s))))).unwrap_or(ptr::null_mut())
}
// The preparation worker owns an empty stream until a nonblocking claim.
// No decoder picture, fence or player callback crosses the thread boundary.
// Vulkan objects are not thread-affine; after handoff all calls are serialized
// by the filter, just like the synchronous constructor. Use an owned pointer
// token because Stream contains raw native handles, not shared Rust references.
pub struct StreamPrepare(std::sync::mpsc::Receiver<usize>);

#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_prepare_start(width:u32,height:u32,mode:u32,
    quality:*const ResidentOptions,out:*mut *mut StreamPrepare)->i32{
    if out.is_null(){return -1;}
    unsafe{*out=ptr::null_mut();}
    if quality.is_null()||width<32||height<32||(width|height)&1!=0
        ||u64::from(width)*u64::from(height)>1920*1080||!matches!(mode,0|4|6){return -1;}
    let quality=unsafe{*quality};
    let Some(slot)=crate::async_prepare::Slot::acquire() else{return 0;};
    let (send,receive)=std::sync::mpsc::sync_channel(0);
    if std::thread::Builder::new().name("svp-android-prepare".into()).spawn(move||{
        let _slot=slot;
        unsafe{libc::setpriority(libc::PRIO_PROCESS,0,5);}
        let stream=unsafe{ambient_svp_android_stream_create_quality(width,height,mode,&quality)};
        if send.send(stream as usize).is_err()&&!stream.is_null(){
            // Cancellation never waits for GPU setup or destroys it on playback.
            unsafe{ambient_svp_android_stream_destroy(stream)};
        }
    }).is_err(){return -1;}
    unsafe{*out=Box::into_raw(Box::new(StreamPrepare(receive)));}
    1
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_prepare_poll(job:*mut StreamPrepare,out:*mut *mut Stream)->i32{
    if job.is_null()||out.is_null(){return -1;}
    unsafe{*out=ptr::null_mut();}
    match unsafe{&*job}.0.try_recv(){
        Ok(token) if token!=0=>{unsafe{*out=token as *mut Stream;}1},
        Err(std::sync::mpsc::TryRecvError::Empty)=>0,
        _=>-1,
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_prepare_cancel(job:*mut StreamPrepare){
    if !job.is_null(){unsafe{drop(Box::from_raw(job));}}
}

/// Extra source-picture reference transferred unconditionally via callback.
/// On failure, caller still owns its ORIGINAL picture reference for fallback.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_push(stream:*mut Stream,buffer:*mut c_void,fd:i32,
    timestamp:i64,left:u32,top:u32,width:u32,height:u32,context:*mut c_void,release:Option<ReleaseSource>,
    phases:*const f32,count:u32,out:*mut DisplayOutput)->i32{
    let Some(release)=release else{return -4;};
    if stream.is_null() || out.is_null() || count as usize>MAX_PHASES || (count!=0&&phases.is_null())
        || left.checked_add(width).is_none_or(|x|x>i32::MAX as u32)
        || top.checked_add(height).is_none_or(|x|x>i32::MAX as u32){
        unsafe{release(context,-1)};return -4;
    }
    catch_unwind(AssertUnwindSafe(||{
        let s=unsafe{&mut *stream};
        s.reap();
        if s.owner.device_lost(){
            unsafe{std::slice::from_raw_parts_mut(out,count as usize)}.fill(DisplayOutput::default());
            unsafe{release(context,-1)};return -4;
        }
        let priming=s.previous.is_null()||s.extended&&s.lookahead.is_null();
        if (width,height)!=(s.width,s.height)||priming!=(count==0){
            unsafe{release(context,-1)};return -4;
        }
        let out=unsafe{std::slice::from_raw_parts_mut(out,count as usize)};
        out.fill(DisplayOutput::default());
        let crop=Crop{left:left as i32,top:top as i32,right:(left+width) as i32,bottom:(top+height) as i32};
        let Some(frame)= (unsafe{Frame::borrowed(buffer,fd,crop,timestamp,context,release,s.mode!=0)}) else{return -4;};
        let mut frame=Box::into_raw(Box::new(frame));
        let mut next=ptr::null_mut();
        let submitted=unsafe{if s.mode==0{ambient_svp_ahb_submit(s.importer,&mut frame,1,&mut next)}
            else{submit_high_local(s.importer,&mut frame,s.mode,&mut next)}};
        if submitted!=0{
            let unconsumed=!frame.is_null();
            if unconsumed{unsafe{drop(Box::from_raw(frame))};}
            // -2 is a pre-submit admission rejection, not a broken GPU.
            // Dropping the unconsumed token returns the original acquire
            // fence exactly once. Never downgrade confirmed device loss.
            let lost=s.sync_device_loss();
            return if submitted== -2 && unconsumed && !lost{-2}else{-4};
        }
        if !unsafe{(&mut *next).ensure_external_handoff()}{
            // Original picture must not be presented; the retained token
            // will be returned safely when this conversion retires.
            s.retired.push(next);
            s.sync_device_loss();
            return -5;
        }
        if s.extended{
            if s.previous.is_null(){s.previous=next;return 0;}
            if s.lookahead.is_null(){s.lookahead=next;return 0;}
            let phases=unsafe{std::slice::from_raw_parts(phases,count as usize)};
            if s.render(s.previous,s.lookahead,s.older,next,phases,out).is_err(){s.retired.push(next);return -4;}
            if !s.older.is_null(){s.retired.push(s.older);}
            s.older=s.previous;s.previous=s.lookahead;s.lookahead=next;return 0;
        }
        if count!=0{
            let phases=unsafe{std::slice::from_raw_parts(phases,count as usize)};
            if s.render(s.previous,next,ptr::null_mut(),ptr::null_mut(),phases,out).is_err(){s.retired.push(next);return -4;}
            s.retired.push(s.previous);
        }
        s.previous=next;0
    })).unwrap_or(-4)
}
// Optional ABI: the caller holds its normal output AHB ref separately.
// Only one lease may be obtained for an exported output. The original
// producer fence is duplicated here and remains caller-owned.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_lease_output(stream:*mut Stream,buffer:*mut c_void,producer:i32)->*mut OutputLease{
    if stream.is_null()||buffer.is_null()||producer< -1{return ptr::null_mut();}
    catch_unwind(AssertUnwindSafe(||{
        let s=unsafe{&mut *stream};
        if s.sync_device_loss(){return ptr::null_mut();}
        let Some(img)=s.batches.iter_mut().filter(|b|b.state==BatchState::Published)
            .flat_map(|b|b.images.iter_mut()).find(|img|img.buffer==buffer&&!img.leased)
            else{return ptr::null_mut();};
        let Some(charge)=img.charge.clone()else{return ptr::null_mut();};
        let fd=if producer>=0{unsafe{libc::fcntl(producer,libc::F_DUPFD_CLOEXEC,0)}}else{-1};
        if producer>=0&&fd<0{return ptr::null_mut();}
        unsafe{AHardwareBuffer_acquire(buffer);}
        img.leased=true;
        Box::into_raw(Box::new(OutputLease{pool:s.output_pool.clone(),
            buffer:RecycledBuffer{buffer:buffer as usize,producer:fd,consumer:-1,ready_proofs:0,charge:Some(charge)}}))
    })).unwrap_or(ptr::null_mut())
}
// Takes the lease and the explicit previous-buffer release sync_file.
// A negative fd means unproven consumer retirement: discard, never pool.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_output_release(lease:*mut OutputLease,consumer:i32){
    if lease.is_null(){if consumer>=0{unsafe{libc::close(consumer);}}return;}
    let OutputLease{pool,mut buffer}=*unsafe{Box::from_raw(lease)};
    buffer.consumer=consumer;
    buffer.ready_proofs=0;
    if consumer<0{return;}
    let mut pool=pool.lock().unwrap_or_else(|e|e.into_inner());
    pool.cache_returned(buffer);
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_drain(stream:*mut Stream,phases:*const f32,count:u32,out:*mut DisplayOutput)->i32{
    if stream.is_null()||phases.is_null()||out.is_null()||count==0||count as usize>MAX_PHASES{return -4;}
    catch_unwind(AssertUnwindSafe(||{
        let s=unsafe{&mut *stream};s.reap();
        let out=unsafe{std::slice::from_raw_parts_mut(out,count as usize)};out.fill(DisplayOutput::default());
        if s.owner.device_lost()||s.previous.is_null()||s.extended{return -4;}
        let phases=unsafe{std::slice::from_raw_parts(phases,count as usize)};
        if s.render(s.previous,s.previous,ptr::null_mut(),ptr::null_mut(),phases,out).is_err(){return -4;}
        s.reset();0
    })).unwrap_or(-4)
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_reset(stream:*mut Stream){
    if !stream.is_null(){unsafe{(&mut *stream).reset()};}
}
/// Returns 1 when destroyed, 0 if work is still in flight. No device or
/// caller callback is released prematurely; caller must retain the library
/// and source picture callbacks on the rare stuck-driver path.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_android_stream_destroy(stream:*mut Stream)->i32{
    if stream.is_null(){return 1;}
    let s=unsafe{&mut *stream};s.reset();
    let deadline=Instant::now()+Duration::from_secs(3);
    while !s.batches.is_empty()||!s.retired.is_empty(){
        if Instant::now()>=deadline{return 0;}
        std::thread::sleep(Duration::from_millis(1));s.reap();
    }
    s.dispose();
    unsafe{drop(Box::from_raw(stream))};1
}


#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    #[ignore="requires a physical Android Vulkan device with compositor AHB extensions"]
    fn compositor_loss_propagates_between_all_same_device_owners(){
        // Inject a confirmed-loss marker only on a fresh stream with no
        // submitted work. Do not simulate completion of pending GPU work.
        for origin in 0..3{
            let mut stream=Stream::new(64,64,0,None).unwrap();
            assert!(!stream.sync_device_loss());
            assert!(stream.preflight.is_some());
            let _=stream.owner.vk_error(vk::Result::ERROR_OUT_OF_DEVICE_MEMORY);
            let _=stream.owner.vk_error(vk::Result::TIMEOUT);
            assert!(!stream.sync_device_loss(),"nonterminal errors must not mark loss");
            match origin{
                0=>{let _=stream.owner.vk_error(vk::Result::ERROR_DEVICE_LOST);},
                1=>unsafe{(&*stream.importer).mark_device_lost()},
                _=>unsafe{(&*stream.resident).mark_device_lost()},
            }
            assert!(stream.sync_device_loss());
            assert!(stream.owner.device_lost());
            assert!(unsafe{(&*stream.importer).device_lost()});
            assert!(unsafe{(&*stream.resident).device_lost()});
            assert!(stream.preflight.is_none());
            assert!(stream.output_pool.lock().unwrap().closed);
            assert!(stream.idle_commands.is_empty());
            assert!(stream.owner.ensure_output_format(false).is_err());
            assert!(BatchCommands::new(stream.owner.clone()).is_err());
            stream.reset();
            stream.dispose();
        }
    }
    #[test]
    fn recycled_selection_is_bounded_lifo_and_drops_unconsumed_fds(){
        unsafe{
            let mut selected=RecycledSelection::new();
            assert!(selected.pop().is_none());
            let mut fds=[-1;MAX_RECYCLED_BUFFERS];
            for fd in &mut fds{
                *fd=libc::eventfd(0,libc::EFD_CLOEXEC);
                assert!(*fd>=0);
                selected.push(RecycledBuffer{buffer:0,producer:-1,consumer:*fd,ready_proofs:0,charge:None});
            }
            assert_eq!(selected.len(),MAX_RECYCLED_BUFFERS);
            let last=selected.pop().unwrap();
            assert_eq!(last.consumer,fds[MAX_RECYCLED_BUFFERS-1]);
            assert_eq!(selected.len(),MAX_RECYCLED_BUFFERS-1);
            drop(selected);
            for fd in &fds[..MAX_RECYCLED_BUFFERS-1]{assert_eq!(libc::fcntl(*fd,libc::F_GETFD),-1);}
            assert!(libc::fcntl(last.consumer,libc::F_GETFD)>=0);
            drop(last);
            assert_eq!(libc::fcntl(fds[MAX_RECYCLED_BUFFERS-1],libc::F_GETFD),-1);
        }
    }
    #[test]
    fn output_format_capabilities_cache_only_positive_device_local_results(){
        use std::cell::Cell;
        let caps=OutputFormatCapabilities::default();
        let rgba=Cell::new(0);let fp16=Cell::new(0);
        for _ in 0..3{
            assert!(caps.ensure(false,||{rgba.set(rgba.get()+1);Err("query failed".into())}).is_err());
        }
        for _ in 0..10000{
            caps.ensure(false,||{rgba.set(rgba.get()+1);Ok(())}).unwrap();
            assert!(caps.ensure(true,||{fp16.set(fp16.get()+1);Err("not importable".into())}).is_err());
        }
        assert_eq!(rgba.get(),4);
        assert_eq!(fp16.get(),10000);
        for _ in 0..10000{
            caps.ensure(true,||{fp16.set(fp16.get()+1);Ok(())}).unwrap();
            caps.ensure(false,||panic!("RGBA8 cache invalidated")).unwrap();
        }
        assert_eq!(fp16.get(),10001);
        let replacement=OutputFormatCapabilities::default();
        assert!(replacement.ensure(false,||Err("new generation".into())).is_err());
        assert!(replacement.ensure(true,||Err("new generation".into())).is_err());
    }
    #[test]
    fn submitted_unsealed_batch_retires_using_exact_submit_fence(){
        use ash::vk::Handle;
        let pair=std::ptr::dangling_mut::<VulkanPair>();
        let fence=vk::Fence::from_raw(17);
        for rc in [-1,0,1]{
            assert_eq!(BatchState::SubmittedUnsealed.retire_with(pair,fence,
                |_|panic!("unsealed batch has no resident fence"),
                |p,f|{assert_eq!(p,pair);assert_eq!(f,fence);rc}),rc);
            for state in [BatchState::Sealed,BatchState::Published]{
                assert_eq!(state.retire_with(pair,fence,|p|{assert_eq!(p,pair);rc},
                    |_,_|panic!("sealed batch uses normal retirement")),rc);
                assert!(state.can_recycle_commands());
            }
        }
        assert_eq!(BatchState::Recording.retire_with(pair,fence,
            |_|panic!("unsubmitted work must be canceled, not retired"),
            |_,_|panic!("unsubmitted work has no submit fence")),-1);
        assert!(!BatchState::Recording.can_recycle_commands());
        assert!(!BatchState::SubmittedUnsealed.can_recycle_commands());
    }
    #[test]
    fn recycled_buffer_requires_both_explicit_ready_fences(){
        // eventfd acts as a pollable readiness fixture; actual sync_file
        // export/consumption is exercised only on Android hardware.
        unsafe{
            let producer=libc::eventfd(0,libc::EFD_CLOEXEC|libc::EFD_NONBLOCK);
            let consumer=libc::eventfd(0,libc::EFD_CLOEXEC|libc::EFD_NONBLOCK);
            assert!(producer>=0&&consumer>=0);
            let signal=|fd|{let v=1u64;assert_eq!(libc::write(fd,(&v as *const u64).cast(),8),8);};
            let mut b=RecycledBuffer{buffer:0,producer,consumer,ready_proofs:0,charge:None};
            assert_eq!(std::mem::size_of::<SyncFileInfo>(),56);
            assert_eq!(b.state_with(fence_state),FenceState::Pending);
            signal(producer);
            assert_eq!(b.state_with(fence_state),FenceState::Failed,"eventfd is not a successful sync_file");
            signal(consumer);
            assert_eq!(b.state_with(fence_state),FenceState::Failed);
            let mut missing=RecycledBuffer{buffer:0,producer:-1,consumer:-1,ready_proofs:0,charge:None};
            assert_eq!(missing.state_with(fence_state),FenceState::Failed);
            assert_eq!(fence_state(-1),FenceState::Ready);
            assert_eq!(fence_state(-2),FenceState::Failed);
            let pool=Arc::new(Mutex::new(OutputPool{closed:true,buffers:Vec::new(),byte_target:0}));
            let fd=libc::eventfd(1,libc::EFD_CLOEXEC);
            assert!(fd>=0);
            let lease=Box::into_raw(Box::new(OutputLease{pool:pool.clone(),
                buffer:RecycledBuffer{buffer:0,producer:-1,consumer:-1,ready_proofs:0,charge:None}}));
            ambient_svp_android_output_release(lease,fd);
            assert!(pool.lock().unwrap().buffers.is_empty());
            assert_eq!(libc::fcntl(fd,libc::F_GETFD),-1);
        }
    }
    #[test]
    fn positive_sync_file_proofs_are_cached_only_for_the_owned_descriptor(){
        use FenceState::*;
        use std::cell::Cell;
        unsafe{
            let producer=libc::eventfd(0,libc::EFD_CLOEXEC);
            let consumer=libc::eventfd(0,libc::EFD_CLOEXEC);
            assert!(producer>=0&&consumer>=0);
            let mut buffer=RecycledBuffer{buffer:0,producer,consumer,ready_proofs:0,charge:None};
            let producer_calls=Cell::new(0);
            let consumer_calls=Cell::new(0);
            let consumer_state=Cell::new(Pending);
            let query=|fd|if fd==producer{
                producer_calls.set(producer_calls.get()+1);Ready
            }else{
                assert_eq!(fd,consumer);
                consumer_calls.set(consumer_calls.get()+1);consumer_state.get()
            };
            for _ in 0..10{assert_eq!(buffer.state_with(query),Pending);}
            assert_eq!(producer_calls.get(),1);
            assert_eq!(consumer_calls.get(),10);
            consumer_state.set(Ready);
            for _ in 0..100{assert_eq!(buffer.state_with(query),Ready);}
            assert_eq!(producer_calls.get(),1);
            assert_eq!(consumer_calls.get(),11);
            assert_eq!(buffer.ready_proofs,3);
            // Recycle proof belongs to this lease, not to an FD number.
            // Resetting proofs must force a fresh query and reject errors.
            buffer.ready_proofs=0;
            consumer_state.set(Failed);
            assert_eq!(buffer.state_with(query),Failed);
            assert_eq!(buffer.state_with(query),Failed);
            assert_eq!(consumer_calls.get(),13);
            assert_eq!(buffer.ready_proofs,1);
            drop(buffer);
            assert_eq!(libc::fcntl(producer,libc::F_GETFD),-1);
            assert_eq!(libc::fcntl(consumer,libc::F_GETFD),-1);
        }
    }
    #[test]
    fn shared_output_charge_outlives_import_and_does_not_double_count(){
        let budget=Arc::new(Mutex::new(ByteBudget::new(100)));
        let image=OutputCharge::new(&budget,60).unwrap();
        let callback=image.clone();
        let cache=callback.clone();
        assert_eq!(budget.lock().unwrap().remaining(),40);
        assert!(OutputCharge::new(&budget,41).is_none());
        assert!(OutputCharge::new(&budget,0).is_none());
        drop(image);drop(callback);
        assert_eq!(budget.lock().unwrap().remaining(),40);
        let returned=RecycledBuffer{buffer:0,producer:-1,consumer:-1,ready_proofs:0,charge:Some(cache)};
        let (_,charge)=returned.take();
        assert_eq!(budget.lock().unwrap().remaining(),40);
        drop(charge);
        assert_eq!(budget.lock().unwrap().remaining(),100);
        // Active outputs remain admissible above the cache target.
        let budget=Arc::new(Mutex::new(ByteBudget::new(u64::MAX)));
        let mut pool=OutputPool{byte_target:20,..Default::default()};
        let active=OutputCharge::new(&budget,25).unwrap();
        let late=RecycledBuffer{buffer:0,producer:-1,consumer:-1,ready_proofs:0,charge:Some(active.clone())};
        pool.cache_returned(late);
        assert!(pool.buffers.is_empty(),"cache pressure must discard only the optional ref");
        assert_eq!(budget.lock().unwrap().used(),25);
        let fresh=OutputCharge::new(&budget,10).unwrap();
        assert_eq!(budget.lock().unwrap().used(),35,"fresh output must remain admissible");
        drop(active);
        let returned=RecycledBuffer{buffer:0,producer:-1,consumer:-1,ready_proofs:0,charge:Some(fresh.clone())};
        pool.cache_returned(returned);
        assert_eq!(pool.buffers.len(),1);
        drop(fresh);
        assert_eq!(budget.lock().unwrap().used(),10);
        pool.buffers.clear();
        assert_eq!(budget.lock().unwrap().used(),0);
        assert_eq!(output_limit(100,10),Some(240));
        assert_eq!(output_limit(1000,10),Some(1000));
        assert_eq!(output_limit(100,u64::MAX),None);
    }
    #[test]
    fn recycled_pool_removes_failed_entries_without_reusing_pending_or_busy(){
        use FenceState::*;
        for a in [Pending,Ready,Failed]{for b in [Pending,Ready,Failed]{
            let expected=if a==Failed||b==Failed{Failed}else if a==Ready&&b==Ready{Ready}else{Pending};
            assert_eq!(a.both(b),expected);
        }}
        unsafe{
            let mut pool=OutputPool::default();
            let make_fd=||{let fd=libc::eventfd(0,libc::EFD_CLOEXEC|libc::EFD_NONBLOCK);assert!(fd>=0);fd};
            let failed=make_fd();let pending=make_fd();let busy=make_fd();let ready=make_fd();
            for consumer in [failed,pending,busy,ready]{
                pool.buffers.push(RecycledBuffer{buffer:0,producer:-1,consumer,ready_proofs:0,charge:None});
            }
            let state=|b:&mut RecycledBuffer|if b.consumer==failed{Failed}else if b.consumer==pending{Pending}else{Ready};
            let selected=pool.take_ready(2,|b|b.consumer==busy,state);
            assert_eq!(selected.len(),1);
            assert_eq!(selected.entries[0].as_ref().unwrap().consumer,ready);
            assert_eq!(pool.buffers.len(),2);
            assert_eq!(libc::fcntl(failed,libc::F_GETFD),-1);
            for fd in [pending,busy,ready]{assert!(libc::fcntl(fd,libc::F_GETFD)>=0);}
            drop(selected);
            assert_eq!(libc::fcntl(ready,libc::F_GETFD),-1);
            let selected=pool.take_ready(2,|_|false,|_|Ready);
            assert_eq!(selected.len(),2);
            assert!(pool.buffers.is_empty());
            drop(selected);
            for fd in [pending,busy]{assert_eq!(libc::fcntl(fd,libc::F_GETFD),-1);}
            // A successful first hit must not stop failure pruning, including
            // on a preflight frame that needs no recycled output.
            let good=make_fd();let bad=make_fd();let also_bad=make_fd();
            for consumer in [good,bad,also_bad]{
                pool.buffers.push(RecycledBuffer{buffer:0,producer:-1,consumer,ready_proofs:0,charge:None});
            }
            let selected=pool.take_ready(1,|_|false,|b|if b.consumer==good{Ready}else{Failed});
            assert_eq!(selected.len(),1);
            assert!(pool.buffers.is_empty());
            for fd in [bad,also_bad]{assert_eq!(libc::fcntl(fd,libc::F_GETFD),-1);}
            drop(selected);
            let bad=make_fd();
            pool.buffers.push(RecycledBuffer{buffer:0,producer:-1,consumer:bad,ready_proofs:0,charge:None});
            assert!(pool.take_ready(0,|_|panic!("no output requested"),|_|Failed).is_empty());
            assert!(pool.buffers.is_empty());
            assert_eq!(libc::fcntl(bad,libc::F_GETFD),-1);
        }
    }
    #[test]
    #[ignore="requires a physical Android Vulkan device with FP16 compositor AHB storage support"]
    fn hdr_compositor_preflight_uses_explicit_fp16_allocations(){
        let owner=DeviceOwner::new().unwrap();
        let image=DisplayImage::new(owner.clone(),64,64,None,true,vk::Semaphore::null()).unwrap();
        let mut desc=Desc::default();
        unsafe{crate::mediacodec_reader::AHardwareBuffer_describe(image.buffer,&mut desc);}
        assert_eq!((desc.width,desc.height,desc.layers,desc.format),(64,64,1,0x16));
        assert_eq!(desc.usage&((1<<8)|(1<<9)|(1<<11)),(1<<8)|(1<<9)|(1<<11));
        let stream=unsafe{ambient_svp_android_stream_create_format(64,64,4)};
        assert!(!stream.is_null());
        let s=unsafe{&*stream};
        assert_eq!(s.mode,4);
        assert!(s.preflight.is_some());
        assert_eq!(unsafe{ambient_svp_android_stream_destroy(stream)},1);
        assert!(unsafe{ambient_svp_android_stream_create_format(64,64,99)}.is_null());
        let q=ResidentOptions{preset:3,algorithm:23,..Default::default()};
        let configured=unsafe{ambient_svp_android_stream_create_quality(64,64,4,&q)};
        assert!(!configured.is_null());
        let s=unsafe{&*configured};
        assert!(s.extended&&s.previous.is_null()&&s.lookahead.is_null()&&s.older.is_null());
        assert_eq!(unsafe{ambient_svp_android_stream_destroy(configured)},1);
        let invalid=ResidentOptions{algorithm:12,..q};
        assert!(unsafe{ambient_svp_android_stream_create_quality(64,64,4,&invalid)}.is_null());
    }
    #[test]
    #[ignore="requires a physical Android Vulkan device with compositor AHB extensions"]
    fn compositor_allocation_can_be_reimported_after_successful_gpu_sync(){
        let owner=DeviceOwner::new().unwrap();
        let mut image=DisplayImage::new(owner.clone(),64,64,None,false,vk::Semaphore::null()).unwrap();
        let buffer=image.buffer;
        let signal=image.signal;
        // Submit a real GPU clear-independent handoff semaphore and
        // export its sync_file; no compositor transaction is simulated.
        let mut commands=BatchCommands::new(owner.clone()).unwrap();
        let d=owner.d();
        assert!(!commands.cache_exported_signals(std::slice::from_mut(&mut image)));
        assert!(commands.idle_signals.is_empty());
        unsafe{
            d.begin_command_buffer(commands.command,&vk::CommandBufferBeginInfo::default()).unwrap();
            d.end_command_buffer(commands.command).unwrap();
            d.queue_submit(owner.queue,&[vk::SubmitInfo::default().command_buffers(&[commands.command])
                .signal_semaphores(&[image.signal])],commands.fence).unwrap();
        }
        let exporter=owner.semaphore_fd();
        let fd=image.export_signal(exporter).unwrap();
        assert!(image.export_signal(exporter).is_err(),"an exported payload cannot be exported twice");
        unsafe{d.wait_for_fences(&[commands.fence],true,20_000_000_000).unwrap();}
        assert!(fence_ready(fd));
        if fd>=0{unsafe{libc::close(fd);}}
        assert!(commands.cache_exported_signals(std::slice::from_mut(&mut image)));
        assert_eq!(image.signal,vk::Semaphore::null());
        assert_eq!(commands.idle_signals.as_slice(),&[signal]);
        assert!(commands.cache_exported_signals(std::slice::from_mut(&mut image)));
        assert_eq!(commands.idle_signals.len(),1,"retirement must not duplicate a semaphore");
        unsafe{AHardwareBuffer_acquire(buffer);}
        let charge=image.charge.clone().unwrap();
        let available=owner.output_budget.lock().unwrap().remaining();
        drop(image);
        commands.reset().unwrap();
        let mut new=DisplayImage::new(owner.clone(),64,64,Some(RecycledBuffer{
            buffer:buffer as usize,producer:-1,consumer:-1,ready_proofs:0,charge:Some(charge.clone())}),false,commands.take_signal()).unwrap();
        assert!(Arc::ptr_eq(new.charge.as_ref().unwrap(),&charge));
        assert_eq!(owner.output_budget.lock().unwrap().remaining(),available,"reimport must not double charge");
        assert_eq!(new.buffer,buffer);
        assert_eq!(new.signal,signal);
        assert!(!new.signal_exported);
        unsafe{
            d.begin_command_buffer(commands.command,&vk::CommandBufferBeginInfo::default()).unwrap();
            d.end_command_buffer(commands.command).unwrap();
            d.queue_submit(owner.queue,&[vk::SubmitInfo::default().command_buffers(&[commands.command])
                .signal_semaphores(&[new.signal])],commands.fence).unwrap();
            d.wait_for_fences(&[commands.fence],true,20_000_000_000).unwrap();
        }
        // A retired signal without export still has a signaled payload.
        assert!(commands.cache_exported_signals(std::slice::from_mut(&mut new)));
        assert!(commands.idle_signals.is_empty());
        assert_eq!(new.signal,signal,"unexported signal must remain image-owned for destruction");
        let fd=new.export_signal(exporter).unwrap();
        assert!(fence_ready(fd));
        if fd>=0{unsafe{libc::close(fd);}}
        assert!(commands.cache_exported_signals(std::slice::from_mut(&mut new)));
        assert_eq!(commands.idle_signals.as_slice(),&[signal]);
    }
    #[test]
    #[ignore="requires a physical Android Vulkan device with compositor AHB extensions"]
    fn compositor_command_bundle_reuses_only_signaled_fences(){
        let owner=DeviceOwner::new().unwrap();
        let commands=BatchCommands::new(owner.clone()).unwrap();
        let d=owner.d();
        assert!(commands.reset().is_err(),"an unsignaled fence must not be recycled");
        for _ in 0..2{
            unsafe{
                d.begin_command_buffer(commands.command,&vk::CommandBufferBeginInfo::default()
                    .flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT)).unwrap();
                d.end_command_buffer(commands.command).unwrap();
                d.queue_submit(owner.queue,&[vk::SubmitInfo::default()
                    .command_buffers(&[commands.command])],commands.fence).unwrap();
                d.wait_for_fences(&[commands.fence],true,20_000_000_000).unwrap();
            }
            commands.reset().unwrap();
            assert!(!unsafe{d.get_fence_status(commands.fence)}.unwrap());
        }
    }
}
