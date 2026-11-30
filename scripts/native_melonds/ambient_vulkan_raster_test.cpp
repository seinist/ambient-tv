// SPDX-License-Identifier: GPL-3.0-or-later
#include "raster_abi.h"
#include "ambient_vulkan_target.h"
#include "ambient_vulkan_descriptors.h"
#include "ambient_ds_geometry.h"
#include "ambient_vulkan_scene.h"
#include "ambient_vulkan_scene_final.h"
#include "ambient_vulkan_2d.h"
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

static void executeScene(VkPhysicalDevice physical, VkDevice device, uint32_t family, bool wbuffer) {
    constexpr VkExtent2D extent{8,8};
    constexpr VkDeviceSize pixels = extent.width * extent.height * 4;
    constexpr VkDeviceSize vertexOffset=1280,indexOffset=1792,rectOffset=1920,readOffset=2048;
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
                           generated::zbuffer,generated::wbuffer),"native DS scene");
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
    uint32_t config[308]{};
    const float screen[2]{float(extent.width),float(extent.height)};
    std::memcpy(config,screen,sizeof(screen));
    std::memcpy(mapped,config,sizeof(config));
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
        for(unsigned j=0;j<4;++j){
            p.FinalZ[j]=n==0?0x400000:n==1?0x800000:n==2?0x200000:0x100000;
            v[j].FinalColor[0]=n==0?510:0;
            v[j].FinalColor[1]=(n==0||n==1||n==3)?510:0;
            v[j].FinalColor[2]=(n==0||n==2)?510:0;
            v[j].TexCoords[0]=int16_t(v[j].FinalPosition[0]*16);
            v[j].TexCoords[1]=int16_t(v[j].FinalPosition[1]*16);
        }
        ambient::melonds::PackedPolygon packed;
        require(ambient::melonds::packPolygon(p,1,false,n==0?0xffff0000u:0xffffffffu,packed),"pack actual DS polygon");
        uint16_t edges[20]{};
        require(ambient::melonds::appendPolygon(packed,packedVertices+vertexBase*7,
                16-vertexBase,packedIndices+indexBase,24-indexBase,edges,20,vertexBase),
                "append actual DS polygon");
        draws[n].firstIndex=indexBase;draws[n].indexCount=packed.indexCount;
        draws[n].attr=p.Attr;draws[n].translucent=p.Translucent;
        draws[n].renderKey=ambient::melonds::polygonRenderKey(p,true);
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
    check(arena.initialize(device,1,1,3),"scene descriptors");
    VkDescriptorSet set{};
    const auto& program=scene.polygonProgram(wbuffer);
    check(arena.allocate(program,set),"scene descriptor set");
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
    check(texturePool.status(),"DS decoded texture uploads");
    require(uploads.used()==512&&texturePool.allocatedBytes()>=512,"DS upload accounting");
    texturePool.endFrame();
    check(uploads.flush(),"flush DS uploads");
    const VkImageView views[]{texturePool.view(handle),capture128.view(),capture256.view()};
    for(unsigned i=0;i<3;++i){
        VkDescriptorImageInfo image{sampler,views[i],VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        require(arena.writeImages(program,set,1+i,&image,1),"3D texture binding");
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
    VkClearValue clears[3]{};
    clears[2].depthStencil={1.0f,0xff};
    require(target.begin(cmd,clears,3),"begin DS polygon scene");
    const VkViewport viewport{0,0,float(extent.width),float(extent.height),0,1};
    const VkRect2D rect{{0,0},extent};
    check(scene.record(cmd,wbuffer,draws,4,indexBase,0x8,0x1f0000,buffer,vertexOffset,
          buffer,indexOffset,buffer,rectOffset,viewport,rect,
          [&](const ambient::melonds::DsDrawPacket&,const RasterProgram&){return set;}),
          "record DS polygon scene");
    require(scene.pipelineCount()==2,"polygon IDs unexpectedly created new pipelines");
    vkCmdEndRenderPass(cmd);
    VkImageMemoryBarrier barriers[2]{};
    for (unsigned i=0;i<2;++i) {
        auto& b = barriers[i];
        b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        b.srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        b.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        b.oldLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        b.newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.image = i ? attr.image() : color.image();
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
    }
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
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
    const int expected[2][4]{{132,0,123,255},{12,0,0,0}};
    for (unsigned i=0;i<2;++i) for (unsigned pixel=0;pixel<extent.width*extent.height;++pixel)
        for (unsigned ch=0;ch<4;++ch)
            require(std::abs(int(bytes[i*pixels+pixel*4+ch])-expected[i][ch])<=1,
                    "DS polygon depth, translucency or same-ID stencil mismatch");
    check(uploads.begin(),"retire and reuse DS upload arena");
    require(uploads.used()==0&&uploads.discard(),"reset DS upload cursor");
    check(arena.recycle(fence),"retire 3D descriptors");
    arena.reset();
    vkDestroyFence(device,fence,nullptr);
    vkDestroyCommandPool(device,pool,nullptr);
    vkUnmapMemory(device,memory);
    vkDestroyBuffer(device,buffer,nullptr);
    vkFreeMemory(device,memory,nullptr);
    scene.reset();
    loader.DeleteTexture(handle);
    require(!texturePool.view(handle),"retired DS texture handle reused");
    texturePool.reset();
    vkDestroySampler(device,sampler,nullptr);
    target.reset();
    vkDestroyImageView(device,depthAttachment,nullptr);
    std::printf("PASS actual DS %s textured polygon depth, translucency, same-ID stencil and cached variants\n",wbuffer?"W-buffer":"Z-buffer");
}

// Exercise the real two-screen final compositor including brightness,
// per-scanline screen swap, array layer targets and bound texture/UBO ABI.
static void executeDisplay(VkPhysicalDevice physical, VkDevice device, uint32_t family) {
    constexpr VkExtent2D extent{8,8};
    constexpr VkDeviceSize pixels = extent.width*extent.height*4;
    constexpr VkDeviceSize vertexOffset=1024, readOffset=2048;
    RasterImage mainImage, subImage, aux, output;
    const auto inputUsage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    check(mainImage.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,inputUsage,
                               VK_IMAGE_ASPECT_COLOR_BIT), "main display image");
    check(subImage.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,inputUsage,
                              VK_IMAGE_ASPECT_COLOR_BIT), "sub display image");
    check(aux.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,inputUsage,
                         VK_IMAGE_ASPECT_COLOR_BIT,true), "single-layer array auxiliary image");
    check(output.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,2,
          VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
          VK_IMAGE_USAGE_SAMPLED_BIT,VK_IMAGE_ASPECT_COLOR_BIT), "dual display image");
    VkImageView layers[2]{};
    TargetAttachment colors[2]{};
    for (unsigned i=0;i<2;++i) {
        check(output.layerView(i,VK_IMAGE_ASPECT_COLOR_BIT,layers[i]), "display layer view");
        colors[i].view = layers[i];
        colors[i].format = VK_FORMAT_R8G8B8A8_UNORM;
        colors[i].load = VK_ATTACHMENT_LOAD_OP_CLEAR;
        colors[i].initial = VK_IMAGE_LAYOUT_UNDEFINED;
    }
    RasterTarget target;
    check(target.initialize(device,extent,colors,2), "display target");
    RasterProgram program;
    check(program.initialize(device,generated::display), "display program");
    RasterState state;
    VkPipeline pipeline{};
    check(program.createPipeline(target.pass(),0,state,VK_NULL_HANDLE,pipeline), "display pipeline");

    VkBufferCreateInfo bc{};
    bc.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bc.size = readOffset + 2*pixels;
    bc.usage = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT |
               VK_BUFFER_USAGE_TRANSFER_DST_BIT;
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
    struct alignas(16) FinalConfig {
        uint32_t swap[192]{};
        int32_t scale=1, auxLayer=0, dispA=1, dispB=1;
        int32_t brightA=2, brightB=0, factorA=8, factorB=0;
        float auxColorFactor=63.0f;
        uint32_t padding[3]{};
    } config;
    static_assert(sizeof(FinalConfig)==816 && offsetof(FinalConfig,scale)==768 &&
                  offsetof(FinalConfig,auxColorFactor)==800, "pinned std140 display layout");
    for (unsigned i=96;i<192;++i) config.swap[i]=1;
    std::memcpy(mapped,&config,sizeof(config));
    const float vertices[]{-1,-1, 1,-1, -1,1, -1,1, 1,-1, 1,1};
    std::memcpy(static_cast<uint8_t*>(mapped)+vertexOffset,vertices,sizeof(vertices));
    VkSamplerCreateInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
    si.magFilter = si.minFilter = VK_FILTER_NEAREST;
    si.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
    si.addressModeU = si.addressModeV = si.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    VkSampler sampler{};
    check(vkCreateSampler(device,&si,nullptr,&sampler), "display sampler");
    DescriptorArena arena;
    check(arena.initialize(device,2,2,6), "display descriptor arena");
    VkDescriptorSet set{};
    check(arena.allocate(program,set), "display descriptor set");
    VkDescriptorBufferInfo ub{buffer,0,sizeof(config)};
    require(arena.writeUniform(program,set,10,ub), "display config binding");
    const VkImageView views[]{mainImage.view(),subImage.view(),aux.view()};
    for (unsigned i=0;i<3;++i) {
        VkDescriptorImageInfo image{sampler,views[i],VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        require(arena.writeImages(program,set,22+i,&image,1), "display texture binding");
        require(!arena.writeImages(program,set,22+i,&image,0), "invalid image count admitted");
    }
    require(!arena.writeUniform(program,set,22,ub), "sampler admitted as UBO");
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
    const VkImage inputs[]{mainImage.image(),subImage.image(),aux.image()};
    for (unsigned i=0;i<3;++i) {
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
    VkClearValue clears[2]{};
    require(target.begin(cmd,clears,2), "begin display target");
    const VkViewport viewport{0,0,float(extent.width),float(extent.height),0,1};
    const VkRect2D rect{{0,0},extent};
    require(program.record(cmd,pipeline,set,buffer,vertexOffset,VK_NULL_HANDLE,0,6,
                           viewport,rect,nullptr,0), "record display pass");
    vkCmdEndRenderPass(cmd);
    VkImageMemoryBarrier b{};
    b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    b.srcAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    b.dstAccessMask=VK_ACCESS_TRANSFER_READ_BIT;
    b.oldLayout=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    b.newLayout=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
    b.image=output.image();
    b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,2};
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                         VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,1,&b);
    VkBufferImageCopy copy{};
    copy.bufferOffset=readOffset;
    copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,2};
    copy.imageExtent={extent.width,extent.height,1};
    vkCmdCopyImageToBuffer(cmd,output.image(),VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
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
    check(vkWaitForFences(device,1,&fence,VK_TRUE,10000000000ull),"display retire");
    const auto* bytes=static_cast<const uint8_t*>(mapped)+readOffset;
    for (unsigned layer=0;layer<2;++layer) for (unsigned y=0;y<extent.height;++y)
        for (unsigned x=0;x<extent.width;++x) {
            const bool red = (layer==0) == (y>=extent.height/2);
            const auto* pixel=bytes+layer*pixels+4*(y*extent.width+x);
            require(std::abs(int(pixel[0])-(red?124:0))<=1 &&
                    pixel[1]==0 && std::abs(int(pixel[2])-(red?0:252))<=1 && pixel[3]==255,
                    "DS display brightness / screen swap mismatch");
        }
    check(arena.recycle(fence),"retired descriptor arena recycle");
    arena.reset();
    vkDestroyFence(device,fence,nullptr);
    vkDestroyCommandPool(device,pool,nullptr);
    vkDestroySampler(device,sampler,nullptr);
    vkUnmapMemory(device,memory);
    vkDestroyBuffer(device,buffer,nullptr);
    vkFreeMemory(device,memory,nullptr);
    vkDestroyPipeline(device,pipeline,nullptr);
    program.reset(); target.reset();
    for (auto view:layers) vkDestroyImageView(device,view,nullptr);
    std::puts("PASS actual DS dual-screen shader brightness, scanline swap and descriptor retirement");
}

