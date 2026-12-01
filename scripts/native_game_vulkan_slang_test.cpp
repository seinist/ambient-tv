// SPDX-License-Identifier: GPL-3.0-or-later
// Real offscreen Slang smoke through the production C-API host, not a GLSL substitute.
#include "vulkanslangpipeline.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <iostream>
#include <set>
#include <stdexcept>
#include <string>
#include <vector>

using libretrodroid::VulkanSlangPipeline;

static void require(bool value, const std::string& message) {
    if (!value) throw std::runtime_error(message);
}
static void check(VkResult result, const char* operation) {
    require(result == VK_SUCCESS, std::string(operation) + ": " + std::to_string(result));
}

// Only librashader receives this dispatch proxy; fixture images/commands still
// use the real loader. Each armed site returns one legal allocation failure,
// then forwards normally, including when the runtime builds passes in parallel.
enum class Fault { None, DescriptorSets, GraphicsPipeline, Framebuffer };
static std::atomic<Fault> armedFault { Fault::None };
static std::atomic<unsigned> injectedFaults { 0 };
static std::atomic<unsigned> descriptorSetCalls { 0 };
static std::atomic<unsigned> physicalPropertyLookups { 0 };
static bool inject(Fault site) {
    if (!armedFault.compare_exchange_strong(site, Fault::None)) return false;
    ++injectedFaults;
    return true;
}
static void arm(Fault site) { injectedFaults = 0; armedFault = site; }
static VKAPI_ATTR VkResult VKAPI_CALL faultDescriptorSets(VkDevice device,
    const VkDescriptorSetAllocateInfo* info, VkDescriptorSet* sets) {
    ++descriptorSetCalls;
    if (inject(Fault::DescriptorSets)) {
        std::fill_n(sets, info->descriptorSetCount, VK_NULL_HANDLE);
        return VK_ERROR_OUT_OF_DEVICE_MEMORY;
    }
    return vkAllocateDescriptorSets(device, info, sets);
}
static VKAPI_ATTR VkResult VKAPI_CALL faultGraphicsPipeline(VkDevice device, VkPipelineCache cache,
    uint32_t count, const VkGraphicsPipelineCreateInfo* info,
    const VkAllocationCallbacks* allocator, VkPipeline* pipelines) {
    if (inject(Fault::GraphicsPipeline)) {
        std::fill_n(pipelines, count, VK_NULL_HANDLE);
        return VK_ERROR_OUT_OF_DEVICE_MEMORY;
    }
    return vkCreateGraphicsPipelines(device, cache, count, info, allocator, pipelines);
}
static VKAPI_ATTR VkResult VKAPI_CALL faultFramebuffer(VkDevice device,
    const VkFramebufferCreateInfo* info, const VkAllocationCallbacks* allocator, VkFramebuffer* frame) {
    if (inject(Fault::Framebuffer)) {
        *frame = VK_NULL_HANDLE;
        return VK_ERROR_OUT_OF_DEVICE_MEMORY;
    }
    return vkCreateFramebuffer(device, info, allocator, frame);
}
static PFN_vkVoidFunction faultFunction(const char* name) {
    if (std::strcmp(name, "vkAllocateDescriptorSets") == 0)
        return reinterpret_cast<PFN_vkVoidFunction>(faultDescriptorSets);
    if (std::strcmp(name, "vkCreateGraphicsPipelines") == 0)
        return reinterpret_cast<PFN_vkVoidFunction>(faultGraphicsPipeline);
    if (std::strcmp(name, "vkCreateFramebuffer") == 0)
        return reinterpret_cast<PFN_vkVoidFunction>(faultFramebuffer);
    return nullptr;
}
static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL faultDeviceProc(VkDevice device, const char* name) {
    if (const auto replacement = faultFunction(name)) return replacement;
    return vkGetDeviceProcAddr(device, name);
}
static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL faultInstanceProc(VkInstance instance, const char* name) {
    if (std::strcmp(name, "vkGetPhysicalDeviceProperties") == 0) ++physicalPropertyLookups;
    if (std::strcmp(name, "vkGetDeviceProcAddr") == 0)
        return reinterpret_cast<PFN_vkVoidFunction>(faultDeviceProc);
    if (const auto replacement = faultFunction(name)) return replacement;
    return vkGetInstanceProcAddr(instance, name);
}

struct Device {
    VkInstance instance {};
    VkPhysicalDevice physical {};
    VkDevice device {};
    VkQueue queue {};
    VkCommandPool pool {};
    VkCommandBuffer commands {};
    VkBuffer staging {};
    VkDeviceMemory stagingMemory {};
    void* mapped {};
    static constexpr VkDeviceSize READBACK_OFFSET = 65536;
    static constexpr VkDeviceSize STAGING_SIZE = READBACK_OFFSET + 256 * 256 * 8;

