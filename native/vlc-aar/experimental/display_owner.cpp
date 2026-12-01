#include "display_owner.h"
#include "conversion_cache.h"
#include "submission.h"
#include "queue_retirement.h"
#include "present_retirement.h"
#include "slot_pool.h"
#include "queue_transfer.h"
#include <array>
#include <optional>
#include <new>
#include <chrono>
#include <thread>

using namespace ambient::vlc_ahb;
namespace {
constexpr size_t slot_count = 3;
using Pool = SlotPool<slot_count>;
using State = Pool::State;
struct Commands {
    PFN_vkGetDeviceQueue get_queue{};
    PFN_vkCreateCommandPool create_pool{};
    PFN_vkDestroyCommandPool destroy_pool{};
    PFN_vkAllocateCommandBuffers allocate{};
    PFN_vkResetCommandBuffer reset{};
    PFN_vkBeginCommandBuffer begin{};
    PFN_vkEndCommandBuffer end{};
    PFN_vkCmdPipelineBarrier barrier{};
    PFN_vkCreatePipelineCache create_pipeline_cache{};
    PFN_vkDestroyPipelineCache destroy_pipeline_cache{};
};
struct Slot {
    std::optional<ConversionCacheEntry> cache;
    std::optional<FrameLease> lease;
    std::optional<Submission> submission;
    Pool::Ticket ticket{};
    VkCommandBuffer cmd{};
    RetiredCommandRecording recording;
    VkSemaphore reclaimed{};
    VkFence reclaim_fence{};
    void *texture{};
    uint32_t width{}, height{};
    VkFormat format = VK_FORMAT_UNDEFINED;
    bool converted{};
    bool buffer_id_valid{};
};
struct QueueLock {
    const ambient_ahb_config &c;
    explicit QueueLock(const ambient_ahb_config &config) : c(config) { c.lock_queue(c.opaque); }
    ~QueueLock() { c.unlock_queue(c.opaque); }
};
}

struct ambient_ahb_owner {
    explicit ambient_ahb_owner(const ambient_ahb_config &config) : c(config) {}
    ambient_ahb_config c;
    Dispatch images{};
    TargetDispatch targets{};
    SampleDispatch samples{};
    QueueDispatch sync{};
    Commands commands{};
    VkQueue queue{};
    VkCommandPool command_pool{};
    VkPipelineCache pipeline_cache{};
    Pool pool;
    // Outlives all slots and their copied dispatch tables.
    DeviceMemoryPropertiesCache memory_properties;
    TargetFormatCache target_formats;
    RawP010Capabilities raw_p010_capabilities;
    std::optional<ambient::vulkan::VideoImageBudget> image_budget;
    std::array<Slot, slot_count> slots;
    bool failed{};
    bool retired{};
    bool device_lost{};
    QueueRetirement retirement_fence;
    PFN_vkQueueWaitIdle present_idle{};
    bool present_retired{};

