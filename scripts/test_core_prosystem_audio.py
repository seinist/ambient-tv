"""Differential checks of the existing ProSystem POKEY and stereo NEON loops."""
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

MODEL = r"""
typedef struct { uint8_t v[16]; } uint8x16_t;
typedef struct { uint8_t v[8]; } uint8x8_t;
typedef struct { uint16_t v[8]; } uint16x8_t;
typedef struct { int16_t v[8]; } int16x8_t;
typedef struct { int16x8_t val[2]; } int16x8x2_t;
static uint8x16_t vld1q_u8(const uint8_t *p) {
    uint8x16_t r; for(int i=0;i<16;i++)r.v[i]=p[i];return r;
}
static uint8x16_t vhaddq_u8(uint8x16_t a,uint8x16_t b) {
    uint8x16_t r;for(int i=0;i<16;i++)r.v[i]=(uint8_t)(((unsigned)a.v[i]+b.v[i])>>1);return r;
}
static void vst1q_u8(uint8_t *p,uint8x16_t a) {
    for(int i=0;i<16;i++)p[i]=a.v[i];
}
static uint8x8_t vld1_u8(const uint8_t *p) {
    uint8x8_t r;for(int i=0;i<8;i++)r.v[i]=p[i];return r;
}
static uint16x8_t vshll_n_u8(uint8x8_t a,int n) {
    uint16x8_t r;for(int i=0;i<8;i++)r.v[i]=(uint16_t)((unsigned)a.v[i]<<n);return r;
}
static int16x8_t vreinterpretq_s16_u16(uint16x8_t a) {
    int16x8_t r;for(int i=0;i<8;i++)r.v[i]=(int16_t)a.v[i];return r;
}
static void vst2q_s16(int16_t *p,int16x8x2_t a) {
    for(int i=0;i<8;i++){p[2*i]=a.val[0].v[i];p[2*i+1]=a.val[1].v[i];}
}
"""
HARNESS = r"""
#include <assert.h>
#include <string.h>
enum { N=624 };
static void run(const uint8_t *a,const uint8_t *b,size_t n) {
    uint8_t x[N+2],y[N+2];
    int16_t s[2*N+2],t[2*N+2];
    memset(x,0xa5,sizeof x);memset(y,0xa5,sizeof y);
    memset(s,0x55,sizeof s);memset(t,0x55,sizeof t);
    baseline_mix(a,b,x+1,n);candidate_mix(a,b,y+1,n);
    assert(!memcmp(x,y,sizeof x));
    baseline_stereo(x+1,s+1,n);candidate_stereo(y+1,t+1,n);
    assert(!memcmp(s,t,sizeof s));
    /* Check every source byte directly as well, not only averaged values. */
    memset(s,0x55,sizeof s);memset(t,0x55,sizeof t);
    baseline_stereo(a,s+1,n);candidate_stereo(a,t+1,n);
    assert(!memcmp(s,t,sizeof s));
}
int main(void) {
    uint8_t a[N+16],b[N+16],saved_a[N+16],saved_b[N+16];
    for(unsigned i=0;i<256;i++){
        for(unsigned j=0;j<sizeof a;j++){a[j]=(uint8_t)i;b[j]=(uint8_t)j;}
        run(a,b,256);
    }
    for(unsigned j=0;j<sizeof a;j++){a[j]=(uint8_t)(j*31u);b[j]=(uint8_t)(j*97u+13);}
    memcpy(saved_a,a,sizeof a);memcpy(saved_b,b,sizeof b);
    for(size_t n=0;n<=N;n++)for(size_t off=0;off<16;off++)
        run(a+off,b+15-off,n);
    assert(!memcmp(a,saved_a,sizeof a)&&!memcmp(b,saved_b,sizeof b));
}
"""


def functions(prefix, mix, stereo):
    return (
        "void "+prefix+"_mix(const uint8_t *tia_samples_buf,const uint8_t *pokey_samples_buf,"
        "uint8_t *pokey_mix_buf,size_t tia_size){size_t j;\n"+mix+"\n}\n"
        "void "+prefix+"_stereo(const uint8_t *tia_samples_buf,int16_t *audio_out_buf,"
        "size_t tia_size){size_t i;\n"+stereo+"\n}\n")


class ProsystemAudioTest(unittest.TestCase):
    def test_pokey_and_stereo(self):
        patches=PATCHES["prosystem"]
        _,old_mix,new_mix=next(p for p in patches if "for(j = 0; j < tia_size;" in p[1])
        _,old_stereo,new_stereo=next(p for p in patches if "for(i = 0; i < tia_size;" in p[1])
        include=patches[0][2]
        guard="#if defined(__ARM_NEON) || defined(__aarch64__)"
        real_arm=platform.machine().lower() in {"aarch64","arm64"}
        cc=shutil.which("cc")
        self.assertIsNotNone(cc)
        for vector in (False,True):
            with self.subTest(vector=vector,real_arm=real_arm), tempfile.TemporaryDirectory() as temp:
                preamble="#include <stdint.h>\n#include <stddef.h>\n"
                candidate=functions("candidate",new_mix,new_stereo)
                if not vector:
                    candidate=candidate.replace(guard,"#if 0")
                elif real_arm:
                    preamble+=include+"\n"
                else:
                    preamble+=MODEL
                    candidate=candidate.replace(guard,"#if 1")
                path=Path(temp)/"audio.c"
                path.write_text(preamble+functions("baseline",old_mix,old_stereo)+candidate+HARNESS)
                binary=path.with_suffix("")
                subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                                "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                                str(path),"-o",str(binary)],check=True)
                subprocess.run([str(binary)],check=True)


if __name__=="__main__":
    unittest.main()
