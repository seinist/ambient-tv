// SPDX-License-Identifier: GPL-3.0-or-later
#include "raster_abi.h"
#include "ambient_vulkan_target.h"
#include "ambient_vulkan_descriptors.h"
#include "ambient_ds_geometry.h"
#include "ambient_vulkan_scene.h"
#include "ambient_vulkan_scene_final.h"
#include "ambient_vulkan_3d_target.h"
#include "ambient_vulkan_2d.h"
#include "ambient_vulkan_capture_targets.h"
#include "ambient_vulkan_2d_targets.h"
#include "ambient_vulkan_2d_inputs.h"
#include "ambient_vulkan_aux_inputs.h"
#include "ambient_vulkan_display_target.h"
#include "ambient_vulkan_retro_ring.h"
#include "ambient_vulkan_retro_negotiation.h"
#include "ambient_vulkan_presentation.h"
#include <libretro_vulkan.h>
#include "ambient_vulkan_texture_cache.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>

using namespace ambient::melonds::vk;
static void check(VkResult r, const char* label) {
    if (r != VK_SUCCESS) { std::fprintf(stderr, "%s: %d\n", label, int(r)); std::exit(1); }
}
static void require(bool b, const char* label) {
    if (!b) { std::fprintf(stderr, "%s\n", label); std::exit(1); }
}
// Fault injection: a failed Vulkan operation can leave its output undefined.
static void testAcquireHandle() {
    const VkResult failures[]{VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_OUT_OF_DEVICE_MEMORY,
        VK_ERROR_DEVICE_LOST,VK_ERROR_MEMORY_MAP_FAILED,VK_ERROR_INITIALIZATION_FAILED,
        VK_ERROR_OUT_OF_POOL_MEMORY};
    int oldObject=1,newObject=2;
    for(const auto error:failures)for(unsigned i=0;i<256;++i){
        uint64_t owned=i,created=0x10000u+i;
        require(acquireHandle(owned,[&](auto* out){*out=created;return error;})==error&&owned==i,
                "failed integer handle acquisition changed ownership");
        require(acquireHandle(owned,[&](auto* out){*out=created;return VK_SUCCESS;})==VK_SUCCESS&&owned==created,
                "successful integer handle acquisition did not commit");
        void* mapped=(i&1)?static_cast<void*>(&oldObject):nullptr;
        const auto before=mapped;
        require(acquireHandle(mapped,[&](auto* out){*out=&newObject;return error;})==error&&mapped==before,
                "failed pointer acquisition changed ownership");
        require(acquireHandle(mapped,[&](auto* out){*out=&newObject;return VK_SUCCESS;})==VK_SUCCESS&&mapped==&newObject,
                "successful pointer acquisition did not commit");
    }
    std::puts("PASS 6144 Vulkan handle acquisition fault-injection assertions");
}
// Execute the actual translated clear shader, not a stand-in. Verify both
// DS color and attribute attachments by transfer readback after the fence.
static void executeClear(VkPhysicalDevice physical, VkDevice device, uint32_t family, unsigned effect=0) {
    constexpr VkExtent2D extent{8,8};
    constexpr VkDeviceSize pixels = extent.width * extent.height * 4;
    constexpr VkDeviceSize uniformOffset = 256, readOffset = 1536;
    constexpr VkDeviceSize bufferBytes = readOffset + 2*pixels;
    RasterImage color, attr, depth;
    const auto usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                       VK_IMAGE_USAGE_SAMPLED_BIT;
    check(color.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,usage,VK_IMAGE_ASPECT_COLOR_BIT), "color image");
    check(attr.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,usage,VK_IMAGE_ASPECT_COLOR_BIT), "attribute image");
    check(depth.initialize(physical,device,VK_FORMAT_D24_UNORM_S8_UINT,extent,1,
          VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
          VK_IMAGE_ASPECT_DEPTH_BIT), "depth image");
    VkImageView depthAttachment{};
    check(depth.layerView(0,VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT,depthAttachment), "depth attachment");
    TargetAttachment colors[2]{};
    for (unsigned i=0;i<2;++i) {
        colors[i].view = i ? attr.view() : color.view();
        colors[i].format = VK_FORMAT_R8G8B8A8_UNORM;
        colors[i].load = VK_ATTACHMENT_LOAD_OP_CLEAR;
        colors[i].initial = VK_IMAGE_LAYOUT_UNDEFINED;
    }
    TargetAttachment depthSpec{};
    depthSpec.view = depthAttachment;
    depthSpec.format = VK_FORMAT_D24_UNORM_S8_UINT;
    depthSpec.load = depthSpec.stencilLoad = VK_ATTACHMENT_LOAD_OP_CLEAR;
    depthSpec.stencilStore = VK_ATTACHMENT_STORE_OP_STORE;
    depthSpec.initial = VK_IMAGE_LAYOUT_UNDEFINED;
    depthSpec.final = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
    RasterTarget target;
    check(target.initialize(device,extent,colors,2,&depthSpec), "clear framebuffer");
    SceneRaster scene;
    check(scene.initialize(device,target.pass(),VK_NULL_HANDLE,generated::clear,
          generated::zbuffer,generated::wbuffer,&generated::clear_bitmap),"DS clear scene");
    SceneFinalPass finalPass;
    check(finalPass.initialize(device,VK_NULL_HANDLE,extent,color.view(),VK_FORMAT_R8G8B8A8_UNORM,
          generated::edge,generated::fog),"DS final target");
    DescriptorArena arena;
    check(arena.initialize(device,2,2,4),"DS final descriptors");
    VkSamplerCreateInfo si{};
    si.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
    si.magFilter=si.minFilter=VK_FILTER_NEAREST;
    si.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;
    si.addressModeU=si.addressModeV=si.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    VkSampler sampler{};
    check(vkCreateSampler(device,&si,nullptr,&sampler),"DS final sampler");
    VkBufferCreateInfo bc{};
    bc.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bc.size = bufferBytes;
    bc.usage = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
    bc.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    VkBuffer buffer{};
    check(vkCreateBuffer(device,&bc,nullptr,&buffer), "buffer");
    VkMemoryRequirements requirements{};
    vkGetBufferMemoryRequirements(device,buffer,&requirements);
    VkMemoryAllocateInfo ai{};
    ai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    ai.allocationSize = requirements.size;
    require(memoryType(physical,requirements.memoryTypeBits,
                       VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                       ai.memoryTypeIndex), "coherent host memory");
    VkDeviceMemory memory{};
    check(vkAllocateMemory(device,&ai,nullptr,&memory), "buffer memory");
    check(vkBindBufferMemory(device,buffer,memory,0), "bind buffer");
    void* mapped=nullptr;
    check(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&mapped), "map buffer");
    const float vertices[]{-1,-1, 1,-1, -1,1, -1,1, 1,-1, 1,1};
    std::memcpy(mapped,vertices,sizeof(vertices));
    ambient::melonds::DsShaderConfig config{};
    config.screen[0]=extent.width;config.screen[1]=extent.height;
    config.display=effect==1?0xa0u:effect==2?0xe0u:0u;
    config.fogColor[1]=1.0f;config.fogColor[3]=0.5f;
    for(auto& d:config.fogDensity)d[0]=1.0f;
    std::memcpy(static_cast<uint8_t*>(mapped)+uniformOffset,&config,sizeof(config));
    VkDescriptorBufferInfo uniform{buffer,uniformOffset,sizeof(config)};
    VkCommandPoolCreateInfo poolInfo{};
    poolInfo.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    poolInfo.queueFamilyIndex = family;
    VkCommandPool pool{};
    check(vkCreateCommandPool(device,&poolInfo,nullptr,&pool), "command pool");
    VkCommandBufferAllocateInfo alloc{};
    alloc.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    alloc.commandPool = pool;
    alloc.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    alloc.commandBufferCount = 1;
    VkCommandBuffer cmd{};
    check(vkAllocateCommandBuffers(device,&alloc,&cmd), "command buffer");
    VkCommandBufferBeginInfo begin{};
    begin.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    check(vkBeginCommandBuffer(cmd,&begin), "begin commands");
    VkClearValue clears[3]{};
    clears[2].depthStencil = {1.0f,0};
    require(target.begin(cmd,clears,3), "begin render target");
    const VkViewport viewport{0,0,float(extent.width),float(extent.height),0,1};
    const VkRect2D rect{{0,0},extent};
    const uint32_t attr1=31u|(15u<<5)|(7u<<10)|(1u<<15)|(31u<<16)|(21u<<24);
    check(scene.recordClear(cmd,config.display,attr1,0x1fffu,buffer,0,viewport,rect),
          "record DS plane clear");
    vkCmdEndRenderPass(cmd);
    check(finalPass.record(cmd,config.display,config,arena,uniform,color,attr,depth,sampler,buffer,0),
          "record DS edge/fog passes");
    VkImageMemoryBarrier barriers[2]{};
    for (unsigned i=0;i<2;++i) {
        auto& b = barriers[i];
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | (effect && i ? VK_ACCESS_SHADER_READ_BIT : 0);
        b.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        b.oldLayout = effect && i ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        b.newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.image = i ? attr.image() : color.image();
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
    }
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                         VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,2,barriers);
    for (unsigned i=0;i<2;++i) {
        VkBufferImageCopy copy{};
        copy.bufferOffset = readOffset + i*pixels;
        copy.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        copy.imageExtent = {extent.width,extent.height,1};
        vkCmdCopyImageToBuffer(cmd,i ? attr.image() : color.image(),
                              VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
    }
    VkBufferMemoryBarrier host{};
    host.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
    host.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex = host.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    host.buffer = buffer;
    host.offset = readOffset;
    host.size = 2*pixels;
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
                         0,0,nullptr,1,&host,0,nullptr);
    check(vkEndCommandBuffer(cmd), "end commands");
    VkQueue queue{};
    vkGetDeviceQueue(device,family,0,&queue);
    VkFenceCreateInfo fenceInfo{};
    fenceInfo.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    VkFence fence{};
    check(vkCreateFence(device,&fenceInfo,nullptr,&fence), "draw fence");
    VkSubmitInfo submit{};
    submit.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &cmd;
    check(vkQueueSubmit(queue,1,&submit,fence), "submit clear");
    check(vkWaitForFences(device,1,&fence,VK_TRUE,10000000000ull), "retire clear");
    const auto* bytes = static_cast<const uint8_t*>(mapped) + readOffset;
    int expected[2][4]{{255,123,58,255},{85,0,255,255}};
    if(effect){
        expected[0][3]=128;
        if(effect==1){expected[0][0]=0;expected[0][1]=255;expected[0][2]=0;}
    }
    for (unsigned i=0;i<2;++i) for (unsigned pixel=0;pixel<extent.width*extent.height;++pixel)
        for (unsigned ch=0;ch<4;++ch)
            require(std::abs(int(bytes[i*pixels+pixel*4+ch])-expected[i][ch])<=1,
                    "DS clear color/attribute mismatch");
    vkDestroyFence(device,fence,nullptr);
    vkDestroyCommandPool(device,pool,nullptr);
    vkUnmapMemory(device,memory);
    vkDestroyBuffer(device,buffer,nullptr);
    vkFreeMemory(device,memory,nullptr);
    arena.reset();
    finalPass.reset();
    scene.reset();
    vkDestroySampler(device,sampler,nullptr);
    target.reset();
    vkDestroyImageView(device,depthAttachment,nullptr);
    std::printf("PASS actual DS clear and final-pass readback (effect %u)\n",effect);
}