    bool init() {
        auto get = reinterpret_cast<PFN_vkGetDeviceProcAddr>(c.get_proc(c.instance, "vkGetDeviceProcAddr"));
        if (!get) return false;
#define D(group, member, name) group.member = reinterpret_cast<PFN_vk##name>(get(c.device, "vk" #name)); if (!group.member) return false
#define I(group, member, name) group.member = reinterpret_cast<PFN_vk##name>(c.get_proc(c.instance, "vk" #name)); if (!group.member) return false
        D(images, properties, GetAndroidHardwareBufferPropertiesANDROID);
        D(images, create_image, CreateImage); D(images, destroy_image, DestroyImage);
        D(images, allocate_memory, AllocateMemory); D(images, free_memory, FreeMemory);
        D(images, bind_image, BindImageMemory);
        D(images, create_conversion, CreateSamplerYcbcrConversion);
        D(images, destroy_conversion, DestroySamplerYcbcrConversion);
        D(images, create_view, CreateImageView); D(images, destroy_view, DestroyImageView);
        D(images, create_sampler, CreateSampler); D(images, destroy_sampler, DestroySampler);
        I(targets, format_properties, GetPhysicalDeviceFormatProperties);
        I(targets, image_format_properties, GetPhysicalDeviceImageFormatProperties);
        targets.shared_formats = &target_formats;
        images.format_properties = targets.format_properties;
        I(images, image_format_properties, GetPhysicalDeviceImageFormatProperties2);
        images.shared_p010 = &raw_p010_capabilities;
        I(targets, memory_properties, GetPhysicalDeviceMemoryProperties);
        images.memory_properties = targets.memory_properties;
        images.shared_memory = targets.shared_memory = &memory_properties;
        const auto bytes = ambient::vulkan::video_image_budget(memory_properties.get(c.physical, targets.memory_properties));
        if (!bytes) return false;
        image_budget.emplace(bytes);
        images.shared_budget = targets.shared_budget = &*image_budget;
        targets.create_image = images.create_image; targets.destroy_image = images.destroy_image;
        targets.allocate_memory = images.allocate_memory; targets.free_memory = images.free_memory;
        targets.bind_image = images.bind_image; targets.create_view = images.create_view;
        targets.destroy_view = images.destroy_view;
        D(targets, memory_requirements, GetImageMemoryRequirements);
        D(samples, create_layout, CreateDescriptorSetLayout); D(samples, destroy_layout, DestroyDescriptorSetLayout);
        D(samples, create_pipeline_layout, CreatePipelineLayout); D(samples, destroy_pipeline_layout, DestroyPipelineLayout);
        D(samples, create_pool, CreateDescriptorPool); D(samples, destroy_pool, DestroyDescriptorPool);
        D(samples, allocate_sets, AllocateDescriptorSets); D(samples, update_sets, UpdateDescriptorSets);
        D(samples, create_render_pass, CreateRenderPass); D(samples, destroy_render_pass, DestroyRenderPass);
        D(samples, create_framebuffer, CreateFramebuffer); D(samples, destroy_framebuffer, DestroyFramebuffer);
        D(samples, create_shader, CreateShaderModule); D(samples, destroy_shader, DestroyShaderModule);
        D(samples, create_pipeline, CreateGraphicsPipelines); D(samples, destroy_pipeline, DestroyPipeline);
        D(samples, begin_pass, CmdBeginRenderPass); D(samples, end_pass, CmdEndRenderPass);
        D(samples, bind_pipeline, CmdBindPipeline); D(samples, bind_sets, CmdBindDescriptorSets);
        D(samples, push_constants, CmdPushConstants); D(samples, set_viewport, CmdSetViewport);
        D(samples, set_scissor, CmdSetScissor); D(samples, draw, CmdDraw);
        D(sync, create_semaphore, CreateSemaphore); D(sync, destroy_semaphore, DestroySemaphore);
        D(sync, create_fence, CreateFence); D(sync, destroy_fence, DestroyFence);
        D(sync, import_fd, ImportSemaphoreFdKHR);
        // Export is not needed for this conservative same-device path.
        sync.export_fd = reinterpret_cast<PFN_vkGetSemaphoreFdKHR>(get(c.device, "vkGetSemaphoreFdKHR"));
        D(sync, submit, QueueSubmit); D(sync, fence_status, GetFenceStatus);
        present_idle = reinterpret_cast<PFN_vkQueueWaitIdle>(get(c.device, "vkQueueWaitIdle"));
        if (!present_idle) return false;
        D(sync, reset_fences, ResetFences);
        D(commands, get_queue, GetDeviceQueue);
        D(commands, create_pool, CreateCommandPool); D(commands, destroy_pool, DestroyCommandPool);
        D(commands, allocate, AllocateCommandBuffers); D(commands, reset, ResetCommandBuffer);
        D(commands, begin, BeginCommandBuffer); D(commands, end, EndCommandBuffer);
        D(commands, barrier, CmdPipelineBarrier);
        D(commands, create_pipeline_cache, CreatePipelineCache);
        D(commands, destroy_pipeline_cache, DestroyPipelineCache);
#undef I
#undef D
        commands.get_queue(c.device, c.family, 0, &queue);
        if (!queue) return false;
        VkCommandPoolCreateInfo pc{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        pc.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        pc.queueFamilyIndex = c.family;
        if (commands.create_pool(c.device, &pc, nullptr, &command_pool) != VK_SUCCESS) return false;
        VkCommandBufferAllocateInfo alloc{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        alloc.commandPool = command_pool;
        alloc.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        alloc.commandBufferCount = slot_count;
        std::array<VkCommandBuffer, slot_count> buffers{};
        if (commands.allocate(c.device, &alloc, buffers.data()) != VK_SUCCESS) return false;
        // Shared driver compilation cache across all buffers, layouts and slots.
        // Host access is serialized by the display owner thread. Failure is
        // nonfatal: per-buffer pass reuse still works without this cache.
        VkPipelineCacheCreateInfo cache_info{VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO};
        if (commands.create_pipeline_cache(c.device, &cache_info, nullptr, &pipeline_cache) != VK_SUCCESS)
            pipeline_cache = VK_NULL_HANDLE;
        for (size_t i = 0; i < slot_count; ++i) {
            slots[i].cmd = buffers[i];
            init_cache(slots[i]);
        }
        return true;
    }

    void init_cache(Slot &s) {
        s.recording.invalidate();
        s.cache.emplace(c.physical, c.device, images, targets, samples,
                        ShaderCode{c.vert_words, c.vert_bytes},
                        ShaderCode{c.frag_words, c.frag_bytes}, pipeline_cache);
    }

    void clear_reclaim(Slot &s) {
        if (s.reclaim_fence) sync.destroy_fence(c.device, s.reclaim_fence, nullptr);
        if (s.reclaimed) sync.destroy_semaphore(c.device, s.reclaimed, nullptr);
        s.reclaim_fence = VK_NULL_HANDLE;
        s.reclaimed = VK_NULL_HANDLE;
    }
    bool clear_texture(Slot &s) {
        if (s.texture && !c.destroy_texture(c.opaque, s.texture)) return false;
        s.recording.invalidate();
        s.texture = nullptr;
        return true;
    }
    // First pressure tier: retire only other idle imports and their passes.
    // Output images and held libplacebo wrappers are independent of these
    // decoder imports; active slots and the selected picture remain intact.
    bool trim_retired_imports(size_t selected) {
        return pool.trim_other_retired(selected, [&](size_t i) {
            auto &s = slots[i];
            s.recording.invalidate();
            return s.cache->evict_import_retired();
        });
    }

    // Call only with all other slots Free and the selected slot Recording,
    // before recording any new work. Destroy libplacebo wrappers first.
    // A failed wrapper retirement leaves the entire slot intact.
    bool evict_for_memory_pressure(size_t selected) {
        for (size_t i = 0; i < slot_count; ++i)
            if (i != selected && pool.state(i) != State::Free) return false;
        if (pool.state(selected) != State::Recording) return false;
        bool selected_cleared = false;
        for (size_t i = 0; i < slot_count; ++i) {
            auto &s = slots[i];
            if (!clear_texture(s)) continue;
            s.cache.reset();
            init_cache(s);
            s.width = s.height = 0;
            s.format = VK_FORMAT_UNDEFINED;
            if (i == selected) selected_cleared = true;
        }
        return selected_cleared;
    }

    void quarantine(Slot &s) {
        pool.quarantine(s.ticket);
        failed = true;
    }
    void cancel(Slot &s) {
        s.submission.reset();
        s.lease.reset();
        pool.cancel(s.ticket);
        s.ticket = {};
    }

    VkResult cancel_before_submit(Slot &s, VkResult result) {
        // No queue work was submitted, so the original producer fence can
        // be returned. Device loss is terminal even before submission.
        cancel(s);
        if (result == VK_ERROR_DEVICE_LOST) failed = device_lost = true;
        return result;
    }

    void poll() {
        if (failed || retired) return;
        for (auto &s : slots) {
            if (!s.ticket || pool.state(s.ticket.index) == State::Quarantined) continue;
            if (s.submission && !s.converted) {
                VkResult status = s.submission->poll();
                if (status == VK_NOT_READY) continue;
                if (status != VK_SUCCESS || !pool.converted(s.ticket)) {
                    // The owner is now terminally failed. Retain every
                    // other outstanding lease for drain instead of making
                    // further driver calls on a possibly lost device.
                    if (status == VK_ERROR_DEVICE_LOST) device_lost = true;
                    quarantine(s);
                    return;
                }
                s.converted = true;
                s.lease.reset();
            }
            if (pool.state(s.ticket.index) != State::Reclaiming) continue;
            VkResult status = sync.fence_status(c.device, s.reclaim_fence);
            if (status == VK_NOT_READY) continue;
            if (status != VK_SUCCESS || !s.converted ||
                !s.submission->retire_after_consumer(true) || !pool.reclaimed(s.ticket)) {
                if (status == VK_ERROR_DEVICE_LOST) device_lost = true;
                quarantine(s);
                return;
            }
            // Keep both pairs of semaphores/fences for the next frame.
            // Reclaim's wait is proven complete by its fence.
            s.ticket = {};
        }
    }

    VkResult prepare(const ambient_ahb_input &in, ambient_ahb_output &out) {
        out = {};
        // Own the picture before any error path, including backpressure.
        if (failed || retired) {
            in.release_picture(in.picture, in.acquire_fd_borrowed ? -1 : in.acquire_fd);
            return VK_ERROR_DEVICE_LOST;
        }
        if (!in.picture || !in.buffer || in.acquire_fd < -1 ||
            !in.width || !in.height) {
            in.release_picture(in.picture, in.acquire_fd_borrowed ? -1 : in.acquire_fd);
            return VK_ERROR_INITIALIZATION_FAILED;
        }
        poll();
        if (failed) {
            in.release_picture(in.picture, in.acquire_fd_borrowed ? -1 : in.acquire_fd);
            return VK_ERROR_DEVICE_LOST;
        }
        const VkFormat format = in.raw_yuv ? VK_FORMAT_R16G16B16A16_UNORM :
            in.high_precision ? VK_FORMAT_R16G16B16A16_SFLOAT : VK_FORMAT_R8G8B8A8_UNORM;
        // VLC redisplays pictures during pause/subtitle updates. A different
        // AHB wrapper can refer to the same allocation. Do not acquire the
        // same foreign image in another slot until its prior GPU use retires.
        for (size_t i = 0; i < slot_count; ++i) {
            // Without Android's stable ID, different wrappers might alias
            // the same allocation. On API 29/30, or when ID lookup fails,
            // serialize conversion rather than relying on pointer identity.
            if (pool.state(i) != State::Free && (!in.buffer_id_valid ||
                !slots[i].buffer_id_valid || slots[i].cache->may_alias(
                in.buffer, in.buffer_id, in.buffer_id_valid))) {
                in.release_picture(in.picture, in.acquire_fd_borrowed ? -1 : in.acquire_fd);
                return VK_NOT_READY;
            }
        }
        // A held target with incompatible geometry cannot be destroyed while
        // another slot is active. Select an actually usable slot instead of
        // reserving the round-robin slot and immediately returning NOT_READY.
        const bool all_free = pool.drained();
        const size_t preferred = pool.select_free([&](size_t i) {
            const Slot &candidate = slots[i];
            const bool compatible_target = candidate.texture &&
                candidate.width == in.width && candidate.height == in.height &&
                candidate.format == format;
            if (candidate.texture && !compatible_target && !all_free) return -1;
            if (candidate.cache->matches(in.buffer, in.width, in.height, format,
                c.descriptor_count, in.buffer_id, in.buffer_id_valid, in.raw_yuv)) return 0;
            if (candidate.cache->same_buffer(in.buffer, in.buffer_id, in.buffer_id_valid)) return 1;
            if (compatible_target) return 2;
            if (!candidate.texture) return 3;
            return 4;
        });
        if (preferred == slot_count) {
            in.release_picture(in.picture, in.acquire_fd_borrowed ? -1 : in.acquire_fd);
            return VK_NOT_READY;
        }
        auto ticket = pool.acquire(pool.epoch(), preferred);
        if (!ticket) {
            in.release_picture(in.picture, in.acquire_fd_borrowed ? -1 : in.acquire_fd);
            return VK_NOT_READY;
        }
        Slot &s = slots[ticket.index];
        s.ticket = ticket;
        s.converted = false;
        s.buffer_id_valid = in.buffer_id_valid;
        s.lease.emplace(in.picture, in.acquire_fd, in.release_picture, false, in.acquire_fd_borrowed);
        if (s.texture && (s.width != in.width || s.height != in.height || s.format != format)) {
            // The held wrapper may still own image views; destroy it before
            // changing the target. GPU work for this slot is already retired.
            // Do not wait on libplacebo from the frame path while other slots
            // have outstanding work. The next frame can retry the resize.
            for (size_t i = 0; i < slot_count; ++i) {
                if (i != ticket.index && pool.state(i) != State::Free) {
                    cancel(s);
                    return VK_NOT_READY;
                }
            }
            if (!clear_texture(s)) {
                cancel(s);
                return VK_NOT_READY;
            }
        }
        // A resize or format change can move an allocation to another slot.
        // Do not retain duplicate retired imports of that allocation, or
        // potentially aliased imports when Android cannot supply a stable ID.
        // Only fully retired slots are touched; keep their reusable targets.
        for (size_t i = 0; i < slot_count; ++i) {
            if (i != ticket.index && pool.state(i) == State::Free &&
                slots[i].cache->may_alias(in.buffer, in.buffer_id, in.buffer_id_valid)) {
                slots[i].recording.invalidate();
                slots[i].cache->evict_import_retired();
            }
        }
        // Cache matches implies prepare_retired cannot change any VkImage,
        // descriptor set, pipeline or framebuffer referenced by the command.
        // On every other path invalidate before the first possible mutation.
        bool exact_cache_hit = s.cache->matches(in.buffer, in.width, in.height, format,
            c.descriptor_count, in.buffer_id, in.buffer_id_valid, in.raw_yuv);
        if (!exact_cache_hit) s.recording.invalidate();
        VkResult result = s.cache->prepare_retired(in.buffer, in.width, in.height, format, c.descriptor_count,
                                                    in.buffer_id, in.buffer_id_valid, in.raw_yuv);
        // On actual memory pressure, first discard only retired peer imports
        // while preserving their output textures. Retry only after releasing
        // resources; if still OOM, keep the previous all-free full-eviction
        // fallback. No waiting, active eviction or retry on device loss.
        if (result == VK_ERROR_OUT_OF_DEVICE_MEMORY || result == VK_ERROR_OUT_OF_HOST_MEMORY) {
            if (trim_retired_imports(ticket.index)) {
                exact_cache_hit = false;
                result = s.cache->prepare_retired(in.buffer, in.width, in.height, format, c.descriptor_count,
                                                   in.buffer_id, in.buffer_id_valid, in.raw_yuv);
            }
            if ((result == VK_ERROR_OUT_OF_DEVICE_MEMORY || result == VK_ERROR_OUT_OF_HOST_MEMORY) &&
                evict_for_memory_pressure(ticket.index)) {
                exact_cache_hit = false;
                result = s.cache->prepare_retired(in.buffer, in.width, in.height, format, c.descriptor_count,
                                                   in.buffer_id, in.buffer_id_valid, in.raw_yuv);
            }
        }
        if (result != VK_SUCCESS) return cancel_before_submit(s, result);
        if (in.raw_yuv ? !s.cache->imported()->raw_yuv() :
            !s.cache->imported()->color_matches(in.model, in.range, in.high_precision)) {
            cancel(s);
            return VK_ERROR_FORMAT_NOT_SUPPORTED;
        }
        if (!s.texture) {
            s.texture = c.wrap(c.opaque, s.cache->target().image(), format,
                               in.width, in.height, RgbTarget::usage);
            if (!s.texture) { cancel(s); return VK_ERROR_FORMAT_NOT_SUPPORTED; }
            s.width = in.width; s.height = in.height; s.format = format;
        }
        // All previous conversion and consumer work has retired before this
        // slot is acquired. Reuse an executable recording only for an exact
        // cache/crop match. Fresh decoder fences still gate every submission.
        if (!exact_cache_hit || !s.recording.matches(in.crop)) {
            s.recording.invalidate();
            if ((result = commands.reset(s.cmd, 0)) != VK_SUCCESS) return cancel_before_submit(s, result);
            VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
            // Preserve the driver's one-time recording hint for new resources.
            // A repeat hit warrants a reusable (not simultaneous-use) recording.
            begin.flags = exact_cache_hit ? 0 : VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
            if ((result = commands.begin(s.cmd, &begin)) != VK_SUCCESS) return cancel_before_submit(s, result);
            auto image = s.cache->imported()->image();
            if (!record_foreign_acquire(commands.barrier, s.cmd, image, c.family) ||
                !s.cache->pass()->record(s.cmd, in.crop) ||
                !record_foreign_release(commands.barrier, s.cmd, image, c.family)) {
                cancel(s); return VK_ERROR_INITIALIZATION_FAILED;
            }
            if ((result = commands.end(s.cmd)) != VK_SUCCESS) return cancel_before_submit(s, result);
            s.recording.publish(exact_cache_hit, in.crop);
        }
        if (!s.submission) s.submission.emplace(c.device, sync, true);
        {
            QueueLock lock(c);
            result = s.submission->submit(queue, s.cmd, *s.lease);
        }
        if (result != VK_SUCCESS) {
            if (s.submission->uncertain()) {
                if (result == VK_ERROR_DEVICE_LOST) device_lost = true;
                pool.submitted(ticket);
                quarantine(s);
            } else return cancel_before_submit(s, result);
            return result;
        }
        if (!pool.submitted(ticket) || !pool.begin_render_waiting_conversion(ticket)) {
            quarantine(s); return VK_ERROR_INITIALIZATION_FAILED;
        }
        VkSemaphore ready = s.submission->handoff_ready_semaphore();
        if (!ready) { quarantine(s); return VK_ERROR_INITIALIZATION_FAILED; }
        c.release(c.opaque, s.texture, ready);
        out = {s.texture, ticket.index, ticket.generation, in.raw_yuv, false, false};
        return VK_SUCCESS;
    }

    bool finish(ambient_ahb_output out) {
        if (out.index >= slot_count || !out.texture) return false;
        Slot &s = slots[out.index];
        if (!s.ticket || s.ticket.generation != out.generation ||
            s.texture != out.texture || pool.state(out.index) != State::Rendering) return false;
        VkSemaphoreCreateInfo si{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        VkResult reclaim_result = VK_SUCCESS;
        if (!s.reclaimed)
            reclaim_result = sync.create_semaphore(c.device, &si, nullptr, &s.reclaimed);
        if (reclaim_result == VK_SUCCESS) {
            if (!s.reclaim_fence)
                reclaim_result = sync.create_fence(c.device, &fi, nullptr, &s.reclaim_fence);
            else
                reclaim_result = sync.reset_fences(c.device, 1, &s.reclaim_fence);
        }
        if (reclaim_result != VK_SUCCESS ||
            !c.hold_and_flush(c.opaque, s.texture, s.reclaimed)) {
            if (reclaim_result == VK_ERROR_DEVICE_LOST) device_lost = true;
            quarantine(s); return false;
        }
        // hold_and_flush submits the signal before this wait, including when
        // libplacebo selected another queue in the same graphics family.
        VkPipelineStageFlags stage = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
        VkSubmitInfo info{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        info.waitSemaphoreCount = 1;
        info.pWaitSemaphores = &s.reclaimed;
        info.pWaitDstStageMask = &stage;
        VkResult result;
        {
            QueueLock lock(c);
            result = sync.submit(queue, 1, &info, s.reclaim_fence);
        }
        if (result != VK_SUCCESS || !pool.begin_reclaim(s.ticket)) {
            if (result == VK_ERROR_DEVICE_LOST) device_lost = true;
            quarantine(s); return false;
        }
        return true;
    }

    // A terminal fence covers raw conversion/reclaim work on queue zero.
    // The caller subsequently retires presentation and every other queue
    // in the same graphics family before destroying any GPU resources.
    bool retire() {
        if (retired) return true;
        if (device_lost || !queue) { retired = true; return true; }
        VkResult result;
        {
            QueueLock lock(c);
            result = retirement_fence.begin(c.device, queue, sync);
        }
        if (result == VK_NOT_READY) {
            const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(2);
            result = retirement_fence.wait(c.device, sync,
                [&] { return std::chrono::steady_clock::now() < deadline; },
                [] { std::this_thread::sleep_for(std::chrono::milliseconds(2)); });
        }
        if (result == VK_SUCCESS) { retired = true; return true; }
        if (result == VK_ERROR_DEVICE_LOST) { device_lost = retired = true; return true; }
        // Keep the fence, owner, decoder leases and device alive on timeout.
        failed = true;
        return false;
    }

    bool retire_present() {
        if (present_retired) return true;
        if (!retired || !queue || !present_idle) return false;
        const auto result = PresentRetirement::wait(queue, present_idle, c.opaque,
            c.lock_queue, c.unlock_queue, std::chrono::seconds(2));
        if (result == VK_ERROR_DEVICE_LOST) device_lost = true;
        present_retired = result == VK_SUCCESS || result == VK_ERROR_DEVICE_LOST;
        return present_retired;
    }

    bool drain() {
        if (!retire()) return false;
        for (auto &s : slots) {
            // Destroy the wrapper and its deferred dependencies before the
            // conversion semaphore it may still reference on a failed hold.
            if (!clear_texture(s)) return false;
            if (s.submission && !(device_lost ? s.submission->drain_after_device_lost() :
                                                s.submission->drain_after_idle(true))) return false;
            clear_reclaim(s);
            s.submission.reset();
            s.lease.reset();
            s.cache.reset();
        }
        return retirement_fence.release(c.device, sync, device_lost);
    }
    ~ambient_ahb_owner() {
        if (pipeline_cache) commands.destroy_pipeline_cache(c.device, pipeline_cache, nullptr);
        if (command_pool) commands.destroy_pool(c.device, command_pool, nullptr);
    }
};

extern "C" ambient_ahb_owner *ambient_ahb_open(const ambient_ahb_config *c) {
    if (!c || !c->instance || !c->physical || !c->device || !c->get_proc ||
        !c->lock_queue || !c->unlock_queue || !c->wrap || !c->release ||
        !c->hold_and_flush || !c->destroy_texture || !c->descriptor_count ||
        !ShaderCode{c->vert_words, c->vert_bytes}.valid() ||
        !ShaderCode{c->frag_words, c->frag_bytes}.valid()) return nullptr;
    auto *owner = new (std::nothrow) ambient_ahb_owner(*c);
    if (!owner) return nullptr;
    if (!owner->init()) { delete owner; return nullptr; }
    return owner;
}
extern "C" VkResult ambient_ahb_prepare(ambient_ahb_owner *owner, const ambient_ahb_input *in,
                                         ambient_ahb_output *out) {
    if (out) *out = {};
    if (!in || !in->release_picture) return VK_ERROR_INITIALIZATION_FAILED;
    if (!owner || !out) {
        in->release_picture(in->picture, in->acquire_fd_borrowed ? -1 : in->acquire_fd);
        return VK_ERROR_INITIALIZATION_FAILED;
    }
    return owner->prepare(*in, *out);
}
extern "C" bool ambient_ahb_finish(ambient_ahb_owner *owner, ambient_ahb_output out) {
    return owner && owner->finish(out);
}
extern "C" void ambient_ahb_poll(ambient_ahb_owner *owner) {
    if (owner) owner->poll();
}
extern "C" bool ambient_ahb_retire(ambient_ahb_owner *owner) {
    return !owner || owner->retire();
}
extern "C" bool ambient_ahb_retire_present(ambient_ahb_owner *owner) {
    return owner && owner->retire_present();
}
extern "C" bool ambient_ahb_run_terminal(void *opaque, ambient_ahb_terminal_operation operation) {
    return TerminalRetirement::wait(opaque, operation, std::chrono::seconds(8));
}
extern "C" bool ambient_ahb_close(ambient_ahb_owner *owner) {
    if (!owner) return true;
    if (!owner->drain()) return false;
    delete owner;
    return true;
}
