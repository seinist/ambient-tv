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
    display_header = root / "src/core/gpu_hw_vulkan.h"
    h, c, p, d = (f.read_text() for f in (header, implementation, presentation, display_header))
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
    p = replace(p, '#include <cstring>\n', '#include <cstring>\n' + DESCRIPTOR + C_LEASE_DESCRIPTOR, "SwanStation frame descriptor")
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
    if (g_retro_environment_callback(0x24154u, &proof)) {
      AmbientVulkanFrameLease lease {
        1u, static_cast<uint32_t>(sizeof(AmbientVulkanFrameLease)),
        proof.image, proof.view, &m_ambient_frames[m_ambient_frame_index],
        +[](void* token) { ++static_cast<AmbientFrameSlot*>(token)->pins; },
        +[](void* token) { --static_cast<AmbientFrameSlot*>(token)->pins; }
      };
      (void)g_retro_environment_callback(0x24155u, &lease);
    }
  }""", "SwanStation per-frame source proof")
    # Two stable slots, one retained image at most. Rotate only when the
    # frontend actually pins the previous frame. Stock frontends keep using
    # slot zero with no extra allocation. Never render into a pinned slot.
    d = replace(d, """  Vulkan::Texture m_frame_texture;
  retro_vulkan_image m_frame_view = {};
  VkFramebuffer m_frame_framebuffer = VK_NULL_HANDLE;""", """  struct AmbientFrameSlot {
    Vulkan::Texture texture;
    retro_vulkan_image view = {};
    VkFramebuffer framebuffer = VK_NULL_HANDLE;
    unsigned pins = 0;
  };
  std::array<AmbientFrameSlot, 2> m_ambient_frames;
  unsigned m_ambient_frame_index = 0;""", "SwanStation presentation slots")
    p = replace(p, """  Vulkan::Util::SafeDestroyFramebuffer(m_frame_framebuffer);
  m_frame_texture.Destroy();""", """  for (auto& frame : m_ambient_frames) {
    Vulkan::Util::SafeDestroyFramebuffer(frame.framebuffer);
    frame.texture.Destroy();
    frame.view = {};
  }
  m_ambient_frame_index = 0;""", "SwanStation presentation retirement")
    p = replace(p, """  if (m_frame_texture.GetWidth() == width && m_frame_texture.GetHeight() == height)
    return true;""", """  if (m_ambient_frames[m_ambient_frame_index].pins) {
    const unsigned alternate = 1u - m_ambient_frame_index;
    if (m_ambient_frames[alternate].pins) return false;
    m_ambient_frame_index = alternate;
  }
  if (m_frame_texture.GetWidth() == width && m_frame_texture.GetHeight() == height &&
      m_frame_framebuffer != VK_NULL_HANDLE)
    return true;""", "SwanStation unpinned frame selection")
    p = replace(p, """  g_vulkan_context->DeferFramebufferDestruction(m_frame_framebuffer);
  m_frame_texture.Destroy(true);""", """  // DeferFramebufferDestruction takes the handle by value. Detach it
  // before a fallible allocation so retry/teardown cannot retire it twice.
  if (m_frame_framebuffer != VK_NULL_HANDLE)
    g_vulkan_context->DeferFramebufferDestruction(m_frame_framebuffer);
  m_frame_framebuffer = VK_NULL_HANDLE;
  m_frame_view = {};
  m_frame_texture.Destroy(true);""", "SwanStation transactional resize retirement")
    for field, member in (("m_frame_texture", "texture"), ("m_frame_view", "view"),
                          ("m_frame_framebuffer", "framebuffer")):
        p = p.replace(field, "m_ambient_frames[m_ambient_frame_index]." + member)
    for f, source in ((header,h),(implementation,c),(presentation,p),(display_header,d)):
        f.write_text(source)

def prepare_flycast(root):
    header = root / "core/rend/vulkan/texture.h"
    implementation = root / "core/rend/vulkan/texture.cpp"
    presentation = root / "core/rend/vulkan/vk_context_lr.cpp"
    context_header = root / "core/rend/vulkan/vk_context_lr.h"
    h, c, p, d = (f.read_text() for f in (header, implementation, presentation, context_header))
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
    p = replace(p, '#include <set>\n', '#include <set>\n#include <stdexcept>\nextern retro_environment_t environ_cb;\n' + DESCRIPTOR + C_LEASE_DESCRIPTOR,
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
        if (environ_cb(0x24154u, &proof)) {
            AmbientVulkanFrameLease lease {
                1u, static_cast<uint32_t>(sizeof(AmbientVulkanFrameLease)),
                proof.image, proof.view, colorAttachments[GetCurrentImageIndex()].get(),
                +[](void* token) { ++static_cast<FramebufferAttachment*>(token)->ambientPins; },
                +[](void* token) { --static_cast<FramebufferAttachment*>(token)->ambientPins; }
            };
            (void)environ_cb(0x24155u, &lease);
        }
    }""", "Flycast per-frame source proof")
    h = replace(h, "class FramebufferAttachment\n{\npublic:\n",
        "class FramebufferAttachment\n{\npublic:\n\tunsigned ambientPins = 0;\n",
        "Flycast stable image token")
    d = replace(d, "\tstd::vector<std::unique_ptr<FramebufferAttachment>> colorAttachments;",
        """\tstd::vector<std::unique_ptr<FramebufferAttachment>> colorAttachments;
    // At most one extra presentation attachment, allocated only if the
    // frontend retained the current sync-index image.
    std::unique_ptr<FramebufferAttachment> ambientAlternateAttachment;
    vk::UniqueFramebuffer ambientAlternateFramebuffer;""", "Flycast alternate scanout")
    p = replace(p, """\tif (colorAttachments[currentImage])
\t{
\t\tvk::Extent2D caExtent = colorAttachments[currentImage]->getExtent();""",
        """    if (colorAttachments[currentImage] && colorAttachments[currentImage]->ambientPins) {
        if (ambientAlternateAttachment && ambientAlternateAttachment->ambientPins)
            throw std::runtime_error("Both presentation attachments retained");
        // Preserve the pinned VkImage/View and its framebuffer. Only an
        // unpinned attachment may be selected, resized or put in flight.
        std::swap(colorAttachments[currentImage], ambientAlternateAttachment);
        std::swap(framebuffers[currentImage], ambientAlternateFramebuffer);
    }
\tif (colorAttachments[currentImage])
\t{
\t\tvk::Extent2D caExtent = colorAttachments[currentImage]->getExtent();""",
        "Flycast unpinned attachment selection")
    p = replace(p, "\tframebuffers.clear();\n\tcolorAttachments.clear();",
        "\tframebuffers.clear();\n    ambientAlternateFramebuffer.reset();\n\tcolorAttachments.clear();\n    ambientAlternateAttachment.reset();",
        "Flycast retire extra attachment before allocator")
    for f, source in ((header,h),(implementation,c),(presentation,p),(context_header,d)):
        f.write_text(source)


# The C cores expose their live allocation metadata, so no extra image allocation
# or guessed usage flags are needed. Keep this v1 proof restricted to SDR.
C_DESCRIPTOR = DESCRIPTOR.replace("namespace {\n", "").removesuffix("}\n")
C_LEASE_DESCRIPTOR = """
struct AmbientVulkanFrameLease {
    uint32_t version, size;
    VkImage image;
    VkImageView view;
    void *token;
    void (*retain)(void *);
    void (*release)(void *);
};
"""

def prepare_parallel_n64(root):
    path = root / "mupen64plus-video-paraLLEl/parallel.c"
    source = path.read_text()
    source = replace(source, "extern retro_environment_t environ_cb;\n",
                     "extern retro_environment_t environ_cb;\n" + C_DESCRIPTOR + C_LEASE_DESCRIPTOR,
                     "ParaLLEl N64 descriptor")
    # Callbacks must be defined after the core's image type is available.
    # The existing VI image pool excludes any externally referenced image.
    anchor_hold = "static void hold(granite_image_t **slot, granite_image_t *image)"
    source = replace(source, anchor_hold, """
static void ambient_vi_retain(void *p) { granite_image_ref((granite_image_t *)p); }
static void ambient_vi_release(void *p) { granite_image_unref((granite_image_t *)p); }
""" + anchor_hold, "ParaLLEl VI image ownership")
    anchor = "vulkan->set_image(vulkan->handle, &retro_images[index], 0, NULL, VK_QUEUE_FAMILY_IGNORED);"
    if source.count(anchor) != 2:
        raise ValueError("ParaLLEl N64: pinned frame callbacks changed")
    source = source.replace(anchor, anchor + """
    if (environ_cb && image->view &&
        image->info.type == VK_IMAGE_TYPE_2D && image->info.depth == 1 &&
        image->info.format == VK_FORMAT_R8G8B8A8_UNORM &&
        image->view->info.format == image->info.format &&
        image->view->info.base_level == 0 && image->view->info.base_layer == 0 &&
        image->view->info.view_type == VK_IMAGE_VIEW_TYPE_2D) {
        struct AmbientVulkanFrameSource proof = {
            1u, (uint32_t)sizeof(struct AmbientVulkanFrameSource),
            image->image, retro_images[index].image_view, image->info.format,
            image->info.width, image->info.height, image->info.usage,
            image->info.levels, image->info.layers, image->info.samples
        };
        if (environ_cb(0x24154u, &proof)) {
            struct AmbientVulkanFrameLease lease = {
                1u, (uint32_t)sizeof(struct AmbientVulkanFrameLease),
                proof.image, proof.view, image, ambient_vi_retain, ambient_vi_release
            };
            (void)environ_cb(0x24155u, &lease);
        }
    }""")
    path.write_text(source)

def prepare_beetle_psx(root):
    path = root / "rhi/rhi_lib_vulkan.c"
    source = path.read_text()
    # The pinned scanout cache only recycles an image when it is its sole
    # owner. An extra reference therefore protects both lifetime and pixels.
    require(source, ("if (c->reference_count.count != 1)\n         continue;",
        "static void image_add_reference(struct Image *self) { counter_add_ref(&self->reference_count); }",
        "static void image_release_reference(struct Image *self);"), "Beetle PSX retained scanout")
    lease = """
struct AmbientVulkanFrameLease {
    uint32_t version, size;
    VkImage image;
    VkImageView view;
    void *token;
    void (*retain)(void *);
    void (*release)(void *);
};
"""
    source = replace(source, '#include "libretro_vulkan.h"\n',
                     '#include "libretro_vulkan.h"\n' + C_DESCRIPTOR + lease,
                     "Beetle PSX descriptor")
    release = "static void image_release_reference(struct Image *self);"
    source = replace(source, release, release + """
static void ambient_scanout_retain(void *p) { image_add_reference((struct Image *)p); }
static void ambient_scanout_release(void *p) { image_release_reference((struct Image *)p); }
""", "Beetle PSX scanout reference callbacks")
    anchor = "vulkan->set_image(vulkan->handle, image, 0,\n         NULL, VK_QUEUE_FAMILY_IGNORED);"
    source = replace(source, anchor, anchor + """
   if (environ_cb && !show_vram) {
      const ImageCreateInfo *info = image_get_create_info(ih_get(&scanout));
      const ImageViewCreateInfo *view = imageview_get_create_info(image_get_view(ih_get(&scanout)));
      if (info->type == VK_IMAGE_TYPE_2D && info->depth == 1 &&
          ((!psx_hdr_active && info->format == VK_FORMAT_R8G8B8A8_UNORM) ||
           (psx_hdr_active && !psx_hdr_scrgb &&
              (info->format == VK_FORMAT_A2B10G10R10_UNORM_PACK32 ||
               info->format == VK_FORMAT_R16G16B16A16_SFLOAT)) ||
           (psx_hdr_active && psx_hdr_scrgb &&
              info->format == VK_FORMAT_R16G16B16A16_SFLOAT)) &&
          view->format == info->format && view->base_level == 0 && view->base_layer == 0 &&
          (view->swizzle.r == VK_COMPONENT_SWIZZLE_R || view->swizzle.r == VK_COMPONENT_SWIZZLE_IDENTITY) &&
          (view->swizzle.g == VK_COMPONENT_SWIZZLE_G || view->swizzle.g == VK_COMPONENT_SWIZZLE_IDENTITY) &&
          (view->swizzle.b == VK_COMPONENT_SWIZZLE_B || view->swizzle.b == VK_COMPONENT_SWIZZLE_IDENTITY) &&
          (view->swizzle.a == VK_COMPONENT_SWIZZLE_A || view->swizzle.a == VK_COMPONENT_SWIZZLE_IDENTITY)) {
         struct AmbientVulkanFrameSource proof = {
            1u, (uint32_t)sizeof(struct AmbientVulkanFrameSource),
            image->create_info.image, image->image_view, info->format,
            info->width, info->height, info->usage,
            info->levels, info->layers, info->samples
         };
         if (environ_cb(0x24154u, &proof)) {
            struct AmbientVulkanFrameLease lease = {
               1u, (uint32_t)sizeof(struct AmbientVulkanFrameLease),
               proof.image, proof.view, ih_get(&scanout),
               ambient_scanout_retain, ambient_scanout_release
            };
            (void)environ_cb(0x24155u, &lease);
         }
      }
   }""", "Beetle PSX per-frame source proof")
    path.write_text(source)

def prepare_mupen64plus(root):
    # prepare-ndk receives the libretro/ build directory for this core.
    path = root.parent / "mupen64plus-video-paraLLEl/rdp.cpp"
    source = path.read_text()
    # The per-scanout timeline signal was never consumed (the only wait
    # was commented out). It enqueues a second flush and a host-worker
    # notification before scanout(), which already drains and flushes the
    # command ring. Preserve SyncFull's separate emulated interrupt wait
    # and Granite's frame-context retirement; do not make RDP asynchronous.
    require(source, (
        "frontend->wait_for_timeline(frontend->signal_timeline());",
        "auto image = frontend->scanout(opts);",
        "frontend->begin_frame_context();",
    ), "Mupen64Plus RDP ordering")
    for old in (
        "static uint64_t pending_timeline_value, timeline_value;\n",
        "\t//frontend->wait_for_timeline(pending_timeline_value);\n\t//pending_timeline_value = timeline_value;\n",
        "\ttimeline_value = 0;\n\tpending_timeline_value = 0;\n",
        "\ttimeline_value = frontend->signal_timeline();\n\n",
    ):
        source = replace(source, old, "", "Mupen64Plus unused scanout timeline")
    source = replace(source, "extern retro_environment_t environ_cb;\n",
                     "extern retro_environment_t environ_cb;\n" + DESCRIPTOR + C_LEASE_DESCRIPTOR,
                     "Mupen64Plus Vulkan descriptor")
    anchor = "vulkan->set_image(vulkan->handle, &retro_images[index], 0, nullptr, VK_QUEUE_FAMILY_IGNORED);"
    if source.count(anchor) != 2:
        raise ValueError("Mupen64Plus: pinned scanout callbacks changed")
    # Granite allocates a new scanout for valid frames and only samples the
    # previous scanout for field blending. Invalid-input persistence returns
    # that same image without rewriting its pixels. The intrusive reference
    # keeps the image, its owned view and allocation alive across sync slots.
    # Do not advertise a guessed backing format, usage, extent or swizzle.
    source = source.replace(anchor, anchor + """
    if (environ_cb && image) {
        const auto &info = image->get_create_info();
        const auto &view = image->get_view().get_create_info();
        const auto identity = [](VkComponentSwizzle value, VkComponentSwizzle channel) {
            return value == VK_COMPONENT_SWIZZLE_IDENTITY || value == channel;
        };
        if (info.type == VK_IMAGE_TYPE_2D && info.depth == 1 &&
            info.format == VK_FORMAT_R8G8B8A8_UNORM && view.format == info.format &&
            view.base_level == 0 && view.base_layer == 0 &&
            info.levels == 1 && info.layers == 1 && info.samples == VK_SAMPLE_COUNT_1_BIT &&
            view.levels == 1 && view.layers == 1 &&
            view.view_type == VK_IMAGE_VIEW_TYPE_2D &&
            (info.usage & (VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)) ==
                (VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_SAMPLED_BIT) &&
            // Granite creates the default view from the image's swizzle,
            // but its Image constructor does not copy it to the wrapper.
            identity(info.swizzle.r, VK_COMPONENT_SWIZZLE_R) &&
            identity(info.swizzle.g, VK_COMPONENT_SWIZZLE_G) &&
            identity(info.swizzle.b, VK_COMPONENT_SWIZZLE_B) &&
            identity(info.swizzle.a, VK_COMPONENT_SWIZZLE_A) &&
            identity(view.swizzle.r, VK_COMPONENT_SWIZZLE_R) &&
            identity(view.swizzle.g, VK_COMPONENT_SWIZZLE_G) &&
            identity(view.swizzle.b, VK_COMPONENT_SWIZZLE_B) &&
            identity(view.swizzle.a, VK_COMPONENT_SWIZZLE_A)) {
            AmbientVulkanFrameSource proof {
                1u, static_cast<uint32_t>(sizeof(AmbientVulkanFrameSource)),
                image->get_image(), image->get_view().get_view(), info.format,
                info.width, info.height, info.usage, info.levels, info.layers, info.samples
            };
            if (environ_cb(0x24154u, &proof)) {
                AmbientVulkanFrameLease lease {
                    1u, static_cast<uint32_t>(sizeof(AmbientVulkanFrameLease)),
                    proof.image, proof.view, image.get(),
                    +[](void* token) { static_cast<Vulkan::Image*>(token)->add_reference(); },
                    +[](void* token) { static_cast<Vulkan::Image*>(token)->release_reference(); }
                };
                (void)environ_cb(0x24155u, &lease);
            }
        }
    }""")
    path.write_text(source)


