// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_geometry.h"
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;
struct Vertex {
    int32_t FinalPosition[2]{}, HiresPosition[2]{}, FinalColor[3]{};
    int16_t TexCoords[2]{};
};
struct Polygon {
    Vertex* Vertices[10]{};
    uint32_t NumVertices=0, Attr=0, TexParam=0;
    int32_t FinalZ[10]{},FinalW[10]{};
    bool WBuffer=false,FacingView=false,IsShadowMask=false,Translucent=false,IsShadow=false;
    int Type=0;
};
int main(){
    Vertex v[10]{};
    Polygon p{};
    p.NumVertices=4; p.Attr=0x1f1f8000; p.TexParam=(1u<<26)|(2u<<20)|(3u<<23);
    p.FacingView=true;
    for(unsigned i=0;i<10;++i){
        p.Vertices[i]=&v[i];p.FinalW[i]=16384;p.FinalZ[i]=0x123456;
        v[i].FinalPosition[0]=int(i*10);v[i].FinalPosition[1]=int(i*5);
        v[i].HiresPosition[0]=v[i].FinalPosition[0]*16;
        v[i].HiresPosition[1]=v[i].FinalPosition[1]*16;
        v[i].FinalColor[0]=510;v[i].FinalColor[1]=128;
        v[i].TexCoords[0]=-16;v[i].TexCoords[1]=32;
    }
    PackedPolygon g;
    assert(packPolygon(p,1,false,0xffff0002,g));
    assert(g.vertexCount==4&&g.indexCount==6&&g.edgeCount==8);
    assert(g.vertices[1]==packPair(0x91a2,16384));
    assert(g.vertices[2]==packColor(255,64,0,31));
    assert(g.vertices[3]==packPair(0xfff0,32));
    assert(((g.vertices[4]>>16)&31u)==5u);
    assert(g.vertices[5]==0xffff0002&&g.vertices[6]==packPair(32,64));
    assert(g.triangles[3]==0&&g.triangles[4]==2&&g.triangles[5]==3);
    assert(packPolygon(p,2,true,0xffffffff,g));
    assert(g.vertexCount==5&&g.indexCount==12&&g.edgeCount==8);
    assert(g.vertices[0]==packPair(30,15));
    for(unsigned i=0;i<g.edgeCount;++i) assert(g.edges[i]>=1&&g.edges[i]<5);
    assert(g.triangles[9]==0&&g.triangles[10]==4&&g.triangles[11]==1);
    p.FinalW[0]=0;
    assert(packPolygon(p,1,true,0,g)&&g.vertexCount==4);
    p.FinalW[0]=16384;
    p.NumVertices=10;
    assert(packPolygon(p,1,true,0,g)&&g.vertexCount==11&&g.indexCount==30&&g.edgeCount==20);
    uint32_t packed[77]{};
    uint16_t ix[30]{},edge[20]{};
    assert(!appendPolygon(g,packed,10,ix,30,edge,20,10));
    assert(!appendPolygon(g,packed,11,ix,29,edge,20,10));
    assert(!appendPolygon(g,packed,11,ix,30,edge,20,65530));
    assert(appendPolygon(g,packed,11,ix,30,edge,20,10));
    assert(ix[0]==10&&ix[1]==11&&ix[2]==12&&edge[0]==11);
    p.Type=1;p.NumVertices=3;v[1]=v[0];
    assert(packPolygon(p,1,false,0,g)&&g.line&&g.vertexCount==2&&g.indexCount==2&&g.edgeCount==2);
    v[2]=v[0];
    assert(packPolygon(p,1,false,0,g)&&g.indexCount==0&&g.edgeCount==0);
    p.NumVertices=11;assert(!packPolygon(p,1,false,0,g)&&g.vertexCount==0);
    p.NumVertices=3;p.Type=0;p.Vertices[2]=nullptr;
    assert(!packPolygon(p,1,false,0,g));
    p.IsShadowMask=true;assert((polygonRenderKey(p,false)&0x30000)==0x30000);
    p.IsShadowMask=false;p.Translucent=true;p.IsShadow=true;
    assert((polygonRenderKey(p,true)&0xa0000)==0xa0000);
    std::puts("PASS DS packed polygons, center fan, wireframe, line deduplication, capacity and render keys");
}
