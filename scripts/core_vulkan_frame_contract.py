"""Pinned core Vulkan source contracts for Ambient's optional direct shader path.

Only the exported presentation image is modified. An older frontend ignores
the private descriptor and continues to receive standard set_image callbacks.
"""
from pathlib import Path

COMMAND = "0x24154u"
DESCRIPTOR = """
namespace {
struct AmbientVulkanFrameSource {
    uint32_t version, size;
    VkImage image;
    VkImageView view;
    VkFormat backingFormat;
    uint32_t width, height;
    VkImageUsageFlags usage;
    uint32_t mipLevels, arrayLayers;
    VkSampleCountFlagBits samples;
};
}
"""

def replace(source, old, new, label):
    if source.count(old) != 1:
        raise ValueError(f"{label}: pinned source anchor changed")
    return source.replace(old, new)

def require(source, markers, label):
    if any(source.count(marker) != 1 for marker in markers):
        raise ValueError(f"{label}: pinned allocation contract changed")

def prepare_swanstation(root):
    header = root / "src/common/vulkan/texture.h"
    implementation = root / "src/common/vulkan/texture.cpp"
    presentation = root / "src/core/gpu_hw_vulkan.cpp"
    h, c, p = (f.read_text() for f in (header, implementation, presentation))
    h = replace(h, "VkImageViewType view_type, VkImageTiling tiling, VkImageUsageFlags usage);",
        "VkImageViewType view_type, VkImageTiling tiling, VkImageUsageFlags usage, VkImageCreateFlags flags = 0);",
        "SwanStation texture declaration")
    c = replace(c, "VkImageViewType view_type, VkImageTiling tiling, VkImageUsageFlags usage)\n{",
        "VkImageViewType view_type, VkImageTiling tiling, VkImageUsageFlags usage, VkImageCreateFlags flags)\n{",
        "SwanStation texture definition")
    c = replace(c, "VkImageCreateInfo image_info = {VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,\n                                  nullptr,\n                                  0,",
        "VkImageCreateInfo image_info = {VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,\n                                  nullptr,\n                                  flags,",
        "SwanStation allocation flags")
    require(p, (
        "static constexpr VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |\n                                             VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;",
        "m_frame_view.create_info.format = FRAMEBUFFER_FORMAT;",
        "m_frame_view.create_info.subresourceRange = range;",
        "m_frame_texture.TransitionToLayout(cmdbuffer, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);",
    ), "SwanStation")
    p = replace(p,
        "m_frame_texture.Create(width, height, 1, 1, FRAMEBUFFER_FORMAT, VK_SAMPLE_COUNT_1_BIT, view_type, tiling, usage)",
        "m_frame_texture.Create(width, height, 1, 1, FRAMEBUFFER_FORMAT, VK_SAMPLE_COUNT_1_BIT, view_type, tiling, usage, VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT)",
        "SwanStation exported image")
    p = replace(p, '#include <cstring>\n', '#include <cstring>\n' + DESCRIPTOR, "SwanStation frame descriptor")
    anchor = "  m_ri->set_image(m_ri->handle, &m_frame_view, 0, nullptr, VK_QUEUE_FAMILY_IGNORED);"
    p = replace(p, anchor, anchor + """
  if (g_retro_environment_callback) {
    AmbientVulkanFrameSource proof {
      1u, static_cast<uint32_t>(sizeof(AmbientVulkanFrameSource)),
      m_frame_texture.GetImage(), m_frame_view.image_view, FRAMEBUFFER_FORMAT,
      m_frame_texture.GetWidth(), m_frame_texture.GetHeight(),
      VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
          VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
      1u, 1u, VK_SAMPLE_COUNT_1_BIT
    };
    (void)g_retro_environment_callback(0x24154u, &proof);
  }""", "SwanStation per-frame source proof")
    for f, source in ((header,h),(implementation,c),(presentation,p)):
        f.write_text(source)

