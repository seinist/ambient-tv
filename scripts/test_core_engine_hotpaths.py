"""Game-engine cores: every Ambient hot-path rewrite equals the upstream code bit for bit.

Each fixture compiles the upstream block and the patched block from PATCHES side by side
and drives both with the same randomized state at -O0 and -O3.
"""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

COMMON = r"""
#include <assert.h>
#include <stdint.h>
#include <string.h>
static uint32_t seed = 0x9E3779B9u;
static uint32_t rnd(void) { seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; return seed; }
"""

OPENLARA = r"""
typedef int16_t int16;
#define MAX_DELAY 954
static const int16 FDN[16] = { 281, 331, 373, 419, 461, 503, 547, 593, 641, 683, 727, 769, 811, 853, 907, 953 };
struct DelayOld { int index; int16 out[MAX_DELAY];
OLD                int16 y = out[index]; out[index] = x; x = y; } };
struct DelayNew { int index; int16 out[MAX_DELAY];
NEW                int16 y = out[index]; out[index] = x; x = y; } };
int main(void) {
  static DelayOld a[16]; static DelayNew b[16];
  memset(a, 0, sizeof a); memset(b, 0, sizeof b);
  for (int n = 0; n < 200000; ++n)
    for (int j = 0; j < 16; ++j) {
      int16 x = (int16)rnd(), y = x;
      a[j].process(x, FDN[j]); b[j].process(y, FDN[j]);
      assert(x == y && a[j].index == b[j].index);
    }
  return 0;
}
"""

VITAQUAKE3 = r"""
#define SND_CHUNK_SIZE 1024
typedef struct { int left, right; } portable_samplepair_t;
typedef struct sndBuffer_s { short sndChunk[SND_CHUNK_SIZE]; struct sndBuffer_s *next; } sndBuffer;
typedef struct { int soundChannels; } sfx_t;
@@FUNC
static void paint_NAME(portable_samplepair_t *samp, const sfx_t *sc, sndBuffer *chunk, int count, int sampleOffset, int leftvol, int rightvol, sndBuffer **outChunk, int *outOffset) {
  int data, i; short *samples;
BODY
  *outChunk = chunk; *outOffset = sampleOffset; }
@@END
int main(void) {
  static sndBuffer chunks[5];
  static portable_samplepair_t a[4096], b[4096];
  for (int c = 0; c < 5; ++c) { chunks[c].next = &chunks[(c + 1) % 5]; for (int s = 0; s < SND_CHUNK_SIZE; ++s) chunks[c].sndChunk[s] = (short)rnd(); }
  for (int round = 0; round < 20000; ++round) {
    sfx_t sc = { (int)(rnd() % 2) + 1 };
    int count = (int)(rnd() % 3000);
    if (round % 7 == 0) count = 0;
    int offset = (int)(rnd() % SND_CHUNK_SIZE);
    if (sc.soundChannels == 2) offset &= ~1;
    if (round % 5 == 0) offset = SND_CHUNK_SIZE - (sc.soundChannels == 2 ? 2 : 1);
    int lv = (int)(rnd() % 65536) - (round & 1 ? 32768 : 0), rv = (int)(rnd() % 65536);
    for (int i = 0; i < 4096; ++i) { a[i].left = b[i].left = (int)rnd(); a[i].right = b[i].right = (int)rnd(); }
    sndBuffer *start = &chunks[rnd() % 5], *ca, *cb; int oa, ob;
    paint_old(a, &sc, start, count, offset, lv, rv, &ca, &oa);
    paint_new(b, &sc, start, count, offset, lv, rv, &cb, &ob);
    assert(memcmp(a, b, sizeof a) == 0 && ca == cb && oa == ob);
  }
  return 0;
}
"""

CANNONBALL = r"""
enum { S16_PALETTE_ENTRIES = 0x1000 };
typedef struct { uint16_t *pixels; uint32_t rgb[S16_PALETTE_ENTRIES * 3]; } Video;
static struct { int s16_width, s16_height; } config;
static void render_old(Video *self) { OLD }
static void render_new(Video *self) { NEW }
int main(void) {
  static Video v; static uint16_t a[796 * 448], b[796 * 448];
  static const int widths[] = {320, 398, 640, 796}, heights[] = {224, 224, 448, 448};
  for (int i = 0; i < S16_PALETTE_ENTRIES * 3; ++i) v.rgb[i] = rnd();
  for (int round = 0; round < 64; ++round) {
    config.s16_width = widths[round % 4]; config.s16_height = heights[round % 4];
    for (int i = 0; i < 796 * 448; ++i) {
      uint16_t p = (uint16_t)(round & 1 ? rnd() : rnd() % (S16_PALETTE_ENTRIES * 3));
      a[i] = b[i] = p;
    }
    v.pixels = a; render_old(&v);
    v.pixels = b; render_new(&v);
    assert(memcmp(a, b, sizeof a) == 0);
  }
  return 0;
}
"""

