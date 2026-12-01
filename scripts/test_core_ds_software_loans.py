"""Run the actual DS composition targets against padded loans and fallback buffers."""
import inspect
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_vulkan_frame_contract import MELONDS_OUTPUT_FRAME, prepare_noods_software_frame

PREAMBLE = r"""
#include <cassert>
#include <cstdint>
#include <cstring>
#include <limits>
#include <climits>
#include <vector>
#ifdef MODEL_32
#undef PTRDIFF_MAX
#define PTRDIFF_MAX INT32_MAX
#endif
using std::size_t;
using std::memset;
namespace glm {
struct uvec2 {
    unsigned x, y;
    uvec2(unsigned a, unsigned b):x(a),y(b) {}
};
}
enum { RETRO_PIXEL_FORMAT_XRGB8888=1, RETRO_PIXEL_FORMAT_RGB565=2,
       RETRO_MEMORY_ACCESS_READ=1, RETRO_MEMORY_ACCESS_WRITE=2,
       RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER=40 };
struct retro_framebuffer {
    void *data;
    unsigned width, height;
    size_t pitch;
    unsigned format, access_flags;
};
static constexpr unsigned NDS_SCREEN_WIDTH=4, NDS_SCREEN_HEIGHT=3;
static constexpr uint32_t sentinel=0xdeadbeef;
static constexpr unsigned rw=RETRO_MEMORY_ACCESS_READ|RETRO_MEMORY_ACCESS_WRITE;
static uint32_t loan[128];
static retro_framebuffer offered;
static bool provide=true;
static bool negotiate(unsigned cmd, void *p) {
    assert(cmd==RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER);
    assert(static_cast<retro_framebuffer*>(p)->access_flags==rw);
    if (!provide) return false;
    *static_cast<retro_framebuffer*>(p)=offered;
    return true;
}
namespace retro { bool environment(unsigned cmd, void *p) {return negotiate(cmd,p);} }
static bool (*envCallback)(unsigned,void*)=negotiate;
class PixelBuffer {
    glm::uvec2 size;
    size_t pitch;
public:
    std::vector<uint32_t> words;
    PixelBuffer(unsigned w,unsigned h,unsigned stride):size(w,h),pitch(stride*4),
        words(size_t(h)*stride,sentinel) {}
    uint32_t* operator[](unsigned y) {return words.data()+size_t(y)*pitch/4;}
    glm::uvec2 Size() const {return size;}
    size_t Stride() const {return pitch;}
};
namespace MelonDsDs { class SoftwareRenderState { public: class OutputFrame; }; }
static std::vector<uint32_t> videoBuffer(128,sentinel);
static uint32_t *published;
static size_t publishedPitch;
"""