# Only the final DS composition is redirected. The emulator's two original
# screen buffers and scaler scratch space retain their existing ownership.
MELONDS_OUTPUT_FRAME = """
class MelonDsDs::SoftwareRenderState::OutputFrame {
public:
    explicit OutputFrame(PixelBuffer& fallback) noexcept
        : data(fallback[0]), size(fallback.Size()), pitch(fallback.Stride()) {
        retro_framebuffer frame {};
        frame.width = size.x;
        frame.height = size.y;
        frame.access_flags = RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE;
        if (size.x && size.y &&
            retro::environment(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &frame) &&
            frame.data && frame.width == size.x && frame.height == size.y &&
            frame.format == RETRO_PIXEL_FORMAT_XRGB8888 &&
            (frame.access_flags & (RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE)) ==
                (RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE) &&
            reinterpret_cast<uintptr_t>(frame.data) % alignof(uint32_t) == 0 &&
            frame.pitch % sizeof(uint32_t) == 0 &&
            frame.pitch / sizeof(uint32_t) >= size_t(size.x) &&
            frame.pitch <= std::numeric_limits<size_t>::max() / size.y &&
            frame.pitch <= size_t(PTRDIFF_MAX) / size.y) {
            data = static_cast<uint32_t*>(frame.data);
            pitch = frame.pitch;
        }
    }

    OutputFrame(const OutputFrame&) = delete;
    OutputFrame& operator=(const OutputFrame&) = delete;
    unsigned Width() const noexcept { return size.x; }
    unsigned Height() const noexcept { return size.y; }
    glm::uvec2 Size() const noexcept { return size; }
    size_t Stride() const noexcept { return pitch; }
    uint32_t* operator[](unsigned y) noexcept {
        return reinterpret_cast<uint32_t*>(reinterpret_cast<unsigned char*>(data) + size_t(y) * pitch);
    }
    uint32_t& operator[](glm::uvec2 p) noexcept { return (*this)[p.y][p.x]; }
    void Clear() noexcept {
        for (unsigned y = 0; y < size.y; ++y)
            std::memset((*this)[y], 0, size_t(size.x) * sizeof(uint32_t));
    }
    void CopyRows(const uint32_t* src, glm::uvec2 dst, glm::uvec2 extent) noexcept {
        for (unsigned y = 0; y < extent.y; ++y)
            std::memcpy(&(*this)[glm::uvec2(dst.x, dst.y + y)],
                        src + size_t(y) * extent.x, size_t(extent.x) * sizeof(uint32_t));
    }
    void CopyDirect(const uint32_t* src, glm::uvec2 dst) noexcept {
        // AHardwareBuffer pitch can exceed the visible width. Never copy a
        // contiguous DS screen across allocator padding.
        if (pitch == size_t(NDS_SCREEN_WIDTH) * sizeof(uint32_t) && dst.x == 0)
            std::memcpy(&(*this)[dst], src, size_t(NDS_SCREEN_WIDTH) * NDS_SCREEN_HEIGHT * sizeof(uint32_t));
        else
            CopyRows(src, dst, glm::uvec2(NDS_SCREEN_WIDTH, NDS_SCREEN_HEIGHT));
    }
private:
    uint32_t* data;
    glm::uvec2 size;
    size_t pitch;
};
"""


# melonDS DS asks for desktop OpenGL and upstream turns OpenGL off on Android, so it drew in software
# only. core_melonds_gles.py ports the wrapper and the engine to OpenGL ES 3.2; the anchors below fit
# the wrapper to a frontend that creates its context once, before the game starts.
MELONDS_GLES_PATCHES = (
    ("cmake/FetchDependencies.cmake", """    FetchContent_Declare(
        ${name}
        GIT_REPOSITORY "${${VAR_NAME}_REPOSITORY_URL}"
        GIT_TAG "${${VAR_NAME}_REPOSITORY_TAG}"
    )
""", """    set(AMBIENT_PATCH "")
    if (name STREQUAL "melonDS")
        # CMake repeats this step on every configure; start from the pinned engine each time.
        set(AMBIENT_PATCH PATCH_COMMAND git checkout -q -f -- . COMMAND git clean -q -f -d -- src
            COMMAND python3 "${CMAKE_SOURCE_DIR}/ambient/core_melonds_gles.py"
            <SOURCE_DIR> --revision "${${VAR_NAME}_REPOSITORY_TAG}")
    endif()
    FetchContent_Declare(
        ${name}
        GIT_REPOSITORY "${${VAR_NAME}_REPOSITORY_URL}"
        GIT_TAG "${${VAR_NAME}_REPOSITORY_TAG}"
        ${AMBIENT_PATCH}
    )
"""),
    ("src/libretro/core/core.cpp", """        ParseConfig(Config);
        ApplyConfig(Config);
        UpdateConsole(Config, nds);
""", """        ParseConfig(Config);
        // The frontend chose between a hardware context and software frames when the game started.
        // Another renderer needs a restart; switching here would leave the picture black.
        if (std::optional<RenderMode> mode = _renderState.GetRenderMode())
            Config.SetConfiguredRenderer(*mode);
        ApplyConfig(Config);
        UpdateConsole(Config, nds);
"""),
    ("src/libretro/render/opengl.cpp", """#include <cstring>
#include <utility>
""", """#include <cstring>
#include <utility>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif
"""),
    ("src/libretro/render/opengl.cpp", """    // If this succeeds, the frontend fills in _hw_render's function pointers
""", """#ifdef __ANDROID__
    // Ask the device before the frontend: once it has a hardware context it cannot show
    // the software renderer's frames any more. An unreadable property decides nothing.
    char glesVersion[PROP_VALUE_MAX] {};
    if (__system_property_get("ro.opengles.version", glesVersion) > 0 && std::atoi(glesVersion) < 0x30002) {
        throw opengl_not_initialized_exception();
    }
#endif

    // If this succeeds, the frontend fills in _hw_render's function pointers
"""),
)


def prepare_melonds(root):
    """Direct software frames plus the OpenGL ES renderer, for the wrapper and the engine it fetches."""
    from core_melonds_gles import SHARED_HEADER_DIR, ported_headers, prepare_core_wrapper_sources
    prepare_melonds_software_frame(root)
    prepare_core_wrapper_sources(root)
    sources = {}
    for relative, old, new in MELONDS_GLES_PATCHES:
        source = sources.get(relative) or (root / relative).read_text()
        sources[relative] = replace(source, old, new, f"melonDS DS {relative}")
    for relative, source in sources.items():
        (root / relative).write_text(source)
    # Self-contained: the core's source package then carries the port that built it.
    patcher = SHARED_HEADER_DIR.parent / "core_melonds_gles.py"
    headers = root / "ambient" / SHARED_HEADER_DIR.name
    headers.mkdir(parents=True)
    (root / "ambient/core_melonds_gles.py").write_text(patcher.read_text())
    for name, content in ported_headers(patcher, SHARED_HEADER_DIR).items():
        (headers / name).write_text(content)


def prepare_melonds_software_frame(root):
    header = root / "src/libretro/render/software.hpp"
    implementation = root / "src/libretro/render/software.cpp"
    h, c = header.read_text(), implementation.read_text()
    h = replace(h, "        void CopyScreen(const uint32_t* src,",
        "        class OutputFrame;\n        void CopyScreen(OutputFrame& buffer, const uint32_t* src,", "melonDS copy target")
    h = replace(h, "        void DrawCursor(const InputState& input,",
        "        void DrawCursor(OutputFrame& buffer, const InputState& input,", "melonDS cursor target")
    h = replace(h, "        void CombineScreens(\n",
        "        void CombineScreens(\n            OutputFrame& buffer,\n", "melonDS composition target")
    c = replace(c, '#include "software.hpp"\n',
        '#include "software.hpp"\n#include "../environment.hpp"\n#include <cstring>\n#include <cstdint>\n#include <limits>\n', "melonDS framebuffer headers")
    c = replace(c, "// TODO: Consider using RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER\n",
        MELONDS_OUTPUT_FRAME + "\n", "melonDS frame-local target")
    anchor = "    PrepareBuffers(config, screenLayout);\n"
    if c.count(anchor) != 2:
        raise ValueError("melonDS render overloads changed")
    c = c.replace(anchor, anchor + "    OutputFrame buffer(this->buffer);\n")
    # Apply to both original and previously optimized compositor variants.
    # Function definitions are handled separately; all call sites are local.
    for name in ("CopyScreen", "DrawCursor", "CombineScreens"):
        definition = f"SoftwareRenderState::{name}("
        if c.count(definition) != 1:
            raise ValueError(f"melonDS {name} definition changed")
        c = c.replace(name + "(", name + "(buffer, ")
        c = replace(c, definition + "buffer, ", definition + "OutputFrame& buffer, ", "melonDS target parameter")
    # Tracy's capture still reads the output before retro_run returns. Its
    # input pitch is the mapped pitch, but its own destination is packed.
    c = replace(c, "buffer.Stride(), buffer.Stride());",
        "buffer.Width() * sizeof(uint32_t), buffer.Stride());", "melonDS Tracy packed destination")
    header.write_text(h)
    implementation.write_text(c)


def prepare_noods_software_frame(root):
    # NDK root is src/libretro, not the top-level source checkout.
    path = root / "libretro.cpp"
    source = path.read_text()
    source = replace(source, '#include <cstring>\n',
        '#include <cstring>\n#include <cstdint>\n#include <limits>\n', "NooDS software frame headers")
    start = "static void renderVideo()\n{"
    end = "static void renderAudio()\n{"
    require(source, (start, end), "NooDS video composition")
    begin = source.index(start)
    finish = source.index(end, begin)
    render = source[begin:finish]
    anchor = "  auto height = layout.minHeight << shift;\n"
    render = replace(render, anchor, anchor + """
  // The frontend owns this mapping until retro_run returns. Never store it
  // in videoBuffer or touch it from a later frame.
  uint32_t* output = videoBuffer.data();
  int stride = width;
  retro_framebuffer frame {};
  frame.width = width;
  frame.height = height;
  frame.access_flags = RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE;
  if (width > 0 && height > 0 && envCallback &&
      envCallback(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &frame) &&
      frame.data && frame.width == unsigned(width) && frame.height == unsigned(height) &&
      frame.format == RETRO_PIXEL_FORMAT_XRGB8888 &&
      (frame.access_flags & (RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE)) ==
          (RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE) &&
      reinterpret_cast<uintptr_t>(frame.data) % alignof(uint32_t) == 0 &&
      frame.pitch % sizeof(uint32_t) == 0 &&
      frame.pitch / sizeof(uint32_t) >= size_t(width) &&
      frame.pitch / sizeof(uint32_t) <= size_t(std::numeric_limits<int>::max()) / size_t(height) &&
      frame.pitch <= size_t(PTRDIFF_MAX) / size_t(height))
  {
    output = static_cast<uint32_t*>(frame.data);
    stride = int(frame.pitch / sizeof(uint32_t));
    // Fresh mappings need black gaps/background even if layout did not change.
    for (int y = 0; y < height; ++y)
      memset(output + y * stride, 0, size_t(width) * sizeof(uint32_t));
  }
""", "NooDS frame-local target")
    if render.count(", videoBuffer.data(),") != 3:
        raise ValueError("NooDS screen copy targets changed")
    render = render.replace(", videoBuffer.data(),", ", output,")
    if render.count("      width\n    );") != 3:
        raise ValueError("NooDS screen copy stride anchors changed")
    render = render.replace("      width\n    );", "      stride\n    );")
    render = replace(render, "        videoBuffer.data(), touchX, touchY,",
        "        output, touchX, touchY,", "NooDS cursor destination")
    render = replace(render, "        layout.minWidth << shift, (layout.botWidth / 256) << shift",
        "        stride, (layout.botWidth / 256) << shift", "NooDS cursor stride")
    render = replace(render, "  videoCallback(videoBuffer.data(), width, height, width * 4);",
        "  videoCallback(output, width, height, size_t(stride) * sizeof(uint32_t));", "NooDS video callback")
    path.write_text(source[:begin] + render + source[finish:])


# Framebuffer leases are applied in every profile, before optional hotpath patches.
SOFTWARE_CORE_PATCHES = {
    "fceumm": [["#include <stdint.h>\n","#include <stdint.h>\n#include <limits.h>\n"],["static void retro_run_blit(uint8_t *gfx)\n{","#if !defined(PSP) && !defined(RENDER_GSKIT_PS2)\n/* A software target is valid for this video callback only. In particular,\n * do not retain the pointer or accept a smaller or read-only surface. */\nstatic bpp_t *ambient_fceumm_target(bpp_t *fallback, unsigned width,\n      unsigned height, unsigned *pitch)\n{\n   struct retro_framebuffer fb = {0};\n   if (!width || !height || !environ_cb ||\n       (sizeof(bpp_t) == 2 && active_pixformat != RETRO_PIXEL_FORMAT_RGB565 &&\n          active_pixformat != RETRO_PIXEL_FORMAT_0RGB1555) ||\n       (sizeof(bpp_t) == 4 && active_pixformat != RETRO_PIXEL_FORMAT_XRGB8888))\n      return fallback;\n\n   fb.width = width;\n   fb.height = height;\n   fb.access_flags = RETRO_MEMORY_ACCESS_WRITE;\n   if (!environ_cb(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &fb) ||\n       !fb.data || fb.format != active_pixformat ||\n       fb.width != width || fb.height != height ||\n       !(fb.access_flags & RETRO_MEMORY_ACCESS_WRITE) ||\n       (uintptr_t)fb.data % sizeof(bpp_t) ||\n       fb.pitch % sizeof(bpp_t) || fb.pitch / sizeof(bpp_t) < width ||\n       fb.pitch > (unsigned)-1 || fb.pitch > (size_t)LONG_MAX ||\n       fb.pitch > (size_t)PTRDIFF_MAX / height)\n      return fallback;\n   *pitch = (unsigned)fb.pitch;\n   return (bpp_t*)fb.data;\n}\n#endif\n\nstatic void retro_run_blit(uint8_t *gfx)\n{"],["         struct retro_framebuffer fb = {0};\n         bpp_t *target = fceu_video_out;\n         size_t target_stride = (size_t)width;  /* in pixels */\n\n         fb.width  = width;\n         fb.height = height;\n         fb.access_flags = RETRO_MEMORY_ACCESS_WRITE;\n         if (environ_cb(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &fb)\n               && fb.format == active_pixformat\n               && fb.data\n               && (fb.pitch % sizeof(bpp_t)) == 0)\n         {\n            target        = (bpp_t *)fb.data;\n            target_stride = fb.pitch / sizeof(bpp_t);\n            pitch         = fb.pitch;\n         }","         bpp_t *target = ambient_fceumm_target(fceu_video_out, width, height, &pitch);\n         size_t target_stride = pitch / sizeof(bpp_t);  /* in pixels */"],["      nes_ntsc_blit(&nes_ntsc, (NES_NTSC_IN_T const*)gfx, (NES_NTSC_IN_T *)XDBuf,\n          NES_WIDTH, burst_phase, NES_WIDTH, NES_HEIGHT,\n          ntsc_video_out, NES_NTSC_WIDTH * sizeof(bpp_t));\n\n      width    = NES_WIDTH - crop_overscan_h_left - crop_overscan_h_right;\n      width    = NES_NTSC_OUT_WIDTH(width);\n      height   = NES_HEIGHT - crop_overscan_v_top - crop_overscan_v_bottom;\n      pitch    = NES_NTSC_WIDTH * sizeof(bpp_t);\n\n      /* Pass ntsc_video_out directly to the frontend with the wider\n       * source pitch instead of memcpy'ing into a tightly-packed\n       * fceu_video_out. video_cb's pitch parameter already lets the\n       * frontend skip past the unused right margin per scanline; the\n       * memcpy was redundant. Saves ~580 KB per frame at 32 bpp full\n       * NES_NTSC_OUT_WIDTH * NES_HEIGHT - i.e. ~35 MB/s of bandwidth\n       * at 60 fps. */\n      {\n         int32_t h_offset = (crop_overscan_h_left ? NES_NTSC_OUT_WIDTH(crop_overscan_h_left) : 0);\n         int32_t v_offset = crop_overscan_v_top;\n         const bpp_t *in = ntsc_video_out + h_offset + NES_NTSC_WIDTH * v_offset;\n         video_cb(in, width, height, pitch);\n      }\n","      /* The NTSC filter writes the entire uncropped image. Negotiate a\n       * target only for that geometry, so cropped output never overruns a\n       * smaller frontend surface or changes the existing filter phase. */\n      bpp_t *ntsc_target = ntsc_video_out;\n      pitch = NES_NTSC_WIDTH * sizeof(bpp_t);\n      if (!crop_overscan_h_left && !crop_overscan_h_right &&\n          !crop_overscan_v_top && !crop_overscan_v_bottom)\n         ntsc_target = ambient_fceumm_target(ntsc_video_out, NES_NTSC_OUT_WIDTH(NES_WIDTH),\n               NES_HEIGHT, &pitch);\n\n      nes_ntsc_blit(&nes_ntsc, (NES_NTSC_IN_T const*)gfx, (NES_NTSC_IN_T *)XDBuf,\n          NES_WIDTH, burst_phase, NES_WIDTH, NES_HEIGHT, ntsc_target, pitch);\n\n      width    = NES_WIDTH - crop_overscan_h_left - crop_overscan_h_right;\n      width    = NES_NTSC_OUT_WIDTH(width);\n      height   = NES_HEIGHT - crop_overscan_v_top - crop_overscan_v_bottom;\n\n      {\n         int32_t h_offset = (crop_overscan_h_left ? NES_NTSC_OUT_WIDTH(crop_overscan_h_left) : 0);\n         int32_t v_offset = crop_overscan_v_top;\n         const bpp_t *in = ntsc_target + h_offset + (pitch / sizeof(bpp_t)) * v_offset;\n         video_cb(in, width, height, pitch);\n      }\n"],["   /* Attempt to fetch extended game info */\n","   /* A previous game's pixel format is not evidence for this load. */\n   active_pixformat = RETRO_PIXEL_FORMAT_UNKNOWN;\n\n   /* Attempt to fetch extended game info */\n"],["void retro_unload_game(void)\n{\n","void retro_unload_game(void)\n{\n   active_pixformat = RETRO_PIXEL_FORMAT_UNKNOWN;\n"]],
    "prosystem": [["#include <stddef.h>\n","#include <stddef.h>\n#include <stdint.h>\n"],["   if (videoPixelBytes == 2)\n   {\n      BLIT_VIDEO_BUFFER(uint16_t, buffer, display_palette16, videoWidth, videoHeight, video_pitch, videoBuffer);\n   }\n   else\n   {\n      BLIT_VIDEO_BUFFER(uint32_t, buffer, display_palette32, videoWidth, videoHeight, video_pitch, videoBuffer);\n   }\n\n   video_cb(videoBuffer, videoWidth, videoHeight, videoWidth * videoPixelBytes);","   /* Palette conversion overwrites the complete visible frame. A loan is\n    * used only for this callback; Maria's persistent indexed surface stays owned\n    * by the core. The heap remains available if negotiation fails. */\n   uint8_t *ambient_target = videoBuffer;\n   struct retro_framebuffer ambient_frame = {0};\n   video_pitch = (uint32_t)videoWidth;\n   ambient_frame.width = (unsigned)videoWidth;\n   ambient_frame.height = (unsigned)videoHeight;\n   ambient_frame.access_flags = RETRO_MEMORY_ACCESS_WRITE;\n   if (videoWidth > 0 && videoWidth <= 320 && videoHeight > 0 && videoHeight <= 292 &&\n       (videoPixelBytes == 2 || videoPixelBytes == 4) &&\n       environ_cb && environ_cb(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &ambient_frame) &&\n       ambient_frame.data &&\n       ambient_frame.format == (videoPixelBytes == 2 ? RETRO_PIXEL_FORMAT_RGB565 : RETRO_PIXEL_FORMAT_XRGB8888) &&\n       ambient_frame.width == (unsigned)videoWidth && ambient_frame.height == (unsigned)videoHeight &&\n       (ambient_frame.access_flags & RETRO_MEMORY_ACCESS_WRITE) &&\n       (uintptr_t)ambient_frame.data % videoPixelBytes == 0 &&\n       ambient_frame.pitch % videoPixelBytes == 0 &&\n       ambient_frame.pitch >= (size_t)videoWidth * videoPixelBytes &&\n       ambient_frame.pitch / videoPixelBytes <= UINT32_MAX / (unsigned)videoHeight &&\n       ambient_frame.pitch <= (size_t)PTRDIFF_MAX / (unsigned)videoHeight)\n   {\n      ambient_target = (uint8_t*)ambient_frame.data;\n      video_pitch = (uint32_t)(ambient_frame.pitch / videoPixelBytes);\n   }\n\n   if (videoPixelBytes == 2)\n   {\n      BLIT_VIDEO_BUFFER(uint16_t, buffer, display_palette16, videoWidth, videoHeight, video_pitch, ambient_target);\n   }\n   else\n   {\n      BLIT_VIDEO_BUFFER(uint32_t, buffer, display_palette32, videoWidth, videoHeight, video_pitch, ambient_target);\n   }\n\n   video_cb(ambient_target, videoWidth, videoHeight, (size_t)video_pitch * videoPixelBytes);"]],
    "prboom": [["            && fb.format == want_fmt\n            && fb.pitch  == (size_t)SCREENPITCH)","            && fb.format == want_fmt\n            && fb.width == (unsigned)SCREENWIDTH\n            && fb.height == (unsigned)SCREENHEIGHT\n            && SCREENWIDTH > 0 && SCREENHEIGHT > 0\n            && (fb.access_flags & (RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE)) ==\n               (RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE)\n            && (uintptr_t)fb.data % (want_fmt == RETRO_PIXEL_FORMAT_RGB565 ? 2u : 4u) == 0\n            && SCREENPITCH > 0\n            && fb.pitch  == (size_t)SCREENPITCH\n            && fb.pitch % (want_fmt == RETRO_PIXEL_FORMAT_RGB565 ? 2u : 4u) == 0\n            && fb.pitch / (want_fmt == RETRO_PIXEL_FORMAT_RGB565 ? 2u : 4u) >= (size_t)SCREENWIDTH\n            && fb.pitch <= SIZE_MAX / (size_t)SCREENHEIGHT\n            && fb.pitch <= (size_t)PTRDIFF_MAX / (size_t)SCREENHEIGHT)"],
        # Menu Quit is a one-shot, successful end of this game, not a fatal error.
        ["static bool in_retro_run = false;",
         "static bool in_retro_run = false;\nstatic bool ambient_game_stopped = true;"],
        ["void retro_run(void)\n{\n   bool updated = false;\n\n   I_PollHDRPaperWhite();",
         """/* The frontend owns unload/deinit; never perform teardown inside a core callback. */
static bool ambient_finish_quit(void)
{
   if (ambient_game_stopped)
      return true;
   if (!quit_pressed)
      return false;
   ambient_game_stopped = true;
   in_retro_run = false;
   I_SafeExit(0);
   if (environ_cb)
      environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
   return true;
}

void retro_run(void)
{
   bool updated = false;

   if (ambient_finish_quit())
      return;

   I_PollHDRPaperWhite();"""],
        ["   if (quit_pressed)\n   {\n      environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);\n      I_SafeExit(1);\n      return;\n   }\n   D_DoomLoop();\n   I_UpdateSound();",
         """   if (ambient_finish_quit())
      return;
   D_DoomLoop();
   /* The current frame's menu/input may have requested Quit. Do not wait
    * for an additional frame (or produce more audio) to notify the host. */
   if (ambient_finish_quit())
      return;
   I_UpdateSound();"""],
        ["   char **argv = load_argv;\n\n   /* Free any leftover heap pointers",
         "   char **argv = load_argv;\n\n   ambient_game_stopped = true;\n   in_retro_run = false;\n\n   /* Free any leftover heap pointers"],
        ["   return true;\n\nfailed:\n   {\n      struct retro_message msg;",
         "   quit_pressed = false;\n   ambient_game_stopped = false;\n   return true;\n\nfailed:\n   {\n      struct retro_message msg;"],
        ["void retro_unload_game(void)\n{\n   D_DoomDeinit();",
         "void retro_unload_game(void)\n{\n   ambient_game_stopped = true;\n   in_retro_run = false;\n   D_DoomDeinit();"],
    ],
    "pokemini": [
        [
            "#include <stdint.h>\n",
            "#include <stdint.h>\n#include <limits.h>\n"
        ],
        [
            "\t// Fetch, process and output video\n\tPokeMini_VideoBlit((uint16_t *)video_buffer, pix_pitch);",
            "\t// The normal LCD blit overwrites every pixel; use frontend memory for this frame only.\n\t// Screen rumble rotates a tightly packed persistent buffer, so keep its exact legacy path.\n\tuint16_t *ambient_output = video_buffer;\n\tint ambient_pitch = pix_pitch;\n\tstruct retro_framebuffer ambient_frame = {0};\n\tambient_frame.width = video_width;\n\tambient_frame.height = video_height;\n\tambient_frame.access_flags = RETRO_MEMORY_ACCESS_WRITE;\n\tif ((!PokeMini_Rumbling || !CommandLine.rumblelvl) && video_width && video_height &&\n\t    environ_cb && environ_cb(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &ambient_frame) &&\n\t    ambient_frame.data && ambient_frame.format == RETRO_PIXEL_FORMAT_RGB565 &&\n\t    ambient_frame.width == video_width && ambient_frame.height == video_height &&\n\t    (ambient_frame.access_flags & RETRO_MEMORY_ACCESS_WRITE) &&\n\t    (uintptr_t)ambient_frame.data % sizeof(uint16_t) == 0 &&\n\t    ambient_frame.pitch % sizeof(uint16_t) == 0 &&\n\t    ambient_frame.pitch / sizeof(uint16_t) >= video_width &&\n\t    ambient_frame.pitch / sizeof(uint16_t) <= (size_t)INT_MAX / video_height &&\n\t    ambient_frame.pitch <= (size_t)PTRDIFF_MAX / video_height)\n\t{\n\t\tambient_output = (uint16_t*)ambient_frame.data;\n\t\tambient_pitch = (int)(ambient_frame.pitch / sizeof(uint16_t));\n\t}\n\tPokeMini_VideoBlit(ambient_output, ambient_pitch);"
        ],
        [
            "\tvideo_cb(video_buffer, video_width, video_height, video_width * 2/*Pitch*/);",
            "\tvideo_cb(ambient_output, video_width, video_height, (size_t)ambient_pitch * sizeof(uint16_t));"
        ]
    ]

}


