// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <libretro_vulkan.h>
#include <vector>

namespace ambient::melonds::vk {
// Only trust independentBlend when the device creation wrapper has accepted
// our explicit feature request. Physical-device support alone is insufficient.
class RetroDeviceNegotiation {
public:
    static const VkApplicationInfo* application() noexcept {
        static const VkApplicationInfo info{VK_STRUCTURE_TYPE_APPLICATION_INFO,nullptr,
            "Ambient melonDS",1,"melonDS",1,VK_API_VERSION_1_1};
        return &info;
    }
    static bool create(retro_vulkan_context* out,VkInstance instance,VkPhysicalDevice gpu,
                       VkSurfaceKHR surface,PFN_vkGetInstanceProcAddr get,
                       retro_vulkan_create_device_wrapper_t createDevice,void* opaque) noexcept {
        accepted_={};
        if(!out||!instance||!gpu||!get||!createDevice)return false;
        // The current candidate links the system Vulkan loader. Do not
        // submit a custom driver's handles through that loader.
        if(get!=vkGetInstanceProcAddr)return false;
        const auto features=reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures>(get(instance,"vkGetPhysicalDeviceFeatures"));
        const auto properties=reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(get(instance,"vkGetPhysicalDeviceProperties"));
        const auto families=reinterpret_cast<PFN_vkGetPhysicalDeviceQueueFamilyProperties>(get(instance,"vkGetPhysicalDeviceQueueFamilyProperties"));
        const auto surfaceSupport=reinterpret_cast<PFN_vkGetPhysicalDeviceSurfaceSupportKHR>(get(instance,"vkGetPhysicalDeviceSurfaceSupportKHR"));
        const auto getQueue=reinterpret_cast<PFN_vkGetDeviceQueue>(get(instance,"vkGetDeviceQueue"));
        if(!features||!properties||!families||!getQueue||(surface&&!surfaceSupport))return false;
        VkPhysicalDeviceFeatures supported{};features(gpu,&supported);
        VkPhysicalDeviceProperties props{};properties(gpu,&props);
        if(!supported.independentBlend||props.apiVersion<VK_API_VERSION_1_1)return false;
        uint32_t count=0;families(gpu,&count,nullptr);
        if(!count||count>256)return false;
        try {
            std::vector<VkQueueFamilyProperties> queues(count);
            families(gpu,&count,queues.data());
            if(count>queues.size())return false;
            for(uint32_t i=0;i<count;++i){
                constexpr VkQueueFlags needed=VK_QUEUE_GRAPHICS_BIT|VK_QUEUE_COMPUTE_BIT;
                if(!queues[i].queueCount||(queues[i].queueFlags&needed)!=needed)continue;
                VkBool32 present=VK_TRUE;
                if(surface&&(surfaceSupport(gpu,i,surface,&present)!=VK_SUCCESS||!present))continue;
                constexpr float priority=1.f;
                VkDeviceQueueCreateInfo q{};q.sType=VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
                q.queueFamilyIndex=i;q.queueCount=1;q.pQueuePriorities=&priority;
                VkPhysicalDeviceFeatures enabled{};enabled.independentBlend=VK_TRUE;
                VkDeviceCreateInfo ci{};ci.sType=VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
                ci.queueCreateInfoCount=1;ci.pQueueCreateInfos=&q;ci.pEnabledFeatures=&enabled;
                const auto device=createDevice(gpu,opaque,&ci);
                if(!device)return false;
                VkQueue queue{};getQueue(device,i,0,&queue);
                // The frontend's create wrapper owns device creation.
                // Do not admit an incomplete queue contract, even if a
                // buggy loader returned a device with no requested queue.
                if(!queue)return false;
                out->gpu=gpu;out->device=device;out->queue=queue;out->queue_family_index=i;
                out->presentation_queue=queue;out->presentation_queue_family_index=i;
                accepted_={gpu,device,queue,i};
                return true;
            }
        }catch(...){return false;}
        return false;
    }
    static void destroy() noexcept {accepted_={};}
    // Independent blend alone is not sufficient. All native submissions
    // and command pools must use the exact graphics queue and family
    // negotiated with the frontend, on the same physical device.
    static bool accepts(VkPhysicalDevice gpu,VkDevice device,VkQueue queue,uint32_t family) noexcept {
        return gpu&&device&&queue&&gpu==accepted_.gpu&&device==accepted_.device&&
            queue==accepted_.queue&&family==accepted_.family;
    }
    static retro_hw_render_context_negotiation_interface_vulkan& interface() noexcept {
        static auto value=[]{
            retro_hw_render_context_negotiation_interface_vulkan i{};
            i.interface_type=RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN;
            i.interface_version=2;i.get_application_info=application;
            i.create_device2=create;i.destroy_device=destroy;
            return i;
        }();
        return value;
    }
private:
    struct Identity {VkPhysicalDevice gpu;VkDevice device;VkQueue queue;uint32_t family;};
    inline static Identity accepted_{};
};
} // namespace ambient::melonds::vk
