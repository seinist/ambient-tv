#include "dovi_fel_geometry.h"
#include "dovi_rpu_au.h"
#include "dovi_fel_dual.h"
#include <assert.h>
#include <stdlib.h>
static unsigned freed;
static void release(void *m) { free(m); ++freed; }
static void test_payload_start_codes(void)
{
    // Exercise every word-boundary position, prefix width and starting
    // offset, including a zero preceding a three-byte prefix.
    uint8_t b[256];
    for (size_t n=64; n<=sizeof b; n+=16) {
        for (size_t end=2; end<n; ++end) {
            for (unsigned zeros=2; zeros<=5; ++zeros) {
                memset(b,0x55,n);
                const size_t first=end<zeros?0:end-zeros;
                memset(b+first,0,end-first);
                b[end]=1;
                for (size_t from=0; from<=n; ++from) {
                    size_t a,c;
                    assert(ambient_rpu_start_code(b,n,from,&a)==
                           ambient_rpu_payload_start_code(b,n,from,&c));
                    assert(a==c);
                }
            }
        }
    }
    uint32_t rng=12345;
    for (unsigned round=0; round<100000; ++round) {
        rng^=rng<<13; rng^=rng>>17; rng^=rng<<5;
        size_t n=rng%(sizeof b+1), from=(rng>>16)%(n+2);
        unsigned alphabet=(round&3)==0?2:(round&3)==1?4:(round&3)==2?16:256;
        for (size_t i=0; i<n; ++i) {
            rng^=rng<<13; rng^=rng>>17; rng^=rng<<5;
            b[i]=(uint8_t)(rng%alphabet);
        }
        size_t a,c;
        assert(ambient_rpu_start_code(b,n,from,&a)==
               ambient_rpu_payload_start_code(b,n,from,&c));
        assert(a==c);
    }
}
static void test_fel_strip_ranges(void)
{
    const unsigned modes[]={0,1,2,4};
    uint8_t input[2048],expected[2048],work[2048];
    for(unsigned m=0;m<sizeof(modes)/sizeof(modes[0]);++m){
        unsigned width=modes[m];
        for(unsigned pattern=0;pattern<6;++pattern){
            size_t n=0,kept=0,last_header=0;
            for(unsigned j=0;j<96;++j){
                const bool el=pattern==1||(pattern==2&&j%2==0)||
                    (pattern==3&&j==0)||(pattern==4&&j==95)||(pattern==5&&j==48);
                size_t start=n;
                unsigned len=5+j%7;
                if(width){
                    for(unsigned k=0;k<width;++k)input[n++]=(uint8_t)(len>>(8*(width-1-k)));
                }else{
                    input[n++]=0;input[n++]=0;
                    if(j%2)input[n++]=0;
                    input[n++]=1;
                }
                last_header=n;
                input[n++]=el?0x7e:0x26;input[n++]=1;
                if(el){input[n++]=0x26;input[n++]=1;}
                while(n-last_header<len)input[n++]=0x55;
                if(!el){memcpy(expected+kept,input+start,n-start);kept+=n-start;}
            }
            memcpy(work,input,n);
            size_t size=n;
            assert(ambient_fel_strip_el_framed(work,&size,width)==(kept!=0));
            if(kept){assert(size==kept&&!memcmp(work,expected,kept));}
            else{assert(size==n&&!memcmp(work,input,n));}
            // Corrupt the final header, after any cached ranges/overflow.
            // The complete AU must be rejected before the first write.
            input[last_header+1]=0;
            memcpy(work,input,n);size=n;
            assert(!ambient_fel_strip_el_framed(work,&size,width));
            assert(size==n&&!memcmp(work,input,n));
        }
    }
}
static unsigned pts_released;
static void *pts_release_order[AMBIENT_RPU_PTS_CAPACITY];
static void pts_record_release(void *metadata)
{
    assert(pts_released<AMBIENT_RPU_PTS_CAPACITY);
    pts_release_order[pts_released++]=metadata;
}
static void test_rpu_pts_slots(void)
{
    struct ambient_rpu_pts_queue q={0};
    struct ambient_rpu_pts_entry expected[AMBIENT_RPU_PTS_CAPACITY]={0};
    int tokens[128];
    uint32_t rng=0x5bc7859u;
    for(unsigned round=0;round<100000;++round){
        rng^=rng<<13; rng^=rng>>17; rng^=rng<<5;
        int64_t pts=(int64_t)(rng%128u)-1;
        if(round%257==0)pts=INT64_MAX;
        unsigned op=(rng>>16)%64u;
        size_t match=AMBIENT_RPU_PTS_CAPACITY,free_slot=match;
        for(size_t i=0;i<AMBIENT_RPU_PTS_CAPACITY;++i){
            if(expected[i].metadata && expected[i].pts==pts)match=i;
            if(!expected[i].metadata && free_slot==AMBIENT_RPU_PTS_CAPACITY)free_slot=i;
        }
        if(op<36){
            void *m=(round%113==0)?NULL:&tokens[rng%128u];
            bool ok=pts>0 && m && match==AMBIENT_RPU_PTS_CAPACITY && free_slot<AMBIENT_RPU_PTS_CAPACITY;
            assert(ambient_rpu_pts_insert(&q,pts,m)==ok);
            if(ok)expected[free_slot]=(struct ambient_rpu_pts_entry){pts,m};
        }else if(op<63){
            void *m=NULL;
            if(pts>0 && match<AMBIENT_RPU_PTS_CAPACITY){
                m=expected[match].metadata;
                expected[match]=(struct ambient_rpu_pts_entry){0};
            }
            assert(ambient_rpu_pts_take(&q,pts)==m);
        }else{
            ambient_rpu_pts_clear(&q,NULL);
            pts_released=0;
            ambient_rpu_pts_clear(&q,pts_record_release);
            unsigned n=0;
            for(size_t i=0;i<AMBIENT_RPU_PTS_CAPACITY;++i){
                if(expected[i].metadata){assert(n<pts_released);assert(pts_release_order[n++]==expected[i].metadata);}
                expected[i]=(struct ambient_rpu_pts_entry){0};
            }
            assert(n==pts_released);
        }
        uint64_t occupied=0;
        for(size_t i=0;i<AMBIENT_RPU_PTS_CAPACITY;++i){
            assert(q.entries[i].pts==expected[i].pts);
            assert(q.entries[i].metadata==expected[i].metadata);
            if(expected[i].metadata)occupied|=UINT64_C(1)<<i;
        }
        assert(q.occupied==occupied);
    }
    pts_released=0;
    ambient_rpu_pts_clear(&q,pts_record_release);
    assert(!q.occupied);
    assert(!ambient_rpu_pts_insert(NULL,1,&tokens[0]));
    assert(!ambient_rpu_pts_take(NULL,1));
    for(unsigned i=0;i<AMBIENT_RPU_PTS_CAPACITY;++i)
        assert(ambient_rpu_pts_insert(&q,i+1,&tokens[i]));
    assert(!ambient_rpu_pts_insert(&q,INT64_MAX,&tokens[64]));
    for(unsigned i=0;i<63;++i)assert(ambient_rpu_pts_take(&q,i+1)==&tokens[i]);
    assert(q.occupied==(UINT64_C(1)<<63));
    assert(!ambient_rpu_pts_insert(&q,64,&tokens[64]));
    assert(ambient_rpu_pts_insert(&q,INT64_MAX,&tokens[64]));
    assert(q.occupied==((UINT64_C(1)<<63)|1));
    assert(ambient_rpu_pts_take(&q,64)==&tokens[63]);
    assert(ambient_rpu_pts_take(&q,INT64_MAX)==&tokens[64]);
    assert(!q.occupied);
}
int main(void) {
    test_rpu_pts_slots();
    test_fel_strip_ranges();
    test_payload_start_codes();
    // Ordinary slice, RPU, suffix SEI; both 3- and 4-byte start codes.
    const uint8_t annexb[]={0,0,1,0x26,1,0x80,0,0,0,1,0x7c,1,25,8,0,0,3,1,0x80,0,0,1,0x50,1,0x80};
    struct ambient_rpu_au au;
    assert(ambient_rpu_find(annexb,sizeof annexb,0,&au)==AMBIENT_RPU_FOUND);
    assert(!au.has_nonbase_layer);
    assert(au.has_vcl && au.nal_start==6 && au.nal_end==19 && au.payload_start==12);
    uint8_t rbsp[64]; size_t n;
    assert(ambient_rpu_unescape(annexb+au.payload_start,au.payload_size,rbsp,sizeof rbsp,&n));
    assert(n==6 && rbsp[4]==1);
    const uint8_t prefixed[]={0,0,0,3,0x26,1,0x80,0,0,0,8,0x7c,1,25,8,0,0,3,1};
    assert(ambient_rpu_find(prefixed,sizeof prefixed,4,&au)==AMBIENT_RPU_FOUND);
    assert(au.nal_start==7 && au.nal_end==sizeof prefixed);
    assert(ambient_rpu_find(prefixed,sizeof prefixed-1,4,&au)==AMBIENT_RPU_INVALID);
    assert(ambient_rpu_find(annexb,6,0,&au)==AMBIENT_RPU_NONE);
    assert(ambient_rpu_find(annexb,sizeof annexb,3,&au)==AMBIENT_RPU_INVALID);
    const uint8_t multilayer[]={0,0,1,0x26,9,0x80,0,0,1,0x7e,1,0x80};
    assert(ambient_rpu_find(multilayer,sizeof multilayer,0,&au)==AMBIENT_RPU_NONE);
    assert(au.has_nonbase_layer && !au.has_vcl);
    const uint8_t duplicate[]={0,0,1,0x7c,1,25,8,1,2,3,0,0,1,0x7c,1,25,8,1,2,3};
    assert(ambient_rpu_find(duplicate,sizeof duplicate,0,&au)==AMBIENT_RPU_INVALID);
    const uint8_t invalid_escape[]={25,8,0,0,3,4};
    assert(!ambient_rpu_unescape(invalid_escape,sizeof invalid_escape,rbsp,sizeof rbsp,&n));
    uint8_t combined[]={0,0,1,0x26,1,0x80,0,0,1,0x7e,1,0x02,1,0x90,0,0,1,0x50,1,0x80};
    const uint8_t expected_bl[]={0,0,1,0x26,1,0x80,0,0,1,0x50,1,0x80};
    size_t combined_size=sizeof(combined);
    assert(ambient_fel_strip_el(combined,&combined_size));
    assert(combined_size==sizeof(expected_bl)&&!memcmp(combined,expected_bl,combined_size));
    uint8_t bad[]={0,0,1,0x26,1,0x80,0,0,1,0x7e,1,0x02,0,0x90};
    uint8_t saved[sizeof(bad)];memcpy(saved,bad,sizeof(bad));
    size_t bad_size=sizeof(bad);
    assert(!ambient_fel_strip_el(bad,&bad_size));
    assert(bad_size==sizeof(bad)&&!memcmp(saved,bad,sizeof(bad)));
    // hvcE uses an HEVC configuration record with complete VPS/SPS/PPS arrays.
    uint8_t hvce[47]={0};
    hvce[0]=1;hvce[21]=3;hvce[22]=3;
    for(unsigned i=0;i<3;i++){
        size_t off=23+8*i;
        hvce[off]=0x80|(32+i);hvce[off+2]=1;hvce[off+4]=3;
        hvce[off+5]=(32+i)<<1;hvce[off+6]=1;hvce[off+7]=0x80;
    }
    assert(ambient_fel_hvcc_length(hvce,sizeof(hvce))==4);
    size_t config_size;
    assert(ambient_fel_hvce_prefix(hvce,sizeof(hvce),4,NULL,0,&config_size));
    assert(config_size==27);
    uint8_t config[27];
    assert(ambient_fel_hvce_prefix(hvce,sizeof(hvce),4,config,sizeof(config),&config_size));
    for(unsigned i=0;i<3;i++){
        assert(config[9*i+3]==5&&config[9*i+4]==0x7e&&config[9*i+5]==1);
        assert(config[9*i+6]==((32+i)<<1));
    }
    for(size_t i=0;i<sizeof(hvce);i++)
        assert(!ambient_fel_hvce_prefix(hvce,i,4,NULL,0,&config_size));
    assert(!ambient_fel_hvce_prefix(hvce,sizeof(hvce),4,config,26,&config_size));
    assert(ambient_fel_hvce_prefix(hvce,sizeof(hvce),2,NULL,0,&config_size)&&config_size==21);
    uint8_t sample[]={0,0,0,3,0x26,1,0x80,0,0,0,5,0x7e,1,0x26,1,0x80};
    bool has_el,irap;size_t el_offset;
    assert(ambient_fel_mp4_sample(sample,sizeof(sample),4,&has_el,&irap,&el_offset));
    assert(has_el&&irap&&el_offset==7);
    assert(!ambient_fel_mp4_sample(sample+7,sizeof(sample)-7,4,&has_el,&irap,&el_offset));
    assert(!ambient_fel_mp4_sample(sample,sizeof(sample)-1,4,&has_el,&irap,&el_offset));
    // Dual-track sample: different NAL prefix widths, RPU stays unwrapped.
    const uint8_t bl4[]={0,0,0,3,0x26,1,0x80};
    const uint8_t el2[]={0,3,0x26,1,0x90,0,3,0x7c,1,0xa0};
    const uint8_t merged_expected[]={0,0,0,3,0x26,1,0x80,
        0,0,0,5,0x7e,1,0x26,1,0x90,0,0,0,3,0x7c,1,0xa0};
    uint8_t merged[128];size_t merged_size;
    assert(ambient_fel_dual_sample(bl4,sizeof(bl4),4,el2,sizeof(el2),2,NULL,0,
        false,NULL,0,&merged_size));
    assert(merged_size==sizeof(merged_expected));
    assert(ambient_fel_dual_sample(bl4,sizeof(bl4),4,el2,sizeof(el2),2,NULL,0,
        false,merged,sizeof(merged),&merged_size));
    assert(!memcmp(merged,merged_expected,merged_size));
    assert(ambient_fel_dual_sample(bl4,sizeof(bl4),4,el2,sizeof(el2),2,hvce,sizeof(hvce),
        true,merged,sizeof(merged),&merged_size));
    assert(merged_size==sizeof(merged_expected)+27);
    assert(!memcmp(merged,bl4,sizeof(bl4)));
    assert(!memcmp(merged+sizeof(bl4)+27,merged_expected+sizeof(bl4),
        sizeof(merged_expected)-sizeof(bl4)));
    assert(!ambient_fel_dual_sample(bl4,sizeof(bl4),4,el2,5,2,NULL,0,
        false,NULL,0,&merged_size)); // no RPU
    for(size_t i=0;i<sizeof(el2);i++)
        assert(!ambient_fel_dual_sample(bl4,sizeof(bl4),4,el2,i,2,NULL,0,
            false,NULL,0,&merged_size));
    assert(!ambient_fel_dual_sample(bl4,sizeof(bl4),4,el2,sizeof(el2),2,NULL,0,
        false,merged,20,&merged_size));
    // Sequential offsets, chunk switch, backward/forward seek and overflow.
    const uint32_t sizes[]={3,7,9,11,15,20};
    struct ambient_fel_offset_cursor cursor={0};
    uint64_t offset; uint32_t bytes;
    assert(ambient_fel_sample_offset(&cursor,0,0,4,100,0,6,0,sizes,&offset,&bytes));
    assert(offset==100&&bytes==3&&cursor.sample==1);
    assert(ambient_fel_sample_offset(&cursor,0,0,4,100,1,6,0,sizes,&offset,&bytes));
    assert(offset==103&&bytes==7);
    assert(ambient_fel_sample_offset(&cursor,0,0,4,100,3,6,0,sizes,&offset,&bytes));
    assert(offset==119&&bytes==11);
    assert(ambient_fel_sample_offset(&cursor,0,0,4,100,1,6,0,sizes,&offset,&bytes));
    assert(offset==103&&bytes==7);
    assert(ambient_fel_sample_offset(&cursor,1,4,2,1000,5,6,0,sizes,&offset,&bytes));
    assert(offset==1015&&bytes==20);
    assert(ambient_fel_sample_offset(&cursor,2,0,6,1000,5,6,8,NULL,&offset,&bytes));
    assert(offset==1040&&bytes==8);
    assert(!ambient_fel_sample_offset(&cursor,3,4,3,100,5,6,0,sizes,&offset,&bytes));
    assert(!ambient_fel_sample_offset(&cursor,3,4,2,UINT64_MAX-2,5,6,0,sizes,&offset,&bytes));
    assert(!ambient_fel_sample_offset(&cursor,3,0,6,UINT64_MAX-3,1,6,8,NULL,&offset,&bytes));
    uint8_t wrong_rap[sizeof(el2)];memcpy(wrong_rap,el2,sizeof(el2));wrong_rap[2]=0x02;
    assert(!ambient_fel_dual_sample(bl4,sizeof(bl4),4,wrong_rap,sizeof(wrong_rap),2,
        NULL,0,false,NULL,0,&merged_size));
    wrong_rap[2]=0x26;wrong_rap[4]=0x10;
    assert(!ambient_fel_dual_sample(bl4,sizeof(bl4),4,wrong_rap,sizeof(wrong_rap),2,
        NULL,0,false,NULL,0,&merged_size));
    // Fragmented MP4 raw timestamp and byte-range contracts, including
    // negative composition offsets used by reordered pictures.
    int64_t bs,es;
    assert(ambient_fel_fragment_start(true,9000,true,4800,false,false,0,0,90000,48000,&bs,&es));
    assert(bs==9000&&es==4800);
    assert(ambient_fel_fragment_start(false,0,false,0,true,true,18000,9600,90000,48000,&bs,&es));
    assert(bs==18000&&es==9600);
    assert(ambient_fel_fragment_start(true,18000,false,0,true,true,18000,9600,90000,48000,&bs,&es));
    assert(ambient_fel_fragment_start(false,0,true,9600,true,true,18000,9600,90000,48000,&bs,&es));
    assert(!ambient_fel_fragment_start(false,0,false,0,false,true,18000,9600,90000,48000,&bs,&es));
    assert(!ambient_fel_fragment_start(false,0,true,9600,true,false,18000,9600,90000,48000,&bs,&es));
    assert(!ambient_fel_fragment_start(true,18001,false,0,true,true,18000,9600,90000,48000,&bs,&es));
    assert(!ambient_fel_fragment_start(false,0,false,0,true,true,18000,9601,90000,48000,&bs,&es));
    assert(!ambient_fel_fragment_start(true,UINT64_MAX,true,0,true,true,0,0,90000,48000,&bs,&es));
    assert(!ambient_fel_clock_break(true,true,18000,9600,18000,9600));
    assert(ambient_fel_clock_break(true,true,18000,9600,27000,14400));
    assert(ambient_fel_clock_break(false,true,18000,9600,18000,9600));
    assert(!ambient_fel_clock_break(true,false,0,0,18000,9600));
    uint64_t run_bytes=UINT32_MAX-1u;
    assert(ambient_fel_run_add(&run_bytes,1)&&run_bytes==UINT32_MAX);
    assert(!ambient_fel_run_add(&run_bytes,1)&&run_bytes==UINT32_MAX);
    assert(!ambient_fel_run_add(NULL,1));
    run_bytes=UINT64_MAX;
    assert(!ambient_fel_run_add(&run_bytes,0));
    uint64_t payload,box_end,run_offset;
    struct ambient_fel_byte_range disjoint[]={{200,300},{100,150},{150,200}};
    assert(ambient_fel_ranges_disjoint(disjoint,3));
    assert(disjoint[0].start==100&&disjoint[2].start==200);
    struct ambient_fel_byte_range overlapping[]={{100,200},{199,250}};
    assert(!ambient_fel_ranges_disjoint(overlapping,2));
    struct ambient_fel_byte_range empty[]={{200,200}};
    assert(!ambient_fel_ranges_disjoint(empty,1));
    struct ambient_fel_byte_range duplicate_ranges[]={{100,200},{100,200}};
    assert(!ambient_fel_ranges_disjoint(duplicate_ranges,2));
    assert(!ambient_fel_ranges_disjoint(disjoint,0));
    const struct ambient_fel_byte_range payloads[]={{108,200},{208,300},{316,400}};
    assert(ambient_fel_payload_contains(payloads,3,108,92));
    assert(ambient_fel_payload_contains(payloads,3,208,92));
    assert(ambient_fel_payload_contains(payloads,3,399,1));
    assert(!ambient_fel_payload_contains(payloads,3,199,2));
    assert(!ambient_fel_payload_contains(payloads,3,200,8));
    assert(!ambient_fel_payload_contains(payloads,3,300,16));
    assert(!ambient_fel_payload_contains(payloads,3,316,UINT64_MAX));
    assert(!ambient_fel_payload_contains(payloads,3,400,1));
    assert(!ambient_fel_payload_contains(payloads,0,108,1));
    uint64_t required=100;
    assert(ambient_fel_required_end(&required,100,150,20)&&required==170);
    assert(ambient_fel_required_end(&required,100,120,5)&&required==170);
    assert(ambient_fel_required_end(&required,100,200,40)&&required==240);
    assert(ambient_fel_required_end(&required,100,0,0)&&required==240);
    assert(!ambient_fel_required_end(&required,100,99,1));
    assert(!ambient_fel_required_end(&required,100,UINT64_MAX,1));
    assert(!ambient_fel_required_end(&required,100,200,UINT64_C(1)<<32));
    assert(required==240);
    uint64_t charged=0;
    assert(ambient_fel_mdat_charge(&charged,1024));
    assert(ambient_fel_mdat_charge(&charged,AMBIENT_FEL_MAX_MDAT-1024));
    assert(charged==AMBIENT_FEL_MAX_MDAT);
    assert(!ambient_fel_mdat_charge(&charged,1));
    assert(!ambient_fel_mdat_charge(&charged,UINT64_MAX));
    assert(charged==AMBIENT_FEL_MAX_MDAT);
    charged=0;
    assert(!ambient_fel_mdat_charge(&charged,0));
    assert(!ambient_fel_mdat_charge(NULL,1));
    uint64_t padding_bytes=0;
    unsigned padding_boxes=0;
    assert(ambient_fel_padding_budget(&padding_bytes,&padding_boxes,8));
    assert(ambient_fel_padding_budget(&padding_bytes,&padding_boxes,AMBIENT_FEL_MAX_PADDING-8));
    assert(padding_boxes==2&&padding_bytes==AMBIENT_FEL_MAX_PADDING);
    assert(!ambient_fel_padding_budget(&padding_bytes,&padding_boxes,8));
    assert(!ambient_fel_padding_budget(&padding_bytes,&padding_boxes,UINT64_MAX));
    padding_bytes=0;padding_boxes=AMBIENT_FEL_MAX_PADDING_BOXES-1;
    assert(ambient_fel_padding_budget(&padding_bytes,&padding_boxes,8));
    assert(!ambient_fel_padding_budget(&padding_bytes,&padding_boxes,8));
    padding_boxes=0;
    assert(!ambient_fel_padding_budget(&padding_bytes,&padding_boxes,7));
    assert(ambient_fel_mdat_pair_budget(1,AMBIENT_FEL_MAX_MDAT-1));
    assert(!ambient_fel_mdat_pair_budget(0,1));
    assert(!ambient_fel_mdat_pair_budget(1,0));
    assert(!ambient_fel_mdat_pair_budget(AMBIENT_FEL_MAX_MDAT,1));
    assert(!ambient_fel_mdat_pair_budget(1,UINT64_MAX));
    assert(!ambient_fel_mdat_pair_budget(UINT64_MAX,1));
    assert(ambient_fel_box_extent(100,32,8,&payload,&box_end)&&payload==108&&box_end==132);
    assert(ambient_fel_box_extent(100,32,16,&payload,&box_end)&&payload==116&&box_end==132);
    assert(!ambient_fel_box_extent(100,0,8,&payload,&box_end));
    assert(!ambient_fel_box_extent(UINT64_MAX-8,16,8,&payload,&box_end));
    assert(ambient_fel_trun_offset(100,20,&run_offset)&&run_offset==120);
    assert(ambient_fel_trun_offset(100,-20,&run_offset)&&run_offset==80);
    assert(ambient_fel_trun_offset(UINT64_C(2147483648),INT32_MIN,&run_offset)&&run_offset==0);
    assert(!ambient_fel_trun_offset(0,-1,&run_offset));
    assert(!ambient_fel_trun_offset(UINT64_MAX,1,&run_offset));
    assert(ambient_fel_run_offset(1000,2000,300,true,40,&run_offset)&&run_offset==1040);
    assert(ambient_fel_run_offset(1000,2000,300,true,-40,&run_offset)&&run_offset==960);
    assert(ambient_fel_run_offset(1000,2000,300,false,40,&run_offset)&&run_offset==2300);
    assert(!ambient_fel_run_offset(1000,UINT64_MAX-4,5,false,0,&run_offset));
    assert(!ambient_fel_run_offset(1,1000,0,true,-2,&run_offset));
    assert(!ambient_fel_run_offset(1,1000,0,false,0,NULL));
    assert(ambient_fel_pts_valid(0,-1));
    assert(ambient_fel_pts_valid(INT64_MAX,0));
    assert(!ambient_fel_pts_valid(INT64_MAX,1));
    assert(!ambient_fel_pts_valid(-1,0));
    assert(ambient_fel_fragment_timing(9000,-3000,3000,9000,6000,3000));
    assert(ambient_fel_fragment_timing(9000,0,3000,9000,9000,3000));
    assert(!ambient_fel_fragment_timing(9001,-3001,3000,9000,6000,3000));
    assert(!ambient_fel_fragment_timing(9000,-2999,3000,9000,6000,3000));
    assert(!ambient_fel_fragment_timing(9000,-3000,3001,9000,6000,3000));
    assert(!ambient_fel_fragment_timing(INT64_MAX,1,1,INT64_MAX,0,1));
    assert(!ambient_fel_fragment_timing(0,0,0,0,0,0));
    assert(ambient_fel_fragment_range(1008,2000,1100,900));
    assert(!ambient_fel_fragment_range(1008,2000,1007,100));
    assert(!ambient_fel_fragment_range(1008,2000,1100,901));
    assert(!ambient_fel_fragment_range(2000,1008,1100,1));
    assert(!ambient_fel_fragment_range(0,UINT64_MAX,UINT64_MAX-1,2));
    // A nonseekable fragment may store the EL before OR after the BL.
    // Immutable cached payload supports either order and all other tracks.
    const uint8_t mdat[]={10,11,12,13,14,15,16,17};
    const uint8_t *slice=NULL;
    assert(ambient_fel_mdat_slice(mdat,sizeof(mdat),100,104,4,&slice));
    assert(slice[0]==14&&slice[3]==17);
    assert(ambient_fel_mdat_slice(mdat,sizeof(mdat),100,100,4,&slice));
    assert(slice[0]==10&&slice[3]==13);
    assert(!ambient_fel_mdat_slice(mdat,sizeof(mdat),100,99,1,&slice));
    assert(!ambient_fel_mdat_slice(mdat,sizeof(mdat),100,108,1,&slice));
    assert(!ambient_fel_mdat_slice(mdat,sizeof(mdat),100,107,2,&slice));
    assert(!ambient_fel_mdat_slice(mdat,sizeof(mdat),UINT64_MAX-2,UINT64_MAX-1,1,&slice));
    assert(!ambient_fel_mdat_slice(mdat,AMBIENT_FEL_MAX_MDAT+1u,100,100,1,&slice));
    assert(!ambient_fel_mdat_slice(mdat,sizeof(mdat),100,100,0,&slice));
    // Identical AU with each legal explicit prefix width. Payloads
    // retain their order and original vendor framing after EL stripping.
    for(unsigned width=1;width<=4;width*=2){
        uint8_t framed[32]={0},annex[32]={0},original[32]={0};
        size_t pos=0,converted=0;
        const uint8_t base_nal[]={0x26,1,0x80};
        const uint8_t el_nal[]={0x7e,1,0x26,1,0x80};
        const uint8_t expected[]={0,0,0,1,0x26,1,0x80,0,0,0,1,0x7e,1,0x26,1,0x80};
        framed[pos+width-1]=sizeof(base_nal);pos+=width;
        memcpy(framed+pos,base_nal,sizeof(base_nal));pos+=sizeof(base_nal);
        size_t base_size=pos;
        framed[pos+width-1]=sizeof(el_nal);pos+=width;
        memcpy(framed+pos,el_nal,sizeof(el_nal));pos+=sizeof(el_nal);
        memcpy(original,framed,pos);
        assert(ambient_fel_to_annexb(framed,pos,width,NULL,0,&converted)&&converted==sizeof(expected));
        assert(ambient_fel_to_annexb(framed,pos,width,annex,sizeof(annex),&converted));
        assert(!memcmp(annex,expected,sizeof(expected)));
        assert(!ambient_fel_to_annexb(framed,pos,width,annex,converted-1,&converted));
        assert(!ambient_fel_to_annexb(framed,pos-1,width,NULL,0,&converted));
        size_t broken=pos-1;
        assert(!ambient_fel_strip_el_framed(framed,&broken,width));
        assert(broken==pos-1&&!memcmp(original,framed,pos));
        assert(ambient_fel_strip_el_framed(framed,&pos,width));
        assert(pos==base_size&&!memcmp(original,framed,pos));
    }
    // Independent 90 kHz / 48 kHz media clocks: no rounding or overflow.
    int64_t mapped;
    assert(ambient_fel_rescale_exact(9000,90000,48000,&mapped)&&mapped==4800);
    assert(ambient_fel_rescale_exact(-3000,90000,48000,&mapped)&&mapped==-1600);
    assert(ambient_fel_rescale_exact(4800,48000,90000,&mapped)&&mapped==9000);
    assert(!ambient_fel_rescale_exact(1,90000,48000,&mapped));
    assert(!ambient_fel_rescale_exact(1,0,48000,&mapped));
    assert(!ambient_fel_rescale_exact(INT64_MAX,1,2,&mapped));
    assert(!ambient_fel_rescale_exact(INT64_MIN,1,2,&mapped));
    assert(ambient_fel_rescale_exact(INT64_MIN,1,1,&mapped)&&mapped==INT64_MIN);
    assert(ambient_fel_rescale_exact(INT64_MAX,UINT32_MAX,UINT32_MAX,&mapped)&&mapped==INT64_MAX);
    size_t converted_dummy;
    const uint8_t embedded_start[]={5,0x26,1,0,0,1};
    assert(!ambient_fel_to_annexb(embedded_start,sizeof(embedded_start),1,NULL,0,&converted_dummy));
    // Decoder allocation padding is not a change of picture origin.
    assert(ambient_hdrplus_origin_aligned(3840,2176,3840,2160,0,0,0,0));
    assert(!ambient_hdrplus_origin_aligned(3840,2176,3840,2160,0,0,0,8));
    assert(!ambient_hdrplus_origin_aligned(3840,2176,3840,2160,0,8,0,8));
    assert(!ambient_hdrplus_origin_aligned(3840,2176,3840,2160,0,0,-1,0));
    assert(!ambient_hdrplus_origin_aligned(3840,2176,3842,2160,0,0,0,0));
    assert(ambient_fel_visible_geometry(3840,2176,3840,2160,0,0));
    assert(ambient_fel_visible_geometry(1920,1088,1920,1080,0,0));
    assert(!ambient_fel_visible_geometry(3840,2176,3840,2160,0,8));
    assert(!ambient_fel_visible_geometry(1920,1088,1922,1080,0,0));
    assert(!ambient_fel_visible_geometry(1920,1088,1920,0,0,0));
    assert(ambient_fel_layer_ratio(2160,1080));
    assert(ambient_fel_layer_ratio(1080,1080));
    assert(!ambient_fel_layer_ratio(2176,1080));
    assert(!ambient_fel_layer_ratio(2161,1080));
    assert(!ambient_fel_layer_ratio(0,0));
    assert(!ambient_fel_layer_ratio(UINT32_MAX-1,UINT32_MAX));
    assert(ambient_fel_crop_axis(3840,1920,8,4));
    assert(ambient_fel_crop_axis(1080,1080,2,2));
    assert(!ambient_fel_crop_axis(3840,1920,4,4));
    assert(!ambient_fel_crop_axis(3840,1920,2,1));
    assert(!ambient_fel_crop_axis(3840,1920,1,0));
    assert(!ambient_fel_crop_axis(2160,1088,0,0));
    assert(ambient_fel_format_geometry(1920,1080,1920,1080,2,4));
    assert(!ambient_fel_format_geometry(1920,1080,1920,1080,1,4));
    struct ambient_fel_axis_map axis;
    assert(ambient_fel_axis_mapping(60,64,2,0,64,64,&axis));
    assert(axis.ratio==1.f&&axis.offset==2.f);
    assert(ambient_fel_axis_mapping(60,32,2,0,64,32,&axis));
    assert(axis.ratio==0.5f&&axis.offset==1.f); // half-chroma phase
    assert(ambient_fel_axis_mapping(4,4,0,0,8,4,&axis));
    assert(axis.ratio==0.5f&&axis.offset==0.f); // coded wins over visible
    assert(ambient_fel_axis_mapping(4,4,0,0,0,4,&axis));
    assert(axis.ratio==1.f&&axis.offset==0.f); // unconfirmed coded extent
    assert(!ambient_fel_axis_mapping(4,4,6,6,8,4,&axis));
    assert(!ambient_fel_axis_mapping(60,32,2,0,0,32,&axis));
    assert(!ambient_fel_axis_mapping(64,32,2,0,64,32,&axis));
    assert(!ambient_fel_axis_mapping(60,30,2,2,64,32,&axis));
    assert(!ambient_fel_axis_mapping(60,32,1,0,64,32,&axis));
    assert(!ambient_fel_axis_mapping(UINT32_MAX-1,UINT32_MAX,0,0,UINT32_MAX,UINT32_MAX,&axis));
    assert(!ambient_fel_axis_bounds(4,4,(struct ambient_fel_axis_map){0.5f,3.f}));
    assert(!ambient_fel_axis_bounds(4,4,(struct ambient_fel_axis_map){0.5f,0.5f}));
    struct ambient_rpu_pts_queue q={0};
    int a=1,b=2,c=3;
    assert(ambient_rpu_pts_insert(&q,30,&a));
    assert(ambient_rpu_pts_insert(&q,10,&b));
    assert(ambient_rpu_pts_insert(&q,20,&c));
    assert(!ambient_rpu_pts_insert(&q,20,&a));
    assert(!ambient_rpu_pts_take(&q,15));
    assert(ambient_rpu_pts_take(&q,10)==&b);
    assert(ambient_rpu_pts_take(&q,30)==&a);
    assert(ambient_rpu_pts_take(&q,20)==&c);
    assert(!ambient_rpu_pts_take(&q,20));
    for(unsigned i=1;i<=AMBIENT_RPU_PTS_CAPACITY;++i) {
        void *m=malloc(1); assert(m); assert(ambient_rpu_pts_insert(&q,i,m));
    }
    assert(!ambient_rpu_pts_insert(&q,100,&a));
    ambient_rpu_pts_clear(&q,release);
    assert(freed==AMBIENT_RPU_PTS_CAPACITY);
    assert(!ambient_rpu_pts_take(&q,1));
}