TYRQUAKE_ANDROID_PATCHES = [
    ["include $(CORE_DIR)/Makefile.common\n", "RHI_HAVE_VULKAN := 1\ninclude $(CORE_DIR)/Makefile.common\n"],
    ["-D__LIBRETRO__ -DANDROID $(INCFLAGS)\n", "-D__LIBRETRO__ -DANDROID -DRHI_HAVE_VULKAN $(INCFLAGS)\n"],
]

TYRQUAKE_FRAME_PATCHES = [
        [
            "         && fb.pitch >= pitch)\n",
            "         && (fb.access_flags & RETRO_MEMORY_ACCESS_WRITE)\n         && (uintptr_t)fb.data % sizeof(uint16_t) == 0\n         && fb.pitch % sizeof(uint16_t) == 0\n         && fb.pitch >= pitch && height > 0\n         && fb.pitch <= SIZE_MAX / (size_t)height &&\n         fb.pitch <= (size_t)PTRDIFF_MAX / (size_t)height)\n"
        ]
    ]

def prepare_direct_software_core(root, core):
    relative = {"fceumm": "src/drivers/libretro/libretro.c", "prosystem": "core/libretro.c", "prboom": "libretro/libretro.c", "pokemini": "libretro/libretro.c"}[core]
    path = root / relative
    source = path.read_bytes().decode("utf-8")
    for old, new in SOFTWARE_CORE_PATCHES[core]:
        source = replace(source, old, new, f"{core} frame-local software target")
    path.write_bytes(source.encode("utf-8"))


