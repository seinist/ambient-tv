"""Executable differential tests of the new source hotpaths, not device benchmarks.

Compile the exact replacement snippets from the production patch table rather
than maintaining a second implementation of the optimized functions.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES


def snippet(core, anchor, index=2):
    matches = [change[index] for change in PATCHES[core] if anchor in change[1]]
    if len(matches) != 1:
        raise AssertionError(f"{core}: expected one anchor {anchor!r}")
    return matches[0]


class CoreExpansionEvidence(unittest.TestCase):
    def run_c(self, source):
        cc = shutil.which("cc")
        self.assertIsNotNone(cc, "host C compiler required")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "evidence.c"
            path.write_text("#include <assert.h>\n#include <stdint.h>\n#include <string.h>\n" + source)
            binary = path.with_suffix("")
            subprocess.run([cc, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)

    def test_prboom_mouse_snapshot(self):
        old = snippet("prboom", "event_mouse.data1 = 1", 1)
        new = snippet("prboom", "event_mouse.data1 = 1")
        self.run_c(r"""
enum { RETRO_DEVICE_MOUSE=2, RETRO_DEVICE_ID_MOUSE_LEFT=1, RETRO_DEVICE_ID_MOUSE_RIGHT=2 };
static int buttons, calls;
static int input_state_cb(int port, int device, int index, int id) {
    assert(port==0 && device==RETRO_DEVICE_MOUSE && index==0);
    ++calls;
    return (buttons & id)!=0;
}
static int baseline(void) { struct {int data1;} event_mouse={0};
""" + old + r"""
    return event_mouse.data1;
}
static int optimized(void) { struct {int data1;} event_mouse={0};
""" + new + r"""
    return event_mouse.data1;
}
int main(void) {
    for(buttons=0; buttons<4; ++buttons) {
        calls=0;
        int expected=baseline();
        assert(expected==buttons);
        calls=0;
        assert(optimized()==expected && calls==2);
    }
}
""")

    def test_tyrquake_palette_tails(self):
        old = snippet("tyrquake", "out[x] = pal[in[x]]", 1)
        new = snippet("tyrquake", "out[x] = pal[in[x]]")
        signature = "(const uint8_t *in,const uint16_t *pal,uint16_t *out,int width) {int x;\n"
        self.run_c("static void baseline"+signature+old+"\n}\n"+
                   "static void optimized"+signature+new+r"""
}
int main(void) {
    uint8_t in[257]; uint16_t pal[256], a[259], b[259];
    for(int i=0;i<256;++i) pal[i]=(uint16_t)(i*257u ^ 0xf81fu);
    for(int i=0;i<257;++i) in[i]=(uint8_t)(i*73u);
    for(int width=0;width<=257;++width) {
        memset(a,0x5a,sizeof(a)); memset(b,0x5a,sizeof(b));
        baseline(in,pal,a+1,width); optimized(in,pal,b+1,width);
        assert(memcmp(a,b,sizeof(a))==0);
    }
}
""")

    def test_vitaquake2_float_ring_wrap(self):
        old = snippet("vitaquake2", "*(out_f++) = audio_buffer_f[idx]", 1)
        new = snippet("vitaquake2", "*(out_f++) = audio_buffer_f[idx]")
        self.run_c(r"""
enum { CAP=32, LIMIT=96 };
static float audio_buffer_f[CAP*2], audio_out_buffer_f[LIMIT*2];
static void baseline(unsigned prev,unsigned frame_samps) {
    const unsigned ringmask=CAP-1;
    unsigned i; float *out_f=audio_out_buffer_f;
""" + old + r"""
}
static void optimized(unsigned prev,unsigned frame_samps) {
    const unsigned ringmask=CAP-1;
""" + new + r"""
}
int main(void) {
    float expected[LIMIT*2];
    for(unsigned i=0;i<CAP*2;++i) audio_buffer_f[i]=(float)i/64.0f-0.5f;
    for(unsigned prev=0;prev<CAP*2;++prev)
        for(unsigned n=0;n<=LIMIT;++n) {
            memset(audio_out_buffer_f,0,sizeof(audio_out_buffer_f));
            baseline(prev,n); memcpy(expected,audio_out_buffer_f,sizeof(expected));
            memset(audio_out_buffer_f,0,sizeof(audio_out_buffer_f));
            optimized(prev,n);
            assert(memcmp(expected,audio_out_buffer_f,sizeof(expected))==0);
        }
}
""")

    def test_pokemini_upmix(self):
        old = snippet("pokemini", "static void AudioUpmix", 1).replace("AudioUpmix(", "Baseline(")
        new = snippet("pokemini", "static void AudioUpmix")
        self.run_c(old+"\n"+new+r"""
int main(void) {
    int16_t input[257], a[516], b[516];
    for(int i=0;i<257;++i) input[i]=(int16_t)(i*251-32768);
    for(int n=0;n<=257;++n) {
        memset(a,0x5a,sizeof(a)); memset(b,0x5a,sizeof(b));
        if(n) Baseline(input,a+1,n);
        AudioUpmix(input,b+1,n);
        assert(memcmp(a,b,sizeof(a))==0);
    }
}
""")

    def test_freeintv_audio_accumulation(self):
        old = snippet("freeintv", "c += PSGBuffer[j++]", 1)
        new = snippet("freeintv", "c += PSGBuffer[j++]")
        signature = "(const int16_t *PSGBuffer,int j,int k,int *end) {int c;\n"
        self.run_c("static int baseline"+signature+old+"\n*end=j;return c;}\n"+
                   "static int optimized"+signature+new+r"""