    Device() {
        VkApplicationInfo app { VK_STRUCTURE_TYPE_APPLICATION_INFO };
        app.pApplicationName = "Ambient TV real Slang GPU smoke";
        app.apiVersion = VK_API_VERSION_1_1;
        VkInstanceCreateInfo instanceInfo { VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO };
        instanceInfo.pApplicationInfo = &app;
        check(vkCreateInstance(&instanceInfo, nullptr, &instance), "create instance");
        uint32_t count = 0;
        check(vkEnumeratePhysicalDevices(instance, &count, nullptr), "enumerate device count");
        require(count != 0, "no Vulkan device; install mesa-vulkan-drivers");
        std::vector<VkPhysicalDevice> devices(count);
        check(vkEnumeratePhysicalDevices(instance, &count, devices.data()), "enumerate devices");
        physical = devices.front();
        VkPhysicalDeviceProperties properties {};
        vkGetPhysicalDeviceProperties(physical, &properties);
        std::cout << "Vulkan device: " << properties.deviceName << std::endl;
        vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, nullptr);
        std::vector<VkQueueFamilyProperties> families(count);
        vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, families.data());
        uint32_t family = 0;
        while (family < count && !(families[family].queueFlags & VK_QUEUE_GRAPHICS_BIT)) ++family;
        require(family < count, "no graphics queue");
        const float priority = 1.0f;
        VkDeviceQueueCreateInfo queueInfo { VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO };
        queueInfo.queueFamilyIndex = family;
        queueInfo.queueCount = 1;
        queueInfo.pQueuePriorities = &priority;
        VkDeviceCreateInfo deviceInfo { VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO };
        deviceInfo.queueCreateInfoCount = 1;
        deviceInfo.pQueueCreateInfos = &queueInfo;
        check(vkCreateDevice(physical, &deviceInfo, nullptr, &device), "create device");
        vkGetDeviceQueue(device, family, 0, &queue);
        VkCommandPoolCreateInfo poolInfo { VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO };
        poolInfo.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        poolInfo.queueFamilyIndex = family;
        check(vkCreateCommandPool(device, &poolInfo, nullptr, &pool), "create command pool");
        VkCommandBufferAllocateInfo commandInfo { VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO };
        commandInfo.commandPool = pool;
        commandInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        commandInfo.commandBufferCount = 1;
        check(vkAllocateCommandBuffers(device, &commandInfo, &commands), "allocate commands");
        VkBufferCreateInfo bufferInfo { VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO };
        bufferInfo.size = STAGING_SIZE;
        bufferInfo.usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        check(vkCreateBuffer(device, &bufferInfo, nullptr, &staging), "create staging buffer");
        VkMemoryRequirements requirements {};
        vkGetBufferMemoryRequirements(device, staging, &requirements);
        stagingMemory = allocate(requirements, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        check(vkBindBufferMemory(device, staging, stagingMemory, 0), "bind staging memory");
        check(vkMapMemory(device, stagingMemory, 0, VK_WHOLE_SIZE, 0, &mapped), "map staging memory");
    }
    ~Device() {
        if (device) {
            vkDeviceWaitIdle(device);
            if (mapped) vkUnmapMemory(device, stagingMemory);
            if (staging) vkDestroyBuffer(device, staging, nullptr);
            if (stagingMemory) vkFreeMemory(device, stagingMemory, nullptr);
            if (pool) vkDestroyCommandPool(device, pool, nullptr);
            vkDestroyDevice(device, nullptr);
        }
        if (instance) vkDestroyInstance(instance, nullptr);
    }
    VkDeviceMemory allocate(const VkMemoryRequirements& requirements, VkMemoryPropertyFlags flags) {
        VkPhysicalDeviceMemoryProperties properties {};
        vkGetPhysicalDeviceMemoryProperties(physical, &properties);
        uint32_t type = 0;
        while (type < properties.memoryTypeCount &&
               (!(requirements.memoryTypeBits & (1u << type)) ||
                (properties.memoryTypes[type].propertyFlags & flags) != flags)) ++type;
        require(type < properties.memoryTypeCount, "no compatible memory type");
        VkMemoryAllocateInfo info { VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO };
        info.allocationSize = requirements.size;
        info.memoryTypeIndex = type;
        VkDeviceMemory memory {};
        check(vkAllocateMemory(device, &info, nullptr, &memory), "allocate memory");
        return memory;
    }
    void begin() {
        check(vkResetCommandBuffer(commands, 0), "reset commands");
        VkCommandBufferBeginInfo info { VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO };
        info.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        check(vkBeginCommandBuffer(commands, &info), "begin commands");
    }
    void submit() {
        check(vkEndCommandBuffer(commands), "end commands");
        VkSubmitInfo info { VK_STRUCTURE_TYPE_SUBMIT_INFO };
        info.commandBufferCount = 1;
        info.pCommandBuffers = &commands;
        check(vkQueueSubmit(queue, 1, &info, VK_NULL_HANDLE), "submit");
        check(vkQueueWaitIdle(queue), "wait for render/readback");
    }
    void barrier(VkImage image, VkImageLayout before, VkImageLayout after,
                 VkAccessFlags sourceAccess, VkAccessFlags destinationAccess,
                 VkPipelineStageFlags sourceStage, VkPipelineStageFlags destinationStage) {
        VkImageMemoryBarrier info { VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER };
        info.srcAccessMask = sourceAccess;
        info.dstAccessMask = destinationAccess;
        info.oldLayout = before;
        info.newLayout = after;
        info.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        info.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        info.image = image;
        info.subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 };
        vkCmdPipelineBarrier(commands, sourceStage, destinationStage, 0, 0, nullptr, 0, nullptr, 1, &info);
    }
};

struct Image {
    Device& owner;
    VkImage image {};
    VkDeviceMemory memory {};
    Image(Device& owner, uint32_t width, uint32_t height, VkFormat format = VK_FORMAT_R8G8B8A8_UNORM, bool sampledOnly = false) : owner(owner) {
        VkImageCreateInfo info { VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO };
        info.imageType = VK_IMAGE_TYPE_2D;
        info.format = format;
        info.extent = { width, height, 1 };
        info.mipLevels = 1;
        info.arrayLayers = 1;
        info.samples = VK_SAMPLE_COUNT_1_BIT;
        info.tiling = VK_IMAGE_TILING_OPTIMAL;
        info.usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                     VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        if (sampledOnly) info.usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        check(vkCreateImage(owner.device, &info, nullptr, &image), "create image");
        VkMemoryRequirements requirements {};
        vkGetImageMemoryRequirements(owner.device, image, &requirements);
        memory = owner.allocate(requirements, 0);
        check(vkBindImageMemory(owner.device, image, memory, 0), "bind image memory");
    }
    ~Image() {
        vkDestroyImage(owner.device, image, nullptr);
        vkFreeMemory(owner.device, memory, nullptr);
    }
};