VITAQUAKE2_FRAME_PATCHES = {
    "libretro/libretro.c": [
        ["static bool in_retro_deinit = false;",
         "static bool in_retro_deinit = false;\n/* Engine fatal errors must never return into the partially initialized engine. */\nstatic jmp_buf ambient_fatal_frame;\nstatic bool ambient_frame_active = false;"],
        # Quitting from the menu: Com_Quit shut the client and renderer down, then Sys_Quit returned
        # into the frame, which drew with them and crashed the whole app.
        ["   if (!in_retro_deinit)\n      environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);\n   shutdown_core = true;\n}",
         "   shutdown_core = true;\n   if (!in_retro_deinit)\n      environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);\n   /* Com_Quit has already shut the client and renderer down: leave the frame\n    * instead of returning into code that draws with them. */\n   if (ambient_frame_active && !in_retro_deinit)\n      longjmp(ambient_fatal_frame, 1);\n}"],
        ["   LOG_FILE(\"Sys_Error: %s\", str);\n   Sys_Quit();",
         "   if (log_cb)\n      log_cb(RETRO_LOG_ERROR, \"vitaQuakeII: %s\\n\", str);\n   Sys_Quit();\n   if (ambient_frame_active)\n      longjmp(ambient_fatal_frame, 1);"],
        ["void Sys_ConsoleOutput (char *string)\n{\n   //LOG_FILE(\"%s\",string);\n}",
         "void Sys_ConsoleOutput (char *string)\n{\n   if (!log_cb || !string)\n      return;\n   if (strstr(string, \"ERROR: \"))\n      log_cb(RETRO_LOG_ERROR, \"%s\", string);\n   else if (!strncmp(string, \"Added packfile \", 15))\n      log_cb(RETRO_LOG_INFO, \"%s\", string);\n}"],
        ["   COM_FilePath (path, findbase);\n   strcpy(findbase, path);\n\n   if ((p = strrchr(findbase, '/')) != NULL) {\n      *p = 0;\n      strcpy(findpattern, p + 1);\n   } else\n      strcpy(findpattern, \"*\");",
         "   /* COM_FilePath scans backwards from strlen(path)-1, even for an\n    * empty path. Its result was immediately overwritten here. */\n   if (!path || !*path || strlcpy(findbase, path, sizeof(findbase)) >= sizeof(findbase))\n      return NULL;\n\n   if ((p = strrchr(findbase, '/')) != NULL) {\n      if (strlcpy(findpattern, p + 1, sizeof(findpattern)) >= sizeof(findpattern))\n         return NULL;\n      if (p == findbase)\n         p[1] = '\\0';\n      else\n         *p = '\\0';\n   } else {\n      strlcpy(findpattern, findbase, sizeof(findpattern));\n      strlcpy(findbase, \".\", sizeof(findbase));\n   }"],
        ["   if (!shutdown_core)\n      CL_Quit_f();",
         "   if (!shutdown_core && !first_boot)\n      CL_Quit_f();"],
        ["   if (!info || !info->path)\n      return false;",
         "   if (!info || !info->path || !*info->path ||\n       strlen(info->path) >= sizeof(path_lower) ||\n       strlen(info->path) >= sizeof(g_rom_dir) - 32)\n   {\n      if (log_cb)\n         log_cb(RETRO_LOG_ERROR, \"vitaQuakeII: invalid or excessively long content path.\\n\");\n      return false;\n   }"],
        ["   sprintf(path_lower, \"%s\", info->path);",
         "   strlcpy(path_lower, info->path, sizeof(path_lower));"],
        ["      path_lower[i] = tolower(path_lower[i]);",
         "      path_lower[i] = tolower((unsigned char)path_lower[i]);"],
        ["   if (!strstr(path_lower, core_game_dir))",
         "   extract_directory(path_lower, path_lower, sizeof(path_lower));\n   if (strcmp(path_basename(path_lower), core_game_dir))"],
        ["void retro_run(void)\n{",
         "static void ambient_run_frame(void)\n{"],
        [
            "#include <ctype.h>\n",
            "#include <ctype.h>\n#include <limits.h>\n#include <stdint.h>\n#include <setjmp.h>\n"
        ],
        [
            "unsigned sw_present_pitch  = 0;\n",
            "unsigned sw_present_pitch  = 0;\nint sw_present_width = 0, sw_present_height = 0;\nint sw_heap_valid = 0;\n"
        ],
        [
            "static void sw_acquire_framebuffer(void)\n{",
            "static bool ambient_valid_sw_frame(const struct retro_framebuffer *fb)\n{\n   return scr_width > 0 && scr_height > 0 && fb->data &&\n          fb->format == RETRO_PIXEL_FORMAT_RGB565 &&\n          fb->width == (unsigned)scr_width && fb->height == (unsigned)scr_height &&\n          (fb->access_flags & RETRO_MEMORY_ACCESS_WRITE) &&\n          (uintptr_t)fb->data % sizeof(uint16_t) == 0 &&\n          fb->pitch % sizeof(uint16_t) == 0 &&\n          (size_t)scr_width <= SIZE_MAX / sizeof(uint16_t) &&\n          fb->pitch >= (size_t)scr_width * sizeof(uint16_t) &&\n          fb->pitch <= UINT_MAX && fb->pitch <= SIZE_MAX / (size_t)scr_height;\n}\n\nstatic void sw_acquire_framebuffer(void)\n{"
        ],
        [
            "   if (environ_cb(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &fb))\n   {\n      if (sw_fb_status == SW_FB_UNKNOWN)",
            "   if (environ_cb(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &fb) && ambient_valid_sw_frame(&fb))\n   {\n      if (sw_fb_status == SW_FB_UNKNOWN)"
        ],
        [
            "      sw_present_pitch  = fb.pitch;\n",
            "      sw_present_pitch  = (unsigned)fb.pitch;\n      sw_present_width = scr_width;\n      sw_present_height = scr_height;\n"
        ],
        [
            "   if (shutdown_core)\n      return;\n   retro_run_video();\n   audio_callback();",
            "   if (shutdown_core)\n   {\n      sw_present_target = NULL;\n      sw_present_active = 0;\n      return;\n   }\n   retro_run_video();\n   sw_present_target = NULL;\n   sw_present_active = 0;\n   audio_callback();"
        ],
        [
            "static bool sw_have_presented = false;",
            "static bool sw_have_presented = false;\nstatic int sw_last_width = 0, sw_last_height = 0;\nstatic size_t sw_last_pitch = 0;"
        ],
        [
            "   sw_have_presented = false;\n}\n\nunsigned retro_api_version",
            "   sw_have_presented = false;\n   sw_heap_valid = 0;\n   sw_last_width = sw_last_height = 0;\n   sw_last_pitch = 0;\n}\n\nunsigned retro_api_version"
        ],
        [
            "         || sw_fb_status == SW_FB_UNSUPPORTED\n",
            ""
        ],
        [
            "   else if (sw_fb_status == SW_FB_UNKNOWN)\n      sw_fb_status = SW_FB_UNSUPPORTED;\n",
            ""
        ],
        [
            "void retro_unload_game(void)\n{\n   sw_fb_status = SW_FB_UNKNOWN;",
            "void retro_run(void)\n{\n   if (shutdown_core)\n      return;\n   ambient_frame_active = true;\n   if (setjmp(ambient_fatal_frame) == 0)\n      ambient_run_frame();\n   /* Also clear a borrowed software target on the fatal unwind path. */\n   ambient_frame_active = false;\n   sw_present_target = NULL;\n   sw_present_active = 0;\n}\n\nvoid retro_unload_game(void)\n{\n   sw_fb_status = SW_FB_UNKNOWN;\n   sw_present_target = NULL;\n   sw_present_active = 0;\n   sw_heap_valid = 0;\n   sw_have_presented = false;\n   sw_last_width = sw_last_height = 0;\n   sw_last_pitch = 0;"
        ],
        [
            "static void retro_run_video(void)\n{\n   if (is_soft_render)\n   {\n      if (sw_present_target)\n      {\n         /* SWimp_EndFrame rendered straight into the frontend buffer. If the\n          * frame was skipped (renderer not run) duplicate the previous one. */\n         if (sw_present_active)\n         {\n            video_cb(sw_present_target, scr_width, scr_height, sw_present_pitch);\n            sw_have_presented = true;\n         }\n         else if (sw_have_presented)\n            video_cb(NULL, scr_width, scr_height, sw_present_pitch);\n         else\n            video_cb(tex_buffer, scr_width, scr_height, scr_width << 1);\n         return;\n      }\n\n      /* No direct target this frame (duplication unavailable, or probe\n       * pending): keep the original copy-into-frontend-FB fast path. */\n      if (sw_fb_status != SW_FB_UNSUPPORTED)\n      {\n         struct retro_framebuffer fb = {0};\n         fb.width         = scr_width;\n         fb.height        = scr_height;\n         fb.access_flags  = RETRO_MEMORY_ACCESS_WRITE;\n\n         if (environ_cb(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &fb)\n               && fmt == RETRO_PIXEL_FORMAT_RGB565)\n         {\n            if (sw_fb_status == SW_FB_UNKNOWN)\n            {\n               sw_fb_status = SW_FB_SUPPORTED;\n               LOG_FILE(\n                     \"vitaQuakeII: software framebuffer acquired from frontend.\\n\");\n            }\n\n            memcpy(fb.data, tex_buffer, (size_t)scr_height * fb.pitch);\n            video_cb(fb.data, scr_width, scr_height, fb.pitch);\n            return;\n         }\n\n         /* First probe failed - stop asking */\n         if (sw_fb_status == SW_FB_UNKNOWN)\n            sw_fb_status = SW_FB_UNSUPPORTED;\n      }\n\n      video_cb(tex_buffer, scr_width, scr_height, scr_width << 1);\n   }\n   else\n   {\n#ifdef HAVE_OPENGL\n      if (!libretro_shared_context)\n         glsm_ctl(GLSM_CTL_STATE_UNBIND, NULL);\n      video_cb(RETRO_HW_FRAME_BUFFER_VALID, scr_width, scr_height, 0);\n#endif\n   }\n}",
            "static void ambient_present_sw_frame(const void *data, size_t pitch)\n{\n   sw_have_presented = true;\n   sw_last_width = scr_width;\n   sw_last_height = scr_height;\n   sw_last_pitch = pitch;\n   video_cb(data, scr_width, scr_height, pitch);\n}\n\nstatic void retro_run_video(void)\n{\n   if (is_soft_render)\n   {\n      /* A failed loan is transient. Do not present an uninitialised loan or\n       * stale tex_buffer from before the last direct frame. */\n      if (!sw_present_active)\n      {\n         if (libretro_can_dupe && sw_have_presented &&\n             sw_last_width == scr_width && sw_last_height == scr_height)\n            video_cb(NULL, scr_width, scr_height, sw_last_pitch);\n         else if (!libretro_can_dupe && sw_heap_valid && tex_buffer &&\n                  sw_last_width == scr_width && sw_last_height == scr_height)\n            ambient_present_sw_frame(tex_buffer, (size_t)scr_width * sizeof(uint16_t));\n         return;\n      }\n\n      if (sw_present_target && sw_present_width == scr_width && sw_present_height == scr_height)\n      {\n         ambient_present_sw_frame(sw_present_target, sw_present_pitch);\n         return;\n      }\n\n      if (!sw_heap_valid || !tex_buffer)\n         return;\n\n      /* Without duplication support, keep the completed heap frame. Do not\n       * request a second loan after acquisition already failed in this run. */\n      if (!libretro_can_dupe)\n      {\n         struct retro_framebuffer fb = {0};\n         fb.width = scr_width;\n         fb.height = scr_height;\n         fb.access_flags = RETRO_MEMORY_ACCESS_WRITE;\n         if (environ_cb(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &fb)\n               && fmt == RETRO_PIXEL_FORMAT_RGB565 && ambient_valid_sw_frame(&fb))\n         {\n            size_t row = (size_t)scr_width * sizeof(uint16_t);\n            int y;\n            if (fb.pitch == row)\n               memcpy(fb.data, tex_buffer, (size_t)scr_height * row);\n            else for (y = 0; y < scr_height; ++y)\n               memcpy((uint8_t*)fb.data + (size_t)y * fb.pitch,\n                      (const uint8_t*)tex_buffer + (size_t)y * row, row);\n            ambient_present_sw_frame(fb.data, fb.pitch);\n            return;\n         }\n      }\n\n      ambient_present_sw_frame(tex_buffer, (size_t)scr_width * sizeof(uint16_t));\n   }\n   else\n   {\n#ifdef HAVE_OPENGL\n      if (!libretro_shared_context)\n         glsm_ctl(GLSM_CTL_STATE_UNBIND, NULL);\n      video_cb(RETRO_HW_FRAME_BUFFER_VALID, scr_width, scr_height, 0);\n#endif\n   }\n}"
        ],
        [
            "bool initial_resolution_set = false;\n",
            "static bool ambient_vitaquake2_resolution(const char *value, int *width, int *height)\n{\n   const struct retro_core_option_v2_definition *def = option_defs_us;\n   const char *p;\n   size_t i;\n   unsigned w = 0, h = 0;\n   if (!value || !width || !height)\n      return false;\n   while (def->key && strcmp(def->key, \"vitaquakeii_resolution\"))\n      ++def;\n   if (!def->key)\n      return false;\n   for (i = 0; i < sizeof(def->values) / sizeof(def->values[0]) && def->values[i].value; ++i)\n      if (!strcmp(value, def->values[i].value))\n         break;\n   if (i == sizeof(def->values) / sizeof(def->values[0]) || !def->values[i].value)\n      return false;\n\n   /* Even an advertised future value must be bounded and decimal. */\n   p = value;\n   while (*p >= '0' && *p <= '9')\n   {\n      unsigned digit = (unsigned)(*p++ - '0');\n      if (w > (16384u - digit) / 10u)\n         return false;\n      w = w * 10u + digit;\n   }\n   if (*p++ != 'x')\n      return false;\n   while (*p >= '0' && *p <= '9')\n   {\n      unsigned digit = (unsigned)(*p++ - '0');\n      if (h > (16384u - digit) / 10u)\n         return false;\n      h = h * 10u + digit;\n   }\n   if (*p || !w || !h || w > (unsigned)INT_MAX / h ||\n       (size_t)w * h > SIZE_MAX / sizeof(uint32_t))\n      return false;\n   *width = (int)w;\n   *height = (int)h;\n   return true;\n}\n\nbool initial_resolution_set = false;\n"
        ],
        [
            "         char *pch;\n         char str[100];\n         snprintf(str, sizeof(str), \"%s\", var.value);\n\n         pch = strtok(str, \"x\");\n         if (pch)\n            scr_width = strtoul(pch, NULL, 0);\n         pch = strtok(NULL, \"x\");\n         if (pch)\n            scr_height = strtoul(pch, NULL, 0);\n",
            "         if (!ambient_vitaquake2_resolution(var.value, &scr_width, &scr_height) && log_cb)\n            log_cb(RETRO_LOG_WARN, \"Invalid resolution option; retaining current dimensions.\\n\");\n"
        ]
    ],
    "libretro/swimpl.c": [
        [
            "extern unsigned sw_present_pitch;\n",
            "extern unsigned sw_present_pitch;\nextern int sw_present_width, sw_present_height;\n"
        ],
        [
            "\tif (sw_present_target)\n\t{\n\t\t/* Convert straight",
            "\tif (sw_present_target && (sw_present_width != scr_width || sw_present_height != scr_height))\n\t{\n\t\tsw_present_target = NULL;\n\t\tsw_present_active = 0;\n\t}\n\tif (sw_present_target)\n\t{\n\t\t/* Convert straight"
        ],
        [
            "extern int      sw_present_active;\n",
            "extern int      sw_present_active;\nextern int sw_heap_valid;\n"
        ],
        [
            "\tconst pixel_t *src = vid.buffer;\n\tunsigned short *ovl = sw_sky_overlay;\n",
            "\tconst pixel_t *src = vid.buffer;\n\tunsigned short *ovl = sw_sky_overlay;\n\tif (!src || !tex_buffer || scr_width != vid.width || scr_height != vid.height)\n\t\treturn;\n"
        ],
        [
            "\t\tsw_present_active = 1;\n\t}\n\telse",
            "\t\tsw_present_active = 1;\n\t\tsw_heap_valid = 0;\n\t}\n\telse"
        ],
        [
            "\t\t\tdst[i] = palette_tbl[src[i]];\n\t\t}\n\t}\n}",
            "\t\t\tdst[i] = palette_tbl[src[i]];\n\t\t}\n\t\tsw_present_active = 1;\n\t\tsw_heap_valid = 1;\n\t}\n}"
        ],
        [
            "void\t\tSWimp_Shutdown( void )\n{",
            "void\t\tSWimp_Shutdown( void )\n{\n\tsw_present_target = NULL;\n\tsw_present_active = 0;\n\tsw_heap_valid = 0;"
        ]
    ],
    "qcommon/files.c": [
        ["\tchar name [MAX_QPATH];\n\n\tdir = Cvar_VariableString(\"gamedir\");\n\tif (*dir)\n\t\tCom_sprintf(name, sizeof(name), \"%s/%s/autoexec.cfg\", fs_basedir->string, dir); \n\telse\n\t\tCom_sprintf(name, sizeof(name), \"%s/%s/autoexec.cfg\", fs_basedir->string, BASEDIRNAME); ",
         "\tchar name [MAX_OSPATH];\n\tint length;\n\n\t/* MAX_QPATH is for names within PAKs, not Android's absolute cache paths.\n\t * Com_sprintf on overflow previously left this stack buffer uninitialized. */\n\tdir = Cvar_VariableString(\"gamedir\");\n\tlength = snprintf(name, sizeof(name), \"%s/%s/autoexec.cfg\", fs_basedir->string,\n\t                  *dir ? dir : BASEDIRNAME);\n\tif (length < 0 || (size_t)length >= sizeof(name))\n\t\treturn;"],
    ],
    "qcommon/common.c": [
        ["\t\tchar\tname[MAX_QPATH];",
         "\t\tchar\tname[MAX_OSPATH];"],
        ["\telse\n\t{\n\t\tSV_Shutdown (va(\"Server fatal crashed: %s\\n\", msg), false);\n\t\tCL_Shutdown ();\n\t}",
         "/* Fatal initialization errors can occur before client/server state exists.\n\t * Skip engine shutdown and let Sys_Error unwind to the libretro boundary. */"],
    ],
    "client/cl_main.c": [
        ["\tif (cls.state == ca_disconnected)\n\t\treturn;\n\n\tCL_Disconnect ();\n",
         "\tif (cls.state == ca_disconnected)\n\t{\n\t\t/* Ambient: a failed attract demo (retail or patched data without demo1.dm2)\n\t\t * would otherwise leave a gamepad player in the console. */\n\t\tif (cls.key_dest != key_menu)\n\t\t\tM_Menu_Main_f ();\n\t\treturn;\n\t}\n\n\tCL_Disconnect ();\n"],
    ],
    "client/console.c": [
        # Escape in the console restarted the same missing demo, so the menu was out of reach.
        ["\tif (cls.state == ca_disconnected)\n\t{\t// start the demo loop again\n\t\tCbuf_AddText (\"d1\\n\");\n\t\treturn;\n\t}\n",
         "\tif (cls.state == ca_disconnected)\n\t{\t/* Ambient: open the menu; the demo loop may be missing */\n\t\tM_Menu_Main_f ();\n\t\treturn;\n\t}\n"],
    ],
    "client/menu.c": [
        ["\tchar *buffer;\n\tchar  mapsname[1024];\n\tchar *s;\n\tint length;\n\tint i;\n\tRFILE *fp;\n\n\t/*\n\t** load the list of map names\n\t*/\n\tCom_sprintf( mapsname, sizeof( mapsname ), \"%s/maps.lst\", FS_Gamedir() );\n\tif ( ( fp = rfopen( mapsname, \"rb\" ) ) == 0 )\n\t{\n\t\tif ( ( length = FS_LoadFile( \"maps.lst\", ( void ** ) &buffer ) ) == -1 )\n\t\t\tCom_Error( ERR_DROP, \"couldn't find maps.lst\\n\" );\n\t}\n\telse\n\t{\n\t\trfseek(fp, 0, SEEK_END);\n\t\tlength = rftell(fp);\n\t\trfseek(fp, 0, SEEK_SET);\n\n\t\tbuffer = malloc( length );\n\t\trfread( buffer, length, 1, fp );\n\t}\n\n\ts = buffer;\n\n\ti = 0;\n\twhile ( i < length )\n\t{\n\t\tif ( s[i] == '\\r' )\n\t\t\tnummaps++;\n\t\ti++;\n\t}\n\n\tif ( nummaps == 0 )\n\t\tCom_Error( ERR_DROP, \"no maps in maps.lst\\n\" );\n\n\tmapnames = malloc( sizeof( char * ) * ( nummaps + 1 ) );\n\tmemset( mapnames, 0, sizeof( char * ) * ( nummaps + 1 ) );\n\n\ts = buffer;\n\n\tfor ( i = 0; i < nummaps; i++ )\n\t{\n    char  shortname[MAX_TOKEN_CHARS];\n    char  longname[MAX_TOKEN_CHARS];\n\t\tchar  scratch[200];\n\t\tint\t\tj, l;\n\n\t\tstrcpy( shortname, COM_Parse( &s ) );\n\t\tl = strlen(shortname);\n\t\tfor (j=0 ; j<l ; j++)\n\t\t\tshortname[j] = toupper(shortname[j]);\n\t\tstrcpy( longname, COM_Parse( &s ) );\n\t\tCom_sprintf( scratch, sizeof( scratch ), \"%s\\n%s\", longname, shortname );\n\n\t\tmapnames[i] = malloc( strlen( scratch ) + 1 );\n\t\tstrcpy( mapnames[i], scratch );\n\t}\n\tmapnames[nummaps] = 0;\n\n\tif ( fp != 0 )\n\t{\n\t\trfclose( fp );\n\t\tfp = 0;\n\t\tfree( buffer );\n\t}\n\telse\n\t{\n\t\tFS_FreeFile( buffer );\n\t}\n",
         "\tchar *buffer, *line;\n\tchar mapsname[MAX_OSPATH];\n\tint length, path_length, i;\n\tRFILE *fp = NULL;\n\n\t/* Read either a loose map list or the list inside a PAK. Keep the\n\t * explicit loose-file override, but bound both paths and allocations. */\n\tpath_length = snprintf(mapsname, sizeof(mapsname), \"%s/maps.lst\", FS_Gamedir());\n\tif (path_length >= 0 && (size_t)path_length < sizeof(mapsname))\n\t\tfp = rfopen(mapsname, \"rb\");\n\tif (fp) {\n\t\tint64_t size;\n\t\trfseek(fp, 0, SEEK_END);\n\t\tsize = rftell(fp);\n\t\trfseek(fp, 0, SEEK_SET);\n\t\tlength = size > 0 && size <= 256 * 1024 ? (int)size : -1;\n\t} else {\n\t\tlength = FS_FOpenFile(\"maps.lst\", &fp);\n\t}\n\tif (!fp || length <= 0 || length > 256 * 1024) {\n\t\tif (fp) rfclose(fp);\n\t\tCom_Error(ERR_DROP, \"missing or invalid maps.lst\\n\");\n\t\treturn;\n\t}\n\tbuffer = malloc((size_t)length + 1);\n\tif (!buffer || rfread(buffer, 1, length, fp) != length) {\n\t\tfree(buffer);\n\t\trfclose(fp);\n\t\tCom_Error(ERR_DROP, \"couldn't read maps.lst\\n\");\n\t\treturn;\n\t}\n\trfclose(fp);\n\tbuffer[length] = '\\0';\n\n\tif (mapnames) {\n\t\tfor (i = 0; i < nummaps; ++i) free(mapnames[i]);\n\t\tfree(mapnames);\n\t}\n\tnummaps = 0;\n\tmapnames = calloc(4097, sizeof(*mapnames));\n\tif (!mapnames) {\n\t\tfree(buffer);\n\t\tCom_Error(ERR_DROP, \"couldn't allocate map list\\n\");\n\t\treturn;\n\t}\n\t/* Count parsed records, not CR characters: accept CRLF, LF, CR and\n\t * a final unterminated line. Do not feed an unterminated buffer to COM_Parse. */\n\tfor (line = buffer; line && *line && nummaps < 4096;) {\n\t\tchar *next = strpbrk(line, \"\\r\\n\");\n\t\tchar *title;\n\t\tchar scratch[200];\n\t\tsize_t name_length, title_length;\n\t\tif (next) {\n\t\t\t*next++ = '\\0';\n\t\t\tnext += strspn(next, \"\\r\\n\");\n\t\t}\n\t\tline += strspn(line, \" \\t\");\n\t\tname_length = strcspn(line, \" \\t\");\n\t\tif (!name_length || name_length >= MAX_QPATH ||\n\t\t\tstrspn(line, \"abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_+-\") != name_length) {\n\t\t\tline = next;\n\t\t\tcontinue;\n\t\t}\n\t\ttitle = line + name_length;\n\t\tif (*title) *title++ = '\\0';\n\t\ttitle += strspn(title, \" \\t\\\"\");\n\t\ttitle_length = strlen(title);\n\t\twhile (title_length && (title[title_length - 1] == '\"' || title[title_length - 1] == ' ' || title[title_length - 1] == '\\t'))\n\t\t\ttitle[--title_length] = '\\0';\n\t\tif (!title_length) title = line;\n\t\tsnprintf(scratch, sizeof(scratch), \"%.127s\\n%s\", title, line);\n\t\tmapnames[nummaps] = strdup(scratch);\n\t\tif (!mapnames[nummaps]) break;\n\t\t++nummaps;\n\t\tline = next;\n\t}\n\tfree(buffer);\n\tif (!nummaps) {\n\t\tfree(mapnames);\n\t\tmapnames = NULL;\n\t\tCom_Error(ERR_DROP, \"no maps in maps.lst\\n\");\n\t\treturn;\n\t}\n"],
    ],
}

def prepare_vitaquake2_software_frame(root):
    pending = {}
    for relative, changes in VITAQUAKE2_FRAME_PATCHES.items():
        path = root / relative
        source = path.read_bytes().decode("utf-8")
        for old, new in changes:
            source = replace(source, old, new, f"vitaquake2 {relative} framebuffer")
        pending[path] = source
    for path, source in pending.items():
        path.write_bytes(source.encode("utf-8"))

# Android has no desktop OpenGL. ref_gl keeps its code and calls the OpenGL ES backend in
# native_core_candidates/vitaquake2_gles.c instead of glsm's desktop entry points.
VITAQUAKE2_GLES_PATCHES = {
    "ref_gl/qgl.h": [
        ["#include <glsym/rglgen_private_headers.h>", "#include \"ambient_gles.h\""],
    ],
    "ref_gl/gl_local.h": [
        ["#include <glsym/rglgen_private_headers.h>", "#include \"ambient_gles.h\""],
    ],
    "libretro/libretro.c": [
        ["#include <glsym/rglgen_private_headers.h>\n#include <glsym/glsym.h>\n", "#include \"../ref_gl/ambient_gles.h\"\n"],
        ["\n#include <glsm/glsm.h>\n", "\n"],
        ["static bool libretro_shared_context = false;\n", ""],
        ["extern struct retro_hw_render_callback hw_render;", "static struct retro_hw_render_callback hw_render;"],
        # The batch copies its vertices, so the work buffers restart after every draw. They used to
        # grow through the whole frame without a limit, and the index table held 4096 entries only.
        ["   qglDrawElements(prim, num, GL_UNSIGNED_SHORT, indices);",
         "   ambient_gles_draw(prim, num);\n   gVertexBuffer   = gVertexBufferPtr;\n   gColorBuffer    = gColorBufferPtr;\n   gTexCoordBuffer = gTexCoordBufferPtr;"],
        ["static void context_destroy(void) \n{\n", "static void context_destroy(void) \n{\n#ifdef HAVE_OPENGL\n   ambient_gles_context_destroy();\n#endif\n"],
        ["   if (!context_needs_reinit)\n      return;\n#ifdef HAVE_OPENGL\n   glsm_ctl(GLSM_CTL_STATE_CONTEXT_RESET, NULL);\n\n   if (!libretro_shared_context)\n      if (!glsm_ctl(GLSM_CTL_STATE_SETUP, NULL))\n         return;\n\n   if (!is_soft_render) {\n      initialize_gl();\n      if (!first_reset)\n         restore_textures();\n      first_reset = false;\n   }\n#endif",
         "   /* Android may lose the context without announcing it: every reset is a new one. */\n#ifdef HAVE_OPENGL\n   if (!is_soft_render && ambient_gles_context_reset()) {\n      if (!first_reset && gl_set)\n         restore_textures();\n      first_reset = false;\n   }\n#endif"],
        ["   glsm_ctx_params_t params = {0};\n\n   params.context_type     = RETRO_HW_CONTEXT_OPENGL;\n   params.context_reset    = context_reset;\n   params.context_destroy  = context_destroy;\n   params.environ_cb       = environ_cb;\n   params.stencil          = true;\n   params.framebuffer_lock = context_framebuffer_lock;\n\n   if (!glsm_ctl(GLSM_CTL_STATE_CONTEXT_INIT, &params))\n   {\n      log_cb(RETRO_LOG_ERROR, \"Could not setup glsm.\\n\");\n      return false;\n   }\n\n   if (environ_cb(RETRO_ENVIRONMENT_SET_HW_SHARED_CONTEXT, NULL))\n      libretro_shared_context = true;\n   else\n      libretro_shared_context = false;\n\n   return true;",
         "   memset(&hw_render, 0, sizeof(hw_render));\n   hw_render.context_reset   = context_reset;\n   hw_render.context_destroy = context_destroy;\n   ambient_gles_configure(&hw_render, log_cb);\n   first_reset = true;\n   if (environ_cb(RETRO_ENVIRONMENT_SET_HW_RENDER, &hw_render))\n      return true;\n   if (log_cb)\n      log_cb(RETRO_LOG_WARN, \"vitaQuakeII: the frontend offers no OpenGL ES context.\\n\");\n   ambient_gles_release();\n   return false;"],
        ["static bool context_framebuffer_lock(void *data)\n{\n   return false;\n}\n\n", ""],
        ["void destroy_opengl(void)\n{\n   if (!glsm_ctl(GLSM_CTL_STATE_CONTEXT_DESTROY, NULL))\n   {\n      log_cb(RETRO_LOG_ERROR, \"Could not destroy glsm context.\\n\");\n   }\n\n   libretro_shared_context = false;\n}\n", ""],
        # The app's earlier versions send the option as "Software".
        ["      enable_opengl = !environ_cb(RETRO_ENVIRONMENT_GET_VARIABLE, &var) || strcmp(var.value, \"software\") != 0;",
         "      enable_opengl = !environ_cb(RETRO_ENVIRONMENT_GET_VARIABLE, &var) || !var.value || strcasecmp(var.value, \"software\") != 0;"],
        ["         s_ref_list.curvalue = (strcmp(var.value, \"software\") == 0)", "         s_ref_list.curvalue = (strcasecmp(var.value, \"software\") == 0)"],
        ["      if (!libretro_shared_context)\n         glsm_ctl(GLSM_CTL_STATE_UNBIND, NULL);\n", "      ambient_gles_end_frame();\n"],
        ["      if (!libretro_shared_context)\n         glsm_ctl(GLSM_CTL_STATE_BIND, NULL);\n      qglBindFramebuffer(RARCH_GL_FRAMEBUFFER, hw_render.get_current_framebuffer());\n",
         "      ambient_gles_begin_frame(hw_render.get_current_framebuffer());\n"],
        # A fatal engine error leaves the frame early; the frontend gets its state back anyway.
        ["   ambient_frame_active = false;\n   sw_present_target = NULL;",
         "   ambient_frame_active = false;\n#ifdef HAVE_OPENGL\n   if (!is_soft_render && shutdown_core)\n      ambient_gles_end_frame();\n#endif\n   sw_present_target = NULL;"],
        ["   GLimp_DeinitGL();\n#endif\n\n   CDAudio_Shutdown();", "   GLimp_DeinitGL();\n   ambient_gles_release();\n   /* A core that stays loaded may play its next game with the other renderer. */\n   is_soft_render = false;\n#endif\n\n   CDAudio_Shutdown();"],
    ],
    "jni/Android.mk": [
        ["include $(LOCAL_PATH)/../Makefile.common\n",
         "include $(LOCAL_PATH)/../Makefile.common\n\n# Ambient: ref_gl on OpenGL ES; glsm and glsym only serve desktop OpenGL.\nSOURCES_C += $(REFGL) $(CORE_DIR)/ref_gl/ambient_gles.c\n"],
        ["-DHAVE_STB_VORBIS -fPIC\n", "-DHAVE_STB_VORBIS -DHAVE_OPENGL -fPIC\n"],
        ["LOCAL_C_INCLUDES = $(CORE_DIR)\n", "LOCAL_C_INCLUDES = $(CORE_DIR)\nLOCAL_LDLIBS     := -lGLESv2 -lm\n"],
    ],
}


