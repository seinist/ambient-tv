//! GPU-only Android external-memory consumer for MediaCodec AImageReader.
//! Borrow the renderer's Vulkan device and compute queue. Import the original
//! AHB allocation, use an immutable YCbCr conversion sampler, then produce
//! a GPU-local RGB texture for resident motion/synthesis. There is no
//! AHardwareBuffer_lock, host image upload or pixel readback.
use ash::vk;
use crate::vulkan_memory::OrdinaryMemoryTypes;
use crate::vulkan_idle_pool::{ActiveBudget,IdlePool};
use crate::vulkan_submit::{AhbSubmitSync, ahb_push_constants};
use crate::mediacodec_reader::{Frame,FrameInfo,Desc,AHardwareBuffer_describe,AHardwareBuffer_acquire,AHardwareBuffer_release};
use std::{ffi::{c_void,CStr,c_char},ptr,sync::{Arc,Mutex,atomic::{AtomicBool,AtomicU32,Ordering}},
    panic::{catch_unwind,AssertUnwindSafe}};
use std::os::fd::{FromRawFd,IntoRawFd,OwnedFd,AsRawFd};

const MAX_JOBS:u32=4;
// Count actual retained AHB/import and owned-image bytes. Never reserve an
// extra full-frame allocation just to populate the idle pool. Preserve the
// existing active 4/8-job limit and let the driver admit required allocations:
// a fractional heap estimate must not reject an otherwise valid UHD frame.
// Decoder pools (MediaTek: >4 AHBs in rotation) must fit, or every frame re-imports;
// the byte budget below stays the real bound.
const MAX_IDLE_IMAGES:usize=16;
const MAX_IDLE_IMAGE_BYTES:u64=64*1024*1024;
const MAX_CACHE_PRESSURE_TARGET:u64=512*1024*1024;
const ERR_IMAGE_BUDGET:&str="AHB image byte accounting overflow";
const ERR_SOURCE_BUSY:&str="AHB allocation still in use";
// This is an importer-local policy, not VK_EXT_memory_budget telemetry.
// Count actual Vulkan requirements/import sizes, not estimated pixel sizes.
fn cache_pressure_target(memory:&vk::PhysicalDeviceMemoryProperties)->u64{
    crate::vulkan_memory::local_image_budget(memory,8,MAX_CACHE_PRESSURE_TARGET)
}
fn idle_image_budget(memory:&vk::PhysicalDeviceMemoryProperties)->u64{
    crate::vulkan_memory::local_image_budget(memory,64,MAX_IDLE_IMAGE_BYTES)
}
type Result<T>=std::result::Result<T,String>;
/// Marker: RGB destinations may be half the visible picture size (2x2 averaged).
#[unsafe(no_mangle)]
pub static ambient_svp_ahb_half_output:i32=1;

/// Diagnostics: where the per-frame AHB conversion spends its CPU time
/// (claim, import incl. cache, output, fences, record+queue submit). Logged
/// every 240 jobs through the bounded reader log channel.
mod stage_timing{
    use crate::ahb_timing::StageTiming;
    use std::time::{Duration,Instant};
    static TIMING:StageTiming=StageTiming::new();
    pub(super) fn start()->Option<Instant>{TIMING.start()}
    pub(super) fn record_cache(hit:bool){TIMING.record_cache(hit);}
    pub(super) fn record_new(claim:Duration,import:Duration,output:Duration,fences:Duration){
        TIMING.record_new(claim,import,output,fences);
    }
    pub(super) fn record_submit(submit:Duration){
        if let Some(line)=TIMING.record_submit(submit){crate::mediacodec_reader::log_timing(line);}
    }
}
fn err(e:vk::Result)->String{format!("Vulkan result {}",e.as_raw())}
const HANDLE:vk::ExternalSemaphoreHandleTypeFlags=vk::ExternalSemaphoreHandleTypeFlags::SYNC_FD;
const MEMORY:vk::ExternalMemoryHandleTypeFlags=vk::ExternalMemoryHandleTypeFlags::ANDROID_HARDWARE_BUFFER_ANDROID;
fn range()->vk::ImageSubresourceRange{
    vk::ImageSubresourceRange::default().aspect_mask(vk::ImageAspectFlags::COLOR).level_count(1).layer_count(1)
}
/// Per-job submission objects, recycled only after a positively signaled
/// fence. Keep one descriptor set and its exact immutable-sampler owner.
/// A different converter resets the pool; matching converters overwrite
/// all image bindings before recording again.
struct ImportCommands{
    device:ash::Device,pool:vk::CommandPool,cmd:vk::CommandBuffer,fence:vk::Fence,
    descriptors:vk::DescriptorPool,
    set:vk::DescriptorSet,descriptor_owner:Option<Arc<Converter>>,
    // Both binary semaphores must have an unsignaled permanent payload.
    // Wait imports are temporary and consumed by the retired queue wait;
    // signal semaphores are admitted only after successful SYNC_FD export.
    wait:vk::Semaphore,signal:vk::Semaphore,
}
impl Drop for ImportCommands{
    fn drop(&mut self){unsafe{
        self.device.destroy_command_pool(self.pool,None);
        self.device.destroy_fence(self.fence,None);
        self.device.destroy_descriptor_pool(self.descriptors,None);
        self.device.destroy_semaphore(self.wait,None);
        self.device.destroy_semaphore(self.signal,None);
    }}
}
impl ImportCommands{
    fn acquire(core:&Core)->Result<Self>{
        if core.lost.load(Ordering::Acquire){return Err("AHB device generation lost".into());}
        let cached=core.idle_commands.lock().unwrap_or_else(|e|e.into_inner()).pop();
        if let Some(x)=cached{
            unsafe{
                // The command pool was reset after positive retirement.
                // The descriptor set is idle, not necessarily populated.
                x.device.reset_fences(&[x.fence]).map_err(|e|core.vk_error(e))?;
            }
            return Ok(x);
        }
        let mut x=Self{device:core.device.clone(),pool:vk::CommandPool::null(),cmd:vk::CommandBuffer::null(),
            fence:vk::Fence::null(),descriptors:vk::DescriptorPool::null(),
            set:vk::DescriptorSet::null(),descriptor_owner:None,
            wait:vk::Semaphore::null(),signal:vk::Semaphore::null()};
        unsafe{
            x.pool=x.device.create_command_pool(&vk::CommandPoolCreateInfo::default()
                .queue_family_index(core.family).flags(vk::CommandPoolCreateFlags::TRANSIENT),None).map_err(|e|core.vk_error(e))?;
            x.cmd=x.device.allocate_command_buffers(&vk::CommandBufferAllocateInfo::default().command_pool(x.pool)
                .level(vk::CommandBufferLevel::PRIMARY).command_buffer_count(1)).map_err(|e|core.vk_error(e))?[0];
            x.fence=x.device.create_fence(&Default::default(),None).map_err(|e|core.vk_error(e))?;
        }
        Ok(x)
    }
}
/// Colour signalled by the stream (0 = use the driver's suggestion).
#[derive(Clone,Copy,PartialEq,Eq)]
pub(crate) struct StreamColour{matrix:u32,range:u32,siting:u32}
impl StreamColour{
    pub(crate) const DRIVER:Self=Self{matrix:0,range:0,siting:0};
    /// Model, range and chroma offsets for an SDR RGB conversion. Applications may
    /// choose any model/range for an external format; a chroma offset only where
    /// the format advertises it, otherwise that axis keeps the suggestion.
    fn resolve(self,model:vk::SamplerYcbcrModelConversion,range:vk::SamplerYcbcrRange,
        x:vk::ChromaLocation,y:vk::ChromaLocation,features:vk::FormatFeatureFlags)
        ->(vk::SamplerYcbcrModelConversion,vk::SamplerYcbcrRange,vk::ChromaLocation,vk::ChromaLocation){
        use vk::ChromaLocation as L;
        let model=match self.matrix{1=>vk::SamplerYcbcrModelConversion::YCBCR_709,2=>vk::SamplerYcbcrModelConversion::YCBCR_601,_=>model};
        let range=match self.range{1=>vk::SamplerYcbcrRange::ITU_NARROW,2=>vk::SamplerYcbcrRange::ITU_FULL,_=>range};
        let supported=|l:L|features.contains(if l==L::COSITED_EVEN{vk::FormatFeatureFlags::COSITED_CHROMA_SAMPLES}
            else{vk::FormatFeatureFlags::MIDPOINT_CHROMA_SAMPLES});
        let (sx,sy)=match self.siting{1=>(L::COSITED_EVEN,L::MIDPOINT),2=>(L::MIDPOINT,L::MIDPOINT),3=>(L::COSITED_EVEN,L::COSITED_EVEN),_=>(x,y)};
        (model,range,if supported(sx){sx}else{x},if supported(sy){sy}else{y})
    }
}
/// Everything a conversion depends on besides the per-frame AHB memory.
/// Equal keys describe the same external format and the same
/// YCbCr reconstruction, so the immutable sampler and pipeline are valid
/// for every image imported with that key.
#[derive(Clone,Copy,PartialEq,Eq,Debug)]
struct ConverterKey{
    external_format:u64,format:i32,model:i32,range:i32,
    components:[i32;4],x_offset:i32,y_offset:i32,high_depth:bool,raw_planes:bool,
    /// Chroma reconstruction and sampler filters ([chroma_filters]).
    chroma_filter:i32,sampler_filter:i32,
    /// The driver's suggested model, range, x and y offset (diagnostics only).
    suggested:[i32;4],
}
/// Implicit 4:2:0 reconstruction of an external-format import. NEAREST repeats
/// each chroma sample over its 2x2 luma block (stair-stepped colour edges); LINEAR
/// interpolates at no measurable cost where the driver advertises it for this
/// external format. Without SEPARATE_RECONSTRUCTION_FILTER the sampler filter
/// must equal the chroma filter; the converter samples luma at texel centres,
/// where LINEAR returns the texel itself. Raw planes keep codeword-exact NEAREST.
fn chroma_filters(features:vk::FormatFeatureFlags,raw:bool,external:bool,model:vk::SamplerYcbcrModelConversion)->(vk::Filter,vk::Filter){
    // The crop-edge correction in ahb_convert.comp needs a known luma matrix.
    if raw||!external||luma_weights(model).is_none()||
        !features.contains(vk::FormatFeatureFlags::SAMPLED_IMAGE_YCBCR_CONVERSION_LINEAR_FILTER){
        return (vk::Filter::NEAREST,vk::Filter::NEAREST);
    }
    if features.contains(vk::FormatFeatureFlags::SAMPLED_IMAGE_YCBCR_CONVERSION_SEPARATE_RECONSTRUCTION_FILTER){
        return (vk::Filter::LINEAR,vk::Filter::NEAREST);
    }
    // A LINEAR sampler filter additionally needs SAMPLED_IMAGE_FILTER_LINEAR.
    if features.contains(vk::FormatFeatureFlags::SAMPLED_IMAGE_FILTER_LINEAR){
        return (vk::Filter::LINEAR,vk::Filter::LINEAR);
    }
    (vk::Filter::NEAREST,vk::Filter::NEAREST)
}
/// (Kr, Kb) of a YCbCr model; luma is Kr R' + (1-Kr-Kb) G' + Kb B'.
fn luma_weights(model:vk::SamplerYcbcrModelConversion)->Option<(f32,f32)>{
    match model{
        vk::SamplerYcbcrModelConversion::YCBCR_709=>Some((0.2126,0.0722)),
        vk::SamplerYcbcrModelConversion::YCBCR_601=>Some((0.299,0.114)),
        vk::SamplerYcbcrModelConversion::YCBCR_2020=>Some((0.2627,0.0593)),
        _=>None,
    }
}
/// Specialization constants of ahb_convert.comp (EDGE_CLAMP, LUMA_KR, LUMA_KB).
fn convert_constants(key:&ConverterKey)->[u32;3]{
    let linear=!key.raw_planes&&key.chroma_filter==vk::Filter::LINEAR.as_raw();
    let (kr,kb)=luma_weights(vk::SamplerYcbcrModelConversion::from_raw(key.model)).unwrap_or((0.2126,0.0722));
    [linear as u32,kr.to_bits(),kb.to_bits()]
}
/// One line per new decoder format: what the driver suggested and what is used.
fn converter_description(key:&ConverterKey)->String{
    let model=|v:i32|match v{0=>"rgb-identity",1=>"ycbcr-identity",2=>"bt709",3=>"bt601",4=>"bt2020",_=>"?"};
    let range=|v:i32|match v{0=>"full",1=>"limited",_=>"?"};
    let siting=|v:i32|match v{0=>"cosited",1=>"midpoint",_=>"?"};
    let filter=|v:i32|if v==vk::Filter::LINEAR.as_raw(){"linear"}else{"nearest"};
    let [sm,sr,sx,sy]=key.suggested;
    format!("AHB converter: external=0x{:x} format={} model={} range={} chroma-x={} chroma-y={} (driver suggested {} {} {} {}) chroma-filter={} sampler={} swizzle={:?} {} {}",
        key.external_format,key.format,model(key.model),range(key.range),siting(key.x_offset),siting(key.y_offset),
        model(sm),range(sr),siting(sx),siting(sy),
        filter(key.chroma_filter),filter(key.sampler_filter),key.components,
        if key.high_depth{"rgba16f"}else{"rgba8"},if key.raw_planes{"raw-planes"}else{"rgb"})
}
#[link(name="log")]
unsafe extern "C"{fn __android_log_write(priority:i32,tag:*const std::os::raw::c_char,text:*const std::os::raw::c_char)->i32;}
fn log_info(text:&str){
    if let Ok(text)=std::ffi::CString::new(text){
        // 4 = ANDROID_LOG_INFO
        unsafe{__android_log_write(4,c"AmbientSvpAhb".as_ptr(),text.as_ptr());}
    }
}
/// Bounded number of distinct decoder formats kept per importer. A stream
/// normally uses one; a resolution/format switch adds a second briefly.
const MAX_CONVERTERS:usize=4;
// Bound the number of compilation attempts in each opaque driver cache.
// No persistent cache blob or device handle crosses importer generations.
const MAX_PIPELINE_CACHE_BUILDS:u32=16;

fn touch_recent<K:PartialEq,V:Clone>(entries:&mut Vec<(K,V)>,key:&K)->Option<V>{
    let i=entries.iter().position(|(k,_)|k==key)?;
    if i+1==entries.len(){return Some(entries[i].1.clone());}
    let entry=entries.remove(i);
    let value=entry.1.clone();
    entries.push(entry);
    Some(value)
}

struct ConverterCache{
    device:ash::Device,
    entries:Vec<(ConverterKey,Arc<Converter>)>,
    pipeline_cache:vk::PipelineCache,
    builds:u32,
    cache_disabled:bool,
}
impl ConverterCache{
    fn new(device:ash::Device)->Self{
        Self{device,entries:Vec::with_capacity(MAX_CONVERTERS),
            pipeline_cache:vk::PipelineCache::null(),builds:0,cache_disabled:false}
    }
    fn disable_pipeline_cache(&mut self){
        unsafe{self.device.destroy_pipeline_cache(self.pipeline_cache,None);}
        self.pipeline_cache=vk::PipelineCache::null();
        self.cache_disabled=true;
        self.builds=0;
    }
    // Called under Core::converters mutex. Driver cache access is externally
    // synchronized even if the driver supports internal synchronization.
    fn pipeline_for_build(&mut self,core:&Core)->Result<vk::PipelineCache>{
        if self.cache_disabled{return Ok(vk::PipelineCache::null());}
        if self.builds>=MAX_PIPELINE_CACHE_BUILDS{
            unsafe{self.device.destroy_pipeline_cache(self.pipeline_cache,None);}
            self.pipeline_cache=vk::PipelineCache::null();
            self.builds=0;
        }
        if self.pipeline_cache==vk::PipelineCache::null(){
            match unsafe{self.device.create_pipeline_cache(&vk::PipelineCacheCreateInfo::default(),None)}{
                Ok(cache)=>self.pipeline_cache=cache,
                Err(vk::Result::ERROR_DEVICE_LOST)=>return Err(core.vk_error(vk::Result::ERROR_DEVICE_LOST)),
                // Optional acceleration must not prevent ordinary compilation.
                // Do not repeatedly probe a failed cache on this generation.
                Err(_)=>{self.cache_disabled=true;return Ok(vk::PipelineCache::null());}
            }
        }
        self.builds+=1;
        Ok(self.pipeline_cache)
    }
}
impl Drop for ConverterCache{
    fn drop(&mut self){unsafe{self.device.destroy_pipeline_cache(self.pipeline_cache,None);}}
}