*end=j;return c;}
int main(void) {
    int16_t samples[257];
    for(int i=0;i<257;++i) samples[i]=(int16_t)(i*251-32768);
    for(int start=0;start<=257;++start)
        for(int end=start;end<=257;++end) {
            int a,b;
            int expected=baseline(samples,start,end,&a);
            assert(optimized(samples,start,end,&b)==expected);
            assert(a==end && b==end);
        }
}
""")

    def test_virtualjaguar_mapped_axis_callbacks(self):
        new = snippet("virtualjaguar", "// for buttons remapped to analogs")
        self.run_c(r"""
enum { BUTTON_NONE=0, RETRO_DEVICE_ANALOG=5, RETRO_DEVICE_INDEX_ANALOG_LEFT=0,
       RETRO_DEVICE_INDEX_ANALOG_RIGHT=1, RETRO_DEVICE_ID_ANALOG_X=0,
       RETRO_DEVICE_ID_ANALOG_Y=1, RETRO_DEVICE_ID_JOYPAD_LU=0,
       RETRO_DEVICE_ID_JOYPAD_LD, RETRO_DEVICE_ID_JOYPAD_LL,
       RETRO_DEVICE_ID_JOYPAD_LR, RETRO_DEVICE_ID_JOYPAD_RU,
       RETRO_DEVICE_ID_JOYPAD_RD, RETRO_DEVICE_ID_JOYPAD_RL,
       RETRO_DEVICE_ID_JOYPAD_RR };
static int jag_retropad[2][8], analog_val[2][4], axis_calls[2][4];
static int input_state_cb(int player,int device,int index,int id) {
    assert(player>=0 && player<2 && device==RETRO_DEVICE_ANALOG);
    assert(index>=0 && index<2 && id>=0 && id<2);
    int axis=2*index+(id==RETRO_DEVICE_ID_ANALOG_Y?0:1);
    ++axis_calls[player][axis];
    return 1000*(player+1)+axis;
}
static void optimized(int player) {
""" + new + r"""
}
int main(void) {
    for(unsigned mapping=0;mapping<256;++mapping) {
        memset(axis_calls,0,sizeof(axis_calls));
        for(int p=0;p<2;++p) {
            unsigned bits=p?mapping^255u:mapping;
            for(int i=0;i<8;++i) jag_retropad[p][i]=(bits>>i)&1u;
            optimized(p);
            for(int axis=0;axis<4;++axis) {
                int mapped=(bits>>(2*axis)&3u)!=0;
                assert(axis_calls[p][axis]==mapped);
                assert(analog_val[p][axis]==(mapped?1000*(p+1)+axis:0));
            }
        }
    }
}
""")

    def test_opera_digital_snapshot_and_fallback(self):
        new = snippet("opera", "poll_joypad(const int port_")
        self.run_c(r"""
#include <stdbool.h>
enum { LR_INPUT_MAX_DEVICES=4, RETRO_DEVICE_JOYPAD=1, RETRO_DEVICE_ID_JOYPAD_MASK=256 };
static uint16_t masks[LR_INPUT_MAX_DEVICES];
static unsigned mask_calls, scalar_calls;
static int16_t retro_input_state_cb(int port,int device,int index,int id) {
    assert(device==RETRO_DEVICE_JOYPAD && index==0);
    if(id==RETRO_DEVICE_ID_JOYPAD_MASK) {
        ++mask_calls;
        assert(port>=0 && port<LR_INPUT_MAX_DEVICES);
        return (int16_t)masks[port];
    }
    ++scalar_calls;
    if(port<0 || port>=LR_INPUT_MAX_DEVICES || id<0 || id>=16) return 0;
    return (masks[port]>>id)&1u;
}
""" + new + r"""
int main(void) {
    for(unsigned frame=0;frame<32;++frame) {
        ambient_input_masks=true;
        memset(ambient_pad_valid,0,sizeof(ambient_pad_valid));
        mask_calls=scalar_calls=0;
        for(int p=0;p<LR_INPUT_MAX_DEVICES;++p) masks[p]=(uint16_t)(0x8001u ^ (frame*173u+p*31u));
        for(int repeat=0;repeat<3;++repeat)
            for(int p=0;p<LR_INPUT_MAX_DEVICES;++p)
                for(int bit=0;bit<16;++bit) assert(poll_joypad(p,bit)==((masks[p]>>bit)&1u));
        assert(mask_calls==LR_INPUT_MAX_DEVICES && scalar_calls==0);
        assert(poll_joypad(-1,0)==0 && poll_joypad(0,16)==0);
        assert(scalar_calls==2);
        ambient_input_masks=false;
        for(int p=0;p<LR_INPUT_MAX_DEVICES;++p)
            for(int bit=0;bit<16;++bit) assert(poll_joypad(p,bit)==((masks[p]>>bit)&1u));
        assert(mask_calls==LR_INPUT_MAX_DEVICES && scalar_calls==2+16*LR_INPUT_MAX_DEVICES);
    }
}
""")


if __name__ == "__main__":
    unittest.main()