def prepare_flycast(root):
    header = root / "core/rend/vulkan/texture.h"
    implementation = root / "core/rend/vulkan/texture.cpp"
    presentation = root / "core/rend/vulkan/vk_context_lr.cpp"
    h, c, p = (f.read_text() for f in (header, implementation, presentation))
    # Transfer-source usage is mandatory for exported libretro images.
    # It does not imply a CPU staging buffer; that is an independent request.
    h = replace(h,
        'void Init(u32 width, u32 height, vk::Format format, const vk::ImageUsageFlags& usage, const std::string& name = "");',
        'void Init(u32 width, u32 height, vk::Format format, const vk::ImageUsageFlags& usage, const std::string& name = "", bool readback = true, vk::ImageCreateFlags flags = {});',
        "Flycast attachment declaration")
    c = replace(c,
        "void FramebufferAttachment::Init(u32 width, u32 height, vk::Format format, const vk::ImageUsageFlags& usage, const std::string& name)",
        "void FramebufferAttachment::Init(u32 width, u32 height, vk::Format format, const vk::ImageUsageFlags& usage, const std::string& name, bool readback, vk::ImageCreateFlags flags)",
        "Flycast attachment definition")
    # Restrict replacements to the attachment method, not unrelated textures.
    start = c.index("void FramebufferAttachment::Init(")
    end = c.index("void TextureCache::Cleanup()", start)
    body = c[start:end]
    body = replace(body, "if (usage & vk::ImageUsageFlagBits::eTransferSrc)",
        "if (readback && (usage & vk::ImageUsageFlagBits::eTransferSrc))",
        "Flycast optional CPU staging")
    body = replace(body,
        "vk::ImageCreateInfo imageCreateInfo(vk::ImageCreateFlags(), vk::ImageType::e2D, format, vk::Extent3D(extent, 1), 1, 1, vk::SampleCountFlagBits::e1,",
        "vk::ImageCreateInfo imageCreateInfo(flags, vk::ImageType::e2D, format, vk::Extent3D(extent, 1), 1, 1, vk::SampleCountFlagBits::e1,",
        "Flycast allocation flags")
    require(body, ("vk::ImageTiling::eOptimal, usage,", "vk::ImageViewType::e2D,",
        "vk::ImageSubresourceRange(depth ? vk::ImageAspectFlagBits::eDepth : vk::ImageAspectFlagBits::eColor, 0, 1, 0, 1)"), "Flycast attachment")
    c = c[:start] + body + c[end:]
    p = replace(p, '#include <set>\n', '#include <set>\nextern retro_environment_t environ_cb;\n' + DESCRIPTOR,
        "Flycast frame descriptor")
    p = replace(p,
        'vk::ImageUsageFlagBits::eColorAttachment | vk::ImageUsageFlagBits::eSampled,\n\t\t\t\t"COLOR ATTACHMENT " + std::to_string(currentImage));',
        'vk::ImageUsageFlagBits::eColorAttachment | vk::ImageUsageFlagBits::eSampled | vk::ImageUsageFlagBits::eTransferSrc,\n\t\t\t\t"COLOR ATTACHMENT " + std::to_string(currentImage), false, vk::ImageCreateFlagBits::eMutableFormat);',
        "Flycast exported image usage")
    require(p, ("retro_image.create_info.format = VK_FORMAT_R8G8B8A8_UNORM;",
        "retro_image.image_layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;",
        "retro_image.create_info.subresourceRange.levelCount = 1;"), "Flycast frame view")
    anchor = "\tretro_render_if->set_image(retro_render_if->handle, &retro_image, 0, nullptr, vk::QueueFamilyIgnored);"
    p = replace(p, anchor, anchor + """
    if (environ_cb) {
        const auto actualExtent = colorAttachments[GetCurrentImageIndex()]->getExtent();
        AmbientVulkanFrameSource proof {
            1u, static_cast<uint32_t>(sizeof(AmbientVulkanFrameSource)),
            retro_image.create_info.image, retro_image.image_view, VK_FORMAT_R8G8B8A8_UNORM,
            actualExtent.width, actualExtent.height,
            VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
            1u, 1u, VK_SAMPLE_COUNT_1_BIT
        };
        (void)environ_cb(0x24154u, &proof);
    }""", "Flycast per-frame source proof")
    for f, source in ((header,h),(implementation,c),(presentation,p)):
        f.write_text(source)

CORE_SOURCES = {
    "swanstation": {"src/common/vulkan/texture.h", "src/common/vulkan/texture.cpp", "src/core/gpu_hw_vulkan.cpp"},
    "flycast": {"core/rend/vulkan/texture.h", "core/rend/vulkan/texture.cpp", "core/rend/vulkan/vk_context_lr.cpp"},
}

def prepare_vulkan_frame_contract(root, core):
    if core == "swanstation":
        prepare_swanstation(root)
    elif core == "flycast":
        prepare_flycast(root)