def prepare_vitaquake2_gles(root):
    pending = {}
    for relative, changes in VITAQUAKE2_GLES_PATCHES.items():
        path = root / relative
        source = path.read_bytes().decode("utf-8")
        for old, new in changes:
            source = replace(source, old, new, f"vitaquake2 {relative} OpenGL ES")
        pending[path] = source
    leftovers = ("glsm_ctl", "initialize_gl()", "libretro_shared_context", "RARCH_GL_")
    # The desktop loader goes as a whole; its table is the only other user of get_proc_address.
    path = root / "libretro/libretro.c"
    source = pending[path]
    begin = source.index("static bool initialize_gl()\n{")
    end = source.index("\n}\n", begin) + 3
    source = source[:begin] + source[end:]
    source = replace(source, "#define GL_FUNCS_NUM 44\n\ntypedef struct api_entry{\n   void *ptr;\n} api_entry;\n\napi_entry funcs[GL_FUNCS_NUM];\n",
                     "", "vitaquake2 desktop OpenGL table")
    if any(name in source for name in leftovers) or "get_proc_address" in source:
        raise ValueError("vitaquake2 still uses the desktop OpenGL loader")
    pending[path] = source
    for path, source in pending.items():
        path.write_bytes(source.encode("utf-8"))
    candidates = Path(__file__).parent / "native_core_candidates"
    for suffix in ("c", "h"):
        (root / f"ref_gl/ambient_gles.{suffix}").write_bytes((candidates / f"vitaquake2_gles.{suffix}").read_bytes())


def prepare_vitaquake2(root):
    prepare_vitaquake2_software_frame(root)
    prepare_vitaquake2_gles(root)


# FreeIntv source uses CRLF. Preserve it; only the final compositor accepts
# a frame-local target, while the STIC/OSD retains its original persistent frame.
FREEINTV_CLEAR_OLD = "    if (!multi_screen_enabled) return;\r\n    \r\n    if (!multi_screen_buffer) {\r\n        multi_screen_buffer = malloc(WORKSPACE_WIDTH * WORKSPACE_HEIGHT * sizeof(unsigned int));\r\n    }\r\n    if (!multi_screen_buffer) return;\r\n    \r\n    multi_buffer = (unsigned int*)multi_screen_buffer;\r\n    \r\n    /* Clear entire workspace with black */\r\n    for (i = 0; i < WORKSPACE_WIDTH * WORKSPACE_HEIGHT; i++) {\r\n        multi_buffer[i] = 0xFF000000;\r\n    }\r\n    \r\n"
FREEINTV_CLEAR_NEW = "    /* A fresh loan contains no previous frame. Clear only visible pixels. */\r\n    for (y = 0; y < WORKSPACE_HEIGHT; ++y)\r\n        for (x = 0; x < WORKSPACE_WIDTH; ++x)\r\n            multi_buffer[(size_t)y * stride + x] = 0xFF000000;\r\n\r\n"
FREEINTV_PRESENT_OLD = "\t// Render multi-screen display (game + keypad)\r\n\trender_multi_screen();\r\n\t\r\n\t// Send frame to libretro\r\n\tif (multi_screen_enabled && multi_screen_buffer) {\r\n\t\tVideo(multi_screen_buffer, WORKSPACE_WIDTH, WORKSPACE_HEIGHT, sizeof(unsigned int) * WORKSPACE_WIDTH);\r\n\t} else {\r\n\t\tVideo(frame, frameWidth, frameHeight, sizeof(unsigned int) * frameWidth);\r\n\t}"
FREEINTV_PRESENT_NEW = "\t/* The multi-screen compositor writes the whole workspace, then presents\r\n\t * the exact loaned pointer and stride. Never retain the loan across runs. */\r\n\tif (multi_screen_enabled) {\r\n\t\tstruct retro_framebuffer fb = {0};\r\n\t\tunsigned int *output = NULL;\r\n\t\tsize_t pitch = sizeof(unsigned int) * WORKSPACE_WIDTH;\r\n\t\tfb.width = WORKSPACE_WIDTH;\r\n\t\tfb.height = WORKSPACE_HEIGHT;\r\n\t\tfb.access_flags = RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE;\r\n\t\tif (Environ && Environ(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &fb) &&\r\n\t\t    fb.data && fb.format == RETRO_PIXEL_FORMAT_XRGB8888 &&\r\n\t\t    fb.width == WORKSPACE_WIDTH && fb.height == WORKSPACE_HEIGHT &&\r\n\t\t    (fb.access_flags & (RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE)) ==\r\n\t\t        (RETRO_MEMORY_ACCESS_READ | RETRO_MEMORY_ACCESS_WRITE) &&\r\n\t\t    (uintptr_t)fb.data % sizeof(unsigned int) == 0 &&\r\n\t\t    fb.pitch % sizeof(unsigned int) == 0 && fb.pitch >= pitch &&\r\n\t\t    fb.pitch <= SIZE_MAX / WORKSPACE_HEIGHT &&\r\n\t\t    fb.pitch <= (size_t)PTRDIFF_MAX / WORKSPACE_HEIGHT) {\r\n\t\t\toutput = (unsigned int *)fb.data;\r\n\t\t\tpitch = fb.pitch;\r\n\t\t} else {\r\n\t\t\tif (!multi_screen_buffer)\r\n\t\t\t\tmulti_screen_buffer = malloc(pitch * WORKSPACE_HEIGHT);\r\n\t\t\toutput = (unsigned int *)multi_screen_buffer;\r\n\t\t}\r\n\t\tif (output) {\r\n\t\t\trender_multi_screen(output, pitch / sizeof(unsigned int));\r\n\t\t\tVideo(output, WORKSPACE_WIDTH, WORKSPACE_HEIGHT, pitch);\r\n\t\t\treturn;\r\n\t\t}\r\n\t}\r\n\tVideo(frame, frameWidth, frameHeight, sizeof(unsigned int) * frameWidth);"

def prepare_freeintv_software_frame(root):
    import re
    path = root / "src/libretro.c"
    source = path.read_bytes().decode("utf-8")
    start = "static void render_multi_screen(void)"
    require(source, (start, FREEINTV_PRESENT_OLD), "FreeIntv compositor")
    begin = source.index(start)
    end = source.index("\r\n}\r\n", begin) + 5
    body = source[begin:end]
    body = replace(body, start, "static void render_multi_screen(unsigned int *multi_buffer, size_t stride)", "FreeIntv target")
    body = replace(body, "    unsigned int* multi_buffer;\r\n", "", "FreeIntv local")
    body = replace(body, FREEINTV_CLEAR_OLD, FREEINTV_CLEAR_NEW, "FreeIntv clear")
    # Optimized/A57 install the row-doubling helper before the shared
    # framebuffer contract. Its destination must use the current loan pitch,
    # not the original tightly packed workspace width.
    if "ambient_freeintv_scale2x" in source:
        body = replace(body,
            "ambient_freeintv_scale2x(frame, multi_buffer + game_x_offset,\r\n"
            "                                GAME_WIDTH, GAME_HEIGHT, WORKSPACE_WIDTH);",
            "ambient_freeintv_scale2x(frame, multi_buffer + game_x_offset,\r\n"
            "                                GAME_WIDTH, GAME_HEIGHT, stride);",
            "FreeIntv scaled target stride")
    body, count = re.subn(r"multi_buffer\[(y|workspace_y) \* WORKSPACE_WIDTH \+", r"multi_buffer[(size_t)\1 * stride +", body)
    if count != 19 or re.search(r"multi_buffer\[[^\]]*WORKSPACE_WIDTH", body):
        raise ValueError("FreeIntv workspace indexing changed")
    body = replace(body, "if (y >= WORKSPACE_HEIGHT) continue;\r\n                for (x = h->x",
        "if (y < 0 || y >= WORKSPACE_HEIGHT) continue;\r\n                for (x = h->x", "FreeIntv hotspot bounds")
    source = source[:begin] + body + source[end:]
    source = replace(source, FREEINTV_PRESENT_OLD, FREEINTV_PRESENT_NEW, "FreeIntv presentation")
    path.write_bytes(source.encode("utf-8"))



MGBA_POSTPROCESS_TARGET = """static mColor* ppOutputBuffer = NULL;

static void (*videoPostProcess)(unsigned width, unsigned height, mColor* dst, size_t dstStride) = NULL;

/* Only the completed postprocessing result is loaned. The emulator's
 * render buffer and all temporal history remain owned by mGBA. */
static void ambient_present_postprocessed_frame(unsigned width, unsigned height) {
    mColor* target = ppOutputBuffer;
    size_t pitch = VIDEO_WIDTH_MAX * sizeof(mColor);
    struct retro_framebuffer fb = {0};
    fb.width = width;
    fb.height = height;
    fb.access_flags = RETRO_MEMORY_ACCESS_WRITE;
    if (width > 0 && width <= VIDEO_WIDTH_MAX && height > 0 && height <= VIDEO_HEIGHT_MAX &&
        environCallback && environCallback(RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER, &fb) &&
        fb.data && fb.data != outputBuffer && fb.format == RETRO_PIXEL_FORMAT_RGB565 &&
        fb.width == width && fb.height == height && (fb.access_flags & RETRO_MEMORY_ACCESS_WRITE) &&
        (uintptr_t)fb.data % sizeof(mColor) == 0 && fb.pitch % sizeof(mColor) == 0 &&
        fb.pitch >= (size_t)width * sizeof(mColor) && fb.pitch <= (size_t)PTRDIFF_MAX / height) {
        target = (mColor*)fb.data;
        pitch = fb.pitch;
    }
    videoPostProcess(width, height, target, pitch / sizeof(mColor));
    videoCallback(target, width, height, pitch);
}
"""


def prepare_mgba_software_frame(root):
    path = root / "src/platform/libretro/libretro.c"
    source = path.read_bytes().decode("utf-8")
    source = replace(source, '#include "libretro.h"\n',
                     '#include "libretro.h"\n#include <stdint.h>\n', "mGBA framebuffer integer bounds")
    source = replace(source, "static mColor* ppOutputBuffer = NULL;\n\n"
                     "static void (*videoPostProcess)(unsigned width, unsigned height) = NULL;\n",
                     MGBA_POSTPROCESS_TARGET, "mGBA postprocessing target")
    # All five postprocessors overwrite every destination pixel. Keep the
    # fixed source/history strides and give only their output a dynamic pitch.
    for name, declaration, advance in (
            ("Cc", "\tmColor *dst = ppOutputBuffer;\n", "\t\tdst += VIDEO_WIDTH_MAX;"),
            ("Mix", "\tmColor *dst     = ppOutputBuffer;\n", "\t\tdst     += VIDEO_WIDTH_MAX;"),
            ("MixSmart", "\tmColor *dst      = ppOutputBuffer;\n", "\t\tdst      += VIDEO_WIDTH_MAX;"),
            ("LcdGhost", "\tmColor *dst      = ppOutputBuffer;\n", "\t\tdst      += VIDEO_WIDTH_MAX;"),
            ("LcdGhostFast", "\tmColor *dst     = ppOutputBuffer;\n", "\t\tdst      += VIDEO_WIDTH_MAX;")):
        signature = f"static void videoPostProcess{name}(unsigned width, unsigned height) {{"
        if source.count(signature) != 1:
            raise ValueError(f"mGBA postprocessing function {name} changed")
        begin = source.index(signature)
        end = source.index("\nstatic void ", begin + len(signature))
        body = source[begin:end]
        body = replace(body, signature, signature[:-3] + ", mColor* dst, size_t dstStride) {",
                       f"mGBA {name} destination signature")
        body = replace(body, declaration, "", f"mGBA {name} destination")
        body = replace(body, advance, "\t\tdst += dstStride;", f"mGBA {name} row pitch")
        # The optimized no-LUT path has its own destination row increment;
        # it was applied by prepare-hotpaths before this CMake source recipe.
        if name == "Mix" and "Separate the invariant no-colour-correction" in body:
            body = replace(body, "\t\t\tdst += VIDEO_WIDTH_MAX;", "\t\t\tdst += dstStride;",
                           "mGBA optimized Mix row pitch")
        if "dst += VIDEO_WIDTH_MAX" in body or "ppOutputBuffer" in body:
            raise ValueError(f"mGBA {name} still uses the fixed destination")
        source = source[:begin] + body + source[end:]
    source = replace(source, "\t\t\tvideoPostProcess(width, height);\n"
                     "\t\t\tvideoCallback(ppOutputBuffer, width, height, VIDEO_WIDTH_MAX * sizeof(mColor));",
                     "\t\t\tambient_present_postprocessed_frame(width, height);",
                     "mGBA video callback")
    path.write_bytes(source.encode("utf-8"))


