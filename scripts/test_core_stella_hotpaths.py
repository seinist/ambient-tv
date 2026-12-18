"""Stella: the patched audio fragment copy and TIA row loops equal the upstream loops bit for bit."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

PRELUDE = r"""
#include <cassert>
#include <cstdint>
#include <cstring>
#include <cstddef>
#include <utility>
#include <vector>
typedef uint8_t uInt8; typedef uint32_t uInt32; typedef int16_t Int16;
static uint32_t seed = 0x5eed1234u;
static uint32_t rnd() { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
struct Queue { uInt32 size; bool stereo; uInt32 fragmentSize() const { return size; } bool isStereo() const { return stereo; } };
static uInt8 lut[256][256];
struct PhosphorHandler {
  static uInt32 getPixel(uInt32 c, uInt32 p) {
    return uInt32(lut[uInt8(c)][uInt8(p)]) | uInt32(lut[uInt8(c >> 8)][uInt8(p >> 8)] << 8) |
           uInt32(lut[uInt8(c >> 16)][uInt8(p >> 16)] << 16);
  }
};
enum class Filter { Normal, Phosphor, BlarggNormal };
"""

AUDIO = r"""
static void NAME(Queue* myAudioQueue, const Int16* myCurrentFragment, Int16* stream, uInt32& outIndex) {
BLOCK
}
"""

VIDEO = r"""
struct NAME {
  uInt32 myPalette[256]; uInt32* myRGBFramebuffer; uInt32* myPrevRGBFramebuffer; bool mySaveSnapFlag;
  void render(Filter myFilter, const uInt8* frame, uInt32 width, uInt32 height, uInt32* out, uInt32 outPitch) {
    struct { const uInt8* f; const uInt8* frameBuffer() const { return f; } } tia{frame}, *myTIA = &tia;
    switch(myFilter) {
BLOCK
    default: break;
    }
  }
};
"""

HARNESS = r"""
int main() {
  for (int a = 0; a < 256; ++a) for (int b = 0; b < 256; ++b) lut[a][b] = (uInt8)rnd();
  for (int round = 0; round < 400; ++round) {
    Queue q{1 + rnd() % 700, (rnd() & 1) != 0};
    std::vector<Int16> fragment(q.size * 2);
    for (auto& s : fragment) s = (Int16)rnd();
    std::vector<Int16> a(4000), b;
    for (auto& s : a) s = (Int16)rnd();
    b = a;
    uInt32 ia = rnd() % 64, ib = ia;
    old_audio(&q, fragment.data(), a.data(), ia);
    new_audio(&q, fragment.data(), b.data(), ib);
    assert(ia == ib && a == b);
  }
  for (int round = 0; round < 300; ++round) {
    const uInt32 width = 1 + rnd() % 170, height = 1 + rnd() % 12, pitch = width + rnd() % 9;
    std::vector<uInt8> frame(width * height);
    for (auto& p : frame) p = (uInt8)rnd();
    std::vector<uInt32> rgbA0(width * height), rgbA1(width * height);
    for (auto& p : rgbA0) p = rnd();
    for (auto& p : rgbA1) p = rnd();
    auto rgbB0 = rgbA0, rgbB1 = rgbA1;
    std::vector<uInt32> outA(pitch * height + 3), outB;
    for (auto& p : outA) p = rnd();
    outB = outA;
    old_video A; new_video B;
    for (int i = 0; i < 256; ++i) A.myPalette[i] = B.myPalette[i] = rnd();
    A.myRGBFramebuffer = rgbA0.data(); A.myPrevRGBFramebuffer = rgbA1.data();
    B.myRGBFramebuffer = rgbB0.data(); B.myPrevRGBFramebuffer = rgbB1.data();
    A.mySaveSnapFlag = B.mySaveSnapFlag = (rnd() & 1) != 0;
    const Filter filter = (rnd() & 1) ? Filter::Phosphor : Filter::Normal;
    A.render(filter, frame.data(), width, height, outA.data(), pitch);
    B.render(filter, frame.data(), width, height, outB.data(), pitch);
    assert(outA == outB && rgbA0 == rgbB0 && rgbA1 == rgbB1);
    assert((A.myRGBFramebuffer == rgbA0.data()) == (B.myRGBFramebuffer == rgbB0.data()));
  }
  return 0;
}
"""


class StellaHotpathTest(unittest.TestCase):
    def test_patches_are_registered_for_the_linked_sources(self):
        files = {path for path, _, _ in PATCHES["stella"]}
        self.assertEqual(files, {"src/os/libretro/SoundLIBRETRO.hxx", "src/emucore/TIASurface.cxx"})

    def test_exact_audio_and_video_loops(self):
        compiler = shutil.which("clang++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        (audio, audio_old, audio_new), (video, video_old, video_new) = PATCHES["stella"]
        self.assertEqual(audio, "src/os/libretro/SoundLIBRETRO.hxx")
        source = PRELUDE
        source += AUDIO.replace("NAME", "old_audio").replace("BLOCK", audio_old)
        source += AUDIO.replace("NAME", "new_audio").replace("BLOCK", audio_new)
        source += VIDEO.replace("NAME", "old_video").replace("BLOCK", video_old)
        source += VIDEO.replace("NAME", "new_video").replace("BLOCK", video_new)
        source += HARNESS
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "stella.cpp"
            binary = Path(directory) / "stella"
            path.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c++17", *flags, "-Wall", "-Wno-unused-variable",
                                    str(path), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
