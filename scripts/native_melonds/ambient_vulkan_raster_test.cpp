// SPDX-License-Identifier: GPL-3.0-or-later
#include "raster_abi.h"
#include "ambient_vulkan_target.h"
#include <cmath>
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
// Execute the actual translated clear shader, not a stand-in. Verify both
// DS color and attribute attachments by transfer readback after the fence.
static void executeClear(VkPhysicalDevice physical, VkDevice device, uint32_t family) {
    constexpr VkExtent2D extent{8,8};
    constexpr VkDeviceSize pixels = extent.width * extent.height * 4;
    constexpr VkDeviceSize readOffset = 256;
    constexpr VkDeviceSize bufferBytes = readOffset + 2*pixels;
    RasterImage color, attr, depth;
    const auto usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                       VK_IMAGE_USAGE_SAMPLED_BIT;
    check(color.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,usage,VK_IMAGE_ASPECT_COLOR_BIT), "color image");
    check(attr.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,usage,VK_IMAGE_ASPECT_COLOR_BIT), "attribute image");
    check(depth.initialize(physical,device,VK_FORMAT_D24_UNORM_S8_UINT,extent,1,
          VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
          VK_IMAGE_ASPECT_DEPTH_BIT), "depth image");
    VkImageView depthAttachment{};
    check(depth.layerView(0,VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT,depthAttachment), "depth attachment");
    TargetAttachment colors[2]{};
    for (unsigned i=0;i<2;++i) {
        colors[i].view = i ? attr.view() : color.view();
        colors[i].format = VK_FORMAT_R8G8B8A8_UNORM;
        colors[i].load = VK_ATTACHMENT_LOAD_OP_CLEAR;
        colors[i].initial = VK_IMAGE_LAYOUT_UNDEFINED;
    }
    TargetAttachment depthSpec{};
    depthSpec.view = depthAttachment;
    depthSpec.format = VK_FORMAT_D24_UNORM_S8_UINT;
    depthSpec.load = depthSpec.stencilLoad = VK_ATTACHMENT_LOAD_OP_CLEAR;
    depthSpec.stencilStore = VK_ATTACHMENT_STORE_OP_STORE;
    depthSpec.initial = VK_IMAGE_LAYOUT_UNDEFINED;
    depthSpec.final = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
    RasterTarget target;
    check(target.initialize(device,extent,colors,2,&depthSpec), "clear framebuffer");
    RasterProgram program;
    check(program.initialize(device, generated::clear), "clear shader");
    RasterState state;
    state.depth.depthTestEnable = state.depth.depthWriteEnable = VK_TRUE;
    VkPipeline pipeline{};
    check(program.createPipeline(target.pass(),0,state,VK_NULL_HANDLE,pipeline), "clear pipeline");
    VkBufferCreateInfo bc{};
    bc.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bc.size = bufferBytes;
    bc.usage = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    bc.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    VkBuffer buffer{};
    check(vkCreateBuffer(device,&bc,nullptr,&buffer), "buffer");
    VkMemoryRequirements requirements{};
    vkGetBufferMemoryRequirements(device,buffer,&requirements);
    VkMemoryAllocateInfo ai{};
    ai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    ai.allocationSize = requirements.size;
    require(memoryType(physical,requirements.memoryTypeBits,
                       VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                       ai.memoryTypeIndex), "coherent host memory");
    VkDeviceMemory memory{};
    check(vkAllocateMemory(device,&ai,nullptr,&memory), "buffer memory");
    check(vkBindBufferMemory(device,buffer,memory,0), "bind buffer");
    void* mapped=nullptr;
    check(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&mapped), "map buffer");
    const float vertices[]{-1,-1, 1,-1, -1,1, -1,1, 1,-1, 1,1};
    std::memcpy(mapped,vertices,sizeof(vertices));
    VkCommandPoolCreateInfo poolInfo{};
    poolInfo.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    poolInfo.queueFamilyIndex = family;
    VkCommandPool pool{};
    check(vkCreateCommandPool(device,&poolInfo,nullptr,&pool), "command pool");
    VkCommandBufferAllocateInfo alloc{};
    alloc.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    alloc.commandPool = pool;
    alloc.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    alloc.commandBufferCount = 1;
    VkCommandBuffer cmd{};
    check(vkAllocateCommandBuffers(device,&alloc,&cmd), "command buffer");
    VkCommandBufferBeginInfo begin{};
    begin.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    check(vkBeginCommandBuffer(cmd,&begin), "begin commands");
    VkClearValue clears[3]{};
    clears[2].depthStencil = {1.0f,0};
    require(target.begin(cmd,clears,3), "begin render target");
    alignas(16) uint32_t push[10]{}; // actual 40-byte cross-stage ABI
    push[0] = 0x400000;
    push[4] = 31; push[5] = 15; push[6] = 7; push[7] = 31;
    push[8] = 21; push[9] = 1;
    const VkViewport viewport{0,0,float(extent.width),float(extent.height),0,1};
    const VkRect2D rect{{0,0},extent};
    require(program.record(cmd,pipeline,VK_NULL_HANDLE,buffer,0,VK_NULL_HANDLE,0,6,
                           viewport,rect,push,sizeof(push)), "record DS clear");
    vkCmdEndRenderPass(cmd);
    VkImageMemoryBarrier barriers[2]{};
    for (unsigned i=0;i<2;++i) {
        auto& b = barriers[i];
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        b.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        b.oldLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        b.newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.image = i ? attr.image() : color.image();
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
    }
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                         VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,2,barriers);
    for (unsigned i=0;i<2;++i) {
        VkBufferImageCopy copy{};
        copy.bufferOffset = readOffset + i*pixels;
        copy.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        copy.imageExtent = {extent.width,extent.height,1};
        vkCmdCopyImageToBuffer(cmd,i ? attr.image() : color.image(),
                              VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
    }
    VkBufferMemoryBarrier host{};
    host.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
    host.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex = host.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    host.buffer = buffer;
    host.offset = readOffset;
    host.size = 2*pixels;
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
                         0,0,nullptr,1,&host,0,nullptr);
    check(vkEndCommandBuffer(cmd), "end commands");
    VkQueue queue{};
    vkGetDeviceQueue(device,family,0,&queue);
    VkFenceCreateInfo fenceInfo{};
    fenceInfo.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    VkFence fence{};
    check(vkCreateFence(device,&fenceInfo,nullptr,&fence), "draw fence");
    VkSubmitInfo submit{};
    submit.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &cmd;
    check(vkQueueSubmit(queue,1,&submit,fence), "submit clear");
    check(vkWaitForFences(device,1,&fence,VK_TRUE,10000000000ull), "retire clear");
    const auto* bytes = static_cast<const uint8_t*>(mapped) + readOffset;
    const int expected[2][4]{{255,123,58,255},{85,0,255,255}};
    for (unsigned i=0;i<2;++i) for (unsigned pixel=0;pixel<extent.width*extent.height;++pixel)
        for (unsigned ch=0;ch<4;++ch)
            require(std::abs(int(bytes[i*pixels+pixel*4+ch])-expected[i][ch])<=1,
                    "DS clear color/attribute mismatch");
    vkDestroyFence(device,fence,nullptr);
    vkDestroyCommandPool(device,pool,nullptr);
    vkUnmapMemory(device,memory);
    vkDestroyBuffer(device,buffer,nullptr);
    vkFreeMemory(device,memory,nullptr);
    vkDestroyPipeline(device,pipeline,nullptr);
    program.reset();
    target.reset();
    vkDestroyImageView(device,depthAttachment,nullptr);
    std::puts("PASS actual DS clear shader color and attribute attachment readback");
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
    executeClear(physical,device,family);
    vkDestroyPipelineCache(device, cache, nullptr);
    vkDestroyDevice(device, nullptr);
    vkDestroyInstance(instance, nullptr);
    std::printf("PASS %u native melonDS Vulkan programs and pipeline variants\n", tested);
}
