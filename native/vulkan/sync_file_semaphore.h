// SPDX-License-Identifier: CC0-1.0
#pragma once
#include <vulkan/vulkan.h>

namespace ambient::vulkan {

// Binary semaphore only. A successful temporary SYNC_FD import transfers
// ownership to Vulkan. Failure leaves ownership with the caller. -1 is the
// signaled payload, not a missing/error sentinel. No queue work is implied.
inline VkResult import_sync_file(VkDevice device, PFN_vkImportSemaphoreFdKHR import_fd,
                                 VkSemaphore semaphore, int fd) noexcept {
    if (!device || !import_fd || !semaphore || fd < -1)
        return VK_ERROR_INITIALIZATION_FAILED;
    VkImportSemaphoreFdInfoKHR info{};
    info.sType = VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR;
    info.semaphore = semaphore;
    info.flags = VK_SEMAPHORE_IMPORT_TEMPORARY_BIT;
    info.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
    info.fd = fd;
    return import_fd(device, &info);
}

// Caller has submitted a signal on an exportable binary semaphore. Export
// consumes that payload, but does not establish GPU/consumer retirement.
// Publish the descriptor (including -1) only on success; preserve the caller's
// distinct unavailable sentinel on failure. Never close caller-owned FDs.
inline VkResult export_sync_file(VkDevice device, PFN_vkGetSemaphoreFdKHR export_fd,
                                 VkSemaphore semaphore, int &out) noexcept {
    if (!device || !export_fd || !semaphore)
        return VK_ERROR_INITIALIZATION_FAILED;
    VkSemaphoreGetFdInfoKHR info{};
    info.sType = VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR;
    info.semaphore = semaphore;
    info.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
    int fd = -1;
    const VkResult result = export_fd(device, &info, &fd);
    if (result == VK_SUCCESS) out = fd;
    return result;
}

} // namespace ambient::vulkan