def prepare_vitaquake3_lifecycle(root):
    """Stop the engine at a guarded libretro entry point, never exit the host for Quit."""
    frontend = root / "code/libretro/libretro.c"
    common = root / "code/qcommon/common.c"
    c, engine = frontend.read_text(), common.read_text()

    def patch(old, new):
        nonlocal c
        c = replace(c, old, new, "vitaQuakeIII lifecycle")

    patch('#include "libretro_core_options.h"', '#include <setjmp.h>\n#include "libretro_core_options.h"')
    patch("static bool core_initialized = false;",
          """static bool core_initialized = false;
static bool ambient_stopped = true, ambient_engine_started = false;
static bool ambient_session_open = false;
/* Engine entry points run synchronously on the calling thread.  A nested
 * callback must unwind into its enclosing core boundary, never a dead stack
 * or another thread. */
static __thread jmp_buf *ambient_abort;
#define AMBIENT_VOID(call) do { \\
    if (ambient_abort) { call; return; } \\
    jmp_buf frame; ambient_abort = &frame; \\
    if (setjmp(frame) == 0) { call; } \\
    ambient_abort = NULL; \\
} while (0)
#define AMBIENT_BOOL(call) do { \\
    if (ambient_abort) return (call); \\
    jmp_buf frame; volatile bool result = false; ambient_abort = &frame; \\
    if (setjmp(frame) == 0) result = (call); \\
    ambient_abort = NULL; return result; \\
} while (0)""")
    patch("""    CON_Shutdown();

    NET_Shutdown();

    Sys_PlatformExit();

    exit(exitCode);""", """    /* The frontend owns teardown, including on an ordinary console/menu Quit.
     * Do not shut down VMs/GL/audio recursively while their call stack is live. */
    if (!ambient_stopped) {
        ambient_stopped = true;
        if (environ_cb)
            environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
    }
    if (ambient_abort)
        longjmp(*ambient_abort, 1);
    /* Invariant violation, not a game-exit path: an unguarded engine call
     * cannot safely resume from a noreturn Sys_Error. */
    abort();""")
    patch("            Sys_Exit(0);\n        }", "            return;\n        }")
    # Guard the externally callable engine methods and asynchronous keyboard
    # delivery. A callback nested inside another guarded call shares its guard.
    def wrap(signature, implementation, invocation, result, prefix="", guard=""):
        args = signature[signature.index("("):]
        private = f"static {result} {implementation}{args}"
        call = "AMBIENT_BOOL" if result == "bool" else "AMBIENT_VOID"
        patch(signature + prefix + "\n{",
              private + ";\n" + signature + "\n{\n" + guard +
              f"    {call}({implementation}({invocation}));\n}}\n\n" + private + "\n{")
    wrap("static void keyboard_cb(bool down, unsigned keycode, uint32_t character, uint16_t mod)",
         "ambient_keyboard", "down, keycode, character, mod", "void",
         guard="    if (ambient_stopped || !core_initialized) return;\n")
    # The GL1 and GL2 implementations have different whitespace; each has the
    # same callback ABI. A failed video restart is handled at the safe boundary.
    for original in ("static void context_reset() {", "static void context_reset() { "):
        patch(original + "\n\tif (!context_needs_reinit)",
              """static void ambient_context_reset(void);
static void context_reset(void) {
    if (ambient_stopped) return;
    AMBIENT_VOID(ambient_context_reset());
}
static void ambient_context_reset(void) {
\tif (!context_needs_reinit)""")
    wrap("void retro_set_controller_port_device(unsigned port, unsigned device)",
         "ambient_controller", "port, device", "void")
    wrap("bool retro_serialize(void *data_, size_t size)",
         "ambient_serialize", "data_, size", "bool",
         guard="    if (ambient_stopped) return false;\n")
    wrap("bool retro_unserialize(const void *data_, size_t size)",
         "ambient_unserialize", "data_, size", "bool",
         guard="    if (ambient_stopped) return false;\n")
    patch("bool retro_load_game(const struct retro_game_info *info)\n{", """static bool ambient_load_game(const struct retro_game_info *info);
bool retro_load_game(const struct retro_game_info *info)
{
    if (!info || !info->path || !*info->path || strlen(info->path) >= 256 ||
        ambient_session_open || ambient_abort) return false;
    ambient_session_open = true;
    ambient_stopped = false;
    jmp_buf frame;
    volatile bool loaded = false;
    ambient_abort = &frame;
    if (setjmp(frame) == 0) loaded = ambient_load_game(info);
    ambient_abort = NULL;
    if (!loaded) core_teardown();
    return loaded;
}
static bool ambient_load_game(const struct retro_game_info *info)
{""")
    patch("void retro_run(void)\n{", """static void ambient_run_game(void);
void retro_run(void)
{
    if (ambient_stopped) return;
    AMBIENT_VOID(ambient_run_game());
}
static void ambient_run_game(void)
{""")
    patch("\t\t// Starting input\n\t\tIN_Init(NULL);",
          "\t\tambient_engine_started = true;\n\t\t// Starting input\n\t\tIN_Init(NULL);")
    patch("\tBASEGAME = (char*)malloc(256);\n", """\tBASEGAME = (char*)malloc(256);
    if (!BASEGAME) return false;
    is_missionpack = is_urt = is_standalone = is_oa = is_rally = false;
""")
    patch("path_lower[i] = tolower(path_lower[i]);", "path_lower[i] = tolower((unsigned char)path_lower[i]);")
    # The original quit path also tears down, so do not run it before the
    # frontend has returned from retro_run. For startup failures only close
    # initialized filesystem/network state, not the uninitialized client/VMs.
    patch("""static void core_teardown(void)
{
   if (core_initialized)
   {
      /* Tear the engine down the same way the 'quit' command would. */
      VM_Forced_Unload_Start();
      SV_Shutdown("Server quit");
      CL_Shutdown("Client quit", qtrue, qtrue);
      VM_Forced_Unload_Done();
      Com_Shutdown();
      FS_Shutdown(qtrue);
      core_initialized = false;
   }


   if (BASEGAME) { free(BASEGAME); BASEGAME = NULL; }""", """static void ambient_engine_teardown(void)
{
   if (core_initialized)
   {
      core_initialized = false;
      VM_Forced_Unload_Start();
      SV_Shutdown("Server quit");
      CL_Shutdown("Client quit", qtrue, qtrue);
      VM_Forced_Unload_Done();
   }
   Com_Shutdown();
   FS_Shutdown(qtrue);
   CON_Shutdown();
   NET_Shutdown();
   Sys_PlatformExit();
}

static void core_teardown(void)
{
   ambient_stopped = true;
   ambient_session_open = false;
   if (ambient_engine_started) {
      ambient_engine_started = false;
      /* Guard the teardown too: a secondary fatal error may not unwind past
       * the frontend's destroy call or request another shutdown. */
      jmp_buf frame;
      jmp_buf *previous = ambient_abort;
      ambient_abort = &frame;
      if (setjmp(frame) == 0)
         ambient_engine_teardown();
      ambient_abort = previous;
   }
   core_initialized = false;
   if (BASEGAME) { free(BASEGAME); BASEGAME = NULL; }""")
    # Guard against duplicate cleanup: normal and fatal exit both converge on
    # retro_unload_game, after engine/graphics ownership returns to the host.
    engine = replace(engine, """\t} else {
\t\tVM_Forced_Unload_Start();
\t\tCL_Shutdown(va("Client fatal crashed: %s", com_errorMessage), qtrue, qtrue);
\t\tSV_Shutdown(va("Server fatal crashed: %s", com_errorMessage));
\t\tVM_Forced_Unload_Done();
\t}

\tCom_Shutdown ();

\tSys_Error ("%s", com_errorMessage);""", """\t} else {
\t\t/* A libretro frontend owns teardown, including failures during init. */
\t\tSys_Error ("%s", com_errorMessage);
\t}""", "vitaQuakeIII fatal error")
    start = engine.index("void Com_Quit_f( void ) {")
    end = engine.index("\n}\n", start) + len("\n}")
    old = engine[start:end]
    require(old, ["Sys_Quit ();", "FS_Shutdown(qtrue);"], "vitaQuakeIII Quit")
    engine = replace(engine, old, """void Com_Quit_f( void ) {
\t/* Unwind first; VM, server and renderer shutdown is owned by unload. */
\tSys_Quit ();
}""", "vitaQuakeIII Quit")
    # Clear the recursive-error guard when closing a failed session.
    engine = replace(engine, "void Com_Shutdown (void) {", "void Com_Shutdown (void) {\n\tcom_errorEntered = qfalse;", "vitaQuakeIII common teardown")
    frontend.write_text(c)
    common.write_text(engine)


def prepare_tyrquake_lifecycle(root):
    """Make reviewed no-return error sites fatal at a libretro boundary, not the process."""
    base = root / "common"
    def change(file, substitutions):
        path = base / file
        source = path.read_text()
        for old, new in substitutions:
            source = replace(source, old, new, f"TyrQuake {file}")
        path.write_text(source)
    c = (base / "libretro.c").read_text()
    for old, new in TYRQUAKE_FRAME_PATCHES:
        c = replace(c, old, new, "TyrQuake frame-local software target")
    def patch(old, new):
        nonlocal c
        c = replace(c, old, new, "TyrQuake lifecycle")
    patch('#include "compat/strl.h"', '#include <setjmp.h>\n#include "compat/strl.h"')
    patch("bool shutdown_core = false;", """bool shutdown_core = false;
static bool ambient_loaded, ambient_host_started, ambient_fatal;
static __thread jmp_buf *ambient_abort;
#define AMBIENT_TYR_VOID(call) do { \\
    if (ambient_abort) { call; return; } \\
    jmp_buf frame; ambient_abort = &frame; \\
    if (setjmp(frame) == 0) { call; } \\
    ambient_abort = NULL; \\
} while (0)""")
    patch("char * Sys_ConsoleInput(void) { return NULL; }", """/* Only reviewed callers which cannot continue use the fatal variant.
 * Keep recoverable engine diagnostics as log-and-return. */
void Ambient_RequestQuit(void)
{
   if (!shutdown_core) {
      shutdown_core = true;
      if (environ_cb) environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
   }
   if (ambient_abort) longjmp(*ambient_abort, 1);
}
void Sys_ErrorFatal(const char *error, ...)
{
   char buffer[256];
   va_list ap;
   va_start(ap, error);
   vsnprintf(buffer, sizeof(buffer), error, ap);
   va_end(ap);
   Sys_Error("%s", buffer);
   ambient_fatal = true;
   Ambient_RequestQuit();
   /* A reviewed fatal site must have a synchronous owning core boundary. */
   abort();
}
char * Sys_ConsoleInput(void) { return NULL; }""")
    patch("""void retro_deinit(void)
{
   if (!shutdown_core)
   {
      CL_Disconnect();
      Host_ShutdownServer(false);
   }

   Sys_Quit();
   if (heap)
      free(heap);""", """static void ambient_cleanup_engine(void)
{
   rhi_shutdown();
   if (ambient_host_started) {
      ambient_host_started = false;
      if (host_initialized && !ambient_fatal) {
         CL_Disconnect();
         Host_ShutdownServer(false);
      }
      /* Do not write a game configuration from a failed engine. */
      if (ambient_fatal) host_initialized = false;
      Sys_Quit();
      host_initialized = false;
   }
}
static void ambient_finish(void)
{
   shutdown_core = true;
   ambient_loaded = false;
   jmp_buf frame;
   jmp_buf *previous = ambient_abort;
   ambient_abort = &frame;
   if (setjmp(frame) == 0) ambient_cleanup_engine();
   ambient_abort = previous;
   free(heap);
   heap = NULL;
}
void retro_deinit(void)
{
   ambient_finish();""")
    patch("void retro_reset(void)\n{\n   M_Game_StartNewGame();\n}", """void retro_reset(void)
{
   if (ambient_loaded && !shutdown_core)
      AMBIENT_TYR_VOID(M_Game_StartNewGame());
}""")
    for signature, name, args, check in (
        ("void retro_set_controller_port_device(unsigned port, unsigned device)",
         "ambient_controller", "port, device", ""),
        ("static void keyboard_cb(bool down, unsigned keycode,\n      uint32_t character, uint16_t mod)",
         "ambient_keyboard", "down, keycode, character, mod",
         "   if (!ambient_loaded || shutdown_core) return;\n"),
        ("void retro_run(void)", "ambient_run", "",
         "   if (!ambient_loaded || shutdown_core) return;\n"),
    ):
        formal = signature[signature.index("("):]
        private = f"static void {name}{formal}"
        patch(signature + "\n{", private + ";\n" + signature + "\n{\n" + check +
              f"   AMBIENT_TYR_VOID({name}({args}));\n}}\n" + private + "\n{")
    patch("bool retro_load_game(const struct retro_game_info *info)\n{", """static bool ambient_load_game(const struct retro_game_info *info);
bool retro_load_game(const struct retro_game_info *info)
{
   if (!info || !info->path || !*info->path || heap || ambient_abort) return false;
   shutdown_core = ambient_fatal = false;
   volatile bool loaded = false;
   jmp_buf frame;
   ambient_abort = &frame;
   if (setjmp(frame) == 0) loaded = ambient_load_game(info);
   ambient_abort = NULL;
   ambient_loaded = loaded;
   if (!loaded) ambient_finish();
   return loaded;
}
static bool ambient_load_game(const struct retro_game_info *info)
{""")
    patch("   path_lower = strdup(info->path);\n", """   path_lower = strdup(info->path);
   if (!path_lower) return false;
""")
    patch("path_lower[i] = tolower(path_lower[i]);", "path_lower[i] = tolower((unsigned char)path_lower[i]);")
    patch("   heap = (unsigned char*)malloc(parms.memsize);\n", """   heap = (unsigned char*)malloc(parms.memsize);
   if (!heap) return false;
   ambient_host_started = true;
""")
    patch("      Host_Shutdown();\n\n      snprintf(msg_local", "      snprintf(msg_local")
    patch('      Sys_Error("VID_Init: failed to allocate framebuffer ', '      Sys_ErrorFatal("VID_Init: failed to allocate framebuffer ')
    # Build the upstream Vulkan renderer (its headers are part of the source). Without a Vulkan
    # context, or with the option set to software, the core keeps drawing in software.
    makefile = root / "jni/Android.mk"
    recipe = makefile.read_text()
    for old, new in TYRQUAKE_ANDROID_PATCHES:
        recipe = replace(recipe, old, new, "TyrQuake Vulkan renderer")
    makefile.write_text(recipe)
    # The frontend calls unload first; finish is idempotent and deinit also covers a failed load.
    patch("   rhi_shutdown();\n}\n\nunsigned retro_get_region", "   ambient_finish();\n}\n\nunsigned retro_get_region")
    change("sys.h", [("void Sys_Error(const char *error, ...);", """void Sys_Error(const char *error, ...);
void Sys_ErrorFatal(const char *error, ...) __attribute__((noreturn));
void Ambient_RequestQuit(void);""")])
    change("host_cmd.c", [("""    CL_Disconnect();
    Host_ShutdownServer(false);

    /* Sys_Quit(); */""", "    Ambient_RequestQuit();")])
    change("menu.c", [("""   extern bool shutdown_core;
\tkey_dest = key_console;
\tHost_Quit_f();
   shutdown_core = true;
   environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);""", """\tkey_dest = key_console;
\tHost_Quit_f();""")])
    # Allocation invariants explicitly require non-return. These are not renderer warnings.
    zone = base / "zone.c"
    source = zone.read_text()
    if source.count("Sys_Error(") != 38 or source.count("Sys_Error (") != 1:
        raise ValueError("TyrQuake zone fatal-site inventory changed")
    zone.write_text(source.replace("Sys_Error(", "Sys_ErrorFatal(").replace("Sys_Error (", "Sys_ErrorFatal("))
    change("common.c", [("""   if (length < 0 || length > buf->maxsize)
   {
      Sys_Error("%s: bad length %d (max %d)",
                __func__, length, buf->maxsize);
   }

   if (buf->cursize + length > buf->maxsize)
   {
      if (!buf->allowoverflow)
         Sys_Error("%s: overflow without allowoverflow set (%d > %d)",
               __func__, buf->cursize + length, buf->maxsize);
      if (length > buf->maxsize)
         Sys_Error("%s: %d is > full buffer size", __func__, length);""",
        """   if (length < 0 || buf->cursize < 0 || buf->cursize > buf->maxsize ||
       length > buf->maxsize)
      Sys_ErrorFatal("%s: invalid buffer extent (length %d, max %d)", __func__, length, buf->maxsize);

   if (length > buf->maxsize - buf->cursize)
   {
      if (!buf->allowoverflow)
         Sys_ErrorFatal("%s: overflow without allowoverflow set", __func__);"""),
        ("""   } else
      Sys_Error("%s: bad usehunk", __func__);

   if (!buf)
      Sys_Error("%s: not enough space for %s", __func__, path);""", """   } else {
      rfclose(f);
      Sys_ErrorFatal("%s: bad usehunk", __func__);
   }
   if (!buf) {
      rfclose(f);
      Sys_ErrorFatal("%s: not enough space for %s", __func__, path);
   }""")])
    change("wad.c", [
        ("   header = (wadinfo_t *)wad_base;", """   if (com_filesize < (int)sizeof(wadinfo_t)) {
      Sys_Error("Wad file %s has truncated header", filename);
      return false;
   }
   header = (wadinfo_t *)wad_base;"""),
        ("    lumpinfo_t *lump = W_GetLumpinfo(name);\n", """    lumpinfo_t *lump = W_GetLumpinfo(name);
    if (!lump) Sys_ErrorFatal("%s: required lump missing: %s", __func__, name);
"""),
        ('      Sys_Error("%s: bad number: %i", __func__, num);',
         '      Sys_ErrorFatal("%s: bad number: %i", __func__, num);')])
    draw = base / "draw.c"
    source = draw.read_text()
    for old, new in (
        ('Sys_Error("menu_numcachepics', 'Sys_ErrorFatal("menu_numcachepics'),
        ('Sys_Error("%s: failed to load %s",', 'Sys_ErrorFatal("%s: failed to load %s",'),
        ('    SwapPic(dat);', '    if (com_filesize < (int)offsetof(qpic_t, data))\n        Sys_ErrorFatal("%s: truncated picture %s", __func__, path);\n    SwapPic(dat);'),
        ('Sys_Error("%s: %s has bad dimensions', 'Sys_ErrorFatal("%s: %s has bad dimensions')
    ):
        source = replace(source, old, new, "TyrQuake draw")
    # Off-screen drawing is recoverable: skip it rather than continue into an OOB write.
    for prefix, count in (("      ", 3), ("\t", 1)):
        marker = prefix + 'Sys_Error("%s: bad coordinates", __func__);'
        if source.count(marker) != count:
            raise ValueError("TyrQuake draw bounds sites changed")
        source = source.replace(marker, "{\n" + prefix + 'Sys_Error("%s: bad coordinates", __func__);\n'
                                + prefix + "return;\n   }")
    draw.write_text(source)
    (base / "libretro.c").write_text(c)


def prepare_boom3_lifecycle(root):
    """C++ engine exits must unwind to libretro, including incremental startup."""
    port = root / "sys/libretro"
    header = port / "retro_public.h"
    main = port / "retro_main.cpp"
    frontend = port / "libretro.cpp"
    engine = root / "framework/Common.cpp"
    h, m, c, e = (p.read_text() for p in (header, main, frontend, engine))
    h = replace(h, "void\t\tLibRetro_Exit( int ret );",
        """/* Distinct from recoverable idException (ERP_DROP). Never crosses the C ABI. */
struct AmbientCoreExit {};
void\t\tLibRetro_Exit( int ret );""", "Boom3 exit ABI")
    m = replace(m, """\t// in case of signal, handler tries a common->Quit
\t// we use set_exit to maintain a correct exit code
\tif ( set_exit ) {
\t\texit( set_exit );
\t}
\texit( ret );""", """\t(void)ret;
\tLibRetro_RequestShutdown();
\tthrow AmbientCoreExit();""", "Boom3 process exit")
    m = replace(m, "void Sys_Quit(void) {\n\tLibRetro_RequestShutdown();\n}",
        "void Sys_Quit(void) {\n\tLibRetro_RequestShutdown();\n\tthrow AmbientCoreExit();\n}", "Boom3 Quit")
    # Do not destroy objects underneath their own active C++ stack frames.
    marker = "\tShutdown();\n\n\tSys_Error( \"%s\", errorMessage );"
    if e.count(marker) != 2:
        raise ValueError("Boom3 fatal cleanup anchors changed")
    e = e.replace(marker, "\tSys_Error( \"%s\", errorMessage );")
    # Reset incremental boot state on shutdown, including a failed startup.
    e = replace(e, "void idCommonLocal::Shutdown( void ) {",
        "void idCommonLocal::Shutdown( void ) {\n\tcomInitStep = -1;\n\tcomInitIncremental = false;", "Boom3 reload")
    e = replace(e, "\tidLib::ShutDown();\n}", "\tidLib::ShutDown();\n\tcom_errorEntered = 0;\n}", "Boom3 error latch")
    def patch(old, new):
        nonlocal c
        c = replace(c, old, new, "Boom3 lifecycle")
    patch("static bool quit_requested;", "static bool quit_requested, ambient_loaded, ambient_boot_started;")
    patch("""\tif ( quit_requested || !environ_cb )
\t\treturn;
\tquit_requested = environ_cb( RETRO_ENVIRONMENT_SHUTDOWN, NULL );
\tif ( !quit_requested && log_cb )""", """\tif ( quit_requested )
\t\treturn;
\tquit_requested = true;
\tif ( (!environ_cb || !environ_cb( RETRO_ENVIRONMENT_SHUTDOWN, NULL )) && log_cb )""")
    # Guard the externally callable paths that can call the engine. A distinct
    # C++ exception unwinds RAII objects and bypasses the recoverable idException handler.
    for signature, name, args, result, check, fallback, handler in (
        ("static void context_reset(void)", "ambient_context_reset", "", "void", "", "", ""),
        ("static void context_destroy(void)", "ambient_context_destroy", "", "void", "", "", ""),
        ("void retro_set_controller_port_device(unsigned port, unsigned device)", "ambient_controller", "port, device", "void", "", "", ""),
        ("void retro_run(void)", "ambient_run", "", "void", "if (!ambient_loaded || quit_requested) return;", "",
         "if (!libretro_shared_context && !LR_VULKAN()) glsm_ctl(GLSM_CTL_STATE_UNBIND, NULL);"),
        ("size_t retro_serialize_size(void)", "ambient_serialize_size", "", "size_t", "if (!ambient_loaded || quit_requested) return 0;", "0", ""),
        ("bool retro_serialize(void *data_, size_t size)", "ambient_serialize", "data_, size", "bool", "if (!ambient_loaded || quit_requested) return false;", "false", ""),
        ("bool retro_unserialize(const void *data_, size_t size)", "ambient_unserialize", "data_, size", "bool", "if (!ambient_loaded || quit_requested) return false;", "false", ""),
    ):
        formal = signature[signature.index("("):]
        private = f"static {result} {name}{formal}"
        call = ("" if result == "void" else "return ") + f"{name}({args});"
        catch = (handler + " " if handler else "") + ("return " + fallback + ";" if fallback else "")
        patch(signature + "\n{", private + ";\n" + signature + "\n{\n\t" + check +
              "\n\ttry { " + call + " } catch ( const AmbientCoreExit & ) { " + catch + " }\n}\n" + private + "\n{")
    patch("bool retro_load_game(const struct retro_game_info *info)\n{", """static bool ambient_load_game(const struct retro_game_info *info);
bool retro_load_game(const struct retro_game_info *info)
{
    if (!info || !info->path || !*info->path || ambient_loaded) return false;
    quit_requested = false;
    try {
        ambient_loaded = ambient_load_game(info) && !quit_requested;
        return ambient_loaded;
    } catch (const AmbientCoreExit &) { return false; }
}
static bool ambient_load_game(const struct retro_game_info *info)
{""")
    patch("""\t\tstatic bool boot_started = false;
\t\tif (!boot_started) {
\t\t\tnetwork_init();
\t\t\tboot_started = true;
\t\t}""", """\t\tif (!ambient_boot_started) {
\t\t\tnetwork_init();
\t\t\tambient_boot_started = true;
\t\t}""")
    patch("void retro_unload_game(void)\n{", """void retro_unload_game(void)
{
    if (!ambient_loaded && !ambient_boot_started) return;
    ambient_loaded = false;""")
    patch("""\tif (common && !first_boot)
\t\tcommon->Shutdown();""", """\tif (common && ambient_boot_started) {
        ambient_boot_started = false;
        try { common->Shutdown(); } catch (const AmbientCoreExit &) {}
    }""")
    patch("void retro_deinit(void)\n{", "void retro_deinit(void)\n{\n   retro_unload_game();")
    for p, s in ((header, h), (main, m), (frontend, c), (engine, e)):
        p.write_text(s)