#[cfg(test)]
#[test]
fn converter_lru_preserves_hot_keys_and_external_owners(){
    let mut entries=Vec::with_capacity(MAX_CONVERTERS);
    for key in 0..MAX_CONVERTERS{
        entries.push((key,Arc::new(key)));
    }
    let held=touch_recent(&mut entries,&0).unwrap();
    assert_eq!(entries.iter().map(|(k,_)|*k).collect::<Vec<_>>(),[1,2,3,0]);
    assert!(touch_recent(&mut entries,&9).is_none());
    entries.remove(0);
    entries.push((4,Arc::new(4)));
    assert_eq!(entries.iter().map(|(k,_)|*k).collect::<Vec<_>>(),[2,3,0,4]);
    assert_eq!(*touch_recent(&mut entries,&4).unwrap(),4);
    let owner=touch_recent(&mut entries,&2).unwrap();
    for key in [3,0,4]{drop(touch_recent(&mut entries,&key));}
    entries.remove(0);
    assert_eq!(*owner,2);
    assert_eq!(*held,0);
    assert_eq!(Arc::strong_count(&owner),1);
}
#[cfg(test)]
#[test]
fn converter_cache_separates_rgb_and_raw_plane_layouts(){
    let rgb=ConverterKey{external_format:0,format:0,model:0,range:0,components:[0;4],
        x_offset:0,y_offset:0,high_depth:false,raw_planes:false,chroma_filter:0,sampler_filter:0,suggested:[0;4]};
    assert_ne!(rgb,ConverterKey{raw_planes:true,..rgb});
    assert_ne!(rgb,ConverterKey{high_depth:true,..rgb});
    assert_ne!(rgb,ConverterKey{external_format:1,..rgb});
    assert_ne!(rgb,ConverterKey{chroma_filter:1,sampler_filter:1,..rgb});
}
#[cfg(test)]
#[test]
fn chroma_reconstruction_is_linear_only_where_the_external_format_allows_it(){
    use vk::FormatFeatureFlags as F;
    let (n,l)=(vk::Filter::NEAREST,vk::Filter::LINEAR);
    let m=vk::SamplerYcbcrModelConversion::YCBCR_709;
    let linear=F::SAMPLED_IMAGE|F::SAMPLED_IMAGE_YCBCR_CONVERSION_LINEAR_FILTER;
    assert!(chroma_filters(F::SAMPLED_IMAGE,false,true,m)==(n,n));
    // Neither a separate reconstruction filter nor linear sampling: stays nearest.
    assert!(chroma_filters(linear,false,true,m)==(n,n));
    assert!(chroma_filters(linear|F::SAMPLED_IMAGE_FILTER_LINEAR,false,true,m)==(l,l));
    assert!(chroma_filters(linear|F::SAMPLED_IMAGE_YCBCR_CONVERSION_SEPARATE_RECONSTRUCTION_FILTER,false,true,m)==(l,n));
    // Raw planes copy codewords; conventional formats keep the proven path.
    let all=linear|F::SAMPLED_IMAGE_FILTER_LINEAR|F::SAMPLED_IMAGE_YCBCR_CONVERSION_SEPARATE_RECONSTRUCTION_FILTER;
    assert!(chroma_filters(all,true,true,m)==(n,n));
    assert!(chroma_filters(all,false,false,m)==(n,n));
    // Without a known luma matrix the edge correction is impossible: nearest.
    assert!(chroma_filters(all,false,true,vk::SamplerYcbcrModelConversion::YCBCR_IDENTITY)==(n,n));
    assert!(chroma_filters(all,false,true,vk::SamplerYcbcrModelConversion::YCBCR_2020)==(l,n));
    let key=ConverterKey{external_format:1,format:0,model:vk::SamplerYcbcrModelConversion::YCBCR_601.as_raw(),range:0,components:[0;4],
        x_offset:vk::ChromaLocation::COSITED_EVEN.as_raw(),y_offset:vk::ChromaLocation::MIDPOINT.as_raw(),
        high_depth:false,raw_planes:false,chroma_filter:l.as_raw(),sampler_filter:l.as_raw(),suggested:[0;4]};
    assert!(convert_constants(&key)==[1,0.299f32.to_bits(),0.114f32.to_bits()]);
    assert!(convert_constants(&ConverterKey{chroma_filter:n.as_raw(),..key})[0]==0);
    assert!(convert_constants(&ConverterKey{raw_planes:true,..key})[0]==0);
}

