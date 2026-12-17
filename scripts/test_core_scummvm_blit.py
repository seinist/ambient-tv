"""ScummVM libretro screen: the 8-bit colour-table blit equals ManagedSurface::blitFrom.

The harness models the ScummVM types the frontend uses and transcribes the relevant
branches of Graphics::ManagedSurface::blitFromInner (CLUT8 source, scaling, opaque
conversion, same-format copy) at the pinned commit; the patched frontend lines are
compiled verbatim from PATCHES.
"""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

MODEL = r"""
#include <cassert>
#include <cstdint>
#include <cstring>
#include <vector>
typedef uint8_t byte; typedef uint8_t uint8; typedef uint16_t uint16; typedef uint32_t uint32;
typedef unsigned int uint;
namespace Common {
struct Rect {
  int16_t top = 0, left = 0, bottom = 0, right = 0;
  Rect() {}
  Rect(int16_t w, int16_t h) : top(0), left(0), bottom(h), right(w) {}
  int16_t width() const { return right - left; }
  int16_t height() const { return bottom - top; }
  bool isEmpty() const { return left >= right || top >= bottom; }
  bool isValidRect() const { return left <= right && top <= bottom; }
  bool operator==(const Rect &o) const { return top == o.top && left == o.left && bottom == o.bottom && right == o.right; }
};
}
namespace Graphics {
struct PixelFormat {
  byte bytesPerPixel; byte rLoss, gLoss, bLoss, aLoss; byte rShift, gShift, bShift, aShift;
  bool isCLUT8() const { return bytesPerPixel == 1; }
  byte aBits() const { return 8 - aLoss; }
  uint32 ARGBToColor(uint8 a, uint8 r, uint8 g, uint8 b) const {
    return ((a >> aLoss) << aShift) | ((r >> rLoss) << rShift) | ((g >> gLoss) << gShift) | ((b >> bLoss) << bShift);
  }
  bool operator==(const PixelFormat &o) const { return !memcmp(this, &o, sizeof o); }
};
static const PixelFormat CLUT8 = {1, 8, 8, 8, 8, 0, 0, 0, 0};
struct Palette {
  std::vector<byte> data; uint n;
  explicit Palette(uint size) : data(size * 3), n(size) {}
  uint size() const { return n; }
  void get(uint e, byte &r, byte &g, byte &b) const { assert(e < n); r = data[e*3]; g = data[e*3+1]; b = data[e*3+2]; }
};
struct Surface {
  int16_t w = 0, h = 0; int32_t pitch = 0; PixelFormat format = CLUT8; std::vector<byte> store;
  void create(int16_t W, int16_t H, PixelFormat f) { w = W; h = H; format = f; pitch = W * f.bytesPerPixel + 8; store.assign(pitch * H, 0); }
  const void *getPixels() const { return store.empty() ? nullptr : store.data(); }
  void *getPixels() { return store.empty() ? nullptr : store.data(); }
  const void *getBasePtr(int x, int y) const { return store.data() + y * pitch + x * format.bytesPerPixel; }
  void *getBasePtr(int x, int y) { return store.data() + y * pitch + x * format.bytesPerPixel; }
};
static const int SCALE_THRESHOLD = 0x100;
struct ManagedSurface {
  Surface inner; int16_t &w; int16_t &h; PixelFormat &format; std::vector<Common::Rect> dirty;
  ManagedSurface() : w(inner.w), h(inner.h), format(inner.format) {}
  void *getPixels() { return inner.getPixels(); }
  void *getBasePtr(int x, int y) { return inner.getBasePtr(x, y); }
  void addDirtyRect(const Common::Rect &r) { dirty.push_back(r); }
  // Transcription of blitFromInner for the cases the frontend reaches.
  void blitFrom(const Surface &src, const Common::Rect &srcRect, const Common::Rect &destRect, const Palette *srcPalette) {
    if (destRect.isEmpty()) return;
    const int scaleX = SCALE_THRESHOLD * srcRect.width() / destRect.width();
    const int scaleY = SCALE_THRESHOLD * srcRect.height() / destRect.height();
    if (!srcRect.isValidRect()) return;
    PixelFormat destFormat = format, srcFormat = src.format;
    bool isSameFormat = (destFormat == srcFormat);
    uint32 alphaMask = 0;
    if (srcFormat.aBits() > 0)
      alphaMask = (((static_cast<uint32>(1) << (srcFormat.aBits() - 1)) - 1) * 2 + 1) << srcFormat.aShift;
    for (int destY = destRect.top, scaleYCtr = 0; destY < destRect.bottom; ++destY, scaleYCtr += scaleY) {
      if (destY < 0 || destY >= h) continue;
      const byte *srcP = (const byte *)src.getBasePtr(srcRect.left, scaleYCtr / SCALE_THRESHOLD + srcRect.top);
      byte *destP = (byte *)getBasePtr(destRect.left, destY);
      for (int destX = destRect.left, xCtr = 0, scaleXCtr = 0; destX < destRect.right; ++destX, ++xCtr, scaleXCtr += scaleX) {
        if (destX < 0 || destX >= w) continue;
        const byte *srcVal = &srcP[scaleXCtr / SCALE_THRESHOLD * srcFormat.bytesPerPixel];
        byte *destVal = &destP[xCtr * destFormat.bytesPerPixel];
        uint32 col = 0;
        if (srcFormat.bytesPerPixel == 1) col = *srcVal;
        else if (srcFormat.bytesPerPixel == 2) memcpy(&col, srcVal, 2);
        else memcpy(&col, srcVal, 4);
        const bool isOpaque = srcFormat.isCLUT8() ? true : ((col & alphaMask) == alphaMask);
        const bool isTransparent = srcFormat.isCLUT8() ? false : ((col & alphaMask) == 0);
        uint32 destPixel = 0;
        if (!isOpaque && isTransparent) continue;
        else if (isOpaque && isSameFormat) destPixel = col;
        else {
          byte rSrc, gSrc, bSrc, aSrc;
          assert(srcFormat.isCLUT8());  // the harness only feeds CLUT8 or same-format sources
          srcPalette->get(col, rSrc, gSrc, bSrc); aSrc = 0xff;
          destPixel = destFormat.ARGBToColor(aSrc, rSrc, gSrc, bSrc);
        }
        if (destFormat.bytesPerPixel == 2) { uint16 v = destPixel; memcpy(destVal, &v, 2); }
        else memcpy(destVal, &destPixel, 4);
      }
    }
    addDirtyRect(destRect);
  }
};
}
using namespace Graphics;
"""

