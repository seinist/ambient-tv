// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_raster.h"
#include "ambient_ds_descriptor_budget.h"
#include "ambient_queue_retirement.h"
#include <initializer_list>

namespace ambient::melonds::vk {

// Per-retired-frame descriptor arena. A descriptor set is written once
// before recording; the caller must never update a recorded/in-flight set.
// Use a separate arena for each frontend synchronization slot.
class DescriptorArena {
public:
    DescriptorArena() = default;
    DescriptorArena(const DescriptorArena&) = delete;
    DescriptorArena& operator=(const DescriptorArena&) = delete;
    ~DescriptorArena() { reset(); }
    VkResult initialize(VkDevice device, uint32_t sets, uint32_t uniforms,
                        uint32_t images,VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if (device_ || !device || !sets || (!uniforms && !images))
            return VK_ERROR_INITIALIZATION_FAILED;
        VkDescriptorPoolSize sizes[2]{};
        uint32_t count = 0;
        if (uniforms) sizes[count++] = {VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, uniforms};
        if (images) sizes[count++] = {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, images};
        VkDescriptorPoolCreateInfo ci{};
        ci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
        ci.maxSets = sets;
        ci.poolSizeCount = count;
        ci.pPoolSizes = sizes;
        VkDescriptorPool pool{};
        const auto result = vkCreateDescriptorPool(device, &ci, nullptr, &pool);
        if (result == VK_SUCCESS) {
            device_ = device;
            pool_ = pool;
            health_=health;
            budget_.initialize({sets,uniforms,images});
        }
        const auto status=health?health->observe(result):result;
        if(result==VK_SUCCESS&&status!=VK_SUCCESS)reset();
        return status;
    }
    // Borrowed from the owning frame/context. The context outlives the
    // arena, which clears the pointer on reset.
    VulkanQueueHealth* queueHealth() const noexcept{return health_;}
    bool deviceLost() const noexcept{return health_&&health_->lost();}
    VkResult allocate(const RasterProgram& program, VkDescriptorSet& result) const noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if (!pool_ || !program.spec() || !program.descriptorLayout() || result ||
            !program.spec()->bindingCount) return VK_ERROR_INITIALIZATION_FAILED;
        DescriptorCounts request{1,0,0};
        const auto* spec=program.spec();
        for(uint32_t i=0;i<spec->bindingCount;++i){
            const auto& binding=spec->bindings[i];
            if(binding.descriptorType==VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)request.uniforms+=binding.descriptorCount;
            else if(binding.descriptorType==VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)request.images+=binding.descriptorCount;
            else return VK_ERROR_INITIALIZATION_FAILED;
        }
        if(!budget_.fits(request))return VK_ERROR_OUT_OF_POOL_MEMORY;
        const VkDescriptorSetLayout layout = program.descriptorLayout();
        VkDescriptorSetAllocateInfo ai{};
        ai.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
        ai.descriptorPool = pool_;
        ai.descriptorSetCount = 1;
        ai.pSetLayouts = &layout;
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        VkDescriptorSet owned{};
        const auto status=acquireHandle(owned,[&](auto* out){return vkAllocateDescriptorSets(device_, &ai, out);});
        // A successful driver allocation belongs to the pool even if
        // another owner reported loss before we could expose the set.
        if(status==VK_SUCCESS)(void)budget_.record(request);
        const auto observed=observe(status);
        if(observed==VK_SUCCESS)result=owned;
        return observed;
    }
    bool pressured() const noexcept {return budget_.pressured();}
    bool hasCapacity(DescriptorCounts request) const noexcept{return !deviceLost()&&pool_&&budget_.fits(request);}
    DescriptorCounts used() const noexcept{return budget_.used();}
    struct Binding {
        uint32_t binding;
        VkDescriptorBufferInfo buffer{};
        const VkDescriptorImageInfo* images=nullptr;
        uint32_t count=0;
    };
    // Validate the entire batch before a single synchronous driver update.
    // Once recorded, the caller must never modify these immutable sets.
    bool writeBatch(const RasterProgram& program,VkDescriptorSet set,
                    std::initializer_list<Binding> bindings) const noexcept {
        if(deviceLost()||!pool_||!set||!bindings.size()||bindings.size()>16)return false;
        VkWriteDescriptorSet writes[16];
        uint32_t n=0;
        for(const auto& binding:bindings){
            const auto* spec=find(program,binding.binding);
            if(!spec)return false;
            for(uint32_t i=0;i<n;++i)if(writes[i].dstBinding==binding.binding)return false;
            auto& write=writes[n++];
            // Initialize only the active prefix, including all Vulkan pNext fields.
            write={};
            write.sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
            write.dstSet=set;write.dstBinding=binding.binding;
            write.descriptorType=spec->descriptorType;
            if(spec->descriptorType==VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER){
                if(spec->descriptorCount!=1||binding.images||binding.count||
                   !binding.buffer.buffer||!binding.buffer.range)return false;
                write.descriptorCount=1;write.pBufferInfo=&binding.buffer;
            }else if(spec->descriptorType==VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER){
                if(binding.buffer.buffer||binding.buffer.range||!binding.images||
                   !binding.count||binding.count!=spec->descriptorCount)return false;
                for(uint32_t i=0;i<binding.count;++i){
                    const auto& image=binding.images[i];
                    if(!image.imageView||!image.sampler||
                       (image.imageLayout!=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL&&
                        image.imageLayout!=VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL&&
                        image.imageLayout!=VK_IMAGE_LAYOUT_GENERAL))return false;
                }
                write.descriptorCount=binding.count;write.pImageInfo=binding.images;
            }else return false;
        }
        if(deviceLost())return false;
        vkUpdateDescriptorSets(device_,n,writes,0,nullptr);
        return !deviceLost();
    }
    bool writeUniform(const RasterProgram& program, VkDescriptorSet set, uint32_t binding,
                      const VkDescriptorBufferInfo& buffer) const noexcept {
        return writeBatch(program,set,{{binding,buffer}});
    }
    bool writeImages(const RasterProgram& program, VkDescriptorSet set, uint32_t binding,
                     const VkDescriptorImageInfo* images, uint32_t count) const noexcept {
        return writeBatch(program,set,{{binding,{},images,count}});
    }
    // Fence must identify the submission which last used this arena.
    // Refuse to recycle descriptors until that submission has retired.
    VkResult recycle(VkFence fence) const noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        if (!pool_ || !fence) return VK_ERROR_INITIALIZATION_FAILED;
        const auto status = observe(vkGetFenceStatus(device_, fence));
        return status==VK_SUCCESS?resetPool():status;
    }
    // Only after resetting an unsubmitted command buffer, or full retirement.
    VkResult discardUnsubmitted() const noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        return pool_?resetPool():VK_ERROR_INITIALIZATION_FAILED;
    }
    void reset() noexcept {
        if (pool_) vkDestroyDescriptorPool(device_, pool_, nullptr);
        device_ = VK_NULL_HANDLE;
        pool_ = VK_NULL_HANDLE;
        health_=nullptr;
        budget_.initialize({});
    }
private:
    VkResult observe(VkResult r) const noexcept{return health_?health_->observe(r):r;}
    VkResult resetPool() const noexcept {
        if(deviceLost())return VK_ERROR_DEVICE_LOST;
        const auto r=vkResetDescriptorPool(device_,pool_,0);
        if(r==VK_SUCCESS)budget_.recycle();
        return observe(r);
    }
    static const VkDescriptorSetLayoutBinding* find(const RasterProgram& program,
                                                     uint32_t binding) noexcept {
        const auto* spec = program.spec();
        if (!spec) return nullptr;
        for (uint32_t i = 0; i < spec->bindingCount; ++i)
            if (spec->bindings[i].binding == binding) return spec->bindings + i;
        return nullptr;
    }
    VkDevice device_ = VK_NULL_HANDLE;
    VkDescriptorPool pool_ = VK_NULL_HANDLE;
    mutable DescriptorBudget budget_{};
    VulkanQueueHealth* health_=nullptr;
};

} // namespace ambient::melonds::vk