/// Immutable YCbCr conversion, sampler, layouts and compute pipeline.
/// Shared by jobs through Arc; destroyed after the last in-flight job and
/// the importer cache release it, i.e. never while a submission uses it.
struct Converter{
    device:ash::Device,
    conversion:vk::SamplerYcbcrConversion,sampler:vk::Sampler,
    set_layout:vk::DescriptorSetLayout,pipeline_layout:vk::PipelineLayout,pipeline:vk::Pipeline,
}
impl Drop for Converter{
    fn drop(&mut self){unsafe{
        let d=&self.device;
        d.destroy_pipeline(self.pipeline,None);
        d.destroy_pipeline_layout(self.pipeline_layout,None);
        d.destroy_descriptor_set_layout(self.set_layout,None);
        d.destroy_sampler(self.sampler,None);
        d.destroy_sampler_ycbcr_conversion(self.conversion,None);
    }}
}
impl Converter{
    /// Creation failure destroys every partially created object via Drop.
    fn new(core:&Core,key:ConverterKey,cache:&mut ConverterCache)->Result<Self>{
        let d=&core.device;
        let mut c=Self{device:d.clone(),conversion:vk::SamplerYcbcrConversion::null(),sampler:vk::Sampler::null(),
            set_layout:vk::DescriptorSetLayout::null(),pipeline_layout:vk::PipelineLayout::null(),pipeline:vk::Pipeline::null()};
        let external=key.external_format!=0;
        let source_format=if external{vk::Format::UNDEFINED}else{vk::Format::from_raw(key.format)};
        let [r,g,b,a]=key.components.map(vk::ComponentSwizzle::from_raw);
        unsafe{
            let mut conversion_format=vk::ExternalFormatANDROID::default().external_format(key.external_format);
            let mut conversion=vk::SamplerYcbcrConversionCreateInfo::default()
                .format(source_format).ycbcr_model(vk::SamplerYcbcrModelConversion::from_raw(key.model))
                .ycbcr_range(vk::SamplerYcbcrRange::from_raw(key.range))
                .components(vk::ComponentMapping{r,g,b,a})
                .x_chroma_offset(vk::ChromaLocation::from_raw(key.x_offset))
                .y_chroma_offset(vk::ChromaLocation::from_raw(key.y_offset))
                .chroma_filter(vk::Filter::from_raw(key.chroma_filter)).force_explicit_reconstruction(false);
            if external{conversion=conversion.push_next(&mut conversion_format);}
            c.conversion=d.create_sampler_ycbcr_conversion(&conversion,None).map_err(|e|core.vk_error(e))?;
            let mut attach=vk::SamplerYcbcrConversionInfo::default().conversion(c.conversion);
            c.sampler=d.create_sampler(&vk::SamplerCreateInfo::default().push_next(&mut attach)
                .mag_filter(vk::Filter::from_raw(key.sampler_filter)).min_filter(vk::Filter::from_raw(key.sampler_filter))
                .mipmap_mode(vk::SamplerMipmapMode::NEAREST)
                .address_mode_u(vk::SamplerAddressMode::CLAMP_TO_EDGE)
                .address_mode_v(vk::SamplerAddressMode::CLAMP_TO_EDGE)
                .address_mode_w(vk::SamplerAddressMode::CLAMP_TO_EDGE)
                .min_lod(0.0).max_lod(0.0),None).map_err(|e|core.vk_error(e))?;
            let samplers=[c.sampler];
            let bindings=[
                vk::DescriptorSetLayoutBinding::default().binding(0).descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER)
                    .descriptor_count(1).stage_flags(vk::ShaderStageFlags::COMPUTE).immutable_samplers(&samplers),
                vk::DescriptorSetLayoutBinding::default().binding(1).descriptor_type(vk::DescriptorType::STORAGE_IMAGE)
                    .descriptor_count(1).stage_flags(vk::ShaderStageFlags::COMPUTE),
                vk::DescriptorSetLayoutBinding::default().binding(2).descriptor_type(vk::DescriptorType::STORAGE_IMAGE)
                    .descriptor_count(1).stage_flags(vk::ShaderStageFlags::COMPUTE),
            ];
            let binding_count=if key.raw_planes{3}else{2};
            c.set_layout=d.create_descriptor_set_layout(&vk::DescriptorSetLayoutCreateInfo::default().bindings(&bindings[..binding_count]),None).map_err(|e|core.vk_error(e))?;
            let layouts=[c.set_layout];
            let ranges=[vk::PushConstantRange::default().stage_flags(vk::ShaderStageFlags::COMPUTE).size(32)];
            c.pipeline_layout=d.create_pipeline_layout(&vk::PipelineLayoutCreateInfo::default().set_layouts(&layouts)
                .push_constant_ranges(&ranges),None).map_err(|e|core.vk_error(e))?;
            let bytes:&[u8]=if key.raw_planes{
                if key.high_depth{include_bytes!(concat!(env!("OUT_DIR"),"/ahb_planes_high.spv"))}
                else{include_bytes!(concat!(env!("OUT_DIR"),"/ahb_planes.spv"))}
            }else if key.high_depth{include_bytes!(concat!(env!("OUT_DIR"),"/ahb_convert_high.spv"))}
                else{include_bytes!(concat!(env!("OUT_DIR"),"/ahb_convert.spv"))};
            let words=bytes.chunks_exact(4)
                .map(|w|u32::from_le_bytes(w.try_into().unwrap())).collect::<Vec<_>>();
            // Finish optional cache preparation before allocating a shader
            // module, so a terminal cache-creation error cannot leak it.
            let pipeline_cache=cache.pipeline_for_build(core)?;
            let shader=d.create_shader_module(&vk::ShaderModuleCreateInfo::default().code(&words),None).map_err(|e|core.vk_error(e))?;
            let constants=convert_constants(&key);
            let entries:[vk::SpecializationMapEntry;3]=std::array::from_fn(|i|vk::SpecializationMapEntry::default()
                .constant_id(i as u32).offset((i*4) as u32).size(4));
            let data:Vec<u8>=constants.iter().flat_map(|v|v.to_ne_bytes()).collect();
            let specialization=vk::SpecializationInfo::default().map_entries(&entries).data(&data);
            let stage=vk::PipelineShaderStageCreateInfo::default().stage(vk::ShaderStageFlags::COMPUTE).module(shader).name(c"main")
                .specialization_info(&specialization);
            let info=[vk::ComputePipelineCreateInfo::default().stage(stage).layout(c.pipeline_layout)];
            let result=match d.create_compute_pipelines(pipeline_cache,&info,None){
                Err((partial,e)) if pipeline_cache!=vk::PipelineCache::null()&&
                    matches!(e,vk::Result::ERROR_OUT_OF_DEVICE_MEMORY|vk::Result::ERROR_OUT_OF_HOST_MEMORY)=>{
                    for p in partial{d.destroy_pipeline(p,None);}
                    // Drop the optional cache before one ordinary retry.
                    // Do not retry device loss or any unrelated error.
                    cache.disable_pipeline_cache();
                    d.create_compute_pipelines(vk::PipelineCache::null(),&info,None)
                },
                result=>result,
            };
            d.destroy_shader_module(shader,None);
            c.pipeline=match result{
                Ok(p)=>p[0],Err((partial,e))=>{for p in partial{d.destroy_pipeline(p,None);}return Err(core.vk_error(e));}
            };
        }
        Ok(c)
    }
}
// AHardwareBuffer_getId (API 31) identifies the allocation across wrappers.
// Resolve it dynamically so the native library still loads on API 29/30.
// If unavailable, never retain a decoder image in the idle pool and
// serialize source conversions (not output consumers) on older systems.
type GetBufferId=unsafe extern "C" fn(*const c_void,*mut u64)->i32;
#[derive(Clone,Copy,PartialEq,Eq)]
enum SourceIdentity{Stable(u64),Wrapper(usize)}
fn resolve_buffer_id()->Option<GetBufferId>{
    let symbol=unsafe{libc::dlsym(libc::RTLD_DEFAULT,c"AHardwareBuffer_getId".as_ptr())};
    if symbol.is_null(){None}else{Some(unsafe{std::mem::transmute::<*mut c_void,GetBufferId>(symbol)})}
}
#[derive(Clone,Copy,PartialEq,Eq)]
struct SourceKey{
    identity:SourceIdentity,width:u32,height:u32,format:u32,usage:u64,stride:u32,
    bytes:u64,memory_bits:u32,converter:ConverterKey,
}
#[derive(Clone,Copy,PartialEq,Eq)]
enum ImageKey{
    Source(SourceKey),
    Output{width:u32,height:u32,format:i32},
}
// Holds an allocation reference, NOT a decoder-picture lease. A new picture
// always arrives with its own acquire fence and producer-return contract.
struct CachedImage{
    device:ash::Device,buffer:usize,image:vk::Image,memory:vk::DeviceMemory,
    view:vk::ImageView,converter:Option<Arc<Converter>>,
    bytes:u64,
}
impl CachedImage{
    fn take_handles(&mut self)->(vk::Image,vk::DeviceMemory,vk::ImageView){
        (std::mem::replace(&mut self.image,vk::Image::null()),
         std::mem::replace(&mut self.memory,vk::DeviceMemory::null()),
         std::mem::replace(&mut self.view,vk::ImageView::null()))
    }
}
impl Drop for CachedImage{
    fn drop(&mut self){unsafe{
        self.device.destroy_image_view(self.view,None);
        self.device.destroy_image(self.image,None);
        self.device.free_memory(self.memory,None);
        if self.buffer!=0{AHardwareBuffer_release(self.buffer as *mut c_void);}
        // The converter Arc is dropped only after its dependent view.
    }}
}
struct Resources{
    idle:IdlePool<ImageKey,CachedImage>,
    active:ActiveBudget<SourceIdentity>,
    cache_pressure_target:u64,
}
// Conventional VkFormat and Android externalFormat features are independent.
// This cache is only for the three explicit raw 4:2:0 source formats.
const RAW_SOURCE_FORMATS:[vk::Format;3]=[
    vk::Format::G8_B8R8_2PLANE_420_UNORM,
    vk::Format::G8_B8_R8_3PLANE_420_UNORM,
    vk::Format::G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16,
];
#[derive(Clone,Copy)]
struct RawFormatCaps{
    features:vk::FormatFeatureFlags,
    max_width:u32,max_height:u32,descriptors:u32,
}
// Distinguish a definitive format/usage rejection from transient driver
// errors. Only the former is stable for the physical-device generation.
#[derive(Clone,Copy)]
enum RawFormatProbe{Unknown,Unsupported,Supported(RawFormatCaps)}
impl RawFormatProbe{
    fn get(&mut self,query:impl FnOnce()->std::result::Result<Option<RawFormatCaps>,vk::Result>)
        ->std::result::Result<Option<RawFormatCaps>,vk::Result>{
        match *self{
            Self::Supported(caps)=>return Ok(Some(caps)),
            Self::Unsupported=>return Ok(None),
            Self::Unknown=>{},
        }
        let result=match query(){
            Err(vk::Result::ERROR_FORMAT_NOT_SUPPORTED)=>None,
            Ok(caps)=>caps,
            Err(e)=>return Err(e),
        };
        *self=result.map_or(Self::Unsupported,Self::Supported);
        Ok(result)
    }
}
fn combined_sampler_slots(limits:&vk::PhysicalDeviceLimits)->u32{
    limits.max_per_stage_descriptor_samplers
        .min(limits.max_per_stage_descriptor_sampled_images)
        .min(limits.max_descriptor_set_samplers)
        .min(limits.max_descriptor_set_sampled_images).min(64)
}
impl RawFormatCaps{
    fn supports(self,width:u32,height:u32,x:vk::ChromaLocation,y:vk::ChromaLocation,slots:u32)->bool{
        let chroma=|loc|match loc{
            vk::ChromaLocation::MIDPOINT=>self.features.contains(vk::FormatFeatureFlags::MIDPOINT_CHROMA_SAMPLES),
            vk::ChromaLocation::COSITED_EVEN=>self.features.contains(vk::FormatFeatureFlags::COSITED_CHROMA_SAMPLES),
            _=>false,
        };
        width>0&&height>0&&width<=self.max_width&&height<=self.max_height&&
            self.features.contains(vk::FormatFeatureFlags::SAMPLED_IMAGE)&&chroma(x)&&chroma(y)&&
            self.descriptors>0&&self.descriptors<=slots
    }
}
struct Core{
    instance:ash::Instance,physical:vk::PhysicalDevice,
    raw_source_caps:Mutex<[RawFormatProbe;RAW_SOURCE_FORMATS.len()]>,
    device:ash::Device,
    ahb:ash::android::external_memory_android_hardware_buffer::Device,
    fd:ash::khr::external_semaphore_fd::Device,
    memory:OrdinaryMemoryTypes,
    limits:vk::PhysicalDeviceLimits,high_supported:bool,raw8_supported:bool,raw10_supported:bool,
    queue:vk::Queue,family:u32,
    in_flight:AtomicU32,max_jobs:AtomicU32,idle_commands:Mutex<Vec<ImportCommands>>,
    converters:Mutex<ConverterCache>,
    resources:Mutex<Resources>,get_buffer_id:Option<GetBufferId>,
    lost:AtomicBool,
    /// Optional caller queue lock, taken only around vkQueueSubmit. Unset: the
    /// caller holds its queue lock around the whole submit call (original contract).
    queue_lock:std::sync::OnceLock<QueueLock>,
}
/// The player's lock for the shared queue (FFmpeg's lock_queue for the importer's
/// family/index). Import, cache work, recording and the SYNC_FD export only touch
/// objects owned by the job, so the renderer no longer waits for them.
#[derive(Clone,Copy)]
struct QueueLock{ctx:*mut c_void,lock:unsafe extern "C" fn(*mut c_void),unlock:unsafe extern "C" fn(*mut c_void)}
// The caller guarantees ctx and both functions for the importer's lifetime and
// that they may be called from any submitting thread.
unsafe impl Send for QueueLock{}
unsafe impl Sync for QueueLock{}
struct QueueGuard(QueueLock);
impl QueueLock{
    fn hold(self)->QueueGuard{unsafe{(self.lock)(self.ctx)};QueueGuard(self)}
}
impl Drop for QueueGuard{
    fn drop(&mut self){unsafe{(self.0.unlock)(self.0.ctx)}}
}
impl Core{
    fn raw_source_capabilities(&self,format:vk::Format)->Result<RawFormatCaps>{
        let index=RAW_SOURCE_FORMATS.iter().position(|&f|f==format).ok_or("unsupported raw source format")?;
        let mut cache=self.raw_source_caps.lock().unwrap_or_else(|e|e.into_inner());
        if self.lost.load(Ordering::Acquire){return Err("AHB device generation lost".into());}
        cache[index].get(||{
            let mut external_info=vk::PhysicalDeviceExternalImageFormatInfo::default().handle_type(MEMORY);
            let info=vk::PhysicalDeviceImageFormatInfo2::default().format(format)
                .ty(vk::ImageType::TYPE_2D).tiling(vk::ImageTiling::OPTIMAL)
                .usage(vk::ImageUsageFlags::SAMPLED).push_next(&mut external_info);
            let mut external=vk::ExternalImageFormatProperties::default();
            let mut conversion=vk::SamplerYcbcrConversionImageFormatProperties::default();
            let image_props={
                let mut props=vk::ImageFormatProperties2::default().push_next(&mut external).push_next(&mut conversion);
                unsafe{self.instance.get_physical_device_image_format_properties2(self.physical,&info,&mut props)}
                    ?;
                props.image_format_properties
            };
            let memory=external.external_memory_properties;
            if !memory.external_memory_features.contains(vk::ExternalMemoryFeatureFlags::IMPORTABLE)||
                !memory.compatible_handle_types.contains(MEMORY)||
                !image_props.sample_counts.contains(vk::SampleCountFlags::TYPE_1)||
                image_props.max_mip_levels<1||image_props.max_array_layers<1||image_props.max_extent.depth<1{
                return Ok(None);
            }
            let features=unsafe{self.instance.get_physical_device_format_properties(self.physical,format)}
                .optimal_tiling_features;
            let caps=RawFormatCaps{features,max_width:image_props.max_extent.width,
                max_height:image_props.max_extent.height,descriptors:conversion.combined_image_sampler_descriptor_count};
            Ok(Some(caps))
        }).map_err(|e|self.vk_error(e))?.ok_or_else(||"raw AHB image import unsupported".into())
    }
    fn vk_error(&self,e:vk::Result)->String{
        if e==vk::Result::ERROR_DEVICE_LOST{self.lost.store(true,Ordering::Release);}
        err(e)
    }
    fn source_identity(&self,buffer:*mut c_void)->Result<SourceIdentity>{
        let Some(get_id)=self.get_buffer_id else{return Ok(SourceIdentity::Wrapper(buffer as usize));};
        let mut id=0;
        if unsafe{get_id(buffer.cast_const(),&mut id)}!=0{
            // A present-but-failing ID provider must not mix pointer-only
            // identities with stable identities in the same generation.
            return Err("AHB allocation identity unavailable".into());
        }
        Ok(SourceIdentity::Stable(id))
    }
    fn claim_source(&self,identity:SourceIdentity)->Result<()>{
        let mut resources=self.resources.lock().unwrap_or_else(|e|e.into_inner());
        if self.lost.load(Ordering::Acquire){return Err("AHB device generation lost".into());}
        let exclusive=matches!(identity,SourceIdentity::Wrapper(_));
        if !resources.active.claim(identity,exclusive){return Err(ERR_SOURCE_BUSY.into());}
        Ok(())
    }
    fn take_image(&self,key:&ImageKey)->Option<CachedImage>{
        let mut resources=self.resources.lock().unwrap_or_else(|e|e.into_inner());
        if self.lost.load(Ordering::Acquire){return None;}
        if let ImageKey::Source(source)=key{
            // A changed conversion contract cannot leave a second VkImage
            // import of the same physical allocation in the idle cache.
            resources.idle.remove_matching(|candidate|matches!(candidate,
                ImageKey::Source(old) if old.identity==source.identity && old!=source));
            if !matches!(source.identity,SourceIdentity::Stable(_)){return None;}
        }
        let cached=resources.idle.take(key)?;
        // Transfer accounted bytes from the idle cache to the active ledger
        // under one lock. No fresh allocation occurs on a hit.
        if !resources.active.reserve(cached.bytes){drop(cached);return None;}
        Some(cached)
    }
    fn reserve_image(&self,bytes:u64)->Result<()>{
        let mut resources=self.resources.lock().unwrap_or_else(|e|e.into_inner());
        if self.lost.load(Ordering::Acquire){return Err("AHB device generation lost".into());}
        if !resources.active.reserve(bytes){return Err(ERR_IMAGE_BUDGET.into());}
        let remaining=resources.active.cache_headroom(resources.cache_pressure_target);
        resources.idle.trim_bytes(remaining);
        Ok(())
    }
    fn cache_image(&self,key:ImageKey,image:CachedImage){
        let mut resources=self.resources.lock().unwrap_or_else(|e|e.into_inner());
        // Ownership and accounting move together; if the cache rejects an
        // entry, its allocation is destroyed under the same lock.
        resources.active.release(image.bytes);
        let remaining=resources.active.cache_headroom(resources.cache_pressure_target);
        if !self.lost.load(Ordering::Acquire)&&image.bytes<=remaining{
            resources.idle.insert(key,image.bytes,image,matches!(key,ImageKey::Source(_)));
            resources.idle.trim_bytes(remaining);
        }else{drop(image);}
    }
    fn release_images(&self,source_bytes:u64,output_bytes:u64,identity:Option<SourceIdentity>){
        let mut resources=self.resources.lock().unwrap_or_else(|e|e.into_inner());
        resources.active.release(source_bytes);
        resources.active.release(output_bytes);
        if let Some(identity)=identity{resources.active.unclaim(&identity);}
    }
    // Free only already-retired idle images and retry at most once. Keep the
    // original fallback/error path when no idle allocation can be released.
    unsafe fn allocate_image_memory(&self,info:&vk::MemoryAllocateInfo<'_>)->Result<vk::DeviceMemory>{
        match unsafe{self.device.allocate_memory(info,None)}{
            Ok(memory)=>Ok(memory),
            Err(e) if matches!(e,vk::Result::ERROR_OUT_OF_DEVICE_MEMORY|vk::Result::ERROR_OUT_OF_HOST_MEMORY)=>{
                let cleared=self.resources.lock().unwrap_or_else(|e|e.into_inner()).idle.clear();
                if !cleared || self.lost.load(Ordering::Acquire){return Err(self.vk_error(e));}
                unsafe{self.device.allocate_memory(info,None)}.map_err(|e|self.vk_error(e))
            }
            Err(e)=>Err(self.vk_error(e)),
        }
    }
    /// Reuse immutable objects by exact key. Serialize cold builds and
    /// driver-cache use; warm hits only touch a bounded four-entry LRU.
    /// Eviction releases only the cache Arc, not active image/job owners.
    fn converter(&self,key:ConverterKey)->Result<Arc<Converter>>{
        let mut cache=self.converters.lock().unwrap_or_else(|e|e.into_inner());
        if self.lost.load(Ordering::Acquire){return Err("AHB device generation lost".into());}
        if let Some(found)=touch_recent(&mut cache.entries,&key){return Ok(found);}
        let created=Arc::new(Converter::new(self,key,&mut cache)?);
        log_info(&converter_description(&key));
        if cache.entries.len()>=MAX_CONVERTERS{cache.entries.remove(0);}
        cache.entries.push((key,created.clone()));
        Ok(created)
    }
}
pub struct Importer(Arc<Core>);
impl Importer{
    pub(crate) fn device_lost(&self)->bool{self.0.lost.load(Ordering::Acquire)}
    pub(crate) fn mark_device_lost(&self){self.0.lost.store(true,Ordering::Release);}
    pub(crate) fn enable_extended_budget(&self){
        if self.0.in_flight.load(Ordering::Acquire)==0{self.0.max_jobs.store(8,Ordering::Release);}
    }
}
fn valid_source_format(mode:u32,ahb:u32,format:vk::Format,model:vk::SamplerYcbcrModelConversion,range:vk::SamplerYcbcrRange)->bool{
    let p010=format==vk::Format::G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16;
    match mode{
        0=>ahb!=0x36 && !p010,
        4|6=>ahb==0x36 && p010 && model==vk::SamplerYcbcrModelConversion::YCBCR_2020 &&
            range==if mode==6{vk::SamplerYcbcrRange::ITU_FULL}else{vk::SamplerYcbcrRange::ITU_NARROW},
        // 0x11 NV21 (MediaTek): same 2-plane 4:2:0 storage; the driver's suggested
        // component mapping restores Cb/Cr order (applied in import for raw planes).
        8=>matches!(ahb,0x11|0x23) && matches!(format,vk::Format::G8_B8R8_2PLANE_420_UNORM|vk::Format::G8_B8_R8_3PLANE_420_UNORM),
        10=>ahb==0x36 && p010,
        _=>false,
    }
}
#[cfg(test)]
#[test]
fn raw_format_probe_caches_only_definitive_device_results(){
    use std::cell::Cell;
    let calls=Cell::new(0);
    let mut probe=RawFormatProbe::Unknown;
    for error in [vk::Result::ERROR_OUT_OF_HOST_MEMORY,vk::Result::ERROR_OUT_OF_DEVICE_MEMORY,vk::Result::ERROR_DEVICE_LOST]{
        assert!(matches!(probe.get(||{calls.set(calls.get()+1);Err(error)}),Err(e) if e==error));
    }
    assert!(matches!(probe,RawFormatProbe::Unknown));
    assert!(probe.get(||{calls.set(calls.get()+1);Err(vk::Result::ERROR_FORMAT_NOT_SUPPORTED)}).unwrap().is_none());
    for _ in 0..100{assert!(probe.get(||panic!("immutable rejection must be cached")).unwrap().is_none());}
    assert_eq!(calls.get(),4);
    let mut probe=RawFormatProbe::Unknown;
    assert!(probe.get(||Ok(None)).unwrap().is_none());
    assert!(probe.get(||panic!("nonimportable tuple must be cached")).unwrap().is_none());
    let mut replacement=RawFormatProbe::Unknown;
    let caps=RawFormatCaps{features:vk::FormatFeatureFlags::SAMPLED_IMAGE,
        max_width:4096,max_height:2160,descriptors:3};
    assert_eq!(replacement.get(||Ok(Some(caps))).unwrap().unwrap().descriptors,3);
    for _ in 0..100{
        assert_eq!(replacement.get(||panic!("supported tuple must be cached")).unwrap().unwrap().max_width,4096);
    }
}
#[cfg(test)]
#[test]
fn raw_image_preflight_checks_exact_format_limits_and_expanded_descriptors(){
    let features=vk::FormatFeatureFlags::SAMPLED_IMAGE|vk::FormatFeatureFlags::MIDPOINT_CHROMA_SAMPLES;
    let caps=RawFormatCaps{features,max_width:4096,max_height:2160,descriptors:3};
    let m=vk::ChromaLocation::MIDPOINT;
    let c=vk::ChromaLocation::COSITED_EVEN;
    assert!(caps.supports(4096,2160,m,m,3));
    assert!(!caps.supports(4097,2160,m,m,3));
    assert!(!caps.supports(4096,2161,m,m,3));
    assert!(!caps.supports(0,2160,m,m,3));
    assert!(!caps.supports(4096,2160,m,c,3));
    assert!(!caps.supports(4096,2160,c,m,3));
    assert!(!caps.supports(4096,2160,m,m,2));
    assert!(!RawFormatCaps{descriptors:0,..caps}.supports(4096,2160,m,m,3));
    assert!(!RawFormatCaps{features:vk::FormatFeatureFlags::MIDPOINT_CHROMA_SAMPLES,..caps}.supports(4096,2160,m,m,3));
    assert!(RawFormatCaps{features:features|vk::FormatFeatureFlags::COSITED_CHROMA_SAMPLES,..caps}.supports(4096,2160,m,c,3));
    let limits=vk::PhysicalDeviceLimits{max_per_stage_descriptor_samplers:96,
        max_per_stage_descriptor_sampled_images:80,max_descriptor_set_samplers:48,
        max_descriptor_set_sampled_images:32,..Default::default()};
    assert_eq!(combined_sampler_slots(&limits),32);
    assert_eq!(combined_sampler_slots(&vk::PhysicalDeviceLimits{max_descriptor_set_sampled_images:0,..limits}),0);
    assert_eq!(combined_sampler_slots(&vk::PhysicalDeviceLimits{max_descriptor_set_samplers:96,
        max_descriptor_set_sampled_images:96,..limits}),64);
}
#[cfg(test)]
#[test]
fn explicit_p010_requires_matching_storage_matrix_and_range(){
    let p=vk::Format::G10X6_B10X6R10X6_2PLANE_420_UNORM_3PACK16;
    let m=vk::SamplerYcbcrModelConversion::YCBCR_2020;
    let n=vk::SamplerYcbcrRange::ITU_NARROW;
    let f=vk::SamplerYcbcrRange::ITU_FULL;
    assert!(valid_source_format(4,0x36,p,m,n));
    assert!(valid_source_format(6,0x36,p,m,f));
    assert!(!valid_source_format(4,0x36,p,m,f));
    assert!(!valid_source_format(4,0x22,p,m,n));
    assert!(!valid_source_format(4,0x36,vk::Format::UNDEFINED,m,n));
    assert!(!valid_source_format(4,0x36,p,vk::SamplerYcbcrModelConversion::YCBCR_709,n));
    assert!(!valid_source_format(0,0x36,p,m,n));
    assert!(!valid_source_format(0,0x22,p,m,n));
    assert!(valid_source_format(0,0x22,vk::Format::UNDEFINED,m,n));
    assert!(valid_source_format(8,0x23,vk::Format::G8_B8R8_2PLANE_420_UNORM,m,n));
    assert!(valid_source_format(8,0x23,vk::Format::G8_B8_R8_3PLANE_420_UNORM,m,n));
    assert!(!valid_source_format(8,0x22,vk::Format::UNDEFINED,m,n));
    assert!(valid_source_format(10,0x36,p,m,n));
    assert!(!valid_source_format(10,0x22,p,m,n));
}