SCENARIOS = r"""
using OutputFrame=MelonDsDs::SoftwareRenderState::OutputFrame;
static void setup(unsigned w,unsigned h,size_t pitch) {
    for(auto &v:loan) v=sentinel;
    for(auto &v:videoBuffer) v=sentinel;
    offered={loan,w,h,pitch,RETRO_PIXEL_FORMAT_XRGB8888,rw};
    provide=true;
}
static void corrupt(unsigned mode) {
    switch(mode) {
        case 1: offered.width--; break;
        case 2: offered.height--; break;
        case 3: offered.access_flags=RETRO_MEMORY_ACCESS_WRITE; break;
        case 4: offered.data=reinterpret_cast<unsigned char*>(loan)+1; break;
        case 5: offered.pitch=12; break;
        case 6: offered.pitch=17; break;
        case 7: offered.format=RETRO_PIXEL_FORMAT_RGB565; break;
        case 8: offered.data=nullptr; break;
        case 9: provide=false; break;
    }
}
int main() {
    for(unsigned mode=0;mode<10;++mode) {
        setup(4,3,24); corrupt(mode);
        PixelBuffer fallback(4,3,5);
        OutputFrame f(fallback);
        assert(f.Stride()==(mode?20:24));
        assert(f[0]==(mode?fallback[0]:loan));
        f.Clear();
        for(unsigned y=0;y<3;++y) {
            for(unsigned x=0;x<4;++x) assert(f[y][x]==0);
            assert(f[y][4]==sentinel);
            if(!mode) assert(f[y][5]==sentinel);
        }
        if(mode) for(auto v:loan) assert(v==sentinel);
        else for(auto v:fallback.words) assert(v==sentinel);

        setup(4,3,24); corrupt(mode);
        run_noods(4,3);
        assert(published==(mode?videoBuffer.data():loan));
        assert(publishedPitch==(mode?16:24));
        for(unsigned y=0;y<3;++y) {
            for(unsigned x=0;x<4;++x) assert(loan[y*6+x]==(mode?sentinel:0));
            assert(loan[y*6+4]==sentinel && loan[y*6+5]==sentinel);
        }
        for(auto v:videoBuffer) assert(v==sentinel);
    }
    uint32_t src[12];
    for(unsigned i=0;i<12;++i) src[i]=i+1;
    // Packed direct copy, including destination row offset.
    setup(4,5,16);
    PixelBuffer packedFallback(4,5,4);
    OutputFrame packed(packedFallback);
    packed.CopyDirect(src,glm::uvec2(0,1));
    for(unsigned i=0;i<4;++i) assert(loan[i]==sentinel && loan[16+i]==sentinel);
    for(unsigned i=0;i<12;++i) assert(loan[4+i]==src[i]);
    // Padded composition must copy only visible pixels, never the gap.
    setup(8,5,40);
    PixelBuffer paddedFallback(8,5,8);
    OutputFrame padded(paddedFallback);
    padded.CopyDirect(src,glm::uvec2(2,1));
    for(unsigned y=0;y<5;++y) for(unsigned x=0;x<10;++x) {
        const bool inside=y>=1 && y<4 && x>=2 && x<6;
        assert(loan[y*10+x]==(inside?src[(y-1)*4+x-2]:sentinel));
    }
    // Same semantics on the fallback buffer.
    setup(8,5,40); provide=false;
    PixelBuffer fallback(8,5,9);
    OutputFrame heap(fallback);
    heap.CopyRows(src,glm::uvec2(2,1),glm::uvec2(4,3));
    for(unsigned y=0;y<5;++y) for(unsigned x=0;x<9;++x) {
        const bool inside=y>=1 && y<4 && x>=2 && x<6;
        assert(heap[y][x]==(inside?src[(y-1)*4+x-2]:sentinel));
    }
    // Do not touch the fake huge mapping; test negotiation only.
    const size_t big=size_t(1)<<30;
    setup(4,3,big);
    PixelBuffer boundsFallback(4,3,4);
    OutputFrame bounds(boundsFallback);
    assert(bounds.Stride()==(big>size_t(PTRDIFF_MAX)/3?16:big));
#ifdef MODEL_32
    setup(4,3,big); run_noods(4,3);
    assert(published==videoBuffer.data() && publishedPitch==16);
    for(auto v:loan) assert(v==sentinel);
#endif
#if SIZE_MAX > UINT32_MAX
    setup(4,3,(size_t(INT_MAX)/3+1)*4); run_noods(4,3);
    assert(published==videoBuffer.data() && publishedPitch==16);
#endif
}
"""


def source():
    recipe = inspect.getsource(prepare_noods_software_frame)
    start = recipe.index("  // The frontend owns this mapping")
    end = recipe.index('""", "NooDS frame-local target")', start)
    return (PREAMBLE + MELONDS_OUTPUT_FRAME +
            "\nstatic void run_noods(int width, int height) {\n" + recipe[start:end] +
            "\npublished=output; publishedPitch=size_t(stride)*sizeof(uint32_t);\n}\n" +
            SCENARIOS)


class DsSoftwareLoanTest(unittest.TestCase):
    def test_native(self):
        compiler = os.environ.get("CXX", "c++")
        self.assertIsNotNone(shutil.which(compiler))
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "ds.cpp"
            path.write_text(source())
            for model in (False, True):
                with self.subTest(model_32=model):
                    binary = path.with_suffix("")
                    subprocess.run([compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror",
                                    "-fsanitize=undefined", "-fno-sanitize-recover=all",
                                    *(["-DMODEL_32"] if model else []), str(path), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