def prepare_boom3_android(root):
    """Translate the pinned upstream GLES2 Android Makefile into the NDK worker format."""
    makefile = (root / "Makefile").read_text()
    common = (root / "Makefile.common").read_text()
    require(makefile, ["else ifneq (,$(findstring android,$(platform)))",
                       "CORE =\n   ifeq ($(origin CC), default)"],
            "Boom3 Android renderer")
    require(common, ["SRC_GAME\t:=\t$(SRC_GAME_D3XP)", "ifeq ($(GLES),1)\nifeq ($(GLES_VER),3)",
                     "SOURCES_CXX\t:=\\", "SOURCES_C\t:=\\"], "Boom3 source manifest")
    jni = root / "jni"
    jni.mkdir(exist_ok=True)
    for name in ("Android.mk", "Application.mk"):
        if (jni / name).exists():
            raise ValueError("Boom3 now has an upstream Android recipe; review it before updating")
    (jni / "Android.mk").write_text(r"""LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
CORE_DIR := $(LOCAL_PATH)/..
GLES := 1
GLES_VER := 2
HAVE_THREADS := 1
HAVE_VULKAN_RENDERER := 0
HAVE_ARM_NEON_ASM_OPTIMIZATIONS := 0
include $(CORE_DIR)/Makefile.common
LOCAL_MODULE := boom3_libretro
# Shader .o names in the upstream GNU Make manifest refer to C++ sources.
LOCAL_SRC_FILES := $(patsubst $(CORE_DIR)/%,../%,$(patsubst %.o,%.cpp,$(SOURCES_CXX)) $(SOURCES_C))
D3_ARCH := $(TARGET_ARCH)
D3_SIZEOFPTR := 4
ifeq ($(TARGET_ARCH_ABI),arm64-v8a)
    D3_ARCH := aarch64
    D3_SIZEOFPTR := 8
else ifeq ($(TARGET_ARCH_ABI),x86_64)
    D3_SIZEOFPTR := 8
endif
LOCAL_C_INCLUDES := $(CORE_DIR) $(CORE_DIR)/sys/libretro/config $(CORE_DIR)/d3xp $(LIBRETRO_COMM_DIR)/include
LOCAL_CFLAGS := -O3 -DLIBRETRO -DHAVE_OPENGLES -DHAVE_OPENGLES2 -DD3_OSTYPE=\"linux\" -DD3_ARCH=\"$(D3_ARCH)\" -DD3_SIZEOFPTR=$(D3_SIZEOFPTR) -DBASE=ON
LOCAL_CFLAGS += -DHAVE_THREADS -DHAVE_MMAP -DHAVE_RTGA -DHAVE_RDDS -DHAVE_RJPEG -DHAVE_RVORBIS -DHAVE_RWAV
LOCAL_CFLAGS += -ffp-contract=off -fno-strict-aliasing -fomit-frame-pointer
LOCAL_CONLYFLAGS := -std=gnu11
LOCAL_CPPFLAGS := -std=gnu++11 -Wno-writable-strings -Wno-c++11-narrowing
LOCAL_CPP_FEATURES := exceptions rtti
LOCAL_LDFLAGS := -Wl,--version-script=$(CORE_DIR)/link.T -Wl,--no-undefined
LOCAL_LDLIBS := -lGLESv2 -ldl -llog -lm -latomic
include $(BUILD_SHARED_LIBRARY)
""")
    (jni / "Application.mk").write_text(
        "APP_PLATFORM := android-29\nAPP_STL := c++_static\nAPP_OPTIM := release\n")


def prepare_boom3_core(root):
    prepare_boom3_android(root)
    prepare_boom3_lifecycle(root)


SCUMMVM_GL_PATCHES = [
    ["#include \"backends/platform/libretro/include/libretro-gl-context-handoff.h\"\n",
     "#include \"backends/platform/libretro/include/libretro-gl-context-handoff.h\"\n#include <sys/stat.h>\n"],
    # 3D engines draw straight into the frontend's framebuffer and need its depth and stencil.
    ["\t\thw_render.bottom_left_origin = true;\n",
     "\t\thw_render.bottom_left_origin = true;\n\t\thw_render.depth = true;\n\t\thw_render.stencil = true;\n"],
    ["static void setup_hw_rendering(void) {\n\n\tenum retro_pixel_format pixel_fmt;\n#ifdef USE_OPENGL\n", """#ifdef USE_OPENGL
/* The 3D engines load their shaders from ScummVM's engine data and stop with an error when
 * they are missing. The software renderer needs no shaders. */
static bool ambient_engine_shaders_available(void) {
	const char *system_dir = retro_get_system_dir();
	char path[4096];
	struct stat info;
	int length = system_dir ? snprintf(path, sizeof(path), "%s/scummvm/extra/shaders", system_dir) : -1;
	return length > 0 && (size_t)length < sizeof(path) && stat(path, &info) == 0 && S_ISDIR(info.st_mode);
}
#endif

static void setup_hw_rendering(void) {

	enum retro_pixel_format pixel_fmt;
#ifdef USE_OPENGL
	if ((video_hw_mode & VIDEO_GRAPHIC_MODE_REQUEST_HW) && !ambient_engine_shaders_available()) {
		if (retro_log_cb)
			retro_log_cb(RETRO_LOG_WARN, "ScummVM engine data (shaders) not installed, using software rendering.\\n");
		video_hw_mode = VIDEO_GRAPHIC_MODE_REQUEST_SW;
	}
"""],
]


def prepare_scummvm_gl(root):
    path = root / "src/libretro-core.cpp"
    source = path.read_text()
    for old, new in SCUMMVM_GL_PATCHES:
        source = replace(source, old, new, "ScummVM hardware rendering")
    path.write_text(source)


def apply_engine_lifecycle(root, changes):
    """Apply exact, pinned engine lifecycle anchors; reject drift before publication."""
    prepared = {}
    for relative, substitutions in changes.items():
        path = root / relative
        source = path.read_text()
        for old, new in substitutions:
            source = replace(source, old, new, f"{relative} engine lifecycle")
        prepared[path] = source
    for path, source in prepared.items():
        path.write_text(source)


def prepare_openlara_lifecycle(root):
    # The catalog NDK root is src/platform/libretro.
    apply_engine_lifecycle(root.parents[2], {"src/platform/libretro/main.cpp": [
        ("Sound::Frame *sndData;", "Sound::Frame *sndData;\nstatic bool ambient_loaded, ambient_stopped = true;"),
        ("static retro_environment_t environ_cb;", """static retro_environment_t environ_cb;
static bool ambient_quit_requested()
{
   if (!Core::isQuit) return false;
   if (!ambient_stopped) {
      ambient_stopped = true;
      if (environ_cb) environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
   }
   return true;
}"""),
        ("void retro_run(void)\n{", """void retro_run(void)
{
   if (!ambient_loaded || ambient_stopped || ambient_quit_requested() || !sndData)
      return;"""),
        ("   updated = Game::update();\n   if (updated)", """   updated = Game::update();
   if (ambient_quit_requested()) return;
   if (updated)"""),
        ("      Game::render();\n      video_cb", "      Game::render();\n      if (ambient_quit_requested()) return;\n      video_cb"),
        ("   Game::init(levelpath);", "   Game::init(levelpath);\n   ambient_quit_requested();"),
        ("bool retro_load_game(const struct retro_game_info *info)\n{", """bool retro_load_game(const struct retro_game_info *info)
{
   if (ambient_loaded || !info || !info->path || !path_is_absolute(info->path) ||
       strlen(info->path) >= 1024) return false;
   Core::isQuit = false;"""),
        ("   strcpy(contentDir, basedir);", """   if (strlen(basedir) >= sizeof(contentDir)) {
      fprintf(stderr, "[openlara]: Content directory exceeds engine path limit.\\n");
      return false;
   }
   strcpy(contentDir, basedir);"""),
        ("   strcpy(levelpath, (info->path+strlen(contentDir)));", """   const char *relative = info->path + strlen(contentDir);
   if (strlen(relative) >= sizeof(levelpath)) {
      fprintf(stderr, "[openlara]: Level path exceeds engine path limit.\\n");
      return false;
   }
   strcpy(levelpath, relative);"""),
        ('   fprintf(stderr, "Loaded game!\\n");', """   ambient_loaded = true;
   ambient_stopped = false;
   fprintf(stderr, "Loaded game!\\n");"""),
        ("   delete[] sndData;\n   Game::deinit();", """   ambient_loaded = false;
   ambient_stopped = true;
   if (sndData) {
      delete[] sndData;
      sndData = NULL;
      Game::deinit();
   }"""),
    ]})


def prepare_nxengine_lifecycle(root):
    apply_engine_lifecycle(root, {
        "nxengine/libretro/libretro.cpp": [
            ("static unsigned g_frame_cnt;", """static unsigned g_frame_cnt, frame_cnt;
static bool ambient_loaded, ambient_stopped = true;
static bool ambient_quit_requested()
{
   if (game.running) return false;
   if (!ambient_stopped) {
      ambient_stopped = true;
      if (environ_cb) environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
   }
   return true;
}"""),
            ("extern bool pre_main(void);", "extern bool pre_main(const char *content_path);"),
            ("bool retro_load_game(const struct retro_game_info *game)\n{", """bool retro_load_game(const struct retro_game_info *game)
{
   if (ambient_loaded || (game && (!game->path || !*game->path ||
       strlen(game->path) >= sizeof(g_dir)))) return false;"""),
            ("   if (pre_main())\n      return false;\n   return true;", """   if (pre_main(game ? game->path : NULL))
      return false;
   ambient_loaded = true;
   ambient_stopped = false;
   g_frame_cnt = frame_cnt = 0;
   return true;"""),
            ("void retro_reset(void)\n{", "void retro_reset(void)\n{\n   if (!ambient_loaded || ambient_stopped) return;"),
            ("   poll_cb();\n   static unsigned frame_cnt = 0;", """   if (!ambient_loaded || ambient_stopped || ambient_quit_requested()) return;
   poll_cb();"""),
            ("\n      while (!run_main());", "\n      while (!run_main() && game.running) {}\n      if (ambient_quit_requested()) return;"),
            ("\n         while (!run_main());", "\n         while (!run_main() && game.running) {}\n         if (ambient_quit_requested()) return;"),
            ("   if (!game.running) environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);", "   ambient_quit_requested();"),
            ("   post_main();", """   if (!ambient_loaded) return;
   ambient_loaded = false;
   ambient_stopped = true;
   post_main();"""),
        ],
        "nxengine/main.cpp": [
            ("bool pre_main(void)\n{", "static bool in_gameloop = false;\n\nbool pre_main(const char *content_path)\n{\n   in_gameloop = false;"),
            ("""   retro_create_path_string(filename, sizeof(filename), g_dir, "Doukutsu.exe");
   fp = rfopen(filename, "rb");

   if (!cachefiles_init(fp))
      return 1;

   if (sound_init(fp))
      return 1;

   if (extract_stages(fp))
   {
      rfclose(fp);
      return 1;
   }

   rfclose(fp);""", """   // A selected executable must be opened by its actual spelling. System
   // directory launches retain the canonical fallback.
   retro_create_path_string(filename, sizeof(filename), g_dir, "Doukutsu.exe");
   fp = rfopen(content_path ? content_path : filename, "rb");
   if (!fp) {
      if (log_cb) log_cb(RETRO_LOG_ERROR, "Cave Story executable cannot be opened.\\n");
      return 1;
   }
   unsigned char signature[2];
   // Last embedded image in the pinned EXE table: 0x16722f + 1373 bytes.
   // Do not feed truncated reads to the image, audio and stage extractors.
   if (rfseek(fp, 0, SEEK_END) < 0 || rftell(fp) < 0x16778c ||
       rfseek(fp, 0, SEEK_SET) < 0 || rfread(signature, 1, 2, fp) != 2 ||
       signature[0] != 'M' || signature[1] != 'Z') {
      if (log_cb) log_cb(RETRO_LOG_ERROR, "Cave Story executable is truncated or incompatible.\\n");
      rfclose(fp);
      return 1;
   }
   // The map table is a cheap version/structure check before audio extraction.
   if (extract_stages(fp)) {
      if (log_cb) log_cb(RETRO_LOG_ERROR, "Cave Story executable has an incompatible stage table.\\n");
      rfclose(fp);
      return 1;
   }
   if (!cachefiles_init(fp)) {
      rfclose(fp);
      cachefiles_close();
      return 1;
   }
   if (sound_init(fp)) {
      rfclose(fp);
      cachefiles_close();
      return 1;
   }
   rfclose(fp);"""),
            ("static bool in_gameloop = false;\n\nbool run_main", "bool run_main"),
            ("\t// freeze frame\n\tgame.tick();\n\n\torg_run();", """\t// Do not tick or mix a stopped engine.
\tif (!game.running) return;
\tgame.tick();
\tif (!game.running) return;
\torg_run();"""),
        ],
        "nxengine/extract-auto/extractstages.c": [
            ("\trfseek(exefp, DATA_OFFSET, SEEK_SET);\n\trfread(exemapdata, sizeof(struct EXEMapRecord), _NMAPS, exefp);", """\tif (rfseek(exefp, DATA_OFFSET, SEEK_SET) < 0 ||
\t    rfread(exemapdata, sizeof(struct EXEMapRecord), _NMAPS, exefp) != _NMAPS)
\t\treturn 1;"""),
            ("\t\tstrcpy(stages[i].filename, exemapdata[i].filename);", """\t\t/* Fixed-width EXE records are not guaranteed to contain C strings. */
\t\tif (!memchr(exemapdata[i].filename, 0, sizeof(exemapdata[i].filename)) ||
\t\t    !memchr(exemapdata[i].caption, 0, sizeof(exemapdata[i].caption)) ||
\t\t    !memchr(exemapdata[i].tileset, 0, sizeof(exemapdata[i].tileset)) ||
\t\t    !memchr(exemapdata[i].background, 0, sizeof(exemapdata[i].background)) ||
\t\t    !memchr(exemapdata[i].NPCset1, 0, sizeof(exemapdata[i].NPCset1)) ||
\t\t    !memchr(exemapdata[i].NPCset2, 0, sizeof(exemapdata[i].NPCset2)))
\t\t\treturn 1;
\t\tstrcpy(stages[i].filename, exemapdata[i].filename);"""),
        ],
        "nxengine/ai/village/village.cpp": [
            ("ASSERT((o->y % TILE_H) == 0);", """if ((o->y % TILE_H) != 0) {
\t\t\t\t\t\tif (log_cb) log_cb(RETRO_LOG_ERROR, "Toroko ground alignment invariant failed.\\n");
\t\t\t\t\t\tgame.running = false;
\t\t\t\t\t\treturn;
\t\t\t\t\t}"""),
        ],
    })


def prepare_cannonball_lifecycle(root):
    apply_engine_lifecycle(root, {"src/main/libretro/main.c": [
        ("static bool cannonball_game_inited     = false;", """static bool ambient_loaded, ambient_stopped = true;
static bool cannonball_game_inited     = false;"""),
        ("   Menu_populate(menu);\n\n   return true;", """   Menu_populate(menu);
   ambient_loaded = true;
   ambient_stopped = false;
   return true;"""),
        ("    cannonball_game_inited = false;\n    Audio_stop_audio", """    if (!ambient_loaded) return;
    ambient_loaded = false;
    ambient_stopped = true;
    cannonball_game_inited = false;
    Audio_stop_audio"""),
        ("    free(menu);\n}", "    free(menu);\n    menu = NULL;\n}"),
        ("void retro_reset(void)\n{", "void retro_reset(void)\n{\n    if (!ambient_loaded || ambient_stopped) return;"),
        ("void retro_run(void)\n{", """static void ambient_request_quit(void)
{
    if (!ambient_stopped) {
        ambient_stopped = true;
        if (environ_cb) environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
    }
}
void retro_run(void)
{
    if (!ambient_loaded || ambient_stopped) return;
    if (cannonball_state == STATE_QUIT) {
        ambient_request_quit();
        return;
    }"""),
        ("            Menu_tick(menu);\n            Input_frame_done", """            Menu_tick(menu);
            if (cannonball_state == STATE_QUIT) {
                ambient_request_quit();
                return;
            }
            Input_frame_done"""),
        ("            environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);\n            return;", "            ambient_request_quit();\n            return;"),
        ("    /* Draw Video */\n    Video_prepare_frame", """    if (cannonball_state == STATE_QUIT) {
        ambient_request_quit();
        return;
    }
    /* Draw Video */
    Video_prepare_frame"""),
    ]})