/// The extension list and feature flag are the ACTUALLY ENABLED device
/// configuration supplied by the device owner, not merely advertised caps.
unsafe fn make_importer(instance:vk::Instance,physical:vk::PhysicalDevice,device:vk::Device,
    get_proc:vk::PFN_vkGetInstanceProcAddr,queue:vk::Queue,family:u32,
    enabled:*const *const c_char,count:u32,ycbcr_enabled:u32)->Result<Importer>{
    if instance==vk::Instance::null() || physical==vk::PhysicalDevice::null()
        || device==vk::Device::null() || queue==vk::Queue::null()
        || enabled.is_null() || count==0 || count>512 || ycbcr_enabled!=1
    {return Err("invalid device contract".into());}
    let names=unsafe{std::slice::from_raw_parts(enabled,count as usize)};
    for required in [c"VK_ANDROID_external_memory_android_hardware_buffer",
        c"VK_EXT_queue_family_foreign",c"VK_KHR_external_semaphore_fd"]{
        if !names.iter().any(|&p|!p.is_null()&&unsafe{CStr::from_ptr(p)}==required){
            return Err("required extension not enabled".into());
        }
    }
    let static_fn=ash::StaticFn{get_instance_proc_addr:get_proc};
    let instance=unsafe{ash::Instance::load(&static_fn,instance)};
    let properties=unsafe{instance.get_physical_device_properties(physical)};
    if properties.api_version<vk::API_VERSION_1_1{return Err("Vulkan 1.1 required".into());}
    let queues=unsafe{instance.get_physical_device_queue_family_properties(physical)};
    if !queues.get(family as usize).is_some_and(|q|q.queue_count>0&&q.queue_flags.contains(vk::QueueFlags::COMPUTE)){
        return Err("compute queue required".into());
    }
    let mut conversion=vk::PhysicalDeviceSamplerYcbcrConversionFeatures::default();
    let mut features=vk::PhysicalDeviceFeatures2::default().push_next(&mut conversion);
    unsafe{instance.get_physical_device_features2(physical,&mut features)};
    let extended=features.features.shader_storage_image_extended_formats!=0;
    if conversion.sampler_ycbcr_conversion==0{return Err("YCbCr conversion unavailable".into());}
    let mut semaphore=vk::ExternalSemaphoreProperties::default();
    unsafe{instance.get_physical_device_external_semaphore_properties(physical,
        &vk::PhysicalDeviceExternalSemaphoreInfo::default().handle_type(HANDLE),&mut semaphore)};
    if !semaphore.external_semaphore_features.contains(
        vk::ExternalSemaphoreFeatureFlags::IMPORTABLE|vk::ExternalSemaphoreFeatureFlags::EXPORTABLE){
        return Err("sync_file semaphore interop unavailable".into());
    }
    let format=unsafe{instance.get_physical_device_format_properties(physical,vk::Format::R8G8B8A8_UNORM)};
    if !format.optimal_tiling_features.contains(vk::FormatFeatureFlags::STORAGE_IMAGE|vk::FormatFeatureFlags::SAMPLED_IMAGE){
        return Err("RGBA storage/sampling unavailable".into());
    }
    // Never call a generated ash fallback stub for a missing extension.
    for name in [c"vkGetAndroidHardwareBufferPropertiesANDROID",c"vkImportSemaphoreFdKHR",c"vkGetSemaphoreFdKHR",
        c"vkCreateSamplerYcbcrConversion",c"vkDestroySamplerYcbcrConversion"]{
        if unsafe{instance.get_device_proc_addr(device,name.as_ptr())}.is_none(){
            return Err("required device entry point missing".into());
        }
    }
    let high_supported=unsafe{instance.get_physical_device_format_properties(physical,vk::Format::R16G16B16A16_SFLOAT)}
        .optimal_tiling_features.contains(vk::FormatFeatureFlags::STORAGE_IMAGE|vk::FormatFeatureFlags::SAMPLED_IMAGE);
    let storage=|format| unsafe{instance.get_physical_device_format_properties(physical,format)}
        .optimal_tiling_features.contains(vk::FormatFeatureFlags::STORAGE_IMAGE|vk::FormatFeatureFlags::SAMPLED_IMAGE);
    let raw8_supported=extended&&storage(vk::Format::R8_UNORM)&&storage(vk::Format::R8G8_UNORM);
    let raw10_supported=extended&&storage(vk::Format::R16_UNORM)&&storage(vk::Format::R16G16_UNORM);
    let d=unsafe{ash::Device::load(instance.fp_v1_0(),device)};
    let ahb=ash::android::external_memory_android_hardware_buffer::Device::new(&instance,&d);
    let fd=ash::khr::external_semaphore_fd::Device::new(&instance,&d);
    let memory_properties=unsafe{instance.get_physical_device_memory_properties(physical)};
    let resources=Mutex::new(Resources{
        idle:IdlePool::new(MAX_IDLE_IMAGES,idle_image_budget(&memory_properties)),
        // Checked accounting only. The original active job/claim limits
        // and actual driver allocation results remain the admission gates.
        active:ActiveBudget::new(8,u64::MAX),
        cache_pressure_target:cache_pressure_target(&memory_properties),
    });
    let memory=OrdinaryMemoryTypes::new(&memory_properties);
    let converters=Mutex::new(ConverterCache::new(d.clone()));
    Ok(Importer(Arc::new(Core{instance,physical,raw_source_caps:Mutex::new([RawFormatProbe::Unknown;RAW_SOURCE_FORMATS.len()]),device:d,ahb,fd,memory,limits:properties.limits,high_supported,raw8_supported,raw10_supported,queue,family,in_flight:AtomicU32::new(0),max_jobs:AtomicU32::new(MAX_JOBS),idle_commands:Mutex::new(Vec::new()),
        converters,resources,get_buffer_id:resolve_buffer_id(),lost:AtomicBool::new(false),queue_lock:std::sync::OnceLock::new()})))
}

