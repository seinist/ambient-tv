// Real core lifecycle smoke test. No proprietary ROMs or firmware required.
#include <libretro.h>
#include <libretro_vulkan.h>
#include <dlfcn.h>
#include <cstdio>
#include <cstdlib>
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
struct Frontend {
    std::map<std::string,std::string> options{
        {"melonds_console_mode","ds"},{"melonds_boot_mode","direct"},
        {"melonds_sysfile_mode","builtin"},{"melonds_render_mode","vulkan"},
        {"melonds_opengl_resolution","1"}};
    std::string dir;
    retro_hw_render_callback hw{};
    const retro_hw_render_context_negotiation_interface_vulkan* negotiation{};
    retro_hw_render_interface_vulkan iface{};
    retro_vulkan_context context{};
    VkInstance instance{};
    const retro_vulkan_image* image{};
    unsigned index{},images{},frames{};
    bool changed{},locked{},live{},shutdown{},fallback{};
} f;
void defaults(const retro_core_option_v2_definition* d){
    if(d)for(;d->key;++d)if(d->default_value)f.options.emplace(d->key,d->default_value);
}
bool env(unsigned cmd,void* data){
    switch(cmd){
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
void video(const void* data,unsigned width,unsigned height,size_t pitch){
    require(data==RETRO_HW_FRAME_BUFFER_VALID&&width&&height&&!pitch,"native hardware frame required");
    require(f.image&&f.image->image_view&&f.image->create_info.image,"published image required");
    require(f.images==f.frames+1&&!f.locked,"one image per video callback");
    ++f.frames;f.image=nullptr;f.index^=1;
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
    i.get_sync_index=[](void*){return uint32_t(f.index);};
    i.get_sync_index_mask=[](void*){return uint32_t(3);};
    i.wait_sync_index=[](void*){check(vkQueueWaitIdle(f.context.queue),"frontend slot retirement");};
    i.lock_queue=[](void*){require(!f.locked,"double lock");f.locked=true;};
    i.unlock_queue=[](void*){require(f.locked,"unbalanced unlock");f.locked=false;};
    i.set_image=[](void*,const retro_vulkan_image* image,uint32_t count,const VkSemaphore*,uint32_t family){
        require(image&&!count&&family==VK_QUEUE_FAMILY_IGNORED,"image publication contract");
        f.image=image;++f.images;};
    f.live=true;f.hw.context_reset();
}
void destroyContext(){
    check(vkDeviceWaitIdle(f.context.device),"context retirement");
    require(f.hw.context_destroy!=nullptr,"destroy callback");f.hw.context_destroy();f.live=false;
    if(f.negotiation->destroy_device)f.negotiation->destroy_device();
    vkDestroyDevice(f.context.device,nullptr);vkDestroyInstance(f.instance,nullptr);
    f.context={};f.instance={};f.iface={};f.image=nullptr;
}
}
int main(int argc,char** argv){
    require(argc==4,"usage: smoke core.so homebrew.nds tempdir");
    f.dir=argv[3];void* lib=dlopen(argv[1],RTLD_NOW|RTLD_LOCAL);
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
    run(32);size_t size=retro_serialize_size();require(size>0,"save state size");
    std::vector<uint8_t> state(size);require(retro_serialize(state.data(),size),"serialize");
    run(8);require(retro_unserialize(state.data(),size),"restore");run(8);
    f.options["melonds_opengl_resolution"]="2";f.changed=true;run(8);
    destroyContext();createContext();run(8);retro_reset();run(8);
    retro_unload_game();destroyContext();retro_deinit();dlclose(lib);
    std::printf("PASS real ROM lifecycle, %u native frames, state, resize, context recreation and reset\n",f.frames);
}
