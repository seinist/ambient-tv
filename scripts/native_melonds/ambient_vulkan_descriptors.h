// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_raster.h"
#include "ambient_ds_descriptor_budget.h"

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
                        uint32_t images) noexcept {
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
        auto result = vkCreateDescriptorPool(device, &ci, nullptr, &pool);
        if (result == VK_SUCCESS) {
            device_ = device;
            pool_ = pool;
            budget_.initialize({sets,uniforms,images});
        }
        return result;
    }
    VkResult allocate(const RasterProgram& program, VkDescriptorSet& result) const noexcept {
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
        const auto status=acquireHandle(result,[&](auto* out){return vkAllocateDescriptorSets(device_, &ai, out);});
        if(status==VK_SUCCESS)(void)budget_.record(request);
        return status;
    }
    bool pressured() const noexcept {return budget_.pressured();}
    bool hasCapacity(DescriptorCounts request) const noexcept{return pool_&&budget_.fits(request);}
    DescriptorCounts used() const noexcept{return budget_.used();}
    bool writeUniform(const RasterProgram& program, VkDescriptorSet set, uint32_t binding,
                      const VkDescriptorBufferInfo& buffer) const noexcept {
        const auto* spec = find(program, binding);
        if (!pool_ || !set || !spec || spec->descriptorType != VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER ||
            spec->descriptorCount != 1 || !buffer.buffer || !buffer.range)
            return false;
        VkWriteDescriptorSet write{};
        write.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        write.dstSet = set;
        write.dstBinding = binding;
        write.descriptorCount = 1;
        write.descriptorType = spec->descriptorType;
        write.pBufferInfo = &buffer;
        vkUpdateDescriptorSets(device_, 1, &write, 0, nullptr);
        return true;
    }
    bool writeImages(const RasterProgram& program, VkDescriptorSet set, uint32_t binding,
                     const VkDescriptorImageInfo* images, uint32_t count) const noexcept {
        const auto* spec = find(program, binding);
        if (!pool_ || !set || !spec || spec->descriptorType != VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER ||
            !images || count != spec->descriptorCount) return false;
        for (uint32_t i = 0; i < count; ++i) {
            const auto& image = images[i];
            if (!image.imageView || !image.sampler ||
                (image.imageLayout != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL &&
                 image.imageLayout != VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL &&
                 image.imageLayout != VK_IMAGE_LAYOUT_GENERAL)) return false;
        }
        VkWriteDescriptorSet write{};
        write.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        write.dstSet = set;
        write.dstBinding = binding;
        write.descriptorCount = count;
        write.descriptorType = spec->descriptorType;
        write.pImageInfo = images;
        vkUpdateDescriptorSets(device_, 1, &write, 0, nullptr);
        return true;
    }
    // Fence must identify the submission which last used this arena.
    // Refuse to recycle descriptors until that submission has retired.
    VkResult recycle(VkFence fence) const noexcept {
        if (!pool_ || !fence) return VK_ERROR_INITIALIZATION_FAILED;
        const auto status = vkGetFenceStatus(device_, fence);
        return status==VK_SUCCESS?resetPool():status;
    }
    // Only after resetting an unsubmitted command buffer, or full retirement.
    VkResult discardUnsubmitted() const noexcept {
        return pool_?resetPool():VK_ERROR_INITIALIZATION_FAILED;
    }
    void reset() noexcept {
        if (pool_) vkDestroyDescriptorPool(device_, pool_, nullptr);
        device_ = VK_NULL_HANDLE;
        pool_ = VK_NULL_HANDLE;
        budget_.initialize({});
    }
private:
    VkResult resetPool() const noexcept {
        const auto r=vkResetDescriptorPool(device_,pool_,0);
        if(r==VK_SUCCESS)budget_.recycle();
        return r;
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
};

} // namespace ambient::melonds::vk