static void executeScene(VkPhysicalDevice physical, VkDevice device, uint32_t family, bool wbuffer,bool descriptorSwitch=false) {
    constexpr VkExtent2D extent{8,8};
    constexpr VkDeviceSize pixels = extent.width * extent.height * 4;
    constexpr VkDeviceSize vertexOffset=1280,indexOffset=1792,rectOffset=1920,readOffset=2048;
    constexpr VkDeviceSize bufferBytes = readOffset + 2*pixels;
    Scene3DTarget target;
    check(target.initialize(physical,device,VK_NULL_HANDLE,extent,generated::clear,
          generated::clear_bitmap,generated::zbuffer,generated::wbuffer,generated::edge,generated::fog),
          "owned DS 3D targets");
    require(target.allocationBytes()>0&&!target.ready(),"uninitialized DS output exposed");
    const auto& color=target.color();
    const auto& attr=target.attributes();
    TextureUploadArena uploads;
    check(uploads.initialize(physical,device,4096),"DS upload arena");
    check(uploads.begin(),"begin DS upload arena");
    TextureArrayPool texturePool;
    require(texturePool.initialize(physical,device),"DS texture array pool");
    VulkanTexcacheLoader loader{&texturePool};
    RasterImage capture128,capture256;
    const auto sampleUsage=VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    check(capture128.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{1,1},1,
          sampleUsage,VK_IMAGE_ASPECT_COLOR_BIT,true),"128 capture array");
    check(capture256.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{1,1},1,
          sampleUsage,VK_IMAGE_ASPECT_COLOR_BIT,true),"256 capture array");
    VkBufferCreateInfo bc{};
    bc.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bc.size = bufferBytes;
    bc.usage = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT |
               VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    bc.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    VkBuffer buffer{};
    check(vkCreateBuffer(device,&bc,nullptr,&buffer), "buffer");
    VkMemoryRequirements requirements{};
    vkGetBufferMemoryRequirements(device,buffer,&requirements);
    VkMemoryAllocateInfo ai{};
    ai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    ai.allocationSize = requirements.size;
    require(memoryType(physical,requirements.memoryTypeBits,
                       VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                       ai.memoryTypeIndex), "coherent host memory");
    VkDeviceMemory memory{};
    check(vkAllocateMemory(device,&ai,nullptr,&memory), "buffer memory");
    check(vkBindBufferMemory(device,buffer,memory,0), "bind buffer");
    void* mapped=nullptr;
    check(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&mapped), "map buffer");
    // Real upstream std140 layout and the shared seven-word polygon ABI.
    ambient::melonds::DsShaderConfig config{};
    config.screen[0]=extent.width;config.screen[1]=extent.height;
    config.display=0x88;
    std::memcpy(mapped,&config,sizeof(config));
    struct Vertex {
        int32_t FinalPosition[2]{},HiresPosition[2]{},FinalColor[3]{};
        int16_t TexCoords[2]{};
    };
    struct Polygon {
        Vertex* Vertices[10]{};
        uint32_t NumVertices=4,Attr=0,TexParam=0;
        int32_t FinalZ[10]{},FinalW[10]{};
        bool WBuffer=false,FacingView=true,IsShadowMask=false,Translucent=false,IsShadow=false;
        int Type=0;
    };
    Vertex v[4]{};
    Polygon p{};
    p.WBuffer=wbuffer;
    for(unsigned i=0;i<4;++i){
        v[i].FinalPosition[0]=(i==1||i==2)?int(extent.width):0;
        v[i].FinalPosition[1]=(i>=2)?int(extent.height):0;
        p.Vertices[i]=&v[i];p.FinalW[i]=32768;
    }
    ambient::melonds::DsPolygonDraw draws[4]{};
    auto* dst=static_cast<uint8_t*>(mapped);
    auto* packedVertices=reinterpret_cast<uint32_t*>(dst+vertexOffset);
    auto* packedIndices=reinterpret_cast<uint16_t*>(dst+indexOffset);
    unsigned vertexBase=0,indexBase=0;
    for(unsigned n=0;n<4;++n) {
        const unsigned id=n==0?3:n==1?5:4;
        const unsigned alpha=n<2?31:15;
        p.Attr=(id<<24)|(alpha<<16);p.Translucent=n>=2;
        p.TexParam=n==0?(7u<<26):0u;
        if(descriptorSwitch&&n<2){p.Attr|=1u<<14;p.TexParam=7u<<26;}
        for(unsigned j=0;j<4;++j){
            p.FinalZ[j]=n==0?0x400000:n==1?0x800000:n==2?0x200000:0x100000;
            v[j].FinalColor[0]=n==0?510:0;
            v[j].FinalColor[1]=(n==0||n==1||n==3)?510:0;
            v[j].FinalColor[2]=(n==0||n==2)?510:0;
            if(descriptorSwitch&&n<2){
                p.FinalZ[j]=n?0x200000:0x400000;
                v[j].FinalColor[0]=v[j].FinalColor[1]=v[j].FinalColor[2]=510;
            }
            v[j].TexCoords[0]=int16_t(v[j].FinalPosition[0]*16);
            v[j].TexCoords[1]=int16_t(v[j].FinalPosition[1]*16);
        }
        ambient::melonds::PackedPolygon packed;
        require(ambient::melonds::packPolygon(p,1,false,(n==0||(descriptorSwitch&&n==1))?0xffff0000u:0xffffffffu,packed),"pack actual DS polygon");
        uint16_t edges[20]{};
        require(ambient::melonds::appendPolygon(packed,packedVertices+vertexBase*7,
                16-vertexBase,packedIndices+indexBase,24-indexBase,edges,20,vertexBase),
                "append actual DS polygon");
        draws[n].firstIndex=indexBase;draws[n].indexCount=packed.indexCount;
        draws[n].attr=p.Attr;draws[n].translucent=p.Translucent;
        draws[n].renderKey=ambient::melonds::polygonRenderKey(p,true);
        if(descriptorSwitch&&n<2)draws[n].texture=n+1;
        vertexBase+=packed.vertexCount;indexBase+=packed.indexCount;
    }
    const float rectVertices[]{-1,-1, 1,-1, -1,1, -1,1, 1,-1, 1,1};
    std::memcpy(dst+rectOffset,rectVertices,sizeof(rectVertices));
    VkSamplerCreateInfo si{};
    si.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
    si.magFilter=si.minFilter=VK_FILTER_NEAREST;
    si.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;
    si.addressModeU=si.addressModeV=si.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    VkSampler sampler{};
    check(vkCreateSampler(device,&si,nullptr,&sampler),"scene sampler");
    DescriptorArena arena;
    check(arena.initialize(device,descriptorSwitch?4:3,descriptorSwitch?4:3,
          descriptorSwitch?10:7),"scene descriptors");
    VkDescriptorSet set{},secondSet{};
    const auto& program=target.scene().polygonProgram(wbuffer);
    check(arena.allocate(program,set),"scene descriptor set");
    require(arena.used().sets==1&&arena.used().uniforms==1&&arena.used().images==3,
            "descriptor usage did not match actual polygon layout");
    if(!descriptorSwitch)require(!arena.hasCapacity({0,0,5}),"image descriptor limit ignored");
    VkDescriptorBufferInfo uniform{buffer,0,sizeof(config)};
    require(arena.writeUniform(program,set,0,uniform),"3D config binding");
    VkCommandPoolCreateInfo poolInfo{};
    poolInfo.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    poolInfo.queueFamilyIndex = family;
    VkCommandPool pool{};
    check(vkCreateCommandPool(device,&poolInfo,nullptr,&pool), "command pool");
    VkCommandBufferAllocateInfo alloc{};
    alloc.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    alloc.commandPool = pool;
    alloc.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    alloc.commandBufferCount = 1;
    VkCommandBuffer cmd{};
    check(vkAllocateCommandBuffers(device,&alloc,&cmd), "command buffer");
    VkCommandBufferBeginInfo begin{};
    begin.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    check(vkBeginCommandBuffer(cmd,&begin), "begin commands");
    require(texturePool.beginFrame(cmd,uploads),"begin DS texture uploads");
    const auto handle=loader.GenerateTexture(8,8,2);
    require(handle!=0,"allocate DS integer texture array");
    uint32_t texels[64]{};
    // Original decoded RGB6A5 little-endian word: red=63, alpha=31.
    for(auto& texel:texels)texel=0x1f00003f;
    loader.UploadTexture(handle,8,8,0,texels);
    // Re-upload the same layer before drawing to exercise write-after-write
    // ordering and reuse of the persistent array image.
    for(auto& texel:texels)texel=0x1f00003f;
    loader.UploadTexture(handle,8,8,0,texels);
    require(!texturePool.view(handle),"pending upload exposed as a shader-ready array");
    uint32_t secondHandle=0;
    if(descriptorSwitch){
        secondHandle=loader.GenerateTexture(8,8,1);
        require(secondHandle&&secondHandle!=handle,"allocate independent green texture");
        for(auto& texel:texels)texel=0x1f003f00;
        loader.UploadTexture(secondHandle,8,8,0,texels);
    }
    check(texturePool.status(),"DS decoded texture uploads");
    require(uploads.used()==(descriptorSwitch?768u:512u)&&texturePool.allocatedBytes()>=512,"DS upload accounting");
    texturePool.endFrame();
    check(uploads.flush(),"flush DS uploads");
    const VkImageView views[]{texturePool.view(handle),capture128.view(),capture256.view()};
    for(unsigned i=0;i<3;++i){
        VkDescriptorImageInfo image{sampler,views[i],VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        require(arena.writeImages(program,set,1+i,&image,1),"3D texture binding");
    }
    if(descriptorSwitch){
        check(arena.allocate(program,secondSet),"second scene descriptor set");
        require(arena.writeUniform(program,secondSet,0,uniform),"second scene config binding");
        for(unsigned i=0;i<3;++i){
            VkDescriptorImageInfo image{sampler,i?views[i]:texturePool.view(secondHandle),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
            require(arena.writeImages(program,secondSet,1+i,&image,1),"second scene texture binding");
        }
        require(!arena.hasCapacity({0,0,5}),"second scene image descriptor limit ignored");
    }
    const VkImage textures[]{capture128.image(),capture256.image()};
    for(auto image:textures){
        VkImageMemoryBarrier transition{};
        transition.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        transition.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        transition.oldLayout=VK_IMAGE_LAYOUT_UNDEFINED;
        transition.newLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        transition.srcQueueFamilyIndex=transition.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        transition.image=image;
        transition.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,
            0,0,nullptr,0,nullptr,1,&transition);
        VkClearColorValue zero{};
        vkCmdClearColorImage(cmd,image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&zero,1,&transition.subresourceRange);
        transition.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        transition.dstAccessMask=VK_ACCESS_SHADER_READ_BIT;
        transition.oldLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        transition.newLayout=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            0,0,nullptr,0,nullptr,1,&transition);
    }
    auto resolve=[&](const ambient::melonds::DsDrawPacket& packet,const RasterProgram&){
        return descriptorSwitch&&packet.texture==2?secondSet:set;
    };
    auto empty=config;empty.display=0;
    check(target.record(cmd,empty,0x1f0000,0x7fff,false,nullptr,0,0,
          VK_NULL_HANDLE,0,VK_NULL_HANDLE,0,buffer,rectOffset,VK_NULL_HANDLE,
          arena,uniform,sampler,resolve),"record empty DS scene");
    require(target.ready(),"empty frame not sampleable");
    for(unsigned frame=0;frame<2;++frame){
        check(target.record(cmd,config,0x1f0000,0x7fff,wbuffer,draws,descriptorSwitch?2:4,indexBase,buffer,vertexOffset,
              buffer,indexOffset,buffer,rectOffset,VK_NULL_HANDLE,arena,uniform,sampler,resolve),
              "record owned DS polygon scene with fog");
        require(target.ready(),"completed scene not sampleable");
    }
    require(target.scene().pipelineCount()==(descriptorSwitch?1u:2u),"polygon IDs or repeated frames created extra pipelines");
    VkImageMemoryBarrier barriers[2]{};
    for (unsigned i=0;i<2;++i) {
        auto& b = barriers[i];
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT|VK_ACCESS_SHADER_READ_BIT;
        b.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        b.oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        b.newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.image = i ? attr.image() : color.image();
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
    }
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                         VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,2,barriers);
    for (unsigned i=0;i<2;++i) {
        VkBufferImageCopy copy{};
        copy.bufferOffset = readOffset + i*pixels;
        copy.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        copy.imageExtent = {extent.width,extent.height,1};
        vkCmdCopyImageToBuffer(cmd,i ? attr.image() : color.image(),
                              VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
    }
    VkBufferMemoryBarrier host{};
    host.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
    host.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex = host.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    host.buffer = buffer;
    host.offset = readOffset;
    host.size = 2*pixels;
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
                         0,0,nullptr,1,&host,0,nullptr);
    check(vkEndCommandBuffer(cmd), "end commands");
    VkQueue queue{};
    vkGetDeviceQueue(device,family,0,&queue);
    VkFenceCreateInfo fenceInfo{};
    fenceInfo.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    VkFence fence{};
    check(vkCreateFence(device,&fenceInfo,nullptr,&fence), "draw fence");
    VkSubmitInfo submit{};
    submit.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &cmd;
    check(vkQueueSubmit(queue,1,&submit,fence), "submit clear");
    require(uploads.submitted(fence),"retain upload arena until fence");
    check(vkWaitForFences(device,1,&fence,VK_TRUE,10000000000ull), "retire clear");
    const auto* bytes = static_cast<const uint8_t*>(mapped) + readOffset;
    int expected[2][4]{{132,0,123,255},{12,0,0,255}};
    if(descriptorSwitch){expected[0][0]=expected[0][2]=0;expected[0][1]=255;expected[1][0]=20;}
    for (unsigned i=0;i<2;++i) for (unsigned pixel=0;pixel<extent.width*extent.height;++pixel)
        for (unsigned ch=0;ch<4;++ch)
            require(std::abs(int(bytes[i*pixels+pixel*4+ch])-expected[i][ch])<=1,
                    "DS polygon depth, translucency or same-ID stencil mismatch");
    check(uploads.begin(),"retire and reuse DS upload arena");
    require(uploads.used()==0&&uploads.discard(),"reset DS upload cursor");
    check(arena.recycle(fence),"retire 3D descriptors");
    require(arena.used().sets==0&&arena.used().uniforms==0&&arena.used().images==0,
            "retired descriptor counters were not reset");
    arena.reset();
    vkDestroyFence(device,fence,nullptr);
    vkDestroyCommandPool(device,pool,nullptr);
    vkUnmapMemory(device,memory);
    vkDestroyBuffer(device,buffer,nullptr);
    vkFreeMemory(device,memory,nullptr);
    if(secondHandle)loader.DeleteTexture(secondHandle);
    loader.DeleteTexture(handle);
    require(!texturePool.view(handle),"retired DS texture handle reused");
    texturePool.reset();
    vkDestroySampler(device,sampler,nullptr);
    target.invalidateRecording();
    require(!target.ready(),"invalidated scene still sampleable");
    target.reset();
    std::printf("PASS actual DS %s %s\n",wbuffer?"W-buffer":"Z-buffer",
        descriptorSwitch?"same-pipeline descriptor/index switch":"textured polygon depth, translucency, same-ID stencil and cached variants");
}

// Exercise the real two-screen final compositor including brightness,
// per-scanline screen swap, array layer targets and bound texture/UBO ABI.
static void executeDisplay(VkPhysicalDevice physical, VkDevice device, uint32_t family) {
    constexpr VkExtent2D extent{256,192};
    constexpr VkDeviceSize pixels = extent.width*extent.height*4;
    constexpr VkDeviceSize readOffset=0;
    RasterImage mainImage, subImage;
    DsAuxInputs aux;
    const auto inputUsage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    check(mainImage.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,inputUsage,
                               VK_IMAGE_ASPECT_COLOR_BIT), "main display image");
    check(subImage.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,inputUsage,
                              VK_IMAGE_ASPECT_COLOR_BIT), "sub display image");
    check(aux.initialize(physical,device),"two-layer raw auxiliary image");
    DisplayTarget target;
    check(target.initialize(physical,device,VK_NULL_HANDLE,1,generated::display),"owned display target");
    require(!target.view()&&target.beginFrame()&&!target.beginFrame(),"display frame state");
    TextureUploadArena upload;
    check(upload.initialize(physical,device,2*1024*1024,VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|
          VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT),"display uploads");
    check(upload.begin(),"display upload begin");
    VkDeviceSize vertexOffset{},reusedOffset{};
    check(upload.appendClipQuad(vertexOffset),"display rectangle");
    const auto rectangleBytes=upload.used();
    check(upload.appendClipQuad(reusedOffset),"reuse display rectangle");
    require(vertexOffset==reusedOffset&&upload.used()==rectangleBytes,"display quad allocated twice");
    VkBufferCreateInfo bc{};
    bc.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bc.size = readOffset + 2*pixels;
    bc.usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    bc.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    VkBuffer buffer{};
    check(vkCreateBuffer(device,&bc,nullptr,&buffer), "display buffer");
    VkMemoryRequirements requirements{};
    vkGetBufferMemoryRequirements(device,buffer,&requirements);
    VkMemoryAllocateInfo ai{};
    ai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    ai.allocationSize = requirements.size;
    require(memoryType(physical,requirements.memoryTypeBits,
                       VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                       ai.memoryTypeIndex), "display coherent memory");
    VkDeviceMemory memory{};
    check(vkAllocateMemory(device,&ai,nullptr,&memory), "display buffer memory");
    check(vkBindBufferMemory(device,buffer,memory,0), "bind display buffer");
    void* mapped=nullptr;
    check(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&mapped), "map display buffer");
    ambient::melonds::DsDisplayConfig config{};
    ambient::melonds::configureDisplay(config,{1u<<16,1u<<16,0,0x8008,0},1,-1);
    for(unsigned i=96;i<192;++i)config.uScreenSwap[i]=1;
    VkSamplerCreateInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
    si.magFilter = si.minFilter = VK_FILTER_NEAREST;
    si.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
    si.addressModeU = si.addressModeV = si.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    VkSampler sampler{};
    check(vkCreateSampler(device,&si,nullptr,&sampler), "display sampler");
    DescriptorArena arena;
    check(arena.initialize(device,4,4,12), "display descriptor arena");
    const VkDescriptorImageInfo main{sampler,mainImage.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL},
        sub{sampler,subImage.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkCommandPoolCreateInfo poolInfo{};
    poolInfo.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    poolInfo.queueFamilyIndex = family;
    VkCommandPool pool{};
    check(vkCreateCommandPool(device,&poolInfo,nullptr,&pool), "display command pool");
    VkCommandBufferAllocateInfo alloc{};
    alloc.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    alloc.commandPool = pool;
    alloc.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    alloc.commandBufferCount = 1;
    VkCommandBuffer cmd{};
    check(vkAllocateCommandBuffers(device,&alloc,&cmd), "display command buffer");
    VkCommandBufferBeginInfo begin{};
    begin.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    check(vkBeginCommandBuffer(cmd,&begin), "display begin");
    const VkImage inputs[]{mainImage.image(),subImage.image()};
    for (unsigned i=0;i<2;++i) {
        VkImageMemoryBarrier b{};
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        b.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        b.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.image = inputs[i];
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0,0,nullptr,0,nullptr,1,&b);
        VkClearColorValue fill{};
        fill.float32[0]=i==0 ? 1.0f : 0.0f;
        fill.float32[2]=i==1 ? 1.0f : 0.0f;
        fill.float32[3]=1.0f;
        vkCmdClearColorImage(cmd,inputs[i],VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&fill,1,&b.subresourceRange);
        b.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        b.dstAccessMask=VK_ACCESS_SHADER_READ_BIT;
        b.oldLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        b.newLayout=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                             0,0,nullptr,0,nullptr,1,&b);
    }
    std::vector<uint16_t> vram(256*256,0x83e0),fifo(256*192,0x801f);
    require(aux.updateRows(cmd,upload,0,0,1,vram.data())==VK_ERROR_INITIALIZATION_FAILED,
            "partial auxiliary upload before initialization");
    check(aux.update(cmd,upload,0,vram.data(),256),"initialize VRAM rows");
    require(!aux.view(),"incomplete two-layer auxiliary image exposed");
    check(aux.update(cmd,upload,1,fifo.data(),192),"initialize FIFO rows");
    const VkDescriptorImageInfo auxiliary{sampler,aux.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    require(auxiliary.imageView,"auxiliary image not ready");
    std::fill_n(vram.data()+130*256,256,0x801f);
    std::fill_n(vram.data()+142*256,256,0xfc00);
    std::fill_n(fifo.data()+150*256,256,0x83e0);
    const auto usedBefore=upload.used();
    std::bitset<256> rawDirty;
    rawDirty.set(130);rawDirty.set(142);
    check(aux.updateDirtyRows(cmd,upload,0,rawDirty,vram.data()),"batched disjoint VRAM rows");
    check(aux.updateRows(cmd,upload,1,150,151,fifo.data()+150*256),"partial FIFO row");
    require(upload.used()-usedBefore<=3*256*8+32,"partial rows staged a whole layer");
    require(target.record(cmd,config,true,1,96,main,sub,auxiliary,upload,arena,vertexOffset)==
        VK_ERROR_INITIALIZATION_FAILED,"display accepted noncontiguous chunk");
    check(target.record(cmd,config,true,0,80,main,sub,auxiliary,upload,arena,vertexOffset),"first display chunk");
    require(!target.view(),"partial display exposed");
    // A power-off interval in the middle of an otherwise active frame
    // must not overwrite previously rendered rows or prevent later draws.
    const auto midBlankUpload=upload.used();
    const auto midBlankDescriptors=arena.used();
    check(target.record(cmd,{},false,80,96,{},{},{},upload,arena,VK_WHOLE_SIZE),"mid-frame disabled display");
    require(!target.view()&&upload.used()==midBlankUpload&&arena.used().sets==midBlankDescriptors.sets&&
        arena.used().uniforms==midBlankDescriptors.uniforms&&arena.used().images==midBlankDescriptors.images,
        "mid-frame power-off used descriptors or exposed incomplete output");
    check(target.record(cmd,config,true,96,128,main,sub,auxiliary,upload,arena,vertexOffset),"display reenabled");
    ambient::melonds::configureDisplay(config,{2u<<16,1u<<16,0,0,0},1,-1);
    check(target.record(cmd,config,true,128,144,main,sub,auxiliary,upload,arena,vertexOffset),"VRAM display chunk");
    ambient::melonds::configureDisplay(config,{3u<<16,1u<<16,0,0,0},1,-1);
    check(target.record(cmd,config,true,144,160,main,sub,auxiliary,upload,arena,vertexOffset),"FIFO display chunk");
    const auto blankUploadBytes=upload.used();
    const auto blankDescriptors=arena.used();
    require(!arena.hasCapacity({1,1,3}),"display descriptor arena unexpectedly has spare sets");
    // All four descriptor sets are occupied. An attachment clear must
    // work without a valid display uniform, texture or vertex offset.
    check(target.record(cmd,{},false,160,192,{}, {}, {},upload,arena,VK_WHOLE_SIZE),"disabled display chunk");
    const auto afterBlank=arena.used();
    require(upload.used()==blankUploadBytes&&afterBlank.sets==blankDescriptors.sets&&
        afterBlank.uniforms==blankDescriptors.uniforms&&afterBlank.images==blankDescriptors.images,
        "disabled display consumed upload or descriptor capacity");
    require(target.view(),"complete display unavailable");
    require(target.copyScreen(cmd,0,buffer,readOffset)&&target.copyScreen(cmd,1,buffer,readOffset+pixels),
        "copy both display layers");
    check(upload.flush(),"display upload flush");
    VkBufferMemoryBarrier host{};
    host.sType=VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
    host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex=host.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
    host.buffer=buffer; host.offset=readOffset; host.size=2*pixels;
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
                         0,0,nullptr,1,&host,0,nullptr);
    check(vkEndCommandBuffer(cmd), "display end");
    VkQueue queue{};
    vkGetDeviceQueue(device,family,0,&queue);
    VkFenceCreateInfo fi{};
    fi.sType=VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    VkFence fence{};
    check(vkCreateFence(device,&fi,nullptr,&fence), "display fence");
    require(arena.recycle(fence)==VK_NOT_READY,"unretired descriptor arena recycled");
    VkSubmitInfo submit{};
    submit.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submit.commandBufferCount=1; submit.pCommandBuffers=&cmd;
    check(vkQueueSubmit(queue,1,&submit,fence),"display submit");
    require(upload.submitted(fence),"display uploads retained");
    check(vkWaitForFences(device,1,&fence,VK_TRUE,10000000000ull),"display retire");
    const auto* bytes=static_cast<const uint8_t*>(mapped)+readOffset;
    for (unsigned layer=0;layer<2;++layer) for (unsigned y=0;y<extent.height;++y)
        for (unsigned x=0;x<extent.width;++x) {
            const bool red = (layer==0) == (y>=extent.height/2);
            const bool blank=(y>=80&&y<96)||y>=160;
            const auto* pixel=bytes+layer*pixels+4*(y*extent.width+x);
            int rr=!blank&&red?124:0,gg=0,bb=!blank&&!red?252:0;
            if(layer==0&&y>=128&&y<160){
                rr=gg=bb=0;
                if(y<144){if(y==130)rr=248;else if(y==142)bb=248;else gg=248;}
                else if(y==150)gg=248;else rr=248;
            }
            require(std::abs(int(pixel[0])-rr)<=1&&std::abs(int(pixel[1])-gg)<=1&&
                    std::abs(int(pixel[2])-bb)<=1&&pixel[3]==255,
                    "DS display brightness / screen swap / power transition / partial VRAM or FIFO mismatch");
        }
    check(upload.begin(),"retired display upload");require(upload.discard(),"discard display upload");
    check(arena.recycle(fence),"retired descriptor arena recycle");
    arena.reset();
    vkDestroyFence(device,fence,nullptr);
    vkDestroyCommandPool(device,pool,nullptr);
    vkDestroySampler(device,sampler,nullptr);
    vkUnmapMemory(device,memory);
    vkDestroyBuffer(device,buffer,nullptr);
    vkFreeMemory(device,memory,nullptr);
    target.reset();aux.reset();
    std::puts("PASS actual DS dual-screen shader brightness, scanline swap, sparse VRAM/FIFO rows, disabled chunks and descriptor retirement");
}