def prepare_reminiscence_lifecycle(root):
    apply_engine_lifecycle(root, {"src/libretro.cpp": [
        ('#include "libretro.h"', '#include <exception>\n#include "libretro.h"'),
        ("static bool libretro_supports_bitmasks = false;", "static bool libretro_supports_bitmasks = false;\nstatic bool ambient_stopped = true;\nstatic bool ambient_quit_requested();"),
        ("bool retro_serialize(void *data, size_t size)\n{", "bool retro_serialize(void *data, size_t size)\n{\n   if (ambient_stopped || !game) return false;"),
        ("bool retro_unserialize(const void *data, size_t size)\n{", "bool retro_unserialize(const void *data, size_t size) try\n{\n   if (ambient_stopped || !game) return false;"),
        ("   return game->unserializeState(&f);\n}", """   return game->unserializeState(&f);
}
catch (...) {
   if (game) game->running = false;
   ambient_quit_requested();
   return false;
}"""),
        ("bool retro_load_game(const struct retro_game_info *info)\n{", """bool retro_load_game(const struct retro_game_info *info) try
{
    if (game || !info || !info->path || !*info->path) return false;"""),
        ("\tchar *dataPath = strdup(info->path);\n\tpath_basedir(dataPath);", "\tchar *dataPath = strdup(info->path);\n\tif (!dataPath) return false;\n\tpath_basedir(dataPath);"),
        ("\tif (version != kResourceTypeDOS)\n\t\treturn false;", """\tif (version != kResourceTypeDOS) {
\t\tdelete fs;
\t\tfs = NULL;
\t\treturn false;
\t}"""),
        ('\t\t\tlog_cb(RETRO_LOG_INFO, "[RE]: XRGB8888 is not supported.\\n");\n\t\treturn false;', """\t\t\tlog_cb(RETRO_LOG_INFO, "[RE]: XRGB8888 is not supported.\\n");
\t\tdelete fs;
\t\tfs = NULL;
\t\treturn false;"""),
        ("\tmemset(&lastInput, 0, sizeof(lastInput));\n\n\treturn true;", "\tmemset(&lastInput, 0, sizeof(lastInput));\n\tambient_stopped = false;\n\n\treturn true;"),
        ("\treturn true;\n}\n\nbool retro_load_game_special", """\treturn true;
}
catch (const std::exception &error) {
   if (log_cb) log_cb(RETRO_LOG_ERROR, "Flashback load failed: %s\\n", error.what());
   retro_unload_game();
   return false;
}
catch (...) {
   if (log_cb) log_cb(RETRO_LOG_ERROR, "Flashback load failed\\n");
   retro_unload_game();
   return false;
}

bool retro_load_game_special"""),
        ("void retro_unload_game(void)\n{", "void retro_unload_game(void)\n{\n   ambient_stopped = true;"),
        ("void retro_reset(void)\n{\n\tgame->resetGameState();", "void retro_reset(void)\n{\n\tif (!ambient_stopped && game) game->resetGameState();"),
        ("void retro_run(void)\n{", """static bool ambient_quit_requested()
{
   if (game && game->running) return false;
   if (!ambient_stopped) {
      ambient_stopped = true;
      if (environ_cb) environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
   }
   return true;
}
void retro_run(void) try
{
   if (ambient_stopped || ambient_quit_requested()) return;"""),
        ("   game->runFrame();\n\n   //VIDEO", "   game->runFrame();\n   if (ambient_quit_requested()) return;\n\n   //VIDEO"),
        ("   audio_batch_cb((int16_t *) stereoBuffer, samplesPerFrame);\n}", """   audio_batch_cb((int16_t *) stereoBuffer, samplesPerFrame);
}
catch (const std::exception &error) {
   if (log_cb) log_cb(RETRO_LOG_ERROR, "Flashback frame failed: %s\\n", error.what());
   if (game) game->running = false;
   ambient_quit_requested();
}
catch (...) {
   if (log_cb) log_cb(RETRO_LOG_ERROR, "Flashback frame failed\\n");
   if (game) game->running = false;
   ambient_quit_requested();
}"""),
    ],
    "src/resource.cpp": [
        ('#include "resource.h"', '#include <stdexcept>\n#include "resource.h"'),
        ("\t\t\t\tdefault:\n\t\t\t\t\tlog_cb(RETRO_LOG_ERROR, \"Cannot load '%s' type %d\\n\", _entryName, objType);", """\t\t\t\tdefault:
\t\t\t\t\tfree(dat);
\t\t\t\t\tthrow std::runtime_error(_entryName);"""),
        ("\tFile f;\n\tif (f.open(_entryName, \"rb\", _fs)) {\n\t\tassert(loadStub);", """\tFile f;
\tif (f.open(_entryName, "rb", _fs)) {
\t\tif (!loadStub || !f.size()) throw std::runtime_error(_entryName);"""),
        ("""\t\t(this->*loadStub)(&f);
\t\tif (f.ioErr()) {
\t\t\tlog_cb(RETRO_LOG_ERROR, "I/O error when reading '%s'\\n", _entryName);
\t\t}""", """\t\t(this->*loadStub)(&f);
\t\tif (f.ioErr()) throw std::runtime_error(_entryName);"""),
        ("""\t\tlog_cb(RETRO_LOG_ERROR, "Cannot open '%s'\\n", _entryName);
\t}
}

void Resource::load_CT""", """\t\t// All live callers of load() consume the requested data immediately.
\t\t// Logging and continuing eventually dereferences an absent asset.
\t\tthrow std::runtime_error(_entryName);
\t}
}

void Resource::load_CT"""),
    ],
    "src/resource.h": [
        ("\t\tif (_cine_off) {", "\t\tif (_cine_off && _cine_txt) {"),
    ],
    "src/resource_aba.cpp": [
        ('#include "resource_aba.h"', '#include <stdexcept>\n#include "resource_aba.h"'),
        ("""      _entriesCount = _f.readUint16BE();
      _entries = (ResourceAbaEntry *)calloc(_entriesCount, sizeof(ResourceAbaEntry));""", """      const uint32_t length = _f.size();
      if (length < 2) throw std::runtime_error("Flashback ABA header is missing");
      _entriesCount = _f.readUint16BE();
      const uint32_t directory_end = 2u + 26u * (uint32_t)_entriesCount;
      if (!_entriesCount || directory_end > length)
         throw std::runtime_error("Flashback ABA directory is truncated");
      _entries = (ResourceAbaEntry *)calloc(_entriesCount, sizeof(ResourceAbaEntry));
      if (!_entries) throw std::runtime_error("Flashback ABA allocation failed");"""),
        ("""         if (i != 0) {
            assert(nextOffset == _entries[i].offset);
         }
         nextOffset = _entries[i].offset + _entries[i].compressedSize;""", """         const ResourceAbaEntry &entry = _entries[i];
         if (_f.ioErr() || !memchr(entry.name, 0, sizeof(entry.name)) ||
             entry.offset < directory_end || entry.offset > length ||
             !entry.compressedSize || entry.compressedSize > length - entry.offset ||
             !entry.size || entry.size > 64u * 1024u * 1024u ||
             (i != 0 && nextOffset != entry.offset))
            throw std::runtime_error("Flashback ABA entry is invalid");
         nextOffset = entry.offset + entry.compressedSize;"""),
        ("""      uint8_t *tmp = (uint8_t *)malloc(e->compressedSize);
      _f.seek(e->offset);
      _f.read(tmp, e->compressedSize);""", """      uint8_t *tmp = (uint8_t *)malloc(e->compressedSize);
      if (!tmp) throw std::runtime_error("Flashback ABA allocation failed");
      _f.seek(e->offset);
      if (_f.read(tmp, e->compressedSize) != e->compressedSize) {
         free(tmp);
         throw std::runtime_error("Flashback ABA read failed");
      }"""),
        ("""         dst = (uint8_t *)malloc(e->size);
         const bool ret = delphine_unpack(dst, tmp, e->compressedSize);
         if (!ret) {
            log_cb(RETRO_LOG_ERROR, "Bad CRC for '%s'\\n", name);
         }
         free(tmp);""", """         if (e->compressedSize < 12 ||
             READ_BE_UINT32(tmp + e->compressedSize - 4) != e->size) {
            free(tmp);
            throw std::runtime_error("Flashback ABA decompressed size mismatch");
         }
         dst = (uint8_t *)malloc(e->size);
         if (!dst) {
            free(tmp);
            throw std::runtime_error("Flashback ABA allocation failed");
         }
         const bool ret = delphine_unpack(dst, tmp, e->compressedSize);
         free(tmp);
         if (!ret) {
            free(dst);
            throw std::runtime_error("Flashback ABA checksum failed");
         }"""),
    ],
    })


def prepare_ecwolf_lifecycle(root):
    # The catalog NDK root is src/libretro.
    apply_engine_lifecycle(root.parents[1], {
        "src/libretro/libretro.cpp": [
            ("static bool in_retro_run = false;", """static bool in_retro_run = false;
static bool ambient_stopped = true;
struct AmbientQuit {};
static void ambient_request_shutdown();"""),
            ("\tenviron_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);\n\tthrow CFatalError", "\tambient_request_shutdown();\n\tthrow CFatalError"),
            ("void retro_unload_game()\n{", "void retro_unload_game()\n{\n\tambient_stopped = true;\n\tin_retro_run = false;"),
            ("// Unlike Quit(), this is not an error path: it does not log a fatal error or\n// throw; it just requests shutdown.", "// Unlike Quit(), this is not an error path: unwind the active frame without a fatal log."),
            ("""void Libretro_RequestQuit(void)
{
\tif (environ_cb)
\t\tenviron_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
}""", """static void ambient_request_shutdown()
{
\tif (!ambient_stopped) {
\t\tambient_stopped = true;
\t\tif (environ_cb) environ_cb(RETRO_ENVIRONMENT_SHUTDOWN, NULL);
\t}
}
void Libretro_RequestQuit(void)
{
\tambient_request_shutdown();
\t// Unwind TopLoopStep instead of advancing the menu/audio after Quit.
\tthrow AmbientQuit();
}"""),
            ("\tScanner::SetMessageHandler(ScannerMessageHandler);", """\tif (!info || !num_info || !info->path || !*info->path) return false;
\tambient_stopped = false;
\tScanner::SetMessageHandler(ScannerMessageHandler);"""),
            ("\t\treturn try_retro_load_game(info, 1);", "\t\tbool loaded = try_retro_load_game(info, 1);\n\t\tif (!loaded) ambient_stopped = true;\n\t\treturn loaded;"),
            ('\t\tlog_cb (RETRO_LOG_ERROR, "Error loading game: %s\\n", err.GetMessage());\n\t\treturn false;\n\t} catch (...)', '\t\tambient_stopped = true;\n\t\tlog_cb (RETRO_LOG_ERROR, "Error loading game: %s\\n", err.GetMessage());\n\t\treturn false;\n\t} catch (...)'),
            ('\t\tlog_cb (RETRO_LOG_ERROR, "Unknown exception while loading game\\n");', '\t\tambient_stopped = true;\n\t\tlog_cb (RETRO_LOG_ERROR, "Unknown exception while loading game\\n");'),
            ("void retro_run(void)\n{", "void retro_run(void) try\n{\n\tif (ambient_stopped) return;"),
            ("\tin_retro_run = false;\n}\n\n\nvoid retro_get_system_info", """\tin_retro_run = false;
}
catch (const AmbientQuit &) {
\tin_retro_run = false;
}
catch (CDoomError &err) {
\tin_retro_run = false;
\tif (log_cb) log_cb(RETRO_LOG_ERROR, "ECWolf frame: %s\\n", err.GetMessage());
\tambient_request_shutdown();
}
catch (...) {
\tin_retro_run = false;
\tif (log_cb) log_cb(RETRO_LOG_ERROR, "ECWolf frame failed\\n");
\tambient_request_shutdown();
}

void retro_get_system_info"""),
            ("void retro_reset(void)\n{", "void retro_reset(void)\n{\n\tif (ambient_stopped) return;"),
            ("bool retro_serialize(void *data_, size_t size)\n{", "bool retro_serialize(void *data_, size_t size) try\n{\n\tif (ambient_stopped || !data_) return false;"),
            ("\tsnapshot.SerializeToBuffer(data_);\n\n\treturn true;\n}", """\tsnapshot.SerializeToBuffer(data_);
\treturn true;
}
catch (...) {
\tif (log_cb) log_cb(RETRO_LOG_ERROR, "ECWolf state capture failed\\n");
\tambient_request_shutdown();
\treturn false;
}"""),
            ("bool retro_unserialize(const void *data_, size_t size)\n{", """bool retro_unserialize(const void *data_, size_t size) try
{
\tif (ambient_stopped || !data_ || size < 8) return false;
\tconst uint8_t *bytes = static_cast<const uint8_t *>(data_);
\tuint32_t packed = 0, unpacked = 0;
\tfor (unsigned i = 0; i < 4; ++i) {
\t\tpacked = (packed << 8) | bytes[i];
\t\tunpacked = (unpacked << 8) | bytes[4+i];
\t}
\t// The native memory-file reader trusts its two big-endian size fields.
\tif (!unpacked || unpacked > 64u * 1024u * 1024u ||
\t    (packed ? packed : unpacked) > size - 8) return false;"""),
            ("\tsnapshot.Open((void *)data_);", "\tif (!snapshot.Open((void *)data_)) return false;"),
            ("\tredrawPlay(&g_state);\n\n\treturn true;\n}", """\tredrawPlay(&g_state);
\treturn true;
}
catch (...) {
\tloadedgame = false;
\tif (log_cb) log_cb(RETRO_LOG_ERROR, "ECWolf state restore failed\\n");
\tambient_request_shutdown();
\treturn false;
}"""),
            ("\t\treturn try_retro_load_game(info, num);", "\t\tbool loaded = try_retro_load_game(info, num);\n\t\tif (!loaded) ambient_stopped = true;\n\t\treturn loaded;"),
            ('\t\tlog_cb (RETRO_LOG_ERROR, "Error loading game: %s\\n", err.GetMessage());\n\t\treturn false;\n\t}\n}', """\t\tambient_stopped = true;
\t\tlog_cb (RETRO_LOG_ERROR, "Error loading game: %s\\n", err.GetMessage());
\t\treturn false;
\t} catch (...) {
\t\tambient_stopped = true;
\t\tif (log_cb) log_cb(RETRO_LOG_ERROR, "ECWolf subsystem load failed\\n");
\t\treturn false;
\t}
}"""),
            ("\tenviron_cb(RETRO_ENVIRONMENT_SHUTDOWN, 0);\n\tthrow CFatalError", "\tambient_request_shutdown();\n\tthrow CFatalError"),
        ],
        "src/scanner.cpp": [
            ('#include "scanner.h"', '#include <stdexcept>\n#include "scanner.h"'),
            ("\t\texit(0);", '\t\tthrow std::runtime_error("ECWolf script parse failed");'),
        ],
    })


# Added by the recipe; no upstream revision contains them.
VITAQUAKE2_GENERATED = {"ref_gl/ambient_gles.c", "ref_gl/ambient_gles.h"}
VITAQUAKE2_SOURCES = set(VITAQUAKE2_FRAME_PATCHES) | {"ref_gl/qgl.h", "ref_gl/gl_local.h"} | VITAQUAKE2_GENERATED

CORE_SOURCES = {
    "fceumm": {"src/drivers/libretro/libretro.c"},
    "prosystem": {"core/libretro.c"},
    "mgba": {"src/platform/libretro/libretro.c"},
    "prboom": {"libretro/libretro.c"},
    "freeintv": {"src/libretro.c"},
    "vitaquake2": VITAQUAKE2_SOURCES,
    "vitaquake2_rogue": VITAQUAKE2_SOURCES,
    "vitaquake2_xatrix": VITAQUAKE2_SOURCES,
    "vitaquake2_zaero": VITAQUAKE2_SOURCES,
    "pokemini": {"libretro/libretro.c"},
    "scummvm": {"backends/platform/libretro/src/libretro-core.cpp"},
    "tyrquake": {"common/libretro.c", "common/common.c", "common/draw.c", "common/zone.c",
                 "common/wad.c", "common/menu.c", "common/host_cmd.c", "common/sys.h"},
    "vitaquake3": {"code/libretro/libretro.c", "code/qcommon/common.c"},
    "boom3": {"neo/sys/libretro/libretro.cpp", "neo/sys/libretro/retro_main.cpp",
              "neo/sys/libretro/retro_public.h", "neo/framework/Common.cpp"},
    "ecwolf": {"src/libretro/libretro.cpp", "src/scanner.cpp"},
    "nxengine": {"nxengine/libretro/libretro.cpp", "nxengine/main.cpp", "nxengine/ai/village/village.cpp",
                 "nxengine/extract-auto/extractstages.c"},
    "cannonball": {"src/main/libretro/main.c"},
    "openlara": {"src/platform/libretro/main.cpp"},
    "reminiscence": {"src/libretro.cpp", "src/resource.cpp", "src/resource.h", "src/resource_aba.cpp"},
    "noods": {"src/libretro/libretro.cpp"},
    "melondsds": {"src/libretro/render/software.cpp", "src/libretro/render/software.hpp",
                  "src/libretro/render/opengl.cpp", "src/libretro/core/core.cpp", "src/libretro/format.cpp",
                  "src/libretro/PlatformOGLPrivate.h"},
    "mupen64plus_next_gles3": {"mupen64plus-video-paraLLEl/rdp.cpp"},
    "parallel_n64": {"mupen64plus-video-paraLLEl/parallel.c"},
    "mednafen_psx_hw": {"rhi/rhi_lib_vulkan.c"},
    "swanstation": {"src/common/vulkan/texture.h", "src/common/vulkan/texture.cpp", "src/core/gpu_hw_vulkan.cpp", "src/core/gpu_hw_vulkan.h"},
    "flycast": {"core/rend/vulkan/texture.h", "core/rend/vulkan/texture.cpp", "core/rend/vulkan/vk_context_lr.cpp", "core/rend/vulkan/vk_context_lr.h"},
}

def prepare_vulkan_frame_contract(root, core):
    if core == "mgba":
        prepare_mgba_software_frame(root)
    elif core == "freeintv":
        prepare_freeintv_software_frame(root)
    elif core == "vitaquake2":
        prepare_vitaquake2(root)
    # The Quake II mission packs compile the identical vitaQuake II frontend.
    elif core == "vitaquake2_rogue":
        prepare_vitaquake2(root)
    elif core == "vitaquake2_xatrix":
        prepare_vitaquake2(root)
    elif core == "vitaquake2_zaero":
        prepare_vitaquake2(root)
    elif core == "tyrquake":
        prepare_tyrquake_lifecycle(root)
    elif core == "scummvm":
        prepare_scummvm_gl(root)
    elif core in SOFTWARE_CORE_PATCHES:
        prepare_direct_software_core(root, core)
    elif core == "boom3":
        prepare_boom3_core(root)
    elif core == "vitaquake3":
        prepare_vitaquake3_lifecycle(root)
    elif core == "ecwolf":
        prepare_ecwolf_lifecycle(root)
    elif core == "nxengine":
        prepare_nxengine_lifecycle(root)
    elif core == "openlara":
        prepare_openlara_lifecycle(root)
    elif core == "cannonball":
        prepare_cannonball_lifecycle(root)
    elif core == "reminiscence":
        prepare_reminiscence_lifecycle(root)
    elif core == "noods":
        prepare_noods_software_frame(root)
    elif core == "melondsds":
        prepare_melonds(root)
    elif core == "mupen64plus_next_gles3":
        prepare_mupen64plus(root)
    elif core == "swanstation":
        prepare_swanstation(root)
    elif core == "flycast":
        prepare_flycast(root)
    elif core == "parallel_n64":
        prepare_parallel_n64(root)
    elif core == "mednafen_psx_hw":
        prepare_beetle_psx(root)
