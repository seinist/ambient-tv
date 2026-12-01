// SPDX-License-Identifier: GPL-3.0-or-later
// Mock only the Vulkan command sink; compile the actual RasterProgram::record.
#include "ambient_ds_scene.h"
#include "ambient_queue_retirement.h"
#include <cassert>
#include <cstdio>
#include <vector>

using VulkanQueueHealth=ambient::melonds::vk::QueueRetirementState<int,-4,-1,-2>;
using VkCommandBuffer=uint64_t;
using VkPipeline=uint64_t;
using VkBuffer=uint64_t;
using VkDeviceSize=uint64_t;
using VkDescriptorSet=uint64_t;
using VkPipelineLayout=uint64_t;
using RasterDrawBindings=ambient::melonds::DsDrawBindings<VkPipeline,VkBuffer,VkDescriptorSet>;
struct VkViewport {float width,height;};
struct VkRect2D {struct {uint32_t width,height;} extent;};
constexpr unsigned VK_PIPELINE_BIND_POINT_GRAPHICS=0,VK_STENCIL_FACE_FRONT_AND_BACK=3,VK_INDEX_TYPE_UINT16=0;
struct Spec {unsigned bindingCount;struct {unsigned size,stageFlags,offset;} push;};

using Draw=std::array<uint64_t,12>;
struct Sink {
    VkPipeline pipeline=0;
    VkBuffer vertices=0,indices=0;
    VkDeviceSize vertexOffset=0,indexOffset=0;
    VkDescriptorSet descriptor=0;
    unsigned compare=0,write=0,reference=0,push=0;
    unsigned calls=0,loseAfter=0;
    VulkanQueueHealth* health=nullptr;
    void called(){assert(!health||!health->lost());if(++calls==loseAfter&&health)health->observe(-4);}
    std::vector<Draw> draws;
};
static Sink sink;
static void vkCmdBindPipeline(VkCommandBuffer,unsigned,VkPipeline p){sink.called();sink.pipeline=p;}
static void vkCmdSetViewport(VkCommandBuffer,unsigned,unsigned,const VkViewport* v){
    sink.called();assert(v->width==256&&v->height==192);
}
static void vkCmdSetScissor(VkCommandBuffer,unsigned,unsigned,const VkRect2D* r){
    sink.called();assert(r->extent.width==256&&r->extent.height==192);
}
static void vkCmdSetStencilCompareMask(VkCommandBuffer,unsigned,unsigned v){sink.called();sink.compare=v;}
static void vkCmdSetStencilWriteMask(VkCommandBuffer,unsigned,unsigned v){sink.called();sink.write=v;}
static void vkCmdSetStencilReference(VkCommandBuffer,unsigned,unsigned v){sink.called();sink.reference=v;}
static void vkCmdBindVertexBuffers(VkCommandBuffer,unsigned,unsigned,const VkBuffer* b,const VkDeviceSize* o){
    sink.called();sink.vertices=*b;sink.vertexOffset=*o;
}
static void vkCmdBindDescriptorSets(VkCommandBuffer,unsigned,VkPipelineLayout,unsigned,unsigned,const VkDescriptorSet* d,unsigned,const uint32_t*){
    sink.called();sink.descriptor=*d;
}
static void vkCmdPushConstants(VkCommandBuffer,VkPipelineLayout,unsigned,unsigned,unsigned size,const void* p){
    sink.called();assert(size==4);sink.push=*static_cast<const unsigned*>(p);
}
static void vkCmdBindIndexBuffer(VkCommandBuffer,VkBuffer b,VkDeviceSize o,unsigned type){
    sink.called();assert(type==VK_INDEX_TYPE_UINT16);sink.indices=b;sink.indexOffset=o;
}
static void vkCmdDrawIndexed(VkCommandBuffer,unsigned count,unsigned instances,unsigned first,int32_t offset,unsigned instance){
    sink.called();assert(instances==1&&offset==0&&instance==0);
    sink.draws.push_back({sink.pipeline,sink.vertices,sink.vertexOffset,sink.indices,sink.indexOffset+2ull*first,
        sink.descriptor,sink.compare,sink.write,sink.reference,sink.push,count,1});
}
static void vkCmdDraw(VkCommandBuffer,unsigned count,unsigned instances,unsigned first,unsigned instance){
    sink.called();assert(instances==1&&!first&&!instance);
    sink.draws.push_back({sink.pipeline,sink.vertices,sink.vertexOffset,0,0,0,sink.compare,sink.write,
        sink.reference,sink.push,count,0});
}
class MockProgram {
public:
    explicit MockProgram(const Spec& spec,VulkanQueueHealth* health=nullptr):spec_(&spec),health_(health){}
#include "ambient_raster_record_hook.inc"
private:
    const Spec* spec_;
    VulkanQueueHealth* health_;
    VkPipelineLayout layout_=1;
};
static Sink run(bool cached,unsigned mask){
    sink={};
    const VkViewport viewport{256,192};const VkRect2D rect{{256,192}};
    const Spec polygon{1,{4,1,0}},clear{0,{4,1,0}};
    const MockProgram program(polygon),reset(clear);
    RasterDrawBindings bindings;
    auto* ledger=cached?&bindings:nullptr;
    for(unsigned n=0;n<12;++n){
        const unsigned phase=n%4;
        const bool shadow=phase==3;
        const auto pipeline=shadow?9ull:1ull+unsigned((mask&1u)&&phase==1);
        const auto vertices=shadow?99ull:10ull+unsigned((mask&2u)&&phase==1);
        const auto vertexOffset=shadow?0ull:128ull+4*unsigned((mask&4u)&&phase==1);
        const auto indices=shadow?0ull:20ull+unsigned((mask&8u)&&phase==1);
        const unsigned first=shadow?0:6*n;
        const uint64_t base=shadow?0:512ull+2*unsigned((mask&16u)&&phase==1);
        const auto set=shadow?0ull:30ull+unsigned((mask&32u)&&phase==1);
        const unsigned compare=shadow?255:63+unsigned((mask&64u)&&phase==1);
        const unsigned write=shadow?128:127+unsigned((mask&128u)&&phase==1);
        const unsigned reference=shadow?0:3+unsigned((mask&256u)&&phase==1);
        const unsigned push=n+1;
        const auto before=sink.calls;
        // Invalid draw must not touch the Vulkan sink or the binding ledger.
        assert(!program.record(1,0,set,vertices,vertexOffset,indices,base,6,viewport,rect,
            &push,4,compare,write,reference,ledger,first));
        assert(sink.calls==before);
        const auto& active=shadow?reset:program;
        assert(active.record(1,pipeline,set,vertices,vertexOffset,indices,cached?base:base+2ull*first,
            6,viewport,rect,&push,4,compare,write,reference,ledger,cached?first:0));
        const Draw expected{pipeline,vertices,vertexOffset,indices,shadow?0:base+2ull*first,
            set,compare,write,reference,push,6,shadow?0u:1u};
        assert(sink.draws.back()==expected);
    }
    const auto before=sink.calls;const unsigned push=1;
    assert(!program.record(1,1,1,1,0,1,0,6,viewport,rect,&push,4,0,0,0,ledger,UINT32_MAX));
    assert(!reset.record(1,1,0,1,0,0,0,6,viewport,rect,&push,4,0,0,0,ledger,1));
    assert(sink.calls==before);
    return sink;
}
static unsigned testLoss(){
    const Spec polygon{1,{4,1,0}},clear{0,{4,1,0}};
    const VkViewport viewport{256,192};const VkRect2D rect{{256,192}};
    const unsigned push=1;
    unsigned cases=0;
    for(bool indexed:{false,true})for(bool cached:{false,true}){
        const auto& spec=indexed?polygon:clear;
        const auto set=indexed?1u:0u;
        const auto index=indexed?1u:0u;
        sink={};
        const MockProgram reference(spec);
        assert(reference.record(1,1,set,1,0,index,0,6,viewport,rect,&push,4));
        const auto commands=sink.calls;
        for(unsigned phase=0;phase<=commands;++phase){
            VulkanQueueHealth health;RasterDrawBindings ledger;
            const MockProgram p(spec,&health);
            sink={};sink.health=&health;sink.loseAfter=phase;
            if(!phase)health.observe(-4);
            assert(!p.record(1,1,set,1,0,index,0,6,viewport,rect,&push,4,0xff,0xff,0,cached?&ledger:nullptr));
            assert(health.lost()&&sink.calls==phase);
            assert(!p.record(1,1,set,1,0,index,0,6,viewport,rect,&push,4,0xff,0xff,0,cached?&ledger:nullptr));
            assert(sink.calls==phase);
            ++cases;
        }
    }
    sink={};return cases;
}
int main(){
    std::printf("PASS %u raster device loss cases\n",testLoss());
    unsigned savings=0;
    for(unsigned mask=0;mask<512;++mask){
        const auto full=run(false,mask),cached=run(true,mask);
        assert(full.draws==cached.draws&&cached.calls<=full.calls);
        savings+=full.calls-cached.calls;
    }
    assert(savings);
    std::printf("PASS 512 production draw sequences / 6144 draws per path, %u redundant mock commands avoided\n",savings);
}
