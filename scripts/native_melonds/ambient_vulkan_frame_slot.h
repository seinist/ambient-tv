// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdlib>
#include "ambient_vulkan_descriptors.h"
#include "ambient_vulkan_texture_cache.h"
#include "ambient_queue_retirement.h"

namespace ambient::melonds::vk {

struct FrameBudget {
    VkDeviceSize uploadBytes=32ull*1024*1024;
    uint32_t descriptorSets=4096,uniforms=8192,images=16384;
    // Candidate ring-wide explicit VkDeviceMemory limit (upload + output).
    // Descriptor/command pools and engine targets have separate ownership.
    VkDeviceSize ringBytes=256ull*1024*1024;
};

// One asynchronously retired command buffer, fence and all immutable
// per-frame uploads/descriptors. The queue belongs to the frontend.
class NativeFrameSlot {
public:
    using QueueLock=void(*)(void*);
    NativeFrameSlot()=default;
    NativeFrameSlot(const NativeFrameSlot&)=delete;
    NativeFrameSlot& operator=(const NativeFrameSlot&)=delete;
    ~NativeFrameSlot(){reset();}
    static VkResult probeUpload(VkPhysicalDevice physical,VkDevice device,const FrameBudget& budget,
                                VkDeviceSize& required,VulkanQueueHealth* health=nullptr) noexcept {
        return TextureUploadArena::probeAllocation(physical,device,budget.uploadBytes,uploadUsage_,required,health);
    }
    VkResult initialize(VkPhysicalDevice physical,VkDevice device,uint32_t family,
                        const FrameBudget& budget={},VkDeviceSize allocationLimit=UINT64_MAX,
                        VkDeviceSize* budgetRequired=nullptr,VulkanQueueHealth* health=nullptr) noexcept {
        if(budgetRequired)*budgetRequired=0;
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if(device_||!physical||!device)return VK_ERROR_INITIALIZATION_FAILED;
        // Observe after acquireHandle publishes ownership. A successful
        // creation racing device loss must still be destroyed.
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        device_=device;
        VkCommandPoolCreateInfo pool{};
        pool.sType=VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
        pool.flags=VK_COMMAND_POOL_CREATE_TRANSIENT_BIT;
        pool.queueFamilyIndex=family;
        auto r=run([&]{return acquireHandle(pool_,[&](auto* out){return vkCreateCommandPool(device_,&pool,nullptr,out);});});
        if(r==VK_SUCCESS){
            VkCommandBufferAllocateInfo alloc{};
            alloc.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
            alloc.commandPool=pool_;alloc.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY;alloc.commandBufferCount=1;
            r=run([&]{return acquireHandle(cmd_,[&](auto* out){return vkAllocateCommandBuffers(device_,&alloc,out);});});
        }
        if(r==VK_SUCCESS){
            VkFenceCreateInfo ci{};ci.sType=VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
            ci.flags=VK_FENCE_CREATE_SIGNALED_BIT;
            r=run([&]{return acquireHandle(fence_,[&](auto* out){return vkCreateFence(device_,&ci,nullptr,out);});});
        }
        if(r==VK_SUCCESS)r=run([&]{return uploads_.initialize(physical,device,budget.uploadBytes,
            uploadUsage_,allocationLimit,budgetRequired,health);});
        if(r==VK_SUCCESS)r=run([&]{return descriptors_.initialize(device,budget.descriptorSets,budget.uniforms,budget.images,health);});
        if(r!=VK_SUCCESS){
            if(r==VK_ERROR_DEVICE_LOST&&budgetRequired)*budgetRequired=0;
            reset();
        }
        return r;
    }
    VkResult begin(uint64_t timeout=UINT64_MAX,VulkanQueueHealth* health=nullptr) noexcept {
        if(auto* owner=queueHealth())health=owner;
        if(deviceLost_||(health&&health->lost())){
            if(health)health->observe(VK_ERROR_DEVICE_LOST);
            deviceLost_=true;return VK_ERROR_DEVICE_LOST;
        }
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if(!device_||state_==State::Recording||state_==State::Failed)
            return VK_ERROR_INITIALIZATION_FAILED;
        const bool submitted=state_==State::Submitted;
        if(submitted){
            auto r=wait(timeout,health);
            if(r!=VK_SUCCESS)return r;
            // wait() established full retirement. Do not query the same
            // signaled fence again in both resource arenas.
            r=run([&]{return descriptors_.discardUnsubmitted();});
            // A retired fence does not make a subsequently lost device usable.
            if(r==VK_ERROR_DEVICE_LOST)deviceLost_=true;
            if(r!=VK_SUCCESS)return r;
        }
        auto r=run([&]{return vkResetCommandPool(device_,pool_,0);});
        if(r==VK_SUCCESS)r=run([&]{return submitted?uploads_.beginAfterRetirement(fence_):uploads_.begin();});
        if(r==VK_SUCCESS){
            VkCommandBufferBeginInfo begin{};
            begin.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
            begin.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
            r=run([&]{return vkBeginCommandBuffer(cmd_,&begin);});
        }
        if(r!=VK_SUCCESS){
            if(r==VK_ERROR_DEVICE_LOST)deviceLost_=true;
            state_=State::Failed;return r;
        }
        retired_=false;abandoned_=false;state_=State::Recording;return VK_SUCCESS;
    }
    VkCommandBuffer command() const noexcept{return state_==State::Recording?cmd_:VK_NULL_HANDLE;}
    // command() remains available to callbacks that are already unwinding.
    // New recording work must separately check admission after a nested
    // CPU/VRAM synchronization may have abandoned or submitted the slot.
    VkResult recordingStatus() const noexcept {
        if(deviceLost_||descriptors_.deviceLost())return VK_ERROR_DEVICE_LOST;
        return state_==State::Recording&&!abandoned_&&cmd_?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
    }
    // The initialized descriptor arena borrows the negotiated device state.
    // Every frame operation uses that owner, even without an explicit argument.
    // Unbound standalone slots may still supply a per-operation state.
    VulkanQueueHealth* queueHealth() const noexcept{return descriptors_.queueHealth();}
    bool submissionAccepted() const noexcept{return state_==State::Submitted;}
    // A nested callback can still hold the command buffer. Disallow
    // submission immediately, but retain recording resources until discard.
    void abandonRecording() noexcept{if(state_==State::Recording)abandoned_=true;}
    TextureUploadArena& uploads() noexcept{return uploads_;}
    VkDeviceSize allocationBytes() const noexcept{return uploads_.allocationBytes();}
    DescriptorArena& descriptors() noexcept{return descriptors_;}
    VkResult submit(VkQueue queue,void* handle=nullptr,QueueLock lock=nullptr,
                    QueueLock unlock=nullptr,VulkanQueueHealth* health=nullptr) noexcept {
        if(auto* owner=queueHealth())health=owner;
        if(deviceLost_||(health&&health->lost())){
            deviceLost_=true;return VK_ERROR_DEVICE_LOST;
        }
        if(state_!=State::Recording||abandoned_||!queue||bool(lock)!=bool(unlock))
            return VK_ERROR_INITIALIZATION_FAILED;
        // Each preparatory operation can race a different owner reporting
        // device loss. Stop before the next driver operation, while retaining
        // the raw queue-submit result below for accepted-work accounting.
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        auto r=run([&]{return uploads_.flush();});
        if(r==VK_SUCCESS)r=run([&]{return vkEndCommandBuffer(cmd_);});
        if(r==VK_SUCCESS)r=run([&]{return vkResetFences(device_,1,&fence_);});
        if(r!=VK_SUCCESS){
            if(health)r=health->observe(r);
            if(r==VK_ERROR_DEVICE_LOST)deviceLost_=true;
            state_=State::Failed;return r;
        }
        VkSubmitInfo info{};info.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO;
        info.commandBufferCount=1;info.pCommandBuffers=&cmd_;
        if(lock)lock(handle);
        // A different owner can report device loss while this thread
        // acquires the frontend queue lock. Recheck under that lock and
        // publish driver-reported loss before another submit can enter.
        r=health&&health->lost()?VK_ERROR_DEVICE_LOST:vkQueueSubmit(queue,1,&info,fence_);
        if(health)health->observe(r);
        if(unlock)unlock(handle);
        // Keep the raw submit result: a successful submission remains
        // accepted even if the shared device is lost immediately after it.
        if(r!=VK_SUCCESS){
            if(health)r=health->observe(r);
            if(r==VK_ERROR_DEVICE_LOST)deviceLost_=true;
            state_=State::Failed;return r;
        }
        retired_=false;state_=State::Submitted;
        r=uploads_.submitted(fence_)?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
        if(health)r=health->observe(r);
        if(r==VK_ERROR_DEVICE_LOST)deviceLost_=true;
        return r;
    }
    // Only the frontend's explicit device-idle guarantee (v5 mask change)
    // can supply this proof without querying a fence. It belongs to the
    // current submission, never to a future recording. Loss stays terminal.
    void noteDeviceIdle() noexcept {
        const auto* owner=queueHealth();
        if(state_==State::Submitted&&!deviceLost_&&!(owner&&owner->lost()))retired_=true;
    }
    bool retirementKnown() const noexcept {
        return state_!=State::Submitted||retired_;
    }
    VkResult wait(uint64_t timeout=UINT64_MAX,VulkanQueueHealth* health=nullptr) const noexcept {
        if(auto* owner=queueHealth())health=owner;
        if(!device_)return VK_ERROR_INITIALIZATION_FAILED;
        if(deviceLost_||(health&&health->lost())){
            if(health)health->observe(VK_ERROR_DEVICE_LOST);
            deviceLost_=true;return VK_ERROR_DEVICE_LOST;
        }
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if(state_==State::Idle)return VK_SUCCESS;
        if(state_!=State::Submitted)return VK_ERROR_INITIALIZATION_FAILED;
        if(retired_)return VK_SUCCESS;
        auto result=run([&]{return vkWaitForFences(device_,1,&fence_,VK_TRUE,timeout);});
        // A wait may fail to allocate host/device bookkeeping even when
        // the submitted fence has already signaled. A single status query
        // provides independent retirement proof without retrying forever.
        // Never convert an unsignaled fence or a failed status query into
        // successful retirement, and propagate an explicitly lost device.
        if(result==VK_ERROR_OUT_OF_HOST_MEMORY||result==VK_ERROR_OUT_OF_DEVICE_MEMORY){
            const auto status=run([&]{return vkGetFenceStatus(device_,fence_);});
            if(status==VK_SUCCESS||status==VK_ERROR_DEVICE_LOST)result=status;
        }
        if(result==VK_SUCCESS)retired_=true;
        // Device loss is terminal for this slot; never promote a later
        // driver result to readable retirement or recycle the command pool.
        if(result==VK_ERROR_DEVICE_LOST)deviceLost_=true;
        return result;
    }
    // Discarding must also invalidate the caller's image layout ledger.
    VkResult discard(VulkanQueueHealth* health=nullptr) noexcept {
        if(auto* owner=queueHealth())health=owner;
        if(deviceLost_||(health&&health->lost())){
            if(health)health->observe(VK_ERROR_DEVICE_LOST);
            deviceLost_=true;return VK_ERROR_DEVICE_LOST;
        }
        if(state_!=State::Recording)return VK_ERROR_INITIALIZATION_FAILED;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        auto r=run([&]{return vkResetCommandPool(device_,pool_,0);});
        if(r==VK_SUCCESS)r=run([&]{return uploads_.discard()?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;});
        if(r==VK_SUCCESS)r=run([&]{return descriptors_.discardUnsubmitted();});
        if(r==VK_ERROR_DEVICE_LOST)deviceLost_=true;
        state_=r==VK_SUCCESS?State::Idle:State::Failed;
        abandoned_=false;return r;
    }
    // Queue retirement is proof only for destruction, not for successful
    // readback. DEVICE_LOST is terminal: Vulkan permits freeing pending
    // command buffers after a wait reports device loss.
    VkResult tryReset(VkResult queueRetirement=VK_NOT_READY) noexcept {
        if(device_){
            if(state_==State::Submitted&&queueRetirement!=VK_SUCCESS&&
               queueRetirement!=VK_ERROR_DEVICE_LOST){
                // Retry transient wait allocation errors before teardown.
                // Never reinterpret an unsuccessful wait as a successful
                // frame or expose its readback data.
                auto r=wait();
                for(unsigned attempt=0;attempt<2&&
                    (r==VK_ERROR_OUT_OF_HOST_MEMORY||r==VK_ERROR_OUT_OF_DEVICE_MEMORY);++attempt)
                    r=wait();
                if(r!=VK_SUCCESS&&r!=VK_ERROR_DEVICE_LOST)return r;
            }
            if(pool_)vkDestroyCommandPool(device_,pool_,nullptr);
        }
        descriptors_.reset();uploads_.reset();
        if(device_&&fence_)vkDestroyFence(device_,fence_,nullptr);
        device_=VK_NULL_HANDLE;pool_=VK_NULL_HANDLE;cmd_=VK_NULL_HANDLE;fence_=VK_NULL_HANDLE;
        retired_=false;deviceLost_=false;abandoned_=false;state_=State::Idle;
        return VK_SUCCESS;
    }
    void reset(VkResult queueRetirement=VK_NOT_READY) noexcept {
        // The frontend owns the device. Without retirement proof the caller
        // cannot safely destroy this object's dependent resources. Explicit
        // tryReset callers can keep the complete slot alive and retry.
        if(tryReset(queueRetirement)!=VK_SUCCESS)std::abort();
    }
private:
    static constexpr VkBufferUsageFlags uploadUsage_=VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|
        VK_BUFFER_USAGE_INDEX_BUFFER_BIT|VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
    enum class State {Idle,Recording,Submitted,Failed};
    VkDevice device_=VK_NULL_HANDLE;
    VkCommandPool pool_=VK_NULL_HANDLE;
    VkCommandBuffer cmd_=VK_NULL_HANDLE;
    VkFence fence_=VK_NULL_HANDLE;
    TextureUploadArena uploads_;
    DescriptorArena descriptors_;
    State state_=State::Idle;
    bool abandoned_=false;
    mutable bool retired_=false,deviceLost_=false;
};
} // namespace ambient::melonds::vk
