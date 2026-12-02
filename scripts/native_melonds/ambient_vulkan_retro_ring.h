// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_frame_slot.h"
#include <memory>

namespace ambient::melonds::vk {

// Interface and Image are the standard retro_hw_render_interface_vulkan
// and retro_vulkan_image types. Templating the ABI permits the GPU harness
// to use a mock frontend without copying the libretro API header.
template<class Interface,class Image>
class RetroFrameRing {
public:
    RetroFrameRing()=default;
    RetroFrameRing(const RetroFrameRing&)=delete;
    RetroFrameRing& operator=(const RetroFrameRing&)=delete;
    ~RetroFrameRing(){reset();}
    VkResult initialize(const Interface& interface,const FrameBudget& budget={},
                        std::shared_ptr<VulkanQueueHealth> health={}) noexcept {
        if(interface_||unsigned(interface.interface_type)!=0||interface.interface_version!=5||
           !interface.gpu||!interface.device||!interface.queue||
           !interface.get_sync_index||!interface.get_sync_index_mask||!interface.wait_sync_index||
           !interface.set_image||!interface.lock_queue||!interface.unlock_queue||!budget.ringBytes)
            return VK_ERROR_INITIALIZATION_FAILED;
        try{if(!health)health=std::make_shared<VulkanQueueHealth>();}
        catch(...){return VK_ERROR_OUT_OF_HOST_MEMORY;}
        if(health->lost())return VK_ERROR_DEVICE_LOST;
        VkFormatProperties props{};
        vkGetPhysicalDeviceFormatProperties(interface.gpu,VK_FORMAT_R8G8B8A8_UNORM,&props);
        constexpr auto features=VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT|VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT|
                                VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
        if((props.optimalTilingFeatures&features)!=features)return VK_ERROR_FORMAT_NOT_SUPPORTED;
        interface_=&interface;budget_=budget;health_=std::move(health);
        return VK_SUCCESS;
    }
    bool deviceLost() const noexcept{return health_&&health_->lost();}
    VkResult noteResult(VkResult r) noexcept {
        if(health_)r=health_->observe(r);
        if(r==VK_ERROR_DEVICE_LOST)poisoned_=true;
        return r;
    }
    VkResult begin(VkExtent2D extent) noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!interface_||poisoned_||active_||!extent.width||!extent.height)return VK_ERROR_INITIALIZATION_FAILED;
        const uint32_t mask=interface_->get_sync_index_mask(interface_->handle);
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        const uint32_t index=interface_->get_sync_index(interface_->handle);
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!mask||index>=32||!(mask&(uint32_t(1)<<index)))return VK_ERROR_INITIALIZATION_FAILED;
        if(mask_!=mask){
            // Libretro v5 guarantees device idle on a mask change.
            // Retain surviving slots and provisionally migrate obsolete
            // arenas to new indices without allocating or moving GPU data.
            reassignIdleSyncSlots(slots_,mask,index,[](Slot& slot){slot.frame.reset(VK_SUCCESS);},
                [&](const Slot& slot){
                    const auto previous=slot.image.extent();
                    return previous.width==extent.width&&previous.height==extent.height;
                });
            // The same idle guarantee that retired all frontend readers
            // also retired accepted core submissions in surviving slots.
            // Retain that proof across migration and subsequent teardown.
            for(auto& slot:slots_)if(slot)slot->frame.noteDeviceIdle();
            mask_=mask;
        }
        interface_->wait_sync_index(interface_->handle);
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        auto& slot=slots_[index];
        // The v5 index wait retires this index's previous frontend reads.
        // Core submission retirement is still checked independently.
        if(slot){
            slot->frontendLease=false;
            exchangeProvisionalSyncSlot(slots_,index,[&](const Slot& candidate){
                const auto previous=candidate.image.extent();
                return previous.width==extent.width&&previous.height==extent.height;
            },[](const Slot& candidate){return candidate.frame.retirementKnown();});
            slot->provisional=false;
        }
        if(slot&&(slot->image.extent().width!=extent.width||slot->image.extent().height!=extent.height)){
            // Frontend index retirement protects its image reads. A core
            // submission may nevertheless not have been consumed by the
            // frontend. Keep the old slot if its own fence wait fails;
            // the wrapper will abort and perform terminal context cleanup.
            const auto retirement=noteResult(health_->run([&]{return slot->frame.wait(UINT64_MAX,health_.get());}));
            if(retirement!=VK_SUCCESS){poisoned_=true;return retirement;}
            // The staging buffer, descriptor arena, fence and command pool
            // do not depend on extent. Keep them instead of allocating a
            // fresh (normally 32 MiB) upload arena for each layout change.
            VkDeviceSize required=0;
            const auto resized=noteResult(allocateWithIdleReclaim(VK_ERROR_OUT_OF_DEVICE_MEMORY,[&]{
                return noteResult(health_->run([&]{
                    return slot->resizeOutput(*interface_,extent,remainingAllocation(slot.get()),&required,health_.get());
                }));
            },[&]{
                return reclaimAllocation(index,required,slot.get())&&!deviceLost();
            }));
            if(resized!=VK_SUCCESS){poisoned_=true;return resized;}
        }
        if(!slot){
            VkDeviceSize required=0;
            const auto allocated=noteResult(allocateWithIdleReclaim(VK_ERROR_OUT_OF_DEVICE_MEMORY,[&]{
                // Avoid constructing a slot when its nominal upload
                // allocation cannot fit. Driver size is checked separately.
                if(deviceLost())return VK_ERROR_DEVICE_LOST;
                const auto remaining=remainingAllocation();
                if(budget_.uploadBytes>=remaining){
                    // Probe only when idle reservations can be reclaimed.
                    // Otherwise retain the cheap allocation-free rejection.
                    if(hasProvisionalSyncSlots(slots_,index)){
                        const auto probed=noteResult(health_->run([&]{
                            return Slot::probeRequired(*interface_,extent,budget_,required,health_.get());
                        }));
                        if(probed!=VK_SUCCESS)return probed;
                    }
                    return VK_ERROR_OUT_OF_DEVICE_MEMORY;
                }
                auto next=std::unique_ptr<Slot>(new(std::nothrow) Slot);
                if(!next)return VK_ERROR_OUT_OF_HOST_MEMORY;
                const auto result=noteResult(health_->run([&]{
                    return next->initialize(*interface_,extent,budget_,remaining,
                        hasProvisionalSyncSlots(slots_,index)?&required:nullptr,health_.get());
                }));
                if(result==VK_SUCCESS)slot=std::move(next);
                return result;
            },[&]{
                return reclaimAllocation(index,required)&&!deviceLost();
            }));
            if(allocated!=VK_SUCCESS)return allocated;
        }
        const auto r=noteResult(health_->run([&]{return slot->frame.begin(UINT64_MAX,health_.get());}));
        if(r!=VK_SUCCESS){poisoned_=true;return r;}
        active_=slot.get();inside_=finished_=false;
        return VK_SUCCESS;
    }
    NativeFrameSlot* frame() noexcept{return active_?&active_->frame:nullptr;}
    VkResult recordingStatus() const noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        return active_&&!poisoned_?active_->frame.recordingStatus():VK_ERROR_INITIALIZATION_FAILED;
    }
    VkRenderPass outputPass() const noexcept{return active_?active_->target.pass():VK_NULL_HANDLE;}
    VkExtent2D outputExtent() const noexcept{return active_?active_->image.extent():VkExtent2D{};}

    // Frontend output must be a single linearly sampleable 2D image.
    // The core compositor renders directly to this target, not a CPU copy.
    bool beginOutput(const VkClearColorValue& color) noexcept {
        if(recordingStatus()!=VK_SUCCESS||inside_||finished_)return false;
        const auto cmd=active_->frame.command();
        if(!cmd)return false;
        VkImageMemoryBarrier barrier{};
        barrier.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barrier.oldLayout=active_->defined?VK_IMAGE_LAYOUT_GENERAL:VK_IMAGE_LAYOUT_UNDEFINED;
        barrier.newLayout=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        barrier.srcAccessMask=active_->defined?VK_ACCESS_MEMORY_READ_BIT|VK_ACCESS_MEMORY_WRITE_BIT:0;
        barrier.dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        barrier.image=active_->image.image();barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        vkCmdPipelineBarrier(cmd,active_->defined?VK_PIPELINE_STAGE_ALL_COMMANDS_BIT:VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
            VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,0,0,nullptr,0,nullptr,1,&barrier);
        if(deviceLost()){poisoned_=true;return false;}
        VkClearValue clear{};clear.color=color;
        inside_=active_->target.begin(cmd,&clear,1);
        if(deviceLost()){poisoned_=true;return false;}
        return inside_;
    }
    bool endOutput() noexcept {
        if(recordingStatus()!=VK_SUCCESS||!inside_)return false;
        const auto cmd=active_->frame.command();
        if(!cmd)return false;
        vkCmdEndRenderPass(cmd);
        inside_=false;
        if(deviceLost()){poisoned_=true;return false;}
        VkImageMemoryBarrier barrier{};
        barrier.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barrier.oldLayout=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        barrier.newLayout=VK_IMAGE_LAYOUT_GENERAL;
        barrier.srcAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        barrier.dstAccessMask=VK_ACCESS_MEMORY_READ_BIT;
        barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        barrier.image=active_->image.image();barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
            0,0,nullptr,0,nullptr,1,&barrier);
        if(deviceLost()){poisoned_=true;return false;}
        finished_=true;return true;
    }
    // Required only for an emulated CPU read from an unsynchronized
    // capture bank. The caller invalidates mapped memory and restores
    // VRAM before continuing emulation in the fresh command buffer.
    VkResult submitPartial() noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!active_||inside_||finished_)return VK_ERROR_INITIALIZATION_FAILED;
        auto r=noteResult(submit());
        if(r==VK_SUCCESS)r=noteResult(health_->run([&]{return active_->frame.wait(UINT64_MAX,health_.get());}));
        if(r==VK_SUCCESS)r=noteResult(health_->run([&]{return active_->frame.begin(UINT64_MAX,health_.get());}));
        if(r!=VK_SUCCESS)poisoned_=true;
        return r;
    }
    // Caller immediately invokes video_refresh(RETRO_HW_FRAME_BUFFER_VALID,
    // width,height,0). Never use NULL frame duping: every frame has its
    // own sync-index image and stable descriptor storage.
    VkResult publish() noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if(!active_||inside_||!finished_)return VK_ERROR_INITIALIZATION_FAILED;
        auto r=submit();
        r=noteResult(r);
        if(r!=VK_SUCCESS){poisoned_=true;return r;}
        active_->defined=true;
        active_->frontendLease=true;
        interface_->set_image(interface_->handle,&active_->metadata,0,nullptr,VK_QUEUE_FAMILY_IGNORED);
        // The frontend callback can observe loss after accepting the
        // image metadata. Keep its lease and the accepted submission
        // visible to Abort; do not signal a valid video frame.
        r=noteResult(VK_SUCCESS);
        if(r!=VK_SUCCESS)return r;
        active_=nullptr;inside_=finished_=false;
        return VK_SUCCESS;
    }
    // The engine frame is complete but the frontend compositor failed.
    // Preserve valid capture/VRAM writes without publishing an invalid
    // image. This is a terminal path: no reuse of the output layout.
    VkResult submitWithoutPresentation() noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        const auto admission=recordingStatus();
        if(admission!=VK_SUCCESS)return admission;
        if(inside_)return VK_ERROR_INITIALIZATION_FAILED;
        auto r=noteResult(submit());
        if(r==VK_SUCCESS)r=noteResult(health_->run([&]{return active_->frame.wait(UINT64_MAX,health_.get());}));
        poisoned_=true;
        if(r==VK_SUCCESS){active_=nullptr;inside_=finished_=false;}
        return r;
    }
    VkResult discard() noexcept {
        if(!active_)return VK_ERROR_INITIALIZATION_FAILED;
        // A submission may have been accepted even when publication or
        // subsequent bookkeeping failed. Its commands cannot be reset.
        // Retire that slot, keep the original wait error (especially
        // DEVICE_LOST), and disallow reusing its speculative output layout.
        const bool submitted=active_->frame.submissionAccepted();
        const auto r=deviceLost()?VK_ERROR_DEVICE_LOST:
            noteResult(health_->run([&]{return submitted?active_->frame.wait(UINT64_MAX,health_.get()):active_->frame.discard(health_.get());}));
        if(submitted||r!=VK_SUCCESS)poisoned_=true;
        active_=nullptr;inside_=finished_=false;
        return r;
    }
    // Call only at an ownership-change boundary, after frame recording
    // has stopped. No driver waits, no frontend callbacks, no lease
    // retirement assumptions. The wrapper can trim before retiring its
    // engine; only the terminal ring reset may also discard an active slot.
    unsigned reclaimRetiredForTeardown(bool terminalReset=false) noexcept {
        if(!interface_||(active_&&!terminalReset))return 0;
        unsigned released=0;
        for(auto& slot:slots_){
            if(!slot||slot->frontendLease||!slot->frame.retirementKnown())continue;
            if(active_==slot.get()){
                active_=nullptr;inside_=finished_=false;
            }
            slot->frame.reset(VK_SUCCESS);
            slot.reset();++released;
        }
        return released;
    }
    // Call while the frontend Vulkan context still exists, after it has
    // stopped accepting video frames. Do not retain this borrowed interface
    // across a context reset/destroy.
    VkResult tryReset() noexcept {
        VkResult retirement=VK_NOT_READY;
        if(interface_){
            if(active_&&!active_->frame.submissionAccepted())(void)discard();
            // Release proven-safe storage before a fallible queue wait.
            // A mask-change transplant already has retirement proof.
            reclaimRetiredForTeardown(true);
            // The remaining slots have at least one unresolved owner.
            // Never infer frontend reader retirement from a core fence.
            bool known=true;
            for(const auto& slot:slots_)if(slot){known=false;break;}
            retirement=deviceLost()?VK_ERROR_DEVICE_LOST:known?VK_SUCCESS:
                health_->idle([&]{interface_->lock_queue(interface_->handle);},
                    [&]{interface_->unlock_queue(interface_->handle);},
                    [&]{return vkQueueWaitIdle(interface_->queue);});
            // A core fence does not retire the frontend's image readers.
            // When no image remains leased, however, independent core
            // fences can prove safe teardown despite a failed queue wait.
            if(retirement!=VK_SUCCESS&&retirement!=VK_ERROR_DEVICE_LOST){
                bool leased=false;
                for(const auto& slot:slots_)leased|=slot&&slot->frontendLease;
                // A failed idle wait can conceal a terminal device loss
                // reported by a different fence. Probe even with leases,
                // but never block indefinitely just to discover that loss.
                // Neither a signaled core fence nor a failed probe retires
                // a frontend reader. Preserve the first nonterminal error.
                auto unresolved=leased?retirement:VK_SUCCESS;
                for(const auto& slot:slots_){
                    if(!slot||slot->frame.retirementKnown())continue;
                    const uint64_t timeout=unresolved==VK_SUCCESS?UINT64_MAX:0;
                    auto proof=noteResult(health_->run([&]{return slot->frame.wait(timeout,health_.get());}));
                    // Match the standalone frame teardown's bounded OOM
                    // recovery, but only for a lease-free blocking wait.
                    // After an unresolved error, other fences are probes
                    // for terminal loss, never additional blocking waits.
                    for(unsigned attempt=0;timeout==UINT64_MAX&&attempt<2&&
                        (proof==VK_ERROR_OUT_OF_HOST_MEMORY||proof==VK_ERROR_OUT_OF_DEVICE_MEMORY);++attempt)
                        proof=noteResult(health_->run([&]{return slot->frame.wait(timeout,health_.get());}));
                    if(proof==VK_ERROR_DEVICE_LOST){retirement=proof;break;}
                    if(proof!=VK_SUCCESS&&unresolved==VK_SUCCESS)unresolved=proof;
                }
                if(retirement!=VK_ERROR_DEVICE_LOST){
                    retirement=noteResult(unresolved);
                    if(retirement!=VK_SUCCESS&&retirement!=VK_ERROR_DEVICE_LOST){
                        // A successful independent fence probe may have
                        // retired another slot even when the overall queue
                        // remains unresolved. Preserve only actual owners
                        // across retry, not already safe upload/image memory.
                        reclaimRetiredForTeardown(true);
                        poisoned_=true;return retirement;
                    }
                }
            }
        }
        for(auto& slot:slots_){
            if(slot)slot->frame.reset(retirement);
            slot.reset();
        }
        interface_=nullptr;active_=nullptr;mask_=0;inside_=finished_=poisoned_=false;
        health_.reset();
        return VK_SUCCESS;
    }
    void reset() noexcept {
        // A context-destroy callback cannot return with live Vulkan children.
        // Fail closed rather than destroying images still used by the frontend.
        if(tryReset()!=VK_SUCCESS)std::abort();
    }