// Exercise the real 256-pixel capture ring and the downscale shader.
// Mode 3 blends both sources; a wrapped chunk must not touch the gap.
static void executeCapture(VkPhysicalDevice physical,VkDevice device,uint32_t family) {
    constexpr VkExtent2D extent{256,256};
    constexpr VkDeviceSize pixels=extent.width*extent.height*4;
    constexpr VkDeviceSize readOffset=0;
    ambient::melonds::DsCaptureConfig config{};
    RasterImage inputA,inputB;
    const auto inputs=VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT;
    check(inputA.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{1,1},1,inputs,
          VK_IMAGE_ASPECT_COLOR_BIT),"capture A");
    check(inputB.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{1,1},1,inputs,
          VK_IMAGE_ASPECT_COLOR_BIT,true),"capture B array");
    CaptureTargets targets;
    require(targets.initialize(physical,device,VK_NULL_HANDLE,1,generated::capture,
          generated::capture_downscale,1)==VK_ERROR_OUT_OF_DEVICE_MEMORY,"capture budget bypass");
    check(targets.initialize(physical,device,VK_NULL_HANDLE,1,generated::capture,
          generated::capture_downscale),"capture targets");
    require(targets.allocationBytes()>0&&!targets.sampled256().imageView,"unprepared capture bank exposed");
    require(!targets.restoreSubmitted(),"unsubmitted capture checkpoint exposed");
    TextureUploadArena uploads;
    check(uploads.initialize(physical,device,16384,VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|
          VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT),"capture immutable uploads");
    check(uploads.begin(),"capture upload begin");
    const uint16_t odd=17;
    VkDeviceSize oddOffset=99;
    check(uploads.appendAligned(&odd,sizeof(odd),2,oddOffset),"packed 16bit slice");
    require(oddOffset==0&&uploads.used()==2,"packed slice accounting");
    VkDeviceSize failedOffset=99;
    require(uploads.appendAligned(&odd,sizeof(odd),3,failedOffset)==VK_ERROR_INITIALIZATION_FAILED&&
          uploads.used()==2&&failedOffset==99,"bad alignment changed cursor");
    const float rectangle[]{0,0,1,0,0,1,0,1,1,0,1,1};
    VkDeviceSize rectOffset{};
    check(uploads.append(rectangle,sizeof(rectangle),rectOffset),"capture rectangle");
    require(rectOffset==4,"texture alignment after packed slice");
    VkBufferCreateInfo bc{};
    bc.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bc.size=readOffset+3*pixels;
    bc.usage=VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    bc.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
    VkBuffer buffer{};
    check(vkCreateBuffer(device,&bc,nullptr,&buffer),"capture buffer");
    VkMemoryRequirements requirements{};
    vkGetBufferMemoryRequirements(device,buffer,&requirements);
    VkMemoryAllocateInfo ai{};
    ai.sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;ai.allocationSize=requirements.size;
    require(memoryType(physical,requirements.memoryTypeBits,
        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,ai.memoryTypeIndex),
        "capture coherent memory");
    VkDeviceMemory memory{};
    check(vkAllocateMemory(device,&ai,nullptr,&memory),"capture memory");
    check(vkBindBufferMemory(device,buffer,memory,0),"capture bind");
    void* mapped=nullptr;
    check(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&mapped),"capture map");
    auto* bytes=static_cast<uint8_t*>(mapped);
    std::memset(bytes,0x55,size_t(bc.size));
    DescriptorArena arena;
    check(arena.initialize(device,6,3,9),"capture descriptors");
    VkCommandPoolCreateInfo pi{};
    pi.sType=VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;pi.queueFamilyIndex=family;
    VkCommandPool pool{};
    check(vkCreateCommandPool(device,&pi,nullptr,&pool),"capture pool");
    VkCommandBufferAllocateInfo alloc{};
    alloc.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;alloc.commandPool=pool;
    alloc.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY;alloc.commandBufferCount=1;
    VkCommandBuffer cmd{};
    check(vkAllocateCommandBuffers(device,&alloc,&cmd),"capture command buffer");
    VkCommandBufferBeginInfo begin{};
    begin.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    begin.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    check(vkBeginCommandBuffer(cmd,&begin),"capture begin");
    auto transition=[&](VkImage image,VkImageLayout oldLayout,VkImageLayout newLayout,
                        VkAccessFlags src,VkAccessFlags dst,VkPipelineStageFlags srcStage,VkPipelineStageFlags dstStage){
        VkImageMemoryBarrier barrier{};
        barrier.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barrier.oldLayout=oldLayout;barrier.newLayout=newLayout;
        barrier.srcAccessMask=src;barrier.dstAccessMask=dst;
        barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        barrier.image=image;barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        vkCmdPipelineBarrier(cmd,srcStage,dstStage,0,0,nullptr,0,nullptr,1,&barrier);
    };
    for(unsigned i=0;i<2;++i){
        auto image=i?inputB.image():inputA.image();
        transition(image,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,0,
            VK_ACCESS_TRANSFER_WRITE_BIT,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT);
        VkClearColorValue fill{};fill.float32[i?2:0]=1.f;fill.float32[3]=1.f;
        const VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        vkCmdClearColorImage(cmd,image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&fill,1,&range);
        transition(image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
            VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT,
            VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT);
    }
    const uint32_t firstCap=(3u<<20)|(3u<<18)|(3u<<29)|(8u<<8)|8u;
    check(targets.record(cmd,0,firstCap,32,100,false,config,inputA.view(),inputB.view(),uploads,arena),
          "record wrapped bank 0 capture");
    require(targets.sampled128().imageView&&targets.sampled256().imageView,"capture arrays not sampleable");
    // Snapshot a different source bank despite the shared 256 array view.
    const uint32_t copyCap=(3u<<20)|(3u<<18)|(1u<<16)|(1u<<29)|(3u<<26);
    check(targets.record(cmd,0,copyCap,32,100,true,config,inputA.view(),inputB.view(),uploads,arena),
          "record cross-bank capture");
    check(targets.downscale(cmd,256,1,uploads.buffer(),rectOffset,arena),"cross-bank downscale");
    require(targets.copySync(cmd,buffer,readOffset,0,256),"cross-bank readback");
    // Same bank, but write to a different physical offset from the old rows.
    const uint32_t sameCap=(3u<<20)|(1u<<16)|(1u<<29)|(3u<<26);
    check(targets.record(cmd,1u<<18,sameCap,32,100,true,config,inputA.view(),inputB.view(),uploads,arena),
          "record same-bank capture");
    check(targets.downscale(cmd,256,1,uploads.buffer(),rectOffset,arena),"same-bank downscale");
    require(targets.copySync(cmd,buffer,readOffset+pixels,0,256),"same-bank readback");
    ambient::melonds::CaptureCoverage::Rows selected;
    // Several disjoint runs, including adjacent rows straddling wrap.
    for(unsigned row:{32u,34u,36u,62u,63u,64u,65u,98u})selected.set(row);
    check(targets.recordVramSync(cmd,0,3,3,uploads.buffer(),rectOffset,arena,
          buffer,readOffset+2*pixels,bc.size,&selected),"selected wrapped capture readback");
    // Logical rows 32 and 65 map to physical 224 and 1. A gap
    // must not be exposed as downscaled output of this operation.
    require(!targets.copySync(cmd,buffer,readOffset+2*pixels,1,225),
        "sparse downscale exposed stale gap rows");
    require(!targets.copySync(cmd,buffer,readOffset+2*pixels,2,3),
        "sparse downscale exposed an unselected row");
    const ambient::melonds::CaptureCoverage::Rows empty;
    check(targets.recordVramSync(cmd,0,3,3,uploads.buffer(),rectOffset,arena,
          buffer,readOffset+2*pixels,bc.size,&empty),"empty capture readback");
    require(!targets.copySync(cmd,buffer,readOffset+2*pixels,1,2),
        "empty capture readback retained previous downscale output");
    check(uploads.flush(),"flush capture immutable slices");
    VkBufferMemoryBarrier host{};
    host.sType=VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;host.srcQueueFamilyIndex=host.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
    host.buffer=buffer;host.offset=readOffset;host.size=2*pixels;
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
        0,0,nullptr,1,&host,0,nullptr);
    check(vkEndCommandBuffer(cmd),"capture end");
    VkQueue queue{};vkGetDeviceQueue(device,family,0,&queue);
    VkFenceCreateInfo fi{};fi.sType=VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    VkFence fence{};check(vkCreateFence(device,&fi,nullptr,&fence),"capture fence");
    VkSubmitInfo submit{};submit.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submit.commandBufferCount=1;submit.pCommandBuffers=&cmd;
    check(vkQueueSubmit(queue,1,&submit,fence),"capture submit");
    require(targets.checkpointSubmitted(),"checkpoint accepted capture layouts");
    require(uploads.submitted(fence),"retain capture uploads");
    check(vkWaitForFences(device,1,&fence,VK_TRUE,10000000000ull),"capture retire");
    for(unsigned frame=0;frame<2;++frame)for(unsigned y=0;y<256;++y)for(unsigned x=0;x<256;++x){
        const bool active=y>=224||y<(frame?100u:36u);
        const auto* pixel=bytes+readOffset+frame*pixels+(y*256+x)*4;
        require(std::abs(int(pixel[0])-(active?132:0))<=1&&pixel[1]==0&&
            std::abs(int(pixel[2])-(active?132:0))<=1&&pixel[3]==(active?255:0),
            "capture wrap / mode-3 blend / downscale mismatch");
    }
    // The full-block buffer layout starts at physical row 192 and wraps.
    // Only the selected logical rows may have changed the sentinel.
    for(unsigned y=0;y<192;++y)for(unsigned x=0;x<256;++x){
        const auto* pixel=bytes+readOffset+2*pixels+(y*256+x)*4;
        if(selected.test(y)){
            require(std::abs(int(pixel[0])-132)<=1&&pixel[1]==0&&
                std::abs(int(pixel[2])-132)<=1&&pixel[3]==255,"selected capture pixel");
        }else require(pixel[0]==0x55&&pixel[1]==0x55&&pixel[2]==0x55&&pixel[3]==0x55,
                     "unselected capture row was transferred");
    }
    // Abandon an overwrite of the same captured rows. Restore only the
    // accepted layout, then perform a real GPU readback of the old pixels.
    NativeFrameSlot recovery,speculative;
    check(recovery.initialize(physical,device,family,{65536,8,8,16}),"capture recovery slot");
    check(speculative.initialize(physical,device,family,{65536,8,8,16}),"interrupted frontend slot");
    check(speculative.begin(),"begin speculative capture");
    check(targets.record(speculative.command(),0,firstCap&~(3u<<29),32,100,false,config,
          inputA.view(),inputB.view(),speculative.uploads(),speculative.descriptors()),"record speculative overwrite");
    const auto interruptedCommand=speculative.command();
    speculative.abandonRecording();
    require(speculative.command()==interruptedCommand&&
            speculative.submit(queue)==VK_ERROR_INITIALIZATION_FAILED,
            "abandoned slot was reset or accepted by the queue");
    // Recover in the independent slot without resetting resources still
    // referenced by the interrupted callback.
    targets.invalidateRecording();
    require(targets.restoreSubmitted(),"restore accepted capture layout");
    check(recovery.begin(),"begin capture recovery");
    VkDeviceSize recoveryRect{};
    check(recovery.uploads().append(rectangle,sizeof(rectangle),recoveryRect),"recovery rectangle");
    std::memset(bytes+2*pixels,0x55,size_t(pixels));
    check(targets.recordVramSync(recovery.command(),0,3,3,recovery.uploads().buffer(),recoveryRect,
          recovery.descriptors(),buffer,2*pixels,bc.size,&selected),"recover accepted capture pixels");
    check(recovery.submit(queue),"submit recovery");
    check(recovery.wait(),"retire recovery");
    require(speculative.command()==interruptedCommand&&!speculative.submissionAccepted(),
        "nested recovery reset or submitted the interrupted frontend buffer");
    check(speculative.discard(),"discard abandoned capture after callback unwind");
    check(speculative.begin(),"reuse discarded frontend slot");
    check(speculative.submit(queue),"submit fresh slot after abandoned recording");
    check(speculative.wait(),"retire reused frontend slot");
    speculative.reset();
    for(unsigned y=0;y<192;++y)for(unsigned x=0;x<256;++x){
        const auto* pixel=bytes+2*pixels+(y*256+x)*4;
        if(selected.test(y))require(std::abs(int(pixel[0])-132)<=1&&pixel[1]==0&&
            std::abs(int(pixel[2])-132)<=1&&pixel[3]==255,"recovered capture pixel");
        else require(pixel[0]==0x55&&pixel[1]==0x55&&pixel[2]==0x55&&pixel[3]==0x55,
                     "recovery overwrote an unrelated row");
    }
    // Mixed-size owners in one physical bank: large capture owns blocks
    // 3, 0, 1, and the 128px capture owns block 2. Read back both with
    // one submission into disjoint slices of the same host buffer.
    check(recovery.begin(),"begin mixed capture bank");
    check(targets.record(recovery.command(),0,2u<<18,0,128,false,config,
          inputA.view(),inputB.view(),recovery.uploads(),recovery.descriptors()),
          "record 128px capture in remaining bank block");
    ambient::melonds::CaptureCoverage coverage;
    require(coverage.allocate(0,3,3,false)&&coverage.allocate(0,2,0,false),"mixed owner allocation");
    for(unsigned y=0;y<192;++y)if(selected.test(y))
        require(coverage.record(0,3,3,y,y+1),"large dirty row");
    require(coverage.record(0,2,0,0,1)&&coverage.record(0,2,0,127,128),"small dirty rows");
    ambient::melonds::CaptureReadbackBatch batch;
    require(batch.append(0,3,3,coverage)&&batch.append(0,2,0,coverage)&&
            batch.count==2&&batch.bytes==pixels,"complete bank batch");
    check(recovery.uploads().append(rectangle,sizeof(rectangle),recoveryRect),"batch rectangle");
    std::memset(bytes,0x55,size_t(pixels));
    for(unsigned i=0;i<batch.count;++i){
        const auto& q=batch.requests[i];
        check(targets.recordVramSync(recovery.command(),q.bank,q.start,q.size,
              recovery.uploads().buffer(),recoveryRect,recovery.descriptors(),
              buffer,q.offset,bc.size,&q.rows),"mixed bank readback");
    }
    check(recovery.submit(queue),"submit mixed capture batch");
    check(recovery.wait(),"retire mixed capture batch");
    for(unsigned i=0;i<batch.count;++i){
        const auto& q=batch.requests[i];
        const unsigned width=q.size?256:128;
        for(unsigned y=0;y<ambient::melonds::CaptureCoverage::height(q.size);++y)
            for(unsigned x=0;x<width;++x){
                const auto* pixel=bytes+q.offset+(y*width+x)*4;
                if(q.rows.test(y)){
                    const int red=q.size?132:255,blue=q.size?132:0;
                    require(std::abs(int(pixel[0])-red)<=1&&pixel[1]==0&&
                            std::abs(int(pixel[2])-blue)<=1&&pixel[3]==255,"mixed bank pixel");
                }else require(pixel[0]==0x55&&pixel[1]==0x55&&pixel[2]==0x55&&pixel[3]==0x55,
                              "mixed bank transfer overwrote unrelated rows");
            }
    }
    // At 1x resolution the same sparse batch can copy the original
    // capture layers directly. CPU VRAM quantization must be identical.
    check(recovery.begin(),"begin native-size direct readback");
    std::memset(bytes,0x55,size_t(pixels));
    for(unsigned i=0;i<batch.count;++i){
        const auto& q=batch.requests[i];
        check(targets.recordVramSync(recovery.command(),q.bank,q.start,q.size,
              VK_NULL_HANDLE,0,recovery.descriptors(),buffer,q.offset,bc.size,&q.rows,true),
              "direct native capture readback without downscale inputs");
    }
    require(!targets.copySync(recovery.command(),buffer,0,0,1),
        "direct readback exposed an old downscale result");
    check(recovery.submit(queue),"submit direct native capture batch");
    check(recovery.wait(),"retire direct native capture batch");
    std::vector<uint8_t> vram(128*1024,0x55);
    for(unsigned i=0;i<batch.count;++i){
        const auto& q=batch.requests[i];
        const unsigned width=q.size?256:128;
        for(unsigned y=0;y<ambient::melonds::CaptureCoverage::height(q.size);++y)
            for(unsigned x=0;x<width;++x){
                const auto* pixel=bytes+q.offset+(y*width+x)*4;
                if(q.rows.test(y)){
                    const auto expected=q.size?uint16_t(0xc010):uint16_t(0x801f);
                    require(ambient::melonds::dsRawCaptureTo5551(pixel[0],pixel[1],pixel[2],pixel[3])==expected,
                        "native direct readback quantization");
                }else require(pixel[0]==0x55&&pixel[1]==0x55&&pixel[2]==0x55&&pixel[3]==0x55,
                              "native direct readback overwrote a gap");
            }
        require(ambient::melonds::applyVramSyncSelected(q.bank,q.start,q.size,q.rows,
            bytes+q.offset,q.bytes,vram.data(),vram.size(),[](unsigned,unsigned){},true),
            "apply native direct readback");
    }
    // A failed checkpoint for a newer accepted generation must not
    // leave the previous checkpoint eligible for a later recovery.
    require(targets.checkpointSubmitted(),"checkpoint completed direct readback");
    targets.invalidateRecording();
    require(!targets.checkpointSubmitted()&&!targets.hasSubmittedCheckpoint()&&!targets.restoreSubmitted(),
            "failed checkpoint retained a stale submitted generation");
    recovery.reset();
    check(uploads.begin(),"retire capture uploads");require(uploads.discard(),"discard retired arena");
    arena.reset();vkDestroyFence(device,fence,nullptr);vkDestroyCommandPool(device,pool,nullptr);
    vkUnmapMemory(device,memory);
    vkDestroyBuffer(device,buffer,nullptr);vkFreeMemory(device,memory,nullptr);
    targets.reset();
    std::puts("PASS owned DS capture wrap, blend, cross-bank and same-bank snapshot/downscale readback");
}

