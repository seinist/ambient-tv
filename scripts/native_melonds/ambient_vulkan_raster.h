// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_vulkan_target.h"
#include "ambient_ds_scene.h"
#include <array>
#include <cstddef>
#include <cstdint>

namespace ambient::melonds::vk {

struct ShaderWords {
    const uint32_t* data;
    size_t bytes;
};
struct RasterSpec {
    const char* name;
    ShaderWords vertex, fragment;
    const VkDescriptorSetLayoutBinding* bindings;
    uint32_t bindingCount;
    const VkVertexInputAttributeDescription* attributes;
    uint32_t attributeCount, stride;
    VkPushConstantRange push;
    uint32_t colorCount;
};

// Immutable per-draw state. The emulation renderer supplies the exact DS
// pass's depth, stencil, blending and attachment masks; never infer these
// from a shader name. VkPipelineCache is caller-owned.
struct RasterState {
    VkPrimitiveTopology topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
    VkPipelineDepthStencilStateCreateInfo depth{};
    std::array<VkPipelineColorBlendAttachmentState, 2> color{};
    std::array<float, 4> blendConstants{};
    bool dynamicBlendConstants = false;
    RasterState() {
        depth.sType = VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO;
        depth.depthCompareOp = VK_COMPARE_OP_ALWAYS;
        depth.maxDepthBounds = 1.0f;
        for (auto& attachment : color) {
            attachment.colorWriteMask = VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT |
                                        VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT;
        }
    }
};

using RasterDrawBindings=DsDrawBindings<VkPipeline,VkBuffer,VkDescriptorSet>;

// Owns shader modules and binding layouts for one native DS program.
// Device, render passes, descriptor pools and created pipelines belong to
// the renderer; release the pipelines/descriptors before resetting this
// object. All operations must run on its externally synchronized render thread.
class RasterProgram {
public:
    RasterProgram() = default;
    RasterProgram(const RasterProgram&) = delete;
    RasterProgram& operator=(const RasterProgram&) = delete;
    ~RasterProgram() { reset(); }
    VkResult initialize(VkDevice device, const RasterSpec& spec, VulkanQueueHealth* health=nullptr) noexcept {
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        auto run=[&](auto&& operation){return health?health->run(operation):operation();};
        if (device_ || !device || !spec.vertex.data || !spec.fragment.data ||
            !spec.vertex.bytes || !spec.fragment.bytes ||
            spec.vertex.bytes % 4 || spec.fragment.bytes % 4 ||
            !spec.attributeCount || !spec.attributes || !spec.stride ||
            spec.colorCount == 0 || spec.colorCount > 2 ||
            (spec.bindingCount && !spec.bindings) ||
            (spec.push.size && (!spec.push.stageFlags || spec.push.size % 4)))
            return VK_ERROR_INITIALIZATION_FAILED;
        device_ = device;
        spec_ = &spec;
        health_ = health;
        VkDescriptorSetLayoutCreateInfo descriptors{};
        descriptors.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
        descriptors.bindingCount = spec.bindingCount;
        descriptors.pBindings = spec.bindings;
        auto result = run([&]{return acquireHandle(descriptors_,[&](auto* out){return vkCreateDescriptorSetLayout(device_, &descriptors, nullptr, out);});});
        if (result != VK_SUCCESS) return fail(result);
        VkPipelineLayoutCreateInfo layout{};
        layout.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
        layout.setLayoutCount = 1;
        layout.pSetLayouts = &descriptors_;
        layout.pushConstantRangeCount = spec.push.size ? 1u : 0u;
        layout.pPushConstantRanges = spec.push.size ? &spec.push : nullptr;
        result = run([&]{return acquireHandle(layout_,[&](auto* out){return vkCreatePipelineLayout(device_, &layout, nullptr, out);});});
        if (result != VK_SUCCESS) return fail(result);
        result = run([&]{return makeShader(spec.vertex, vertex_);});
        if (result != VK_SUCCESS) return fail(result);
        result = run([&]{return makeShader(spec.fragment, fragment_);});
        if (result != VK_SUCCESS) return fail(result);
        return VK_SUCCESS;
    }
    VkResult createPipeline(VkRenderPass pass, uint32_t subpass, const RasterState& state,
                            VkPipelineCache cache, VkPipeline& output, VulkanQueueHealth* health=nullptr) const noexcept {
        if(health_)health=health_;
        if(health&&health->lost())return VK_ERROR_DEVICE_LOST;
        if (!device_ || !pass || !layout_ || output) return VK_ERROR_INITIALIZATION_FAILED;
        const auto& spec = *spec_;
        VkPipelineShaderStageCreateInfo stages[2]{};
        stages[0].sType = stages[1].sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
        stages[0].stage = VK_SHADER_STAGE_VERTEX_BIT;
        stages[1].stage = VK_SHADER_STAGE_FRAGMENT_BIT;
        stages[0].module = vertex_;
        stages[1].module = fragment_;
        stages[0].pName = stages[1].pName = "main";
        VkVertexInputBindingDescription binding{0, spec.stride, VK_VERTEX_INPUT_RATE_VERTEX};
        VkPipelineVertexInputStateCreateInfo vertex{};
        vertex.sType = VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO;
        vertex.vertexBindingDescriptionCount = 1;
        vertex.pVertexBindingDescriptions = &binding;
        vertex.vertexAttributeDescriptionCount = spec.attributeCount;
        vertex.pVertexAttributeDescriptions = spec.attributes;
        VkPipelineInputAssemblyStateCreateInfo assembly{};
        assembly.sType = VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO;
        assembly.topology = state.topology;
        VkPipelineViewportStateCreateInfo viewport{};
        viewport.sType = VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO;
        viewport.viewportCount = viewport.scissorCount = 1;
        VkPipelineRasterizationStateCreateInfo raster{};
        raster.sType = VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO;
        raster.polygonMode = VK_POLYGON_MODE_FILL;
        raster.cullMode = VK_CULL_MODE_NONE;
        raster.frontFace = VK_FRONT_FACE_COUNTER_CLOCKWISE;
        raster.lineWidth = 1.0f;
        VkPipelineMultisampleStateCreateInfo samples{};
        samples.sType = VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO;
        samples.rasterizationSamples = VK_SAMPLE_COUNT_1_BIT;
        VkPipelineColorBlendStateCreateInfo blend{};
        blend.sType = VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO;
        blend.attachmentCount = spec.colorCount;
        blend.pAttachments = state.color.data();
        for (unsigned i = 0; i < 4; ++i) blend.blendConstants[i] = state.blendConstants[i];
        const VkDynamicState dynamicStates[] = {VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR,
            VK_DYNAMIC_STATE_STENCIL_COMPARE_MASK, VK_DYNAMIC_STATE_STENCIL_WRITE_MASK,
            VK_DYNAMIC_STATE_STENCIL_REFERENCE, VK_DYNAMIC_STATE_BLEND_CONSTANTS};
        VkPipelineDynamicStateCreateInfo dynamic{};
        dynamic.sType = VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO;
        dynamic.dynamicStateCount = uint32_t(sizeof(dynamicStates) / sizeof(*dynamicStates)) - uint32_t(!state.dynamicBlendConstants);
        dynamic.pDynamicStates = dynamicStates;
        VkGraphicsPipelineCreateInfo info{};
        info.sType = VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO;
        info.stageCount = 2;
        info.pStages = stages;
        info.pVertexInputState = &vertex;
        info.pInputAssemblyState = &assembly;
        info.pViewportState = &viewport;
        info.pRasterizationState = &raster;
        info.pMultisampleState = &samples;
        info.pDepthStencilState = &state.depth;
        info.pColorBlendState = &blend;
        info.pDynamicState = &dynamic;
        info.layout = layout_;
        info.renderPass = pass;
        info.subpass = subpass;
        VkPipeline pipeline = VK_NULL_HANDLE;
        // Graphics pipeline creation may return a valid partial handle on
        // failure. Retain the raw result and destroy any unpublished handle,
        // including a successful creation racing shared device loss.
        const auto raw=health&&health->lost()?VK_ERROR_DEVICE_LOST:
            vkCreateGraphicsPipelines(device_,cache,1,&info,nullptr,&pipeline);
        const auto result=health?health->observe(raw):raw;
        if(result!=VK_SUCCESS||!pipeline){
            if(pipeline)vkDestroyPipeline(device_,pipeline,nullptr);
            return result==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:result;
        }
        output=pipeline;
        return VK_SUCCESS;
    }
    // Record a DS draw into the caller's active compatible render pass.
    // The caller owns buffer/image hazards, descriptor lifetime and target
    // transitions. This function never submits or waits on the core's queue.
    // Optional bindings are scoped to one uninterrupted recording with
    // unchanged viewport/scissor; all other callers retain the full path.
    bool record(VkCommandBuffer cmd, VkPipeline pipeline, VkDescriptorSet set,
                VkBuffer vertices, VkDeviceSize vertexOffset,
                VkBuffer indices, VkDeviceSize indexOffset,
                uint32_t count, const VkViewport& viewport, const VkRect2D& scissor,
                const void* push, uint32_t pushBytes,
                uint32_t stencilCompare = 0xff, uint32_t stencilWrite = 0xff,
                uint32_t stencilReference = 0, RasterDrawBindings* bindings = nullptr,
                uint32_t firstIndex = 0) const noexcept {
        if (health_&&health_->lost())return false;
        if (!spec_ || !layout_ || !cmd || !pipeline || !vertices || !count ||
            (spec_->bindingCount && !set) || pushBytes != spec_->push.size ||
            (pushBytes && !push) || !(viewport.width > 0) || !(viewport.height > 0) ||
            !scissor.extent.width || !scissor.extent.height ||
            (indices && (indexOffset % sizeof(uint16_t)||firstIndex>UINT32_MAX-count)) ||
            (!indices && firstIndex)) return false;
        const auto changes=bindings?bindings->admit({pipeline,vertices,indices,vertexOffset,indexOffset,
            set,stencilCompare,stencilWrite,stencilReference}):
            RasterDrawBindings::Changes{true,true,true,true,true,true,true};
        // A terminal loss invalidates the entire recording, including the binding ledger.
        const auto live=[&]{return !health_||!health_->lost();};
        if(changes.pipeline){
            if(!live())return false;
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            if(!live())return false;
            vkCmdSetViewport(cmd, 0, 1, &viewport);
            if(!live())return false;
            vkCmdSetScissor(cmd, 0, 1, &scissor);
        }
        if(changes.compare){if(!live())return false;vkCmdSetStencilCompareMask(cmd, VK_STENCIL_FACE_FRONT_AND_BACK, stencilCompare);}
        if(changes.write){if(!live())return false;vkCmdSetStencilWriteMask(cmd, VK_STENCIL_FACE_FRONT_AND_BACK, stencilWrite);}
        if(changes.reference){if(!live())return false;vkCmdSetStencilReference(cmd, VK_STENCIL_FACE_FRONT_AND_BACK, stencilReference);}
        if(changes.vertex){if(!live())return false;vkCmdBindVertexBuffers(cmd, 0, 1, &vertices, &vertexOffset);}
        if (spec_->bindingCount&&changes.descriptor){
            if(!live())return false;
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout_, 0, 1, &set, 0, nullptr);
        }
        if (pushBytes){
            if(!live())return false;
            vkCmdPushConstants(cmd, layout_, spec_->push.stageFlags, spec_->push.offset, pushBytes, push);
        }
        if (indices) {
            if(changes.index){if(!live())return false;vkCmdBindIndexBuffer(cmd, indices, indexOffset, VK_INDEX_TYPE_UINT16);}
            if(!live())return false;
            vkCmdDrawIndexed(cmd, count, 1, firstIndex, 0, 0);
        } else {
            if(!live())return false;
            vkCmdDraw(cmd, count, 1, 0, 0);
        }
        return live();
    }
    bool deviceLost() const noexcept{return health_&&health_->lost();}
    VkPipelineLayout layout() const noexcept { return layout_; }
    VkDescriptorSetLayout descriptorLayout() const noexcept { return descriptors_; }
    const RasterSpec* spec() const noexcept { return spec_; }
    void reset() noexcept {
        if (!device_) return;
        if (fragment_) vkDestroyShaderModule(device_, fragment_, nullptr);
        if (vertex_) vkDestroyShaderModule(device_, vertex_, nullptr);
        if (layout_) vkDestroyPipelineLayout(device_, layout_, nullptr);
        if (descriptors_) vkDestroyDescriptorSetLayout(device_, descriptors_, nullptr);
        device_ = VK_NULL_HANDLE;
        spec_ = nullptr;
        health_ = nullptr;
        fragment_ = vertex_ = VK_NULL_HANDLE;
        layout_ = VK_NULL_HANDLE;
        descriptors_ = VK_NULL_HANDLE;
    }
private:
    VkResult fail(VkResult result) noexcept { reset(); return result; }
    VkResult makeShader(ShaderWords words, VkShaderModule& module) noexcept {
        VkShaderModuleCreateInfo info{};
        info.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
        info.codeSize = words.bytes;
        info.pCode = words.data;
        return acquireHandle(module,[&](auto* out){return vkCreateShaderModule(device_, &info, nullptr, out);});
    }
    VulkanQueueHealth* health_=nullptr;
    VkDevice device_ = VK_NULL_HANDLE;
    const RasterSpec* spec_ = nullptr; // generated static lifetime
    VkDescriptorSetLayout descriptors_ = VK_NULL_HANDLE;
    VkPipelineLayout layout_ = VK_NULL_HANDLE;
    VkShaderModule vertex_ = VK_NULL_HANDLE, fragment_ = VK_NULL_HANDLE;
};
} // namespace ambient::melonds::vk