HARNESS = r"""
static uint32 seed = 0x12345679u;
static uint32 rnd() { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
static void update_old(ManagedSurface &_screen, const Surface &srcSurface, const Palette &_gamePalette) {
OLD
}
static void update_new(ManagedSurface &_screen, const Surface &srcSurface, const Palette &_gamePalette) {
NEW
}
int main() {
  const PixelFormat formats[] = {
    {2, 3, 2, 3, 8, 11, 5, 0, 0},   // RGB565 (libretro software screen)
    {2, 3, 3, 3, 8, 10, 5, 0, 0},   // RGB555
    {2, 4, 4, 4, 4, 8, 4, 0, 12},   // ARGB4444
    {4, 0, 0, 0, 0, 16, 8, 0, 24},  // ARGB8888 (hardware screen: generic path)
  };
  unsigned fast = 0;
  for (int round = 0; round < 3000; ++round) {
    const PixelFormat dest = formats[rnd() % 4];
    int16_t w = 1 + rnd() % 70, h = 1 + rnd() % 40;
    int16_t sw = (round % 5 == 0) ? 1 + rnd() % 70 : w, sh = (round % 7 == 0) ? 1 + rnd() % 40 : h;
    Surface src;
    const bool sameFormat = round % 11 == 0;
    src.create(sw, sh, sameFormat ? dest : CLUT8);
    for (auto &b : src.store) b = rnd();
    if (sameFormat && dest.bytesPerPixel == 2 && dest.aLoss != 8)
      for (size_t i = 0; i + 1 < src.store.size(); i += 2) src.store[i + 1] |= 0xF0;  // opaque ARGB4444
    if (sameFormat && dest.bytesPerPixel == 4)
      for (size_t i = 3; i < src.store.size(); i += 4) src.store[i] = 0xFF;  // opaque ARGB8888
    Palette pal(256);
    for (auto &b : pal.data) b = rnd();
    ManagedSurface a, b;
    a.inner.create(w, h, dest); b.inner.create(w, h, dest);
    for (size_t i = 0; i < a.inner.store.size(); ++i) a.inner.store[i] = b.inner.store[i] = rnd();
    update_old(a, src, pal);
    update_new(b, src, pal);
    assert(a.inner.store == b.inner.store);
    assert(a.dirty.size() == b.dirty.size() && (a.dirty.empty() || a.dirty[0] == b.dirty[0]));
    fast += src.format.isCLUT8() && dest.bytesPerPixel == 2 && sw == w && sh == h;
  }
  assert(fast > 300);
  return 0;
}
"""


def adapted(block):
    statement = re.search(r"\tif \(srcSurface\.w && srcSurface\.h[^\n]*\n\t\t_screen\.blitFrom[^\n]*\n", block)
    assert statement, "realUpdateScreen blit statement changed"
    return statement.group(0)


class ScummvmBlitTest(unittest.TestCase):
    def test_colour_table_blit_equals_generic_blit(self):
        compiler = shutil.which("c++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        ((path, old, new),) = PATCHES["scummvm"]
        self.assertEqual(path, "backends/platform/libretro/src/libretro-graphics-surface.cpp")
        helper = new.split("void LibretroGraphics::realUpdateScreen", 1)[0]
        source = MODEL + helper + HARNESS.replace("OLD", adapted(old)).replace("NEW", adapted(new))
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "blit.cpp"
            binary = Path(directory) / "blit"
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(flags=flags):
                    subprocess.run([compiler, "-std=c++17", "-Wall", "-fsanitize=undefined", *flags,
                                    str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