// Real BG, sprite atlas, sprite MRT and compositor shaders in one
// command buffer. The second scanline chunk must not overwrite the first.
static void execute2D(VkPhysicalDevice physical,VkDevice device,uint32_t family) {
    constexpr VkExtent2D extent{256,192};
    constexpr VkDeviceSize pixels=256ull*192*4;
    Scene2DTargets scene;
    check(scene.initialize(physical,device,VK_NULL_HANDLE,1,generated::bg_layer,
          generated::sprite_pre,generated::sprite,generated::compositor),"owned DS 2D targets");
    const auto initialBytes=scene.allocationBytes();
    require(initialBytes>0&&!scene.sampledOutput().imageView,"unprepared 2D output exposed");
    Ds2DInputs inputs;
    check(inputs.initialize(physical,device,1),"DS coherent inputs");
    require(inputs.bgMask()==127&&inputs.objMask()==127&&!inputs.bgVram(),"uninitialized raw VRAM exposed");
    SampledColorLayers capture;
    check(capture.initialize(physical,device,{1,1},1),"unused capture array");
    VkSamplerCreateInfo si{};
    si.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
    si.magFilter=si.minFilter=VK_FILTER_NEAREST;si.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;
    si.addressModeU=si.addressModeV=si.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    VkSampler sampler{};
    check(vkCreateSampler(device,&si,nullptr,&sampler),"2D capture sampler");
    TextureUploadArena upload;
    check(upload.initialize(physical,device,1024*1024,VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|
          VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT),"2D frame slices");
    check(upload.begin(),"2D upload begin");
    const float rectangle[]{0,0,1,0,0,1,0,1,1,0,1,1};
    VkDeviceSize rectOffset{};
    check(upload.append(rectangle,sizeof(rectangle),rectOffset),"2D rectangle");
    DescriptorArena arena;
    check(arena.initialize(device,5,10,23),"2D descriptor arena");
    VkBufferCreateInfo bc{};
    bc.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;bc.size=pixels;
    bc.usage=VK_BUFFER_USAGE_TRANSFER_DST_BIT;bc.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
    VkBuffer buffer{};check(vkCreateBuffer(device,&bc,nullptr,&buffer),"2D readback buffer");
    VkMemoryRequirements requirements{};
    vkGetBufferMemoryRequirements(device,buffer,&requirements);
    VkMemoryAllocateInfo ai{};
    ai.sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;ai.allocationSize=requirements.size;
    require(memoryType(physical,requirements.memoryTypeBits,
        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,ai.memoryTypeIndex),
        "2D coherent readback memory");
    VkDeviceMemory memory{};
    check(vkAllocateMemory(device,&ai,nullptr,&memory),"2D readback memory");
    check(vkBindBufferMemory(device,buffer,memory,0),"2D bind");
    void* mapped=nullptr;check(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&mapped),"2D map");
    VkCommandPoolCreateInfo pi{};
    pi.sType=VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;pi.queueFamilyIndex=family;
    VkCommandPool pool{};check(vkCreateCommandPool(device,&pi,nullptr,&pool),"2D pool");
    VkCommandBufferAllocateInfo alloc{};
    alloc.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;alloc.commandPool=pool;
    alloc.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY;alloc.commandBufferCount=1;
    VkCommandBuffer cmd{};check(vkAllocateCommandBuffers(device,&alloc,&cmd),"2D commands");
    VkCommandBufferBeginInfo begin{};
    begin.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    begin.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    check(vkBeginCommandBuffer(cmd,&begin),"2D begin");
    std::vector<uint8_t> vram(128*1024,1);
    std::fill(vram.begin()+65536,vram.end(),uint8_t(2));
    std::vector<uint16_t> bgPalette(256*65,0x03e0),objPalette(256*17,0x001f);
    uint64_t dirty[4]{};
    check(inputs.prepareMosaic(cmd,upload),"real mosaic table");
    check(inputs.updateVram(cmd,upload,false,vram.data(),vram.size(),dirty),"initial BG VRAM");
    check(inputs.updateVram(cmd,upload,true,vram.data(),vram.size(),dirty),"initial OBJ VRAM");
    const auto beforePalette=upload.used();
    require(inputs.updatePalettePrefix(cmd,upload,false,bgPalette.data(),256,1)==VK_ERROR_INITIALIZATION_FAILED&&
            upload.used()==beforePalette&&!inputs.bgPalette(),"partial BG palette before initialization");
    check(inputs.updatePalette(cmd,upload,false,bgPalette.data(),bgPalette.size()),"actual BG palette");
    const auto fullPaletteBytes=upload.used()-beforePalette;
    const auto beforePrefix=upload.used();
    std::fill_n(bgPalette.data(),256,uint16_t(0x7c00));
    bgPalette[2]=0x001f;
    check(inputs.updatePalettePrefix(cmd,upload,false,bgPalette.data(),256,1),"standard BG palette update");
    const auto prefixBytes=upload.used()-beforePrefix;
    require((prefixBytes==512||prefixBytes==2048)&&fullPaletteBytes==65*prefixBytes,
            "standard palette update did not use exactly one row");
    const auto beforeObj=upload.used();
    require(inputs.updatePalettePrefix(cmd,upload,true,objPalette.data(),256,1)==VK_ERROR_INITIALIZATION_FAILED&&
            upload.used()==beforeObj&&!inputs.objPalette(),"partial OBJ palette before initialization");
    check(inputs.updatePalette(cmd,upload,true,objPalette.data(),objPalette.size()),"actual OBJ palette");
    const auto fullObjBytes=upload.used()-beforeObj;
    const auto beforeObjPrefix=upload.used();
    for(unsigned i=0;i<256;++i)objPalette[i]=0x03e0;
    check(inputs.updatePalettePrefix(cmd,upload,true,objPalette.data(),256,1),"standard OBJ palette update");
    const auto objPrefixBytes=upload.used()-beforeObjPrefix;
    require((objPrefixBytes==512||objPrefixBytes==2048)&&fullObjBytes==17*objPrefixBytes,
            "standard OBJ palette update did not use exactly one row");
    // Exercise nonzero offsets and the very last extended row in both
    // palette images. The standard rows must retain their rendered colors.
    const auto beforeExtended=upload.used();
    require(inputs.updatePaletteRows(cmd,upload,false,bgPalette.data(),256,65,66)==VK_ERROR_INITIALIZATION_FAILED&&
            inputs.updatePaletteRows(cmd,upload,true,objPalette.data(),256,16,16)==VK_ERROR_INITIALIZATION_FAILED&&
            inputs.updatePaletteRows(cmd,upload,true,objPalette.data(),255,16,17)==VK_ERROR_INITIALIZATION_FAILED&&
            upload.used()==beforeExtended,"invalid extended palette range consumed upload space");
    // Batch the first and last extended rows without touching the
    // intervening rows or the standard palette. BG3 below samples row 64.
    std::fill_n(bgPalette.data()+64*256,256,uint16_t(0x7c00));
    bgPalette[64*256+2]=0x001f;
    const ambient::melonds::PaletteUploadPlan<64> bgPlan(true,true,false,1ull|(1ull<<63));
    const ambient::melonds::PaletteUploadPlan<16> objPlan(true,true,false,1ull|(1ull<<15));
    check(inputs.updatePalettePlan(cmd,upload,bgPlan,bgPalette.data()),"disjoint extended BG palette rows");
    check(inputs.updatePalettePlan(cmd,upload,objPlan,objPalette.data()),"disjoint extended OBJ palette rows");
    require(upload.used()-beforeExtended==2*prefixBytes+2*objPrefixBytes,
            "extended palette batch included unmodified rows");
    const auto beforeAdjacent=upload.used();
    check(inputs.updatePaletteRows(cmd,upload,false,bgPalette.data(),512,31,33),"adjacent extended BG rows");
    require(upload.used()-beforeAdjacent==2*prefixBytes,"adjacent extended rows were not bounded");

    const auto beforeDirty=upload.used();
    check(inputs.updateVram(cmd,upload,false,vram.data(),vram.size(),dirty),"clean BG VRAM");
    require(upload.used()==beforeDirty,"clean VRAM was redundantly uploaded");
    dirty[1]=1;
    check(inputs.updateVram(cmd,upload,false,vram.data(),vram.size(),dirty),"dirty BG row upload");
    require(upload.used()-beforeDirty==32*1024,"dirty VRAM upload not bounded to row group");
    // Disjoint dirty groups cover two distinct source bitmaps. Keep
    // intervening rows unchanged and verify the actual compositor output.
    std::fill_n(vram.data()+16*256,256,uint8_t(2));
    std::fill_n(vram.data()+65536+60*256,256,uint8_t(1));
    dirty[1]=0;dirty[0]=dirty[2]=1;
    const auto beforeSparse=upload.used();
    check(inputs.updateVram(cmd,upload,false,vram.data(),vram.size(),dirty),"disjoint BG VRAM row groups");
    require(upload.used()-beforeSparse==64*1024,"disjoint BG VRAM upload included clean groups");
    require(capture.prepare(cmd),"dummy capture prepare");
    const VkDescriptorImageInfo cap{sampler,capture.image().view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    ambient::melonds::DsLayerConfig layers{};layers.uVRAMMask=inputs.bgMask();
    auto& bg=layers.uBGConfig[2];
    bg.Size[0]=bg.Size[1]=256;bg.Type=4;
    auto& other=layers.uBGConfig[3];
    other=bg;other.MapOffset=65536;other.PalOffset=64;
    const std::array<int,4> selection{{-1,-1,4,5}};
    const auto beforeBatch=arena.used();
    const auto beforeUniform=upload.used();
    check(scene.recordBackgrounds(cmd,layers,12,selection,inputs.bgVram(),inputs.bgPalette(),
        upload,arena,rectOffset),"actual two-layer BG prerender");
    const auto afterBatch=arena.used();
    require(afterBatch.sets==beforeBatch.sets+1&&afterBatch.uniforms==beforeBatch.uniforms+1&&
            afterBatch.images==beforeBatch.images+2,"background batch did not share immutable descriptors");
    VkPhysicalDeviceProperties props{};vkGetPhysicalDeviceProperties(physical,&props);
    const auto alignment=props.limits.minUniformBufferOffsetAlignment;
    require(upload.used()-beforeUniform>=sizeof(layers)&&
            upload.used()-beforeUniform<sizeof(layers)+(alignment?alignment:1),
            "background batch duplicated layer uniform");
    require(scene.allocationBytes()>initialBytes,"background was not allocated lazily");
    ambient::melonds::DsSpriteConfig sprites{};sprites.uVRAMMask=inputs.objMask();
    auto& obj=sprites.uOAM[0];
    obj.Size[0]=obj.Size[1]=obj.BoundSize[0]=obj.BoundSize[1]=8;
    obj.Rotscale=0xffffffffu;obj.Type=1;obj.TileStride=64;
    check(scene.recordSpritePre(cmd,sprites,1,inputs.objVram(),inputs.objPalette(),upload,arena),"actual sprite atlas");
    const std::array<int32_t,192> mosaicLines{};
    check(scene.recordSprites(cmd,sprites,1,mosaicLines,false,false,0,192,cap,cap,upload,arena),
        "actual sprite flags and depth");
    ambient::melonds::DsScanlineConfig scanlines{};
    for(int y=0;y<192;++y){
        auto& line=scanlines.uScanline[y];
        line.WinRegs=0xffffffffu;
        line.BGOffset[2][1]=y*256;
        line.BGRotscale[0][0]=line.BGRotscale[0][3]=256;
        line.BGOffset[3][1]=y*256;
        line.BGRotscale[1][0]=line.BGRotscale[1][3]=256;
    }
    ambient::melonds::DsCompositorConfig composite{};
    for(auto& prio:composite.uBGPrio)prio=0xffffffffu;
    composite.uBGPrio[2]=1;composite.uEnableOBJ=1;
    check(scene.recordCompositor(cmd,layers,scanlines,composite,0,true,false,0,48,VK_NULL_HANDLE,
          inputs.mosaic(),cap,cap,upload,arena,rectOffset),"actual first BG/OBJ compositor");
    composite.uBGPrio[2]=0xffffffffu;composite.uBGPrio[3]=1;
    check(scene.recordCompositor(cmd,layers,scanlines,composite,0,true,false,48,96,VK_NULL_HANDLE,
          inputs.mosaic(),cap,cap,upload,arena,rectOffset),"actual second BG compositor");
    check(scene.recordCompositor(cmd,layers,scanlines,composite,0,true,true,96,192,VK_NULL_HANDLE,
          VK_NULL_HANDLE,cap,cap,upload,arena,rectOffset),"forced blank chunk");
    require(scene.sampledOutput().imageView&&scene.copyOutput(cmd,buffer,0,{{0,0},extent}),"2D output readback");
    VkBufferMemoryBarrier host{};
    host.sType=VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;host.srcQueueFamilyIndex=host.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
    host.buffer=buffer;host.size=pixels;
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,0,0,nullptr,1,&host,0,nullptr);
    check(upload.flush(),"2D upload flush");
    check(vkEndCommandBuffer(cmd),"2D end");
    VkQueue queue{};vkGetDeviceQueue(device,family,0,&queue);
    VkFenceCreateInfo fi{};fi.sType=VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    VkFence fence{};check(vkCreateFence(device,&fi,nullptr,&fence),"2D fence");
    VkSubmitInfo submit{};submit.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submit.commandBufferCount=1;submit.pCommandBuffers=&cmd;
    check(vkQueueSubmit(queue,1,&submit,fence),"2D submit");
    require(upload.submitted(fence),"retain 2D uploads");
    check(vkWaitForFences(device,1,&fence,VK_TRUE,10000000000ull),"2D retire");
    const auto* bytes=static_cast<const uint8_t*>(mapped);
    for(unsigned y=0;y<192;++y)for(unsigned x=0;x<256;++x){
        const auto* p=bytes+(y*256+x)*4;
        const bool blank=y>=96,sprite=x<8&&y<8;
        const bool second=y>=48&&!blank;
        const bool red=second?y!=60:y==16;
        const int expected[]{blank?255:(red?248:0),blank?255:(sprite?248:0),
            blank?255:(sprite||red?0:248),255};
        for(unsigned c=0;c<4;++c)require(std::abs(int(p[c])-expected[c])<=1,"2D BG/OBJ/forced blank mismatch");
    }
    check(upload.begin(),"2D retired upload");require(upload.discard(),"2D discard retired upload");
    check(arena.recycle(fence),"2D descriptor retirement");arena.reset();
    vkDestroyFence(device,fence,nullptr);vkDestroyCommandPool(device,pool,nullptr);
    vkUnmapMemory(device,memory);vkDestroyBuffer(device,buffer,nullptr);vkFreeMemory(device,memory,nullptr);
    scene.reset();inputs.reset();capture.reset();vkDestroySampler(device,sampler,nullptr);
    std::puts("PASS real DS 2D background, sprite, compositor and partial forced blank output");
}

