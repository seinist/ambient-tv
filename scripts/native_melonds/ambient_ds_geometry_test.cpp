// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_frame.h"
#include <memory>
#include <cassert>
#include <cstdio>
using namespace ambient::melonds;
struct Vertex {
    int32_t FinalPosition[2]{}, HiresPosition[2]{}, FinalColor[3]{};
    int16_t TexCoords[2]{};
};
struct Polygon {
    Vertex* Vertices[10]{};
    uint32_t NumVertices=0, Attr=0, TexParam=0, TexPalette=0;
    bool Degenerate=false;
    int32_t FinalZ[10]{},FinalW[10]{};
    bool WBuffer=false,FacingView=false,IsShadowMask=false,Translucent=false,IsShadow=false;
    int Type=0;
};
struct Cache {
    unsigned reads=0;
    void GetTexture(uint32_t,uint32_t,uint32_t& handle,uint32_t& layer,uint32_t*& helper){
        ++reads;handle=7;layer=2;helper=nullptr;
    }
};
struct Gpu3D {
    uint32_t RenderNumPolygons=0,RenderDispCnt=1,RenderClearAttr1=0x031f0000,RenderClearAttr2=0x7fff;
    std::array<Polygon*,2048> RenderPolygonRAM{};
    uint16_t RenderToonTable[32]{},RenderEdgeTable[8]{};
    uint32_t RenderFogColor=0,RenderFogOffset=0,RenderFogShift=0;
    uint8_t RenderFogDensityTable[34]{};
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
    // Native triangle/line output must be identical to the GLES output
    // except for its deliberately omitted perimeter index stream.
    for(unsigned scale:{1u,2u,4u,16u})for(bool better:{false,true})
      for(unsigned count=3;count<=10;++count){
        p.NumVertices=count;
        PackedPolygon withEdges,withoutEdges;
        assert(packPolygon(p,scale,better,0x1234,withEdges));
        assert(packPolygon<false>(p,scale,better,0x1234,withoutEdges));
        assert(withEdges.vertices==withoutEdges.vertices&&withEdges.triangles==withoutEdges.triangles);
        assert(withEdges.vertexCount==withoutEdges.vertexCount&&withEdges.indexCount==withoutEdges.indexCount);
        assert(withEdges.edgeCount==count*2&&withoutEdges.edgeCount==0);
        assert(appendPolygon<false>(withoutEdges,packed,11,ix,30,nullptr,0,10));
        assert(!appendPolygon<false>(withEdges,packed,11,ix,30,nullptr,0,10));
      }
    for(unsigned bit=0;bit<32;++bit)for(uint32_t delta:{0u,1u,0xffffu}){
        uint32_t z=(1u<<bit)|delta,reference=z;
        unsigned shift=0;while(reference>0xffffu){reference>>=1;++shift;}
        assert(normalizeZ(z)==shift&&z==reference);
    }
    p.Type=1;p.NumVertices=3;v[1]=v[0];
    assert(packPolygon(p,1,false,0,g)&&g.line&&g.vertexCount==2&&g.indexCount==2&&g.edgeCount==2);
    PackedPolygon nativeLine;
    assert(packPolygon<false>(p,1,false,0,nativeLine)&&nativeLine.line&&nativeLine.edgeCount==0);
    assert(nativeLine.vertices==g.vertices&&nativeLine.triangles==g.triangles);
    v[2]=v[0];
    assert(packPolygon(p,1,false,0,g)&&g.indexCount==0&&g.edgeCount==0);
    p.NumVertices=11;assert(!packPolygon(p,1,false,0,g)&&g.vertexCount==0);
    p.NumVertices=3;p.Type=0;p.Vertices[2]=nullptr;
    assert(!packPolygon(p,1,false,0,g));
    p.IsShadowMask=true;assert((polygonRenderKey(p,false)&0x30000)==0x30000);
    p.IsShadowMask=false;p.Translucent=true;p.IsShadow=true;
    assert((polygonRenderKey(p,true)&0xa0000)==0xa0000);
    p.Type=0;p.NumVertices=3;p.Vertices[2]=&v[2];
    p.IsShadow=false;p.Translucent=false;p.Attr=0x031f0000;
    Gpu3D gpu;
    gpu.RenderNumPolygons=2;gpu.RenderPolygonRAM[0]=gpu.RenderPolygonRAM[1]=&p;
    gpu.RenderToonTable[0]=0x7fff;gpu.RenderFogDensityTable[0]=127;
    int capture[16];for(auto& x:capture)x=-1;
    Cache cache;
    auto frame=std::make_unique<DsFrameGeometry>();
    assert(frame->prepare(gpu,cache,capture,1,false)&&frame->valid);
    assert(frame->drawCount==2&&frame->vertexCount==6&&frame->indexCount==6&&cache.reads==1);
    assert(frame->draws[0].texture==7&&frame->vertices[5]==0xffff0002u&&frame->indices[3]==3);
    assert(frame->config.screen[0]==256&&frame->config.screen[1]==192&&
           frame->config.toon[0][0]==1&&frame->config.fogDensity[0][0]==1);
    assert(clearPlane(gpu.RenderClearAttr1,gpu.RenderClearAttr2)[0]==0xffffff);
    assert(clearBitmapColor(0x801f)==0x1f00003f&&clearBitmapDepth(0xffff)==0x1ffffff);
    // A row-aligned 128x128 texture wholly backed by one capture.
    p.TexParam=(7u<<26)|(4u<<20)|(4u<<23)|0x1000u;
    capture[1]=0x8000|0x10|5;
    DsTextureResolver resolver;DsTextureSelection selected;
    assert(resolver.resolve(p.TexParam,0,true,capture,cache,selected));
    assert(selected.handle==dsCapture128&&(selected.layer&0xffffu)==5&&cache.reads==1);
    // A range spanning different physical owners must use coherent raw VRAM.
    p.TexParam=(7u<<26)|(5u<<20)|(4u<<23)|0x1000u;
    capture[2]=0x8000|0x10|6;
    assert(resolver.resolve(p.TexParam,0,true,capture,cache,selected));
    assert(selected.handle==7&&cache.reads==2);
    // A texture crossing the logical texture-ring boundary is not wholly
    // captured just because one of the covered blocks contains a capture.
    p.TexParam=(7u<<26)|(4u<<20)|(4u<<23)|0xffffu;
    capture[0]=0x8000|0x10|0;
    assert(resolver.resolve(p.TexParam,0,true,capture,cache,selected));
    assert(selected.handle==7&&cache.reads==3);
    // Width-mismatched capture uses the raw decoder even for one block.
    p.TexParam=(7u<<26)|(4u<<20)|(4u<<23)|0x2000u;
    capture[2]=0x8000|0x50|6;
    assert(resolver.resolve(p.TexParam,0,true,capture,cache,selected));
    assert(selected.handle==7&&cache.reads==4);
    // Changing metadata ABI must invalidate the resolver's cached
    // selection even when the DS texture registers remain identical.
    capture[2]=6;
    // A changed capture snapshot requires a new frame-local resolver.
    resolver=DsTextureResolver{};
    assert(resolver.resolve(p.TexParam,0,true,capture,cache,selected,false));
    assert(selected.handle==dsCapture128&&(selected.layer&0xffffu)==6&&cache.reads==4);
    assert(resolver.resolve(p.TexParam,0,true,capture,cache,selected,false));
    assert(selected.handle==dsCapture128&&cache.reads==4);
    assert(resolver.resolve(p.TexParam,0,true,capture,cache,selected));
    assert(selected.handle==7&&cache.reads==5);
    // Repeated non-adjacent polygon textures reuse a frame-local result.
    // The compressed texture's transparency flag and direct-color
    // palette are ignored by upstream Texcache; sampler bits are too.
    DsTextureResolver repeated;
    const unsigned before=cache.reads;
    const uint32_t a=(5u<<26)|11u,b=(7u<<26)|23u;
    assert(repeated.resolve(a,7,true,capture,cache,selected));
    assert(repeated.resolve(b,9,true,capture,cache,selected));
    for(unsigned i=0;i<256;++i){
        assert(repeated.resolve(a|(1u<<29)|((i&15u)<<16),7,true,capture,cache,selected));
        assert(selected.handle==7);
        assert(repeated.resolve(b,i,true,capture,cache,selected));
        assert(selected.handle==7);
    }
    assert(cache.reads==before+2);
    // Disabled or format-zero textures must not call the decoder.
    assert(repeated.resolve(a,99,false,capture,cache,selected)&&selected.handle==0);
    assert(repeated.resolve(0,123,true,capture,cache,selected)&&selected.handle==0);
    assert(cache.reads==before+2);
    // Protect exactly the upcoming decoded textures, independently of
    // polygon order, repeated sampler states and directly sampled captures.
    std::array<Polygon,8> scene{};
    std::array<uint64_t,DsFrameGeometry::maxPolygons> required{};
    size_t count=0;
    gpu.RenderNumPolygons=scene.size();
    for(unsigned i=0;i<scene.size();++i)gpu.RenderPolygonRAM[i]=&scene[i];
    scene[0].TexParam=(7u<<26)|23u;scene[0].TexPalette=123;
    scene[1].TexParam=scene[0].TexParam|(15u<<16);scene[1].TexPalette=987;
    scene[2].TexParam=(5u<<26)|11u;scene[2].TexPalette=7;
    scene[3].TexParam=scene[2].TexParam|(1u<<29);scene[3].TexPalette=7;
    scene[4].TexParam=(7u<<26)|(4u<<20)|(4u<<23)|0x1000u;
    scene[5].TexParam=scene[4].TexParam|(1u<<20); // wrong capture width
    scene[6].TexParam=(1u<<26)|12u;scene[6].Degenerate=true;
    capture[1]=0x8015;capture[2]=0x8016;
    assert(DsFrameGeometry::requiredTextures(gpu,capture,required,count)&&count==3);
    std::array<uint64_t,3> expected{textureCacheKey(scene[0].TexParam,123),
        textureCacheKey(scene[2].TexParam,7),textureCacheKey(scene[5].TexParam,0)};
    std::sort(expected.begin(),expected.end());
    assert(std::equal(expected.begin(),expected.end(),required.begin()));
    gpu.RenderDispCnt=0;
    assert(DsFrameGeometry::requiredTextures(gpu,capture,required,count)&&count==0);
    gpu.RenderDispCnt=1;gpu.RenderNumPolygons=2049;
    assert(!DsFrameGeometry::requiredTextures(gpu,capture,required,count));
    gpu.RenderNumPolygons=2;gpu.RenderPolygonRAM[0]=&p;
    gpu.RenderPolygonRAM[1]=nullptr;
    assert(!DsFrameGeometry::requiredTextures(gpu,capture,required,count));
    assert(!frame->prepare(gpu,cache,capture,1,false)&&!frame->valid);
    std::puts("PASS DS packed polygons, center fan, wireframe, line deduplication, capacity, render keys and emulator frame data");
}