static unsigned edgePaletteIndex(uint32_t x, uint32_t y) {
    // Tiled corners and isolated diagonal pixels exercise the original Scale3x
    // corner/edge rules instead of comparing only a smooth color chart.
    return (x/3 + y/3 + ((x+y)%5 == 0 ? 1u : 0u)) % 4;
}

static void fillChart(void* output, uint32_t width, uint32_t height, bool edgePattern = false) {
    const uint8_t colors[][3] {
        {224,32,16}, {32,208,64}, {16,64,224}, {224,192,32},
        {192,32,208}, {32,208,208}, {224,128,64}, {96,48,160}
    };
    auto* pixels = static_cast<uint8_t*>(output);
    for (uint32_t y = 0; y < height; ++y) {
        for (uint32_t x = 0; x < width; ++x) {
            auto* pixel = pixels + (size_t(y)*width+x)*4;
            if (edgePattern) {
                std::memcpy(pixel, colors[edgePaletteIndex(x, y)], 3);
            } else if (y >= height/2) {
                pixel[0] = pixel[1] = pixel[2] = uint8_t(16 + x*224/(width-1));
            } else {
                const auto& color = colors[std::min(7u, x*8/width)];
                std::memcpy(pixel, color, 3);
            }
            pixel[3] = 255;
        }
    }
}

// Independent IEEE binary16 conversion for checking the readback against
// known source values, without relying on the shader's own transfer functions.
static float halfValue(uint16_t h) {
    const unsigned e = (h >> 10) & 31u, m = h & 1023u;
    const float sign = (h & 0x8000u) ? -1.0f : 1.0f;
    if (e == 0) return sign * std::ldexp(float(m), -24);
    require(e != 31u, "nonfinite FP16 reference");
    return sign * std::ldexp(float(1024u + m), int(e) - 25);
}