REMINISCENCE = r"""
static inline int16_t ADDC_S16(int a, int b) { a += b; if (a < -32768) a = -32768; else if (a > 32767) a = 32767; return a; }
struct MixerChunk {
  uint8_t *data; uint32_t len;
  int8_t getPCM(int offset) const { if (offset < 0) offset = 0; else if (offset >= (int)len) offset = len - 1; return (int8_t)data[offset]; }
};
struct MixerChannel { bool active; uint8_t volume; MixerChunk chunk; uint32_t chunkPos; uint32_t chunkInc; };
struct Mixer { enum { NUM_CHANNELS = 4, FRAC_BITS = 12, MAX_VOLUME = 64 }; };
enum { FRAC_BITS = Mixer::FRAC_BITS, NUM_CHANNELS = Mixer::NUM_CHANNELS };
static void mix_old(MixerChannel *_channels, int16_t *out, int len) { unsigned i; for (i = 0; i < NUM_CHANNELS; ++i) { MixerChannel *ch = &_channels[i];
OLD } }
static void mix_new(MixerChannel *_channels, int16_t *out, int len) { unsigned i; for (i = 0; i < NUM_CHANNELS; ++i) { MixerChannel *ch = &_channels[i];
NEW } }
int main(void) {
  static uint8_t pcm[1 + 70000]; static int16_t a[4096], b[4096];
  for (unsigned i = 0; i < sizeof pcm; ++i) pcm[i] = (uint8_t)rnd();
  for (int round = 0; round < 20000; ++round) {
    MixerChannel ca[4], cb[4];
    for (int c = 0; c < 4; ++c) {
      ca[c].active = (rnd() % 4) != 0; ca[c].volume = (uint8_t)(rnd() % 65);
      ca[c].chunk.data = pcm + 1; ca[c].chunk.len = (round % 11 == 0 && c == 0) ? 0 : rnd() % 70000;
      ca[c].chunkInc = rnd() % 0x3000; ca[c].chunkPos = rnd() % ((ca[c].chunk.len + 1) << 12);
      cb[c] = ca[c];
    }
    int len = (int)(rnd() % 4096);
    for (int i = 0; i < 4096; ++i) a[i] = b[i] = (int16_t)rnd();
    mix_old(ca, a, len); mix_new(cb, b, len);
    assert(memcmp(a, b, sizeof a) == 0);
    for (int c = 0; c < 4; ++c) assert(ca[c].active == cb[c].active && ca[c].chunkPos == cb[c].chunkPos);
  }
  return 0;
}
"""

XRICK = r"""
typedef uint8_t U8; typedef uint16_t U16; typedef uint32_t PIXEL_TYPE;
#define SYSVID_WIDTH 320
#define SYSVID_HEIGHT 200
#define WINDOW_WIDTH 320
typedef struct rect_s { U16 x, y, width, height; struct rect_s *next; } rect_t;
static PIXEL_TYPE palette[256];
@@FUNC
static void update_NAME(rect_t *rects, const U8 *sysvid_fb, U8 *shadow, PIXEL_TYPE *Retro_Screen) {
  U16 x, y; const U8 *p, *p0; U8 *s, *s0; PIXEL_TYPE *q, *q0; (void)x;
  while (rects) {
    p0 = sysvid_fb + rects->x + rects->y * SYSVID_WIDTH;
    s0 = shadow + rects->x + rects->y * SYSVID_WIDTH;
    q0 = Retro_Screen + rects->x + rects->y * WINDOW_WIDTH;
BODY
         s0 += SYSVID_WIDTH; q0 += WINDOW_WIDTH; }
    rects = rects->next; } }
@@END
int main(void) {
  static U8 fb[SYSVID_WIDTH * SYSVID_HEIGHT], sa[SYSVID_WIDTH * SYSVID_HEIGHT], sb[SYSVID_WIDTH * SYSVID_HEIGHT];
  static PIXEL_TYPE qa[WINDOW_WIDTH * SYSVID_HEIGHT], qb[WINDOW_WIDTH * SYSVID_HEIGHT];
  for (int i = 0; i < 256; ++i) palette[i] = rnd();
  for (int round = 0; round < 3000; ++round) {
    for (int i = 0; i < SYSVID_WIDTH * SYSVID_HEIGHT; ++i) { fb[i] = (U8)rnd(); sa[i] = sb[i] = (U8)rnd(); qa[i] = qb[i] = rnd(); }
    rect_t r[4]; int n = (int)(rnd() % 4) + 1;
    for (int k = 0; k < n; ++k) {
      r[k].x = (U16)(rnd() % SYSVID_WIDTH); r[k].y = (U16)(rnd() % SYSVID_HEIGHT);
      r[k].width = (U16)(rnd() % (SYSVID_WIDTH - r[k].x + 1)); r[k].height = (U16)(rnd() % (SYSVID_HEIGHT - r[k].y + 1));
      r[k].next = k + 1 < n ? &r[k + 1] : 0;
    }
    update_old(r, fb, sa, qa); update_new(r, fb, sb, qb);
    assert(memcmp(sa, sb, sizeof sa) == 0 && memcmp(qa, qb, sizeof qa) == 0);
  }
  return 0;
}
"""

