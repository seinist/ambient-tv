#!/usr/bin/env python3
"""Verify logical VLC source slots against the previous whole-owner rotation."""
import pathlib
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
struct ambient_svp_hdr_source {uint64_t id; uintptr_t texture; unsigned char metadata[1536];};
struct ambient_svp_hdr_display {
    struct ambient_svp_hdr_source sources[4];
    unsigned source_order[4];
    bool source_order_valid;
};
'''
MAIN = r'''
static uint32_t random_state=0x13d58bc7u;
static unsigned random_value(void){
    random_state^=random_state<<13;random_state^=random_state>>17;random_state^=random_state<<5;
    return random_state;
}
static void baseline_rotate(struct ambient_svp_hdr_source src[4],const uint64_t ids[4],unsigned count){
    uint64_t cached[4];unsigned swaps[4];
    for(unsigned i=0;i<4;i++)cached[i]=src[i].texture?src[i].id:0;
    svp_placebo_source_swaps(cached,ids,count,swaps);
    for(unsigned i=0;i<count;i++){
        unsigned j=swaps[i];if(i==j)continue;
        struct ambient_svp_hdr_source tmp=src[i];src[i]=src[j];src[j]=tmp;
    }
}
static void compare(const struct ambient_svp_hdr_source *a,const struct ambient_svp_hdr_source *b){
    assert(a->id==b->id&&a->texture==b->texture);
    assert(!memcmp(a->metadata,b->metadata,sizeof(a->metadata)));
}
int main(void){
    unsigned rotations=0,reloads=0;
    for(unsigned seq=0;seq<2048;seq++){
        struct ambient_svp_hdr_display s={0};
        struct ambient_svp_hdr_source baseline[4]={0};
        for(unsigned tick=0;tick<64;tick++){
            uint64_t ids[4];unsigned count=random_value()&1?2:4;
            for(unsigned i=0;i<4;i++)ids[i]=random_value()%9;
            struct ambient_svp_hdr_source physical_before[4];memcpy(physical_before,s.sources,sizeof(physical_before));
            baseline_rotate(baseline,ids,count);
            ambient_svp_hdr_rotate_sources(&s,ids,count);
            unsigned used=0;
            for(unsigned i=0;i<4;i++){
                compare(&physical_before[i],&s.sources[i]);
                struct ambient_svp_hdr_source *src=ambient_svp_hdr_source_at(&s,i);
                unsigned slot=(unsigned)(src-s.sources);assert(slot<4&&!(used&(1u<<slot)));used|=1u<<slot;
                compare(&baseline[i],src);
            }
            for(unsigned i=0;i<count;i++){
                struct ambient_svp_hdr_source *src=ambient_svp_hdr_source_at(&s,i);
                if(src->id!=ids[i]||!src->texture){
                    src->id=ids[i];src->texture=++reloads;
                    memset(src->metadata,(unsigned char)reloads,sizeof(src->metadata));baseline[i]=*src;
                }
            }
            assert(used==15);rotations++;
            if((random_value()%13)==0){
                unsigned slot=random_value()%4;
                ambient_svp_hdr_source_at(&s,slot)->texture=baseline[slot].texture=0;
            }
        }
        // Physical teardown sees each owner exactly once even after rotation.
        for(unsigned i=0;i<4;i++)for(unsigned j=0;j<i;j++)
            assert(!s.sources[i].texture||s.sources[i].texture!=s.sources[j].texture);
        memset(&s,0,sizeof(s));
        for(unsigned i=0;i<4;i++)assert(ambient_svp_hdr_source_at(&s,i)==&s.sources[i]);
    }
    assert(rotations==131072);printf("%u rotations, %u simulated source reloads; identical metadata and owners\n",rotations,reloads);
}
'''


def function(src, name):
    start = src.index(name)
    return src[start:src.index("\n}", start)+2]


class VlcHdrSourceOrderTest(unittest.TestCase):
    def test_logical_slots(self):
        common = (ROOT / "native/ambientsvp/adapters/svp_placebo_quality.h").read_text()
        vlc = (ROOT / "native/ambientsvp/adapters/svp_vlc_hdr_display.h").read_text()
        helpers = "\n".join((
            function(common, "static inline void svp_placebo_source_swaps("),
            function(vlc, "static inline struct ambient_svp_hdr_source *ambient_svp_hdr_source_at("),
            function(vlc, "static inline void ambient_svp_hdr_rotate_sources("),
        ))
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(STUB+helpers+"\n"+MAIN)
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined",
                            str(p / "test.c"), "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=15)


if __name__ == "__main__":
    unittest.main()