// Force texture staging rollover with a small arena. Both previously
// submitted and newly recorded image layers must remain available.
static void executeUploadRollover(VkPhysicalDevice physical,VkDevice device,uint32_t family) {
    VkQueue queue{};vkGetDeviceQueue(device,family,0,&queue);
    NativeFrameSlot frame;
    check(frame.initialize(physical,device,family,{1024,8,8,16}),"rollover slot");
    check(frame.begin(),"begin rollover frame");
    // The real driver requirement must be enforced before allocating
    // device memory. A failed budget admission leaves an empty image.
    constexpr auto usage=VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT|
        VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    VkDeviceSize exact{};
    check(RasterImage::probeAllocation(physical,device,VK_FORMAT_R8G8B8A8_UINT,{8,8},5,usage,exact),
          "probe actual texture array requirement");
    require(exact>0,"empty image memory requirement");
    RasterImage budgeted;
    require(budgeted.initialize(physical,device,VK_FORMAT_R8G8B8A8_UINT,{8,8},5,usage,
            VK_IMAGE_ASPECT_COLOR_BIT,true,0,exact-1)==VK_ERROR_OUT_OF_DEVICE_MEMORY&&
            !budgeted.image()&&!budgeted.allocationBytes(),"image exceeded exact budget");
    check(budgeted.initialize(physical,device,VK_FORMAT_R8G8B8A8_UINT,{8,8},5,usage,
        VK_IMAGE_ASPECT_COLOR_BIT,true,0,exact),"admit exactly budgeted texture");
    require(budgeted.allocationBytes()==exact,"probed image size differs from allocated size");
    budgeted.reset();

    // Force an adaptive allocation under a real one-layer device budget.
    // The returned layer count must match the successfully created image.
    VkDeviceSize single{};
    check(RasterImage::probeAllocation(physical,device,VK_FORMAT_R8G8B8A8_UINT,{128,128},1,usage,single),
          "probe single adaptive texture layer");
    TextureArrayPool adaptive;
    require(adaptive.initialize(physical,device,single),"adaptive pool");
    require(adaptive.beginFrame(frame.command(),frame.uploads()),"bind adaptive pool");
    VulkanTexcacheLoader loader{&adaptive};
    uint32_t layers=64,adaptiveHandle=0;
    require(loader.TryAllocateTexture(128,128,layers,adaptiveHandle)&&adaptiveHandle&&layers>=1&&layers<=64,
            "adaptive allocation failed despite available single layer");
    require(adaptive.allocatedBytes()<=single&&adaptive.status()==VK_SUCCESS,
            "adaptive allocation exceeded budget or retained a failed status");
    VkDeviceSize admitted{};
    check(RasterImage::probeAllocation(physical,device,VK_FORMAT_R8G8B8A8_UINT,{128,128},layers,usage,admitted),
          "probe admitted adaptive layers");
    require(admitted==adaptive.allocatedBytes(),"adaptive layer count differs from allocation");
    adaptive.endFrame();
    require(adaptive.view(adaptiveHandle),"adaptive texture not shader-ready");
    check(frame.submit(queue),"submit adaptive texture clear");
    check(frame.wait(),"retire adaptive allocation");
    adaptive.reset();
    check(frame.begin(),"begin normal rollover frame");

    TextureArrayPool pool;
    require(pool.initialize(physical,device),"rollover pool");
    struct Context {NativeFrameSlot* frame;VkQueue queue;unsigned count;VkCommandBuffer command;};
    Context context{&frame,queue,0,frame.command()};
    auto rollover=[](void* opaque) noexcept ->VkResult {
        auto& c=*static_cast<Context*>(opaque);
        ++c.count;
        auto r=c.frame->submit(c.queue);
        if(r==VK_SUCCESS)r=c.frame->wait();
        if(r==VK_SUCCESS)r=c.frame->begin();
        if(r==VK_SUCCESS&&c.frame->command()!=c.command)r=VK_ERROR_INITIALIZATION_FAILED;
        return r;
    };
    require(pool.beginFrame(frame.command(),frame.uploads(),rollover,&context,256),"bind rollover pool");
    const auto handle=pool.generate(8,8,5);
    require(handle!=0&&!pool.view(handle),"new texture array prematurely shader-ready");
    std::array<uint32_t,64> pixels{};
    for(unsigned layer=0;layer<4;++layer){
        pixels.fill(0x1f000000u|(layer+1u));
        pool.upload(handle,8,8,layer,pixels.data());
        check(pool.status(),"rollover upload");
    }
    require(context.count==1&&frame.uploads().used()==256&&
            frame.uploads().canAppend(256),"rollover did not preserve final reserve");
    require(!pool.view(handle),"post-rollover upload was prematurely exposed");
    pixels.fill(0x1f001234u);
    pool.upload(handle,8,8,3,pixels.data());
    check(pool.status(),"repeat full upload before flush");
    require(context.count==1&&frame.uploads().used()==512,"repeat upload unexpectedly rolled over");
    const auto dummy=pool.generate(8,8,1);
    require(dummy&&!pool.view(dummy),"new cleared dummy prematurely shader-ready");
    pool.endFrame();
    require(pool.view(handle)!=VK_NULL_HANDLE&&pool.view(dummy)!=VK_NULL_HANDLE,
            "batched layout transition did not expose uploaded and cleared textures");
    // Read every layer after the partial submission, including the first
    // three which were uploaded before the command pool was recycled.
    VkBufferCreateInfo bi{};bi.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bi.size=1536;bi.usage=VK_BUFFER_USAGE_TRANSFER_DST_BIT;bi.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
    VkBuffer buffer{};check(vkCreateBuffer(device,&bi,nullptr,&buffer),"rollover readback buffer");
    VkMemoryRequirements req{};vkGetBufferMemoryRequirements(device,buffer,&req);
    VkMemoryAllocateInfo ai{};ai.sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;ai.allocationSize=req.size;
    require(memoryType(physical,req.memoryTypeBits,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|
            VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,ai.memoryTypeIndex),"rollover host memory");
    VkDeviceMemory memory{};check(vkAllocateMemory(device,&ai,nullptr,&memory),"rollover readback memory");
    check(vkBindBufferMemory(device,buffer,memory,0),"bind rollover readback");
    VkImageMemoryBarrier barrier{};barrier.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    barrier.srcAccessMask=VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_TRANSFER_WRITE_BIT;
    barrier.dstAccessMask=VK_ACCESS_TRANSFER_READ_BIT;
    barrier.oldLayout=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;barrier.newLayout=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    barrier.srcQueueFamilyIndex=barrier.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
    barrier.image=pool.image(handle);barrier.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,5};
    vkCmdPipelineBarrier(frame.command(),VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_TRANSFER_BIT,
        VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,1,&barrier);
    VkBufferImageCopy copy{};copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,5};copy.imageExtent={8,8,1};
    vkCmdCopyImageToBuffer(frame.command(),barrier.image,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
    barrier.image=pool.image(dummy);barrier.subresourceRange.layerCount=1;
    vkCmdPipelineBarrier(frame.command(),VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_TRANSFER_BIT,
        VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,1,&barrier);
    copy.bufferOffset=1280;copy.imageSubresource.layerCount=1;
    vkCmdCopyImageToBuffer(frame.command(),barrier.image,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
    VkBufferMemoryBarrier host{};host.sType=VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
    host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex=host.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;host.buffer=buffer;host.size=1536;
    vkCmdPipelineBarrier(frame.command(),VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
        0,0,nullptr,1,&host,0,nullptr);
    check(frame.submit(queue),"submit rollover remainder");check(frame.wait(),"retire rollover remainder");
    void* mapped=nullptr;check(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&mapped),"map rollover readback");
    const auto* words=static_cast<const uint32_t*>(mapped);
    for(unsigned i=0;i<192;++i)require(words[i]==(0x1f000000u|(i/64+1u)),"rollover texture pixel");
    for(unsigned i=192;i<256;++i)require(words[i]==0x1f001234u,"repeat upload did not preserve the last write");
    for(unsigned i=256;i<384;++i)require(words[i]==0,"unused texture layer or dummy lost its zero initialization");
    vkUnmapMemory(device,memory);vkDestroyBuffer(device,buffer,nullptr);vkFreeMemory(device,memory,nullptr);
    // Retire one array after queue completion; its hole can be reused
    // without disturbing a different live array or the allocation ledger.
    const auto previousBytes=pool.allocatedBytes();
    pool.retire(handle);
    require(!pool.view(handle)&&pool.view(dummy),"retired texture remained visible");
    require(pool.releaseRetired()==1&&pool.allocatedBytes()<previousBytes&&pool.view(dummy),
            "retired texture allocation was not reclaimed");
    check(frame.begin(),"begin reuse of retired array slot");
    require(pool.beginFrame(frame.command(),frame.uploads()),"bind reused array slot");
    const auto recycled=pool.generate(8,8,2);
    require(recycled==handle,"retired slot was not recycled");
    pool.retire(recycled);
    require(pool.releaseRetired()==0,"bound decode released a referenced image");
    pool.endFrame();
    check(frame.submit(queue),"submit recycled array");check(frame.wait(),"retire recycled array");
    require(pool.releaseRetired()==1&&pool.view(dummy),"recycled array did not retire independently");
    frame.reset();pool.reset();

    // Reset must permit reinitializing the same pool. An upload which
    // cannot fit even an empty slot must not call the rollover callback.
    check(frame.initialize(physical,device,family,{1024,8,8,16}),"reinitialize rollover slot");
    check(frame.begin(),"begin impossible rollover request");
    require(pool.initialize(physical,device),"reinitialize rollover texture pool");
    context.count=0;context.command=frame.command();
    require(!pool.beginFrame(frame.command(),frame.uploads(),rollover,nullptr,900),
            "rollover accepted missing callback context");
    require(pool.beginFrame(frame.command(),frame.uploads(),rollover,&context,900),
            "bind impossible rollover fixture");
    const auto impossible=pool.generate(8,8,1);
    require(impossible!=0,"impossible rollover texture");
    pool.upload(impossible,8,8,0,pixels.data());
    require(pool.status()==VK_ERROR_OUT_OF_HOST_MEMORY&&context.count==0&&
            frame.uploads().used()==0&&!frame.submissionAccepted(),
            "impossible upload submitted speculative work");
    pool.endFrame();check(frame.discard(),"discard impossible upload");
    pool.reset();

    // A failed retirement is propagated without recording more uploads.
    check(frame.begin(),"begin failed rollover fixture");
    require(pool.initialize(physical,device),"reinitialize failed rollover pool");
    auto reject=[](void* opaque) noexcept ->VkResult {
        ++static_cast<Context*>(opaque)->count;
        return VK_ERROR_OUT_OF_HOST_MEMORY;
    };
    require(pool.beginFrame(frame.command(),frame.uploads(),reject,&context,256),
            "bind failed rollover fixture");
    const auto failure=pool.generate(8,8,4);
    require(failure!=0,"failed rollover texture");
    for(unsigned layer=0;layer<3;++layer)pool.upload(failure,8,8,layer,pixels.data());
    check(pool.status(),"pre-failure uploads");
    pool.upload(failure,8,8,3,pixels.data());
    require(pool.status()==VK_ERROR_OUT_OF_HOST_MEMORY&&context.count==1&&
            frame.uploads().used()==768&&!frame.submissionAccepted(),
            "failed rollover wrote or submitted an extra upload");
    pool.endFrame();check(frame.discard(),"discard failed rollover");
    pool.reset();

    // Inject a lost recording admission independently of the real Vulkan
    // device. No extra allocation, staging upload or final layout barrier
    // may be recorded after the nested callback poisons the frame.
    struct AdmissionContext {NativeFrameSlot* slot;VkResult forced=VK_SUCCESS;};
    auto admit=[](void* opaque) noexcept ->VkResult {
        auto& c=*static_cast<AdmissionContext*>(opaque);
        return c.forced!=VK_SUCCESS?c.forced:c.slot->recordingStatus();
    };
    for(auto error:{VK_ERROR_INITIALIZATION_FAILED,VK_ERROR_DEVICE_LOST})
      for(unsigned stage=0;stage<4;++stage){
        check(frame.begin(),"begin admission failure fixture");
        require(pool.initialize(physical,device),"initialize admission failure pool");
        AdmissionContext admission{&frame};
        require(!pool.beginFrame(frame.command(),frame.uploads(),nullptr,nullptr,0,admit,nullptr),
                "accepted missing admission context");
        require(!pool.beginFrame(frame.command(),frame.uploads(),nullptr,nullptr,0,nullptr,&admission),
                "accepted missing admission callback");
        if(stage==0){
            admission.forced=error;
            require(!pool.beginFrame(frame.command(),frame.uploads(),nullptr,nullptr,0,admit,&admission)&&
                    pool.status()==error&&!pool.allocatedBytes(),"failed initial admission");
        }else{
            require(pool.beginFrame(frame.command(),frame.uploads(),nullptr,nullptr,0,admit,&admission),
                    "bind admission failure fixture");
            const auto admittedHandle=pool.generate(8,8,2);
            require(admittedHandle&&!pool.view(admittedHandle),"initial admission texture");
            const auto bytes=pool.allocatedBytes();
            if(error==VK_ERROR_INITIALIZATION_FAILED)frame.abandonRecording();
            else admission.forced=error;
            require(frame.command(),"abandoned command needed for unwind was destroyed");
            if(stage==1)require(!pool.generate(8,8,1),"allocation after failed admission");
            if(stage==2)pool.upload(admittedHandle,8,8,0,pixels.data());
            if(stage==3)pool.endFrame();
            require(pool.status()==error&&pool.allocatedBytes()==bytes&&!frame.uploads().used()&&
                    !pool.view(admittedHandle),"failed admission recorded GPU work");
            admission.forced=VK_SUCCESS;
            require(!pool.generate(8,8,1),"failed admission was not latched");
        }
        pool.endFrame();
        check(frame.discard(),"discard admission failure fixture");
        pool.reset();
      }
    frame.reset();
    std::puts("PASS texture upload rollover, four persistent array layers and failure controls");
}

