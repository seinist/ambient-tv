#include "sync_file_semaphore.h"
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <initializer_list>
#include <fcntl.h>
#include <unistd.h>

using namespace ambient::vulkan;
static const auto device = reinterpret_cast<VkDevice>(uintptr_t{1});
static const auto semaphore = reinterpret_cast<VkSemaphore>(uintptr_t{2});
static VkResult status;
static int expected_fd, export_value;
static unsigned imports, exports;
static VKAPI_ATTR VkResult VKAPI_CALL import_fd(VkDevice d, const VkImportSemaphoreFdInfoKHR *i) {
    ++imports;
    assert(d == device && i && i->semaphore == semaphore && !i->pNext);
    assert(i->sType == VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR);
    assert(i->flags == VK_SEMAPHORE_IMPORT_TEMPORARY_BIT);
    assert(i->handleType == VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT);
    assert(i->fd == expected_fd);
    if (i->fd >= 0) {
        assert(fcntl(i->fd, F_GETFD) >= 0);
        if (status == VK_SUCCESS) assert(close(i->fd) == 0);
    }
    return status;
}
static VKAPI_ATTR VkResult VKAPI_CALL export_fd(VkDevice d, const VkSemaphoreGetFdInfoKHR *i, int *out) {
    ++exports;
    assert(d == device && i && i->semaphore == semaphore && !i->pNext && out);
    assert(i->sType == VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR);
    assert(i->handleType == VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT);
    // Deliberately write on failure as well: the caller's sentinel must survive.
    *out = export_value;
    return status;
}
int main() {
    for (unsigned n = 0; n < 1000; ++n) {
        for (auto result : {VK_SUCCESS, VK_ERROR_DEVICE_LOST, VK_ERROR_INVALID_EXTERNAL_HANDLE}) {
            status = result;
            int p[2];
            assert(pipe(p) == 0);
            expected_fd = p[0];
            assert(import_sync_file(device, import_fd, semaphore, p[0]) == status);
            if (status == VK_SUCCESS) assert(fcntl(p[0], F_GETFD) == -1);
            else { assert(fcntl(p[0], F_GETFD) >= 0); assert(close(p[0]) == 0); }
            expected_fd = -1;
            assert(import_sync_file(device, import_fd, semaphore, -1) == status);
            for (int sentinel : {-2, -1}) {
                for (int value : {-1, p[1]}) {
                    export_value = value;
                    int out = sentinel;
                    assert(export_sync_file(device, export_fd, semaphore, out) == status);
                    assert(out == (status == VK_SUCCESS ? value : sentinel));
                }
            }
            assert(close(p[1]) == 0);
        }
    }
    int out = -2;
    assert(import_sync_file(nullptr, import_fd, semaphore, -1) == VK_ERROR_INITIALIZATION_FAILED);
    assert(import_sync_file(device, nullptr, semaphore, -1) == VK_ERROR_INITIALIZATION_FAILED);
    assert(import_sync_file(device, import_fd, {}, -1) == VK_ERROR_INITIALIZATION_FAILED);
    assert(import_sync_file(device, import_fd, semaphore, -2) == VK_ERROR_INITIALIZATION_FAILED);
    assert(export_sync_file(nullptr, export_fd, semaphore, out) == VK_ERROR_INITIALIZATION_FAILED);
    assert(export_sync_file(device, nullptr, semaphore, out) == VK_ERROR_INITIALIZATION_FAILED);
    assert(export_sync_file(device, export_fd, {}, out) == VK_ERROR_INITIALIZATION_FAILED);
    assert(out == -2 && imports == 6000 && exports == 12000);
    std::puts("PASS 6000 SYNC_FD imports, 12000 exports, seven invalid dispatch/input cases");
}
