// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_scene.h"
#include <cassert>
#include <cstdio>
#include <vector>
using namespace ambient::melonds;
int main(){
    DsPolygonDraw p[5]{};
    for(unsigned i=0;i<5;++i){
        p[i].firstIndex=i*6;p[i].indexCount=6;p[i].attr=0x031f0000u;
    }
    p[2].shadowMask=true;p[2].attr=0;
    p[3].translucent=true;p[3].shadow=true;p[3].attr=0x030f0000u;
    p[4].translucent=true;p[4].attr=0x040f0800u;
    std::vector<DsDrawPacket> result;
    assert(planDsScene(p,5,30,0x88,0x03000000,[&](auto d){result.push_back(d);return true;}));
    const DsPass expected[]{DsPass::Opaque,DsPass::BackgroundMask,DsPass::BackgroundShadow,
        DsPass::BackgroundTranslucent,DsPass::ResetShadow,DsPass::Mask,
        DsPass::RejectShadowSameId,DsPass::Shadow,DsPass::Translucent};
    assert(result.size()==sizeof(expected)/sizeof(*expected));
    for(unsigned i=0;i<result.size();++i)assert(result[i].pass==expected[i]);
    assert(result[0].indexCount==12&&result[0].stencilReference==3&&result[0].fog);
    assert(result[1].stencilWrite==1&&result[1].shaderMode()==2);
    assert(result[2].stencilReference==0xfe&&result[2].stencilWrite==uint8_t(~0x43));
    assert(result[3].stencilCompare==0xfe);
    assert(result[4].stencilWrite==0x80&&result[4].stencilReference==0);
    assert(result[6].stencilCompare==0x3f&&result[6].stencilWrite==0x80);
    assert(result[7].stencilCompare==0x80&&result[7].stencilReference==0xc3);
    assert(result[8].stencilCompare==0x7f&&result[8].stencilReference==0x44&&result[8].depthWrite);
    result.clear();
    assert(planDsScene(p,5,30,0,0x031f0000,[&](auto d){result.push_back(d);return true;}));
    assert(result.size()==6&&result[1].pass==DsPass::ResetShadow);
    unsigned calls=0;
    p[4].indexCount=7;
    assert(!planDsScene(p,5,30,0,0,[&](auto){++calls;return true;}));assert(calls==0);
    p[4].indexCount=6;
    assert(!planDsScene(p,5,30,0,0,[&](auto){++calls;return false;}));assert(calls==1);
    // Exercise every static key, all dynamic stencil values, failed
    // creation and null-handle rejection, full saturation and reset.
    DsPipelineCache<uint32_t> cache;
    std::array<bool,dsPipelineVariants> dense{};
    std::array<bool,2048> legacy{};
    unsigned creates=0,dynamicCases=0;
    for(unsigned pass=0;pass<9;++pass)
    for(unsigned shader=0;shader<3;++shader)
    for(unsigned flags=0;flags<32;++flags){
        DsDrawPacket d{};
        d.pass=DsPass(pass);d.line=flags&1u;d.depthEqual=flags&2u;
        d.depthWrite=flags&4u;d.fog=flags&8u;d.alphaBlend=flags&16u;
        const auto key=dsPipelineIndex(d,shader);
        const unsigned old=pass|(shader<<4)|(flags<<6);
        assert(key<dense.size()&&!dense[key]&&!legacy[old]);
        dense[key]=legacy[old]=true;
        uint32_t handle=UINT32_MAX;
        const auto previous=cache.size();
        assert(!cache.get(d,shader,handle,[](uint32_t& next){next=99;return false;}));
        assert(handle==0&&cache.size()==previous);
        assert(!cache.get(d,shader,handle,[](uint32_t&){return true;}));
        assert(handle==0&&cache.size()==previous);
        assert(cache.get(d,shader,handle,[&](uint32_t& next){++creates;next=old+1;return true;}));
        assert(handle==old+1&&cache.size()==previous+1);
        for(unsigned id=0;id<256;++id){
            d.stencilReference=uint8_t(id);d.stencilCompare=uint8_t(255-id);
            d.stencilWrite=uint8_t(id^0x55);d.firstIndex=id;d.indexCount=id*3;
            d.texture=id+1;d.repeat=id&15u;
            assert(dsPipelineIndex(d,shader)==key);
            assert(cache.get(d,shader,handle,[](uint32_t&){assert(false);return false;}));
            assert(handle==old+1);++dynamicCases;
        }
    }
    assert(cache.size()==dsPipelineVariants&&creates==dsPipelineVariants);
    for(bool seen:dense)assert(seen);
    DsDrawPacket invalid{};uint32_t handle=123;
    assert(!cache.get(invalid,3,handle,[](uint32_t&){assert(false);return false;}));
    assert(!handle&&cache.size()==dsPipelineVariants);
    invalid.pass=DsPass(255);handle=123;
    assert(!cache.get(invalid,0,handle,[](uint32_t&){assert(false);return false;}));
    assert(!handle&&cache.size()==dsPipelineVariants);
    unsigned destroyed=0;
    cache.reset([&](uint32_t h){assert(h&&h<=legacy.size()&&legacy[h-1]);legacy[h-1]=false;++destroyed;});
    assert(destroyed==dsPipelineVariants&&!cache.size());
    cache.reset([](uint32_t){assert(false);});
    for(bool seen:legacy)assert(!seen);
    assert(cache.get(DsDrawPacket{},0,handle,[](uint32_t& h){h=42;return true;}));
    assert(handle==42&&cache.size()==1);
    cache.reset([](uint32_t h){assert(h==42);});
    std::printf("PASS %u static pipeline keys and %u dynamic-state cache lookups\n",creates,dynamicCases);
    // Binding changes must be detected individually and all state
    // must be restored on a pipeline switch (including clear/shadow).
    using Bindings=DsDrawBindings<uint64_t,uint64_t,uint64_t>;
    unsigned bindingCases=0;
    for(unsigned mask=0;mask<512;++mask){
        Bindings cache;
        const Bindings::Request original{1,2,3,4,6,7,8,9,10};
        auto next=original;
        if(mask&1u)next.pipeline=11;
        if(mask&2u)next.vertices=12;
        if(mask&4u)next.indices=13;
        if(mask&8u)next.vertexOffset=14;
        if(mask&16u)next.indexOffset=16;
        if(mask&32u)next.descriptor=17;
        if(mask&64u)next.compare=18;
        if(mask&128u)next.write=19;
        if(mask&256u)next.reference=20;
        auto initial=cache.admit(original);
        assert(initial.pipeline&&initial.vertex&&initial.index&&initial.descriptor&&
               initial.compare&&initial.write&&initial.reference);
        auto changes=cache.admit(next);
        assert(changes.pipeline==bool(mask&1u));
        assert(changes.vertex==bool(mask&11u)&&changes.index==bool(mask&21u));
        assert(changes.descriptor==bool(mask&33u)&&changes.compare==bool(mask&65u));
        assert(changes.write==bool(mask&129u)&&changes.reference==bool(mask&257u));
        auto repeat=cache.admit(next);
        assert(!repeat.pipeline&&!repeat.vertex&&!repeat.index&&!repeat.descriptor&&
               !repeat.compare&&!repeat.write&&!repeat.reference);
        auto back=cache.admit(original);
        assert(back.pipeline==changes.pipeline&&back.vertex==changes.vertex&&back.index==changes.index&&
               back.descriptor==changes.descriptor&&back.compare==changes.compare&&
               back.write==changes.write&&back.reference==changes.reference);
        // Non-indexed clear changes pipeline and bindings; subsequent
        // polygons must never inherit its absent index/descriptor binding.
        auto clear=cache.admit({21,22,0,24,0,0,0xff,0x80,0});
        assert(clear.pipeline&&clear.vertex&&clear.index&&clear.descriptor&&
               clear.compare&&clear.write&&clear.reference);
        auto resume=cache.admit(original);
        assert(resume.pipeline&&resume.vertex&&resume.index&&resume.descriptor&&
               resume.compare&&resume.write&&resume.reference);
        ++bindingCases;
    }
    std::printf("PASS %u scene-local draw binding transition cases\n",bindingCases);
    std::puts("PASS DS pass ordering, shadow mask, polygon ID stencil, batching and invalid index rejection");
}
