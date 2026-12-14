#!/usr/bin/env python3
"""Exhaustive shared MPV/VLC source-cache permutation regression."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_placebo_quality.h"

MAIN = r'''
static unsigned verify(const uint64_t cached[4],const uint64_t wanted[4],unsigned count){
    unsigned swaps[4],slots[4]={0,1,2,3},seen=0,hits=0,maximum=0;
    svp_placebo_source_swaps(cached,wanted,count,swaps);
    for(unsigned i=0;i<4;i++){
        unsigned j=swaps[i];assert(j>=i&&j<4);
        if(i>=count)assert(j==i);
        unsigned t=slots[i];slots[i]=slots[j];slots[j]=t;
    }
    for(unsigned i=0;i<4;i++){
        assert(!(seen&(1u<<slots[i])));seen|=1u<<slots[i];
        if(i<count&&wanted[i]&&cached[slots[i]]==wanted[i])hits++;
    }
    assert(seen==15);
    for(unsigned id=1;id<=5;id++){
        unsigned have=0,need=0;
        for(unsigned i=0;i<4;i++)have+=cached[i]==id;
        for(unsigned i=0;i<count;i++)need+=wanted[i]==id;
        maximum+=have<need?have:need;
    }
    assert(hits==maximum);
    for(unsigned i=0;i<count;i++)if(wanted[i]&&wanted[i]==cached[i])assert(slots[i]==i);
    return hits;
}
int main(void){
    unsigned long cases=0;
    for(unsigned a=0;a<625;a++)for(unsigned b=0;b<1296;b++){
        uint64_t cached[4],wanted[4];unsigned x=a,y=b;
        for(unsigned i=0;i<4;i++){cached[i]=x%5;x/=5;wanted[i]=y%6;y/=6;}
        verify(cached,wanted,2);verify(cached,wanted,4);cases+=2;
    }
    const uint64_t c[]={1,2,3,4},w[]={5,1,2,3};assert(verify(c,w,4)==3);
    const uint64_t same[]={1,2,3,4};unsigned swaps[4];svp_placebo_source_swaps(c,same,4,swaps);
    for(unsigned i=0;i<4;i++)assert(swaps[i]==i);
    printf("%lu exhaustive cases; three retained frames in shifted-miss case\n",cases);
}
'''

class PlaceboSourceSlotsTest(unittest.TestCase):
    def test_permutation(self):
        src = SOURCE.read_text()
        start = src.index("static inline void svp_placebo_source_swaps(")
        helper = src[start:src.index("\n}", start)+2]
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text("#include <assert.h>\n#include <stdint.h>\n#include <stdio.h>\n" + helper + "\n" + MAIN)
            subprocess.run(["cc", "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined",
                            str(p / "test.c"), "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=15)

if __name__ == "__main__":
    unittest.main()