// Exercise the real 256-pixel capture ring and the downscale shader.
// Mode 3 blends both sources; a wrapped chunk must not touch the gap.
static void executeCapture(VkPhysicalDevice physical,VkDevice device,uint32_t family) {
    constexpr VkExtent2D extent{256,256};
    constexpr VkDeviceSize verticesOffset=1024,rectOffset=1280,readOffset=1536;
    constexpr VkDeviceSize pixels=extent.width*extent.height*4;
    ambient::melonds::DsCapturePlan plan;
    require(ambient::melonds::planCapture(0,(3u<<20)|(3u<<18)|(3u<<29)|(8u<<8)|8u,
        32,100,false,plan),"capture plan");
    ambient::melonds::DsCaptureConfig config{};
    plan.configure(config);
    RasterImage inputA,inputB,captured,downscaled;
    const auto inputs=VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT;
    const auto outputs=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    check(inputA.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{1,1},1,inputs,
          VK_IMAGE_ASPECT_COLOR_BIT),"capture A");
    check(inputB.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,{1,1},1,inputs,
          VK_IMAGE_ASPECT_COLOR_BIT,true),"capture B array");
    check(captured.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,outputs,
          VK_IMAGE_ASPECT_COLOR_BIT,true),"capture ring");
    check(downscaled.initialize(physical,device,VK_FORMAT_R8G8B8A8_UNORM,extent,1,outputs,
          VK_IMAGE_ASPECT_COLOR_BIT),"capture sync image");
    VkImageView captureLayer{};
    check(captured.layerView(0,VK_IMAGE_ASPECT_COLOR_BIT,captureLayer),"capture layer");
    TargetAttachment attachment{};
    attachment.view=captureLayer;attachment.format=VK_FORMAT_R8G8B8A8_UNORM;
    attachment.load=VK_ATTACHMENT_LOAD_OP_CLEAR;attachment.initial=VK_IMAGE_LAYOUT_UNDEFINED;
    RasterTarget capTarget,downTarget;
    check(capTarget.initialize(device,extent,&attachment,1),"capture target");
    attachment.view=downscaled.view();
    check(downTarget.initialize(device,extent,&attachment,1),"downscale target");
    CaptureRaster raster;
    check(raster.initialize(device,VK_NULL_HANDLE,capTarget.pass(),downTarget.pass(),
          generated::capture,generated::capture_downscale),"capture pipelines");
    require(raster.initialize(device,VK_NULL_HANDLE,capTarget.pass(),downTarget.pass(),
          generated::capture,generated::capture_downscale)==VK_ERROR_INITIALIZATION_FAILED,
          "live capture pipelines reinitialized");
    VkBufferCreateInfo bc{};
    bc.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bc.size=readOffset+pixels;
    bc.usage=VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT|VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT;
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
    std::memcpy(bytes,&config,sizeof(config));
    std::memcpy(bytes+verticesOffset,plan.vertices.data(),plan.vertexCount*8);
    const float rectangle[]{0,0,1,0,0,1,0,1,1,0,1,1};
    std::memcpy(bytes+rectOffset,rectangle,sizeof(rectangle));
    VkSamplerCreateInfo si{};
    si.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
    si.magFilter=si.minFilter=VK_FILTER_NEAREST;si.mipmapMode=VK_SAMPLER_MIPMAP_MODE_NEAREST;
    si.addressModeU=si.addressModeV=si.addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    VkSampler sampler{};
    check(vkCreateSampler(device,&si,nullptr,&sampler),"capture sampler");
    DescriptorArena arena;
    check(arena.initialize(device,2,1,3),"capture descriptors");
    VkDescriptorSet capSet{},downSet{};
    const auto& cp=raster.captureProgram();const auto& dp=raster.downscaleProgram();
    check(arena.allocate(cp,capSet),"capture set");
    check(arena.allocate(dp,downSet),"downscale set");
    require(arena.writeUniform(cp,capSet,9,{buffer,0,sizeof(config)}),"capture config");
    const VkDescriptorImageInfo a{sampler,inputA.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL},
        b{sampler,inputB.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL},
        c{sampler,captured.view(),VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    require(arena.writeImages(cp,capSet,19,&a,1)&&arena.writeImages(cp,capSet,20,&b,1)&&
            arena.writeImages(dp,downSet,21,&c,1),"capture inputs");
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
    VkClearValue clear{};
    require(capTarget.begin(cmd,&clear,1),"begin capture target");
    require(raster.recordCapture(cmd,plan,1,capSet,buffer,verticesOffset),"record capture");
    vkCmdEndRenderPass(cmd);
    transition(captured.image(),VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
        VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT,
        VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT);
    require(downTarget.begin(cmd,&clear,1),"begin downscale target");
    require(raster.recordDownscale(cmd,256,256,0,downSet,buffer,rectOffset),"record downscale");
    vkCmdEndRenderPass(cmd);
    transition(downscaled.image(),VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
        VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_ACCESS_TRANSFER_READ_BIT,
        VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT);
    VkBufferImageCopy copy{};
    copy.bufferOffset=readOffset;copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
    copy.imageExtent={extent.width,extent.height,1};
    vkCmdCopyImageToBuffer(cmd,downscaled.image(),VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
    VkBufferMemoryBarrier host{};
    host.sType=VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;host.srcQueueFamilyIndex=host.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
    host.buffer=buffer;host.offset=readOffset;host.size=pixels;
    vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
        0,0,nullptr,1,&host,0,nullptr);
    check(vkEndCommandBuffer(cmd),"capture end");
    VkQueue queue{};vkGetDeviceQueue(device,family,0,&queue);
    VkFenceCreateInfo fi{};fi.sType=VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    VkFence fence{};check(vkCreateFence(device,&fi,nullptr,&fence),"capture fence");
    VkSubmitInfo submit{};submit.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submit.commandBufferCount=1;submit.pCommandBuffers=&cmd;
    check(vkQueueSubmit(queue,1,&submit,fence),"capture submit");
    check(vkWaitForFences(device,1,&fence,VK_TRUE,10000000000ull),"capture retire");
    for(unsigned y=0;y<256;++y)for(unsigned x=0;x<256;++x){
        const bool active=y>=224||y<36;
        const auto* pixel=bytes+readOffset+(y*256+x)*4;
        require(std::abs(int(pixel[0])-(active?132:0))<=1&&pixel[1]==0&&
            std::abs(int(pixel[2])-(active?132:0))<=1&&pixel[3]==(active?255:0),
            "capture wrap / mode-3 blend / downscale mismatch");
    }
    arena.reset();vkDestroyFence(device,fence,nullptr);vkDestroyCommandPool(device,pool,nullptr);
    vkDestroySampler(device,sampler,nullptr);vkUnmapMemory(device,memory);
    vkDestroyBuffer(device,buffer,nullptr);vkFreeMemory(device,memory,nullptr);
    raster.reset();downTarget.reset();capTarget.reset();vkDestroyImageView(device,captureLayer,nullptr);
    std::puts("PASS actual DS capture wrap, blend and native downscale readback");
}

int main() {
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
    executeScene(physical,device,family,false);
    executeScene(physical,device,family,true);
    vkDestroyPipelineCache(device, cache, nullptr);
    vkDestroyDevice(device, nullptr);
    vkDestroyInstance(instance, nullptr);
    std::printf("PASS %u native melonDS Vulkan programs and pipeline variants\n", tested);
}
