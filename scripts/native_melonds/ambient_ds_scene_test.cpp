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
    std::puts("PASS DS pass ordering, shadow mask, polygon ID stencil, batching and invalid index rejection");
}