static void renderFrame(Device& d, VulkanSlangPipeline& pipeline, unsigned frame,
                        bool expectAllocationFailure = false, bool borrowInput = false, bool pq = false, bool fp16 = false, bool scrgb = false, bool palette = false, int flat = -1, bool sampledOnly = false,
                        std::vector<uint8_t>* capture = nullptr, bool edgePattern = false) {
    // The second frame shrinks both source and output while retaining the chain.
    const uint32_t sourceWidth = frame == 0 ? 32 : (edgePattern ? 17 : 16);
    const uint32_t sourceHeight = frame == 0 ? 24 : (edgePattern ? 13 : 12);
    const uint32_t contentWidth = frame == 0 ? 128 : (edgePattern ? 81 : 80);
    const uint32_t contentHeight = frame == 0 ? 96 : (edgePattern ? 61 : 60);
    const uint32_t border = 16;
    const uint32_t targetWidth = contentWidth + 2*border;
    const uint32_t targetHeight = contentHeight + 2*border;
    const VkFormat format = scrgb ? VK_FORMAT_R16G16B16A16_SFLOAT :
        pq ? VK_FORMAT_A2B10G10R10_UNORM_PACK32 : VK_FORMAT_R8G8B8A8_UNORM;
    const auto inputFormat = fp16 ? VK_FORMAT_R16G16B16A16_SFLOAT : format;
    const size_t pixelBytes = scrgb ? 8 : 4;
    Image input(d, sourceWidth, sourceHeight, inputFormat, sampledOnly);
    if (sampledOnly) require(borrowInput && !pq && !fp16 && pipeline.supportsSampledOnlySource(),
                             "software source must be sampled-only compatible");
    Image target(d, targetWidth, targetHeight, format);
    struct BorrowedView {
        VkDevice device;
        VkImageView view = VK_NULL_HANDLE;
        ~BorrowedView() { if (view) vkDestroyImageView(device, view, nullptr); }
    } borrowed {d.device};
    if (borrowInput) {
        require(pipeline.supportsBorrowedSource(), "missing borrowed-view runtime extension");
        VkImageViewCreateInfo info {VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        info.image = input.image;
        info.viewType = VK_IMAGE_VIEW_TYPE_2D;
        info.format = inputFormat;
        if (sampledOnly && !scrgb) info.components = {VK_COMPONENT_SWIZZLE_B, VK_COMPONENT_SWIZZLE_G,
                                             VK_COMPONENT_SWIZZLE_R, VK_COMPONENT_SWIZZLE_ONE};
        info.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        check(vkCreateImageView(d.device, &info, nullptr, &borrowed.view), "create borrowed source view");
    }
    fillChart(d.mapped, sourceWidth, sourceHeight, edgePattern);
    if (sampledOnly && !scrgb) {
        auto* bytes = static_cast<uint8_t*>(d.mapped);
        for (size_t i = 0; i < size_t(sourceWidth)*sourceHeight; ++i) {
            bytes[4*i] = 16; bytes[4*i+1] = 32;
            bytes[4*i+2] = uint8_t(192 + 32*(i % 2)); bytes[4*i+3] = 0;
        }
    }
    if (fp16 || scrgb) {
        // Exactly representable PQ code values; channels deliberately differ.
        // 0.125/0.25/0.5/0.75/1.0 are IEEE binary16 bit patterns.
        const uint16_t levels[] = {uint16_t(scrgb ? 0xb800 : 0x3000), 0x3400, 0x3800, uint16_t(scrgb ? 0x4400 : 0x3a00)};
        auto* bytes = static_cast<uint8_t*>(d.mapped);
        for (size_t i = 0; i < size_t(sourceWidth)*sourceHeight; ++i) {
            const size_t x = i % sourceWidth;
            const auto index = edgePattern ? edgePaletteIndex(uint32_t(x), uint32_t(i/sourceWidth)) : x*4/sourceWidth;
            const uint16_t pixel[] = {levels[index%4], levels[(index+1)%4],
                                      levels[(index+2)%4], 0x3c00};
            std::memcpy(bytes + i*8, pixel, 8);
        }
    } else if (pq) {
        auto* bytes = static_cast<uint8_t*>(d.mapped);
        for (size_t i = 0; i < size_t(sourceWidth)*sourceHeight; ++i) {
            auto* p = bytes + 4*i;
            const uint32_t r = uint32_t(p[0])*1023/255, g = uint32_t(p[1])*1023/255, b = uint32_t(p[2])*1023/255;
            const uint32_t packed = r | (g << 10) | (b << 20) | (3u << 30);
            std::memcpy(p, &packed, 4);
        }
    }
    std::array<float,3> reference {};
    if (flat >= 0) {
        require(fp16 || scrgb, "flat HDR fixture needs FP16 input");
        const uint16_t values[4] = {
            uint16_t(flat == 0 ? 0 : (scrgb ? 0xb800 : 0x3400)),
            uint16_t(flat == 0 ? 0 : 0x3800),
            uint16_t(flat == 0 ? 0 : (scrgb ? 0x4400 : 0x3a00)),
            0x3c00
        };
        for (unsigned c=0;c<3;c++) reference[c] = halfValue(values[c]);
        for (size_t i=0;i<size_t(sourceWidth)*sourceHeight;i++)
            std::memcpy(static_cast<uint8_t*>(d.mapped)+i*8, values, 8);
    }
    std::memset(static_cast<uint8_t*>(d.mapped) + Device::READBACK_OFFSET, 0xcd,
                size_t(targetWidth)*targetHeight*pixelBytes);
    d.begin();
    d.barrier(input.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
              0, VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);
    VkBufferImageCopy upload {};
    upload.imageSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 };
    upload.imageExtent = { sourceWidth, sourceHeight, 1 };
    vkCmdCopyBufferToImage(d.commands, d.staging, input.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &upload);
    d.barrier(input.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
              VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT,
              VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT);
    d.barrier(target.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
              0, VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);
    // Deliberately poisonous previous contents: the final pass must clear every
    // letterbox pixel even though it only draws within the 16px inset viewport.
    VkClearColorValue poison {};
    poison.float32[0] = poison.float32[2] = poison.float32[3] = 1.0f;
    const VkImageSubresourceRange range { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 };
    vkCmdClearColorImage(d.commands, target.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, &poison, 1, &range);
    d.barrier(target.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
              VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
              VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
    // Validate with real allocated handles before recording a real shader
    // frame. Invalid calls must not consume injected faults or poison the chain.
    if (!expectAllocationFailure) {
        const auto tryFrame = [&](VkImage src, VkFormat srcFormat, VkImage dst, VkFormat dstFormat) {
            return pipeline.record(d.commands, frame, src, srcFormat,
                sourceWidth, sourceHeight, dst, dstFormat, targetWidth, targetHeight,
                float(border), float(border), contentWidth, contentHeight,
                4.0f/3.0f, 60.0, borrowed.view);
        };
        require(!tryFrame(input.image,inputFormat,input.image,format), "aliased shader images accepted");
        require(!tryFrame(input.image,VK_FORMAT_UNDEFINED,target.image,format), "undefined source format accepted");
        require(!tryFrame(input.image,inputFormat,target.image,VK_FORMAT_UNDEFINED), "undefined target format accepted");
        require(pipeline.ready() && !pipeline.failed(), "invalid bindings poisoned shader chain");
    }
    const bool recorded = pipeline.record(d.commands, frame, input.image, inputFormat,
                            sourceWidth, sourceHeight, target.image, format,
                            targetWidth, targetHeight, float(border), float(border),
                            contentWidth, contentHeight, 4.0f/3.0f, 60.0, borrowed.view);
    if (!recorded || expectAllocationFailure) {
        // These commands were never submitted. Discard them BEFORE releasing
        // the failed chain's views/framebuffers and the fixture's input images.
        check(vkResetCommandBuffer(d.commands, 0), "discard incomplete shader frame");
        pipeline.releaseGpu();
        require(expectAllocationFailure && !recorded && injectedFaults == 1,
                "frame record failed unexpectedly or allocation fault was not reached/rejected");
        return;
    }
    d.barrier(target.image, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
              VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK_ACCESS_TRANSFER_READ_BIT,
              VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);
    VkBufferImageCopy download {};
    download.bufferOffset = Device::READBACK_OFFSET;
    download.imageSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 };
    download.imageExtent = { targetWidth, targetHeight, 1 };
    vkCmdCopyImageToBuffer(d.commands, target.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, d.staging, 1, &download);
    VkBufferMemoryBarrier host { VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER };
    host.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    host.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    host.buffer = d.staging;
    host.offset = Device::READBACK_OFFSET;
    host.size = size_t(targetWidth)*targetHeight*pixelBytes;
    vkCmdPipelineBarrier(d.commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                         0, 0, nullptr, 1, &host, 0, nullptr);
    d.submit();
    const auto* pixels = static_cast<const uint8_t*>(d.mapped) + Device::READBACK_OFFSET;
    std::set<uint32_t> contentColors;
    size_t visible = 0;
    bool extended = false, negative = false;
    for (uint32_t y = 0; y < targetHeight; ++y) {
        for (uint32_t x = 0; x < targetWidth; ++x) {
            const auto* pixel = pixels + (size_t(y)*targetWidth+x)*pixelBytes;
            uint32_t packed = 0;
            std::memcpy(&packed, pixel, 4);
            uint32_t rgb = pq ? packed & 0x3fffffffu :
                (uint32_t(pixel[0]) << 16 | uint32_t(pixel[1]) << 8 | pixel[2]);
            if (scrgb) {
                uint16_t channels[4];
                std::memcpy(channels,pixel,8);
                rgb = (channels[0]&0x7fffu) | (channels[1]&0x7fffu) | (channels[2]&0x7fffu);
                for (unsigned c=0;c<3;c++) {
                    require((channels[c]&0x7c00u)!=0x7c00u,"nonfinite FP16 output");
                    extended |= !(channels[c]&0x8000u) && channels[c]>0x3c00u;
                    negative |= (channels[c]&0x8000u) && (channels[c]&0x7fffu);
                }
            }
            const bool outside = x < border || x >= border+contentWidth ||
                                 y < border || y >= border+contentHeight;
            if (outside) {
                require(rgb == 0, "nonblack border at " + std::to_string(x) + "," + std::to_string(y));
            } else {
                contentColors.insert(rgb);
                if (sampledOnly && !scrgb) require((pixel[0] == 192 || pixel[0] == 224) && pixel[1] == 32 &&
                                         pixel[2] == 16 && pixel[3] == 255, "XRGB software view channel/nearest mismatch");
                if (rgb != 0) ++visible;
                if (flat >= 0 && x >= border+8 && x < border+contentWidth-8 &&
                    y >= border+8 && y < border+contentHeight-8) {
                    // Ignore the outer kernel footprint; every interior pixel
                    // must preserve a constant field. This detects accidental
                    // tone mapping, clipping, channel swaps and double transfer.
                    std::array<float,3> actual {};
                    if (scrgb) {
                        uint16_t channels[4];
                        std::memcpy(channels,pixel,8);
                        for (unsigned c=0;c<3;c++) actual[c]=halfValue(channels[c]);
                    } else {
                        for (unsigned c=0;c<3;c++)
                            actual[c]=float((packed >> (10*c)) & 1023u)/1023.0f;
                    }
                    const float tolerance = flat == 0 ? 0.003f : (scrgb ? 0.04f : 0.012f);
                    for (unsigned c=0;c<3;c++)
                        require(std::abs(actual[c]-reference[c]) <= tolerance,
                                "HDR flat-field channel " + std::to_string(c) +
                                " expected " + std::to_string(reference[c]) +
                                " actual " + std::to_string(actual[c]));
                }
            }
        }
    }
    if (flat < 0) {
        if (scrgb && !palette) require(extended && negative, "scRGB lost highlights or signed gamut values");
        require(contentColors.size() >= 2, "shader produced a uniform/empty image");
        require(visible > size_t(contentWidth)*contentHeight/4, "shader produced mostly empty content");
    }
    if (capture) capture->assign(pixels, pixels + size_t(targetWidth)*targetHeight*pixelBytes);
    // Alpha is deliberately not asserted: librashader clears RGBA(0,0,0,0),
    // while the production Android swapchain requires opaque composition.
}

