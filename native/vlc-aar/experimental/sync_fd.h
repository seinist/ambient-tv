#pragma once
#include "unique_fd.h"
#if __has_include("sync_file_semaphore.h")
#include "sync_file_semaphore.h"
#else
#include "../../vulkan/sync_file_semaphore.h"
#endif

namespace ambient::vlc_ahb {

// Caller must supply a fresh binary semaphore, not a timeline semaphore.
// Successful import consumes the descriptor; failure leaves it with the caller.
inline VkResult import_acquire_fd(VkDevice device, PFN_vkImportSemaphoreFdKHR import_fd,
                                  VkSemaphore semaphore, UniqueFd &fd) {
    VkResult result = ambient::vulkan::import_sync_file(device, import_fd, semaphore, fd.get());
    if (result == VK_SUCCESS) fd.release();
    return result;
}

// Signal a separate exportable binary semaphore in the final submission that releases
// foreign ownership. Call this only after the signal operation has been submitted.
// Success transfers the exported fd to the caller; -1 is a valid signaled result.
inline VkResult export_release_fd(VkDevice device, PFN_vkGetSemaphoreFdKHR export_fd,
                                  VkSemaphore semaphore, UniqueFd &out) {
    if (out.get() != -1) return VK_ERROR_INITIALIZATION_FAILED;
    int fd = -1;
    VkResult result = ambient::vulkan::export_sync_file(device, export_fd, semaphore, fd);
    if (result == VK_SUCCESS) out.reset(fd);
    return result;
}
} // namespace ambient::vlc_ahb