/// Borrowed player-owned storage image. The caller locks the AVVkFrame,
/// submits on the configured queue, and retains its image/view until this
/// job retires. Timeline semaphore is waited at value and signaled at +1.
#[repr(C)]
#[derive(Clone,Copy)]
pub struct Destination{
    image:vk::Image,view:vk::ImageView,semaphore:vk::Semaphore,
    value:u64,layout:vk::ImageLayout,family:u32,width:u32,height:u32,
}
impl Destination{
    fn valid(self,core:&Core,info:FrameInfo)->bool{
        self.image!=vk::Image::null()&&self.view!=vk::ImageView::null()
            &&self.semaphore!=vk::Semaphore::null()&&self.value<u64::MAX
            &&matches!(self.layout,vk::ImageLayout::UNDEFINED|vk::ImageLayout::GENERAL|vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL
                |vk::ImageLayout::TRANSFER_SRC_OPTIMAL|vk::ImageLayout::TRANSFER_DST_OPTIMAL)
            &&(self.family==vk::QUEUE_FAMILY_IGNORED||self.family==core.family)
            &&(self.width,self.height)==(info.width,info.height)
    }
    /// RGB destinations may also be exactly half the visible picture (2x2 averaged).
    fn half(self,info:FrameInfo)->bool{
        (self.width,self.height)==(info.width/2,info.height/2)&&info.width%2==0&&info.height%2==0
    }
}
pub struct Job{
    core:Arc<Core>,info:FrameInfo,mode:u32,chroma_siting:u32,colour:StreamColour,
    buffer:*mut c_void,source:vk::Image,source_memory:vk::DeviceMemory,source_view:vk::ImageView,
    // Keep conversion alive through source-view destruction and GPU retirement.
    converter:Option<Arc<Converter>>,
    source_key:Option<SourceKey>,source_identity:Option<SourceIdentity>,source_bytes:u64,
    output:vk::Image,output_memory:vk::DeviceMemory,output_view:vk::ImageView,output_bytes:u64,
    destination:Option<Destination>,chroma:Option<Destination>,
    pool:vk::DescriptorPool,commands:vk::CommandPool,cmd:vk::CommandBuffer,fence:vk::Fence,
    set:vk::DescriptorSet,descriptor_owner:Option<Arc<Converter>>,
    wait:vk::Semaphore,signal:vk::Semaphore,wait_active:bool,signal_exported:bool,
    frame:Option<Box<Frame>>,completed:bool,recyclable:bool,commands_reset:bool,
    /// RGB destination is half the visible size (2x2 averaged by the conversion).
    half_output:bool,
    consumers:AtomicU32,
}
impl Drop for Job{
    fn drop(&mut self){
        // Construction failure (never submitted) or confirmed completion.
        // On failed release-fence export keep the AImage until this point.
        if self.completed{
            if let Some(frame)=self.frame.as_mut(){frame.return_after_gpu(-1);}
        }
        // If a device is lost before its acquire wait completes, Frame's
        // Drop returns the original producer fence rather than -1.
        let can_cache=self.recyclable && self.reset_conversion_commands();
        if can_cache{
            let d=&self.core.device;
            let mut idle=self.core.idle_commands.lock().unwrap_or_else(|e|e.into_inner());
            if !self.core.lost.load(Ordering::Acquire)&&idle.len()<self.core.max_jobs.load(Ordering::Acquire) as usize{
                idle.push(ImportCommands{device:d.clone(),pool:std::mem::replace(&mut self.commands,vk::CommandPool::null()),
                    cmd:self.cmd,fence:std::mem::replace(&mut self.fence,vk::Fence::null()),
                    descriptors:std::mem::replace(&mut self.pool,vk::DescriptorPool::null()),
                    set:std::mem::replace(&mut self.set,vk::DescriptorSet::null()),
                    descriptor_owner:self.descriptor_owner.take(),
                    wait:std::mem::replace(&mut self.wait,vk::Semaphore::null()),
                    // Failed or missing export may leave a signaled payload.
                    // Destroy that semaphore rather than returning it idle.
                    signal:if self.signal_exported{
                        std::mem::replace(&mut self.signal,vk::Semaphore::null())
                    }else{vk::Semaphore::null()}});
            }
        }
        // Destroy remaining command/descriptor objects before dropping
        // their immutable sampler owner. Cached sets may contain undefined
        // image descriptors, but are never used before a full rewrite.
        unsafe{
            let d=&self.core.device;
            d.destroy_command_pool(self.commands,None);
            d.destroy_descriptor_pool(self.pool,None);
        }
        self.descriptor_owner.take();
        self.retire_source_resources(can_cache);
        let d=&self.core.device;
        if can_cache && self.destination.is_none() && self.output_bytes!=0{
            let key=ImageKey::Output{width:self.info.width,height:self.info.height,format:self.output_format().as_raw()};
            let image=CachedImage{device:d.clone(),buffer:0,
                image:std::mem::replace(&mut self.output,vk::Image::null()),
                memory:std::mem::replace(&mut self.output_memory,vk::DeviceMemory::null()),
                view:std::mem::replace(&mut self.output_view,vk::ImageView::null()),
                converter:None,bytes:std::mem::take(&mut self.output_bytes)};
            self.core.cache_image(key,image);
        }
        unsafe{
            if self.destination.is_none(){
                d.destroy_image_view(self.output_view,None);
                d.destroy_image(self.output,None);
                d.free_memory(self.output_memory,None);
            }
            d.destroy_semaphore(self.wait,None);d.destroy_semaphore(self.signal,None);
            d.destroy_fence(self.fence,None);
        }
        self.core.release_images(0,self.output_bytes,None);
        self.core.in_flight.fetch_sub(1,Ordering::AcqRel);
    }
}
impl Job{
    // Reset only the conversion's command pool, never its fence. The
    // retired descriptor set can survive destruction of referenced image
    // views (their descriptors become undefined). Keep its immutable
    // sampler owner until the set/pool is destroyed or reset. Every used
    // binding is overwritten before recording the next command buffer.
    fn reset_conversion_commands(&mut self)->bool{
        if self.core.lost.load(Ordering::Acquire){return false;}
        if self.commands_reset{return true;}
        if self.commands==vk::CommandPool::null()||self.fence==vk::Fence::null(){return false;}
        let d=&self.core.device;
        if let Err(e)=unsafe{d.reset_command_pool(self.commands,vk::CommandPoolResetFlags::empty())}{
            self.core.vk_error(e);return false;
        }
        self.commands_reset=true;
        true
    }
    // Called after command references are reset/destroyed, and either
    // producer completion is proven or the job is being safely discarded.
    // Idle descriptors must be rewritten before their next use.
    // The source is not sampled by resident pairs: only the owned output
    // remains live for those consumers.
    fn retire_source_resources(&mut self,recycle:bool){
        let key=self.source_key.take();
        let identity=self.source_identity.take();
        let d=&self.core.device;
        if recycle && !self.core.lost.load(Ordering::Acquire){
            if let Some(key)=key.filter(|key|matches!(key.identity,SourceIdentity::Stable(_))){
                let image=CachedImage{device:d.clone(),buffer:std::mem::replace(&mut self.buffer,ptr::null_mut()) as usize,
                    image:std::mem::replace(&mut self.source,vk::Image::null()),
                    memory:std::mem::replace(&mut self.source_memory,vk::DeviceMemory::null()),
                    view:std::mem::replace(&mut self.source_view,vk::ImageView::null()),
                    converter:self.converter.take(),bytes:std::mem::take(&mut self.source_bytes)};
                self.core.cache_image(ImageKey::Source(key),image);
            }
        }
        unsafe{
            d.destroy_image_view(std::mem::replace(&mut self.source_view,vk::ImageView::null()),None);
            d.destroy_image(std::mem::replace(&mut self.source,vk::Image::null()),None);
            d.free_memory(std::mem::replace(&mut self.source_memory,vk::DeviceMemory::null()),None);
            if !self.buffer.is_null(){AHardwareBuffer_release(std::mem::replace(&mut self.buffer,ptr::null_mut()));}
        }
        // The source view no longer depends on the converter.
        self.converter.take();
        self.core.release_images(std::mem::take(&mut self.source_bytes),0,identity);
    }
    /// Nonblocking producer retirement. A signaled conversion fence is
    /// sufficient to release the decoder import, not the RGB output.
    /// Keep the fence and output alive until every consumer has retired.
    pub(crate) fn reap_source(&mut self)->i32{
        if self.core.lost.load(Ordering::Acquire){return -1;}
        if !self.completed{
            match unsafe{self.core.device.get_fence_status(self.fence)}{
                Ok(true)=>self.completed=true,
                Ok(false)=>return 0,
                Err(e)=>{self.core.vk_error(e);return -1;},
            }
        }
        if self.source_identity.is_some(){
            if let Some(frame)=self.frame.as_mut(){frame.return_after_gpu(-1);}
            if self.reset_conversion_commands(){self.retire_source_resources(true);}
        }
        1
    }
    fn new(core:Arc<Core>,frame:&Frame,destination:Option<Destination>,chroma:Option<Destination>,mode:u32,chroma_siting:u32,colour:StreamColour)->Result<Self>{
        if core.lost.load(Ordering::Acquire){return Err("AHB device generation lost".into());}
        let info=frame.info;
        let raw=matches!(mode,8|10);
        let half=FrameInfo{width:info.width/2,height:info.height/2,..info};
        let supported=match mode{0=>true,4|6=>core.high_supported,8=>core.raw8_supported,10=>core.raw10_supported,_=>false};
        if !supported || raw && chroma_siting>2 || raw!=chroma.is_some() || raw && destination.is_none()
            || chroma.is_some_and(|uv|!uv.valid(&core,half) ||
                destination.is_some_and(|y|y.image==uv.image || y.view==uv.view || y.semaphore==uv.semaphore))
            || core.limits.max_per_stage_descriptor_storage_images<(if raw{2}else{1})
            || core.limits.max_descriptor_set_storage_images<(if raw{2}else{1})
            || combined_sampler_slots(&core.limits)==0
            || destination.is_some_and(|dst|!dst.valid(&core,info)&&!(!raw&&dst.valid(&core,FrameInfo{width:dst.width,height:dst.height,..info})&&dst.half(info)))
            || frame.buffer.is_null() || info.buffer_width>core.limits.max_image_dimension2_d
            || info.buffer_height>core.limits.max_image_dimension2_d
            || core.limits.max_push_constants_size<32
            || core.limits.max_compute_work_group_invocations<64
            || core.limits.max_compute_work_group_size[0]<8 || core.limits.max_compute_work_group_size[1]<8
            || info.width.div_ceil(8)>core.limits.max_compute_work_group_count[0]
            || info.height.div_ceil(8)>core.limits.max_compute_work_group_count[1]
        {return Err("AHB image/dispatch limits".into());}
        core.in_flight.fetch_update(Ordering::AcqRel,Ordering::Acquire,|n|(n<core.max_jobs.load(Ordering::Acquire)).then_some(n+1))
            .map_err(|_|"AHB outstanding job budget")?;
        let mut j=Self{core,info,mode,chroma_siting,colour,buffer:frame.buffer,source:vk::Image::null(),source_memory:vk::DeviceMemory::null(),
            source_view:vk::ImageView::null(),converter:None,source_key:None,source_identity:None,source_bytes:0,
            output:vk::Image::null(),output_memory:vk::DeviceMemory::null(),output_view:vk::ImageView::null(),output_bytes:0,destination,chroma,
            pool:vk::DescriptorPool::null(),commands:vk::CommandPool::null(),cmd:vk::CommandBuffer::null(),fence:vk::Fence::null(),
            set:vk::DescriptorSet::null(),descriptor_owner:None,
            wait:vk::Semaphore::null(),signal:vk::Semaphore::null(),wait_active:false,signal_exported:false,
            frame:None,completed:false,recyclable:false,commands_reset:false,consumers:AtomicU32::new(0),
            half_output:destination.is_some_and(|dst|!raw&&dst.half(info))};
        let t0=stage_timing::start();
        unsafe{AHardwareBuffer_acquire(j.buffer)};
        let identity=j.core.source_identity(j.buffer)?;
        j.core.claim_source(identity)?;
        j.source_identity=Some(identity);
        let t1=t0.map(|_|std::time::Instant::now());
        j.import()?;
        let t2=t0.map(|_|std::time::Instant::now());
        if let Some(dst)=destination{j.output=dst.image;j.output_view=dst.view;}
        else{j.create_output()?;}
        let t3=t0.map(|_|std::time::Instant::now());
        j.fences(frame.acquire_fd)?;
        if let (Some(t0),Some(t1),Some(t2),Some(t3))=(t0,t1,t2,t3){
            let t4=std::time::Instant::now();
            stage_timing::record_new(t1-t0,t2-t1,t3-t2,t4-t3);
        }
        Ok(j)
    }
    pub(crate) fn picture(&self)->Option<(vk::Device,vk::Queue,u32,u32,vk::ImageView)>{
        // Both internal resident entry points must enforce the same RGB
        // output contract as the public AHB output accessor.
        if self.raw_planes()||self.core.lost.load(Ordering::Acquire)||self.output_view==vk::ImageView::null(){return None;}
        Some((self.core.device.handle(),self.core.queue,self.info.width,self.info.height,self.output_view))
    }
    pub(crate) fn high_depth(&self)->bool{matches!(self.mode,4|6|10)}
    fn raw_planes(&self)->bool{matches!(self.mode,8|10)}
    fn output_format(&self)->vk::Format{if self.high_depth(){vk::Format::R16G16B16A16_SFLOAT}else{vk::Format::R8G8B8A8_UNORM}}
    pub(crate) fn retain_consumer(&self){self.consumers.fetch_add(1,Ordering::AcqRel);}
    pub(crate) fn release_consumer(&self,lost:bool){
        if lost{self.core.lost.store(true,Ordering::Release);}
        self.consumers.fetch_sub(1,Ordering::AcqRel);
    }
    fn import(&mut self)->Result<()>{
        let d=&self.core.device;
        let mut fmt=vk::AndroidHardwareBufferFormatPropertiesANDROID::default();
        let mut props=vk::AndroidHardwareBufferPropertiesANDROID::default().push_next(&mut fmt);
        unsafe{self.core.ahb.get_android_hardware_buffer_properties(self.buffer.cast_const(),&mut props)}.map_err(|e|self.core.vk_error(e))?;
        let (size,bits)=(props.allocation_size,props.memory_type_bits);
        if size==0 || (self.mode==0 && fmt.external_format==0) ||
            (!self.raw_planes() && !fmt.format_features.contains(vk::FormatFeatureFlags::SAMPLED_IMAGE)){
            return Err("AHB external format unavailable".into());
        }
        let mut desc=Desc::default();
        unsafe{AHardwareBuffer_describe(self.buffer,&mut desc);}
        if desc.layers!=1 || desc.usage&(1<<14)!=0 || desc.usage&(1<<8)==0 ||
            (desc.width,desc.height)!=(self.info.buffer_width,self.info.buffer_height) ||
            !valid_source_format(self.mode,desc.format,fmt.format,fmt.suggested_ycbcr_model,fmt.suggested_ycbcr_range){
            return Err(format!("unproven P010 BT2020 external format or incompatible SDR input \
                (mode={} ahb=0x{:x} vk_format={:?} external=0x{:x} model={:?} range={:?} usage=0x{:x} layers={} \
                size={}x{} expected={}x{})",self.mode,desc.format,fmt.format,fmt.external_format,
                fmt.suggested_ycbcr_model,fmt.suggested_ycbcr_range,desc.usage,desc.layers,desc.width,desc.height,
                self.info.buffer_width,self.info.buffer_height));
        }
        if self.raw_planes(){
            let x=if self.chroma_siting==1{vk::ChromaLocation::MIDPOINT}else{vk::ChromaLocation::COSITED_EVEN};
            let y=if self.chroma_siting==2{vk::ChromaLocation::COSITED_EVEN}else{vk::ChromaLocation::MIDPOINT};
            if fmt.suggested_x_chroma_offset!=x || fmt.suggested_y_chroma_offset!=y{
                return Err("unproven decoder chroma siting".into());
            }
            // Query the actual conventional VkFormat, not the unrelated
            // externalFormat's feature bits. All imports still check the
            // individual AHB descriptor, allocation size and memory mask.
            let caps=self.core.raw_source_capabilities(fmt.format)?;
            if !caps.supports(desc.width,desc.height,x,y,combined_sampler_slots(&self.core.limits)){
                return Err("raw AHB format/descriptor limits".into());
            }
        }
        // Reject incompatible memory before cache admission, eviction or
        // allocating an image. The exact AHB mask remains per allocation.
        let index=self.core.memory.prefer_device_local(bits)
            .ok_or("no compatible AHB memory type")?;
        // Use the external-format path even if a conventional VkFormat
        // also exists. Preserve the allocator/decoder's actual format.
        let external=!self.raw_planes() && fmt.external_format!=0;
        let source_format=if external{vk::Format::UNDEFINED}else{fmt.format};
        let raw=self.raw_planes();
        // Raw planes keep identity sampling, except NV21: its second plane stores
        // Cr before Cb, which only the driver's suggested mapping describes.
        let c=if raw && desc.format!=0x11{vk::ComponentMapping::default()}else{fmt.sampler_ycbcr_conversion_components};
        static NV21_LOGGED:std::sync::atomic::AtomicBool=std::sync::atomic::AtomicBool::new(false);
        if desc.format==0x11 && !NV21_LOGGED.swap(true,Ordering::Relaxed){
            crate::mediacodec_reader::log_reject(format!("NV21 AHB import raw={raw} vk_format={:?} components=({:?},{:?},{:?},{:?}) \
                model={:?} range={:?} x={:?} y={:?}",fmt.format,c.r,c.g,c.b,c.a,fmt.suggested_ycbcr_model,
                fmt.suggested_ycbcr_range,fmt.suggested_x_chroma_offset,fmt.suggested_y_chroma_offset));
        }
        // SDR RGB import: the stream's signalled matrix, range and siting win
        // over the driver's suggestion, as on the copy-back route.
        let (model,ycbcr_range,x_offset,y_offset)=if raw{
            (vk::SamplerYcbcrModelConversion::RGB_IDENTITY,vk::SamplerYcbcrRange::ITU_FULL,
                fmt.suggested_x_chroma_offset,fmt.suggested_y_chroma_offset)
        }else if self.mode==0{
            self.colour.resolve(fmt.suggested_ycbcr_model,fmt.suggested_ycbcr_range,
                fmt.suggested_x_chroma_offset,fmt.suggested_y_chroma_offset,fmt.format_features)
        }else{
            (fmt.suggested_ycbcr_model,fmt.suggested_ycbcr_range,fmt.suggested_x_chroma_offset,fmt.suggested_y_chroma_offset)
        };
        let (chroma_filter,sampler_filter)=chroma_filters(fmt.format_features,raw,external,model);
        let converter_key=ConverterKey{
            external_format:if external{fmt.external_format}else{0},format:source_format.as_raw(),
            model:model.as_raw(),range:ycbcr_range.as_raw(),
            components:[c.r.as_raw(),c.g.as_raw(),c.b.as_raw(),c.a.as_raw()],
            x_offset:x_offset.as_raw(),y_offset:y_offset.as_raw(),
            high_depth:self.high_depth(),raw_planes:raw,
            chroma_filter:chroma_filter.as_raw(),sampler_filter:sampler_filter.as_raw(),
            suggested:[fmt.suggested_ycbcr_model.as_raw(),fmt.suggested_ycbcr_range.as_raw(),
                fmt.suggested_x_chroma_offset.as_raw(),fmt.suggested_y_chroma_offset.as_raw()],
        };
        let key=SourceKey{identity:self.source_identity.ok_or("missing source claim")?,width:desc.width,height:desc.height,
            format:desc.format,usage:desc.usage,stride:desc.stride,bytes:size,memory_bits:bits,converter:converter_key};
        let cached_source=self.core.take_image(&ImageKey::Source(key));
        stage_timing::record_cache(cached_source.is_some());
        if let Some(mut cached)=cached_source{
            (self.source,self.source_memory,self.source_view)=cached.take_handles();
            self.converter=cached.converter.take();
            self.source_bytes=cached.bytes;
            self.source_key=Some(key);
            // The new Job already holds its own AHB ref. Dropping cached
            // releases only the old allocation ref, not the current picture.
            return Ok(());
        }
        self.core.reserve_image(size)?;
        self.source_bytes=size;
        let mut ext_format=vk::ExternalFormatANDROID::default().external_format(fmt.external_format);
        let mut ext_memory=vk::ExternalMemoryImageCreateInfo::default().handle_types(MEMORY);
        let mut image=vk::ImageCreateInfo::default().push_next(&mut ext_memory)
            .image_type(vk::ImageType::TYPE_2D).format(source_format)
            .extent(vk::Extent3D{width:self.info.buffer_width,height:self.info.buffer_height,depth:1})
            .mip_levels(1).array_layers(1).samples(vk::SampleCountFlags::TYPE_1)
            .tiling(vk::ImageTiling::OPTIMAL).usage(vk::ImageUsageFlags::SAMPLED)
            .sharing_mode(vk::SharingMode::EXCLUSIVE).initial_layout(vk::ImageLayout::UNDEFINED);
        if external{image=image.push_next(&mut ext_format);}
        unsafe{
            self.source=d.create_image(&image,None).map_err(|e|self.core.vk_error(e))?;
            // AHB allocation size and memory type bits come directly from
            // vkGetAndroidHardwareBufferPropertiesANDROID; no pre-bind
            // vkGetImageMemoryRequirements call on an external image.
            let mut dedicated=vk::MemoryDedicatedAllocateInfo::default().image(self.source);
            let mut import=vk::ImportAndroidHardwareBufferInfoANDROID::default().buffer(self.buffer);
            self.source_memory=self.core.allocate_image_memory(&vk::MemoryAllocateInfo::default().allocation_size(size)
                .memory_type_index(index).push_next(&mut dedicated).push_next(&mut import))?;
            d.bind_image_memory(self.source,self.source_memory,0).map_err(|e|self.core.vk_error(e))?;
            let converter=self.core.converter(converter_key)?;
            let mut attach=vk::SamplerYcbcrConversionInfo::default().conversion(converter.conversion);
            self.converter=Some(converter);
            self.source_view=d.create_image_view(&vk::ImageViewCreateInfo::default().push_next(&mut attach)
                .image(self.source).view_type(vk::ImageViewType::TYPE_2D).format(source_format)
                .subresource_range(range()),None).map_err(|e|self.core.vk_error(e))?;
        }
        self.source_key=Some(key);
        Ok(())
    }
    fn create_output(&mut self)->Result<()>{
        let format=self.output_format();
        let key=ImageKey::Output{width:self.info.width,height:self.info.height,format:format.as_raw()};
        if let Some(mut cached)=self.core.take_image(&key){
            (self.output,self.output_memory,self.output_view)=cached.take_handles();
            self.output_bytes=cached.bytes;
            // A positively retired owned output can discard old contents.
            // The existing UNDEFINED -> GENERAL transition overwrites it.
            return Ok(());
        }
        let d=&self.core.device;
        unsafe{
            self.output=d.create_image(&vk::ImageCreateInfo::default().image_type(vk::ImageType::TYPE_2D)
                .format(format)
                .extent(vk::Extent3D{width:self.info.width,height:self.info.height,depth:1})
                .mip_levels(1).array_layers(1).samples(vk::SampleCountFlags::TYPE_1)
                .tiling(vk::ImageTiling::OPTIMAL).usage(vk::ImageUsageFlags::STORAGE|vk::ImageUsageFlags::SAMPLED)
                .sharing_mode(vk::SharingMode::EXCLUSIVE).initial_layout(vk::ImageLayout::UNDEFINED),None).map_err(|e|self.core.vk_error(e))?;
            let req=d.get_image_memory_requirements(self.output);
            let index=self.core.memory.required(req.memory_type_bits,vk::MemoryPropertyFlags::DEVICE_LOCAL).ok_or("no device-local RGB memory")?;
            self.core.reserve_image(req.size)?;
            self.output_bytes=req.size;
            self.output_memory=self.core.allocate_image_memory(&vk::MemoryAllocateInfo::default().allocation_size(req.size)
                .memory_type_index(index))?;
            d.bind_image_memory(self.output,self.output_memory,0).map_err(|e|self.core.vk_error(e))?;
            self.output_view=d.create_image_view(&vk::ImageViewCreateInfo::default().image(self.output)
                 .view_type(vk::ImageViewType::TYPE_2D).format(format)
                .subresource_range(range()),None).map_err(|e|self.core.vk_error(e))?;
        }
        Ok(())
    }
    fn fences(&mut self,fd:i32)->Result<()>{
        if fd< -1{return Err("invalid acquire fence".into());}
        let mut bundle=ImportCommands::acquire(&self.core)?;
        self.commands=std::mem::replace(&mut bundle.pool,vk::CommandPool::null());
        self.cmd=bundle.cmd;
        self.fence=std::mem::replace(&mut bundle.fence,vk::Fence::null());
        self.pool=std::mem::replace(&mut bundle.descriptors,vk::DescriptorPool::null());
        self.set=std::mem::replace(&mut bundle.set,vk::DescriptorSet::null());
        self.descriptor_owner=bundle.descriptor_owner.take();
        self.wait=std::mem::replace(&mut bundle.wait,vk::Semaphore::null());
        self.signal=std::mem::replace(&mut bundle.signal,vk::Semaphore::null());
        let d=&self.core.device;
        unsafe{
            if fd>=0{
                if self.wait==vk::Semaphore::null(){
                    self.wait=d.create_semaphore(&Default::default(),None).map_err(|e|self.core.vk_error(e))?;
                }
                let duplicate=libc::fcntl(fd,libc::F_DUPFD_CLOEXEC,0);
                if duplicate<0{return Err("could not duplicate acquire sync_file".into());}
                let duplicate=OwnedFd::from_raw_fd(duplicate);
                let import=vk::ImportSemaphoreFdInfoKHR::default().semaphore(self.wait)
                    .flags(vk::SemaphoreImportFlags::TEMPORARY).handle_type(HANDLE).fd(duplicate.as_raw_fd());
                self.core.fd.import_semaphore_fd(&import).map_err(|e|self.core.vk_error(e))?;
                // Vulkan consumes the duplicate only on successful import.
                let _=duplicate.into_raw_fd();
                self.wait_active=true;
            }
            // Ready-only input retains an idle wait handle (if any), but
            // never imports -1 or waits on an unsignaled semaphore.
            if self.signal==vk::Semaphore::null(){
                let mut export=vk::ExportSemaphoreCreateInfo::default().handle_types(HANDLE);
                self.signal=d.create_semaphore(&vk::SemaphoreCreateInfo::default().push_next(&mut export),None).map_err(|e|self.core.vk_error(e))?;
            }
        }
        Ok(())
    }
    fn record_submit(&mut self)->Result<()>{
        if self.core.lost.load(Ordering::Acquire){return Err("AHB device generation lost".into());}
        let d=&self.core.device;
        // A converted external-format descriptor can consume more than
        // one combined sampler slot. Reserve up to the device stage budget
        // (bounded), and fail cleanly if the implementation requires more.
        let slots=combined_sampler_slots(&self.core.limits);
        if slots<1{return Err("combined sampler budget unavailable".into());}
        let sizes=[
            vk::DescriptorPoolSize::default().ty(vk::DescriptorType::COMBINED_IMAGE_SAMPLER).descriptor_count(slots),
            vk::DescriptorPoolSize::default().ty(vk::DescriptorType::STORAGE_IMAGE).descriptor_count(2),
        ];
        let converter=self.converter.clone().ok_or("missing AHB converter")?;
        unsafe{
            // A recycled pool must accommodate both RGB and dual-plane layouts.
            if self.pool==vk::DescriptorPool::null(){
                self.pool=d.create_descriptor_pool(&vk::DescriptorPoolCreateInfo::default().max_sets(1).pool_sizes(&sizes),None).map_err(|e|self.core.vk_error(e))?;
            }
            // Exact Arc identity, not merely equal format keys: a converter
            // rebuilt after LRU eviction has a different immutable sampler.
            let same=self.set!=vk::DescriptorSet::null()&&self.descriptor_owner.as_ref()
                .is_some_and(|owner|Arc::ptr_eq(owner,&converter));
            if !same{
                if self.set!=vk::DescriptorSet::null(){
                    d.reset_descriptor_pool(self.pool,vk::DescriptorPoolResetFlags::empty()).map_err(|e|self.core.vk_error(e))?;
                    self.set=vk::DescriptorSet::null();
                    self.descriptor_owner.take();
                }
                let layouts=[converter.set_layout];
                let allocate=vk::DescriptorSetAllocateInfo::default().descriptor_pool(self.pool).set_layouts(&layouts);
                let mut set=vk::DescriptorSet::null();
                // Retain the sampler even if allocation fails unexpectedly;
                // the destructor destroys the pool before dropping the owner.
                self.descriptor_owner=Some(converter.clone());
                let status=(d.fp_v1_0().allocate_descriptor_sets)(d.handle(),&allocate,&mut set);
                if status!=vk::Result::SUCCESS{return Err(self.core.vk_error(status));}
                if set==vk::DescriptorSet::null(){return Err("AHB descriptor allocation returned null".into());}
                self.set=set;
            }
            let set=self.set;
            let input=[vk::DescriptorImageInfo::default().image_view(self.source_view).image_layout(vk::ImageLayout::GENERAL)];
            let output=[vk::DescriptorImageInfo::default().image_view(self.output_view).image_layout(vk::ImageLayout::GENERAL)];
            let chroma_output=[vk::DescriptorImageInfo::default().image_view(self.chroma.map_or(vk::ImageView::null(),|uv|uv.view)).image_layout(vk::ImageLayout::GENERAL)];
            let writes=[
                vk::WriteDescriptorSet::default().dst_set(set).dst_binding(0)
                    .descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER).image_info(&input),
                vk::WriteDescriptorSet::default().dst_set(set).dst_binding(1)
                    .descriptor_type(vk::DescriptorType::STORAGE_IMAGE).image_info(&output),
                vk::WriteDescriptorSet::default().dst_set(set).dst_binding(2)
                    .descriptor_type(vk::DescriptorType::STORAGE_IMAGE).image_info(&chroma_output),
            ];
            d.update_descriptor_sets(&writes[..if self.raw_planes(){3}else{2}],&[]);
            let cmd=self.cmd;
            d.begin_command_buffer(cmd,&vk::CommandBufferBeginInfo::default().flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT)).map_err(|e|self.core.vk_error(e))?;
            let mut acquire=[
                // AHB content originates outside Vulkan. GENERAL is the
                // preserved external layout; UNDEFINED here discards it.
                vk::ImageMemoryBarrier::default().image(self.source).subresource_range(range())
                    .old_layout(vk::ImageLayout::GENERAL).new_layout(vk::ImageLayout::GENERAL)
                    .src_queue_family_index(vk::QUEUE_FAMILY_FOREIGN_EXT).dst_queue_family_index(self.core.family)
                    .dst_access_mask(vk::AccessFlags::SHADER_READ),
                vk::ImageMemoryBarrier::default().image(self.output).subresource_range(range())
                    .old_layout(self.destination.map_or(vk::ImageLayout::UNDEFINED,|d|d.layout)).new_layout(vk::ImageLayout::GENERAL)
                    .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED).dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                    .dst_access_mask(vk::AccessFlags::SHADER_WRITE),
                vk::ImageMemoryBarrier::default(),
            ];
            let acquire_count=if let Some(uv)=self.chroma{
                acquire[2]=vk::ImageMemoryBarrier::default().image(uv.image).subresource_range(range())
                    .old_layout(uv.layout).new_layout(vk::ImageLayout::GENERAL)
                    .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED).dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                    .dst_access_mask(vk::AccessFlags::SHADER_WRITE);
                3
            }else{2};
            d.cmd_pipeline_barrier(cmd,vk::PipelineStageFlags::TOP_OF_PIPE,vk::PipelineStageFlags::COMPUTE_SHADER,
                vk::DependencyFlags::empty(),&[],&[],&acquire[..acquire_count]);
            d.cmd_bind_pipeline(cmd,vk::PipelineBindPoint::COMPUTE,converter.pipeline);
            d.cmd_bind_descriptor_sets(cmd,vk::PipelineBindPoint::COMPUTE,converter.pipeline_layout,0,&[set],&[]);
            let f=self.info;
            let shift=u32::from(self.half_output);
            let bytes=ahb_push_constants([f.crop_left,f.crop_top,f.width,f.height,f.buffer_width,f.buffer_height,shift,0]);
            d.cmd_push_constants(cmd,converter.pipeline_layout,vk::ShaderStageFlags::COMPUTE,0,&bytes);
            d.cmd_dispatch(cmd,(f.width>>shift).div_ceil(8),(f.height>>shift).div_ceil(8),1);
            let release=[vk::ImageMemoryBarrier::default().image(self.source).subresource_range(range())
                .old_layout(vk::ImageLayout::GENERAL).new_layout(vk::ImageLayout::GENERAL)
                .src_queue_family_index(self.core.family).dst_queue_family_index(vk::QUEUE_FAMILY_FOREIGN_EXT)
                .src_access_mask(vk::AccessFlags::SHADER_READ)];
            d.cmd_pipeline_barrier(cmd,vk::PipelineStageFlags::COMPUTE_SHADER,vk::PipelineStageFlags::BOTTOM_OF_PIPE,
                vk::DependencyFlags::empty(),&[],&[],&release);
            let mut ready=[vk::ImageMemoryBarrier::default().image(self.output).subresource_range(range())
                .old_layout(vk::ImageLayout::GENERAL).new_layout(vk::ImageLayout::GENERAL)
                .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED).dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                .src_access_mask(vk::AccessFlags::SHADER_WRITE).dst_access_mask(vk::AccessFlags::SHADER_READ),
                vk::ImageMemoryBarrier::default()];
            let ready_count=if let Some(uv)=self.chroma{
                ready[1]=vk::ImageMemoryBarrier::default().image(uv.image).subresource_range(range())
                    .old_layout(vk::ImageLayout::GENERAL).new_layout(vk::ImageLayout::GENERAL)
                    .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED).dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                    .src_access_mask(vk::AccessFlags::SHADER_WRITE).dst_access_mask(vk::AccessFlags::SHADER_READ);
                2
            }else{1};
            d.cmd_pipeline_barrier(cmd,vk::PipelineStageFlags::COMPUTE_SHADER,vk::PipelineStageFlags::ALL_COMMANDS,
                vk::DependencyFlags::empty(),&[],&[],&ready[..ready_count]);
            d.end_command_buffer(cmd).map_err(|e|self.core.vk_error(e))?;
            let producer_wait=if self.wait_active{self.wait}else{vk::Semaphore::null()};
            let sync=AhbSubmitSync::new(producer_wait,self.signal,
                self.destination.map(|d|(d.semaphore,d.value)),
                self.chroma.map(|d|(d.semaphore,d.value))).ok_or("AHB timeline value exhausted")?;
            let stages=[vk::PipelineStageFlags::ALL_COMMANDS;3];
            let cmds=[cmd];
            let mut timeline=vk::TimelineSemaphoreSubmitInfo::default()
                .wait_semaphore_values(sync.wait_values()).signal_semaphore_values(sync.signal_values());
            let mut submit=vk::SubmitInfo::default().command_buffers(&cmds).signal_semaphores(sync.signals());
            if !sync.waits().is_empty(){submit=submit.wait_semaphores(sync.waits()).wait_dst_stage_mask(&stages[..sync.waits().len()]);}
            if self.destination.is_some(){submit=submit.push_next(&mut timeline);}
            // External synchronization of this exact queue: the registered lock for the
            // submit alone, otherwise the caller holds it around the whole call.
            let _queue=self.core.queue_lock.get().map(|q|q.hold());
            if self.core.lost.load(Ordering::Acquire){return Err("AHB device generation lost".into());}
            d.queue_submit(self.core.queue,&[submit],self.fence).map_err(|e|self.core.vk_error(e))?;
        }
        Ok(())
    }
    pub(crate) fn ensure_external_handoff(&mut self)->bool{
        // A successful submission may discover terminal device loss while
        // exporting its release fence. The job still owns its lease, but
        // neither an already-returned lease nor a new wait proves usability.
        if self.core.lost.load(Ordering::Acquire){return false;}
        if !self.frame.as_ref().is_some_and(|f|f.external_pending()){return true;}
        // Rare export failure: wait only for this conversion, not the
        // whole device. Never return an unsynchronized source to a player.
        if let Err(e)=unsafe{self.core.device.wait_for_fences(&[self.fence],true,250_000_000)}{
            self.core.vk_error(e);return false;
        }
        self.completed=true;
        if let Some(frame)=self.frame.as_mut(){frame.return_after_gpu(-1);}
        let _=self.reap_source();
        !self.core.lost.load(Ordering::Acquire)
    }
    fn finish_producer(&mut self){
        // On known loss, retain the original producer lease for terminal
        // teardown. Never attempt export from a lost device generation.
        if self.core.lost.load(Ordering::Acquire){return;}
        // Exporting SYNC_FD transfers the semaphore payload to the FD.
        // If export fails, retain the original AImage until the fence.
        let info=vk::SemaphoreGetFdInfoKHR::default().semaphore(self.signal).handle_type(HANDLE);
        match unsafe{self.core.fd.get_semaphore_fd(&info)}{
            Ok(fd) if fd>= -1=>{
                // Copy transference consumes the binary signal payload.
                // Fence completion is still required before pooling it.
                self.signal_exported=true;
                if let Some(frame)=self.frame.as_mut(){frame.return_after_gpu(fd);}
                else if fd>=0{unsafe{libc::close(fd)};}
            }
            Err(e)=>{self.core.vk_error(e);}
            _=>{},
        }
    }
}

