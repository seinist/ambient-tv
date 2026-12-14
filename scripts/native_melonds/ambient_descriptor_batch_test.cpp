// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <initializer_list>
#include <array>
using VkDescriptorSet=unsigned;
constexpr unsigned VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER=1,VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER=2,
    VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET=3,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL=4,
    VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL=5,VK_IMAGE_LAYOUT_GENERAL=6;
struct VkDescriptorBufferInfo {unsigned buffer=0;uint64_t offset=0,range=0;};
struct VkDescriptorImageInfo {unsigned sampler=0,imageView=0,imageLayout=0;};
struct VkWriteDescriptorSet {
    unsigned sType,dstSet,dstBinding,descriptorCount,descriptorType;
    const VkDescriptorBufferInfo* pBufferInfo;
    const VkDescriptorImageInfo* pImageInfo;
    const void* pNext;
    unsigned dstArrayElement;
};
struct Spec {unsigned binding,descriptorType,descriptorCount;};
struct RasterProgram {std::array<Spec,16> spec{};};
struct Driver {unsigned calls=0,writes=0;bool lost=false,lose=false;} d;
void vkUpdateDescriptorSets(unsigned dev,unsigned n,const VkWriteDescriptorSet* w,unsigned copies,void* copy){
    assert(dev==1&&!copies&&!copy&&!d.lost&&n&&n<=16);++d.calls;d.writes=n;
    unsigned seen=0;
    for(unsigned i=0;i<n;++i){
        const auto& a=w[i];
        assert(a.sType==3&&a.dstSet==7&&a.dstBinding<16&&!(seen&(1u<<a.dstBinding)));
        assert(!a.pNext&&!a.dstArrayElement);
        seen|=1u<<a.dstBinding;
        if(a.descriptorType==1){
            assert(a.pBufferInfo&&a.pBufferInfo->buffer==42&&a.pBufferInfo->offset==16&&
                a.pBufferInfo->range==64&&a.descriptorCount==1&&!a.pImageInfo);
        }else{
            assert(a.descriptorType==2&&a.pImageInfo&&!a.pBufferInfo&&a.descriptorCount==2);
            for(unsigned j=0;j<2;++j)assert(a.pImageInfo[j].sampler==1&&a.pImageInfo[j].imageView==2+j);
        }
    }
    if(d.lose)d.lost=true;
}
struct Arena {
    unsigned pool_=1,device_=1;
    bool deviceLost()const{return d.lost;}
    const Spec* find(const RasterProgram& p,unsigned b)const{
        for(auto& x:p.spec)if(x.binding==b)return &x;
        return nullptr;
    }
#include "ambient_descriptor_batch_hook.inc"
};
int main(){
    unsigned cases=0;
    // All eight-binding uniform/image permutations; an invalid binding
    // at either end must not leak a partially written descriptor set.
    for(unsigned typeMask=0;typeMask<256;++typeMask)
      for(unsigned fault=0;fault<12;++fault)for(bool reverse:{false,true}){
        d={};Arena a;RasterProgram p;
        VkDescriptorImageInfo images[2]{{1,2,4},{1,3,6}};
        for(unsigned i=0;i<16;++i){
            const bool image=bool(typeMask&(1u<<(i%8)));
            p.spec[i]={i,image?2u:1u,image?2u:1u};
        }
        auto binding=[&](unsigned i){return p.spec[i].descriptorType==1?
            Arena::Binding{i,{42,16,64}}:Arena::Binding{i,{},images,2};};
        auto b0=binding(0),b1=binding(1),b2=binding(2),b3=binding(3),
             b4=binding(4),b5=binding(5),b6=binding(6),b7=binding(7);
        switch(fault){
            case 1:b7.binding=6;break;
            case 2:b7.binding=17;break;
            case 3:b7.count=7;break;
            case 4:b7.buffer.buffer=0;b7.images=nullptr;break;
            case 5:d.lost=true;break;
            case 6:d.lose=true;break;
            case 7:a.pool_=0;break;
            case 8:b7.buffer.range=0;b7.count=0;break;
            case 9:p.spec[7].descriptorType=9;break;
            case 10:p.spec[7].descriptorCount=3;break;
            case 11:b7.buffer={42,16,64};b7.images=images;b7.count=2;break;
            default:break;
        }
        const bool ok=reverse?a.writeBatch(p,7,{b7,b6,b5,b4,b3,b2,b1,b0}):
            a.writeBatch(p,7,{b0,b1,b2,b3,b4,b5,b6,b7});
        assert(ok==(fault==0));assert(d.calls==unsigned(fault==0||fault==6));
        if(d.calls)assert(d.writes==8);
        ++cases;
      }
    for(bool image:{false,true})for(bool lost:{false,true}){
        d={};d.lost=lost;Arena a;RasterProgram p;p.spec[0]={0,image?2u:1u,image?2u:1u};
        VkDescriptorImageInfo i[2]{{1,2,4},{1,3,6}};
        assert(a.writeUniform(p,7,0,{42,16,64})==(!image&&!lost));
        assert(a.writeImages(p,7,0,i,2)==(image&&!lost));
        assert(d.calls==unsigned(!lost));++cases;
    }
    d={};Arena a;RasterProgram p;
    assert(!a.writeBatch(p,7,{})&&!d.calls);++cases;
    for(unsigned i=0;i<16;++i)p.spec[i]={i,1,1};
    auto b=[](unsigned i){return Arena::Binding{i,{42,16,64}};};
    assert(a.writeBatch(p,7,{b(0),b(1),b(2),b(3),b(4),b(5),b(6),b(7),
        b(8),b(9),b(10),b(11),b(12),b(13),b(14),b(15)}));
    assert(d.calls==1&&d.writes==16);++cases;
    assert(!a.writeBatch(p,7,{b(0),b(1),b(2),b(3),b(4),b(5),b(6),b(7),
        b(8),b(9),b(10),b(11),b(12),b(13),b(14),b(15),b(16)})&&d.calls==1);++cases;
    std::printf("PASS %u exact-method descriptor batch scenarios\n",cases);
}
