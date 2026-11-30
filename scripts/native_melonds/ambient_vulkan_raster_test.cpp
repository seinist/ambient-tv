// SPDX-License-Identifier: GPL-3.0-or-later
#include "raster_abi.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>

using namespace ambient::melonds::vk;
static void check(VkResult r, const char* label) {
    if (r != VK_SUCCESS) { std::fprintf(stderr, "%s: %d\n", label, int(r)); std::exit(1); }
}
static void require(bool b, const char* label) {
    if (!b) { std::fprintf(stderr, "%s\n", label); std::exit(1); }
}
int main() {
    VkApplicationInfo app{};
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.apiVersion = VK_API_VERSION_1_1;
    VkInstanceCreateInfo ic{};
    ic.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ic.pApplicationInfo = &app;
    VkInstance instance{};
    check(vkCreateInstance(&ic, nullptr, &instance), "create instance");
    uint32_t count = 0;
    check(vkEnumeratePhysicalDevices(instance, &count, nullptr), "enumerate physical devices");
    require(count > 0, "no Vulkan device");
    std::vector<VkPhysicalDevice> devices(count);
    check(vkEnumeratePhysicalDevices(instance, &count, devices.data()), "enumerate physical devices");
    VkPhysicalDevice physical = devices[0];
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, nullptr);
    std::vector<VkQueueFamilyProperties> families(count);
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, families.data());
    uint32_t family = 0;
    while (family < count && !(families[family].queueFlags & VK_QUEUE_GRAPHICS_BIT)) ++family;
    require(family < count, "no graphics queue");
    VkPhysicalDeviceFeatures supported{};
    vkGetPhysicalDeviceFeatures(physical, &supported);
    require(supported.independentBlend, "independent attachment masks required");
    VkPhysicalDeviceFeatures features{};
    features.independentBlend = VK_TRUE;
    const float priority = 1.0f;
    VkDeviceQueueCreateInfo queue{};
    queue.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    queue.queueFamilyIndex = family;
    queue.queueCount = 1;
    queue.pQueuePriorities = &priority;
    VkDeviceCreateInfo dc{};
    dc.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    dc.queueCreateInfoCount = 1;
    dc.pQueueCreateInfos = &queue;
    dc.pEnabledFeatures = &features;
    VkDevice device{};
    check(vkCreateDevice(physical, &dc, nullptr, &device), "create device");
    VkPipelineCacheCreateInfo cc{};
    cc.sType = VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO;
    VkPipelineCache cache{};
    check(vkCreatePipelineCache(device, &cc, nullptr, &cache), "create pipeline cache");
    unsigned tested = 0;
    for (const auto* spec : generated::programs) {
        RasterProgram program;
        check(program.initialize(device, *spec), spec->name);
        require(program.layout() && program.descriptorLayout(), "missing binding layouts");
        const bool sprite = std::strcmp(spec->name, "sprite") == 0;
        const bool raster3d = std::strcmp(spec->name, "zbuffer") == 0 ||
            std::strcmp(spec->name, "wbuffer") == 0 || std::strcmp(spec->name, "clear") == 0 ||
            std::strcmp(spec->name, "clear-bitmap") == 0;
        const bool depth = sprite || raster3d;
        std::array<VkAttachmentDescription,3> attachments{};
        std::array<VkAttachmentReference,2> colors{};
        for (unsigned i = 0; i < spec->colorCount; ++i) {
            attachments[i].format = VK_FORMAT_R8G8B8A8_UNORM;
            attachments[i].samples = VK_SAMPLE_COUNT_1_BIT;
            attachments[i].loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR;
            attachments[i].storeOp = VK_ATTACHMENT_STORE_OP_STORE;
            attachments[i].initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
            attachments[i].finalLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
            colors[i] = {i, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        }
        VkAttachmentReference depthRef{spec->colorCount, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL};
        if (depth) {
            auto& a = attachments[spec->colorCount];
            a.format = sprite ? VK_FORMAT_D16_UNORM : VK_FORMAT_D24_UNORM_S8_UINT;
            a.samples = VK_SAMPLE_COUNT_1_BIT;
            a.loadOp = a.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_CLEAR;
            a.storeOp = a.stencilStoreOp = VK_ATTACHMENT_STORE_OP_STORE;
            a.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
            a.finalLayout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
            VkFormatProperties props{};
            vkGetPhysicalDeviceFormatProperties(physical, a.format, &props);
            require(props.optimalTilingFeatures & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT,
                    "DS depth attachment format unavailable");
        }
        VkSubpassDescription sub{};
        sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
        sub.colorAttachmentCount = spec->colorCount;
        sub.pColorAttachments = colors.data();
        sub.pDepthStencilAttachment = depth ? &depthRef : nullptr;
        VkRenderPassCreateInfo pc{};
        pc.sType = VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO;
        pc.attachmentCount = spec->colorCount + unsigned(depth);
        pc.pAttachments = attachments.data();
        pc.subpassCount = 1;
        pc.pSubpasses = &sub;
        VkRenderPass pass{};
        check(vkCreateRenderPass(device, &pc, nullptr, &pass), "render pass");
        RasterState state;
        state.depth.depthTestEnable = state.depth.depthWriteEnable = depth;
        state.depth.depthCompareOp = VK_COMPARE_OP_LESS;
        VkPipeline pipeline{};
        check(program.createPipeline(pass, 0, state, cache, pipeline), spec->name);
        require(pipeline != VK_NULL_HANDLE, "missing graphics pipeline");
        vkDestroyPipeline(device, pipeline, nullptr);
        pipeline = VK_NULL_HANDLE;
        if (raster3d) {
            state.depth.stencilTestEnable = VK_TRUE;
            state.depth.front.compareOp = VK_COMPARE_OP_EQUAL;
            state.depth.front.passOp = VK_STENCIL_OP_REPLACE;
            state.depth.back = state.depth.front;
            state.depth.depthWriteEnable = VK_FALSE;
            state.color[1].colorWriteMask = VK_COLOR_COMPONENT_B_BIT;
            state.color[0].blendEnable = VK_TRUE;
            state.color[0].srcColorBlendFactor = VK_BLEND_FACTOR_SRC_ALPHA;
            state.color[0].dstColorBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            state.color[0].srcAlphaBlendFactor = state.color[0].dstAlphaBlendFactor = VK_BLEND_FACTOR_ONE;
            state.color[0].alphaBlendOp = VK_BLEND_OP_MAX;
            check(program.createPipeline(pass, 0, state, cache, pipeline), "DS stencil/blend variant");
            vkDestroyPipeline(device, pipeline, nullptr);
        }
        vkDestroyRenderPass(device, pass, nullptr);
        program.reset();
        require(!program.layout() && !program.descriptorLayout(), "program teardown failed");
        std::printf("PASS pipeline %s\n", spec->name);
        ++tested;
    }
    require(tested == 13, "incomplete DS raster catalog");
    vkDestroyPipelineCache(device, cache, nullptr);
    vkDestroyDevice(device, nullptr);
    vkDestroyInstance(instance, nullptr);
    std::printf("PASS %u native melonDS Vulkan programs and pipeline variants\n", tested);
}