#[repr(C)]
#[derive(Clone,Copy)]
pub struct Output{
    pub image:vk::Image,pub view:vk::ImageView,pub device:vk::Device,pub queue:vk::Queue,pub family:u32,
    pub info:FrameInfo,
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_importer_create(instance:vk::Instance,physical:vk::PhysicalDevice,
    device:vk::Device,get_proc:Option<vk::PFN_vkGetInstanceProcAddr>,queue:vk::Queue,family:u32,
    enabled:*const *const c_char,count:u32,ycbcr_enabled:u32)->*mut Importer{
    let Some(get_proc)=get_proc else{return ptr::null_mut();};
    catch_unwind(AssertUnwindSafe(||unsafe{make_importer(instance,physical,device,get_proc,queue,family,enabled,count,ycbcr_enabled)}
        .map_or(ptr::null_mut(),|s|Box::into_raw(Box::new(s))))).unwrap_or(ptr::null_mut())
}
/// Registers the caller's queue lock once, before the first submit. From then on the
/// importer takes it only around vkQueueSubmit, and callers must no longer hold it
/// around the submit functions (the lock is not recursive). 0 registered, -1 invalid
/// arguments, -2 already registered. ctx, lock and unlock must outlive the importer.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_importer_set_queue_lock(importer:*const Importer,ctx:*mut c_void,
    lock:Option<unsafe extern "C" fn(*mut c_void)>,unlock:Option<unsafe extern "C" fn(*mut c_void)>)->i32{
    let (Some(lock),Some(unlock))=(lock,unlock) else{return -1;};
    if importer.is_null(){return -1;}
    match unsafe{&*importer}.0.queue_lock.set(QueueLock{ctx,lock,unlock}){Ok(())=>0,Err(_)=>-2}
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_importer_destroy(importer:*mut Importer){
    if !importer.is_null(){unsafe{drop(Box::from_raw(importer))}}
}
/// 0 success (consumes *frame), -2 bounded backpressure, -4 unavailable.
/// On failure before submission, the caller still owns the original lease.
/// The queue must be externally synchronized by the caller throughout, unless a
/// lock was registered with ambient_svp_ahb_importer_set_queue_lock.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_submit(importer:*const Importer,frame:*mut *mut Frame,
    sdr8:u32,out:*mut *mut Job)->i32{
    if sdr8!=1{if !out.is_null(){unsafe{*out=ptr::null_mut();}}return -4;}
    unsafe{submit_impl(importer,frame,0,None,None,0,StreamColour::DRIVER,out)}
}
/// Same import, directly into the renderer's native storage image.
/// Requires an actually enabled timeline semaphore feature.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_submit_into(importer:*const Importer,frame:*mut *mut Frame,
    sdr8:u32,destination:*const Destination,out:*mut *mut Job)->i32{
    if destination.is_null(){if !out.is_null(){unsafe{*out=ptr::null_mut();}}return -4;}
    if sdr8!=1{if !out.is_null(){unsafe{*out=ptr::null_mut();}}return -4;}
    unsafe{submit_impl(importer,frame,0,Some(*destination),None,0,StreamColour::DRIVER,out)}
}
/// Optional ABI: submit_into with the stream's signalled colour. matrix 1=BT.709,
/// 2=BT.601; range 1=limited, 2=full; siting 1=left, 2=center, 3=top-left;
/// 0 keeps the driver's suggestion for that field.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_submit_into_colour(importer:*const Importer,frame:*mut *mut Frame,
    sdr8:u32,matrix:u32,range:u32,siting:u32,destination:*const Destination,out:*mut *mut Job)->i32{
    if destination.is_null() || sdr8!=1{if !out.is_null(){unsafe{*out=ptr::null_mut();}}return -4;}
    unsafe{submit_impl(importer,frame,0,Some(*destination),None,0,StreamColour{matrix,range,siting},out)}
}
// Optional ABI: 4=BT2020 limited P010, 6=BT2020 full P010.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_submit_into_format(importer:*const Importer,frame:*mut *mut Frame,
    mode:u32,destination:*const Destination,out:*mut *mut Job)->i32{
    if destination.is_null() || !matches!(mode,4|6){if !out.is_null(){unsafe{*out=ptr::null_mut();}}return -4;}
    unsafe{submit_impl(importer,frame,mode,Some(*destination),None,0,StreamColour::DRIVER,out)}
}
pub(crate) unsafe fn submit_high_local(importer:*const Importer,frame:*mut *mut Frame,mode:u32,out:*mut *mut Job)->i32{
    if !matches!(mode,4|6){if !out.is_null(){unsafe{*out=ptr::null_mut();}}return -4;}
    unsafe{submit_impl(importer,frame,mode,None,None,0,StreamColour::DRIVER,out)}
}
/// Caller guarantees enabled extended storage-image formats and native 4:2:0
/// codeword storage. Distinct Y/UV images and timelines, no CPU pixel transfer.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_submit_planes(importer:*const Importer,frame:*mut *mut Frame,
    mode:u32,chroma_siting:u32,y:*const Destination,uv:*const Destination,out:*mut *mut Job)->i32{
    if y.is_null() || uv.is_null() || !matches!(mode,8|10){if !out.is_null(){unsafe{*out=ptr::null_mut();}}return -4;}
    unsafe{submit_impl(importer,frame,mode,Some(*y),Some(*uv),chroma_siting,StreamColour::DRIVER,out)}
}
unsafe fn submit_impl(importer:*const Importer,frame:*mut *mut Frame,mode:u32,
    destination:Option<Destination>,chroma:Option<Destination>,chroma_siting:u32,colour:StreamColour,out:*mut *mut Job)->i32{
    if out.is_null(){return -4;}
    unsafe{*out=ptr::null_mut();}
    if importer.is_null() || frame.is_null() || !matches!(mode,0|4|6|8|10){return -4;}
    if unsafe{(*frame).is_null()}{return -4;}
    catch_unwind(AssertUnwindSafe(||{
        let core=unsafe{(&*importer).0.clone()};
        if core.lost.load(Ordering::Acquire){return -4;}
        if core.in_flight.load(Ordering::Acquire) >=core.max_jobs.load(Ordering::Acquire){return -2;}
        let j=match Job::new(core,unsafe{&**frame},destination,chroma,mode,chroma_siting,colour){
            Ok(j)=>j,
            Err(e) if matches!(e.as_str(),ERR_IMAGE_BUDGET|ERR_SOURCE_BUSY|"AHB outstanding job budget")=>return -2,
            Err(e)=>{
                crate::mediacodec_reader::log_reject(format!("AHB import job failed (mode={mode} siting={chroma_siting}): {e}"));
                return -4;
            }
        };
        let mut j=Box::new(j);
        let recorded=stage_timing::start();
        let submitted=j.record_submit();
        if let Err(e)=submitted{
            if let Some(recorded)=recorded{stage_timing::record_submit(recorded.elapsed());}
            crate::mediacodec_reader::log_reject(format!("AHB submit recording failed (mode={mode}): {e}"));
            return -4;
        }
        // Publish the preallocated job immediately after submission. No
        // allocation or fallible work may lose the submitted picture lease.
        j.frame=Some(unsafe{Box::from_raw(*frame)});
        unsafe{*frame=ptr::null_mut();}
        let raw=Box::into_raw(j);
        unsafe{*out=raw;}
        let elapsed=recorded.map(|start|start.elapsed());
        unsafe{(&mut *raw).finish_producer();}
        // Timing is optional and cannot interrupt transfer of a submitted lease.
        if let Some(elapsed)=elapsed{stage_timing::record_submit(elapsed);}
        0
    })).unwrap_or_else(|_|if unsafe{(*out).is_null()}{-4}else{0})
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_output(job:*const Job,out:*mut Output)->i32{
    if job.is_null() || out.is_null(){return -1;}
    let j=unsafe{&*job};
    if j.raw_planes()||j.core.lost.load(Ordering::Acquire){return -1;}
    unsafe{*out=Output{image:j.output,view:j.output_view,device:j.core.device.handle(),
        queue:j.core.queue,family:j.core.family,info:j.info};}
    0
}
/// Nonblocking release. The conversion fence must signal; if the RGB
/// image was used in later commands, the caller must also supply the final
/// consumer fence. The same borrowed VkDevice must remain alive.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn ambient_svp_ahb_release(job:*mut Job,consumer:vk::Fence)->i32{
    if job.is_null(){return -1;}
    let j=unsafe{&mut *job};
    // Source retirement and output-consumer retirement are independent.
    // Even a pinned output can release its decoder import after conversion.
    let producer=j.reap_source();
    if j.consumers.load(Ordering::Acquire)!=0{return 0;}
    if !j.core.lost.load(Ordering::Acquire){
        if producer!=1{return producer;}
        if consumer!=vk::Fence::null() && consumer!=j.fence{
            match unsafe{j.core.device.get_fence_status(consumer)}{
                Ok(true)=>{},Ok(false)=>return 0,
                Err(vk::Result::ERROR_DEVICE_LOST)=>{j.core.lost.store(true,Ordering::Release);},
                Err(_)=>return -1,
            }
        }
    }
    // An observed loss permits teardown but is never evidence for reuse.
    j.recyclable=j.completed && !j.core.lost.load(Ordering::Acquire);
    unsafe{drop(Box::from_raw(job))};
    1
}


