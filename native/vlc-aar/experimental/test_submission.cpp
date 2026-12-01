#include "submission.h"
#include <cassert>
#include <unistd.h>
#include <type_traits>

using namespace ambient::vlc_ahb;
namespace {
template<class T> T handle(uintptr_t value) {
    if constexpr (std::is_pointer_v<T>) return reinterpret_cast<T>(value);
    else return static_cast<T>(value);
}
int sem_created, sem_destroyed, fence_destroyed, released, fence_resets;
bool completed;
bool check_queue_lock, queue_locked;
int queue_locks;
VkResult submit_result = VK_SUCCESS, import_result = VK_SUCCESS;
bool fail_create_sem, fail_create_fence;
VkResult reset_result = VK_SUCCESS;
int queue_submissions, fd_imports;
bool expect_wait;
int last_released_fd = -2;
VKAPI_ATTR VkResult VKAPI_CALL create_sem(VkDevice, const VkSemaphoreCreateInfo *,
    const VkAllocationCallbacks *, VkSemaphore *out) {
    assert(!check_queue_lock || !queue_locked);
    if (fail_create_sem) return VK_ERROR_OUT_OF_HOST_MEMORY;
    *out = handle<VkSemaphore>(++sem_created + 10);
    return VK_SUCCESS;
}
VKAPI_ATTR void VKAPI_CALL destroy_sem(VkDevice, VkSemaphore, const VkAllocationCallbacks *) {
    assert(!check_queue_lock || !queue_locked);
    ++sem_destroyed;
}
VKAPI_ATTR VkResult VKAPI_CALL create_fence(VkDevice, const VkFenceCreateInfo *,
    const VkAllocationCallbacks *, VkFence *out) {
    assert(!check_queue_lock || !queue_locked);
    if (fail_create_fence) return VK_ERROR_OUT_OF_DEVICE_MEMORY;
    *out = handle<VkFence>(1);
    return VK_SUCCESS;
}
VKAPI_ATTR void VKAPI_CALL destroy_fence(VkDevice, VkFence, const VkAllocationCallbacks *) {
    assert(!check_queue_lock || !queue_locked);
    ++fence_destroyed;
}
VKAPI_ATTR VkResult VKAPI_CALL import_fd(VkDevice, const VkImportSemaphoreFdInfoKHR *info) {
    assert(!check_queue_lock || !queue_locked);
    // A real producer fence must be imported; ready frames must not import -1.
    assert(expect_wait && info->fd >= 0 && info->semaphore);
    ++fd_imports;
    // Vulkan consumes an imported sync fd only on successful import.
    if (import_result == VK_SUCCESS) close(info->fd);
    return import_result;
}
VKAPI_ATTR VkResult VKAPI_CALL export_fd(VkDevice, const VkSemaphoreGetFdInfoKHR *, int *fd) {
    *fd = -1;
    return VK_SUCCESS;
}
VKAPI_ATTR VkResult VKAPI_CALL queue_submit(VkQueue, uint32_t count, const VkSubmitInfo *info, VkFence) {
    assert(!check_queue_lock || queue_locked);
    assert(count == 1 && info->signalSemaphoreCount == 1 && info->commandBufferCount == 1);
    assert(info->waitSemaphoreCount == (expect_wait ? 1u : 0u));
    if (expect_wait) {
        assert(info->pWaitSemaphores && *info->pWaitSemaphores && info->pWaitDstStageMask);
        assert(*info->pWaitDstStageMask == VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
    } else {
        assert(!info->pWaitSemaphores && !info->pWaitDstStageMask);
    }
    ++queue_submissions;
    return submit_result;
}
VKAPI_ATTR VkResult VKAPI_CALL fence_status(VkDevice, VkFence) {
    return completed ? VK_SUCCESS : VK_NOT_READY;
}
VKAPI_ATTR VkResult VKAPI_CALL reset_fences(VkDevice, uint32_t count, const VkFence *) {
    assert(!check_queue_lock || !queue_locked);
    assert(count == 1); ++fence_resets; completed = false; return reset_result;
}
void release(void *, int fd) {
    last_released_fd = fd;
    if (fd >= 0) close(fd);
    ++released;
}
const QueueDispatch dispatch{create_sem, destroy_sem, create_fence, destroy_fence,
                             import_fd, export_fd, queue_submit, fence_status, reset_fences};
}
int main() {
    int picture = 1;
    const auto device = handle<VkDevice>(1);
    const auto queue = handle<VkQueue>(1);
    const auto cmd = handle<VkCommandBuffer>(1);
    {
        FrameLease lease(&picture, -1, release, false);
        Submission submit(device, dispatch);
        assert(submit.submit(queue, cmd, lease) == VK_SUCCESS);
        assert(submit.handoff_ready_semaphore());
        assert(!submit.handoff_ready_semaphore());
        assert(submit.return_decoder_image() == VK_ERROR_INITIALIZATION_FAILED);
        assert(submit.poll() == VK_NOT_READY);
        assert(released == 0 && sem_destroyed == 0);
        completed = true;
        assert(submit.poll() == VK_SUCCESS);
        assert(released == 1 && sem_destroyed == 0 && fence_destroyed == 0);
        assert(!submit.can_retire() && !submit.retire_after_consumer(false));
        assert(submit.retire_after_consumer(true));
        assert(submit.can_retire() && sem_destroyed == 1 && fence_destroyed == 1);
    }
    {
        FrameLease lease(&picture, -1, release, false);
        Submission submit(device, dispatch);
        submit_result = VK_ERROR_DEVICE_LOST;
        assert(submit.submit(queue, cmd, lease) == VK_ERROR_DEVICE_LOST);
        assert(submit.uncertain() && !submit.handoff_ready_semaphore());
        assert(!submit.drain_after_idle(false) && released == 1);
        // Model the distinct terminal device-lost teardown, not success.
        assert(submit.drain_after_device_lost());
        assert(submit.can_retire() && released == 2 && sem_destroyed == 2 && fence_destroyed == 2);
    }
    {
        FrameLease lease(&picture, -1, release, false);
        Submission submit(device, dispatch);
        submit_result = VK_SUCCESS;
        assert(submit.submit(queue, cmd, lease) == VK_SUCCESS);
        assert(submit.handoff_ready_semaphore());
        assert(submit.drain_after_device_lost());
        assert(submit.can_retire() && released == 3 && sem_destroyed == 3 && fence_destroyed == 3);
    }
    {
        submit_result = VK_SUCCESS;
        completed = false;
        const int before = sem_created, destroyed = sem_destroyed, fences = fence_destroyed;
        Submission submit(device, dispatch, true);
        VkSemaphore previous = VK_NULL_HANDLE;
        const int imports_before = fd_imports;
        for (int i = 0; i < 10; ++i) {
            expect_wait = (i % 2) != 0;
            int fds[2] = {-1, -1};
            if (expect_wait) {
                assert(pipe(fds) == 0);
                close(fds[1]);
            }
            FrameLease lease(&picture, fds[0], release, false);
            assert(submit.submit(queue, cmd, lease) == VK_SUCCESS);
            auto ready = submit.handoff_ready_semaphore();
            assert(ready && (!previous || previous == ready));
            previous = ready;
            assert(submit.return_decoder_image() == VK_ERROR_INITIALIZATION_FAILED);
            assert(submit.poll() == VK_NOT_READY);
            completed = true;
            assert(submit.poll() == VK_SUCCESS);
            assert(!submit.retire_after_consumer(false));
            assert(submit.retire_after_consumer(true));
            assert(sem_created == before + (i == 0 ? 1 : 2) && sem_destroyed == destroyed);
            assert(fence_destroyed == fences);
        }
        assert(fence_resets == 9 && fd_imports == imports_before + 5);
        expect_wait = false;
        assert(submit.drain_after_idle(true));
        assert(sem_destroyed == destroyed + 2 && fence_destroyed == fences + 1);
    }
    {
        int fds[2];
        assert(pipe(fds) == 0);
        const int before = released;
        FrameLease lease(&picture, fds[0], release, false);
        Submission submit(device, dispatch);
        submit_result = VK_ERROR_OUT_OF_HOST_MEMORY;
        expect_wait = true;
        assert(submit.submit(queue, cmd, lease) == VK_ERROR_OUT_OF_HOST_MEMORY);
        assert(submit.uncertain());
        assert(!submit.drain_after_idle(false));
        assert(released == before);
        assert(submit.drain_after_idle(true));
        assert(submit.can_retire() && released == before + 1);
        // No producer wait was proven by a failed submit. The original
        // unsignaled fence must be returned, never replaced by -1.
        assert(last_released_fd == fds[0]);
        close(fds[1]);
    }
    {
        // Failed import must not submit work or consume the producer fence.
        int fds[2];
        assert(pipe(fds) == 0);
        const int before = released, submits = queue_submissions;
        const int sems = sem_destroyed, fences = fence_destroyed;
        submit_result = VK_SUCCESS;
        import_result = VK_ERROR_DEVICE_LOST;
        {
            FrameLease lease(&picture, fds[0], release, false);
            Submission submit(device, dispatch, true);
            assert(submit.submit(queue, cmd, lease) == VK_ERROR_DEVICE_LOST);
            assert(!submit.uncertain() && submit.can_retire());
            assert(queue_submissions == submits && released == before);
            assert(sem_destroyed == sems + 2 && fence_destroyed == fences + 1);
        }
        assert(released == before + 1 && last_released_fd == fds[0]);
        close(fds[1]);
        import_result = VK_SUCCESS;
        expect_wait = false;
    }
    {
        // A signaled acquire never calls the importer, even when that
        // dispatch would fail. Still require real conversion completion.
        completed = false;
        import_result = VK_ERROR_DEVICE_LOST;
        const int imports_before = fd_imports, returned = released;
        FrameLease lease(&picture, -1, release, false);
        Submission submit(device, dispatch, true);
        assert(submit.submit(queue, cmd, lease) == VK_SUCCESS);
        assert(fd_imports == imports_before && released == returned);
        assert(submit.handoff_ready_semaphore() && submit.poll() == VK_NOT_READY);
        completed = true;
        assert(submit.poll() == VK_SUCCESS && released == returned + 1);
        assert(submit.retire_after_consumer(true));
        import_result = VK_SUCCESS;
    }
    {
        // A retired ready-only slot has no producer semaphore. A failed
        // lazy allocation must preserve the original producer FD and allow
        // the next frame to rebuild the complete synchronization state.
        const int before = sem_created, destroyed = sem_destroyed;
        const int imports_before = fd_imports;
        Submission submit(device, dispatch, true);
        completed = false;
        {
            FrameLease ready(&picture, -1, release, false);
            assert(submit.submit(queue, cmd, ready) == VK_SUCCESS);
            assert(submit.handoff_ready_semaphore());
            completed = true;
            assert(submit.poll() == VK_SUCCESS && submit.retire_after_consumer(true));
        }
        assert(sem_created == before + 1);
        int fds[2];
        assert(pipe(fds) == 0);
        const int returned = released, submits = queue_submissions;
        {
            FrameLease fenced(&picture, fds[0], release, false);
            expect_wait = true;
            fail_create_sem = true;
            assert(submit.submit(queue, cmd, fenced) == VK_ERROR_OUT_OF_HOST_MEMORY);
            assert(!submit.uncertain() && submit.can_retire());
            assert(queue_submissions == submits && fd_imports == imports_before);
            assert(released == returned && sem_destroyed == destroyed + 1);
            fail_create_sem = false;
        }
        assert(released == returned + 1 && last_released_fd == fds[0]);
        close(fds[1]);
        expect_wait = false;
        {
            FrameLease ready(&picture, -1, release, false);
            assert(submit.submit(queue, cmd, ready) == VK_SUCCESS);
            assert(submit.handoff_ready_semaphore());
            completed = true;
            assert(submit.poll() == VK_SUCCESS && submit.retire_after_consumer(true));
        }
        assert(sem_created == before + 2 && fd_imports == imports_before);
        assert(submit.drain_after_idle(true));
        assert(sem_destroyed == destroyed + 2);
    }
    {
        // Preflight must not publish a partial consumer-return pair.
        VkSemaphore semaphore = VK_NULL_HANDLE;
        VkFence fence = VK_NULL_HANDLE;
        const int before_submit = queue_submissions;
        const int sems = sem_created, destroyed = sem_destroyed;
        const int fences = fence_destroyed, resets = fence_resets;
        fail_create_sem = true;
        assert(prepare_consumer_reclaim(device, dispatch, semaphore, fence) == VK_ERROR_OUT_OF_HOST_MEMORY);
        assert(!semaphore && !fence && sem_created == sems && sem_destroyed == destroyed);
        fail_create_sem = false;
        fail_create_fence = true;
        assert(prepare_consumer_reclaim(device, dispatch, semaphore, fence) == VK_ERROR_OUT_OF_DEVICE_MEMORY);
        assert(!semaphore && !fence && sem_created == sems + 1 && sem_destroyed == destroyed + 1);
        assert(fence_destroyed == fences);
        fail_create_fence = false;
        assert(prepare_consumer_reclaim(device, dispatch, semaphore, fence) == VK_SUCCESS);
        const auto previous_semaphore = semaphore;
        const auto previous_fence = fence;
        // A pre-submit cancellation leaves an unused pair; the next
        // admission may reset its nonpending fence and reuse both handles.
        assert(prepare_consumer_reclaim(device, dispatch, semaphore, fence) == VK_SUCCESS);
        assert(semaphore == previous_semaphore && fence == previous_fence && fence_resets == resets + 1);
        reset_result = VK_ERROR_DEVICE_LOST;
        assert(prepare_consumer_reclaim(device, dispatch, semaphore, fence) == VK_ERROR_DEVICE_LOST);
        assert(!semaphore && !fence && sem_destroyed == destroyed + 2 && fence_destroyed == fences + 1);
        reset_result = VK_SUCCESS;
        assert(prepare_consumer_reclaim(device, dispatch, semaphore, fence) == VK_SUCCESS);
        clear_consumer_reclaim(device, dispatch, semaphore, fence);
        clear_consumer_reclaim(device, dispatch, semaphore, fence);
        assert(!semaphore && !fence && sem_created == sems + 3 && sem_destroyed == destroyed + 3);
        assert(fence_destroyed == fences + 2 && queue_submissions == before_submit);
    }
    {
        // The shared renderer queue lock protects only the submit, never
        // slot-local allocations, fence resets or FD imports. A failed
        // pre-submit operation must not acquire it at all.
        check_queue_lock = true;
        Submission submit(device, dispatch, true);
        auto with_lock = [&](auto operation) {
            assert(!queue_locked);
            queue_locked = true;
            ++queue_locks;
            auto result = operation();
            queue_locked = false;
            return result;
        };
        const int before = queue_submissions;
        {
            FrameLease ready(&picture, -1, release, false);
            expect_wait = false;
            fail_create_sem = true;
            assert(submit.submit_with_queue_lock(queue, cmd, ready, with_lock) == VK_ERROR_OUT_OF_HOST_MEMORY);
            assert(queue_locks == 0 && queue_submissions == before && !queue_locked);
            fail_create_sem = false;
            assert(submit.submit_with_queue_lock(queue, cmd, ready, with_lock) == VK_SUCCESS);
            assert(queue_locks == 1 && queue_submissions == before + 1 && !queue_locked);
            assert(submit.handoff_ready_semaphore());
            completed = true;
            assert(submit.poll() == VK_SUCCESS && submit.retire_after_consumer(true));
        }
        int fds[2];
        assert(pipe(fds) == 0);
        {
            FrameLease fenced(&picture, fds[0], release, false);
            expect_wait = true;
            import_result = VK_ERROR_OUT_OF_HOST_MEMORY;
            assert(submit.submit_with_queue_lock(queue, cmd, fenced, with_lock) == VK_ERROR_OUT_OF_HOST_MEMORY);
            assert(queue_locks == 1 && queue_submissions == before + 1 && !queue_locked);
            import_result = VK_SUCCESS;
            assert(submit.submit_with_queue_lock(queue, cmd, fenced, with_lock) == VK_SUCCESS);
            assert(queue_locks == 2 && queue_submissions == before + 2 && !queue_locked);
            assert(submit.handoff_ready_semaphore());
            completed = true;
            assert(submit.poll() == VK_SUCCESS && submit.retire_after_consumer(true));
        }
        close(fds[1]);
        assert(submit.drain_after_idle(true));
        expect_wait = false;
        check_queue_lock = false;
    }
}
