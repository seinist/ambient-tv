// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_texture_prune.h"
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <unordered_map>
#include <vector>
using namespace ambient::melonds;
struct Slot {uint32_t TextureID,Layer;};
struct Entry {Slot Texture;};
struct CountingCache : std::unordered_map<uint64_t,Entry> {
    unsigned begins=0,ends=0;
    mutable unsigned constBegins=0,constEnds=0,constFinds=0;
    auto begin(){++begins;return std::unordered_map<uint64_t,Entry>::begin();}
    auto end(){++ends;return std::unordered_map<uint64_t,Entry>::end();}
    auto begin() const {++constBegins;return std::unordered_map<uint64_t,Entry>::begin();}
    auto end() const {++constEnds;return std::unordered_map<uint64_t,Entry>::end();}
    auto find(uint64_t key) const {++constFinds;return std::unordered_map<uint64_t,Entry>::find(key);}
    auto find(uint64_t key) {return std::unordered_map<uint64_t,Entry>::find(key);}
};
struct PressureCache {
    std::unordered_map<uint64_t,Entry> cache;
    std::vector<uint32_t> arrays[8][8];
    std::vector<Slot> free[8][8];
    unsigned retired=0,recycles=0;
    TextureDemand RequiredTextureDemand(const uint64_t* keys,size_t count) const {
        return requiredTextureDemand(cache,free,keys,count);
    }
    size_t PruneUnusedArrays(const uint64_t* keys,size_t count){
        return pruneUnusedTextureArrays(cache,arrays,free,[&](uint32_t){++retired;},keys,count);
    }
    size_t PruneUnneededArrays(const uint64_t* keys,size_t count){
        return pruneUnneededTextureArrays(cache,arrays,free,keys,count,[&](uint32_t){++retired;},true);
    }
    size_t RecycleColdLayers(const uint64_t* keys,size_t count){
        ++recycles;return recycleColdTextureLayers(cache,free,keys,count);
    }
};
int main(){
    {
    unsigned membershipCases=0;
    for(unsigned mask=0;mask<256;++mask){
        TextureArrayMembership<uint32_t> members;
        const uint32_t handles[]={0,1,63,64,255,256,257,UINT32_MAX};
        for(unsigned i=0;i<8;++i)if(mask&(1u<<i)){
            members.insert(handles[i]);members.insert(handles[i]);
        }
        for(unsigned i=0;i<8;++i){assert(members.count(handles[i])==bool(mask&(1u<<i)));++membershipCases;}
        assert(!members.count(128)&&!members.count(258));
    }
    TextureArrayMembership<int32_t> signedHandles;
    signedHandles.insert(-1);signedHandles.insert(256);
    assert(signedHandles.count(-1)&&signedHandles.count(256)&&!signedHandles.count(-2));
    TextureArrayMembership<const void*> pointers;
    int a=0,b=0;pointers.insert(&a);assert(pointers.count(&a)&&!pointers.count(&b));
    unsigned reclaimCases=0;
    for(unsigned mask=0;mask<256;++mask)for(unsigned severe=0;severe<2;++severe){
        const uint32_t handles[]={1,63,64,128,255,256,257,UINT32_MAX};
        std::unordered_map<uint64_t,Entry> cache;
        std::vector<uint32_t> arrays[8][8];std::vector<Slot> free[8][8];
        std::vector<uint32_t> retired;
        for(unsigned i=0;i<8;++i){
            arrays[0][i%2].push_back(handles[i]);
            free[0][i%2].push_back({handles[i],1});
            if(severe||(mask&(1u<<i)))cache.emplace(i,Entry{{handles[i],0}});
        }
        auto retire=[&](uint32_t h){retired.push_back(h);};
        std::vector<uint64_t> required;
        for(unsigned i=0;i<8;++i)if(mask&(1u<<i))required.push_back(i);
        auto n=severe?pruneUnneededTextureArrays(cache,arrays,free,required.data(),required.size(),retire):pruneUnusedTextureArrays(cache,arrays,free,retire);
        unsigned expected=0;
        for(unsigned i=0;i<8;++i){
            bool live=bool(mask&(1u<<i));const auto h=handles[i];
            assert(cache.count(i)==unsigned(live));
            assert(std::count(arrays[0][i%2].begin(),arrays[0][i%2].end(),h)==unsigned(live));
            assert(std::count_if(free[0][i%2].begin(),free[0][i%2].end(),[&](Slot s){return s.TextureID==h;})==unsigned(live));
            assert(std::count(retired.begin(),retired.end(),h)==unsigned(!live));expected+=!live;
        }
        assert(n==expected);++reclaimCases;
    }
    unsigned lookupCases=0;
    for(unsigned resident=0;resident<=16;++resident)
    for(unsigned count=0;count<=32;++count)
    for(unsigned offset=0;offset<=16;++offset){
        std::unordered_map<uint64_t,Entry> cache;
        std::vector<uint32_t> arrays[8][8];std::vector<Slot> free[8][8];
        std::vector<uint64_t> keys;
        for(unsigned i=0;i<count;++i)keys.push_back(offset+i);
        for(unsigned i=0;i<resident;++i){
            cache.emplace(i,Entry{{i+1,0}});
            arrays[0][0].push_back(i+1);free[0][0].push_back({i+1,1});
        }
        unsigned retired=0;
        const auto n=pruneUnneededTextureArrays(cache,arrays,free,keys.data(),keys.size(),[&](uint32_t h){
            assert(h&&h<=resident);assert(!(retired&(1u<<(h-1))));retired|=1u<<(h-1);
        });
        unsigned expected=0;
        for(unsigned i=0;i<resident;++i){
            const bool live=i>=offset&&i-offset<count;
            assert(cache.count(i)==unsigned(live));
            assert(bool(retired&(1u<<i))==!live);expected+=!live;
        }
        assert(n==expected&&arrays[0][0].size()==resident-expected&&free[0][0].size()==resident-expected);
        ++lookupCases;
    }
    std::printf("PASS %u sparse/dense key lookup cases\n",lookupCases);
    std::printf("PASS %u membership checks, %u reclamation cases, signed/pointer controls\n",membershipCases,reclaimCases);
    }
    // Predict both byte and handle pressure across all DS dimensions,
    // including the 8 MiB slab ceiling and partially available layers.
    unsigned demandCases=0;
    for(unsigned x=0;x<8;++x)for(unsigned y=0;y<8;++y)
    for(unsigned resident=0;resident<=2;++resident)
    for(unsigned available=0;available<=4;++available)
    for(unsigned missing: {0u,1u,2u,3u,4u,63u,64u,65u,129u}){
        std::unordered_map<uint64_t,Entry> c;
        std::vector<Slot> f[8][8];
        std::vector<uint64_t> keys;
        const uint64_t base=(uint64_t(x)<<20)|(uint64_t(y)<<23)|(7u<<26);
        for(unsigned i=0;i<resident;++i){
            keys.push_back(base+i);c.emplace(base+i,Entry{{1,i}});
        }
        for(unsigned i=0;i<available;++i)f[x][y].push_back({1,16+i});
        for(unsigned i=0;i<missing;++i)keys.push_back(base+256+i);
        const auto demand=requiredTextureDemand(c,f,keys.data(),keys.size());
        const unsigned deficit=missing>available?missing-available:0;
        const uint64_t layerBytes=(8ull<<x)*(8ull<<y)*4;
        const unsigned maxLayers=unsigned(std::min<uint64_t>(64,8388608/layerBytes));
        assert(demand.bytes==deficit*layerBytes);
        assert(demand.arrays==(deficit+maxLayers-1)/maxLayers);
        assert(requiredTextureBytes(c,f,keys.data(),keys.size())==demand.bytes);
        ++demandCases;
    }
    // A cold pool must react to either constraint independently; a
    // resident-only critical scene keeps its cached layers.
    unsigned actionCases=0;
    for(uint64_t bytes=0;bytes<=8;++bytes)for(uint64_t arrays=0;arrays<=8;++arrays)
    for(uint64_t remainingBytes=0;remainingBytes<=16;++remainingBytes)
    for(uint64_t remainingArrays=0;remainingArrays<=16;++remainingArrays)
    for(unsigned pressure=0;pressure<3;++pressure){
        const auto action=texturePressureAction({bytes,arrays},remainingBytes,remainingArrays,
            pressure!=0,pressure==2);
        const bool severe=2*bytes>remainingBytes||2*arrays>remainingArrays||
            (pressure==2&&(bytes||arrays));
        const auto expected=severe?TexturePressureAction::Scene:
            pressure?TexturePressureAction::Unused:TexturePressureAction::None;
        assert(action==expected);++actionCases;
    }
    std::printf("PASS %u texture demand, %u proactive pressure action cases\n",demandCases,actionCases);
    // Real cache/free-list integration: required resident layers survive,
    // free capacity is not thrown away, and cold reuse avoids retirement.
    unsigned reliefCases=0;
    for(unsigned demand=0;demand<=8;++demand)
    for(unsigned available=0;available<=4;++available)
    for(unsigned cold=0;cold<=4;++cold)
    for(unsigned pressure=0;pressure<3;++pressure)
    for(unsigned spare=0;spare<2;++spare){
        PressureCache c;
        c.arrays[0][0]={1,2};
        c.cache.emplace(0,Entry{{1,0}});
        for(unsigned i=0;i<cold;++i)c.cache.emplace(16+i,Entry{{1,16+i}});
        for(unsigned i=0;i<available;++i)c.free[0][0].push_back({2,i});
        if(spare){
            c.arrays[1][0].push_back(3);
            c.cache.emplace(1u<<20,Entry{{3,0}});
            c.free[1][0].push_back({3,1});
        }
        std::vector<uint64_t> required{0};
        for(unsigned i=0;i<demand;++i)required.push_back(128+i);
        const auto initial=c.RequiredTextureDemand(required.data(),required.size());
        const auto result=relieveTexturePressure(c,required.data(),required.size(),256,8,
            pressure!=0,pressure==2);
        assert(result==c.retired);
        assert(c.cache.count(0)==1);
        assert(c.RequiredTextureDemand(required.data(),required.size()).bytes<=initial.bytes);
        if(demand<=available&&demand)assert(c.free[0][0].size()>=demand);
        if(demand>available&&demand<=available+cold){
            assert(result==0&&c.recycles==1);
            assert(c.RequiredTextureDemand(required.data(),required.size()).bytes==0);
        }
        for(const auto& slot:c.free[0][0])
            assert(std::find(c.arrays[0][0].begin(),c.arrays[0][0].end(),slot.TextureID)!=c.arrays[0][0].end());
        ++reliefCases;
    }
    std::printf("PASS %u scene-aware texture relief cases\n",reliefCases);
    // Mixed dimensions and interleaved free lists: protect enough
    // capacity for every required dimension, not just the aggregate.
    unsigned freeProtectionCases=0;
    for(unsigned mask=0;mask<4096;++mask)for(unsigned severe=0;severe<2;++severe){
        PressureCache c;
        std::vector<uint64_t> required;
        unsigned available[2]{},missing[2]{};
        for(unsigned x=0;x<2;++x){
            const uint64_t base=uint64_t(x)<<20;
            const unsigned h=1+x*3;
            c.arrays[x][0]={h,h+1,h+2};
            c.cache.emplace(base,Entry{{h,0}});
            required.push_back(base);
            // A free layer on an already-protected array counts first;
            // two other arrays have alternating entries in the free list.
            const unsigned bits=(mask>>(6*x))&63u;
            if(bits&1u)c.free[x][0].push_back({h,1});
            if(bits&2u)c.free[x][0].push_back({h+1,0});
            if(bits&4u)c.free[x][0].push_back({h+2,0});
            if(bits&8u)c.free[x][0].push_back({h+1,1});
            missing[x]=(bits>>4)&3u;
            available[x]=unsigned(c.free[x][0].size());
            for(unsigned i=0;i<missing[x];++i)required.push_back(base+64+i);
        }
        const auto initial=c.RequiredTextureDemand(required.data(),required.size());
        const auto retired=severe?c.PruneUnneededArrays(required.data(),required.size()):
            c.PruneUnusedArrays(required.data(),required.size());
        assert(retired==c.retired);
        const auto after=c.RequiredTextureDemand(required.data(),required.size());
        assert(after.bytes==initial.bytes&&after.arrays==initial.arrays);
        for(unsigned x=0;x<2;++x){
            const unsigned h=1+x*3;
            assert(c.cache.count(uint64_t(x)<<20));
            assert(c.free[x][0].size()>=std::min(available[x],missing[x]));
            assert(std::find(c.arrays[x][0].begin(),c.arrays[x][0].end(),h)!=c.arrays[x][0].end());
            if(!missing[x])assert(c.arrays[x][0].size()==1);
            for(const auto& slot:c.free[x][0])
                assert(std::find(c.arrays[x][0].begin(),c.arrays[x][0].end(),slot.TextureID)!=c.arrays[x][0].end());
        }
        ++freeProtectionCases;
    }
    std::printf("PASS %u mixed-dimension free protection cases\n",freeProtectionCases);
    // The cheap polygon bound must never bypass a required pressure
    // action. Exercise both half-budget edges and legal dimension sizes.
    unsigned planCases=0;
    for(uint64_t possible=0;possible<=16;++possible)
    for(uint64_t keys=0;keys<=possible;++keys)
    for(unsigned x=0;x<8;++x)for(unsigned y=0;y<8;++y)
    for(unsigned byteEdge=0;byteEdge<3;++byteEdge)
    for(unsigned arrayEdge=0;arrayEdge<3;++arrayEdge)
    for(unsigned pressure=0;pressure<3;++pressure){
        const uint64_t bytes=keys*((8ull<<x)*(8ull<<y)*4);
        const uint64_t remainingBytes=2*bytes+byteEdge-(bytes||byteEdge?1u:0u);
        const uint64_t remainingArrays=2*keys+arrayEdge-(keys||arrayEdge?1u:0u);
        const auto action=texturePressureAction({bytes,keys},remainingBytes,remainingArrays,
            pressure!=0,pressure==2);
        if(!needsTexturePressurePlan(possible,remainingBytes,remainingArrays,pressure!=0,pressure==2))
            assert(action==TexturePressureAction::None);
        ++planCases;
    }
    assert(!needsTexturePressurePlan(0,0,0,false,false));
    assert(!needsTexturePressurePlan(1,8388608,2,false,false));
    assert(needsTexturePressurePlan(1,8388607,2,false,false));
    assert(needsTexturePressurePlan(1,8388608,1,false,false));
    assert(needsTexturePressurePlan(UINT64_MAX,UINT64_MAX,UINT64_MAX,false,false));
    assert(!needsTexturePressurePlan(1,UINT64_MAX,UINT64_MAX,false,false));
    std::printf("PASS %u bounded pressure planning cases\n",planCases);
    unsigned count=0;
    for(unsigned pattern=0;pattern<4096;++pattern){
        std::unordered_map<uint64_t,Entry> cache;
        std::vector<uint32_t> arrays[8][8];
        std::vector<Slot> free[8][8];
        std::vector<uint32_t> retired;
        for(unsigned i=0;i<12;++i){
            const auto handle=i+1,x=i%8,y=i/8;
            arrays[x][y].push_back(handle);
            if(pattern&(1u<<i)){
                cache.emplace(i,Entry{{handle,0}});
                cache.emplace(i+12,Entry{{handle,1}});
            }else{
                free[x][y].push_back({handle,0});
                free[x][y].push_back({handle,1});
            }
            free[x][y].push_back({handle,2});
        }
        const auto n=pruneUnusedTextureArrays(cache,arrays,free,[&](uint32_t handle){retired.push_back(handle);});
        unsigned expected=0;
        for(unsigned i=0;i<12;++i){
            const auto handle=i+1,x=i%8,y=i/8;
            const bool live=(pattern&(1u<<i))!=0;
            assert(arrays[x][y].size()==unsigned(live));
            assert(free[x][y].size()==unsigned(live));
            if(live)assert(arrays[x][y][0]==handle&&free[x][y][0].TextureID==handle);
            else{assert(std::count(retired.begin(),retired.end(),handle)==1);++expected;}
        }
        assert(n==expected&&retired.size()==expected);
        assert(pruneUnusedTextureArrays(cache,arrays,free,[](uint32_t){assert(false);})==0);
        ++count;
    }
    // Mixed arrays sharing a dimension must preserve each live free layer.
    std::unordered_map<uint64_t,Entry> cache{{1,{{2,0}}},{2,{{4,1}}}};
    std::vector<uint32_t> arrays[8][8];
    std::vector<Slot> free[8][8];
    arrays[7][7]={1,2,3,4,5};
    free[7][7]={{1,0},{2,1},{3,0},{4,0},{5,0}};
    std::vector<uint32_t> retired;
    assert(pruneUnusedTextureArrays(cache,arrays,free,[&](uint32_t h){retired.push_back(h);})==3);
    assert((arrays[7][7]==std::vector<uint32_t>{2,4}));
    assert((retired==std::vector<uint32_t>{1,3,5}));
    assert(free[7][7].size()==2&&free[7][7][0].TextureID==2&&free[7][7][1].TextureID==4);
    // Interleaved lists and uneven slabs: retain the minimum number of
    // extra arrays while preserving capacity and decoder layer order.
    unsigned slabCases=0;
    for(unsigned a=1;a<=5;++a)for(unsigned b=1;b<=5;++b)
    for(unsigned d=1;d<=5;++d)for(unsigned liveMask=0;liveMask<8;++liveMask)
    for(unsigned demand=0;demand<=16;++demand)for(unsigned severe=0;severe<2;++severe){
        std::unordered_map<uint64_t,Entry> c;
        std::vector<uint32_t> arrays[8][8];std::vector<Slot> free[8][8];
        const unsigned caps[]={a,b,d};
        unsigned already=0,total=0;
        for(unsigned i=0;i<3;++i){
            arrays[0][0].push_back(i+1);total+=caps[i];
            if(liveMask&(1u<<i)){c.emplace(i,Entry{{i+1,63}});already+=caps[i];}
        }
        for(unsigned layer=0;layer<5;++layer)
            for(unsigned i=0;i<3;++i)if(layer<caps[i])free[0][0].push_back({i+1,layer});
        const auto original=free[0][0];
        std::vector<uint64_t> keys;
        if(severe)for(unsigned i=0;i<3;++i)if(liveMask&(1u<<i))keys.push_back(i);
        for(unsigned i=0;i<demand;++i)keys.push_back(128+i);
        unsigned retired=0;
        auto retire=[&](uint32_t h){assert(!(retired&(1u<<(h-1))));retired|=1u<<(h-1);};
        if(severe)pruneUnneededTextureArrays(c,arrays,free,keys.data(),keys.size(),retire,true);
        else pruneUnusedTextureArrays(c,arrays,free,retire,keys.data(),keys.size());
        const auto target=std::min(demand,total);
        unsigned minimum=3;
        for(unsigned subset=0;subset<8;++subset){
            if((subset&liveMask)!=liveMask)continue;
            unsigned capacity=0,extra=0;
            for(unsigned i=0;i<3;++i)if(subset&(1u<<i)){
                capacity+=caps[i];extra+=!(liveMask&(1u<<i));
            }
            if(capacity>=target)minimum=std::min(minimum,extra);
        }
        unsigned retained=0;
        for(unsigned i=0;i<3;++i){
            if(liveMask&(1u<<i))assert(!(retired&(1u<<i)));
            else retained+=!(retired&(1u<<i));
        }
        assert(retained==minimum&&free[0][0].size()>=target);
        size_t pos=0;
        for(const auto& slot:original)if(!(retired&(1u<<(slot.TextureID-1)))){
            assert(pos<free[0][0].size());
            assert(free[0][0][pos].TextureID==slot.TextureID&&free[0][0][pos].Layer==slot.Layer);
            ++pos;
        }
        assert(pos==free[0][0].size());
        if(demand<=already)assert(retained==0);
        if(minimum==1){
            unsigned best=UINT32_MAX;
            for(unsigned i=0;i<3;++i)if(!(liveMask&(1u<<i))&&caps[i]>=target-already)
                best=std::min(best,caps[i]);
            assert(free[0][0].size()==already+best);
        }
        for(unsigned i=0;i<3;++i)if(liveMask&(1u<<i))assert(c.count(i));
        ++slabCases;
    }
    std::printf("PASS %u capacity-aware free slab selection cases\n",slabCases);
    // Every subset of four four-layer arrays, including shared and
    // disjoint dimensions. Protect the entire array for any required layer.
    unsigned pressureCases=0;
    for(unsigned placement=0;placement<4;++placement)
    for(unsigned pattern=0;pattern<65536;++pattern){
        CountingCache c;
        std::vector<uint32_t> a[8][8];
        std::vector<Slot> f[8][8];
        unsigned retired=0;
        for(unsigned handle=1;handle<=4;++handle){
            const unsigned x=placement?handle%placement:0, y=placement==3?handle:0;
            a[x][y].push_back(handle);
            for(unsigned layer=0;layer<4;++layer){
                c.emplace((handle-1)*4+layer,Entry{{handle,layer}});
            }
            f[x][y].push_back({handle,4});
        }
        std::vector<uint64_t> required;
        for(unsigned key=0;key<16;++key)if(pattern&(1u<<key))required.push_back(key);
        const auto n=pruneUnneededTextureArrays(c,a,f,required.data(),required.size(),[&](uint32_t h){assert(!(retired&(1u<<h)));retired|=1u<<h;});
        unsigned expected=0;
        for(unsigned h=1;h<=4;++h){
            const bool live=(pattern&(15u<<((h-1)*4)))!=0;
            const unsigned x=placement?h%placement:0,y=placement==3?h:0;
            for(unsigned layer=0;layer<4;++layer)assert(c.count((h-1)*4+layer)==unsigned(live));
            assert(std::count(a[x][y].begin(),a[x][y].end(),h)==unsigned(live));
            assert(std::count_if(f[x][y].begin(),f[x][y].end(),[&](auto s){return s.TextureID==h;})==unsigned(live));
            assert(bool(retired&(1u<<h))==!live);expected+=!live;
        }
        assert(n==expected&&c.begins==1&&c.constBegins==0);
        assert(pruneUnusedTextureArrays(c,a,f,[](uint32_t){assert(false);})==0);
        assert(c.constBegins==1);
        ++pressureCases;
    }
    unsigned keyCases=0;
    for(unsigned fmt=0;fmt<8;++fmt)for(unsigned bits=0;bits<256;++bits)
      for(unsigned pal=0;pal<32;++pal){
        const uint32_t param=(fmt<<26)|((bits&15u)<<16)|((bits&16u)<<25)|
            ((bits&32u)<<25)|((bits&64u)<<23)|((bits&128u)<<13)|0xabcd;
        uint64_t reference=param&~0xC00F0000u;
        if(fmt!=7){
            reference|=uint64_t(pal)<<32;
            if(fmt==5)reference&=~(uint64_t(1)<<29);
        }
        assert(textureCacheKey(param,pal)==reference);
        ++keyCases;
    }
    // Mixed dimensions, varying demand, free capacity and required
    // keys already resident in the cache. Evict exactly the shortfall.
    unsigned layerCases=0;
    for(unsigned x=0;x<8;++x)for(unsigned y=0;y<8;++y)
      for(unsigned resident=0;resident<=4;++resident)
      for(unsigned cold=0;cold<=4;++cold)
      for(unsigned available=0;available<=4;++available)
      for(unsigned missing=0;missing<=4;++missing){
        std::unordered_map<uint64_t,Entry> c;
        std::vector<Slot> f[8][8];
        std::vector<uint64_t> required;
        const uint64_t base=(uint64_t(x)<<20)|(uint64_t(y)<<23)|(7u<<26);
        for(unsigned i=0;i<resident;++i){
            c.emplace(base+i,Entry{{1,i}});
            required.push_back(base+i);
        }
        for(unsigned i=0;i<cold;++i)c.emplace(base+16+i,Entry{{1,16+i}});
        for(unsigned i=0;i<available;++i)f[x][y].push_back({1,32+i});
        for(unsigned i=0;i<missing;++i)required.push_back(base+64+i);
        const auto other=base^(1u<<20);
        c.emplace(other+128,Entry{{2,0}});
        const unsigned shortfall=missing>available?missing-available:0u;
        assert(requiredTextureBytes(c,f,required.data(),required.size())==
            uint64_t(shortfall)*(256ull<<(x+y)));
        const unsigned expected=std::min(cold,shortfall);
        assert(recycleColdTextureLayers(c,f,required.data(),required.size())==expected);
        assert(c.size()==resident+cold+1-expected&&f[x][y].size()==available+expected);
        assert(requiredTextureBytes(c,f,required.data(),required.size())==
            uint64_t(shortfall-expected)*(256ull<<(x+y)));
        for(unsigned i=0;i<resident;++i)assert(c.count(base+i));
        assert(c.count(other+128));
        for(unsigned i=available;i<f[x][y].size();++i)
            assert(f[x][y][i].TextureID==1&&!c.count(base+f[x][y][i].Layer));
        ++layerCases;
      }
    // Count both lookup end() checks and traversal end() checks. All
    // resident entries are cold, so each scanned entry satisfies a deficit.
    unsigned scanCases=0;
    for(unsigned demand=0;demand<=8;++demand)for(unsigned available=0;available<=8;++available){
        CountingCache c;
        std::vector<Slot> f[8][8];
        std::vector<uint64_t> required;
        for(unsigned i=0;i<256;++i)c.emplace(i,Entry{{1,i}});
        for(unsigned i=0;i<available;++i)f[0][0].push_back({2,i});
        for(unsigned i=0;i<demand;++i)required.push_back(1024+i);
        const unsigned deficit=demand>available?demand-available:0;
        assert(recycleColdTextureLayers(c,f,required.data(),required.size())==deficit);
        assert(c.begins==unsigned(deficit!=0)&&c.ends==deficit);
        assert(c.constFinds==demand&&c.constEnds==demand&&c.constBegins==0);
        assert(c.size()==256-deficit&&f[0][0].size()==available+deficit);
        ++scanCases;
    }
    std::printf("PASS %u bounded cache scan cases\n",scanCases);
    // Independent dimension oracle and operation counts around the
    // dense/sparse crossover, including noncanonical caller input.
    unsigned censusCases=0;
    for(unsigned resident=0;resident<=16;++resident)
    for(unsigned count=0;count<=288;count+=8)
    for(unsigned ordering=0;ordering<3;++ordering){
        CountingCache c;
        std::vector<uint64_t> required;
        for(unsigned i=0;i<resident;++i)
            c.emplace((uint64_t(i%8)<<20)|(uint64_t(i/8)<<23)|i,Entry{{i+1,0}});
        for(unsigned i=0;i<count;++i)
            required.push_back((uint64_t(i%8)<<20)|(uint64_t((i/8)%8)<<23)|i);
        std::sort(required.begin(),required.end());
        if(ordering==1)std::reverse(required.begin(),required.end());
        if(ordering==2&&count>1)required[1]=required[0];
        TextureLayerCensus expected{};
        const auto& base=static_cast<const std::unordered_map<uint64_t,Entry>&>(c);
        for(auto key:required)if(!base.count(key))++expected[(key>>20)&7u][(key>>23)&7u];
        assert(missingTextureLayers(c,required.data(),required.size())==expected);
        const bool dense=count&&resident<=count/16;
        const bool canonical=ordering==0||count<=1;
        const bool scanned=dense&&resident&&canonical;
        const bool probed=count&&(!dense||(resident&&!canonical));
        assert(c.constBegins==unsigned(scanned));
        assert(c.constFinds==(probed?count:0));
        std::vector<Slot> f[8][8];
        uint64_t expectedBytes=0,expectedArrays=0;
        for(unsigned x=0;x<8;++x)for(unsigned y=0;y<8;++y){
            const auto available=(x+y)%3;
            for(unsigned i=0;i<available;++i)f[x][y].push_back({1,i});
            const auto deficit=expected[x][y]>available?expected[x][y]-available:0;
            const auto bytes=256ull<<(x+y);
            const auto ceiling=std::min<uint64_t>(64,8388608/bytes);
            expectedBytes+=deficit*bytes;
            expectedArrays+=deficit/ceiling+(deficit%ceiling!=0);
        }
        const auto demand=requiredTextureDemand(c,f,required.data(),required.size());
        assert(demand.bytes==expectedBytes&&demand.arrays==expectedArrays);
        ++censusCases;
    }
    std::printf("PASS %u adaptive texture census cases\n",censusCases);
    // Compare the optimized native selection with the original sorted
    // policy, including exact tie-breaking and the no-sort fast paths.
    unsigned selectionCases=0;
    for(unsigned a=1;a<=5;++a)for(unsigned b=1;b<=5;++b)
    for(unsigned d=1;d<=5;++d)for(unsigned demand=0;demand<=16;++demand){
        std::array<unsigned,3> perm{1,2,3};
        do {
            std::array<size_t,257> capacity{};
            capacity[1]=a;capacity[2]=b;capacity[3]=d;
            std::array<unsigned,257> order{},priority{};
            for(unsigned i=0;i<perm.size();++i){order[i]=perm[i];priority[perm[i]]=i;}
            auto reference=order;
            std::sort(reference.begin(),reference.begin()+3,[&](unsigned x,unsigned y){
                return capacity[x]!=capacity[y]?capacity[x]>capacity[y]:priority[x]<priority[y];
            });
            size_t remaining=demand;
            unsigned expected=0;
            for(unsigned i=0;remaining&&i<3;++i){
                auto handle=reference[i];
                if(capacity[handle]>=remaining)
                    for(unsigned j=i+1;j<3&&capacity[reference[j]]>=remaining;++j)
                        if(capacity[reference[j]]<capacity[handle])handle=reference[j];
                expected|=1u<<handle;
                remaining-=std::min(remaining,capacity[handle]);
            }
            TextureArrayMembership<uint32_t> chosen;
            const auto before=order;
            protectNativeTextureSlabs<uint32_t>(capacity,order,priority,3,demand,chosen);
            unsigned actual=0;
            for(unsigned i=1;i<=3;++i)if(chosen.count(i))actual|=1u<<i;
            assert(actual==expected&&chosen.empty()==(expected==0));
            if(!demand||demand<=std::max({a,b,d})||demand>=a+b+d)assert(order==before);
            ++selectionCases;
        }while(std::next_permutation(perm.begin(),perm.end()));
    }
    std::printf("PASS %u exact native slab selection cases\n",selectionCases);
    // Dense scene with a mixed resident/cold cache in two dimensions.
    // Pruning may not increase decoder demand, and recycling must cover
    // the exact shortfall without evicting any required resident key.
    unsigned denseCases=0;
    for(unsigned available=0;available<=32;++available)
    for(unsigned mode=0;mode<3;++mode){
        PressureCache c;
        std::vector<uint64_t> required;
        for(unsigned x=0;x<2;++x){
            const uint64_t base=uint64_t(x)<<20;
            const unsigned h=x*3+1;
            c.arrays[x][0]={h,h+1,h+2};
            c.cache.emplace(base,Entry{{h,0}});
            c.cache.emplace(base+100,Entry{{h,1}});
            for(unsigned i=0;i<32;++i)required.push_back(base+i);
            for(unsigned i=0;i<available;++i)c.free[x][0].push_back({h+1+i%2,i/2});
        }
        const auto initial=c.RequiredTextureDemand(required.data(),required.size());
        if(mode==0)c.PruneUnusedArrays(required.data(),required.size());
        if(mode==1)c.PruneUnneededArrays(required.data(),required.size());
        if(mode==2)assert(c.RecycleColdLayers(required.data(),required.size())==(available<31?2u:0u));
        const auto after=c.RequiredTextureDemand(required.data(),required.size());
        if(mode<2)assert(after.bytes==initial.bytes&&after.arrays==initial.arrays);
        else assert(after.bytes==initial.bytes-(available<31?768u:0u));
        for(unsigned x=0;x<2;++x){
            const uint64_t base=uint64_t(x)<<20;
            assert(c.cache.count(base));
            assert(c.free[x][0].size()>=std::min(available,31u));
            for(const auto& slot:c.free[x][0])
                assert(std::find(c.arrays[x][0].begin(),c.arrays[x][0].end(),slot.TextureID)!=c.arrays[x][0].end());
        }
        ++denseCases;
    }
    std::printf("PASS %u dense scene pressure integration cases\n",denseCases);
    unsigned mixedCases=0;
    for(unsigned mask=0;mask<4096;++mask){
        std::unordered_map<uint64_t,Entry> c;
        std::vector<Slot> f[8][8];
        std::vector<uint64_t> required;
        unsigned expected=0;
        for(unsigned x=0;x<3;++x){
            const unsigned demand=(mask>>(4*x))&3u;
            const unsigned available=(mask>>(4*x+2))&1u;
            const unsigned cold=1+((mask>>(4*x+3))&1u);
            const uint64_t base=uint64_t(x)<<20;
            c.emplace(base,Entry{{x+1,0}});
            required.push_back(base);
            for(unsigned i=0;i<cold;++i)c.emplace(base+16+i,Entry{{x+1,16+i}});
            for(unsigned i=0;i<available;++i)f[x][0].push_back({x+1,32+i});
            for(unsigned i=0;i<demand;++i)required.push_back(base+64+i);
            expected+=std::min(cold,demand>available?demand-available:0u);
        }
        assert(recycleColdTextureLayers(c,f,required.data(),required.size())==expected);
        for(unsigned x=0;x<3;++x){
            const unsigned demand=(mask>>(4*x))&3u;
            const unsigned available=(mask>>(4*x+2))&1u;
            const unsigned cold=1+((mask>>(4*x+3))&1u);
            const unsigned reclaimed=std::min(cold,demand>available?demand-available:0u);
            const uint64_t base=uint64_t(x)<<20;
            assert(c.count(base)&&f[x][0].size()==available+reclaimed);
            assert(c.count(base+16)+(cold==2?c.count(base+17):0)==cold-reclaimed);
        }
        ++mixedCases;
    }
    std::printf("PASS %u mixed dimension cases\n",mixedCases);
    std::printf("PASS %u array reclamation, %u protected scene configurations, %u key cases, %u layer recycling cases\n",count,pressureCases,keyCases,layerCases);
}