// Instantiate the ring against the exact upstream libretro v5 types.
// The simulated frontend waits for the real Vulkan queue and records
// the borrowed metadata pointer, just as a hardware frontend would.
static void executeRetroRing(VkPhysicalDevice physical,VkDevice device,uint32_t family) {
    struct Frontend {
        VkQueue queue{};
        uint32_t mask=5,index=1;
        unsigned waits=0,locks=0,unlocks=0,images=0;
        bool locked=false;
        const retro_vulkan_image* image=nullptr;
    } frontend;
    vkGetDeviceQueue(device,family,0,&frontend.queue);
    retro_hw_render_interface_vulkan interface{};
    interface.interface_type=RETRO_HW_RENDER_INTERFACE_VULKAN;
    interface.interface_version=RETRO_HW_RENDER_INTERFACE_VULKAN_VERSION;
    interface.handle=&frontend;interface.gpu=physical;interface.device=device;
    interface.queue=frontend.queue;interface.queue_index=family;
    interface.get_sync_index=[](void* h){return static_cast<Frontend*>(h)->index;};
    interface.get_sync_index_mask=[](void* h){return static_cast<Frontend*>(h)->mask;};
    interface.wait_sync_index=[](void* h){
        auto& f=*static_cast<Frontend*>(h);++f.waits;
        check(vkQueueWaitIdle(f.queue),"frontend sync index wait");
    };
    interface.lock_queue=[](void* h){
        auto& f=*static_cast<Frontend*>(h);require(!f.locked,"double queue lock");f.locked=true;++f.locks;
    };
    interface.unlock_queue=[](void* h){
        auto& f=*static_cast<Frontend*>(h);require(f.locked,"unbalanced queue unlock");f.locked=false;++f.unlocks;
    };
    interface.set_image=[](void* h,const retro_vulkan_image* image,uint32_t count,
                           const VkSemaphore* semaphores,uint32_t src){
        auto& f=*static_cast<Frontend*>(h);
        require(!f.locked&&image&&count==0&&!semaphores&&src==VK_QUEUE_FAMILY_IGNORED,
            "invalid libretro image publication");
        f.image=image;++f.images;
    };
    RetroFrameRing<retro_hw_render_interface_vulkan,retro_vulkan_image> ring;
    const FrameBudget budget{65536,8,8,16};
    check(ring.initialize(interface,budget),"libretro v5 ring");
    require(ring.begin({16,16})==VK_ERROR_INITIALIZATION_FAILED&&frontend.waits==0,
        "invalid sparse sync index accepted");
    frontend.index=0;
    check(ring.begin({16,16}),"first libretro slot");
    const auto firstUpload=ring.frame()->uploads().buffer();
    auto* const firstSlot=ring.frame();
    uint32_t data=7;VkDeviceSize offset{};
    check(ring.frame()->uploads().append(&data,sizeof(data),offset),"partial frame upload");
    VkDeviceSize firstQuad{},secondQuad{},cachedQuad{};
    check(ring.frame()->uploads().appendUnitQuad(firstQuad),"partial unit quad");
    check(ring.frame()->uploads().appendClipQuad(secondQuad),"partial clip quad");
    check(ring.frame()->uploads().appendUnitQuad(cachedQuad),"partial reused unit quad");
    require(firstQuad==4&&secondQuad==52&&cachedQuad==firstQuad&&
        ring.frame()->uploads().used()==100,"invalid partial quad layout");
    check(ring.submitPartial(),"submit and retire partial capture readback frame");
    require(ring.frame()->uploads().used()==0,"partial submission did not recycle uploads");
    check(ring.frame()->uploads().appendClipQuad(cachedQuad),"fresh partial clip quad");
    require(cachedQuad==0&&ring.frame()->uploads().used()==48,"stale clip quad after partial submission");
    check(ring.frame()->uploads().appendUnitQuad(cachedQuad),"fresh partial unit quad");
    require(cachedQuad==48&&ring.frame()->uploads().used()==96,"stale unit quad after partial submission");
    VkClearColorValue clear{};clear.float32[0]=1.f;clear.float32[3]=1.f;
    auto publish=[&](){
        require(ring.beginOutput(clear)&&ring.outputPass()&&ring.endOutput(),"record frontend output");
        check(ring.publish(),"publish frontend output");
        require(!ring.frame()&&frontend.image&&frontend.image->image_view&&
            frontend.image->image_layout==VK_IMAGE_LAYOUT_GENERAL&&
            frontend.image->create_info.image&&
            frontend.image->create_info.viewType==VK_IMAGE_VIEW_TYPE_2D&&
            frontend.image->create_info.subresourceRange.layerCount==1&&
            !frontend.image->create_info.pNext,"incorrect libretro image metadata");
    };
    // First publish uses the actual wrapper shader, including two distinct
    // array layers and a cursor in top-left output coordinates.
    RasterImage screens;
    check(screens.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{8,8},2,
        VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT,VK_IMAGE_ASPECT_COLOR_BIT,true),
        "wrapper screen array");
    const auto cmd=ring.frame()->command();
    VkImageMemoryBarrier transition{};
    transition.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    transition.oldLayout=VK_IMAGE_LAYOUT_UNDEFINED;transition.newLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    transition.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
    transition.srcQueueFamilyIndex=transition.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
    transition.image=screens.image();transition.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,2};
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,
        0,0,nullptr,0,nullptr,1,&transition);
    for(unsigned layer=0;layer<2;++layer){
        VkClearColorValue c{};c.float32[layer?2:0]=1;c.float32[3]=1;
        const VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,layer,1};
        vkCmdClearColorImage(cmd,screens.image(),VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,&c,1,&range);
    }
    transition.oldLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    transition.newLayout=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    transition.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;transition.dstAccessMask=VK_ACCESS_SHADER_READ_BIT;
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
        0,0,nullptr,0,nullptr,1,&transition);
    ScreenPresentation presentation;
    check(presentation.initialize(physical,device,ring.outputPass()),"wrapper pipeline");
    const ScreenVertex screenVertices[]{
        {0,0,0,0,0},{0,8,0,1,0},{16,8,1,1,0},{0,0,0,0,0},{16,0,1,0,0},{16,8,1,1,0},
        {0,8,0,0,1},{0,16,0,1,1},{16,16,1,1,1},{0,8,0,0,1},{16,8,1,0,1},{16,16,1,1,1}};
    const ScreenUniform uniform{16,16,1,0,{2,10,5,13},1,{}};
    check(presentation.record(ring,screens.view(),screenVertices,12,uniform),"wrapper layout/cursor draw");
    check(ring.publish(),"publish wrapper composition");
    require(frontend.image&&frontend.image->image_layout==VK_IMAGE_LAYOUT_GENERAL,
        "wrapper image metadata");
    // Simulate frontend sampling with an exact GPU readback of its borrowed
    // image. Queue ordering and transfer barriers protect its lifetime.
    NativeFrameSlot read;
    check(read.initialize(physical,device,family,{65536,8,8,16}),"wrapper readback slot");
    check(read.begin(),"wrapper readback begin");
    VkBufferCreateInfo bc{};bc.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bc.size=16*16*4;bc.usage=VK_BUFFER_USAGE_TRANSFER_DST_BIT;bc.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
    VkBuffer buffer{};check(vkCreateBuffer(device,&bc,nullptr,&buffer),"wrapper readback buffer");
    VkMemoryRequirements req{};vkGetBufferMemoryRequirements(device,buffer,&req);
    VkMemoryAllocateInfo ai{};ai.sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;ai.allocationSize=req.size;
    require(memoryType(physical,req.memoryTypeBits,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|
        VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,ai.memoryTypeIndex),"wrapper readback memory type");
    VkDeviceMemory memory{};check(vkAllocateMemory(device,&ai,nullptr,&memory),"wrapper readback memory");
    check(vkBindBufferMemory(device,buffer,memory,0),"wrapper readback bind");
    transition.image=frontend.image->create_info.image;
    transition.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
    transition.oldLayout=transition.newLayout=VK_IMAGE_LAYOUT_GENERAL;
    transition.srcAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    transition.dstAccessMask=VK_ACCESS_TRANSFER_READ_BIT;
    vkCmdPipelineBarrier(read.command(),VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
        VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,1,&transition);
    VkBufferImageCopy copy{};copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
    copy.imageExtent={16,16,1};
    vkCmdCopyImageToBuffer(read.command(),transition.image,VK_IMAGE_LAYOUT_GENERAL,buffer,1,&copy);
    VkBufferMemoryBarrier host{};host.sType=VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
    host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex=host.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
    host.buffer=buffer;host.size=VK_WHOLE_SIZE;
    vkCmdPipelineBarrier(read.command(),VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
        0,0,nullptr,1,&host,0,nullptr);
    check(read.submit(frontend.queue,interface.handle,interface.lock_queue,interface.unlock_queue),"wrapper readback submit");
    check(read.wait(),"wrapper readback retire");
    void* mapped{};check(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&mapped),"wrapper readback map");
    const auto* pixels=static_cast<const uint8_t*>(mapped);
    for(unsigned y=0;y<16;++y)for(unsigned x=0;x<16;++x){
        const bool cursor=x>=2&&x<5&&y>=10&&y<13;
        const bool top=y<8;
        const auto* pixel=pixels+4*(y*16+x);
        require(pixel[0]==((top!=cursor)?255:0)&&pixel[1]==(cursor?255:0)&&
            pixel[2]==((!top!=cursor)?255:0)&&pixel[3]==255,"wrapper layout/cursor orientation mismatch");
    }
    vkUnmapMemory(device,memory);vkDestroyBuffer(device,buffer,nullptr);vkFreeMemory(device,memory,nullptr);
    read.reset();presentation.reset();screens.reset();
    std::puts("PASS real Vulkan Libretro screen layout and cursor pixel readback");
    const auto* first=frontend.image;
    const auto firstImage=first->create_info.image;
    auto srgb=first->create_info;srgb.format=VK_FORMAT_R8G8B8A8_SRGB;
    VkImageView alternate{};
    check(vkCreateImageView(device,&srgb,nullptr,&alternate),"mutable frontend sRGB view");
    vkDestroyImageView(device,alternate,nullptr);
    frontend.index=2;
    check(ring.begin({16,16}),"second sparse slot");
    auto* const secondSlot=ring.frame();
    const auto secondUpload=secondSlot->uploads().buffer();
    publish();
    require(frontend.image!=first&&first->create_info.image==firstImage,"borrowed slot overwritten");
    frontend.index=0;
    check(ring.begin({16,16}),"reuse retired first slot");
    publish();
    require(frontend.image==first&&frontend.image->create_info.image==firstImage,"stable slot not reused");
    check(ring.begin({32,16}),"resize retired slot");
    require(ring.outputExtent().width==32,"output size not recreated");
    require(ring.frame()==firstSlot&&ring.frame()->uploads().buffer()==firstUpload,
        "resize discarded reusable native frame resources");
    require(ring.beginOutput(clear),"discard active output");
    check(ring.discard(),"discard unsubmitted render pass");
    check(ring.begin({32,16}),"begin after discard");
    publish();
    check(vkQueueWaitIdle(frontend.queue),"frontend idle for mask change");
    frontend.mask=3;frontend.index=0;
    check(ring.begin({32,16}),"retain overlapping sync index");
    require(ring.frame()==firstSlot&&ring.frame()->uploads().buffer()==firstUpload,
        "mask change discarded surviving frame resources");
    check(ring.discard(),"discard retained sync-index frame");
    frontend.index=1;
    check(ring.begin({16,16}),"acquire provisionally migrated sync index");
    require(ring.frame()==secondSlot&&ring.frame()->uploads().buffer()==secondUpload,
        "retained-first mask change discarded reusable obsolete arena");
    check(ring.discard(),"discard provisionally migrated frame");
    check(vkQueueWaitIdle(frontend.queue),"frontend idle for second mask change");
    frontend.mask=4;frontend.index=2;
    check(ring.begin({8,8}),"reconfigure sync mask");
    require(ring.frame()==firstSlot&&ring.frame()->uploads().buffer()==firstUpload&&ring.outputExtent().width==8,
        "new sync index did not reuse retired obsolete frame arena");
    publish();
    check(ring.begin({8,8}),"begin terminal unpublished engine frame");
    require(ring.beginOutput(clear),"record terminal output");
    require(ring.submitWithoutPresentation()==VK_ERROR_INITIALIZATION_FAILED,
        "unpublished submission accepted open render pass");
    require(ring.endOutput(),"finish terminal output");
    const unsigned locksBefore=frontend.locks;
    check(ring.submitWithoutPresentation(),"retire valid engine commands without frontend image");
    require(!ring.frame()&&frontend.images==5&&frontend.locks==locksBefore+1,
        "terminal submission did not retire exactly once without publishing");
    require(ring.begin({8,8})==VK_ERROR_INITIALIZATION_FAILED,"terminal ring reused");
    ring.reset();
    require(frontend.images==5&&frontend.waits==9&&frontend.locks==frontend.unlocks&&!frontend.locked,
        "frontend lifecycle callbacks unbalanced");
    // Exercise the abort path after the queue accepted commands, but
    // before publication. No reset of the pending buffer is permitted.
    check(ring.initialize(interface,budget),"reinitialize accepted abort ring");
    check(ring.begin({8,8}),"begin accepted abort frame");
    require(ring.beginOutput(clear)&&ring.endOutput(),"record accepted abort output");
    auto* accepted=ring.frame();
    check(accepted->submit(frontend.queue,interface.handle,interface.lock_queue,interface.unlock_queue),
          "accept engine commands without publication");
    require(accepted->submissionAccepted()&&!accepted->command(),"accepted frame still recording");
    check(ring.discard(),"retire accepted frame during abort");
    check(accepted->wait(0),"already retired accepted frame");
    require(!ring.frame()&&accepted->submissionAccepted()&&frontend.images==5,
            "accepted abort reset commands or published output");
    require(ring.begin({8,8})==VK_ERROR_INITIALIZATION_FAILED,"accepted abort reused output layout");
    ring.reset();
    require(frontend.images==5&&frontend.locks==frontend.unlocks&&!frontend.locked,
            "accepted abort frontend callbacks unbalanced");
    // The device is actually idle here. Inject the loss notification
    // without forcing a real driver loss: neither owner may call queue
    // wait, acquire another frontend index, or submit after the signal.
    auto sharedHealth=std::make_shared<VulkanQueueHealth>();
    check(ring.initialize(interface,budget,sharedHealth),"shared health ring");
    check(ring.begin({8,8}),"shared health frame");
    auto* const lossFrame=ring.frame();
    require(lossFrame->queueHealth()==sharedHealth.get()&&
        lossFrame->descriptors().hasCapacity({1,1,1}),"frame arena lost shared context identity");
    TextureArrayPool lossTextures;
    require(lossTextures.initialize(physical,device)&&
        lossTextures.beginFrame(lossFrame->command(),lossFrame->uploads(),
            nullptr,nullptr,0,nullptr,nullptr,lossFrame->queueHealth()),
        "shared health texture pool");
    const auto lossTexture=lossTextures.generate(8,8,2);
    require(lossTexture,"shared health texture allocation");
    const auto lossBytes=lossTextures.allocatedBytes();
    Ds2DInputs lossInputs;
    check(lossInputs.initialize(physical,device,1,sharedHealth.get()),"shared health 2D inputs");
    check(lossInputs.prepareMosaic(lossFrame->command(),lossFrame->uploads()),"shared health mosaic upload");
    require(lossInputs.mosaic(),"prepared mosaic view unavailable");
    DsAuxInputs lossAux;
    check(lossAux.initialize(physical,device,sharedHealth.get()),"shared health auxiliary inputs");
    SampledColorLayers lossLayers;
    check(lossLayers.initialize(physical,device,{8,8},2,true,sharedHealth.get()),"shared health color layers");
    require(lossLayers.prepare(lossFrame->command())&&lossLayers.ready(),"shared health color initialization");
    CaptureTargets lossCapture;
    check(lossCapture.initialize(physical,device,VK_NULL_HANDLE,1,generated::capture,
        generated::capture_downscale,256ull*1024*1024,sharedHealth.get()),"shared health capture");
    require(lossCapture.checkpointSubmitted()&&lossCapture.hasSubmittedCheckpoint(),"capture layout checkpoint");
    DisplayTarget lossDisplay;
    check(lossDisplay.initialize(physical,device,VK_NULL_HANDLE,1,generated::display,sharedHealth.get()),"shared health display");
    Scene2DTargets lossScene;
    check(lossScene.initialize(physical,device,VK_NULL_HANDLE,1,generated::bg_layer,generated::sprite_pre,
        generated::sprite,generated::compositor,128ull*1024*1024,sharedHealth.get()),"shared health 2D scene");
    VkDeviceSize lossQuad{};
    check(lossFrame->uploads().appendUnitQuad(lossQuad),"shared health unit quad");
    SampledColorLayers lossCopy;
    check(lossCopy.initialize(physical,device,{8,8},2,true,sharedHealth.get()),"shared health copy layers");
    const VkRect2D invalidCopy{{0,0},{9,8}},validCopy{{0,0},{8,8}};
    bool preparedCopy=true;
    require(!lossLayers.copyRows(lossFrame->command(),0,lossCopy,0,&invalidCopy,1)&&
        lossCopy.checkpointColorState(preparedCopy)&&!preparedCopy&&!lossCopy.ready(),
        "invalid color copy initialized its destination");
    require(lossLayers.copyRows(lossFrame->command(),0,lossCopy,0,&validCopy,1)&&lossCopy.ready(),
        "valid color copy after rejected request failed");
    // Exercise the common RasterProgram owner independently of an explicit
    // per-call health parameter, and a direct render target.
    RasterProgram lossProgram;
    check(lossProgram.initialize(device,generated::bg_layer,sharedHealth.get()),"shared health raster program");
    RasterTarget lossTarget;
    TargetAttachment lossAttachment{};
    // A one-layer view is required for the direct framebuffer.
    VkImageView lossLayerView{};
    check(lossLayers.image().layerView(0,VK_IMAGE_ASPECT_COLOR_BIT,lossLayerView),"shared health layer view");
    lossAttachment.view=lossLayerView;lossAttachment.format=VK_FORMAT_R8G8B8A8_UNORM;
    check(lossTarget.initialize(device,{8,8},&lossAttachment,1,nullptr,sharedHealth.get()),"shared health render target");
    VkPipeline lossPipeline{};
    check(lossProgram.createPipeline(lossTarget.pass(),0,RasterState{},VK_NULL_HANDLE,lossPipeline),
        "implicit shared health pipeline");
    VkDescriptorSet lossSet{};
    check(lossFrame->descriptors().allocate(lossProgram,lossSet),"shared health raster descriptor");
    const uint32_t lossBg=0;
    const auto lossUploadBytes=lossFrame->uploads().used();
    sharedHealth->observe(VK_ERROR_DEVICE_LOST);
    lossQuad=UINT64_MAX;
    require(lossFrame->uploads().appendUnitQuad(lossQuad)==VK_ERROR_DEVICE_LOST&&lossQuad==UINT64_MAX&&
        lossFrame->uploads().used()==lossUploadBytes,"cached unit quad admitted after device loss");
    VkPipeline rejectedPipeline{};
    const VkViewport lossViewport{0,0,8,8,0,1};
    const VkRect2D lossRect{{0,0},{8,8}};
    const VkClearValue lossClear{};
    require(lossProgram.createPipeline(lossTarget.pass(),0,RasterState{},VK_NULL_HANDLE,rejectedPipeline)==VK_ERROR_DEVICE_LOST&&
        !rejectedPipeline&&!lossTarget.begin(lossFrame->command(),&lossClear,1)&&
        !lossProgram.record(lossFrame->command(),lossPipeline,lossSet,lossFrame->uploads().buffer(),0,
            VK_NULL_HANDLE,0,6,lossViewport,lossRect,&lossBg,sizeof(lossBg)),
        "direct render target or program admitted work after shared loss");
    bool lostCheckpoint=false;
    require(!lossLayers.ready()&&!lossLayers.prepare(lossFrame->command())&&
        !lossLayers.begin(lossFrame->command(),0)&&!lossLayers.checkpointColorState(lostCheckpoint),
        "color layers admitted work after shared loss");
    require(!lossLayers.copyRows(lossFrame->command(),0,lossCopy,0,&validCopy,1)&&
        !lossCopy.ready()&&!ring.beginOutput(clear)&&!ring.endOutput(),
        "color copy or output ring admitted work after shared loss");
    require(!lossCapture.hasSubmittedCheckpoint()&&!lossCapture.restoreSubmitted()&&
        !lossCapture.checkpointSubmitted()&&!lossCapture.prepare(lossFrame->command())&&
        !lossDisplay.beginFrame()&&!lossScene.prepare(lossFrame->command()),"capture/display admitted work after loss");
    ambient::melonds::DsSpriteConfig lostSprites{};
    require(lossScene.recordSpritePre(lossFrame->command(),lostSprites,0,VK_NULL_HANDLE,VK_NULL_HANDLE,
        lossFrame->uploads(),lossFrame->descriptors())==VK_ERROR_DEVICE_LOST,
        "empty sprite batch masked device loss");
    uint16_t lossWords[256]{};
    const std::bitset<256> noDirtyRows;
    require(!lossInputs.mosaic()&&
        lossInputs.prepareMosaic(lossFrame->command(),lossFrame->uploads())==VK_ERROR_DEVICE_LOST&&
        lossInputs.updatePaletteRows(lossFrame->command(),lossFrame->uploads(),false,lossWords,256,0,1)==VK_ERROR_DEVICE_LOST&&
        lossAux.update(lossFrame->command(),lossFrame->uploads(),0,lossWords,1)==VK_ERROR_DEVICE_LOST&&
        lossAux.updateDirtyRows(lossFrame->command(),lossFrame->uploads(),0,noDirtyRows,lossWords)==VK_ERROR_DEVICE_LOST&&
        !lossAux.view(),"2D input resources admitted work after shared loss");
    require(lossFrame->recordingStatus()==VK_ERROR_DEVICE_LOST&&
        !lossFrame->descriptors().hasCapacity({1,1,1})&&
        lossFrame->descriptors().discardUnsubmitted()==VK_ERROR_DEVICE_LOST,
        "descriptor arena admitted work after shared loss");
    uint32_t lossPixels[64]{};
    require(!lossTextures.generate(8,8,1),"texture allocation after shared loss");
    lossTextures.upload(lossTexture,8,8,0,lossPixels);
    lossTextures.endFrame();
    require(lossTextures.status()==VK_ERROR_DEVICE_LOST&&
        lossTextures.allocatedBytes()==lossBytes&&!lossTextures.view(lossTexture)&&
        lossFrame->uploads().used()==lossUploadBytes,"texture transfer admitted work after shared loss");
    const auto lossLocks=frontend.locks,lossWaits=frontend.waits;
    require(ring.deviceLost()&&ring.publish()==VK_ERROR_DEVICE_LOST&&
            ring.submitPartial()==VK_ERROR_DEVICE_LOST&&ring.discard()==VK_ERROR_DEVICE_LOST,
            "ring did not latch renderer device loss");
    check(ring.tryReset(),"lost-device teardown");
    // Discard the unsubmitted command buffer before releasing its images.
    vkDestroyPipeline(device,lossPipeline,nullptr);lossProgram.reset();lossTarget.reset();
    vkDestroyImageView(device,lossLayerView,nullptr);
    lossCopy.reset();lossTextures.reset();lossAux.reset();lossInputs.reset();lossLayers.reset();
    lossScene.reset();lossDisplay.reset();lossCapture.reset();
    require(frontend.locks==lossLocks&&frontend.waits==lossWaits&&frontend.images==5,
            "lost ring called frontend or queue after device loss");
    // An abandoned recording retains its command buffer for unwinding, but
    // must not allocate presentation resources, begin a pass or submit.
    check(ring.initialize(interface,budget),"abandoned output ring");
    check(ring.begin({16,16}),"abandoned output frame");
    check(presentation.initialize(physical,device,ring.outputPass()),"abandoned output pipeline");
    check(screens.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{8,8},2,
        VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT,VK_IMAGE_ASPECT_COLOR_BIT,true),
        "abandoned output input");
    auto* abandoned=ring.frame();
    abandoned->abandonRecording();
    require(abandoned->command()&&ring.recordingStatus()==VK_ERROR_INITIALIZATION_FAILED,
            "abandonment destroyed recording handle or admitted output");
    require(presentation.record(ring,screens.view(),screenVertices,12,uniform)==VK_ERROR_INITIALIZATION_FAILED&&
            !abandoned->uploads().used(),"abandoned presentation wrote staging data");
    require(!ring.beginOutput(clear)&&!ring.endOutput()&&
            ring.submitWithoutPresentation()==VK_ERROR_INITIALIZATION_FAILED&&
            !abandoned->submissionAccepted(),"abandoned output recorded or submitted");
    check(ring.discard(),"discard abandoned output");
    ring.reset();presentation.reset();screens.reset();
    check(ring.initialize(interface,budget),"fresh context after loss");
    check(ring.begin({8,8}),"fresh context frame");
    check(ring.discard(),"fresh context discard");
    ring.reset();
    // Derive a tight ring limit from actual Vulkan memory requirements,
    // not width*height or the requested upload capacity. Test both initial
    // admission and replacement without permitting a transient overbudget.
    NativeFrameSlot probe;
    check(probe.initialize(physical,device,family,budget),"budget upload probe");
    const auto upload=probe.allocationBytes();
    probe.reset();
    VkDeviceSize probedUpload=0,requiredUpload=0;
    check(NativeFrameSlot::probeUpload(physical,device,budget,probedUpload),
        "requirements-only native upload probe");
    require(probedUpload==upload,"requirements-only upload probe differs from actual allocation");
    require(probe.initialize(physical,device,family,budget,upload-1,&requiredUpload)==VK_ERROR_OUT_OF_DEVICE_MEMORY&&
        requiredUpload==upload&&!probe.allocationBytes(),"exact upload budget deficit not reported");
    check(probe.initialize(physical,device,family,budget,upload,&requiredUpload),"exact-fit native upload allocation");
    require(!requiredUpload,"successful upload allocation reported a deficit");
    probe.reset();
    constexpr auto outputUsage=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_TRANSFER_SRC_BIT|
        VK_IMAGE_USAGE_SAMPLED_BIT;
    VkDeviceSize small{},large{};
    check(RasterImage::probeAllocation(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{16,16},1,
        outputUsage,small,VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT),"small output memory probe");
    check(RasterImage::probeAllocation(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{512,512},1,
        outputUsage,large,VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT),"large output memory probe");
    require(upload>=budget.uploadBytes&&small>1&&large>small&&upload<=UINT64_MAX-small,
        "unexpected Vulkan allocation requirements");
    require(probe.initialize(physical,device,family,budget,upload-1)==VK_ERROR_OUT_OF_DEVICE_MEMORY&&
        !probe.allocationBytes(),"upload exceeded explicit allocation limit");
    FrameBudget tight=budget;tight.ringBytes=upload+small-1;
    frontend.mask=5;frontend.index=0;
    check(ring.initialize(interface,tight),"one-byte-short ring");
    require(ring.begin({16,16})==VK_ERROR_OUT_OF_DEVICE_MEMORY&&!ring.frame(),
        "initial output exceeded ring budget");
    ring.reset();
    ++tight.ringBytes;
    check(ring.initialize(interface,tight),"exactly-sized ring");
    check(ring.begin({16,16}),"first slot fits exact ring budget");
    const auto tightUpload=ring.frame()->uploads().buffer();
    publish();
    frontend.index=2;
    require(ring.begin({16,16})==VK_ERROR_OUT_OF_DEVICE_MEMORY&&!ring.frame(),
        "second sparse slot exceeded ring budget");
    frontend.index=0;
    check(ring.begin({16,16}),"existing slot survives failed second allocation");
    require(ring.frame()->uploads().buffer()==tightUpload,"budget rejection replaced existing upload");
    check(ring.discard(),"retire exact-budget slot");
    check(vkQueueWaitIdle(frontend.queue),"idle for exact-budget mask change");
    frontend.mask=4;frontend.index=2;
    check(ring.begin({16,16}),"move existing arena without double allocation");
    require(ring.frame()->uploads().buffer()==tightUpload,"budgeted mask migration reallocated upload");
    check(ring.discard(),"retire moved slot");
    require(ring.begin({512,512})==VK_ERROR_OUT_OF_DEVICE_MEMORY&&!ring.frame(),
        "resized output exceeded aggregate budget");
    ring.reset();
    // Two old slots exactly fill the budget. The old large output is
    // transplanted to an unacquired index; resizing the surviving small
    // slot must drop that provisional reservation before allocation.
    require(upload<=UINT64_MAX/2&&small<=UINT64_MAX-2*upload&&
        large<=UINT64_MAX-2*upload-small,"two-slot budget overflow");
    tight.ringBytes=2*upload+small+large;
    frontend.mask=5;frontend.index=0;
    check(ring.initialize(interface,tight),"two-slot exact-budget migration");
    check(ring.begin({16,16}),"small surviving slot");
    auto* const survivor=ring.frame();
    const auto survivorUpload=survivor->uploads().buffer();
    publish();
    frontend.index=2;
    check(ring.begin({512,512}),"large obsolete slot fits exact budget");
    publish();
    check(vkQueueWaitIdle(frontend.queue),"idle for budgeted retained-first transition");
    frontend.mask=3;frontend.index=0;
    check(ring.begin({512,512}),"resize after evicting unused transplanted arena");
    require(ring.frame()==survivor&&survivor->uploads().buffer()==survivorUpload,
        "provisional eviction destroyed surviving arena");
    publish();
    frontend.index=1;
    check(ring.begin({16,16}),"new index fits after provisional eviction");
    publish();
    ring.reset();
    // With no accepted core submission and no frontend image leases,
    // the initialized ring has no work to retire on the graphics queue.
    const auto emptyLocks=frontend.locks;
    check(ring.initialize(interface,tight),"empty ring retirement");
    check(ring.tryReset(),"empty ring reset without queue wait");
    require(frontend.locks==emptyLocks,"empty ring waited on unrelated queue work");
    check(ring.initialize(interface,tight),"unsubmitted ring retirement");
    frontend.mask=1;frontend.index=0;
    check(ring.begin({16,16}),"record without submitting");
    check(ring.discard(),"discard unsubmitted ring");
    check(ring.tryReset(),"unsubmitted ring reset");
    require(frontend.locks==emptyLocks,"unsubmitted ring waited on graphics queue");
    // With sufficient memory a retained-first resize must not evict an
    // unused transplanted arena. Acquire it afterwards at its old extent.
    require(large<=(UINT64_MAX-2*upload)/2,"roomy ring budget overflow");
    tight.ringBytes=2*upload+2*large;
    frontend.mask=5;frontend.index=0;
    check(ring.initialize(interface,tight),"roomy retained-first migration");
    check(ring.begin({16,16}),"roomy surviving slot");publish();
    frontend.index=2;
    check(ring.begin({512,512}),"roomy obsolete slot");
    auto* const migrated=ring.frame();
    const auto migratedUpload=migrated->uploads().buffer();
    publish();
    check(vkQueueWaitIdle(frontend.queue),"idle for roomy retained-first transition");
    frontend.mask=3;frontend.index=0;
    check(ring.begin({512,512}),"roomy resize preserves reservation");publish();
    frontend.index=1;
    check(ring.begin({512,512}),"acquire preserved migrated slot");
    require(ring.frame()==migrated&&ring.frame()->uploads().buffer()==migratedUpload,
        "successful resize unnecessarily evicted idle arena");
    publish();ring.reset();
    // New slot allocation, rather than a resize, must also preserve
    // unused migrated arenas when affordable. With the tight two-slot
    // budget it must evict the unacquired donor and retry instead.
    require(upload<=UINT64_MAX/3&&small<=(UINT64_MAX-3*upload)/3,
        "three-slot budget overflow");
    for(bool roomy:{false,true}){
        tight.ringBytes=(roomy?3:2)*(upload+small);
        frontend.mask=5;frontend.index=0;
        check(ring.initialize(interface,tight),"new-slot migration budget");
        check(ring.begin({16,16}),"new-slot surviving index");publish();
        frontend.index=2;
        check(ring.begin({16,16}),"new-slot donor index");
        const auto donorUpload=ring.frame()->uploads().buffer();
        publish();
        check(vkQueueWaitIdle(frontend.queue),"idle for new-slot migration");
        frontend.mask=11;frontend.index=0;
        check(ring.begin({16,16}),"retain existing index before new allocation");publish();
        frontend.index=3;
        check(ring.begin({16,16}),"allocate new index with conditional idle eviction");publish();
        frontend.index=1;
        if(roomy){
            check(ring.begin({16,16}),"acquire preserved new-slot donor");
            require(ring.frame()->uploads().buffer()==donorUpload,
                "affordable new allocation unnecessarily evicted donor");
            publish();
        }else{
            require(ring.begin({16,16})==VK_ERROR_OUT_OF_DEVICE_MEMORY&&!ring.frame(),
                "tight new-slot admission exceeded two-slot budget");
        }
        ring.reset();
    }
    // The acquired new index should get the donor whose output already
    // matches the requested extent, not the first obsolete numeric index.
    tight.ringBytes=2*upload+small+large;
    frontend.mask=5;frontend.index=0;
    check(ring.initialize(interface,tight),"extent-matched migration ring");
    check(ring.begin({16,16}),"small obsolete output");publish();
    frontend.index=2;
    check(ring.begin({512,512}),"large obsolete output");
    auto* const matching=ring.frame();
    const auto matchingUpload=matching->uploads().buffer();
    publish();
    const auto matchingImage=frontend.image->create_info.image;
    check(vkQueueWaitIdle(frontend.queue),"idle for exact-extent migration");
    frontend.mask=10;frontend.index=1;
    check(ring.begin({512,512}),"acquire exact-extent donor");
    require(ring.frame()==matching&&ring.frame()->uploads().buffer()==matchingUpload,
        "migration ignored exact-extent donor");
    publish();
    require(frontend.image->create_info.image==matchingImage,"matching output was unnecessarily replaced");
    frontend.index=3;
    check(ring.begin({16,16}),"acquire remaining small donor");publish();
    ring.reset();
    // The layout can change between mask migration and first acquisition
    // of an unused donor. Both migrated images should survive the exchange.
    require(large<=UINT64_MAX-3*(upload+small),"selective eviction budget overflow");
    tight.ringBytes=3*upload+2*small+large;
    frontend.mask=21;frontend.index=0;
    check(ring.initialize(interface,tight),"provisional extent exchange ring");
    check(ring.begin({16,16}),"exchange surviving slot");publish();
    frontend.index=2;
    check(ring.begin({512,512}),"exchange large donor");
    auto* const exchangeLarge=ring.frame();
    publish();const auto exchangeLargeImage=frontend.image->create_info.image;
    frontend.index=4;
    check(ring.begin({16,16}),"exchange small donor");
    auto* const exchangeSmall=ring.frame();
    publish();const auto exchangeSmallImage=frontend.image->create_info.image;
    check(vkQueueWaitIdle(frontend.queue),"idle for provisional extent exchange");
    frontend.mask=11;frontend.index=0;
    check(ring.begin({16,16}),"retained first acquisition");publish();
    frontend.index=1;
    check(ring.begin({512,512}),"exchange with matching unused donor");
    require(ring.frame()==exchangeLarge,"matching provisional arena was not exchanged");
    publish();require(frontend.image->create_info.image==exchangeLargeImage,"exchange recreated large output");
    frontend.index=3;
    check(ring.begin({16,16}),"acquire exchanged small donor");
    require(ring.frame()==exchangeSmall,"exchange lost displaced arena");
    publish();require(frontend.image->create_info.image==exchangeSmallImage,"exchange recreated small output");
    ring.reset();

    // Three original slots: after the retained index resizes, only one
    // provisional arena is needed to satisfy its exact allocation deficit.
    tight.ringBytes=3*upload+2*small+large;
    frontend.mask=21;frontend.index=0;
    check(ring.initialize(interface,tight),"selective eviction ring");
    check(ring.begin({16,16}),"selective surviving slot");publish();
    frontend.index=2;
    check(ring.begin({16,16}),"selective small donor");
    const auto smallDonorUpload=ring.frame()->uploads().buffer();
    publish();
    frontend.index=4;
    check(ring.begin({512,512}),"selective large donor");
    const auto largeDonorUpload=ring.frame()->uploads().buffer();
    publish();
    check(vkQueueWaitIdle(frontend.queue),"idle for selective eviction");
    frontend.mask=11;frontend.index=0;
    check(ring.begin({512,512}),"resize with exact selective eviction");publish();
    // The large donor was provisionally assigned to index 1 (extent
    // match); the other donor to index 3. Respect the actual driver
    // sizes: the smaller donor may itself cover the exact deficit.
    const bool smallSuffices=upload+small>=large-small;
    frontend.index=smallSuffices?1:3;
    check(ring.begin(smallSuffices?VkExtent2D{512,512}:VkExtent2D{16,16}),
        "acquire preserved donor after selective resize");
    require(ring.frame()->uploads().buffer()==(smallSuffices?largeDonorUpload:smallDonorUpload),
        "exact budget resize evicted more reservations than required");
    publish();ring.reset();

    // An impossible new-slot request must leave both provisional
    // donors intact; the old ring can still acquire them normally.
    tight.ringBytes=2*(upload+small);
    frontend.mask=5;frontend.index=0;
    check(ring.initialize(interface,tight),"impossible budget ring");
    check(ring.begin({16,16}),"impossible request survivor");publish();
    frontend.index=2;
    check(ring.begin({16,16}),"impossible request donor");
    auto* const impossibleDonor=ring.frame();
    publish();const auto impossibleImage=frontend.image->create_info.image;
    check(vkQueueWaitIdle(frontend.queue),"idle for impossible new slot");
    frontend.mask=11;frontend.index=0;
    check(ring.begin({16,16}),"retain index before impossible request");publish();
    frontend.index=3;
    // Query a supported larger image whose requirements exceed a
    // complete donor's available output budget.
    if(large>small){
        require(ring.begin({512,512})==VK_ERROR_OUT_OF_DEVICE_MEMORY&&!ring.frame(),
            "impossible new slot unexpectedly admitted");
    }
    frontend.index=1;
    check(ring.begin({16,16}),"acquire donor after impossible request");
    require(ring.frame()==impossibleDonor,"impossible request discarded idle donor");
    publish();require(frontend.image->create_info.image==impossibleImage,"impossible request recreated donor image");
    ring.reset();

    // New slots rejected either before upload allocation or during
    // output admission must release only the smaller sufficient donor.
    // The early case also checks the requirements-only buffer probe.
    require(upload<UINT64_MAX/4&&small<=(UINT64_MAX-4*upload-1)/2&&
        large<=UINT64_MAX-4*upload-2*small-1,"selective new slot budget overflow");
    for(bool early:{false,true}){
    tight.ringBytes=(early?3:4)*upload+2*small+large+unsigned(!early);
    frontend.mask=21;frontend.index=0;
    check(ring.initialize(interface,tight),"selective new slot ring");
    check(ring.begin({16,16}),"selective new slot survivor");publish();
    frontend.index=2;
    check(ring.begin({16,16}),"selective new slot small donor");publish();
    frontend.index=4;
    check(ring.begin({512,512}),"selective new slot large donor");
    const auto retainedLarge=ring.frame()->uploads().buffer();
    publish();
    check(vkQueueWaitIdle(frontend.queue),"idle for selective new-slot allocation");
    frontend.mask=43;frontend.index=0;
    check(ring.begin({16,16}),"retain index before selective new allocation");publish();
    frontend.index=5;
    check(ring.begin({16,16}),"new slot after selective reclaim");publish();
    frontend.index=3;
    check(ring.begin({512,512}),"acquire preserved large donor");
    require(ring.frame()->uploads().buffer()==retainedLarge,
        "known combined budget deficit discarded unnecessary large donor");
    publish();ring.reset();
    }
    std::puts("PASS exact driver allocation limits, sparse budget admission, resize and mask migration");
    std::puts("PASS libretro v5 sparse sync slots, partial submit, mutable image metadata, discard, resize and shared loss");
}

