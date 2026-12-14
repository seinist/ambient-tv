// SPDX-License-Identifier: GPL-3.0-or-later
// Real core lifecycle smoke test. No proprietary ROMs or firmware required.
#include "smoke_pixel_evidence.h"
#include <libretro.h>
#include <libretro_vulkan.h>
#include <dlfcn.h>
#include <cstdio>
#include <cstdarg>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <map>
#include <string>
#include <vector>

namespace {
void require(bool ok,const char* why) {
    if(!ok){std::fprintf(stderr,"FAIL: %s\n",why);std::exit(1);}
}
void check(VkResult r,const char* why){require(r==VK_SUCCESS,why);}
template<class T>T load(void* handle,const char* name){
    auto p=reinterpret_cast<T>(dlsym(handle,name));require(p!=nullptr,name);return p;
}
struct ReadbackSlot {
    VkBuffer buffer{};
    VkDeviceMemory memory{};
    VkCommandPool pool{};
    VkFence fence{};
    VkImage image{};
    unsigned width{},height{};
    bool evidence{};
};
struct Frontend {
    std::map<std::string,std::string> options{
        {"melonds_console_mode","ds"},{"melonds_boot_mode","direct"},
        {"melonds_sysfile_mode","builtin"},{"melonds_render_mode","vulkan"},
        {"melonds_opengl_resolution","1"},{"melonds_screen_layout1","top-bottom"},
        {"melonds_screen_gap","0"},{"melonds_secondary_screen_scale","100"},
        {"melonds_show_cursor","disabled"}};
    std::string dir;
    retro_hw_render_callback hw{};
    const retro_hw_render_context_negotiation_interface_vulkan* negotiation{};
    retro_hw_render_interface_vulkan iface{};
    retro_vulkan_context context{};
    VkInstance instance{};
    const retro_vulkan_image* image{};
    unsigned index{},images{},frames{},width{},height{},softwareFrames{};
    bool changed{},locked{},live{},shutdown{},fallback{},nonuniform{},injectBadIndex{},expectSoftware{};
    // Two genuinely sparse frontend indices, each owning its outstanding
    // image consumption until wait_sync_index retires that exact slot.
    ReadbackSlot readbacks[32]{};
    uint32_t mask=9;
    unsigned seenIndices{};
    unsigned consumed{},retired{},slotWaits{},maxOutstanding{};
} f;
void defaults(const retro_core_option_v2_definition* d){
    if(d)for(;d->key;++d)if(d->default_value)f.options.emplace(d->key,d->default_value);
}
void logMessage(retro_log_level level,const char* format,...){
    if(level<RETRO_LOG_WARN)return;
    va_list args;va_start(args,format);std::vfprintf(stderr,format,args);va_end(args);
}
bool env(unsigned cmd,void* data){
    switch(cmd){
    case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:static_cast<retro_log_callback*>(data)->log=logMessage;return true;
    case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:*static_cast<unsigned*>(data)=2;return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
        defaults(static_cast<retro_core_options_v2*>(data)->definitions);return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL:{
        auto* v=static_cast<retro_core_options_v2_intl*>(data);if(v->us)defaults(v->us->definitions);return true;}
    case RETRO_ENVIRONMENT_GET_VARIABLE:{
        auto* v=static_cast<retro_variable*>(data);auto i=f.options.find(v->key);
        v->value=i==f.options.end()?nullptr:i->second.c_str();return v->value!=nullptr;}
    case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:*static_cast<bool*>(data)=f.changed;f.changed=false;return true;
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
    case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:*static_cast<const char**>(data)=f.dir.c_str();return true;
    case RETRO_ENVIRONMENT_GET_LANGUAGE:*static_cast<unsigned*>(data)=RETRO_LANGUAGE_ENGLISH;return true;
    case RETRO_ENVIRONMENT_GET_CAN_DUPE:*static_cast<bool*>(data)=true;return true;
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:return *static_cast<retro_pixel_format*>(data)==RETRO_PIXEL_FORMAT_XRGB8888;
    case RETRO_ENVIRONMENT_GET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_SUPPORT:{
        auto* v=static_cast<retro_hw_render_context_negotiation_interface*>(data);
        if(v->interface_type!=RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN)return false;
        v->interface_version=2;return true;}
    case RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE:
        f.negotiation=static_cast<const retro_hw_render_context_negotiation_interface_vulkan*>(data);return true;
    case RETRO_ENVIRONMENT_SET_HW_RENDER:{
        auto v=*static_cast<retro_hw_render_callback*>(data);
        if(v.context_type==RETRO_HW_CONTEXT_NONE){if(f.live)f.fallback=true;return true;}
        if(v.context_type!=RETRO_HW_CONTEXT_VULKAN)return false;
        f.hw=v;return true;}
    case RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE:
        *static_cast<const retro_hw_render_interface**>(data)=reinterpret_cast<const retro_hw_render_interface*>(&f.iface);return f.live;
    case RETRO_ENVIRONMENT_SHUTDOWN:f.shutdown=true;return true;
    case RETRO_ENVIRONMENT_SET_GEOMETRY:
    case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO:
    case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
    case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
    case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
    case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
    case RETRO_ENVIRONMENT_SET_SUBSYSTEM_INFO:
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_DISPLAY:return true;
    default:return false;
    }
}
// Read the actual image handed to the frontend, not a synthetic shader fixture.
// This asynchronous transfer is test-only. Do not idle the entire queue
// between frames: that would hide incorrect frontend image retirement.
void submitPixels(const retro_vulkan_image& image,unsigned width,unsigned height,bool evidence){
    const auto device=f.context.device;
    auto& slot=f.readbacks[f.index];
    require(!slot.fence&&!f.locked,"frontend index reused before its consumer retired");
    for(const auto& pending:f.readbacks)
        require(!pending.fence||pending.image!=image.create_info.image,
            "different frontend indices share a live output image");
    f.seenIndices|=uint32_t(1)<<f.index;
    VkBufferCreateInfo bi{};bi.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bi.size=VkDeviceSize(width)*height*4;bi.usage=VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    bi.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
    VkBuffer buffer{};check(vkCreateBuffer(device,&bi,nullptr,&buffer),"readback buffer");
    VkMemoryRequirements req{};vkGetBufferMemoryRequirements(device,buffer,&req);
    VkPhysicalDeviceMemoryProperties props{};vkGetPhysicalDeviceMemoryProperties(f.context.gpu,&props);
    VkMemoryAllocateInfo ai{};ai.sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;ai.allocationSize=req.size;
    constexpr auto flags=VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    for(;ai.memoryTypeIndex<props.memoryTypeCount;++ai.memoryTypeIndex)
        if((req.memoryTypeBits&(1u<<ai.memoryTypeIndex))&&
           (props.memoryTypes[ai.memoryTypeIndex].propertyFlags&flags)==flags)break;
    require(ai.memoryTypeIndex<props.memoryTypeCount,"coherent readback memory");
    VkDeviceMemory memory{};check(vkAllocateMemory(device,&ai,nullptr,&memory),"readback memory");
    check(vkBindBufferMemory(device,buffer,memory,0),"readback bind");
    VkCommandPoolCreateInfo pi{};pi.sType=VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    pi.queueFamilyIndex=f.context.queue_family_index;
    VkCommandPool pool{};check(vkCreateCommandPool(device,&pi,nullptr,&pool),"readback pool");
    VkCommandBufferAllocateInfo ci{};ci.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    ci.commandPool=pool;ci.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY;ci.commandBufferCount=1;
    VkCommandBuffer cmd{};check(vkAllocateCommandBuffers(device,&ci,&cmd),"readback command");
    VkCommandBufferBeginInfo begin{};begin.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    begin.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    check(vkBeginCommandBuffer(cmd,&begin),"readback begin");
    VkImageMemoryBarrier barrier{};barrier.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    barrier.srcAccessMask=VK_ACCESS_MEMORY_WRITE_BIT;barrier.dstAccessMask=VK_ACCESS_TRANSFER_READ_BIT;
    barrier.oldLayout=image.image_layout;barrier.newLayout=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
    barrier.image=image.create_info.image;barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,
        0,0,nullptr,0,nullptr,1,&barrier);
    VkBufferImageCopy copy{};copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
    copy.imageExtent={width,height,1};
    vkCmdCopyImageToBuffer(cmd,barrier.image,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
    barrier.srcAccessMask=VK_ACCESS_TRANSFER_READ_BIT;barrier.dstAccessMask=VK_ACCESS_MEMORY_READ_BIT;
    barrier.oldLayout=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;barrier.newLayout=image.image_layout;
    VkBufferMemoryBarrier host{};host.sType=VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
    host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex=host.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;host.buffer=buffer;host.size=VK_WHOLE_SIZE;
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT|
        VK_PIPELINE_STAGE_HOST_BIT,0,0,nullptr,1,&host,1,&barrier);
    check(vkEndCommandBuffer(cmd),"readback end");
    VkSubmitInfo submit{};submit.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submit.commandBufferCount=1;submit.pCommandBuffers=&cmd;
    VkFenceCreateInfo fi{};fi.sType=VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    VkFence fence{};check(vkCreateFence(device,&fi,nullptr,&fence),"readback fence");
    // Frontend and core share the same negotiated graphics queue. Exercise
    // the same external synchronization contract as the production frontend.
    f.iface.lock_queue(f.iface.handle);
    const auto submitted=vkQueueSubmit(f.context.queue,1,&submit,fence);
    f.iface.unlock_queue(f.iface.handle);
    check(submitted,"readback submit");
    slot={buffer,memory,pool,fence,image.create_info.image,width,height,evidence};
    ++f.consumed;
    const unsigned outstanding=f.consumed-f.retired;
    if(outstanding>f.maxOutstanding)f.maxOutstanding=outstanding;
}
void retirePixels(unsigned index){
    require(index<32,"retire invalid frontend index");
    auto& slot=f.readbacks[index];
    if(!slot.fence)return;
    const auto device=f.context.device;
    check(vkWaitForFences(device,1,&slot.fence,VK_TRUE,UINT64_MAX),"frontend consumer fence");
    if(slot.evidence){
        void* mapped{};check(vkMapMemory(device,slot.memory,0,VK_WHOLE_SIZE,0,&mapped),"readback map");
        if(ambient::melonds::smoke::bottomScreenContent(mapped,slot.width,slot.height,size_t(slot.width)*4))
            f.nonuniform=true;
        vkUnmapMemory(device,slot.memory);
    }
    vkDestroyFence(device,slot.fence,nullptr);
    vkDestroyCommandPool(device,slot.pool,nullptr);
    vkDestroyBuffer(device,slot.buffer,nullptr);vkFreeMemory(device,slot.memory,nullptr);
    slot={};++f.retired;
}
void drainPixels(){
    for(unsigned index=0;index<32;++index)retirePixels(index);
    require(f.retired==f.consumed,"unretired frontend image");
}
void video(const void* data,unsigned width,unsigned height,size_t pitch){
    if(f.expectSoftware&&f.fallback){
        require(data&&data!=RETRO_HW_FRAME_BUFFER_VALID&&ambient::melonds::smoke::validGeometry(width,height,pitch),
            "valid XRGB8888 software frame required after fallback");
        require(!f.image&&!f.locked,"stale Vulkan image after software fallback");
        // Software output must not become visible before the old Vulkan
        // renderer releases its images. Query the actual frontend fences
        // BEFORE waiting or draining; a wait here would mask an early free.
        for(unsigned n=0;n<32;++n){
            auto& pending=f.readbacks[n];
            if(!pending.fence)continue;
            require(vkGetFenceStatus(f.context.device,pending.fence)==VK_SUCCESS,
                "software fallback exposed before outstanding image retirement");
            retirePixels(n);
        }
        if(ambient::melonds::smoke::bottomScreenContent(data,width,height,pitch))f.nonuniform=true;
        ++f.softwareFrames;return;
    }
    require(data==RETRO_HW_FRAME_BUFFER_VALID&&width&&height&&!pitch,"native hardware frame required");
    require(f.image&&f.image->image_view&&f.image->create_info.image,"published image required");
    require(f.images==f.frames+1&&!f.locked,"one image per video callback");
    require(ambient::melonds::smoke::validGeometry(width,height,size_t(width)*4)&&
        f.image->create_info.format==VK_FORMAT_R8G8B8A8_UNORM,
        "bounded RGBA8 frontend image");
    ++f.frames;f.width=width;f.height=height;
    submitPixels(*f.image,width,height,f.frames%8==0);
    f.image=nullptr;
    // Rotate among active bits, including the wrap from the highest bit.
    for(unsigned step=1;step<=32;++step){
        const unsigned next=(f.index+step)%32;
        if(f.mask&(uint32_t(1)<<next)){f.index=next;break;}
    }
}
void createContext(){
    require(f.negotiation&&f.negotiation->create_device2&&f.hw.context_reset,"real Vulkan negotiation required");
    VkInstanceCreateInfo ci{};ci.sType=VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ci.pApplicationInfo=f.negotiation->get_application_info();
    check(vkCreateInstance(&ci,nullptr,&f.instance),"create instance");
    uint32_t count=0;check(vkEnumeratePhysicalDevices(f.instance,&count,nullptr),"enumerate");
    require(count>0,"physical device");std::vector<VkPhysicalDevice> devices(count);
    check(vkEnumeratePhysicalDevices(f.instance,&count,devices.data()),"enumerate devices");
    auto creator=[](VkPhysicalDevice gpu,void*,const VkDeviceCreateInfo* info)->VkDevice{
        VkDevice d{};return vkCreateDevice(gpu,info,nullptr,&d)==VK_SUCCESS?d:VK_NULL_HANDLE;};
    require(f.negotiation->create_device2(&f.context,f.instance,devices[0],VK_NULL_HANDLE,
        vkGetInstanceProcAddr,creator,nullptr),"create negotiated device");
    auto& i=f.iface;i={};i.interface_type=RETRO_HW_RENDER_INTERFACE_VULKAN;i.interface_version=5;
    i.instance=f.instance;i.gpu=f.context.gpu;i.device=f.context.device;i.queue=f.context.queue;
    i.queue_index=f.context.queue_family_index;i.get_device_proc_addr=vkGetDeviceProcAddr;
    i.get_instance_proc_addr=vkGetInstanceProcAddr;
    i.get_sync_index=[](void*){return uint32_t(f.injectBadIndex?2u:f.index);};
    i.get_sync_index_mask=[](void*){return f.mask;};
    i.wait_sync_index=[](void*){
        require(!f.injectBadIndex&&!f.locked,"invalid frontend retirement callback");
        if(f.readbacks[f.index].fence)++f.slotWaits;
        retirePixels(f.index);
    };
    i.lock_queue=[](void*){require(!f.locked,"double lock");f.locked=true;};
    i.unlock_queue=[](void*){require(f.locked,"unbalanced unlock");f.locked=false;};
    i.set_image=[](void*,const retro_vulkan_image* image,uint32_t count,const VkSemaphore*,uint32_t family){
        require(image&&!count&&family==VK_QUEUE_FAMILY_IGNORED&&!f.image&&!f.locked&&
            !f.readbacks[f.index].fence,"image publication contract");
        const auto& view=image->create_info;
        require(image->image_view&&view.image&&image->image_layout==VK_IMAGE_LAYOUT_GENERAL&&
            view.sType==VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO&&view.viewType==VK_IMAGE_VIEW_TYPE_2D&&
            view.format==VK_FORMAT_R8G8B8A8_UNORM&&
            view.subresourceRange.aspectMask==VK_IMAGE_ASPECT_COLOR_BIT&&
            view.subresourceRange.baseMipLevel==0&&view.subresourceRange.levelCount==1&&
            view.subresourceRange.baseArrayLayer==0&&view.subresourceRange.layerCount==1,
            "v5 image view metadata");
        f.image=image;++f.images;};
    f.live=true;f.hw.context_reset();
}
void destroyContext(){
    drainPixels();
    check(vkDeviceWaitIdle(f.context.device),"context retirement");
    require(f.hw.context_destroy!=nullptr,"destroy callback");f.hw.context_destroy();f.live=false;
    if(f.negotiation->destroy_device)f.negotiation->destroy_device();
    vkDestroyDevice(f.context.device,nullptr);vkDestroyInstance(f.instance,nullptr);
    f.context={};f.instance={};f.iface={};f.image=nullptr;
}
}
int main(int argc,char** argv){
    require(argc==4,"usage: smoke core.so homebrew.nds tempdir");
    f.dir=(std::filesystem::path(argv[3])/"smoke-runtime").string();
    std::filesystem::create_directories(f.dir);
    void* lib=dlopen(argv[1],RTLD_NOW|RTLD_LOCAL);
    if(!lib){std::fprintf(stderr,"%s\n",dlerror());return 1;}
#define CORE(name) const auto name=load<decltype(&::name)>(lib,#name)
    CORE(retro_set_environment);CORE(retro_set_video_refresh);CORE(retro_set_audio_sample);
    CORE(retro_set_audio_sample_batch);CORE(retro_set_input_poll);CORE(retro_set_input_state);
    CORE(retro_init);CORE(retro_load_game);CORE(retro_get_system_av_info);CORE(retro_run);
    CORE(retro_serialize_size);CORE(retro_serialize);CORE(retro_unserialize);CORE(retro_reset);
    CORE(retro_unload_game);CORE(retro_deinit);
#undef CORE
    retro_set_environment(env);retro_set_video_refresh(video);
    retro_set_audio_sample([](int16_t,int16_t){});
    retro_set_audio_sample_batch([](const int16_t*,size_t n){return n;});
    retro_set_input_poll([](){});retro_set_input_state([](unsigned,unsigned,unsigned,unsigned)->int16_t{return 0;});
    retro_init();
    std::ifstream in(argv[2],std::ios::binary);
    require(bool(in),"upstream homebrew missing");std::vector<char> rom((std::istreambuf_iterator<char>(in)),{});
    require(!rom.empty(),"empty homebrew");retro_game_info game{argv[2],rom.data(),rom.size(),nullptr};
    require(retro_load_game(&game),"load homebrew");
    retro_system_av_info av{};retro_get_system_av_info(&av);createContext();
    auto run=[&](unsigned n){unsigned before=f.frames;for(unsigned i=0;i<n;++i){
        retro_run();require(!f.shutdown&&!f.fallback,"core shutdown or fallback");
    }require(f.frames==before+n,"missing native frames");};
    auto runUntilContent=[&]{
        // Discard evidence from the previous lifecycle phase before
        // requiring pixels from the newly restored/resized/reset core.
        drainPixels();f.nonuniform=false;
        for(unsigned i=0;i<15&&!f.nonuniform;++i){run(8);drainPixels();}
        require(f.nonuniform,"no rendered bottom-screen content within 120 frames");
    };
    // Exercise state and console transitions with live frontend consumers.
    // In particular, never turn a stale readback into post-transition evidence.
    auto prepareLiveTransition=[&]{
        drainPixels();run(2);
        require(f.consumed-f.retired==2,"transition requires two outstanding image consumers");
        for(auto& pending:f.readbacks)pending.evidence=false;
        return f.slotWaits;
    };
    auto verifyLiveTransition=[&](unsigned beforeWaits,unsigned width,unsigned height){
        for(unsigned i=0;i<2;++i){
            run(1);require(f.width==width&&f.height==height,"unexpected transition geometry");
        }
        require(f.slotWaits>=beforeWaits+2,"both prior frontend consumers must retire");
    };
    runUntilContent();size_t size=retro_serialize_size();require(size>0&&size<128u*1024u*1024u,"save state size");
    std::vector<uint8_t> state(size);
    const auto beforeSaveWaits=prepareLiveTransition();
    const auto beforeSaveFrames=f.frames,beforeSaveImages=f.images;
    require(retro_serialize(state.data(),size),"serialize with live frontend consumers");
    require(f.frames==beforeSaveFrames&&f.images==beforeSaveImages&&!f.image&&!f.locked,
        "serialization published a frame or left a frontend transaction active");
    verifyLiveTransition(beforeSaveWaits,f.width,f.height);
    run(8);
    const auto beforeLoadWaits=prepareLiveTransition();
    const auto beforeLoadFrames=f.frames,beforeLoadImages=f.images;
    require(retro_unserialize(state.data(),size),"restore with live frontend consumers");
    require(f.frames==beforeLoadFrames&&f.images==beforeLoadImages&&!f.image&&!f.locked,
        "restore published a frame or left a frontend transaction active");
    verifyLiveTransition(beforeLoadWaits,f.width,f.height);
    runUntilContent();
    const unsigned oldWidth=f.width,oldHeight=f.height;
    // Keep old-size images leased by both frontend indices at the moment
    // the core switches resolution. Each must be retired before replacement.
    run(2);
    require(f.consumed-f.retired==2,"resize requires two outstanding images");
    for(auto& pending:f.readbacks)pending.evidence=false;
    const unsigned beforeResizeWaits=f.slotWaits;
    f.options["melonds_opengl_resolution"]="2";f.changed=true;
    for(unsigned i=0;i<2;++i){
        run(1);require(f.width==oldWidth*2&&f.height==oldHeight*2,"actual 2x output geometry");
    }
    require(f.slotWaits>=beforeResizeWaits+2,"both old-size frontend leases must retire");
    runUntilContent();
    // v5 promises device idle when the sync-index mask changes. Retire
    // only removed frontend slots, leaving the surviving slot's signaled
    // consumer owned until its next index-specific wait. This tests the
    // ring migration instead of draining all frontend bookkeeping first.
    auto migrateMask=[&](unsigned retained,unsigned added){
        prepareLiveTransition();
        require(retained<32&&added<32&&retained!=added&&
            (f.mask&(uint32_t(1)<<retained))&&!(f.mask&(uint32_t(1)<<added)),
            "invalid mask migration test setup");
        check(vkDeviceWaitIdle(f.context.device),"sync mask transition idle");
        for(unsigned n=0;n<32;++n)if(n!=retained)retirePixels(n);
        require(f.readbacks[retained].fence&&f.consumed-f.retired==1,
            "surviving frontend consumer must remain owned");
        const auto beforeWaits=f.slotWaits;
        f.mask=(uint32_t(1)<<retained)|(uint32_t(1)<<added);f.index=retained;
        run(2);
        require(f.slotWaits==beforeWaits+1&&f.consumed-f.retired==2,
            "mask migration must retire only the surviving consumer");
        runUntilContent();
    };
    migrateMask(3,5);
    migrateMask(5,31);
    require((f.seenIndices&0x80000029u)==0x80000029u,
        "sparse sync mask migration including bit 31 not exercised");
    // Shrink back while the new ring has outstanding consumers.
    run(2);require(f.consumed-f.retired==2,"downscale requires live leases");
    for(auto& pending:f.readbacks)pending.evidence=false;
    f.options["melonds_opengl_resolution"]="1";f.changed=true;
    for(unsigned i=0;i<2;++i){
        run(1);require(f.width==oldWidth&&f.height==oldHeight,"actual 1x output geometry");
    }
    runUntilContent();
    destroyContext();createContext();runUntilContent();
    const auto beforeResetWaits=prepareLiveTransition();
    const auto beforeResetFrames=f.frames,beforeResetImages=f.images;
    retro_reset();
    require(f.frames==beforeResetFrames&&f.images==beforeResetImages&&!f.image&&!f.locked,
        "console reset published a frame or left a frontend transaction active");
    verifyLiveTransition(beforeResetWaits,oldWidth,oldHeight);
    runUntilContent();
    // Reject a deliberately invalid frontend sync index before NDS::RunFrame.
    // The following retro_run must install a software renderer, not publish
    // an unowned image or repeatedly renegotiate Vulkan.
    drainPixels();
    require(f.maxOutstanding==2&&f.slotWaits>0&&f.consumed==f.frames&&f.retired==f.frames,
        "sparse frontend slots were not independently exercised");
    // Inject the failure with two outstanding frontend reads, rather than
    // accidentally proving safe fallback by draining the queue beforehand.
    run(2);
    require(f.consumed-f.retired==2,"fallback requires two outstanding image consumers");
    for(auto& pending:f.readbacks)pending.evidence=false;
    const unsigned nativeFrames=f.frames,nativeImages=f.images;
    f.expectSoftware=true;f.injectBadIndex=true;f.nonuniform=false;
    for(unsigned i=0;i<120&&(!f.fallback||!f.nonuniform||f.softwareFrames<8);++i){
        retro_run();
        require(!f.shutdown&&f.frames==nativeFrames&&f.images==nativeImages,
            "invalid sync index published a native frame or shut down the ROM");
    }
    require(f.fallback&&f.softwareFrames>=8&&f.nonuniform,
        "software renderer did not resume real ROM content after invalid sync index");
    require(f.retired==nativeFrames&&f.consumed==nativeFrames,
        "software fallback retained old frontend image consumers");
    f.injectBadIndex=false;
    destroyContext();retro_unload_game();retro_deinit();dlclose(lib);
    std::printf("PASS real ROM lifecycle, %u native frames, %u software fallback frames, %u slot-specific waits, state, live resize, mask migration, context recreation and reset\n",
        f.frames,f.softwareFrames,f.slotWaits);
}