MRBOOM = r"""
typedef uint8_t db; typedef uint32_t bpp_t;
#define WIDTH 320
#define HEIGHT 200
#define VGARAM_SIZE 320 * 200
struct M { db buffer[65535]; db vgaRam[VGARAM_SIZE]; int affiche_pal; };
static struct M m;
@@FUNC
static void vga_NAME(const bpp_t *matrixPalette, bpp_t *buf, unsigned stride) {
  unsigned x, y; unsigned xy = 0; bpp_t *line = buf;
BODY
  } }
@@END
int main(void) {
  static bpp_t pal[256], a[(WIDTH + 64) * HEIGHT], b[(WIDTH + 64) * HEIGHT]; static db ra[VGARAM_SIZE];
  for (int round = 0; round < 200; ++round) {
    unsigned stride = WIDTH + (round % 3) * 32;
    for (int i = 0; i < 256; ++i) pal[i] = rnd();
    for (int i = 0; i < 65535; ++i) m.buffer[i] = (db)rnd();
    for (int i = 0; i < VGARAM_SIZE; ++i) m.vgaRam[i] = (db)rnd();
    for (unsigned i = 0; i < (WIDTH + 64) * HEIGHT; ++i) a[i] = b[i] = rnd();
    m.affiche_pal = 0;
    vga_old(pal, a, stride); memcpy(ra, m.vgaRam, sizeof ra);
    for (int i = 0; i < VGARAM_SIZE; ++i) m.vgaRam[i] = (db)(m.vgaRam[i] ^ 0x5A);
    vga_new(pal, b, stride);
    assert(memcmp(a, b, sizeof a) == 0 && memcmp(ra, m.vgaRam, sizeof ra) == 0);
  }
  return 0;
}
"""

CASES = {
    "openlara": ("src/sound.h", OPENLARA),
    "vitaquake3": ("code/client/snd_mix.c", VITAQUAKE3),
    "cannonball": ("src/main/video.c", CANNONBALL),
    "reminiscence": ("src/mixer.cpp", REMINISCENCE),
    "xrick": ("src/sysvid.c", XRICK),
    "mrboom": ("libretro/retro.cpp", MRBOOM),
}


def expand(fixture, old, new):
    """Fills OLD/NEW, and instantiates each @@FUNC template once per variant."""
    def twice(match):
        template = match.group(1)
        return "".join(template.replace("NAME", name).replace("BODY", body)
                       for name, body in (("old", old), ("new", new)))
    fixture = re.sub(r"@@FUNC\n(.*?)@@END\n", twice, fixture, flags=re.S)
    return fixture.replace("OLD", old).replace("NEW", new)


class EngineHotpathTest(unittest.TestCase):
    def check(self, core):
        compiler = shutil.which("clang++") or shutil.which("g++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        path, fixture = CASES[core]
        ((patched, old, new),) = PATCHES[core]
        self.assertEqual(patched, path)
        old = old.replace("\r\n", "\n")
        new = new.replace("\r\n", "\n")
        source = COMMON + expand(fixture, old, new)
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / f"{core}.cpp"
            binary = Path(directory) / core
            src.write_text(source)
            for flags in (["-O0"], ["-O3"]):
                with self.subTest(core=core, flags=flags):
                    subprocess.run([compiler, "-std=gnu++11", "-w", *flags, str(src), "-o", str(binary)], check=True)
                    subprocess.run([str(binary)], check=True, timeout=300)

    def test_openlara_reverb_delay(self):
        self.check("openlara")

    def test_vitaquake3_paint_runs(self):
        self.check("vitaquake3")

    def test_cannonball_palette(self):
        self.check("cannonball")

    def test_reminiscence_mixer(self):
        self.check("reminiscence")

    def test_xrick_dirty_rects(self):
        self.check("xrick")

    def test_mrboom_vga(self):
        self.check("mrboom")


class OpenLaraRecipeTest(unittest.TestCase):
    def test_static_cxx_runtime(self):
        from core_build_policy import prepare_openlara_android
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "jni").mkdir()
            recipe = root / "jni" / "Application.mk"
            recipe.write_text("APP_ABI := all\nAPP_PLATFORM := android-18\n\n")
            prepare_openlara_android(root)
            self.assertEqual(recipe.read_text(),
                             "APP_ABI := all\nAPP_PLATFORM := android-18\nAPP_STL := c++_static\n")
            # A changed upstream recipe (or a second run) is rejected rather than patched blindly.
            with self.assertRaises(ValueError):
                prepare_openlara_android(root)


if __name__ == "__main__":
    unittest.main()
