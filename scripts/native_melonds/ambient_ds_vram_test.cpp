// SPDX-License-Identifier: GPL-3.0-or-later
#include "ambient_ds_vram.h"
#include <cassert>
#include <algorithm>
#include <array>
#include <cstdio>
#include <vector>
using namespace ambient::melonds;
int main(){
    uint64_t words[16]{};
    for(unsigned bit=0;bit<1024;++bit){
        words[bit/64]=uint64_t(1)<<(bit%64);
        for(unsigned start:{0u,1u,63u,64u,511u,1023u})
            for(unsigned count:{0u,1u,32u,64u,65u,512u,1024u,2048u}){
                const bool expected=count>=1024||((bit+1024-start)%1024)<count;
                assert(dirtyCircular(words,1024,start,count)==expected);
            }
        words[bit/64]=0;
    }
    uint64_t palette=uint64_t(1)<<63;
    assert(dirtyLinear(&palette,64,48,16));
    assert(!dirtyLinear(&palette,64,48,64));
    assert(!dirtyLinear(&palette,64,63,0));
    words[1]=1;words[2]=1;words[5]=1;
    unsigned calls=0;
    assert(dirtyVramRows(words,256,[&](unsigned a,unsigned b){
        if(calls++==0){assert(a==32&&b==96);}else{assert(a==160&&b==192);}
        return true;
    })&&calls==2);
    assert(!dirtyVramRows(words,31,[](unsigned,unsigned){return true;}));
    for(unsigned v=0;v<65536;++v){
        const auto w=uint16_t(v),p=dsR5G5B5A1(w),q=dsA1R5G5B5(w);
        assert(((p>>11)&31)==(w&31)&&((p>>6)&31)==((w>>5)&31)&&
               ((p>>1)&31)==((w>>10)&31)&&(p&1)==(w>>15));
        assert(((q>>10)&31)==(w&31)&&((q>>5)&31)==((w>>5)&31)&&
               (q&31)==((w>>10)&31)&&(q>>15)==(w>>15));
        auto rgba=[](unsigned x){return uint8_t((x*255+15)/31);};
        assert(dsRgba8To5551(rgba(w&31),rgba((w>>5)&31),rgba((w>>10)&31),(w>>15)?255:0)==w);
    }
    // Raw native transfer matches the downscale shader's truncation,
    // including the nonzero-alpha rule and all 8-bit channel values.
    for(unsigned channel=0;channel<256;++channel)for(unsigned alpha=0;alpha<256;++alpha){
        const auto q=uint8_t(((channel>>3)*255+15)/31);
        const auto a=uint8_t(alpha?255:0);
        const auto raw=uint8_t(channel);
        assert(dsRawCaptureTo5551(raw,0,0,uint8_t(alpha))==dsRgba8To5551(q,0,0,a));
        assert(dsRawCaptureTo5551(0,raw,0,uint8_t(alpha))==dsRgba8To5551(0,q,0,a));
        assert(dsRawCaptureTo5551(0,0,raw,uint8_t(alpha))==dsRgba8To5551(0,0,q,a));
    }
    const auto mosaic=dsMosaicTable();
    for(unsigned m=0;m<16;++m)for(unsigned x=0;x<256;++x)assert(mosaic[m*256+x]==int(x%(m+1)));
    for(unsigned bank=0;bank<4;++bank)for(unsigned start=0;start<4;++start)
        for(unsigned len=0;len<=4;++len){
            VramSyncPlan p;assert(planVramSync(bank,start,len,p));
            bool seen[4]{};unsigned total=0;
            for(unsigned i=0;i<p.count;++i){
                const auto s=p.spans[i];
                assert(s.last>s.first&&s.wordOffset==s.dirtyFirst*256);
                assert((s.last-s.first)*p.width==s.dirtyCount*256);
                for(unsigned b=s.dirtyFirst/64;b<(s.dirtyFirst+s.dirtyCount)/64;++b){
                    assert(b<4&&!seen[b]);seen[b]=true;++total;
                }
            }
            assert(total==(len?len:1));
            for(unsigned j=0;j<(len?len:1);++j)assert(seen[(start+j)%4]);
        }
    VramSyncPlan p;assert(!planVramSync(4,0,1,p)&&!planVramSync(0,4,0,p)&&!planVramSync(0,0,5,p));
    std::vector<uint8_t> vram(128*1024,0x55),rgba(2*64*256*4,0);
    for(size_t i=0;i<rgba.size();i+=4){rgba[i]=255;rgba[i+3]=255;}
    unsigned dirtyCount=0;
    auto mark=[&](unsigned first,unsigned n){assert(first==0||first==192);dirtyCount+=n;};
    assert(!applyVramSync(0,3,2,rgba.data(),rgba.size()-1,vram.data(),vram.size(),mark));
    assert(dirtyCount==0&&vram[0]==0x55);
    assert(applyVramSync(0,3,2,rgba.data(),rgba.size(),vram.data(),vram.size(),mark));
    assert(dirtyCount==128);
    for(size_t i=0;i<vram.size();i+=2){
        bool active=i<32768||i>=98304;
        assert(vram[i]==(active?0x1f:0x55)&&vram[i+1]==(active?0x80:0x55));
    }
    std::bitset<256> dirtyRows;
    for(unsigned row:{0u,1u,9u,254u,255u})dirtyRows.set(row);
    unsigned runs=0;
    assert(visitDirtyRows(dirtyRows,[&](unsigned first,unsigned last){
        constexpr unsigned expected[3][2]={{0,2},{9,10},{254,256}};
        assert(runs<3&&first==expected[runs][0]&&last==expected[runs][1]);
        ++runs;return true;
    })&&runs==3);
    assert(!visitDirtyRows(dirtyRows,[](unsigned,unsigned){return false;}));
    dirtyRows.reset();
    assert(visitDirtyRows(dirtyRows,[](unsigned,unsigned){return false;}));
    CpuBackedCaptures cpu;
    for(unsigned key=0;key<64;++key){
        assert(cpu.mark(key&3,(key>>2)&3,key>>4));
        for(unsigned other=0;other<64;++other)
            assert(cpu.contains((other<<16)|0xa4001f1fu)==(key==other));
        cpu.clear(key&3,(key>>2)&3,key>>4);
        assert(!cpu.contains(key<<16));
    }
    assert(!cpu.mark(4,0,0)&&!cpu.mark(0,4,0)&&!cpu.mark(0,0,4));
    assert(cpu.mark(0,0,0)&&cpu.mark(3,3,3));
    cpu.reset();assert(!cpu.contains(0)&&!cpu.contains(63u<<16));
    for(unsigned bank=0;bank<4;++bank)for(unsigned start=0;start<4;++start)
      for(unsigned size=0;size<4;++size){
        CaptureCoverage coverage;
        assert(coverage.allocate(bank,start,size,false));
        assert(!coverage.anyPending());
        assert(!coverage.fullyCovered(bank,start,size));
        assert(coverage.rows(bank,start,size)->none());
        const unsigned height=CaptureCoverage::height(size);
        assert(coverage.record(bank,start,size,1,3));
        assert(coverage.record(bank,start,size,height-2,height-1));
        assert(!coverage.record(bank,start,size,height-1,height+1));
        assert(coverage.allocate(bank,start,size,true));
        assert(coverage.rows(bank,start,size)->count()==3);
        for(unsigned row=0;row<256;++row){
            const unsigned logical=(row+256-start*64)%256;
            const bool valid=size&&(logical==1||logical==2||logical==height-2);
            assert(coverage.hasLargeRow(bank,start,row*256)==valid);
        }
        assert(!coverage.hasLargeRow(bank,start,65536)&&!coverage.hasLargeRow(bank,start,1));
        assert(coverage.pending(bank,start,size)&&coverage.anyPending());
        auto checkpoint=coverage;
        assert(checkpoint.anyPending());
        coverage.synchronized(bank,start,size);
        assert(!coverage.anyPending()&&checkpoint.anyPending());
        checkpoint.invalidate(bank,start,size);
        assert(!checkpoint.anyPending());
        assert(!coverage.pending(bank,start,size));
        assert(coverage.dirtyRows(bank,start,size)->none());
        assert(coverage.rows(bank,start,size)->count()==3);
        // Rewriting an already valid row creates fresh GPU data too.
        assert(coverage.record(bank,start,size,1,2)&&coverage.pending(bank,start,size));
        assert(coverage.dirtyRows(bank,start,size)->count()==1);
        assert(coverage.dirtyRows(bank,start,size)->test(1));
        assert(coverage.rows(bank,start,size)->count()==3);
        VramSyncPlan plan;
        assert(planVramSync(bank,start,size,plan));
        size_t freshBytes=0;
        assert(visitVramSyncRuns(bank,start,size,coverage.dirtyRows(bank,start,size),
            [&](unsigned first,unsigned last,size_t){freshBytes+=size_t(last-first)*plan.width*4;return true;}));
        assert(freshBytes==plan.width*4u);
        // The fresh row must not overwrite previously synchronized rows.
        std::vector<uint8_t> fresh(vramSyncBytes(plan),255);
        std::fill(vram.begin(),vram.end(),0x55);
        assert(applyVramSyncSelected(bank,start,size,*coverage.dirtyRows(bank,start,size),
            fresh.data(),fresh.size(),vram.data(),vram.size(),[](unsigned,unsigned){}));
        for(unsigned word=0;word<65536;++word){
            const unsigned logical=(word+65536-start*16384)%65536;
            const bool written=logical/plan.width==1;
            assert(vram[word*2]==(written?255:0x55)&&vram[word*2+1]==(written?255:0x55));
        }
        assert(coverage.allocate(bank,start,size,true));
        assert(coverage.dirtyRows(bank,start,size)->count()==1);
        // DMA only the same rows that the CPU will consume, preserving
        // wrapped offsets and leaving all holes untouched.
        std::vector<uint8_t> source(vramSyncBytes(plan),0x55);
        size_t transferred=0;
        assert(visitVramSyncRuns(bank,start,size,coverage.rows(bank,start,size),
            [&](unsigned first,unsigned last,size_t offset){
                const size_t bytes=size_t(last-first)*plan.width*4;
                assert(offset+bytes<=source.size());
                std::fill(source.begin()+offset,source.begin()+offset+bytes,255);
                transferred+=bytes;return true;
            }));
        assert(transferred==3u*plan.width*4u);
        assert(!visitVramSyncRuns(bank,start,size,coverage.rows(bank,start,size),
            [](unsigned,unsigned,size_t){return false;}));
        std::fill(vram.begin(),vram.end(),0x55);
        std::bitset<256> marked;
        assert(applyVramSyncSelected(bank,start,size,*coverage.rows(bank,start,size),
            source.data(),source.size(),vram.data(),vram.size(),
            [&](unsigned first,unsigned n){for(unsigned j=first;j<first+n;++j)marked.set(j);}));
        std::bitset<256> expectedDirty;
        for(unsigned word=0;word<65536;++word){
            const unsigned logicalWord=(word+65536-start*16384)%65536;
            const unsigned row=logicalWord/plan.width;
            const bool written=row<height&&(row==1||row==2||row==height-2);
            assert(vram[word*2]==(written?255:0x55)&&vram[word*2+1]==(written?255:0x55));
            if(written)expectedDirty.set(word/256);
        }
        assert(marked==expectedDirty);
        // Native RGBA bytes must be quantized while preserving sparse holes.
        std::fill(source.begin(),source.end(),uint8_t(7));
        std::fill(vram.begin(),vram.end(),0x55);
        assert(applyVramSyncSelected(bank,start,size,*coverage.rows(bank,start,size),
            source.data(),source.size(),vram.data(),vram.size(),[](unsigned,unsigned){},true));
        for(unsigned word=0;word<65536;++word){
            const unsigned row=((word+65536-start*16384)%65536)/plan.width;
            const bool written=row<height&&(row==1||row==2||row==height-2);
            assert(vram[word*2]==(written?0:0x55)&&vram[word*2+1]==(written?0x80:0x55));
        }
        assert(coverage.allocate(bank,start,size,false));
        assert(coverage.rows(bank,start,size)->none()&&!coverage.pending(bank,start,size));
        assert(coverage.allocate(bank,start,(size+1)%4,true));
        assert(!coverage.rows(bank,start,size));
        assert(coverage.rows(bank,start,(size+1)%4)->none());
        assert(coverage.record(bank,start,(size+1)%4,0,1));
        coverage.invalidate(bank,start,size); // stale size must not invalidate a different capture
        assert(coverage.pending(bank,start,(size+1)%4));
        coverage.invalidate(bank,start,(size+1)%4);
        assert(!coverage.rows(bank,start,(size+1)%4));
        assert(coverage.allocate(bank,start,size,false));
        assert(coverage.record(bank,start,size,0,height-1));
        assert(!coverage.fullyCovered(bank,start,size));
        assert(coverage.record(bank,start,size,height-1,height));
        assert(coverage.fullyCovered(bank,start,size));
        coverage.synchronized(bank,start,size);
        assert(coverage.fullyCovered(bank,start,size)&&!coverage.anyPending());
        coverage.reset();
        assert(!coverage.fullyCovered(bank,start,size));
        assert(!coverage.rows(bank,start,(size+1)%4));
      }
    // Physical display/source-B reads must match the actual capture size,
    // owner bank and physical block, not just a cached owner index.
    unsigned rowCases=0;
    for(unsigned bank=0;bank<4;++bank)for(unsigned start=0;start<4;++start)
      for(unsigned size=0;size<4;++size){
        CaptureCoverage coverage;
        assert(coverage.allocate(bank,start,size,false));
        assert(coverage.record(bank,start,size,0,CaptureCoverage::height(size)));
        for(unsigned row=0;row<256;++row)for(unsigned advertised=0;advertised<4;++advertised){
            const unsigned flags=0x8000u|(bank*4+start)|((advertised?advertised:1u)<<4)|(advertised<<6);
            const unsigned logical=(row+256-start*64)%256;
            const int expected=size&&advertised==size&&logical<size*64?int(bank*4+start):-1;
            assert(resolveLargeCaptureRow(coverage,bank,flags,row*256)==expected);
            assert(resolveLargeCaptureRow(coverage,bank,flags^4u,row*256)==-1);
            assert(resolveLargeCaptureRow(coverage,bank,flags^0x8000u,row*256)==-1);
            assert(resolveLargeCaptureRow(coverage,bank,flags,row*256+1)==-1);
            ++rowCases;
        }
      }
    std::printf("PASS %u live capture row identity configurations\n",rowCases);
    // A raw 256-word snapshot may cover two packed 128px rows. Check
    // all physical rows, ring wraps, sparse dirty patterns and unrelated
    // captures against explicit word membership.
    unsigned rawRowCases=0;
    for(unsigned bank=0;bank<4;++bank)for(unsigned start=0;start<4;++start)
      for(unsigned size=0;size<4;++size){
        CaptureCoverage coverage;
        assert(coverage.allocate(bank,start,size,false));
        const unsigned width=size?256:128,height=CaptureCoverage::height(size);
        const unsigned flags=0x8000u|(bank*4+start)|((size?size:1u)<<4)|(size<<6);
        for(unsigned pattern=0;pattern<4;++pattern){
            coverage.synchronized(bank,start,size);
            for(unsigned row=0;row<height;++row)
                if((row+pattern)%5==0)assert(coverage.record(bank,start,size,row,row+1));
            for(unsigned row=0;row<256;++row){
                const unsigned block=row/64;
                if(((block+4-start)&3u)>=(size?size:1u))continue;
                bool expected=false;
                for(unsigned x=0;x<256;++x){
                    const unsigned logical=(row*256+x+65536-start*16384)&65535u;
                    const unsigned captureRow=logical/width;
                    expected|=captureRow<height&&(captureRow+pattern)%5==0;
                }
                assert(captureRawRowNeedsSync(coverage,bank,flags,row*256)==expected);
                assert(captureRawRowNeedsSync(coverage,bank,flags^4u,row*256));
                assert(!captureRawRowNeedsSync(coverage,bank,flags^0x8000u,row*256));
                ++rawRowCases;
            }
        }
        coverage.synchronized(bank,start,size);
        assert(!captureRawRowNeedsSync(coverage,bank,flags,start*16384));
        coverage.invalidate(bank,start,size);
        assert(captureRawRowNeedsSync(coverage,bank,flags,start*16384));
    }
    std::printf("PASS %u sparse raw capture row readback admission cases\n",rawRowCases);
    // Recovery admission: only exact GPU owners or explicitly marked
    // CPU-backed owners with entirely cleared physical flags are legal.
    unsigned recoveryCases=0;
    for(unsigned bank=0;bank<4;++bank)for(unsigned start=0;start<4;++start)
      for(unsigned size=0;size<4;++size)for(unsigned mask=0;mask<256;++mask)
      for(bool marked:{false,true}){
        CpuBackedCaptures cpu;
        if(marked)assert(cpu.mark(bank,start,size));
        const unsigned owner=0x8000u|(bank*4+start)|((size?size:1u)<<4)|(size<<6);
        unsigned flags[4]{};
        for(unsigned i=0;i<4;++i){
            const unsigned state=(mask>>(2*i))&3u;
            flags[i]=state==0?0:state==1?owner:state==2?owner^4u:0x2000u;
        }
        bool live=true,empty=true;
        for(unsigned i=0;i<(size?size:1u);++i){
            const unsigned state=(mask>>(2*((start+i)&3u)))&3u;
            live&=state==1;empty&=state==0;
        }
        assert(recoverableCaptureOwner(cpu,flags,bank,start,size)==(live||(empty&&marked)));
        ++recoveryCases;
      }
    std::printf("PASS %u submitted capture recovery ownership cases\n",recoveryCases);
    unsigned disjointCases=0;
    for(unsigned candidates=0;candidates<65536;++candidates){
        unsigned expected=0;
        unsigned owners[4]{};
        for(unsigned i=0;i<16;++i)if(candidates&(1u<<i))
            for(unsigned b=0;b<(i%4?i%4:1u);++b)++owners[(i/4+b)%4];
        for(unsigned i=0;i<16;++i)if(candidates&(1u<<i)){
            bool unique=true;
            for(unsigned b=0;b<(i%4?i%4:1u);++b)unique&=owners[(i/4+b)%4]==1;
            if(unique)expected|=1u<<i;
        }
        const unsigned actual=disjointRecoveryOwners(candidates);
        assert(actual==expected&&(actual&~candidates)==0);
        unsigned blocks=0;
        for(unsigned i=0;i<16;++i)if(actual&(1u<<i)){
            const auto occupied=capturePhysicalBlocks(i/4,i%4);
            assert(!(blocks&occupied));
            blocks|=occupied;
        }
        ++disjointCases;
    }
    assert(capturePhysicalBlocks(4,0)==0&&capturePhysicalBlocks(0,4)==0);
    std::printf("PASS %u disjoint recovery owner sets\n",disjointCases);
    // Match the exact pinned capture flag ABI, including wrapped owner
    // starts and length. Synced/complete flags do not alter identity.
    for(unsigned bank=0;bank<4;++bank)for(unsigned start=0;start<4;++start)
      for(unsigned size=0;size<4;++size){
        const unsigned flags=0x8000u|(bank*4+start)|((size?size:1u)<<4)|(size<<6);
        for(unsigned other=0;other<64;++other){
            const bool same=other==(bank|(start<<2)|(size<<4));
            assert(captureFlagsMatch(flags,other&3u,(other>>2)&3u,other>>4)==same);
            assert(captureFlagsMatch(flags|0x6000u,other&3u,(other>>2)&3u,other>>4)==same);
        }
        assert(!captureFlagsMatch(flags^0x10u,bank,start,size));
        assert(!captureFlagsMatch(flags^0x8000u,bank,start,size));
      }
    // All four physical blocks may have separate capture owners.
    // Their buffer slices must never overlap, even when only one row is dirty.
    unsigned batchCases=0;
    for(unsigned bank=0;bank<4;++bank)for(unsigned key=0;key<256;++key){
        CaptureCoverage coverage;
        CaptureReadbackBatch batch;
        unsigned occupied=0;
        size_t bytes=0;
        for(unsigned start=0;start<4;++start){
            const unsigned size=(key>>(start*2))&3u;
            assert(coverage.allocate(bank,start,size,false));
            assert(coverage.record(bank,start,size,0,1));
            unsigned mask=0;
            for(unsigned i=0;i<(size?size:1u);++i)mask|=1u<<((start+i)&3u);
            const bool valid=!(occupied&mask);
            const unsigned oldCount=batch.count;
            assert(batch.append(bank,start,size,coverage)==valid);
            if(valid){
                const auto& q=batch.requests[oldCount];
                assert(q.bank==bank&&q.start==start&&q.size==size&&q.offset==bytes&&q.rows.count()==1);
                bytes+=q.bytes;occupied|=mask;
                assert(batch.count==oldCount+1&&batch.bytes==bytes&&bytes<=CaptureReadbackBatch::capacity);
            }else assert(batch.count==oldCount&&batch.bytes==bytes);
            ++batchCases;
        }
        assert(batch.occupied==occupied);
        assert(!batch.append((bank+1)%4,0,0,coverage));
        // A synchronized owner cannot enqueue another transfer.
        const auto q=batch.requests[0];
        coverage.synchronized(q.bank,q.start,q.size);
        const auto count=batch.count;
        assert(batch.append(q.bank,q.start,q.size,coverage)&&batch.count==count);
    }
    std::printf("PASS %u capture readback batch admission cases\n",batchCases);
    // Enumerate all nonoverlapping physical owner maps, including
    // mixed 128/256 widths and wrapped continuation flags. Reject
    // corrupted banks atomically, without emitting a partial batch.
    unsigned liveBankCases=0;
    for(unsigned bank=0;bank<4;++bank)for(unsigned map=0;map<625;++map){
        CaptureCoverage coverage;
        unsigned flags[4]{},occupied=0,dirty=0,code=map;
        bool legal=true;
        for(unsigned start=0;start<4;++start){
            const unsigned choice=code%5;code/=5;
            if(!choice)continue;
            const unsigned size=choice-1,mask=capturePhysicalBlocks(start,size);
            if(occupied&mask){legal=false;break;}
            occupied|=mask;
            const unsigned f=0x8000u|(bank*4+start)|((size?size:1u)<<4)|(size<<6);
            for(unsigned block=0;block<4;++block)
                if(mask&(1u<<block))flags[block]=f|((block&1u)?0x6000u:0);
            assert(coverage.allocate(bank,start,size,false));
            assert(coverage.record(bank,start,size,0,1));
            if((map+start)%3==0)coverage.synchronized(bank,start,size);
            else ++dirty;
        }
        if(!legal)continue;
        for(unsigned block=0;block<4;++block)
            assert(liveCaptureBlock(bank,flags,block)==(flags[block]?
                LiveCaptureBlock::Valid:LiveCaptureBlock::Unowned));
        CaptureReadbackBatch batch;
        assert(planLiveCaptureBank(bank,flags,coverage,batch)&&batch.count==dirty);
        size_t bytes=0;
        for(unsigned i=0;i<batch.count;++i){
            const auto& q=batch.requests[i];
            assert(q.bank==bank&&q.offset==bytes&&q.rows.count()==1);
            assert(coverage.pending(bank,q.start,q.size));
            bytes+=q.bytes;
        }
        assert(bytes==batch.bytes&&bytes<=CaptureReadbackBatch::capacity);
        if(dirty)assert(!planLiveCaptureBank(bank,flags,coverage,batch));
        ++liveBankCases;
        for(unsigned block=0;block<4;++block)if(flags[block]){
            for(unsigned fault:{4u,0x10u,0x40u,0x80u}){
                // Size 0 and size 1 share the same single physical
                // block. Flipping only that bit can be a valid map.
                if(fault==0x40u&&((flags[block]>>6)&3u)<2)continue;
                unsigned bad[4]{flags[0],flags[1],flags[2],flags[3]};
                bad[block]^=fault;
                CaptureReadbackBatch rejected;
                assert(!planLiveCaptureBank(bank,bad,coverage,rejected));
                assert(!rejected.count&&!rejected.bytes&&!rejected.occupied&&rejected.bank==4);
                ++liveBankCases;
            }
            const unsigned size=(flags[block]>>6)&3u;
            if(size>1){
                unsigned bad[4]{flags[0],flags[1],flags[2],flags[3]};
                bad[block]=0;
                // The selected row itself is missing, but another
                // continuation still claims its physical address.
                assert(liveCaptureBlock(bank,bad,block)==LiveCaptureBlock::Invalid);
                CaptureReadbackBatch rejected;
                assert(!planLiveCaptureBank(bank,bad,coverage,rejected));
                assert(!rejected.count&&!rejected.bytes);
                ++liveBankCases;
            }
        }
    }
    // A continuation that extends an already visited smaller owner
    // must not bypass validation merely because its start was seen.
    for(unsigned bank=0;bank<4;++bank){
        CaptureCoverage coverage;
        const unsigned f=0x8000u|bank*4;
        const unsigned flags[4]{f|0x50u,f|0xa0u,0,0};
        CaptureReadbackBatch batch;
        assert(!planLiveCaptureBank(bank,flags,coverage,batch)&&!batch.count);
        ++liveBankCases;
    }
    std::printf("PASS %u complete capture bank ownership cases\\n",liveBankCases);
    // Exercise contiguous runs across wrap boundaries, including pairs
    // of 128px rows sharing one physical dirty bit. Vary pixel colors
    // by logical position so incorrect source offsets cannot pass.
    unsigned runCases=0;
    for(unsigned bank=0;bank<4;++bank)for(unsigned start=0;start<4;++start)
      for(unsigned size=0;size<4;++size){
        const unsigned width=size?256:128,height=CaptureCoverage::height(size);
        std::vector<uint8_t> source(size_t(width)*height*4);
        for(size_t p=0;p<source.size()/4;++p){
            source[p*4]=uint8_t(p*13+p/width);
            source[p*4+1]=uint8_t(p*7+p/256);
            source[p*4+2]=uint8_t(p/width*11);
            source[p*4+3]=uint8_t(p*3);
        }
        for(unsigned pattern=0;pattern<8;++pattern)for(bool raw:{false,true}){
            CaptureCoverage::Rows rows;
            for(unsigned row=0;row<height;++row)
                rows.set(row,pattern==0?false:pattern==1?true:(row+pattern)%7<pattern);
            std::vector<uint8_t> actual(131072,0x55),expected=actual;
            std::bitset<256> dirty,expectedDirty;
            for(unsigned row=0;row<height;++row)if(rows.test(row))
              for(unsigned x=0;x<width;++x){
                const unsigned logical=row*width+x;
                const unsigned physical=(start*16384+logical)&65535u;
                const auto* rgba=source.data()+logical*4;
                const auto word=raw?dsRawCaptureTo5551(rgba[0],rgba[1],rgba[2],rgba[3]):
                                    dsRgba8To5551(rgba[0],rgba[1],rgba[2],rgba[3]);
                expected[physical*2]=uint8_t(word);
                expected[physical*2+1]=uint8_t(word>>8);
                expectedDirty.set(physical/256);
              }
            unsigned previous=0;
            assert(applyVramSyncSelected(bank,start,size,rows,source.data(),source.size(),
                actual.data(),actual.size(),[&](unsigned first,unsigned n){
                    assert(n&&first>=previous&&first+n<=256);
                    previous=first+n;
                    for(unsigned bit=first;bit<previous;++bit){
                        assert(!dirty.test(bit));dirty.set(bit);
                    }
                },raw));
            assert(actual==expected&&dirty==expectedDirty);
            ++runCases;
        }
      }
    std::printf("PASS %u contiguous capture conversion cases\n",runCases);
    // Every 16-bit source word in every supported native upload format.
    std::vector<uint16_t> paletteSource(65536),paletteOutput(65536*4+2,0xdead);
    for(unsigned i=0;i<65536;++i)paletteSource[i]=uint16_t(i);
    for(auto format:{DsPalettePacking::R5G5B5A1,DsPalettePacking::A1R5G5B5,DsPalettePacking::RGBA16}){
        const unsigned stride=format==DsPalettePacking::RGBA16?4:1;
        std::fill(paletteOutput.begin(),paletteOutput.end(),0xdead);
        packDsPalette(paletteSource.data(),paletteOutput.data()+1,paletteSource.size(),format);
        for(unsigned i=0;i<65536;++i){
            const auto* pixel=paletteOutput.data()+1+i*stride;
            if(stride==4){
                for(unsigned c=0;c<3;++c)assert(pixel[c]==(((i>>(c*5))&31u)*65535u+15u)/31u);
                assert(pixel[3]==((i&0x8000u)?65535:0));
            }else if(format==DsPalettePacking::R5G5B5A1)
                assert(*pixel==((i&31u)<<11|((i>>5)&31u)<<6|((i>>10)&31u)<<1|(i>>15)));
            else assert(*pixel==((i&31u)<<10|(i&0x83e0u)|((i>>10)&31u)));
        }
        assert(paletteOutput.front()==0xdead&&paletteOutput[65536*stride+1]==0xdead);
    }
    std::puts("PASS 196608 palette format/word combinations");
    // Exercise every word-aligned vector offset and all scalar tail lengths.
    unsigned paletteTailCases=0;
    for(auto format:{DsPalettePacking::R5G5B5A1,DsPalettePacking::A1R5G5B5,DsPalettePacking::RGBA16}){
        const unsigned stride=format==DsPalettePacking::RGBA16?4:1;
        for(unsigned start=0;start<8;++start)for(unsigned offset=1;offset<=8;++offset)
          for(unsigned count=0;count<=39;++count){
            std::vector<uint16_t> out(offset+count*stride+8,0xdead);
            packDsPalette(paletteSource.data()+start+32750,out.data()+offset,count,format);
            for(unsigned i=0;i<count;++i){
                const unsigned w=start+32750+i;
                const auto* pixel=out.data()+offset+i*stride;
                if(stride==4){
                    for(unsigned c=0;c<3;++c)assert(pixel[c]==(((w>>(c*5))&31u)*65535u+15u)/31u);
                    assert(pixel[3]==((w&0x8000u)?65535:0));
                }else if(format==DsPalettePacking::R5G5B5A1)
                    assert(*pixel==((w&31u)<<11|((w>>5)&31u)<<6|((w>>10)&31u)<<1|(w>>15)));
                else assert(*pixel==((w&31u)<<10|(w&0x83e0u)|((w>>10)&31u)));
            }
            for(unsigned i=0;i<offset;++i)assert(out[i]==0xdead);
            for(unsigned i=offset+count*stride;i<out.size();++i)assert(out[i]==0xdead);
            ++paletteTailCases;
          }
    }
    std::printf("PASS %u palette vector offset/tail cases\n",paletteTailCases);
    // Full/sparse updates, boundary row 64, disjoint runs, and abort.
    unsigned palettePlanCases=0;
    auto checkPlan=[&](auto plan,unsigned extended,bool full,bool standard,uint64_t mask){
        // Plain arrays: GCC 15 -O2 reports a false -Warray-bounds for std::bitset<65>::set.
        std::array<bool,65> actual{},expected{};
        for(unsigned row=0;row<=extended;++row)
            expected[row]=full||(row?bool((mask>>(row-1))&1u):standard);
        const bool expectedAny=std::find(expected.begin(),expected.end(),true)!=expected.end();
        unsigned previous=0,runs=0;
        assert(plan.visit([&](unsigned first,unsigned last){
            assert(first<last&&last<=extended+1&&(!runs||first>previous));
            for(unsigned row=first;row<last;++row)actual[row]=true;
            previous=last;++runs;return true;
        }));
        assert(actual==expected&&plan.any()==expectedAny);
        unsigned calls=0;
        assert(plan.visit([&](unsigned,unsigned){++calls;return false;})==!expectedAny);
        assert(calls==unsigned(expectedAny));
        ++palettePlanCases;
    };
    for(unsigned flags=0;flags<8;++flags){
        const bool uploaded=flags&1,visible=flags&2,standard=flags&4,full=!uploaded||!visible;
        for(unsigned mask=0;mask<65536;++mask)
            checkPlan(PaletteUploadPlan<16>(uploaded,visible,standard,mask),16,full,standard,mask);
        for(unsigned shift:{0u,16u,32u,48u})for(unsigned mask=0;mask<65536;++mask){
            const auto bits=uint64_t(mask)<<shift;
            checkPlan(PaletteUploadPlan<64>(uploaded,visible,standard,bits),64,full,standard,bits);
        }
        for(uint64_t bits:std::array<uint64_t,4>{0,UINT64_MAX,0xaaaaaaaaaaaaaaaaull,0x5555555555555555ull})
            checkPlan(PaletteUploadPlan<64>(uploaded,visible,standard,bits),64,full,standard,bits);
    }
    std::printf("PASS %u sparse palette upload plans\n",palettePlanCases);
    std::puts("PASS DS VRAM dirty ranges, palette packing, mosaic and wrapped capture synchronization");
}