#[cfg(test)]
mod device_tests{
    use super::*;
    use crate::{mediacodec_reader::*,resident_vulkan::*};
    use std::{thread,time::{Duration,Instant}};
    // Original generated 64x64 gray IDR, AVC baseline 8-bit 4:2:0,
    // Y=126, U=V=128. Includes AUD/SPS/PPS/IDR, no external media.
    const AVC:&[u8]=&[
        0x00,0x00,0x00,0x01,0x09,0x10,0x00,0x00,0x00,0x01,0x67,0x42,0xc0,0x0a,0xdc,0x42,
        0x6c,0x04,0x40,0x00,0x00,0x03,0x00,0x40,0x00,0x00,0x0c,0x23,0xc4,0x89,0xe0,0x00,
        0x00,0x00,0x01,0x68,0xce,0x0f,0xc8,0x00,0x00,0x01,0x65,0x88,0x84,0x3a,0x26,0x28,
        0x0c,0x9c,0x9c,0x9d,0x75,0xd7,0x5d,0x75,0xd7,0x5d,0x75,0xd7,0x5e,
    ];
    #[repr(C)]
    #[derive(Default)]
    struct BufferInfo{offset:i32,size:i32,pts_us:i64,flags:u32}
    #[link(name="mediandk")]
    unsafe extern "C"{
        fn AMediaCodec_createDecoderByType(mime:*const c_char)->*mut c_void;
        fn AMediaCodec_createCodecByName(name:*const c_char)->*mut c_void;
        fn AMediaCodec_configure(codec:*mut c_void,format:*const c_void,surface:*mut c_void,crypto:*mut c_void,flags:u32)->i32;
        fn AMediaCodec_start(codec:*mut c_void)->i32;
        fn AMediaCodec_stop(codec:*mut c_void)->i32;
        fn AMediaCodec_delete(codec:*mut c_void)->i32;
        fn AMediaCodec_dequeueInputBuffer(codec:*mut c_void,timeout:i64)->isize;
        fn AMediaCodec_getInputBuffer(codec:*mut c_void,index:usize,size:*mut usize)->*mut u8;
        fn AMediaCodec_queueInputBuffer(codec:*mut c_void,index:usize,offset:libc::off_t,size:usize,time:u64,flags:u32)->i32;
        fn AMediaCodec_dequeueOutputBuffer(codec:*mut c_void,info:*mut BufferInfo,timeout:i64)->isize;
        fn AMediaCodec_releaseOutputBuffer(codec:*mut c_void,index:usize,render:bool)->i32;
        fn AMediaFormat_new()->*mut c_void;
        fn AMediaFormat_delete(format:*mut c_void)->i32;
        fn AMediaFormat_setString(format:*mut c_void,name:*const c_char,value:*const c_char);
        fn AMediaFormat_setInt32(format:*mut c_void,name:*const c_char,value:i32);
    }
    // The original AImage stays leased across both conversions. Borrowed
    // subleases duplicate its acquire FD and return exactly one release FD.
    // This proves same-allocation reuse without depending on which buffer
    // MediaCodec next chooses or accessing a returned decoder picture.
    unsafe extern "C" fn count_pool_test_release(context:*mut c_void,fd:i32){
        let count=unsafe{&*context.cast::<std::cell::Cell<usize>>()};
        count.set(count.get()+1);
        // The original AImage remains held until the exact job fence retires.
        if fd>=0{unsafe{libc::close(fd)};}
    }
    unsafe fn exercise_retired_image_reuse(importer:*mut Importer,owner:&Frame){
        let core=unsafe{&(*importer).0};
        let count=std::cell::Cell::new(0usize);
        let info=owner.info;
        let crop=Crop{left:info.crop_left as i32,top:info.crop_top as i32,
            right:(info.crop_left+info.width) as i32,bottom:(info.crop_top+info.height) as i32};
        let context=(&count as *const std::cell::Cell<usize>).cast_mut().cast::<c_void>();
        let mut previous=None;
        let mut previous_sync:Option<(vk::Semaphore,vk::Semaphore,vk::Fence)>=None;
        let mut previous_descriptor:Option<(vk::DescriptorSet,Arc<Converter>)>=None;
        for pass in 0..3{
            if pass==2{
                // Force a new converter generation with the SAME logical
                // key. An idle set still owns the old immutable sampler.
                // This exercises the actual pool reset/reallocation path
                // even if the driver reuses the numerical set handle.
                {
                    let mut resources=core.resources.lock().unwrap_or_else(|e|e.into_inner());
                    resources.idle.remove_matching(|key|matches!(key,ImageKey::Source(_)));
                }
                core.converters.lock().unwrap_or_else(|e|e.into_inner()).entries.clear();
                let idle=core.idle_commands.lock().unwrap_or_else(|e|e.into_inner());
                assert!(Arc::ptr_eq(idle.last().unwrap().descriptor_owner.as_ref().unwrap(),
                    &previous_descriptor.as_ref().unwrap().1));
            }
            let borrowed=unsafe{Frame::borrowed(owner.buffer,owner.acquire_fd,crop,
                info.timestamp_ns,context,count_pool_test_release,false)}
                .expect("real decoder picture must admit a borrowed sublease");
            let mut frame=Box::into_raw(Box::new(borrowed));
            let mut job=ptr::null_mut();
            assert_eq!(unsafe{ambient_svp_ahb_submit(importer,&mut frame,1,&mut job)},0);
            assert!(frame.is_null()&&!job.is_null());
            let j=unsafe{&*job};
            assert_eq!(j.wait_active,owner.acquire_fd>=0);
            assert_ne!(j.signal,vk::Semaphore::null());
            if let Some((wait,signal,fence))=previous_sync{
                assert_eq!(j.wait,wait,"retired acquire semaphore must be reused");
                if signal!=vk::Semaphore::null(){
                    assert_eq!(j.signal,signal,"exported signal semaphore must be reused");
                }
                assert_eq!(j.fence,fence,"retired conversion fence must be reused");
            }
            let sync_handles=(j.wait,if j.signal_exported{j.signal}else{vk::Semaphore::null()},j.fence);
            let descriptor_owner=j.descriptor_owner.as_ref().unwrap();
            assert!(Arc::ptr_eq(descriptor_owner,j.converter.as_ref().unwrap()));
            assert_ne!(j.set,vk::DescriptorSet::null());
            if let Some((set,owner))=previous_descriptor.as_ref(){
                if pass==2{
                    assert!(!Arc::ptr_eq(owner,descriptor_owner),"rebuilt converter must replace immutable sampler ownership");
                    // A driver may reuse the same numeric descriptor handle.
                    // The exact Arc, not handle inequality, proves identity.
                }else{
                    assert!(Arc::ptr_eq(owner,descriptor_owner));
                    assert_eq!(*set,j.set,"same converter must retain the retired descriptor set");
                }
            }
            let descriptor=(j.set,descriptor_owner.clone());
            let source_key=j.source_key.expect("imported AHB must have an exact cache key");
            let output_key=ImageKey::Output{width:info.width,height:info.height,
                format:j.output_format().as_raw()};
            let handles=(j.source,j.source_memory,j.source_view,j.output,j.output_memory,j.output_view);
            let stable=matches!(source_key.identity,SourceIdentity::Stable(_));
            if let Some(expected)=previous{
                let (src,mem,view,out,out_mem,out_view)=expected;
                if stable&&pass!=2{assert_eq!((j.source,j.source_memory,j.source_view),(src,mem,view),"retired source must be reused");}
                assert_eq!((j.output,j.output_memory,j.output_view),(out,out_mem,out_view),"retired output must be reused");
            }
            // Even another lease of this exact allocation cannot import
            // while the first job owns it. A rejection leaves the new frame
            // caller-owned and returns the original producer fence.
            let duplicate=unsafe{Frame::borrowed(owner.buffer,owner.acquire_fd,crop,
                info.timestamp_ns,context,count_pool_test_release,false)}.unwrap();
            let mut duplicate=Box::into_raw(Box::new(duplicate));
            let mut rejected=ptr::null_mut();
            assert_eq!(unsafe{ambient_svp_ahb_submit(importer,&mut duplicate,1,&mut rejected)},-2);
            assert!(!duplicate.is_null()&&rejected.is_null());
            unsafe{drop(Box::from_raw(duplicate));}
            let cache_budget=core.resources.lock().unwrap_or_else(|e|e.into_inner()).idle.capacity_bytes();
            assert!(source_key.bytes.checked_add(j.output_bytes)
                .is_some_and(|bytes|bytes<=cache_budget),
                "device cache budget too small for 64x64 reuse qualification");
            {
                let resources=core.resources.lock().unwrap_or_else(|e|e.into_inner());
                let pool=&resources.idle;
                assert!(!pool.contains_key(&ImageKey::Source(source_key)));
                assert!(!pool.contains_key(&output_key));
            }
            // A consumer lease prevents OUTPUT pool admission, but the
            // positively retired decoder source is now independently reusable.
            // The main test additionally uses a real resident pair.
            j.retain_consumer();
            unsafe{core.device.wait_for_fences(&[j.fence],true,20_000_000_000)}.unwrap();
            assert_eq!(unsafe{ambient_svp_ahb_release(job,vk::Fence::null())},0);
            {
                let j=unsafe{&*job};
                assert!(j.source_identity.is_none()&&j.source==vk::Image::null()&&j.source_bytes==0);
                assert_eq!(j.output,handles.3,"retirement must preserve the consumer output");
                assert_eq!(j.set,descriptor.0);
                assert!(Arc::ptr_eq(j.descriptor_owner.as_ref().unwrap(),&descriptor.1));
                assert!(j.converter.is_none(),"source converter ownership has retired");
                let resources=core.resources.lock().unwrap_or_else(|e|e.into_inner());
                let pool=&resources.idle;
                assert_eq!(pool.contains_key(&ImageKey::Source(source_key)),stable);
                assert!(!pool.contains_key(&output_key));
            }
            // Do not keep a shared Job reference across the mutable release.
            unsafe{(&*job).release_consumer(false);}
            assert_eq!(unsafe{ambient_svp_ahb_release(job,vk::Fence::null())},1);
            assert_eq!(count.get(),2*(pass+1),"borrowed and rejected picture returned exactly once");
            {
                let resources=core.resources.lock().unwrap_or_else(|e|e.into_inner());
                let pool=&resources.idle;
                assert_eq!(pool.contains_key(&ImageKey::Source(source_key)),stable);
                assert!(pool.contains_key(&output_key));
            }
            {
                let idle=core.idle_commands.lock().unwrap_or_else(|e|e.into_inner());
                let retired=idle.last().expect("completed commands must be pooled");
                assert_eq!((retired.wait,retired.signal,retired.fence),sync_handles,
                    "only exported signal payloads enter the command pool");
                assert_eq!(retired.set,descriptor.0);
                assert!(Arc::ptr_eq(retired.descriptor_owner.as_ref().unwrap(),&descriptor.1));
            }
            previous_descriptor=Some(descriptor);
            previous=Some(handles);
            previous_sync=Some(sync_handles);
        }
        // Caller still owns the original AImage; its existing conversion and
        // resident GPU pixel comparison now exercise the warm cache as well.
    }
    #[test]
    #[ignore="requires Android API29+, a MediaCodec decoder and actual Vulkan AHB/sync_file interop"]
    fn mediacodec_surface_external_memory_reaches_resident_synthesis(){
        unsafe{
            let entry=ash::Entry::load().unwrap();
            let app=vk::ApplicationInfo::default().api_version(vk::API_VERSION_1_1);
            let instance=entry.create_instance(&vk::InstanceCreateInfo::default().application_info(&app),None).unwrap();
            let names=[c"VK_ANDROID_external_memory_android_hardware_buffer",c"VK_EXT_queue_family_foreign",c"VK_KHR_external_semaphore_fd"];
            let (physical,family)=instance.enumerate_physical_devices().unwrap().into_iter().find_map(|p|{
                if instance.get_physical_device_properties(p).api_version<vk::API_VERSION_1_1{return None;}
                let extensions=instance.enumerate_device_extension_properties(p).ok()?;
                if !names.iter().all(|n|extensions.iter().any(|e|CStr::from_ptr(e.extension_name.as_ptr())==*n)){return None;}
                let mut y=vk::PhysicalDeviceSamplerYcbcrConversionFeatures::default();
                let mut f=vk::PhysicalDeviceFeatures2::default().push_next(&mut y);
                instance.get_physical_device_features2(p,&mut f);
                if y.sampler_ycbcr_conversion==0{return None;}
                instance.get_physical_device_queue_family_properties(p).iter().position(|q|
                    q.queue_count>0&&q.queue_flags.contains(vk::QueueFlags::COMPUTE)).map(|i|(p,i as u32))
            }).expect("device lacks Android external memory, sync FD or YCbCr conversion");
            let pointers=names.map(|n|n.as_ptr());
            let priorities=[1.0];
            let queues=[vk::DeviceQueueCreateInfo::default().queue_family_index(family).queue_priorities(&priorities)];
            let mut ycbcr=vk::PhysicalDeviceSamplerYcbcrConversionFeatures::default().sampler_ycbcr_conversion(true);
            let d=instance.create_device(physical,&vk::DeviceCreateInfo::default().queue_create_infos(&queues)
                .enabled_extension_names(&pointers).push_next(&mut ycbcr),None).unwrap();
            let queue=d.get_device_queue(family,0);
            let importer=ambient_svp_ahb_importer_create(instance.handle(),physical,d.handle(),
                Some(entry.static_fn().get_instance_proc_addr),queue,family,pointers.as_ptr(),pointers.len() as u32,1);
            assert!(!importer.is_null(),"external memory capability contract rejected");
            let reader=ambient_svp_mediacodec_reader_create(64,64);
            assert!(!reader.is_null(),"PRIVATE AImageReader unavailable");
            let mut frame=ptr::null_mut();
            assert_eq!(ambient_svp_mediacodec_acquire(reader,&mut frame),0);
            let codec=if let Ok(name)=std::env::var("SVP_TEST_MEDIACODEC_NAME"){
                let name=std::ffi::CString::new(name).unwrap();AMediaCodec_createCodecByName(name.as_ptr())
            }else{AMediaCodec_createDecoderByType(c"video/avc".as_ptr())};
            assert!(!codec.is_null());
            let format=AMediaFormat_new();
            assert!(!format.is_null());
            AMediaFormat_setString(format,c"mime".as_ptr(),c"video/avc".as_ptr());
            AMediaFormat_setInt32(format,c"width".as_ptr(),64);
            AMediaFormat_setInt32(format,c"height".as_ptr(),64);
            AMediaFormat_setInt32(format,c"color-standard".as_ptr(),1);
            AMediaFormat_setInt32(format,c"color-range".as_ptr(),2);
            AMediaFormat_setInt32(format,c"color-transfer".as_ptr(),3);
            assert_eq!(AMediaCodec_configure(codec,format,ambient_svp_mediacodec_reader_window(reader),ptr::null_mut(),0),0);
            AMediaFormat_delete(format);
            assert_eq!(AMediaCodec_start(codec),0);
            let index=AMediaCodec_dequeueInputBuffer(codec,2_000_000);
            assert!(index>=0);
            let mut len=0;
            let data=AMediaCodec_getInputBuffer(codec,index as usize,&mut len);
            assert!(!data.is_null()&&len>=AVC.len());
            ptr::copy_nonoverlapping(AVC.as_ptr(),data,AVC.len());
            assert_eq!(AMediaCodec_queueInputBuffer(codec,index as usize,0,AVC.len(),1_000_000,4),0);
            let deadline=Instant::now()+Duration::from_secs(8);
            while Instant::now()<deadline{
                let mut info=BufferInfo::default();
                let index=AMediaCodec_dequeueOutputBuffer(codec,&mut info,10_000);
                if index>=0{
                    let render=info.pts_us==1_000_000 && info.flags&2==0;
                    assert_eq!(AMediaCodec_releaseOutputBuffer(codec,index as usize,render),0);
                }
                let acquired=ambient_svp_mediacodec_acquire(reader,&mut frame);
                if acquired==1{break;}
                assert_eq!(acquired,0);
                thread::sleep(Duration::from_millis(2));
            }
            assert!(!frame.is_null(),"decoder produced no PRIVATE AImage");
            let mut info=FrameInfo::default();
            assert_eq!(ambient_svp_mediacodec_frame_info(frame,&mut info),0);
            assert_eq!((info.width,info.height),(64,64));
            exercise_retired_image_reuse(importer,&*frame);
            let mut job=ptr::null_mut();
            // The real frame must remain caller-owned on unsupported HDR.
            assert_eq!(ambient_svp_ahb_submit(importer,&mut frame,0,&mut job),-4);
            assert!(!frame.is_null()&&job.is_null());
            assert_eq!(ambient_svp_ahb_submit(importer,&mut frame,1,&mut job),0);
            assert!(frame.is_null()&&!job.is_null());
            let mut out:Output=std::mem::zeroed();
            assert_eq!(ambient_svp_ahb_output(job,&mut out),0);
            assert_eq!(out.device,d.handle());assert_eq!(out.queue,queue);
            let resident=ambient_svp_vk_create(instance.handle(),physical,d.handle(),
                Some(entry.static_fn().get_instance_proc_addr),64,64);
            assert!(!resident.is_null());
            let pool=d.create_command_pool(&vk::CommandPoolCreateInfo::default().queue_family_index(family),None).unwrap();
            let cmd=d.allocate_command_buffers(&vk::CommandBufferAllocateInfo::default().command_pool(pool)
                .level(vk::CommandBufferLevel::PRIMARY).command_buffer_count(1)).unwrap()[0];
            // Use an allocated GPU destination; this test maps only a final
            // readback buffer, never the decoder AHardwareBuffer.
            let dst=d.create_image(&vk::ImageCreateInfo::default().image_type(vk::ImageType::TYPE_2D)
                .format(vk::Format::R8G8B8A8_UNORM).extent(vk::Extent3D{width:64,height:64,depth:1})
                .mip_levels(1).array_layers(1).samples(vk::SampleCountFlags::TYPE_1)
                .tiling(vk::ImageTiling::OPTIMAL).usage(vk::ImageUsageFlags::STORAGE|vk::ImageUsageFlags::TRANSFER_SRC)
                .sharing_mode(vk::SharingMode::EXCLUSIVE).initial_layout(vk::ImageLayout::UNDEFINED),None).unwrap();
            let core=&(*importer).0;
            let req=d.get_image_memory_requirements(dst);
            let memory=d.allocate_memory(&vk::MemoryAllocateInfo::default().allocation_size(req.size)
                .memory_type_index(core.memory.required(req.memory_type_bits,vk::MemoryPropertyFlags::DEVICE_LOCAL).unwrap()),None).unwrap();
            d.bind_image_memory(dst,memory,0).unwrap();
            let view=d.create_image_view(&vk::ImageViewCreateInfo::default().image(dst)
                .view_type(vk::ImageViewType::TYPE_2D).format(vk::Format::R8G8B8A8_UNORM).subresource_range(range()),None).unwrap();
            let bytes=64*64*4u64;
            let read=d.create_buffer(&vk::BufferCreateInfo::default().size(bytes)
                .usage(vk::BufferUsageFlags::TRANSFER_DST).sharing_mode(vk::SharingMode::EXCLUSIVE),None).unwrap();
            let req=d.get_buffer_memory_requirements(read);
            let mem_type=core.memory.required(req.memory_type_bits,
                    vk::MemoryPropertyFlags::HOST_VISIBLE|vk::MemoryPropertyFlags::HOST_COHERENT).unwrap();
            let read_mem=d.allocate_memory(&vk::MemoryAllocateInfo::default().allocation_size(req.size).memory_type_index(mem_type),None).unwrap();
            d.bind_buffer_memory(read,read_mem,0).unwrap();
            let fence=d.create_fence(&Default::default(),None).unwrap();
            d.begin_command_buffer(cmd,&vk::CommandBufferBeginInfo::default().flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT)).unwrap();
            let barrier=[vk::ImageMemoryBarrier::default().image(dst).subresource_range(range())
                .old_layout(vk::ImageLayout::UNDEFINED).new_layout(vk::ImageLayout::GENERAL)
                .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED).dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                .dst_access_mask(vk::AccessFlags::SHADER_WRITE)];
            d.cmd_pipeline_barrier(cmd,vk::PipelineStageFlags::TOP_OF_PIPE,vk::PipelineStageFlags::COMPUTE_SHADER,
                vk::DependencyFlags::empty(),&[],&[],&barrier);
            let pair=ambient_svp_vk_begin_ahb(resident,cmd,queue,job,job);
            assert!(!pair.is_null());
            assert_eq!(ambient_svp_ahb_release(job,vk::Fence::null()),0,"resident pair must retain job");
            assert_eq!(ambient_svp_vk_render(pair,0.5,3,view),0);
            let barrier=[vk::ImageMemoryBarrier::default().image(dst).subresource_range(range())
                .old_layout(vk::ImageLayout::GENERAL).new_layout(vk::ImageLayout::TRANSFER_SRC_OPTIMAL)
                .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED).dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
                .src_access_mask(vk::AccessFlags::SHADER_WRITE).dst_access_mask(vk::AccessFlags::TRANSFER_READ)];
            d.cmd_pipeline_barrier(cmd,vk::PipelineStageFlags::COMPUTE_SHADER,vk::PipelineStageFlags::TRANSFER,
                vk::DependencyFlags::empty(),&[],&[],&barrier);
            let region=[vk::BufferImageCopy::default().image_subresource(vk::ImageSubresourceLayers::default()
                .aspect_mask(vk::ImageAspectFlags::COLOR).layer_count(1)).image_extent(vk::Extent3D{width:64,height:64,depth:1})];
            d.cmd_copy_image_to_buffer(cmd,dst,vk::ImageLayout::TRANSFER_SRC_OPTIMAL,read,&region);
            let host=[vk::MemoryBarrier::default().src_access_mask(vk::AccessFlags::TRANSFER_WRITE).dst_access_mask(vk::AccessFlags::HOST_READ)];
            d.cmd_pipeline_barrier(cmd,vk::PipelineStageFlags::TRANSFER,vk::PipelineStageFlags::HOST,
                vk::DependencyFlags::empty(),&host,&[],&[]);
            d.end_command_buffer(cmd).unwrap();
            d.queue_submit(queue,&[vk::SubmitInfo::default().command_buffers(&[cmd])],fence).unwrap();
            assert_eq!(ambient_svp_vk_seal(pair,fence),0);
            d.wait_for_fences(&[fence],true,20_000_000_000).unwrap();
            assert_eq!(ambient_svp_ahb_release(job,vk::Fence::null()),0);
            assert_eq!(ambient_svp_vk_release(pair),1);
            // Inject only a terminal marker after real producer AND
            // consumer completion. Never fake retirement of live GPU work.
            assert!((&*job).completed);
            assert_eq!((&*job).consumers.load(Ordering::Acquire),0);
            assert!((&*job).picture().is_some());
            // The test queue is idle at this point. Use a valid recording
            // command buffer to ensure the resident rejection is caused by
            // the lost source, not a null handle or invalid command state.
            d.reset_command_pool(pool,vk::CommandPoolResetFlags::empty()).unwrap();
            d.begin_command_buffer(cmd,&vk::CommandBufferBeginInfo::default()).unwrap();
            (*importer).mark_device_lost();
            assert!((&*job).picture().is_none());
            assert!(ambient_svp_vk_begin_ahb(resident,cmd,queue,job,job).is_null());
            assert_eq!((&*job).consumers.load(Ordering::Acquire),0);
            d.end_command_buffer(cmd).unwrap();
            assert!(!(&mut *job).ensure_external_handoff());
            let mut invalid:Output=std::mem::zeroed();
            assert_eq!(ambient_svp_ahb_output(job,&mut invalid),-1);
            assert_eq!(invalid.image,vk::Image::null());
            assert_eq!(ambient_svp_ahb_release(job,vk::Fence::null()),1);
            let mapped=d.map_memory(read_mem,0,bytes,vk::MemoryMapFlags::empty()).unwrap();
            let pixels=std::slice::from_raw_parts(mapped.cast::<u8>(),bytes as usize);
            for p in pixels.chunks_exact(4){
                assert!(p[..3].iter().all(|v|(120..=136).contains(v)) && p[3]==255,"unexpected decoded gray: {p:?}");
            }
            d.unmap_memory(read_mem);
            d.destroy_fence(fence,None);d.destroy_command_pool(pool,None);
            d.destroy_buffer(read,None);d.free_memory(read_mem,None);
            d.destroy_image_view(view,None);d.destroy_image(dst,None);d.free_memory(memory,None);
            ambient_svp_vk_destroy(resident);
            ambient_svp_ahb_importer_destroy(importer);
            assert_eq!(AMediaCodec_stop(codec),0);AMediaCodec_delete(codec);
            ambient_svp_mediacodec_reader_destroy(reader);
            d.destroy_device(None);instance.destroy_instance(None);
        }
    }
}
#[cfg(test)]
#[test]
fn stream_colour_overrides_the_driver_where_vulkan_allows_it(){
    use vk::{ChromaLocation as L,FormatFeatureFlags as F,SamplerYcbcrModelConversion as M,SamplerYcbcrRange as R};
    let both=F::SAMPLED_IMAGE|F::COSITED_CHROMA_SAMPLES|F::MIDPOINT_CHROMA_SAMPLES;
    let driver=(M::YCBCR_601,R::ITU_FULL,L::MIDPOINT,L::MIDPOINT);
    let resolve=|c:StreamColour,f:F|c.resolve(driver.0,driver.1,driver.2,driver.3,f)==(driver.0,driver.1,driver.2,driver.3);
    // Unsignalled fields keep the suggestion.
    assert!(resolve(StreamColour::DRIVER,both));
    // HD stream on a driver that suggests BT.601 full: the stream wins (left siting).
    let hd=StreamColour{matrix:1,range:1,siting:1};
    assert!(hd.resolve(driver.0,driver.1,driver.2,driver.3,both)==(M::YCBCR_709,R::ITU_NARROW,L::COSITED_EVEN,L::MIDPOINT));
    assert!(StreamColour{matrix:2,range:2,siting:3}.resolve(M::YCBCR_709,R::ITU_NARROW,L::MIDPOINT,L::MIDPOINT,both)
        ==(M::YCBCR_601,R::ITU_FULL,L::COSITED_EVEN,L::COSITED_EVEN));
    assert!(StreamColour{matrix:0,range:0,siting:2}.resolve(M::YCBCR_709,R::ITU_NARROW,L::COSITED_EVEN,L::COSITED_EVEN,both)
        ==(M::YCBCR_709,R::ITU_NARROW,L::MIDPOINT,L::MIDPOINT));
    // A siting the format does not advertise keeps the driver's offset for that axis.
    assert!(hd.resolve(driver.0,driver.1,driver.2,driver.3,F::SAMPLED_IMAGE|F::MIDPOINT_CHROMA_SAMPLES)
        ==(M::YCBCR_709,R::ITU_NARROW,L::MIDPOINT,L::MIDPOINT));
}