static void softwareOriginalHistory(Device& d, const char* stock, const char* temporal,
                                    bool feedback = false, bool finalFeedback = false) {
    constexpr uint32_t width=16, height=12;
    const uint32_t outputWidth = finalFeedback ? width+4 : width;
    const uint32_t left = finalFeedback ? 2 : 0;
    const auto format=VK_FORMAT_R8G8B8A8_UNORM;
    const libretrodroid::SlangFrameGeometry geometry{width,height,outputWidth,height,float(left),0,width,height};
    // The source has no TRANSFER_SRC usage and uses a nonidentity XRGB view.
    Image source(d,width,height,format,true);
    Image canonical(d,width,height,format), output(d,outputWidth,height,format);
    struct View {
        VkDevice device;
        VkImageView imageView{};
        ~View() { if (imageView) vkDestroyImageView(device,imageView,nullptr); }
    } view{d.device};
    VkImageViewCreateInfo info{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
    info.image=source.image; info.viewType=VK_IMAGE_VIEW_TYPE_2D; info.format=format;
    info.components={VK_COMPONENT_SWIZZLE_B,VK_COMPONENT_SWIZZLE_G,
        VK_COMPONENT_SWIZZLE_R,VK_COMPONENT_SWIZZLE_ONE};
    info.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
    check(vkCreateImageView(d.device,&info,nullptr,&view.imageView),"history borrowed XRGB view");
    VulkanSlangPipeline normalizer, history;
    normalizer.setPresetPath(stock); history.setPresetPath(temporal);
    require(normalizer.ensure(d.instance,d.physical,d.device,d.queue,vkGetInstanceProcAddr,&geometry,0),
            "normalizer chain creation");
    // The unreflected graph fits, but its retained history/feedback does not.
    // Arm an existing constructor fault after the first rejection: the old
    // implementation would recompile and consume it on the next frame.
    const libretrodroid::SlangFrameGeometry overBudget = finalFeedback
        ? libretrodroid::SlangFrameGeometry{width,height,3840,2160,0,0,3840,2160}
        : feedback
        ? libretrodroid::SlangFrameGeometry{3072,2048,2560,1440,0,0,2560,1440}
        : libretrodroid::SlangFrameGeometry{2048,2048,outputWidth,height,float(left),0,width,height};
    const unsigned beforeRejection = descriptorSetCalls.load();
    require(!history.ensure(d.instance,d.physical,d.device,d.queue,faultInstanceProc,&overBudget,0) &&
            !history.ready() && !history.failed() && history.retryableGeometryRejection() && history.originalHistoryCount() == 0 &&
            history.passFeedbackMask() == 0, "reflected budget rejection must release the chain without poisoning it");
    const unsigned afterRejection = descriptorSetCalls.load();
    const unsigned propertiesAfterRejection = physicalPropertyLookups.load();
    require(afterRejection > beforeRejection && propertiesAfterRejection > 0,
            "test geometry was rejected before real chain construction");
    arm(Fault::DescriptorSets);
    for (unsigned frame=0; frame<120; ++frame) {
        require(!history.ensure(d.instance,d.physical,d.device,d.queue,faultInstanceProc,&overBudget,0) &&
                !history.ready() && !history.failed() && history.retryableGeometryRejection() && injectedFaults == 0,
                "reflected budget rejection recompiled or poisoned the chain");
    }
    require(armedFault == Fault::DescriptorSets && descriptorSetCalls == afterRejection,
            "rejected frame reached constructor allocation");
    require(physicalPropertyLookups == propertiesAfterRejection,
            "rejected frame repeatedly queried immutable device limits");
    armedFault = Fault::None;
    // The actual small-image render below proves that recovery recompiles
    // successfully and that old reflected state does not pollute the new chain.
    std::cout << "PASS 120 budget-rejected temporal frames without recompiling\n";
    require(history.ensure(d.instance,d.physical,d.device,d.queue,vkGetInstanceProcAddr,&geometry,0) &&
            !history.retryableGeometryRejection(), "history chain creation");
    require(normalizer.supportsSampledOnlySource() &&
            history.supportsSampledOnlySource() == feedback &&
            normalizer.originalHistoryCount() == 0 &&
            history.originalHistoryCount() == (feedback ? 0u : 1u) &&
            history.passFeedbackMask() == (feedback ? 1u : 0u),
            "compiled temporal capability classification");
    const uint8_t colors[][4]={{16,32,224,255},{48,208,64,255},{192,64,32,255}};
    float previousFinal[4]{};
    for (unsigned frame=0;frame<3;++frame) {
        auto* input=static_cast<uint8_t*>(d.mapped);
        for (size_t i=0;i<size_t(width)*height;++i) {
            input[4*i]=colors[frame][2]; input[4*i+1]=colors[frame][1];
            input[4*i+2]=colors[frame][0]; input[4*i+3]=0;
        }
        d.begin();
        d.barrier(source.image,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,0,
            VK_ACCESS_TRANSFER_WRITE_BIT,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT);
        VkBufferImageCopy copy{};
        copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        copy.imageExtent={width,height,1};
        vkCmdCopyBufferToImage(d.commands,d.staging,source.image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&copy);
        d.barrier(source.image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
            VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT);
        if (!feedback) {
            d.barrier(canonical.image,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,0,
                VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
            require(normalizer.record(d.commands,frame,source.image,format,width,height,canonical.image,format,width,height,
                0,0,width,height,4.0f/3.0f,60.0,view.imageView),"record XRGB normalization");
            d.barrier(canonical.image,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT);
        }
        d.barrier(output.image,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,0,
            VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
        // Pass feedback retains owned output textures, so it may
        // sample the borrowed nonidentity source directly. Original history
        // must read/copy the normalized transfer-capable image.
        require(history.record(d.commands,frame,feedback ? source.image : canonical.image,format,width,height,
            output.image,format,outputWidth,height,float(left),0,width,height,4.0f/3.0f,60.0,
            feedback ? view.imageView : VK_NULL_HANDLE),"record temporal shader");
        d.barrier(output.image,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_ACCESS_TRANSFER_READ_BIT,
            VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT);
        copy.bufferOffset=Device::READBACK_OFFSET;
        copy.imageExtent={outputWidth,height,1};
        vkCmdCopyImageToBuffer(d.commands,output.image,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,d.staging,1,&copy);
        VkBufferMemoryBarrier host{VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER};
        host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT; host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;
        host.srcQueueFamilyIndex=host.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        host.buffer=d.staging; host.offset=Device::READBACK_OFFSET; host.size=outputWidth*height*4;
        vkCmdPipelineBarrier(d.commands,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
            0,0,nullptr,1,&host,0,nullptr);
        d.submit();
        // Ignore the initial history fill, then verify the exact previous
        // canonical RGB value and alpha, not the current source or raw BGR.
        if (finalFeedback) {
            const auto* readback=static_cast<const uint8_t*>(d.mapped)+Device::READBACK_OFFSET;
            for (unsigned ch=0;ch<4;++ch) previousFinal[ch]=0.5f*(previousFinal[ch]+colors[frame][ch]);
            for (unsigned y=0;y<height;++y) for (unsigned x=0;x<width;++x)
                for (unsigned ch=0;ch<4;++ch)
                    require(std::abs(float(readback[4*(y*outputWidth+x+left)+ch])-previousFinal[ch])<=2.0f,
                            "final feedback initialization/letterbox recurrence mismatch");
        } else if (frame) {
            const auto* readback=static_cast<const uint8_t*>(d.mapped)+Device::READBACK_OFFSET;
            for (size_t i=0;i<size_t(width)*height;++i)
                for (unsigned ch=0;ch<4;++ch)
                    require(std::abs(int(readback[4*i+ch])-int(colors[frame-1][ch]))<=1,
                            "previous normalized software frame channel mismatch");
        }
    }
    history.releaseGpu();
    normalizer.releaseGpu();
    std::cout << (finalFeedback ? "PASS sampled-only final-pass feedback letterbox recurrence\n" :
                  feedback ? "PASS sampled-only software pass feedback previous-frame color reference\n"
                           : "PASS software original-history normalization and previous-frame color reference\n");
}

static void allocationFailures(Device& device, const char* preset) {
    for (const auto site : {Fault::DescriptorSets, Fault::GraphicsPipeline}) {
        const char* name = site == Fault::DescriptorSets ? "descriptor sets" : "graphics pipeline";
        std::cout << "Slang injected constructor failure: " << name << std::endl;
        VulkanSlangPipeline pipeline;
        pipeline.setPresetPath(preset);
        arm(site);
        const bool ready = pipeline.ensure(device.instance, device.physical, device.device,
                                            device.queue, faultInstanceProc);
        armedFault = Fault::None;
        check(vkDeviceWaitIdle(device.device), "wait after rejected chain construction");
        pipeline.releaseGpu();
        require(!ready && injectedFaults == 1, std::string("constructor fault was not reached/rejected: ") + name);
    }
    std::cout << "Slang injected frame failure: framebuffer" << std::endl;
    VulkanSlangPipeline pipeline;
    pipeline.setPresetPath(preset);
    require(pipeline.ensure(device.instance, device.physical, device.device, device.queue,
                             faultInstanceProc), "fault fixture chain creation failed");
    arm(Fault::Framebuffer);
    renderFrame(device, pipeline, 0, true);
    armedFault = Fault::None;
    // Validation runs through final VkDevice destruction in Device::~Device:
    // leaked constructor layouts/pools/cache or early-frame views fail the runner.
    std::cout << "PASS 2 real Slang constructor allocation failures / 1 unsubmitted frame failure\n";
}

static void testPresetTransferSelection() {
    VulkanSlangPipeline pipeline;
    const auto expect = [&](uint32_t expected) {
        for (uint32_t transfer = 0; transfer < 5; ++transfer) {
            require(pipeline.supportsTransfer(transfer) == (transfer == expected),
                    "preset transfer classification changed");
        }
        require(!pipeline.supportsTransfer(UINT32_MAX), "invalid transfer accepted");
    };
    expect(0);
    const char* const names[] = {"external-graph", "sharp-bilinear", "color-boost",
        "crt-light", "crt-geometry", "crt-aperture", "crt-glow", "ntsc", "sabr",
        "xbr-lv2", "xbrz-freescale", "super-eagle", "xsal-2x", "super-2xsai",
        "scalehq-2x", "scalefx", "gb-dmg", "gbc-grid"};
    const char* const suffixes[] = {"pq", "hlg", "scrgb"};
    for (const char* name : names) {
        for (uint32_t i = 0; i < 3; ++i) {
            const std::string file = std::string(name) + "-" + suffixes[i] + ".slangp";
            const std::string path = "/nonexistent/transfer-test/" + file;
            pipeline.setPresetPath(path);
            expect(i + 1);
            pipeline.setPresetPath(path);
            expect(i + 1);
            pipeline.releaseGpu();
            expect(i + 1);
            pipeline.setPresetPath(file); // original whitelist requires the slash
            expect(0);
            pipeline.setPresetPath(path + ".bak");
            expect(0);
            pipeline.setPresetPath("/nonexistent/transfer-test/other-" + file);
            expect(0);
        }
    }
    pipeline.setPresetPath("/nonexistent/transfer-test/gb-dmg-pq.slangp");
    expect(1);
    pipeline.setPresetPath("/nonexistent/transfer-test/unknown-pq.slangp");
    expect(0);
    pipeline.setPresetPath("/nonexistent/transfer-test/gb-dmg-scrgb.slangp");
    expect(3);
    pipeline.setPresetPath("");
    expect(0);
}

static void testOptimizedGraphParity(Device& device, const char* family, const char* candidate, const char* reference) {
    VulkanSlangPipeline optimized, baseline;
    optimized.setPresetPath(candidate);
    baseline.setPresetPath(reference);
    const uint32_t transfer = optimized.supportsTransfer(1) ? 1u :
        optimized.supportsTransfer(2) ? 2u : optimized.supportsTransfer(3) ? 3u : 0u;
    const bool pq = transfer == 1 || transfer == 2;
    const bool scrgb = transfer == 3;
    const libretrodroid::SlangFrameGeometry initial {32, 24, 160, 128, 16, 16, 128, 96};
    for (auto* pipeline : {&optimized, &baseline}) {
        require(pipeline->supportsTransfer(transfer), std::string(family) + " reference transfer mismatch");
        require(pipeline->ensure(device.instance, device.physical, device.device, device.queue,
                                 vkGetInstanceProcAddr, &initial, transfer), std::string(family) + " parity chain creation failed");
    }
    const unsigned frames = pq ? 6 : 4;
    for (unsigned frame = 0; frame < frames; ++frame) {
        const bool borrowed = frame % 2 == 1;
        const bool fp16 = pq && frame >= 4;
        const bool edges = frame >= 2;
        std::vector<uint8_t> expected, actual;
        renderFrame(device, baseline, frame, false, borrowed, pq, fp16, scrgb, false, -1, false, &expected, edges);
        renderFrame(device, optimized, frame, false, borrowed, pq, fp16, scrgb, false, -1, false, &actual, edges);
        require(!expected.empty() && actual == expected,
                std::string(family) + " native full-frame parity mismatch at frame " + std::to_string(frame));
    }
    optimized.releaseGpu();
    baseline.releaseGpu();
    std::cout <<  "PASS " << family << " native exact full-graph parity: " << candidate << " / " << frames << " frames\n";
}

int main(int argc, char** argv) {
    try {
        require(argc > 1, "usage: vulkan-slang-test ABSOLUTE_PRESET_PATH ...");
        testPresetTransferSelection();
        Device device;
        if (argc == 4 && (std::string(argv[1]) == "--scale3x-parity" ||
                          std::string(argv[1]) == "--jinc2-parity")) {
            const char* family = std::string(argv[1]) == "--scale3x-parity" ? "Scale3x" : "Jinc2";
            testOptimizedGraphParity(device, family, argv[2], argv[3]);
            return 0;
        }
        int standardPresets = 0;
        for (int i = 1; i < argc; ++i) {
            const bool finalFeedback = std::string(argv[i]) == "--software-final-feedback";
            const bool feedback = finalFeedback || std::string(argv[i]) == "--software-feedback";
            if (feedback || std::string(argv[i]) == "--software-history") {
                require(i+2 < argc, "temporal fixture needs stock and temporal presets");
                softwareOriginalHistory(device, argv[i+1], argv[i+2], feedback, finalFeedback);
                i += 2;
                continue;
            }
            ++standardPresets;
            std::cout << "Slang GPU: " << argv[i] << std::endl;
            VulkanSlangPipeline pipeline;
            pipeline.setPresetPath(argv[i]);
            const uint32_t transfer = pipeline.supportsTransfer(1) ? 1u :
                pipeline.supportsTransfer(2) ? 2u : pipeline.supportsTransfer(3) ? 3u : 0u;
            const bool pq = transfer == 1 || transfer == 2;
            const bool scrgb = transfer == 3;
            const bool palette = std::string(argv[i]).find("gb-dmg-scrgb.slangp") != std::string::npos;
            require(!pipeline.ensure(device.instance, device.physical, device.device, device.queue,
                                     vkGetInstanceProcAddr, nullptr, transfer ? 0u : 1u) &&
                    !pipeline.retryableGeometryRejection(), "wrong transfer must not allocate a filter chain");
            const libretrodroid::SlangFrameGeometry invalid {32, 24, 160, 128, 16, 16, 160, 96};
            const libretrodroid::SlangFrameGeometry valid {32, 24, 160, 128, 16, 16, 128, 96};
            require(!pipeline.ensure(device.instance, device.physical, device.device, device.queue,
                                     vkGetInstanceProcAddr, &invalid, transfer) && !pipeline.ready() && !pipeline.failed() &&
                    pipeline.retryableGeometryRejection(),
                    "invalid geometry allocated or poisoned the chain");
            require(pipeline.ensure(device.instance, device.physical, device.device, device.queue,
                                     vkGetInstanceProcAddr, &valid, transfer) &&
                    !pipeline.retryableGeometryRejection(), "ensure failed for " + std::string(argv[i]));
            // No fake non-null VkDevice is ever passed to the driver. A live
            // chain must reject missing handles or another dispatch before
            // reaching Vulkan, then remain usable on its original identity.
            require(!pipeline.ensure(device.instance, device.physical, device.device, VK_NULL_HANDLE,
                                     vkGetInstanceProcAddr, &valid, transfer) &&
                    pipeline.ready() && !pipeline.failed() && !pipeline.retryableGeometryRejection(),
                    "ready chain accepted missing graphics queue");
            require(!pipeline.ensure(device.instance, device.physical, VK_NULL_HANDLE, device.queue,
                                     vkGetInstanceProcAddr, &valid, transfer) &&
                    pipeline.ready() && !pipeline.failed() && !pipeline.retryableGeometryRejection(),
                    "ready chain accepted missing logical device");
            require(!pipeline.ensure(device.instance, device.physical, device.device, device.queue,
                                     faultInstanceProc, &valid, transfer) &&
                    pipeline.ready() && !pipeline.failed() && !pipeline.retryableGeometryRejection(),
                    "ready chain accepted different dispatch");
            require(pipeline.ensure(device.instance, device.physical, device.device, device.queue,
                                    vkGetInstanceProcAddr, &valid, transfer),
                    "original chain identity no longer usable");
            require(!pipeline.ensure(device.instance, device.physical, device.device, device.queue,
                                     vkGetInstanceProcAddr, &invalid, transfer) && pipeline.ready() && !pipeline.failed() &&
                    pipeline.retryableGeometryRejection(),
                    "invalid resize destroyed or poisoned the ready chain");
            renderFrame(device, pipeline, 0, false, false, pq, false, scrgb, palette);
            // The caller destroys the borrowed view after the submission, before
            // the next record retires its residuals. The chain must not destroy it.
            renderFrame(device, pipeline, 1, false, true, pq, false, scrgb, palette);
            renderFrame(device, pipeline, 2, false, true, pq, false, scrgb, palette);
            renderFrame(device, pipeline, 3, false, false, pq, false, scrgb, palette);
            if (pq) {
                renderFrame(device, pipeline, 4, false, true, true, true);
                renderFrame(device, pipeline, 5, false, false, true, true);
            }
            const std::string path(argv[i]);
            if (path.find("/software-pixel.slangp") != std::string::npos) {
                renderFrame(device, pipeline, 4, false, true, false, false, false, false, -1, true);
                std::cout << "PASS sampled-only XRGB source with opaque swizzled view and nearest sampling\n";
            }
            if (path.find("/sharp-bilinear-scrgb.slangp") != std::string::npos) {
                // No TRANSFER_SRC usage, and no UNORM conversion: signed
                // negative and >1 samples must survive the borrowed view.
                renderFrame(device, pipeline, 4, false, true, false, false, true, false, 1, true);
                std::cout << "PASS sampled-only signed FP16 software source reference\n";
            }
            const bool flatReference = path.find("/external-graph-") != std::string::npos &&
                (path.find("/fsr1/") != std::string::npos ||
                 path.find("/fsr-easu/") != std::string::npos ||
                 path.find("/nis/") != std::string::npos ||
                 path.find("/vectorscale/") != std::string::npos ||
                 path.find("/vectorscale-single-aa/") != std::string::npos);
            if (transfer && flatReference) {
                renderFrame(device, pipeline, 6, false, true, pq, pq, scrgb, false, 0);
                renderFrame(device, pipeline, 7, false, true, pq, pq, scrgb, false, 1);
                std::cout << "PASS HDR flat-field black and color reference: " << path << std::endl;
            }
            pipeline.releaseGpu(); // all submissions completed before chain/device destruction
        }
        std::cout << "PASS " << standardPresets << " real Slang presets / " << 4*standardPresets
                  << " SDR/packed GPU frames plus FP16 PQ fixtures; color-chart content, 16px black borders and shrinking source/target\n";
        allocationFailures(device, argv[1]);
        return 0;
    } catch (const std::exception& exception) {
        std::cerr << "FAIL: " << exception.what() << '\n';
        return 1;
    }
}