private:
    struct Slot {
        NativeFrameSlot frame;
        RasterImage image;
        RasterTarget target;
        Image metadata{};
        bool defined=false,frontendLease=false,provisional=false;
        ~Slot(){frame.reset();target.reset();image.reset();}
        static constexpr VkImageUsageFlags outputUsage=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|
            VK_IMAGE_USAGE_TRANSFER_SRC_BIT|VK_IMAGE_USAGE_SAMPLED_BIT;
        static VkResult combineRequirement(VkDeviceSize upload,VkDeviceSize output,
                                           VkDeviceSize& required) noexcept {
            required=0;
            // An unrepresentable or invalid total is not an unknown
            // device OOM: releasing reservations cannot repair it.
            if(!upload||!output||output>UINT64_MAX-upload)return VK_ERROR_INITIALIZATION_FAILED;
            required=upload+output;return VK_SUCCESS;
        }
        static VkResult completeRequirement(const Interface& i,VkExtent2D extent,VkDeviceSize upload,
                                            VkDeviceSize& required,VulkanQueueHealth* health=nullptr) noexcept {
            required=0;
            VkDeviceSize output=0;
            const auto r=RasterImage::probeAllocation(i.gpu,i.device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,
                outputUsage,output,VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT,health);
            if(r!=VK_SUCCESS)return r;
            return combineRequirement(upload,output,required);
        }
        static VkResult probeRequired(const Interface& i,VkExtent2D extent,const FrameBudget& budget,
                                      VkDeviceSize& required,VulkanQueueHealth* health=nullptr) noexcept {
            required=0;
            VkDeviceSize upload=0;
            const auto r=NativeFrameSlot::probeUpload(i.gpu,i.device,budget,upload,health);
            return r==VK_SUCCESS?completeRequirement(i,extent,upload,required,health):r;
        }
        VkResult initialize(const Interface& i,VkExtent2D extent,const FrameBudget& budget,
                            VkDeviceSize remaining,VkDeviceSize* budgetRequired=nullptr,VulkanQueueHealth* health=nullptr) noexcept {
            if(budgetRequired)*budgetRequired=0;
            if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
            auto run=[&](auto&& operation){return health?health->run(operation):operation();};
            VkDeviceSize uploadRequired=0;
            const auto r=run([&]{return frame.initialize(i.gpu,i.device,i.queue_index,budget,remaining,
                budgetRequired?&uploadRequired:nullptr,health);});
            if(r!=VK_SUCCESS){
                if(r==VK_ERROR_OUT_OF_DEVICE_MEMORY&&uploadRequired&&budgetRequired){
                    const auto probed=run([&]{return completeRequirement(i,extent,uploadRequired,*budgetRequired,health);});
                    if(probed!=VK_SUCCESS){*budgetRequired=0;return probed;}
                }
                return r;
            }
            const auto upload=frame.allocationBytes();
            if(upload>remaining)return VK_ERROR_OUT_OF_DEVICE_MEMORY;
            VkDeviceSize outputRequired=0;
            const auto result=resizeOutput(i,extent,remaining-upload,&outputRequired,health);
            if(result==VK_ERROR_DEVICE_LOST)return result;
            if(outputRequired){
                VkDeviceSize combined=0;
                const auto status=combineRequirement(upload,outputRequired,combined);
                if(status!=VK_SUCCESS)return status;
                if(budgetRequired)*budgetRequired=combined;
            }
            return result;
        }
        // Both frontend lease and core submission must be retired before
        // replacing the output. Release old memory first to avoid a peak
        // double allocation on low-memory devices. A failure poisons the ring.
        VkResult resizeOutput(const Interface& i,VkExtent2D extent,VkDeviceSize remaining,
                              VkDeviceSize* budgetRequired=nullptr,VulkanQueueHealth* health=nullptr) noexcept {
            if(budgetRequired)*budgetRequired=0;
            if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
            auto run=[&](auto&& operation){return health?health->run(operation):operation();};
            if(frontendLease)return VK_ERROR_INITIALIZATION_FAILED;
            target.reset();image.reset();metadata={};defined=false;
            auto r=run([&]{return image.initialize(i.gpu,i.device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,
                outputUsage,VK_IMAGE_ASPECT_COLOR_BIT,false,VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT,remaining,budgetRequired,health);});
            if(r==VK_SUCCESS){
                TargetAttachment a{};a.view=image.view();a.format=VK_FORMAT_R8G8B8A8_UNORM;
                a.load=VK_ATTACHMENT_LOAD_OP_CLEAR;
                r=run([&]{return target.initialize(i.device,extent,&a,1,nullptr,health);});
            }
            if(r==VK_ERROR_DEVICE_LOST&&budgetRequired)*budgetRequired=0;
            if(r==VK_SUCCESS){
                metadata.image_view=image.view();metadata.image_layout=VK_IMAGE_LAYOUT_GENERAL;
                metadata.create_info=image.createInfo();
            }
            return r;
        }
    };
    // Count exact allocations across every retained sparse slot. On resize
    // only the retired old output image is excluded, never its upload arena.
    VkDeviceSize remainingAllocation(const Slot* replacing=nullptr,unsigned reclaimFor=32) const noexcept {
        auto remaining=budget_.ringBytes;
        for(unsigned n=0;n<32;++n){
            const auto& slot=slots_[n];
            if(!slot)continue;
            // A hypothetical eviction must obey the same ownership
            // rules as actual reclamation, including the replacing slot.
            if(reclaimFor<32&&n!=reclaimFor&&slot.get()!=replacing&&
                slot->provisional&&!slot->frontendLease)continue;
            const auto upload=slot->frame.allocationBytes();
            if(upload>remaining)return 0;
            remaining-=upload;
            if(slot.get()==replacing)continue;
            const auto output=slot->image.allocationBytes();
            if(output>remaining)return 0;
            remaining-=output;
        }
        return remaining;
    }
    unsigned reclaimAllocation(unsigned index,VkDeviceSize required,const Slot* replacing=nullptr) noexcept {
        if(deviceLost())return 0;
        // A known deficit that cannot fit even after every eligible
        // eviction is not retryable. Preserve the existing resources.
        if(required&&required>remainingAllocation(replacing,index))return 0;
        return reclaimProvisionalSyncSlots(slots_,index,required,
            [](Slot& old){old.frame.reset(VK_SUCCESS);},
            [](const Slot& old){
                const auto upload=old.frame.allocationBytes(),output=old.image.allocationBytes();
                return output>UINT64_MAX-upload?UINT64_MAX:upload+output;
            },[&]{return remainingAllocation(replacing);});
    }
    VkResult submit() noexcept {
        return active_->frame.submit(interface_->queue,interface_->handle,
            interface_->lock_queue,interface_->unlock_queue,health_.get());
    }
    const Interface* interface_=nullptr;
    std::shared_ptr<VulkanQueueHealth> health_;
    FrameBudget budget_{};
    std::array<std::unique_ptr<Slot>,32> slots_{};
    Slot* active_=nullptr;
    uint32_t mask_=0;
    bool inside_=false,finished_=false,poisoned_=false;
};
} // namespace ambient::melonds::vk