int main() {
    testAcquireHandle();
    VkApplicationInfo app{};
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.apiVersion = VK_API_VERSION_1_1;
    VkInstanceCreateInfo ic{};
    ic.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ic.pApplicationInfo = &app;
    VkInstance instance{};
    check(vkCreateInstance(&ic, nullptr, &instance), "create instance");
    uint32_t count = 0;
    check(vkEnumeratePhysicalDevices(instance, &count, nullptr), "enumerate physical devices");
    require(count > 0, "no Vulkan device");
    std::vector<VkPhysicalDevice> devices(count);
    check(vkEnumeratePhysicalDevices(instance, &count, devices.data()), "enumerate physical devices");
    VkPhysicalDevice physical = devices[0];
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, nullptr);
    std::vector<VkQueueFamilyProperties> families(count);
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, families.data());
    uint32_t family = 0;
    while (family < count && !(families[family].queueFlags & VK_QUEUE_GRAPHICS_BIT)) ++family;
    require(family < count, "no graphics queue");
    VkPhysicalDeviceFeatures supported{};
    vkGetPhysicalDeviceFeatures(physical, &supported);
    require(supported.independentBlend, "independent attachment masks required");
    VkPhysicalDeviceFeatures features{};
    features.independentBlend = VK_TRUE;
    const float priority = 1.0f;
    VkDeviceQueueCreateInfo queue{};
    queue.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    queue.queueFamilyIndex = family;
    queue.queueCount = 1;
    queue.pQueuePriorities = &priority;
    VkDeviceCreateInfo dc{};
    dc.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    dc.queueCreateInfoCount = 1;
    dc.pQueueCreateInfos = &queue;
    dc.pEnabledFeatures = &features;
    VkDevice device{};
    check(vkCreateDevice(physical, &dc, nullptr, &device), "create device");
    // Run the real core negotiation callback, not just a mock interface.
    retro_vulkan_context negotiated{};
    bool requestedIndependentBlend=false;
    const auto& negotiation=RetroDeviceNegotiation::interface();
    const auto createDevice=[](VkPhysicalDevice gpu,void* opaque,const VkDeviceCreateInfo* info)->VkDevice {
        *static_cast<bool*>(opaque)=info&&info->pEnabledFeatures&&info->pEnabledFeatures->independentBlend;
        VkDevice result{};
        if(vkCreateDevice(gpu,info,nullptr,&result)!=VK_SUCCESS)return VK_NULL_HANDLE;
        return result;
    };
    require(!negotiation.create_device2(&negotiated,instance,physical,VK_NULL_HANDLE,nullptr,
        createDevice,&requestedIndependentBlend),"missing loader accepted");
    require(negotiation.create_device2(&negotiated,instance,physical,VK_NULL_HANDLE,vkGetInstanceProcAddr,
        createDevice,&requestedIndependentBlend),"native Libretro v2 negotiation");
    require(requestedIndependentBlend&&negotiated.queue&&negotiated.device&&
        negotiated.gpu==physical&&RetroDeviceNegotiation::accepts(
            negotiated.gpu,negotiated.device,negotiated.queue,negotiated.queue_family_index)&&
        !RetroDeviceNegotiation::accepts(physical,device,negotiated.queue,negotiated.queue_family_index),
        "negotiated device identity/feature contract");
    require(!RetroDeviceNegotiation::accepts(VK_NULL_HANDLE,negotiated.device,negotiated.queue,negotiated.queue_family_index)&&
        !RetroDeviceNegotiation::accepts(physical,negotiated.device,VK_NULL_HANDLE,negotiated.queue_family_index)&&
        !RetroDeviceNegotiation::accepts(physical,negotiated.device,negotiated.queue,negotiated.queue_family_index^1u),
        "mismatched physical device, queue or family accepted");
    negotiation.destroy_device();
    require(!RetroDeviceNegotiation::accepts(physical,negotiated.device,negotiated.queue,negotiated.queue_family_index),
        "destroyed negotiation still accepted");
    vkDestroyDevice(negotiated.device,nullptr);
    std::puts("PASS real Libretro v2 device negotiation and independentBlend feature");
    VkPipelineCacheCreateInfo cc{};
    cc.sType = VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO;
    VkPipelineCache cache{};
    check(vkCreatePipelineCache(device, &cc, nullptr, &cache), "create pipeline cache");
    unsigned tested = 0;
    for (const auto* spec : generated::programs) {
        RasterProgram program;
        check(program.initialize(device, *spec), spec->name);
        require(program.layout() && program.descriptorLayout(), "missing binding layouts");
        const bool sprite = std::strcmp(spec->name, "sprite") == 0;
        const bool raster3d = std::strcmp(spec->name, "zbuffer") == 0 ||
            std::strcmp(spec->name, "wbuffer") == 0 || std::strcmp(spec->name, "clear") == 0 ||
            std::strcmp(spec->name, "clear-bitmap") == 0;
        const bool depth = sprite || raster3d;
        std::array<VkAttachmentDescription,3> attachments{};
        std::array<VkAttachmentReference,2> colors{};
        for (unsigned i = 0; i < spec->colorCount; ++i) {
            attachments[i].format = VK_FORMAT_R8G8B8A8_UNORM;
            attachments[i].samples = VK_SAMPLE_COUNT_1_BIT;
            attachments[i].loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR;
            attachments[i].storeOp = VK_ATTACHMENT_STORE_OP_STORE;
            attachments[i].initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
            attachments[i].finalLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
            colors[i] = {i, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        }
        VkAttachmentReference depthRef{spec->colorCount, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL};
        if (depth) {
            auto& a = attachments[spec->colorCount];
            a.format = sprite ? VK_FORMAT_D16_UNORM : VK_FORMAT_D24_UNORM_S8_UINT;
            a.samples = VK_SAMPLE_COUNT_1_BIT;
            a.loadOp = a.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_CLEAR;
            a.storeOp = a.stencilStoreOp = VK_ATTACHMENT_STORE_OP_STORE;
            a.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
            a.finalLayout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
            VkFormatProperties props{};
            vkGetPhysicalDeviceFormatProperties(physical, a.format, &props);
            require(props.optimalTilingFeatures & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT,
                    "DS depth attachment format unavailable");
        }
        VkSubpassDescription sub{};
        sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
        sub.colorAttachmentCount = spec->colorCount;
        sub.pColorAttachments = colors.data();
        sub.pDepthStencilAttachment = depth ? &depthRef : nullptr;
        VkRenderPassCreateInfo pc{};
        pc.sType = VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO;
        pc.attachmentCount = spec->colorCount + unsigned(depth);
        pc.pAttachments = attachments.data();
        pc.subpassCount = 1;
        pc.pSubpasses = &sub;
        VkRenderPass pass{};
        check(vkCreateRenderPass(device, &pc, nullptr, &pass), "render pass");
        RasterState state;
        state.depth.depthTestEnable = state.depth.depthWriteEnable = depth;
        state.depth.depthCompareOp = VK_COMPARE_OP_LESS;
        VkPipeline pipeline{};
        check(program.createPipeline(pass, 0, state, cache, pipeline), spec->name);
        require(pipeline != VK_NULL_HANDLE, "missing graphics pipeline");
        vkDestroyPipeline(device, pipeline, nullptr);
        pipeline = VK_NULL_HANDLE;
        if (raster3d) {
            state.depth.stencilTestEnable = VK_TRUE;
            state.depth.front.compareOp = VK_COMPARE_OP_EQUAL;
            state.depth.front.passOp = VK_STENCIL_OP_REPLACE;
            state.depth.back = state.depth.front;
            state.depth.depthWriteEnable = VK_FALSE;
            state.color[1].colorWriteMask = VK_COLOR_COMPONENT_B_BIT;
            state.color[0].blendEnable = VK_TRUE;
            state.color[0].srcColorBlendFactor = VK_BLEND_FACTOR_SRC_ALPHA;
            state.color[0].dstColorBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            state.color[0].srcAlphaBlendFactor = state.color[0].dstAlphaBlendFactor = VK_BLEND_FACTOR_ONE;
            state.color[0].alphaBlendOp = VK_BLEND_OP_MAX;
            check(program.createPipeline(pass, 0, state, cache, pipeline), "DS stencil/blend variant");
            vkDestroyPipeline(device, pipeline, nullptr);
        }
        vkDestroyRenderPass(device, pass, nullptr);
        program.reset();
        require(!program.layout() && !program.descriptorLayout(), "program teardown failed");
        std::printf("PASS pipeline %s\n", spec->name);
        ++tested;
    }
    require(tested == 13, "incomplete DS raster catalog");
    executeClear(physical,device,family);
    executeClear(physical,device,family,1);
    executeClear(physical,device,family,2);
    executeDisplay(physical,device,family);
    executeCapture(physical,device,family);
    execute2D(physical,device,family);
    executeRetroRing(physical,device,family);
    executeUploadRollover(physical,device,family);
    executeScene(physical,device,family,false);
    executeScene(physical,device,family,true);
    executeScene(physical,device,family,false,true);
    executeScene(physical,device,family,true,true);
    vkDestroyPipelineCache(device, cache, nullptr);
    vkDestroyDevice(device, nullptr);
    vkDestroyInstance(instance, nullptr);
    std::printf("PASS %u native melonDS Vulkan programs and pipeline variants\n", tested);
}
