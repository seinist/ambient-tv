"""Pin-checked, opt-in source-level improvements for individual Libretro cores."""
from pathlib import Path
import re
from core_hotpath_remaining import PATCHES, prepare_remaining, remaining_compatibility_patch


SUPPORTED = {"bsnes", "mesen", "sameboy", "mednafen_pce_fast", "mednafen_supergrafx", "mednafen_ngp",
             "mednafen_wswan", "mednafen_vb", "mednafen_lynx"} | set(PATCHES)


def replace_once(source, old, new, label):
    if source.count(old) != 1:
        raise ValueError(f"{label}: expected exactly one matching upstream anchor")
    return source.replace(old, new)


BSNES_INPUT = """// Cache a digital pad once per input_poll/retro_run, not once per button.
class AmbientJoypadSnapshot {
    bool supported = false;
    bool active = false;
    unsigned valid = 0;
    uint16_t masks[5] = {};
public:
    void negotiate(retro_environment_t environment) {
        supported = environment && environment(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS, nullptr);
        active = false;
        valid = 0;
    }
    void begin() { valid = 0; active = true; }
    void end() { active = false; valid = 0; }
    int16_t state(retro_input_state_t callback, unsigned port, unsigned device,
                  unsigned index, unsigned id) {
        if (!supported || !active || port >= 5 || device != RETRO_DEVICE_JOYPAD
                || index != 0 || id >= 16)
            return callback(port, device, index, id);
        const unsigned bit = 1u << port;
        if (!(valid & bit)) {
            masks[port] = static_cast<uint16_t>(
                callback(port, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK));
            valid |= bit;
        }
        return (masks[port] >> id) & 1u;
    }
};

class AmbientJoypadFrame {
    AmbientJoypadSnapshot& snapshot;
public:
    explicit AmbientJoypadFrame(AmbientJoypadSnapshot& s) : snapshot(s) { snapshot.begin(); }
    ~AmbientJoypadFrame() { snapshot.end(); }
    AmbientJoypadFrame(const AmbientJoypadFrame&) = delete;
    AmbientJoypadFrame& operator=(const AmbientJoypadFrame&) = delete;
};
"""


BSNES_ARM_SWAP_OLD = "static void (*co_swap)(cothread_t, cothread_t) = 0;\n\n#ifdef LIBCO_MPROTECT\n  alignas(4096)\n#else\n  section(text)\n#endif\nstatic const unsigned long co_swap_function[1024] = {\n  0xe8a16ff0,  /* stmia r1!, {r4-r11,sp,lr} */\n  0xe8b0aff0,  /* ldmia r0!, {r4-r11,sp,pc} */\n  0xe12fff1e,  /* bx lr                     */\n};\n\nstatic void co_init() {\n  #ifdef LIBCO_MPROTECT\n  unsigned long addr = (unsigned long)co_swap_function;\n  unsigned long base = addr - (addr % sysconf(_SC_PAGESIZE));\n  unsigned long size = (addr - base) + sizeof co_swap_function;\n  mprotect((void*)base, size, PROT_READ | PROT_EXEC);\n  #endif\n}\n\n"
BSNES_ARM_SWAP_NEW = "/* The original ARM instructions, emitted as an ELF function instead of data.\n * Explicit ARM mode permits correct Thumb interworking even after ThinLTO. */\n__attribute__((naked, noinline, target(\"arm\")))\nstatic void co_swap_function(cothread_t next, cothread_t previous) {\n  __asm__ volatile(\"stmia r1!, {r4-r11,sp,lr}\\n\\t\"\n                   \"ldmia r0!, {r4-r11,sp,pc}\\n\\t\");\n}\n\n"
BSNES_ARM_INIT_OLD = "  if(!co_swap) {\n    co_init();\n    co_swap = (void (*)(cothread_t, cothread_t))co_swap_function;\n  }\n"
BSNES_ARM_CALL_OLD = "  co_swap(co_active_handle = handle, co_previous_handle);"
BSNES_ARM_CALL_NEW = "  co_active_handle = handle;\n  co_swap_function(handle, co_previous_handle);"


def prepare_bsnes(root):
    libretro = root / "bsnes/target-libretro/libretro.cpp"
    program = libretro.with_name("program.cpp")
    source = libretro.read_bytes().decode("utf-8")
    platform = program.read_bytes().decode("utf-8")
    # Keep every other callback, device mapping, run-ahead and emulator path unchanged.
    source = replace_once(source, '#include "program.cpp"',
                          BSNES_INPUT + '\nstatic AmbientJoypadSnapshot ambientJoypad;\n\n#include "program.cpp"',
                          "bsnes snapshot declaration")
    source = replace_once(source, "RETRO_API void retro_init()\n{\n",
                          "RETRO_API void retro_init()\n{\n\tambientJoypad.negotiate(environ_cb);\n",
                          "bsnes capability negotiation")
    source = replace_once(source, "RETRO_API void retro_deinit()\n{\n",
                          "RETRO_API void retro_deinit()\n{\n\tambientJoypad.negotiate(nullptr);\n",
                          "bsnes lifecycle")
    source = replace_once(source, "\tinput_poll();\n",
                          "\tinput_poll();\n\tAmbientJoypadFrame ambientFrame(ambientJoypad);\n",
                          "bsnes input polling boundary")
    platform = replace_once(platform,
                            "return input_state(libretro_port, libretro_device, libretro_index, libretro_id);",
                            "return ambientJoypad.state(input_state, libretro_port, libretro_device, libretro_index, libretro_id);",
                            "bsnes device dispatch")
    # This file is selected only by libco's ARM32 backend. All other ABI
    # implementations and the baseline profile remain untouched.
    arm = root / "libco/arm.c"
    coroutine = arm.read_text()
    coroutine = replace_once(coroutine, BSNES_ARM_SWAP_OLD, BSNES_ARM_SWAP_NEW,
                             "bsnes ARM libco code symbol")
    coroutine = replace_once(coroutine, BSNES_ARM_INIT_OLD, "", "bsnes ARM libco init")
    coroutine = replace_once(coroutine, BSNES_ARM_CALL_OLD, BSNES_ARM_CALL_NEW,
                             "bsnes ARM libco switch")
    libretro.write_bytes(source.encode("utf-8"))
    program.write_bytes(platform.encode("utf-8"))
    arm.write_text(coroutine)


MESEN_OLD = """\t\tstring saveStateData = ss.str();
\t\tmemset(data, 0, size);
\t\tmemcpy(data, saveStateData.c_str(), std::min(size, saveStateData.size()));"""
MESEN_NEW = """\t\tstring saveStateData = ss.str();
\t\tconst size_t copied = std::min(size, saveStateData.size());
\t\tif (copied)
\t\t\tmemcpy(data, saveStateData.c_str(), copied);
\t\tif (copied < size)
\t\t\tmemset(static_cast<char*>(data) + copied, 0, size - copied);"""

# Mesen: calculate the per-frame scanline color lookup once.
MESEN_SCANLINE_OLD = "void DefaultVideoFilter::DecodePpuBuffer(uint16_t *ppuOutputBuffer, uint32_t* outputBuffer, bool displayScanlines)\n{\n\tuint32_t* out = outputBuffer;\n\tOverscanDimensions overscan = GetOverscan();\n\tuint8_t scanlineIntensity = (uint8_t)((1.0 - _console->GetSettings()->GetPictureSettings().ScanlineIntensity) * 255);\n\tfor(uint32_t i = overscan.Top, iMax = 240 - overscan.Bottom; i < iMax; i++) {\n\t\tif(displayScanlines && (i + overscan.Top) % 2 == 0) {\n\t\t\tfor(uint32_t j = overscan.Left, jMax = 256 - overscan.Right; j < jMax; j++) {\n\t\t\t\t*out = ApplyScanlineEffect(ppuOutputBuffer[i * 256 + j], scanlineIntensity);\n\t\t\t\tout++;\n\t\t\t}\n\t\t} else {\n\t\t\tfor(uint32_t j = overscan.Left, jMax = 256 - overscan.Right; j < jMax; j++) {\n\t\t\t\t*out = _calculatedPalette[ppuOutputBuffer[i * 256 + j]];\n\t\t\t\tout++;\n\t\t\t}\n\t\t}\n\t}\n}\n"
MESEN_SCANLINE_NEW = "void DefaultVideoFilter::DecodePpuBuffer(uint16_t *ppuOutputBuffer, uint32_t* outputBuffer, bool displayScanlines)\n{\n\tuint32_t* out = outputBuffer;\n\tOverscanDimensions overscan = GetOverscan();\n\tconst uint32_t iMax = 240 - overscan.Bottom;\n\tconst uint32_t jMax = 256 - overscan.Right;\n\tif(overscan.Top >= iMax || overscan.Left >= jMax) {\n\t\treturn;\n\t}\n\tconst uint32_t width = jMax - overscan.Left;\n\t// The PPU emits nine-bit palette indices. Rebuild the scanline palette\n\t// from the current frame's colors, never from a stale settings cache.\n\tuint32_t scanlinePalette[512];\n\tif(displayScanlines) {\n\t\tconst uint8_t intensity = (uint8_t)((1.0 - _console->GetSettings()->GetPictureSettings().ScanlineIntensity) * 255);\n\t\tfor(unsigned pal = 0; pal < 512; pal++) {\n\t\t\tscanlinePalette[pal] = ApplyScanlineEffect((uint16_t)pal, intensity);\n\t\t}\n\t}\n\tfor(uint32_t i = overscan.Top; i < iMax; i++) {\n\t\tconst uint32_t* palette = displayScanlines && (i + overscan.Top) % 2 == 0\n\t\t\t? scanlinePalette : _calculatedPalette;\n\t\tconst uint16_t* src = ppuOutputBuffer + i * 256 + overscan.Left;\n\t\tfor(uint32_t j = 0; j < width; j++) {\n\t\t\tout[j] = palette[src[j]];\n\t\t}\n\t\tout += width;\n\t}\n}\n"


# Public test aliases; the compatibility registry owns both literal patches.
_, SAMEBOY_AUDIO_OLD, SAMEBOY_AUDIO_NEW = PATCHES["sameboy"][0]
_, SAMEBOY_OLD, SAMEBOY_NEW = PATCHES["sameboy"][1]


PCE_OLD = "if (input_state_cb(j, RETRO_DEVICE_JOYPAD, 0, map[i]))"
PCE_NEW = """if (libretro_supports_bitmasks ?
                   (joy_bits[j] & (1u << map[i])) != 0 :
                   input_state_cb(j, RETRO_DEVICE_JOYPAD, 0, map[i]) != 0)"""

# PCE Fast: vectorize only initialized, fully visible non-collision sprites.
PCE_SPRITE_HEADER_OLD = "#define SPR_HPMASK  0x8000\t// High priority bit mask\n"
PCE_SPRITE_HEADER_NEW = "#define SPR_HPMASK  0x8000\t// High priority bit mask\n\n#if defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_PCE_NEON 1\n#endif\n\n#ifdef AMBIENT_PCE_NEON\n/* Only fully visible spans have initialized destination pixels. Keep the\n * clipped/guard and sprite-zero collision paths in their original loops. */\nstatic INLINE bool ambient_pce_visible_sprite(int32 pos, int32 end)\n{\n   return pos >= 0 && end >= 16 && pos <= end - 16;\n}\n\nstatic INLINE void ambient_pce_blend_sprite(uint16 *dst, const uint8 *src,\n                                          uint32 prio, bool forward)\n{\n   uint8x16_t pixels = vld1q_u8(src);\n   if (!forward)\n   {\n      pixels = vrev64q_u8(pixels);\n      pixels = vextq_u8(pixels, pixels, 8);\n   }\n   const uint16x8_t lo = vmovl_u8(vget_low_u8(pixels));\n   const uint16x8_t hi = vmovl_u8(vget_high_u8(pixels));\n   const uint16x8_t mask = vdupq_n_u16((uint16)prio);\n   const uint16x8_t zero = vdupq_n_u16(0);\n   vst1q_u16(dst, vbslq_u16(vceqq_u16(lo, zero), vld1q_u16(dst), vorrq_u16(lo, mask)));\n   vst1q_u16(dst + 8, vbslq_u16(vceqq_u16(hi, zero), vld1q_u16(dst + 8), vorrq_u16(hi, mask)));\n}\n#endif\n"
PCE_SPRITE_LOOP_OLD = "         int32 x;\n         // x must be signed, for \"pos + x\" to not be promoted to unsigned, which will cause a stack overflow.\n         //\n\n         for(x = 0; x < 16; x++, x_second += increment)\n"
PCE_SPRITE_LOOP_NEW = "         int32 x;\n#ifdef AMBIENT_PCE_NEON\n         if(ambient_pce_visible_sprite(pos, end))\n         {\n            ambient_pce_blend_sprite(dest_pix, pix_source, prio_or, increment == 1);\n            continue;\n         }\n#endif\n         // x must be signed, for \"pos + x\" to not be promoted to unsigned, which will cause a stack overflow.\n         //\n\n         for(x = 0; x < 16; x++, x_second += increment)\n"


NGP_OLD = """      if (update_video)
      {
         memset(&system_av_info, 0, sizeof(system_av_info));
         environ_cb(RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO, &system_av_info);
      }

      retro_get_system_av_info(&system_av_info);"""
NGP_NEW = """      /* Publish only the fully initialized geometry and timing. */
      retro_get_system_av_info(&system_av_info);"""

SGX_OLD = """         // select
         if (input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_SELECT))
            button_state |= BIT(2);

         // start
         if (input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_START) ||
             input_state_cb(port, RETRO_DEVICE_MOUSE, 0, RETRO_DEVICE_ID_MOUSE_MIDDLE))
            button_state |= BIT(3);"""
SGX_NEW = """         // Sample both digital mouse-mapped buttons together if supported.
         const unsigned pad = r_input.use_bitmasks ?
            (uint16_t)input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK) : 0;
         if (r_input.use_bitmasks ? (pad & BIT(RETRO_DEVICE_ID_JOYPAD_SELECT)) != 0 :
             input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_SELECT) != 0)
            button_state |= BIT(2);

         if ((r_input.use_bitmasks ? (pad & BIT(RETRO_DEVICE_ID_JOYPAD_START)) != 0 :
             input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_START) != 0) ||
             input_state_cb(port, RETRO_DEVICE_MOUSE, 0, RETRO_DEVICE_ID_MOUSE_MIDDLE))
            button_state |= BIT(3);"""


# SuperGrafx: packed VDC tile/sprite decode, preserving cache layout and modes.
SGX_VDC_OLD = """static INLINE void FixTileCache(vdc_t *which_vdc, uint16 A)
{
   uint32 charname = (A >> 4);
   uint32 y = (A & 0x7);
   uint64 *tc = which_vdc->bg_tile_cache + (charname * 8) + y;

   uint32 bitplane01 = which_vdc->VRAM[y + charname * 16];
   uint32 bitplane23 = which_vdc->VRAM[y + 8 + charname * 16];

   *tc = 0;

   for (int x = 0; x < 8; x++)
   {
      uint32 raw_pixel = ((bitplane01 >> x) & 1);
      raw_pixel |= ((bitplane01 >> (x + 8)) & 1) << 1;
      raw_pixel |= ((bitplane23 >> x) & 1) << 2;
      raw_pixel |= ((bitplane23 >> (x + 8)) & 1) << 3;

#ifdef MSB_FIRST
      *tc |= (uint64)raw_pixel << ((x)*8);
#else
      *tc |= (uint64)raw_pixel << ((7 - x) * 8);
#endif
   }
}

static INLINE void CheckFixSpriteTileCache(vdc_t *which_vdc, uint16 no, uint32 special)
{
   if (special != 0x4 && special != 0x5)
      special = 0;

   if ((special | 0x80) == which_vdc->spr_tile_clean[no])
      return;

   if ((no * 64) >= VRAM_Size)
   {
   }
   else if (special)
   {
      for (int y = 0; y < 16; y++)
      {
         uint8 *tc = which_vdc->spr_tile_cache[no][y];

         uint32 bitplane0 = which_vdc->VRAM[y + 0x00 + no * 0x40 + ((special & 1) << 5)];
         uint32 bitplane1 = which_vdc->VRAM[y + 0x10 + no * 0x40 + ((special & 1) << 5)];

         for (int x = 0; x < 16; x++)
         {
            uint32 raw_pixel;
            raw_pixel = ((bitplane0 >> x) & 1) << 0;
            raw_pixel |= ((bitplane1 >> x) & 1) << 1;
            tc[x] = raw_pixel;
         }
      }
   }
   else
   {
      for (int y = 0; y < 16; y++)
      {
         uint8 *tc = which_vdc->spr_tile_cache[no][y];

         uint32 bitplane0 = which_vdc->VRAM[y + 0x00 + no * 0x40];
         uint32 bitplane1 = which_vdc->VRAM[y + 0x10 + no * 0x40];
         uint32 bitplane2 = which_vdc->VRAM[y + 0x20 + no * 0x40];
         uint32 bitplane3 = which_vdc->VRAM[y + 0x30 + no * 0x40];

         for (int x = 0; x < 16; x++)
         {
            uint32 raw_pixel;
            raw_pixel = ((bitplane0 >> x) & 1) << 0;
            raw_pixel |= ((bitplane1 >> x) & 1) << 1;
            raw_pixel |= ((bitplane2 >> x) & 1) << 2;
            raw_pixel |= ((bitplane3 >> x) & 1) << 3;
            tc[x] = raw_pixel;
         }
      }
   }

   which_vdc->spr_tile_clean[no] = special | 0x80;
}

"""
SGX_VDC_NEW = """static INLINE uint64 ambient_sgx_spread8(uint8 plane)
{
   uint64 x = plane;
   x = (x | (x << 28)) & 0x0000000F0000000FULL;
   x = (x | (x << 14)) & 0x0003000300030003ULL;
   return (x | (x << 7)) & 0x0101010101010101ULL;
}

static INLINE uint64 ambient_sgx_pack8(uint32 p0, uint32 p1, uint32 p2, uint32 p3)
{
   return ambient_sgx_spread8((uint8)p0)
        | (ambient_sgx_spread8((uint8)p1) << 1)
        | (ambient_sgx_spread8((uint8)p2) << 2)
        | (ambient_sgx_spread8((uint8)p3) << 3);
}

static INLINE void ambient_sgx_store8(uint8 *dst, uint64 packed)
{
#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__
   __builtin_memcpy(dst, &packed, sizeof(packed));
#else
   // Sprite cache is a byte array, independent of host integer endianness.
   for (unsigned x = 0; x < 8; ++x)
      dst[x] = (uint8)(packed >> (8 * x));
#endif
}

static INLINE void FixTileCache(vdc_t *which_vdc, uint16 A)
{
   uint32 charname = (A >> 4);
   uint32 y = (A & 0x7);
   uint64 *tc = which_vdc->bg_tile_cache + (charname * 8) + y;

   uint32 bitplane01 = which_vdc->VRAM[y + charname * 16];
   uint32 bitplane23 = which_vdc->VRAM[y + 8 + charname * 16];

   // Spread each bitplane into byte lanes, preserving the original tile layout.
   const uint64 packed = ambient_sgx_pack8(bitplane01, bitplane01 >> 8,
                                          bitplane23, bitplane23 >> 8);
#ifdef MSB_FIRST
   *tc = packed;
#else
   *tc = __builtin_bswap64(packed);
#endif
}

static INLINE void CheckFixSpriteTileCache(vdc_t *which_vdc, uint16 no, uint32 special)
{
   if (special != 0x4 && special != 0x5)
      special = 0;

   if ((special | 0x80) == which_vdc->spr_tile_clean[no])
      return;

   if ((no * 64) >= VRAM_Size)
   {
   }
   else if (special)
   {
      for (int y = 0; y < 16; y++)
      {
         uint8 *tc = which_vdc->spr_tile_cache[no][y];

         uint32 bitplane0 = which_vdc->VRAM[y + 0x00 + no * 0x40 + ((special & 1) << 5)];
         uint32 bitplane1 = which_vdc->VRAM[y + 0x10 + no * 0x40 + ((special & 1) << 5)];

         ambient_sgx_store8(tc, ambient_sgx_pack8(bitplane0, bitplane1, 0, 0));
         ambient_sgx_store8(tc + 8, ambient_sgx_pack8(bitplane0 >> 8, bitplane1 >> 8, 0, 0));
      }
   }
   else
   {
      for (int y = 0; y < 16; y++)
      {
         uint8 *tc = which_vdc->spr_tile_cache[no][y];

         uint32 bitplane0 = which_vdc->VRAM[y + 0x00 + no * 0x40];
         uint32 bitplane1 = which_vdc->VRAM[y + 0x10 + no * 0x40];
         uint32 bitplane2 = which_vdc->VRAM[y + 0x20 + no * 0x40];
         uint32 bitplane3 = which_vdc->VRAM[y + 0x30 + no * 0x40];

         ambient_sgx_store8(tc, ambient_sgx_pack8(bitplane0, bitplane1, bitplane2, bitplane3));
         ambient_sgx_store8(tc + 8, ambient_sgx_pack8(bitplane0 >> 8, bitplane1 >> 8,
                                                   bitplane2 >> 8, bitplane3 >> 8));
      }
   }

   which_vdc->spr_tile_clean[no] = special | 0x80;
}

"""


# Beetle Lynx: per-scanline palette resolution and direction specialization.
LYNX_LINE_OLD = """void CMikie::CopyLineSurface(int32 bpp)
{
	if(mpDisplayCurrentLine > 102)
	 return;

	switch (bpp)
	{
	case 16:
	{
		uint16 *bitmap_tmp = mpDisplayCurrent->pixels + mpDisplayCurrentLine * mpDisplayCurrent->pitch;
		for (uint32 loop = 0; loop < SCREEN_WIDTH / 2; loop++)
		{
			uint32 source = mpRamPointer[(uint16)mLynxAddr];
			if (mDISPCTL_Flip)
			{
				mLynxAddr--;
				*bitmap_tmp = mColourMap[mPalette[source & 0x0f].Index];
				bitmap_tmp++;
				*bitmap_tmp = mColourMap[mPalette[source >> 4].Index];
				bitmap_tmp++;
			}
			else
			{
				mLynxAddr++;
				*bitmap_tmp = mColourMap[mPalette[source >> 4].Index];
				bitmap_tmp++;
				*bitmap_tmp = mColourMap[mPalette[source & 0x0f].Index];
				bitmap_tmp++;
			}
		}
		break;
	}
	case 32:
	{
		uint32 *bitmap_tmp = (uint32 *)mpDisplayCurrent->pixels + mpDisplayCurrentLine * mpDisplayCurrent->pitch;
		for (uint32 loop = 0; loop < SCREEN_WIDTH / 2; loop++)
		{
			uint32 source = mpRamPointer[(uint16)mLynxAddr];
			if (mDISPCTL_Flip)
			{
				mLynxAddr--;
				*bitmap_tmp = mColourMap[mPalette[source & 0x0f].Index];
				bitmap_tmp++;
				*bitmap_tmp = mColourMap[mPalette[source >> 4].Index];
				bitmap_tmp++;
			}
			else
			{
				mLynxAddr++;
				*bitmap_tmp = mColourMap[mPalette[source >> 4].Index];
				bitmap_tmp++;
				*bitmap_tmp = mColourMap[mPalette[source & 0x0f].Index];
				bitmap_tmp++;
			}
		}
	}
	}
}

"""
LYNX_LINE_NEW = """// Ambient TV: resolve the 16 hardware palette entries once per scanline.
// Palette RAM can change between lines; do not cache it across lines.
// Mask the 12-bit hardware palette index, including malformed saved state.
template<typename Pixel, bool Flip>
static inline void ambient_lynx_copy_line(Pixel *dst, const uint8 *ram,
      uint32 &address, const TPALETTE *palette, const uint32 *colors)
{
   Pixel resolved[16];
   for (unsigned i = 0; i < 16; ++i)
      resolved[i] = (Pixel)colors[palette[i].Index & 0xfff];

   uint32 addr = address;
   for (unsigned i = 0; i < SCREEN_WIDTH / 2; ++i)
   {
      const uint32 source = ram[(uint16)addr];
      addr += Flip ? (uint32)-1 : 1u;
      dst[2 * i] = resolved[Flip ? source & 15 : source >> 4];
      dst[2 * i + 1] = resolved[Flip ? source >> 4 : source & 15];
   }
   address = addr;
}

void CMikie::CopyLineSurface(int32 bpp)
{
   if (mpDisplayCurrentLine > 102)
      return;

   switch (bpp)
   {
   case 16:
   {
      uint16 *dst = mpDisplayCurrent->pixels + mpDisplayCurrentLine * mpDisplayCurrent->pitch;
      if (mDISPCTL_Flip)
         ambient_lynx_copy_line<uint16, true>(dst, mpRamPointer, mLynxAddr, mPalette, mColourMap);
      else
         ambient_lynx_copy_line<uint16, false>(dst, mpRamPointer, mLynxAddr, mPalette, mColourMap);
      break;
   }
   case 32:
   {
      uint32 *dst = (uint32 *)mpDisplayCurrent->pixels + mpDisplayCurrentLine * mpDisplayCurrent->pitch;
      if (mDISPCTL_Flip)
         ambient_lynx_copy_line<uint32, true>(dst, mpRamPointer, mLynxAddr, mPalette, mColourMap);
      else
         ambient_lynx_copy_line<uint32, false>(dst, mpRamPointer, mLynxAddr, mPalette, mColourMap);
      break;
   }
   }
}

"""


# SuperGrafx: constant-priority VPC spans, with the original mixer pinned.
SGX_VPC_OLD = "static void MixVPC(const uint32 count, const uint16 *lb0, const uint16 *lb1, uint16_t *target)\n{\n   // Windowing disabled.\n   if (vpc.winwidths[0] <= 0x40 && vpc.winwidths[1] <= 0x40)\n   {\n      const uint8 pb = (vpc.priority[prio_select[0]] >> prio_shift[0]) & 0xF;\n\n      for (int x = 0; x < (int)count; x++)\n      {\n#include \"vpc_mix_inner.inc\"\n      }\n\n      //switch(pb & 0xF)\n      //{\n      // case 0x0: for(int x = 0; x < (int)count; x++)\n      //\t    {\n      //\t     #include \"vpc_mix_inner.inc\"\n      //\t    }\n      //\t    break;\n      //}\n   }\n   else\n      for (int x = 0; x < (int)count; x++)\n      {\n         int in_window = 0;\n\n         if (x < (vpc.winwidths[0] - 0x40))\n            in_window |= 1;\n\n         if (x < (vpc.winwidths[1] - 0x40))\n            in_window |= 2;\n\n         uint8 pb = (vpc.priority[prio_select[in_window]] >> prio_shift[in_window]) & 0xF;\n\n#include \"vpc_mix_inner.inc\"\n      }\n}\n"
SGX_VPC_NEW = "// Window membership changes at most twice on a scanline. Specialize the\n// original mixer for the constant priority nibble of each contiguous span.\ntemplate<unsigned pb>\nstatic inline void ambient_sgx_mix_span(int begin, int end,\n                                      const uint16 *lb0, const uint16 *lb1,\n                                      uint16_t *target)\n{\n   for (int x = begin; x < end; ++x)\n   {\n#include \"vpc_mix_inner.inc\"\n   }\n}\n\nstatic void MixVPC(const uint32 count, const uint16 *lb0, const uint16 *lb1, uint16_t *target)\n{\n   const int limit = (int)count;\n   const int edge0 = (int)vpc.winwidths[0] - 0x40;\n   const int edge1 = (int)vpc.winwidths[1] - 0x40;\n   int begin = 0;\n   while (begin < limit)\n   {\n      const bool in0 = begin < edge0;\n      const bool in1 = begin < edge1;\n      const unsigned region = (in0 ? 1u : 0u) | (in1 ? 2u : 0u);\n      int end = limit;\n      if (in0 && edge0 < end) end = edge0;\n      if (in1 && edge1 < end) end = edge1;\n      const unsigned pb = (vpc.priority[prio_select[region]] >> prio_shift[region]) & 0xF;\n      switch (pb)\n      {\n#define AMBIENT_SGX_VPC_CASE(n) case n: ambient_sgx_mix_span<n>(begin, end, lb0, lb1, target); break\n         AMBIENT_SGX_VPC_CASE(0);  AMBIENT_SGX_VPC_CASE(1);\n         AMBIENT_SGX_VPC_CASE(2);  AMBIENT_SGX_VPC_CASE(3);\n         AMBIENT_SGX_VPC_CASE(4);  AMBIENT_SGX_VPC_CASE(5);\n         AMBIENT_SGX_VPC_CASE(6);  AMBIENT_SGX_VPC_CASE(7);\n         AMBIENT_SGX_VPC_CASE(8);  AMBIENT_SGX_VPC_CASE(9);\n         AMBIENT_SGX_VPC_CASE(10); AMBIENT_SGX_VPC_CASE(11);\n         AMBIENT_SGX_VPC_CASE(12); AMBIENT_SGX_VPC_CASE(13);\n         AMBIENT_SGX_VPC_CASE(14); AMBIENT_SGX_VPC_CASE(15);\n#undef AMBIENT_SGX_VPC_CASE\n      }\n      begin = end;\n   }\n}\n"
SGX_VPC_INNER_OLD = "\n\t uint16 vdc2_pixel, vdc1_pixel;\n\n\t vdc2_pixel = vdc1_pixel = vce.color_table_cache[0];\n\n\t if(pb & 1)\n\t  vdc1_pixel = lb0[x];\n\n\t if(pb & 2)\n          vdc2_pixel = lb1[x];\n\n\t /* Dai MakaiMura uses setting 1, and expects VDC #2 sprites in front of VDC #1 background, but\n\t    behind VDC #1's sprites.\n\t  */\n\t switch(pb >> 2)\n\t {    \n\t  case 1:\n                //if((vdc2_pixel & (ALPHA_MASK << 2)) && !(vdc1_pixel & (ALPHA_MASK << 2)))\n                //        vdc1_pixel |= ALPHA_MASK;\n\t\tvdc1_pixel |= (((vdc2_pixel ^ vdc1_pixel) & vdc2_pixel) >> 2) & ALPHA_MASK;\n                break;\n\n\t  case 2:\n                //if((vdc1_pixel & (ALPHA_MASK << 2)) && !(vdc2_pixel & (ALPHA_MASK << 2)) && !(vdc2_pixel & ALPHA_MASK))\n                //        vdc1_pixel |= ALPHA_MASK;\n\t\t// TODO: Verify that this is correct logic.\n\t\t{\n\t\t const uint16 intermediate = ((vdc1_pixel ^ vdc2_pixel) & vdc1_pixel) >> 2;\n\t\t vdc1_pixel |= (intermediate ^ vdc2_pixel) & intermediate & ALPHA_MASK;\n\t\t}\n                break;\n\t }\n\n\tconst uint16 *cm16 = systemColorMap16[vce.CR >> 7];\n\tif (vdc1_pixel & ALPHA_MASK)\n\t target[x] = cm16[vdc2_pixel & 0x1ff];\n\telse\n     target[x] = cm16[vdc1_pixel & 0x1ff];\n"
SGX_VPC_INNER_NEW = "\n\t uint16 vdc2_pixel, vdc1_pixel;\n\n\t vdc2_pixel = vdc1_pixel = vce.color_table_cache[0];\n\n\t if(pb & 1)\n\t  vdc1_pixel = lb0[x];\n\n\t if(pb & 2)\n          vdc2_pixel = lb1[x];\n\n\t /* Dai MakaiMura uses setting 1, and expects VDC #2 sprites in front of VDC #1 background, but\n\t    behind VDC #1's sprites.\n\t  */\n\t switch(pb >> 2)\n\t {    \n\t  case 1:\n                //if((vdc2_pixel & (ALPHA_MASK << 2)) && !(vdc1_pixel & (ALPHA_MASK << 2)))\n                //        vdc1_pixel |= ALPHA_MASK;\n\t\tvdc1_pixel |= (((vdc2_pixel ^ vdc1_pixel) & vdc2_pixel) >> 2) & ALPHA_MASK;\n                break;\n\n\t  case 2:\n                //if((vdc1_pixel & (ALPHA_MASK << 2)) && !(vdc2_pixel & (ALPHA_MASK << 2)) && !(vdc2_pixel & ALPHA_MASK))\n                //        vdc1_pixel |= ALPHA_MASK;\n\t\t// TODO: Verify that this is correct logic.\n\t\t{\n\t\t const uint16 intermediate = ((vdc1_pixel ^ vdc2_pixel) & vdc1_pixel) >> 2;\n\t\t vdc1_pixel |= (intermediate ^ vdc2_pixel) & intermediate & ALPHA_MASK;\n\t\t}\n                break;\n          default:\n                break;\n\t }\n\n\tconst uint16 *cm16 = systemColorMap16[vce.CR >> 7];\n\tif (vdc1_pixel & ALPHA_MASK)\n\t target[x] = cm16[vdc2_pixel & 0x1ff];\n\telse\n     target[x] = cm16[vdc1_pixel & 0x1ff];\n"


# SuperGrafx: NEON for initialized, fully visible non-collision sprite spans.
SGX_SPRITE_HEADER_OLD = "static const unsigned int spr_hpmask = 0x8000; // High priority bit mask\n"
SGX_SPRITE_HEADER_NEW = "static const unsigned int spr_hpmask = 0x8000; // High priority bit mask\n\n#if defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_SGX_NEON 1\n#endif\n\n#ifdef AMBIENT_SGX_NEON\n/* Only fully visible spans have initialized destination pixels. Keep the\n * clipped/guard and sprite-zero collision paths in their original loops. */\nstatic INLINE bool ambient_sgx_visible_sprite(int32 pos, int32 end)\n{\n   return pos >= 0 && end >= 16 && pos <= end - 16;\n}\n\nstatic INLINE void ambient_sgx_blend_sprite(uint16 *dst, const uint8 *src,\n                                          uint32 prio, bool forward)\n{\n   uint8x16_t pixels = vld1q_u8(src);\n   if (!forward)\n   {\n      pixels = vrev64q_u8(pixels);\n      pixels = vextq_u8(pixels, pixels, 8);\n   }\n   const uint16x8_t lo = vmovl_u8(vget_low_u8(pixels));\n   const uint16x8_t hi = vmovl_u8(vget_high_u8(pixels));\n   const uint16x8_t mask = vdupq_n_u16((uint16)prio);\n   const uint16x8_t zero = vdupq_n_u16(0);\n   vst1q_u16(dst, vbslq_u16(vceqq_u16(lo, zero), vld1q_u16(dst), vorrq_u16(lo, mask)));\n   vst1q_u16(dst + 8, vbslq_u16(vceqq_u16(hi, zero), vld1q_u16(dst + 8), vorrq_u16(hi, mask)));\n}\n#endif\n"
SGX_SPRITE_LOOP_OLD = "      else // No sprite0 hit:\n      {\n         const uint8 *pix_source = vdc->spr_tile_cache[SpriteList[i].no][SpriteList[i].sub_y];\n\n         int32 inc = -1;\n         int32 pos  = 15;\n\n         if (SpriteList[i].flags & SPRF_HFLIP)\n         {\n            inc = 1;\n            pos  = 0;\n         }\n\n         // x must be signed, for \"pos + x\" to not be promoted to unsigned, which will cause a stack overflow.\n         {\n            for (int32 x = 0; x < 16; x++, pos += inc)\n            {\n               const uint32 raw_pixel = pix_source[pos];\n               if (raw_pixel)\n                  dest_pix[x] = raw_pixel | prio_or;\n            }\n         }\n\n      } // End no sprite0 hit\n"
SGX_SPRITE_LOOP_NEW = "      else // No sprite0 hit:\n      {\n         const uint8 *pix_source = vdc->spr_tile_cache[SpriteList[i].no][SpriteList[i].sub_y];\n\n#ifdef AMBIENT_SGX_NEON\n         // Check the screen position before the scalar source cursor shadows it.\n         if (ambient_sgx_visible_sprite(pos, end))\n         {\n            ambient_sgx_blend_sprite(dest_pix, pix_source, prio_or,\n                                     (SpriteList[i].flags & SPRF_HFLIP) != 0);\n            continue;\n         }\n#endif\n         int32 inc = -1;\n         int32 pos  = 15;\n\n         if (SpriteList[i].flags & SPRF_HFLIP)\n         {\n            inc = 1;\n            pos  = 0;\n         }\n\n         // x must be signed, for \"pos + x\" to not be promoted to unsigned, which will cause a stack overflow.\n         {\n            for (int32 x = 0; x < 16; x++, pos += inc)\n            {\n               const uint32 raw_pixel = pix_source[pos];\n               if (raw_pixel)\n                  dest_pix[x] = raw_pixel | prio_or;\n            }\n         }\n\n      } // End no sprite0 hit\n"


# PCE/SuperGrafx: copy the sprite attribute table in at most two VRAM spans.
PCE_SAT_DMA_OLD = "static INLINE void DoSATDMA(vdc_t *vdc)\n{\n   unsigned i;\n   for(i = 0; i < 256; i++)\n      vdc->SAT[i] = vdc->VRAM[(vdc->SATB + i) & 0xFFFF];\n\n   RebuildSATCache(vdc);\n}\n"
PCE_SAT_DMA_NEW = "static INLINE void DoSATDMA(vdc_t *vdc)\n{\n   // SATB is a 16-bit address, and the backing VRAM has 65536 words.\n   // Preserve the original wrap at 0xffff, including the unmapped half.\n   const unsigned start = vdc->SATB;\n   if (start <= 0x10000u - 256u)\n      __builtin_memcpy(vdc->SAT, vdc->VRAM + start, sizeof(vdc->SAT));\n   else\n   {\n      const unsigned first = 0x10000u - start;\n      __builtin_memcpy(vdc->SAT, vdc->VRAM + start, first * sizeof(vdc->SAT[0]));\n      __builtin_memcpy(vdc->SAT + first, vdc->VRAM, (256u - first) * sizeof(vdc->SAT[0]));\n   }\n\n   RebuildSATCache(vdc);\n}\n"
SGX_SAT_DMA_OLD = "static INLINE void DoSATDMA(vdc_t *vdc)\n{\n   if (vdc->SATB > (VRAM_Size - 0x100))\n      VDC_UNDEFINED(\"Unmapped VRAM SATB DMA read\");\n\n   for (int i = 0; i < 256; i++)\n      vdc->SAT[i] = vdc->VRAM[(vdc->SATB + i) & 0xFFFF];\n\n   RebuildSATCache(vdc);\n}\n"
SGX_SAT_DMA_NEW = "static INLINE void DoSATDMA(vdc_t *vdc)\n{\n   if (vdc->SATB > (VRAM_Size - 0x100))\n      VDC_UNDEFINED(\"Unmapped VRAM SATB DMA read\");\n\n   // SATB is a 16-bit address, and the backing VRAM has 65536 words.\n   // Preserve the original wrap at 0xffff, including the unmapped half.\n   const unsigned start = vdc->SATB;\n   if (start <= 0x10000u - 256u)\n      __builtin_memcpy(vdc->SAT, vdc->VRAM + start, sizeof(vdc->SAT));\n   else\n   {\n      const unsigned first = 0x10000u - start;\n      __builtin_memcpy(vdc->SAT, vdc->VRAM + start, first * sizeof(vdc->SAT[0]));\n      __builtin_memcpy(vdc->SAT + first, vdc->VRAM, (256u - first) * sizeof(vdc->SAT[0]));\n   }\n\n   RebuildSATCache(vdc);\n}\n"


# WonderSwan: compact planar lookup and packed tile-row cache updates.
WSWAN_TCACHE_TABLE_OLD = "static uint8\ttiles[256][256][2][8];\n"
WSWAN_TCACHE_TABLE_NEW = "static uint64 ambient_ws_plane[256];\n"
WSWAN_TCACHE_OLD = "void wsMakeTiles(void)\n{\n   int\tx,y,b0,b1,b2,b3,b4,b5,b6,b7;\n   for(x=0;x<256;x++)\n      for(y=0;y<256;y++)\n      {\n         b0=(x&128)>>7;b1=(x&64)>>6;b2=(x&32)>>5;b3=(x&16)>>4;b4=(x&8)>>3;b5=(x&4)>>2;b6=(x&2)>>1;b7=(x&1);\n         b0|=(y&128)>>6;b1|=(y&64)>>5;b2|=(y&32)>>4;b3|=(y&16)>>3;b4|=(y&8)>>2;b5|=(y&4)>>1;b6|=(y&2);b7|=(y&1)<<1;\n         tiles[x][y][0][0]=b0;\n         tiles[x][y][0][1]=b1;\n         tiles[x][y][0][2]=b2;\n         tiles[x][y][0][3]=b3;\n         tiles[x][y][0][4]=b4;\n         tiles[x][y][0][5]=b5;\n         tiles[x][y][0][6]=b6;\n         tiles[x][y][0][7]=b7;\n         tiles[x][y][1][0]=b7;\n         tiles[x][y][1][1]=b6;\n         tiles[x][y][1][2]=b5;\n         tiles[x][y][1][3]=b4;\n         tiles[x][y][1][4]=b3;\n         tiles[x][y][1][5]=b2;\n         tiles[x][y][1][6]=b1;\n         tiles[x][y][1][7]=b0;\n      }\n}\n\nvoid wsGetTile(uint32 number,uint32 line,int flipv,int fliph,int bank)\n{\n   uint32\t\tt_adr,t_index,i;\n   uint8\t\tbyte0,byte1,byte2,byte3;\n\n   if((!bank)||(!(wsVMode &0x07)))\n   {\n#ifdef TCACHE_OFF\n      wsTCacheUpdate[number]=false;\n#endif\n\n      if(!wsTCacheUpdate[number])\n      {\n         wsTCacheUpdate[number]=true;\n         switch(wsVMode)\n         {\n            case 7:\n               t_adr=0x4000+(number<<5);\n               t_index=number<<6;\n               for(i=0;i<8;i++)\n               {\n                  byte0=wsRAM[t_adr++];\n                  byte1=wsRAM[t_adr++];\n                  byte2=wsRAM[t_adr++];\n                  byte3=wsRAM[t_adr++];\n                  wsTCache[t_index]=byte0>>4;\n                  wsTCacheFlipped[t_index++]=byte3&15;\n                  wsTCache[t_index]=byte0&15;\n                  wsTCacheFlipped[t_index++]=byte3>>4;\n                  wsTCache[t_index]=byte1>>4;\n                  wsTCacheFlipped[t_index++]=byte2&15;\n                  wsTCache[t_index]=byte1&15;\n                  wsTCacheFlipped[t_index++]=byte2>>4;\n                  wsTCache[t_index]=byte2>>4;\n                  wsTCacheFlipped[t_index++]=byte1&15;\n                  wsTCache[t_index]=byte2&15;\n                  wsTCacheFlipped[t_index++]=byte1>>4;\n                  wsTCache[t_index]=byte3>>4;\n                  wsTCacheFlipped[t_index++]=byte0&15;\n                  wsTCache[t_index]=byte3&15;\n                  wsTCacheFlipped[t_index++]=byte0>>4;\n               }\n               break;\n\n            case 6:\n               t_adr=0x4000+(number<<5);\n               t_index=number<<6;\n               for(i=0;i<8;i++)\n               {\n                  byte0=wsRAM[t_adr++];\n                  byte1=wsRAM[t_adr++];\n                  byte2=wsRAM[t_adr++];\n                  byte3=wsRAM[t_adr++];\n                  wsTCache[t_index]=((byte0>>7)&1)|(((byte1>>7)&1)<<1)|(((byte2>>7)&1)<<2)|(((byte3>>7)&1)<<3);\n                  wsTCacheFlipped[t_index++]=((byte0)&1)|(((byte1)&1)<<1)|(((byte2)&1)<<2)|(((byte3)&1)<<3);\n                  wsTCache[t_index]=((byte0>>6)&1)|(((byte1>>6)&1)<<1)|(((byte2>>6)&1)<<2)|(((byte3>>6)&1)<<3);\n                  wsTCacheFlipped[t_index++]=((byte0>>1)&1)|(((byte1>>1)&1)<<1)|(((byte2>>1)&1)<<2)|(((byte3>>1)&1)<<3);\n                  wsTCache[t_index]=((byte0>>5)&1)|(((byte1>>5)&1)<<1)|(((byte2>>5)&1)<<2)|(((byte3>>5)&1)<<3);\n                  wsTCacheFlipped[t_index++]=((byte0>>2)&1)|(((byte1>>2)&1)<<1)|(((byte2>>2)&1)<<2)|(((byte3>>2)&1)<<3);\n                  wsTCache[t_index]=((byte0>>4)&1)|(((byte1>>4)&1)<<1)|(((byte2>>4)&1)<<2)|(((byte3>>4)&1)<<3);\n                  wsTCacheFlipped[t_index++]=((byte0>>3)&1)|(((byte1>>3)&1)<<1)|(((byte2>>3)&1)<<2)|(((byte3>>3)&1)<<3);\n                  wsTCache[t_index]=((byte0>>3)&1)|(((byte1>>3)&1)<<1)|(((byte2>>3)&1)<<2)|(((byte3>>3)&1)<<3);\n                  wsTCacheFlipped[t_index++]=((byte0>>4)&1)|(((byte1>>4)&1)<<1)|(((byte2>>4)&1)<<2)|(((byte3>>4)&1)<<3);\n                  wsTCache[t_index]=((byte0>>2)&1)|(((byte1>>2)&1)<<1)|(((byte2>>2)&1)<<2)|(((byte3>>2)&1)<<3);\n                  wsTCacheFlipped[t_index++]=((byte0>>5)&1)|(((byte1>>5)&1)<<1)|(((byte2>>5)&1)<<2)|(((byte3>>5)&1)<<3);\n                  wsTCache[t_index]=((byte0>>1)&1)|(((byte1>>1)&1)<<1)|(((byte2>>1)&1)<<2)|(((byte3>>1)&1)<<3);\n                  wsTCacheFlipped[t_index++]=((byte0>>6)&1)|(((byte1>>6)&1)<<1)|(((byte2>>6)&1)<<2)|(((byte3>>6)&1)<<3);\n                  wsTCache[t_index]=((byte0)&1)|(((byte1)&1)<<1)|(((byte2)&1)<<2)|(((byte3)&1)<<3);\n                  wsTCacheFlipped[t_index++]=((byte0>>7)&1)|(((byte1>>7)&1)<<1)|(((byte2>>7)&1)<<2)|(((byte3>>7)&1)<<3);\n               }\n               break;\n\n            default:\n               t_adr=0x2000+(number<<4);\n               t_index=number<<6;\n               for(i=0;i<8;i++)\n               {\n                  byte0=wsRAM[t_adr++];\n                  byte1=wsRAM[t_adr++];\n                  wsTCache[t_index]=tiles[byte0][byte1][0][0];\n                  wsTCacheFlipped[t_index++]=tiles[byte0][byte1][1][0];\n                  wsTCache[t_index]=tiles[byte0][byte1][0][1];\n                  wsTCacheFlipped[t_index++]=tiles[byte0][byte1][1][1];\n                  wsTCache[t_index]=tiles[byte0][byte1][0][2];\n                  wsTCacheFlipped[t_index++]=tiles[byte0][byte1][1][2];\n                  wsTCache[t_index]=tiles[byte0][byte1][0][3];\n                  wsTCacheFlipped[t_index++]=tiles[byte0][byte1][1][3];\n                  wsTCache[t_index]=tiles[byte0][byte1][0][4];\n                  wsTCacheFlipped[t_index++]=tiles[byte0][byte1][1][4];\n                  wsTCache[t_index]=tiles[byte0][byte1][0][5];\n                  wsTCacheFlipped[t_index++]=tiles[byte0][byte1][1][5];\n                  wsTCache[t_index]=tiles[byte0][byte1][0][6];\n                  wsTCacheFlipped[t_index++]=tiles[byte0][byte1][1][6];\n                  wsTCache[t_index]=tiles[byte0][byte1][0][7];\n                  wsTCacheFlipped[t_index++]=tiles[byte0][byte1][1][7];\n               }\n         }\n      }\n      if(flipv)\n         line=7-line;\n      if(fliph)\n         memcpy(&wsTileRow[0],&wsTCacheFlipped[(number<<6)|(line<<3)],8);\n      else\n         memcpy(&wsTileRow[0],&wsTCache[(number<<6)|(line<<3)],8);\n   }\n   else\n   {\n\n#ifdef TCACHE_OFF\n      wsTCacheUpdate2[number]=false;\n#endif\n\n      if(!wsTCacheUpdate2[number])\n      {\n         wsTCacheUpdate2[number]=true;\n         switch(wsVMode)\n         {\n            case 7:\n               t_adr=0x8000+(number<<5);\n               t_index=number<<6;\n               for(i=0;i<8;i++)\n               {\n                  byte0=wsRAM[t_adr++];\n                  byte1=wsRAM[t_adr++];\n                  byte2=wsRAM[t_adr++];\n                  byte3=wsRAM[t_adr++];\n                  wsTCache2[t_index]=byte0>>4;\n                  wsTCacheFlipped2[t_index++]=byte3&15;\n                  wsTCache2[t_index]=byte0&15;\n                  wsTCacheFlipped2[t_index++]=byte3>>4;\n                  wsTCache2[t_index]=byte1>>4;\n                  wsTCacheFlipped2[t_index++]=byte2&15;\n                  wsTCache2[t_index]=byte1&15;\n                  wsTCacheFlipped2[t_index++]=byte2>>4;\n                  wsTCache2[t_index]=byte2>>4;\n                  wsTCacheFlipped2[t_index++]=byte1&15;\n                  wsTCache2[t_index]=byte2&15;\n                  wsTCacheFlipped2[t_index++]=byte1>>4;\n                  wsTCache2[t_index]=byte3>>4;\n                  wsTCacheFlipped2[t_index++]=byte0&15;\n                  wsTCache2[t_index]=byte3&15;\n                  wsTCacheFlipped2[t_index++]=byte0>>4;\n               }\n               break;\n            case 6:\n               t_adr=0x8000+(number<<5);\n               t_index=number<<6;\n               for(i=0;i<8;i++)\n               {\n                  byte0=wsRAM[t_adr++];\n                  byte1=wsRAM[t_adr++];\n                  byte2=wsRAM[t_adr++];\n                  byte3=wsRAM[t_adr++];\n                  wsTCache2[t_index]=((byte0>>7)&1)|(((byte1>>7)&1)<<1)|(((byte2>>7)&1)<<2)|(((byte3>>7)&1)<<3);\n                  wsTCacheFlipped2[t_index++]=((byte0)&1)|(((byte1)&1)<<1)|(((byte2)&1)<<2)|(((byte3)&1)<<3);\n                  wsTCache2[t_index]=((byte0>>6)&1)|(((byte1>>6)&1)<<1)|(((byte2>>6)&1)<<2)|(((byte3>>6)&1)<<3);\n                  wsTCacheFlipped2[t_index++]=((byte0>>1)&1)|(((byte1>>1)&1)<<1)|(((byte2>>1)&1)<<2)|(((byte3>>1)&1)<<3);\n                  wsTCache2[t_index]=((byte0>>5)&1)|(((byte1>>5)&1)<<1)|(((byte2>>5)&1)<<2)|(((byte3>>5)&1)<<3);\n                  wsTCacheFlipped2[t_index++]=((byte0>>2)&1)|(((byte1>>2)&1)<<1)|(((byte2>>2)&1)<<2)|(((byte3>>2)&1)<<3);\n                  wsTCache2[t_index]=((byte0>>4)&1)|(((byte1>>4)&1)<<1)|(((byte2>>4)&1)<<2)|(((byte3>>4)&1)<<3);\n                  wsTCacheFlipped2[t_index++]=((byte0>>3)&1)|(((byte1>>3)&1)<<1)|(((byte2>>3)&1)<<2)|(((byte3>>3)&1)<<3);\n                  wsTCache2[t_index]=((byte0>>3)&1)|(((byte1>>3)&1)<<1)|(((byte2>>3)&1)<<2)|(((byte3>>3)&1)<<3);\n                  wsTCacheFlipped2[t_index++]=((byte0>>4)&1)|(((byte1>>4)&1)<<1)|(((byte2>>4)&1)<<2)|(((byte3>>4)&1)<<3);\n                  wsTCache2[t_index]=((byte0>>2)&1)|(((byte1>>2)&1)<<1)|(((byte2>>2)&1)<<2)|(((byte3>>2)&1)<<3);\n                  wsTCacheFlipped2[t_index++]=((byte0>>5)&1)|(((byte1>>5)&1)<<1)|(((byte2>>5)&1)<<2)|(((byte3>>5)&1)<<3);\n                  wsTCache2[t_index]=((byte0>>1)&1)|(((byte1>>1)&1)<<1)|(((byte2>>1)&1)<<2)|(((byte3>>1)&1)<<3);\n                  wsTCacheFlipped2[t_index++]=((byte0>>6)&1)|(((byte1>>6)&1)<<1)|(((byte2>>6)&1)<<2)|(((byte3>>6)&1)<<3);\n                  wsTCache2[t_index]=((byte0)&1)|(((byte1)&1)<<1)|(((byte2)&1)<<2)|(((byte3)&1)<<3);\n                  wsTCacheFlipped2[t_index++]=((byte0>>7)&1)|(((byte1>>7)&1)<<1)|(((byte2>>7)&1)<<2)|(((byte3>>7)&1)<<3);\n               }\n               break;\n            default:\n               t_adr=0x4000+(number<<4);\n               t_index=number<<6;\n               for(i=0;i<8;i++)\n               {\n                  byte0=wsRAM[t_adr++];\n                  byte1=wsRAM[t_adr++];\n                  wsTCache2[t_index]=tiles[byte0][byte1][0][0];\n                  wsTCacheFlipped2[t_index++]=tiles[byte0][byte1][1][0];\n                  wsTCache2[t_index]=tiles[byte0][byte1][0][1];\n                  wsTCacheFlipped2[t_index++]=tiles[byte0][byte1][1][1];\n                  wsTCache2[t_index]=tiles[byte0][byte1][0][2];\n                  wsTCacheFlipped2[t_index++]=tiles[byte0][byte1][1][2];\n                  wsTCache2[t_index]=tiles[byte0][byte1][0][3];\n                  wsTCacheFlipped2[t_index++]=tiles[byte0][byte1][1][3];\n                  wsTCache2[t_index]=tiles[byte0][byte1][0][4];\n                  wsTCacheFlipped2[t_index++]=tiles[byte0][byte1][1][4];\n                  wsTCache2[t_index]=tiles[byte0][byte1][0][5];\n                  wsTCacheFlipped2[t_index++]=tiles[byte0][byte1][1][5];\n                  wsTCache2[t_index]=tiles[byte0][byte1][0][6];\n                  wsTCacheFlipped2[t_index++]=tiles[byte0][byte1][1][6];\n                  wsTCache2[t_index]=tiles[byte0][byte1][0][7];\n                  wsTCacheFlipped2[t_index++]=tiles[byte0][byte1][1][7];\n               }\n         }\t\n      }\n      if(flipv)\n         line=7-line;\n      if(fliph)\n         memcpy(&wsTileRow[0],&wsTCacheFlipped2[(number<<6)|(line<<3)],8);\n      else\n         memcpy(&wsTileRow[0],&wsTCache2[(number<<6)|(line<<3)],8);\n   }\n}\n"
WSWAN_TCACHE_NEW = "void wsMakeTiles(void)\n{\n   /* One bitplane per entry instead of all 65536 plane pairs. */\n   unsigned x, bit;\n   for (x = 0; x < 256; ++x)\n   {\n      uint64 row = 0;\n      for (bit = 0; bit < 8; ++bit)\n         row |= (uint64)((x >> (7 - bit)) & 1u) << (bit * 8);\n      ambient_ws_plane[x] = row;\n   }\n}\n\nstatic inline void ambient_ws_store_row(uint8 *normal, uint8 *flipped, uint64 row)\n{\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\n   const uint64 reverse = __builtin_bswap64(row);\n   memcpy(normal, &row, sizeof(row));\n   memcpy(flipped, &reverse, sizeof(reverse));\n#elif defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_BIG_ENDIAN__\n   const uint64 reverse = __builtin_bswap64(row);\n   memcpy(normal, &reverse, sizeof(reverse));\n   memcpy(flipped, &row, sizeof(row));\n#else\n   unsigned i;\n   for (i = 0; i < 8; ++i)\n   {\n      normal[i] = (uint8)(row >> (8 * i));\n      flipped[7 - i] = normal[i];\n   }\n#endif\n}\n\nstatic inline uint64 ambient_ws_packed_row(const uint8 *src)\n{\n   uint64 row = (uint32)src[0] | ((uint32)src[1] << 8) |\n                ((uint32)src[2] << 16) | ((uint32)src[3] << 24);\n   row = (row | (row << 16)) & 0x0000ffff0000ffffULL;\n   row = (row | (row << 8)) & 0x00ff00ff00ff00ffULL;\n   return ((row >> 4) & 0x000f000f000f000fULL) |\n          ((row & 0x000f000f000f000fULL) << 8);\n}\n\n/* Keep cache hits in the small public function. Only dirty tiles enter\n * this decoder; no repeated address selection on the common hit path. */\nstatic void NO_INLINE ambient_ws_decode_tile(uint32 number, bool second,\n                                             uint8 *normal, uint8 *flipped)\n{\n   unsigned y;\n   const uint8 *src;\n   switch (wsVMode)\n   {\n      case 7:\n         src = wsRAM + (second ? 0x8000 : 0x4000) + (number << 5);\n         for (y = 0; y < 64; y += 8, src += 4)\n            ambient_ws_store_row(normal + y, flipped + y,\n                                 ambient_ws_packed_row(src));\n         break;\n      case 6:\n         src = wsRAM + (second ? 0x8000 : 0x4000) + (number << 5);\n         for (y = 0; y < 64; y += 8, src += 4)\n         {\n            const uint64 row = ambient_ws_plane[src[0]] |\n                               (ambient_ws_plane[src[1]] << 1) |\n                               (ambient_ws_plane[src[2]] << 2) |\n                               (ambient_ws_plane[src[3]] << 3);\n            ambient_ws_store_row(normal + y, flipped + y, row);\n         }\n         break;\n      default:\n         src = wsRAM + (second ? 0x4000 : 0x2000) + (number << 4);\n         for (y = 0; y < 64; y += 8, src += 2)\n         {\n            const uint64 row = ambient_ws_plane[src[0]] |\n                               (ambient_ws_plane[src[1]] << 1);\n            ambient_ws_store_row(normal + y, flipped + y, row);\n         }\n         break;\n   }\n}\n\nvoid wsGetTile(uint32 number,uint32 line,int flipv,int fliph,int bank)\n{\n   const uint32 index = number << 6;\n   if (!bank || !(wsVMode & 7))\n   {\n#ifdef TCACHE_OFF\n      wsTCacheUpdate[number] = false;\n#endif\n      if (!wsTCacheUpdate[number])\n      {\n         wsTCacheUpdate[number] = true;\n         ambient_ws_decode_tile(number, false, wsTCache + index, wsTCacheFlipped + index);\n      }\n      if (flipv)\n         line = 7 - line;\n      if (fliph)\n         memcpy(wsTileRow, wsTCacheFlipped + (index | (line << 3)), 8);\n      else\n         memcpy(wsTileRow, wsTCache + (index | (line << 3)), 8);\n   }\n   else\n   {\n#ifdef TCACHE_OFF\n      wsTCacheUpdate2[number] = false;\n#endif\n      if (!wsTCacheUpdate2[number])\n      {\n         wsTCacheUpdate2[number] = true;\n         ambient_ws_decode_tile(number, true, wsTCache2 + index, wsTCacheFlipped2 + index);\n      }\n      if (flipv)\n         line = 7 - line;\n      if (fliph)\n         memcpy(wsTileRow, wsTCacheFlipped2 + (index | (line << 3)), 8);\n      else\n         memcpy(wsTileRow, wsTCache2 + (index | (line << 3)), 8);\n   }\n}\n"


# WonderSwan: eight-pixel color BG/FG composition, preserving priority and windows.
WSWAN_COLOR_HEAD_OLD = "void wsScanline(uint16 *target, int depth)\n"
WSWAN_COLOR_HEAD_NEW = "#if defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_WS_TILE_NEON 1\n#endif\n\n/* The color scanline buffers are initialized before drawing. Blend eight\n * tile pixels at once, keeping the foreground marker and palette paired. */\nstatic inline void ambient_ws_color_tile(uint8 *pixels, uint8 *palettes,\n      const uint8 *row, const bool *window, uint8 palette,\n      bool transparent, uint8 foreground)\n{\n   if (!window && !transparent && !foreground)\n   {\n      memcpy(pixels, row, 8);\n      memset(palettes, palette, 8);\n      return;\n   }\n#ifdef AMBIENT_WS_TILE_NEON\n   if (sizeof(bool) == 1)\n   {\n      const uint8x8_t color = vld1_u8(row);\n      uint8x8_t mask = transparent ? vtst_u8(color, color) : vdup_n_u8(255);\n      if (window)\n      {\n         const uint8x8_t allowed = vld1_u8((const uint8 *)window);\n         mask = vand_u8(mask, vtst_u8(allowed, allowed));\n      }\n      vst1_u8(pixels, vbsl_u8(mask, vorr_u8(color, vdup_n_u8(foreground)),\n                              vld1_u8(pixels)));\n      vst1_u8(palettes, vbsl_u8(mask, vdup_n_u8(palette), vld1_u8(palettes)));\n      return;\n   }\n#endif\n   for (unsigned x = 0; x < 8; ++x)\n      if ((!transparent || row[x]) && (!window || window[x]))\n      {\n         pixels[x] = row[x] | foreground;\n         palettes[x] = palette;\n      }\n}\n\nvoid wsScanline(uint16 *target, int depth)\n"
WSWAN_COLOR_BG_OLD = "         if(wsVMode)\n         {\n            if(wsVMode & 0x2)\n            {\n               int x;\n               for(x = 0; x < 8; x++)\n                  if(wsTileRow[x])\n                  {\n                     b_bg[adrbuf + x] = wsTileRow[x];\n                     b_bg_pal[adrbuf + x] = palette;\n                  }\n            }\n            else\n            {\n               int x;\n               for(x = 0; x < 8; x++)\n                  if(wsTileRow[x] || !(palette & 0x4))\n                  {\n                     b_bg[adrbuf + x] = wsTileRow[x];\n                     b_bg_pal[adrbuf + x] = palette;\n                  }\n            }\n         }\n"
WSWAN_COLOR_BG_NEW = "         if(wsVMode)\n         {\n            ambient_ws_color_tile(b_bg + adrbuf, b_bg_pal + adrbuf, wsTileRow,\n                  NULL, (uint8)palette, (wsVMode & 2) || (palette & 4), 0);\n         }\n"
WSWAN_COLOR_FG_OLD = "         if(wsVMode)\n         {\n            if(wsVMode & 0x2)\n            {\n               int x;\n               for(x = 0; x < 8; x++)\n               {\n                  if(wsTileRow[x] && in_window[adrbuf + x])\n                  {\n                     b_bg[adrbuf + x] = wsTileRow[x] | 0x10;\n                     b_bg_pal[adrbuf + x] = palette;\n                  }\n               }\n            }\n            else\n            {\n               int x;\n               for(x = 0; x < 8; x++)\n               {\n                  if((wsTileRow[x] || !(palette & 0x4)) && in_window[adrbuf + x])\n                  {\n                     b_bg[adrbuf + x] = wsTileRow[x] | 0x10;\n                     b_bg_pal[adrbuf + x] = palette;\n                  }\n               }\n            }\n         }\n"
WSWAN_COLOR_FG_NEW = "         if(wsVMode)\n         {\n            ambient_ws_color_tile(b_bg + adrbuf, b_bg_pal + adrbuf, wsTileRow,\n                  in_window + adrbuf, (uint8)palette,\n                  (wsVMode & 2) || (palette & 4), 0x10);\n         }\n"


# WonderSwan: fill the visible outside-window spans without per-pixel comparisons.
WSWAN_WINDOW_OLD = "      if(windowtype)\n      {\n         memset(in_window, 0, sizeof(in_window));\n\n         if(windowtype == 0x20) /* Display FG only inside window */\n         {\n            if((wsLine >= FGy0) && (wsLine <= FGy1))\n               for(j = FGx0; j <= FGx1 && j < 224; j++)\n                  in_window[7 + j] = 1;\n         }\n         else if(windowtype == 0x30) /* Display FG only outside window */\n         {\n            for(j = 0; j < 224; j++)\n            {\n               if(!(j >= FGx0 && j <= FGx1) || !((wsLine >= FGy0) && (wsLine <= FGy1)))\n                  in_window[7 + j] = 1;\n            }\n         }\n      }\n      else\n         memset(in_window, 1, sizeof(in_window));\n"
WSWAN_WINDOW_NEW = "      if(windowtype)\n      {\n         memset(in_window, 0, sizeof(in_window));\n\n         if(windowtype == 0x20) /* Display FG only inside window */\n         {\n            if((wsLine >= FGy0) && (wsLine <= FGy1))\n               for(j = FGx0; j <= FGx1 && j < 224; j++)\n                  in_window[7 + j] = 1;\n         }\n         else if(windowtype == 0x30) /* Display FG only outside window */\n         {\n            const unsigned left = FGx0;\n            const unsigned right = FGx1 < 224 ? (unsigned)FGx1 + 1 : 224;\n            if(wsLine >= FGy0 && wsLine <= FGy1 && left < right)\n            {\n               memset(in_window + 7, 1, left * sizeof(*in_window));\n               memset(in_window + 7 + right, 1, (224 - right) * sizeof(*in_window));\n            }\n            else\n               memset(in_window + 7, 1, 224 * sizeof(*in_window));\n         }\n      }\n      else\n         memset(in_window, 1, sizeof(in_window));\n"


# WonderSwan: NEON color sprite priority and window composition.
WSWAN_SPRITE_HEAD_OLD = "static uint32 wsMonoPal[16][4];\n"
WSWAN_SPRITE_HEAD_NEW = "#if defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_WS_SPRITE_NEON 1\n#endif\n\n/* Sprite pixels retain the existing FG marker even when they take priority. */\nstatic inline void ambient_ws_color_sprite(uint8 *pixels, uint8 *palettes,\n      const uint8 *row, const bool *window, uint8 palette,\n      bool transparent, bool high_priority, bool outside)\n{\n#ifdef AMBIENT_WS_SPRITE_NEON\n   if (sizeof(bool) == 1)\n   {\n      const uint8x8_t color = vld1_u8(row);\n      const uint8x8_t previous = vld1_u8(pixels);\n      const uint8x8_t fg = vand_u8(previous, vdup_n_u8(0x10));\n      uint8x8_t mask = transparent ? vtst_u8(color, color) : vdup_n_u8(255);\n      if (!high_priority)\n         mask = vand_u8(mask, vmvn_u8(vtst_u8(fg, fg)));\n      if (window)\n      {\n         const uint8x8_t w = vld1_u8((const uint8 *)window);\n         const uint8x8_t allowed = vtst_u8(w, w);\n         mask = vand_u8(mask, outside ? vmvn_u8(allowed) : allowed);\n      }\n      vst1_u8(pixels, vbsl_u8(mask, vorr_u8(color, fg), previous));\n      vst1_u8(palettes, vbsl_u8(mask, vdup_n_u8(palette), vld1_u8(palettes)));\n      return;\n   }\n#endif\n   for (unsigned x = 0; x < 8; ++x)\n      if ((!transparent || row[x]) && (high_priority || !(pixels[x] & 0x10)) &&\n          (!window || window[x] != outside))\n      {\n         pixels[x] = row[x] | (pixels[x] & 0x10);\n         palettes[x] = palette;\n      }\n}\n\nstatic uint32 wsMonoPal[16][4];\n"
WSWAN_SPRITE_OLD = "            if(wsVMode)\n            {\n               if(wsVMode & 0x2)\n               {\n                  int x;\n                  for(x = 0; x < 8; x++)\n                     if(wsTileRow[x])\n                     {\n                        if((as & 0x20) || !(b_bg[xs + x + 7] & 0x10))\n                        {\n                           bool drawthis = 0;\n\n                           if(!(DispControl & 0x08)) \n                              drawthis = true;\n                           else if((as & 0x10) && !in_window[7 + xs + x])\n                              drawthis = true;\n                           else if(!(as & 0x10) && in_window[7 + xs + x])\n                              drawthis = true;\n\n                           if(drawthis)\n                           {\n                              b_bg[xs + x + 7] = wsTileRow[x] | (b_bg[xs + x + 7] & 0x10);\n                              b_bg_pal[xs + x + 7] = 8 + palette;\n                           }\n                        }\n                     }\n               }\n               else\n               {\n                  int x;\n                  for(x = 0; x < 8; x++)\n                     if(wsTileRow[x] || !(palette & 0x4))\n                     {\n                        if((as & 0x20) || !(b_bg[xs + x + 7] & 0x10))\n                        {\n                           bool drawthis = 0;\n\n                           if(!(DispControl & 0x08))\n                              drawthis = true;\n                           else if((as & 0x10) && !in_window[7 + xs + x])\n                              drawthis = true;\n                           else if(!(as & 0x10) && in_window[7 + xs + x])\n                              drawthis = true;\n\n                           if(drawthis)\n                           {\n                              b_bg[xs + x + 7] = wsTileRow[x] | (b_bg[xs + x + 7] & 0x10);\n                              b_bg_pal[xs + x + 7] = 8 + palette;\n                           }\n                        }\n                     }\n\n               }\n\n            }\n"
WSWAN_SPRITE_NEW = "            if(wsVMode)\n            {\n               ambient_ws_color_sprite(b_bg + xs + 7, b_bg_pal + xs + 7, wsTileRow,\n                     (DispControl & 8) ? in_window + xs + 7 : NULL, (uint8)(8 + palette),\n                     (wsVMode & 2) || (palette & 4), (as & 0x20) != 0, (as & 0x10) != 0);\n            }\n"


# WonderSwan: keep derived host palette colors synchronized for scanout.
WSWAN_RESOLVED_HEAD_OLD = "static uint32 ColorMap[4096];\n"
WSWAN_RESOLVED_HEAD_NEW = "static uint32 ColorMap[4096];\n/* Derived host colors, never serialized. Keep in sync with palette RAM and\n * the output pixel format so scanout needs only one palette lookup. */\nstatic uint32 ambient_ws_colors[16][16];\n"
WSWAN_RESOLVED_WRITE_OLD = "void WSwan_GfxWSCPaletteRAMWrite(uint32 ws_offset, uint8 data)\n{\n   ws_offset=(ws_offset&0xfffe)-0xfe00;\n   wsCols[(ws_offset>>1)>>4][(ws_offset>>1)&15] = wsRAM[ws_offset+0xfe00] | ((wsRAM[ws_offset+0xfe01]&0x0f) << 8);\n}\n"
WSWAN_RESOLVED_WRITE_NEW = "void WSwan_GfxWSCPaletteRAMWrite(uint32 ws_offset, uint8 data)\n{\n   (void)data;\n   ws_offset=(ws_offset&0xfffe)-0xfe00;\n   const unsigned palette = ws_offset >> 5;\n   const unsigned entry = (ws_offset >> 1) & 15;\n   const uint32 color = wsRAM[ws_offset+0xfe00] | ((wsRAM[ws_offset+0xfe01]&0x0f) << 8);\n   wsCols[palette][entry] = color;\n   ambient_ws_colors[palette][entry] = ColorMap[color];\n}\n"
WSWAN_RESOLVED_FORMAT_OLD = "   WSwan_SetMonoPalette(depth, mono_start, mono_end);\n"
WSWAN_RESOLVED_FORMAT_NEW = "   /* Re-resolve every palette entry after changing the host color encoding. */\n   for(r = 0; r < 16; r++)\n      for(g = 0; g < 16; g++)\n         ambient_ws_colors[r][g] = ColorMap[wsCols[r][g]];\n\n   WSwan_SetMonoPalette(depth, mono_start, mono_end);\n"
WSWAN_RESOLVED_RESET_OLD = "   for(u0=0;u0<16;u0++)\n      for(u1=0;u1<16;u1++)\n         wsCols[u0][u1]=0;\n"
WSWAN_RESOLVED_RESET_NEW = "   for(u0=0;u0<16;u0++)\n      for(u1=0;u1<16;u1++)\n      {\n         wsCols[u0][u1]=0;\n         ambient_ws_colors[u0][u1]=ColorMap[0];\n      }\n"
WSWAN_RESOLVED_SCAN_OLD = "      switch(depth)\n      {\n         case 15:\n         case 16: {\n            for(l=0;l<224;l++)\n               target[l] = ColorMap[wsCols[b_bg_pal[l+7]][b_bg[(l+7)]&0xf]];\n         } break;\n\n         case 24: {\n            for(l=0;l<224;l++)\n               ((uint32_t*)target)[l] = ColorMap[wsCols[b_bg_pal[l+7]][b_bg[(l+7)]&0xf]];\n         } break;\n      }\n"
WSWAN_RESOLVED_SCAN_NEW = "      switch(depth)\n      {\n         case 15:\n         case 16: {\n            for(l=0;l<224;l++)\n               target[l] = ambient_ws_colors[b_bg_pal[l+7]][b_bg[(l+7)]&0xf];\n         } break;\n\n         case 24: {\n            for(l=0;l<224;l++)\n               ((uint32_t*)target)[l] = ambient_ws_colors[b_bg_pal[l+7]][b_bg[(l+7)]&0xf];\n         } break;\n      }\n"


# WonderSwan: NEON palette scanout for monochrome display modes.
WSWAN_MONO_HEAD_OLD = "static uint32 ColorMapG[16];\n"
WSWAN_MONO_HEAD_NEW = "#if (defined(__ARM_NEON) || defined(__ARM_NEON__)) && defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\n#include <arm_neon.h>\n#define AMBIENT_WS_MONO_NEON 1\n#if defined(__aarch64__)\n#define AMBIENT_WS_MONO_TBL64 1\n#endif\n#endif\n\n#ifdef AMBIENT_WS_MONO_NEON\nstatic inline uint8x16_t ambient_ws_mono_lookup(uint8x16_t table, uint8x16_t index)\n{\n#ifdef AMBIENT_WS_MONO_TBL64\n   return vqtbl1q_u8(table, index);\n#else\n   uint8x8x2_t t;\n   t.val[0] = vget_low_u8(table);\n   t.val[1] = vget_high_u8(table);\n   return vcombine_u8(vtbl2_u8(t, vget_low_u8(index)),\n                      vtbl2_u8(t, vget_high_u8(index)));\n#endif\n}\n\n/* The 16 host colors fit in four byte-lane lookup tables. Android ARM is\n * little-endian; use byte stores so the 16/32-bit output need not be aligned. */\nstatic inline void ambient_ws_mono_scanline(uint16 *target, int depth,\n      const uint8 *src, const uint32 *colors)\n{\n   const uint8x16x4_t table = vld4q_u8((const uint8 *)colors);\n   const uint8x16_t mask = vdupq_n_u8(15);\n   uint8 *out = (uint8 *)target;\n   unsigned x;\n   if (depth == 15 || depth == 16)\n   {\n      for (x = 0; x < 224; x += 16)\n      {\n         const uint8x16_t index = vandq_u8(vld1q_u8(src + x), mask);\n         uint8x16x2_t pixel;\n         pixel.val[0] = ambient_ws_mono_lookup(table.val[0], index);\n         pixel.val[1] = ambient_ws_mono_lookup(table.val[1], index);\n         vst2q_u8(out + 2 * x, pixel);\n      }\n   }\n   else if (depth == 24)\n   {\n      for (x = 0; x < 224; x += 16)\n      {\n         const uint8x16_t index = vandq_u8(vld1q_u8(src + x), mask);\n         uint8x16x4_t pixel;\n         pixel.val[0] = ambient_ws_mono_lookup(table.val[0], index);\n         pixel.val[1] = ambient_ws_mono_lookup(table.val[1], index);\n         pixel.val[2] = ambient_ws_mono_lookup(table.val[2], index);\n         pixel.val[3] = ambient_ws_mono_lookup(table.val[3], index);\n         vst4q_u8(out + 4 * x, pixel);\n      }\n   }\n}\n#endif\n\nstatic uint32 ColorMapG[16];\n"
WSWAN_MONO_SCAN_OLD = "      switch(depth)\n      {\n         case 15:\n         case 16: {\n            for(l=0;l<224;l++)\n               target[l] = ColorMapG[(b_bg[l+7])&15];\n         } break;\n\n         case 24: {\n            for(l=0;l<224;l++)\n               ((uint32_t*)target)[l] = ColorMapG[(b_bg[l+7])&15];\n         } break;\n      }\n"
WSWAN_MONO_SCAN_NEW = "#ifdef AMBIENT_WS_MONO_NEON\n      ambient_ws_mono_scanline(target, depth, b_bg + 7, ColorMapG);\n#else\n      switch(depth)\n      {\n         case 15:\n         case 16: {\n            for(l=0;l<224;l++)\n               target[l] = ColorMapG[(b_bg[l+7])&15];\n         } break;\n\n         case 24: {\n            for(l=0;l<224;l++)\n               ((uint32_t*)target)[l] = ColorMapG[(b_bg[l+7])&15];\n         } break;\n      }\n#endif\n"


# Beetle Lynx: fuse collision read and write, retaining emulated bus cycles.
LYNX_COLLISION_OLD = "void CSusie::ProcessPixel(uint32 hoff,uint32 pixel)\n{\n\tswitch(mSPRCTL0_Type)\n\t{\n\t\t// BACKGROUND SHADOW\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 1   0 is opaque and collideable \n\t\t// 0   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_background_shadow:\n\t\t\tWritePixel(hoff,pixel);\n\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide && pixel!=0x0e)\n\t\t\t{\n\t\t\t\tWriteCollision(hoff,mSPRCOLL_Number);\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// BACKGROUND NOCOLLIDE\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 1   0 is opaque and collideable \n\t\t// 0   allow collision detect \n\t\t// 0   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_background_noncollide:\n\t\t\tWritePixel(hoff,pixel);\n\t\t\tbreak;\n\n\t\t// NOCOLLIDE\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 0   allow collision detect \n\t\t// 0   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_noncollide:\n\t\t\tif(pixel!=0x00) WritePixel(hoff,pixel);\n\t\t\tbreak;\n\n\t\t// BOUNDARY\n\t\t// 0   F is opaque \n\t\t// 1   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_boundary:\n\t\t\tif(pixel!=0x00 && pixel!=0x0f)\n\t\t\t{\n\t\t\t\tWritePixel(hoff,pixel);\n\t\t\t}\n\t\t\tif(pixel!=0x00)\n\t\t\t{\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide)\n\t\t\t\t{\n\t\t\t\t\tint collision=ReadCollision(hoff);\n\t\t\t\t\tif(collision>mCollision)\n\t\t\t\t\t{\n\t\t\t\t\t\tmCollision=collision;\n\t\t\t\t\t}\n// 01/05/00 V0.7\tif(mSPRCOLL_Number>collision)\n\t\t\t\t\t{\n\t\t\t\t\t\tWriteCollision(hoff,mSPRCOLL_Number);\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// NORMAL\n\t\t// 1   F is opaque \n\t\t// 1   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_normal:\n\t\t\tif(pixel!=0x00)\n\t\t\t{\n\t\t\t\tWritePixel(hoff,pixel);\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide)\n\t\t\t\t{\n\t\t\t\t\tint collision=ReadCollision(hoff);\n\t\t\t\t\tif(collision>mCollision)\n\t\t\t\t\t{\n\t\t\t\t\t\tmCollision=collision;\n\t\t\t\t\t}\n// 01/05/00 V0.7\tif(mSPRCOLL_Number>collision)\n\t\t\t\t\t{\n\t\t\t\t\t\tWriteCollision(hoff,mSPRCOLL_Number);\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// BOUNDARY_SHADOW\n\t\t// 0   F is opaque \n\t\t// 0   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_boundary_shadow:\n\t\t\tif(pixel!=0x00 && pixel!=0x0e && pixel!=0x0f)\n\t\t\t{\n\t\t\t\tWritePixel(hoff,pixel);\n\t\t\t}\n\t\t\tif(pixel!=0x00 && pixel!=0x0e)\n\t\t\t{\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide)\n\t\t\t\t{\n\t\t\t\t\tint collision=ReadCollision(hoff);\n\t\t\t\t\tif(collision>mCollision)\n\t\t\t\t\t{\n\t\t\t\t\t\tmCollision=collision;\n\t\t\t\t\t}\n// 01/05/00 V0.7\tif(mSPRCOLL_Number>collision)\n\t\t\t\t\t{\n\t\t\t\t\t\tWriteCollision(hoff,mSPRCOLL_Number);\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// SHADOW\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_shadow:\n\t\t\tif(pixel!=0x00)\n\t\t\t{\n\t\t\t\tWritePixel(hoff,pixel);\n\t\t\t}\n\t\t\tif(pixel!=0x00 && pixel!=0x0e)\n\t\t\t{\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide)\n\t\t\t\t{\n\t\t\t\t\tint collision=ReadCollision(hoff);\n\t\t\t\t\tif(collision>mCollision)\n\t\t\t\t\t{\n\t\t\t\t\t\tmCollision=collision;\n\t\t\t\t\t}\n// 01/05/00 V0.7\tif(mSPRCOLL_Number>collision)\n\t\t\t\t\t{\n\t\t\t\t\t\tWriteCollision(hoff,mSPRCOLL_Number);\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// XOR SHADOW\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 1   exclusive-or the data \n\t\tcase sprite_xor_shadow:\n\t\t\tif(pixel!=0x00)\n\t\t\t{\n\t\t\t\tWritePixel(hoff,ReadPixel(hoff)^pixel);\n\t\t\t}\n\t\t\tif(pixel!=0x00 && pixel!=0x0e)\n\t\t\t{\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide && pixel!=0x0e)\n\t\t\t\t{\n\t\t\t\t\tint collision=ReadCollision(hoff);\n\t\t\t\t\tif(collision>mCollision)\n\t\t\t\t\t{\n\t\t\t\t\t\tmCollision=collision;\n\t\t\t\t\t}\n// 01/05/00 V0.7\tif(mSPRCOLL_Number>collision)\n\t\t\t\t\t{\n\t\t\t\t\t\tWriteCollision(hoff,mSPRCOLL_Number);\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\t\tdefault:\n//\t\t\t_asm int 3;\n\t\t\tbreak;\n\t}\n}\n\n"
LYNX_COLLISION_NEW = "// A collision lookup is immediately followed by a write to the same\n// byte. Keep the original three emulated RAM cycles and nibble semantics.\nstatic inline void ambient_lynx_collision(uint8 *ram, uint32 base, uint32 hoff,\n      uint32 number, int &maximum)\n{\n   const uint16 address = (uint16)(base + hoff / 2);\n   const uint8 old = ram[address];\n   const unsigned shift = (hoff & 1) ? 0 : 4;\n   const int collision = (old >> shift) & 15;\n   if (collision > maximum)\n      maximum = collision;\n   ram[address] = (uint8)((old & (0xf0u >> shift)) | (number << shift));\n   cycles_used += 3 * SPR_RDWR_CYC;\n}\n\n// XOR sprites also read and rewrite the same RAM byte. Preserve the\n// original nibble write (including wider malformed input values).\nstatic inline void ambient_lynx_xor_pixel(uint8 *ram, uint32 base, uint32 hoff,\n      uint32 pixel)\n{\n   const uint16 address = (uint16)(base + hoff / 2);\n   const uint8 old = ram[address];\n   const unsigned shift = (hoff & 1) ? 0 : 4;\n   ram[address] = (uint8)((old ^ ((pixel & 15u) << shift)) |\n                           ((pixel & ~15u) << shift));\n   cycles_used += 3 * SPR_RDWR_CYC;\n}\n\nvoid CSusie::ProcessPixel(uint32 hoff,uint32 pixel)\n{\n\tswitch(mSPRCTL0_Type)\n\t{\n\t\t// BACKGROUND SHADOW\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 1   0 is opaque and collideable \n\t\t// 0   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_background_shadow:\n\t\t\tWritePixel(hoff,pixel);\n\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide && pixel!=0x0e)\n\t\t\t{\n\t\t\t\tWriteCollision(hoff,mSPRCOLL_Number);\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// BACKGROUND NOCOLLIDE\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 1   0 is opaque and collideable \n\t\t// 0   allow collision detect \n\t\t// 0   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_background_noncollide:\n\t\t\tWritePixel(hoff,pixel);\n\t\t\tbreak;\n\n\t\t// NOCOLLIDE\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 0   allow collision detect \n\t\t// 0   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_noncollide:\n\t\t\tif(pixel!=0x00) WritePixel(hoff,pixel);\n\t\t\tbreak;\n\n\t\t// BOUNDARY\n\t\t// 0   F is opaque \n\t\t// 1   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_boundary:\n\t\t\tif(pixel!=0x00 && pixel!=0x0f)\n\t\t\t{\n\t\t\t\tWritePixel(hoff,pixel);\n\t\t\t}\n\t\t\tif(pixel!=0x00)\n\t\t\t{\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide)\n\t\t\t\t{\n\t\t\t\t\tambient_lynx_collision(mRamPointer,mLineCollisionAddress,hoff,mSPRCOLL_Number,mCollision);\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// NORMAL\n\t\t// 1   F is opaque \n\t\t// 1   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_normal:\n\t\t\tif(pixel!=0x00)\n\t\t\t{\n\t\t\t\tWritePixel(hoff,pixel);\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide)\n\t\t\t\t{\n\t\t\t\t\tambient_lynx_collision(mRamPointer,mLineCollisionAddress,hoff,mSPRCOLL_Number,mCollision);\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// BOUNDARY_SHADOW\n\t\t// 0   F is opaque \n\t\t// 0   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_boundary_shadow:\n\t\t\tif(pixel!=0x00 && pixel!=0x0e && pixel!=0x0f)\n\t\t\t{\n\t\t\t\tWritePixel(hoff,pixel);\n\t\t\t}\n\t\t\tif(pixel!=0x00 && pixel!=0x0e)\n\t\t\t{\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide)\n\t\t\t\t{\n\t\t\t\t\tambient_lynx_collision(mRamPointer,mLineCollisionAddress,hoff,mSPRCOLL_Number,mCollision);\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// SHADOW\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 0   exclusive-or the data \n\t\tcase sprite_shadow:\n\t\t\tif(pixel!=0x00)\n\t\t\t{\n\t\t\t\tWritePixel(hoff,pixel);\n\t\t\t}\n\t\t\tif(pixel!=0x00 && pixel!=0x0e)\n\t\t\t{\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide)\n\t\t\t\t{\n\t\t\t\t\tambient_lynx_collision(mRamPointer,mLineCollisionAddress,hoff,mSPRCOLL_Number,mCollision);\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\n\t\t// XOR SHADOW\n\t\t// 1   F is opaque \n\t\t// 0   E is collideable \n\t\t// 0   0 is opaque and collideable \n\t\t// 1   allow collision detect \n\t\t// 1   allow coll. buffer access \n\t\t// 1   exclusive-or the data \n\t\tcase sprite_xor_shadow:\n\t\t\tif(pixel!=0x00)\n\t\t\t{\n\t\t\t\tambient_lynx_xor_pixel(mRamPointer,mLineBaseAddress,hoff,pixel);\n\t\t\t}\n\t\t\tif(pixel!=0x00 && pixel!=0x0e)\n\t\t\t{\n\t\t\t\tif(!mSPRCOLL_Collide && !mSPRSYS_NoCollide && pixel!=0x0e)\n\t\t\t\t{\n\t\t\t\t\tambient_lynx_collision(mRamPointer,mLineCollisionAddress,hoff,mSPRCOLL_Number,mCollision);\n\t\t\t\t}\n\t\t\t}\n\t\t\tbreak;\n\t\tdefault:\n//\t\t\t_asm int 3;\n\t\t\tbreak;\n\t}\n}\n\n"


# The ordinary StateMem layout is deliberately unchanged. Existing dynamically
# allocated state writers continue to use their existing ownership contract.
# The fixed-buffer operation marks only its own StateMem on this API thread.
FIXED_STATE_DECL = """static __thread StateMem *ambient_fixed_state;
static __thread bool ambient_fixed_failed;

"""
FIXED_WRITE_OLD = """   if ((len + st->loc) > st->malloced)
   {
"""
FIXED_WRITE_NEW = """   if (st == ambient_fixed_state && ambient_fixed_failed)
      return 0;
   if (len > INT32_MAX)
   {
      if (st == ambient_fixed_state)
         ambient_fixed_failed = true;
      return 0;
   }
   if (st->loc > st->malloced || len > st->malloced - st->loc)
   {
      /* Never realloc or free the caller-owned libretro buffer. The sticky
       * flag is checked even when an upstream state action ignores a short
       * write. Normal successful fixed-buffer writes take the existing path. */
      if (st == ambient_fixed_state)
      {
         ambient_fixed_failed = true;
         return 0;
      }
      if (len > UINT32_MAX - st->loc)
         return 0;
"""
FIXED_GROW_OLD = """      while(newsize < (len + st->loc))
         newsize *= 2;
      st->data = (uint8_t *)realloc(st->data, newsize);
      st->malloced = newsize;"""
FIXED_GROW_NEW = """      while(newsize < (len + st->loc))
      {
         if (newsize > UINT32_MAX / 2)
         {
            newsize = len + st->loc;
            break;
         }
         newsize *= 2;
      }
      {
         uint8_t *replacement = (uint8_t *)realloc(st->data, newsize);
         if (!replacement)
            return 0;
         st->data = replacement;
      }
      st->malloced = newsize;"""

FIXED_SAVE = """
/* Direct serialization into frontend-owned storage. A size change is reported
 * as a failed snapshot, not an allocation, truncated success or out-of-bounds
 * copy. Zero the optional padding to keep rewind comparisons deterministic. */
bool AmbientSaveFixed(void *data, uint32_t capacity)
{
   StateMem st;
   bool result;
   if (!data || capacity < 32 || ambient_fixed_state)
      return false;
   memset(&st, 0, sizeof(st));
   st.data = (uint8_t *)data;
   st.malloced = capacity;
   ambient_fixed_state = &st;
   ambient_fixed_failed = false;
#ifdef __cplusplus
   struct Scope
   {
      ~Scope() { ambient_fixed_state = NULL; ambient_fixed_failed = false; }
   } scope;
#endif
   result = MDFNSS_SaveSM(&st, 0, 0, NULL, NULL, NULL) &&
      !ambient_fixed_failed && st.data == data && st.len >= 32 && st.len <= capacity;
   ambient_fixed_state = NULL;
   ambient_fixed_failed = false;
   if (result && st.len < capacity)
      memset(st.data + st.len, 0, capacity - st.len);
   return result;
}
"""

FIXED_RETRO_OLD = """bool retro_serialize(void *data, size_t size)
{
   StateMem st;
   bool ret          = false;
   uint8_t *_dat     = (uint8_t*)malloc(size);

   if (!_dat)
      return false;

   /* Mednafen can realloc the buffer so we need to ensure this is safe. */
   st.data           = _dat;
   st.loc            = 0;
   st.len            = 0;
   st.malloced       = size;
   st.initial_malloc = 0;

   ret = MDFNSS_SaveSM(&st, 0, 0, NULL, NULL, NULL);

   memcpy(data, st.data, size);
   free(st.data);

   return ret;
}"""
FIXED_RETRO_NEW = """bool retro_serialize(void *data, size_t size)
{
   if ((uint64_t)size > UINT32_MAX)
      return false;
   return AmbientSaveFixed(data, (uint32_t)size);
}"""

VB_FIXED_RETRO_OLD = """bool retro_serialize(void *data, size_t size)
{
   StateMem st;

   st.data           = (uint8_t*)data;
   st.loc            = 0;
   st.len            = 0;
   st.malloced       = size;
   st.fixed          = 1;

   if (!MDFNSS_SaveSM(&st, 0, 0, NULL, NULL, NULL))
      return false;

   return st.len <= size;
}"""


WSWAN_ROTATE_OLD = "#define ROTATE_PIXEL_BUF(typename_t, src, width, height, dst)                            \\\n   {                                                                                     \\\n      typename_t *in_ptr  = (typename_t*)src;                                            \\\n      typename_t *out_ptr = (typename_t*)dst;                                            \\\n      size_t x, y;                                                                       \\\n      for (x = 0; x < width; x++)                                                        \\\n         for (y = 0; y < height; y++)                                                    \\\n            *(out_ptr + y + (((width - 1) - x) * height)) = *(in_ptr + x + (y * width)); \\\n   }"
WSWAN_ROTATE_NEW = "/* Rotate into the existing portrait buffer, four adjacent source pixels\n * from four rows at a time. No additional frame buffer or format conversion. */\n#if defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_WSWAN_NEON 1\n#endif\n\n#ifdef AMBIENT_WSWAN_NEON\nstatic inline void ambient_ws_rotate4_u16(const uint16_t *src, uint16_t *dst,\n      size_t sw, size_t dh)\n{\n   const uint16x4x2_t a = vtrn_u16(vld1_u16(src), vld1_u16(src + sw));\n   const uint16x4x2_t b = vtrn_u16(vld1_u16(src + 2 * sw), vld1_u16(src + 3 * sw));\n   const uint32x2x2_t c = vtrn_u32(vreinterpret_u32_u16(a.val[0]), vreinterpret_u32_u16(b.val[0]));\n   const uint32x2x2_t d = vtrn_u32(vreinterpret_u32_u16(a.val[1]), vreinterpret_u32_u16(b.val[1]));\n   vst1_u16(dst, vreinterpret_u16_u32(c.val[0]));\n   vst1_u16(dst - dh, vreinterpret_u16_u32(d.val[0]));\n   vst1_u16(dst - 2 * dh, vreinterpret_u16_u32(c.val[1]));\n   vst1_u16(dst - 3 * dh, vreinterpret_u16_u32(d.val[1]));\n\n}\n\nstatic inline void ambient_ws_rotate4_u32(const uint32_t *src, uint32_t *dst,\n      size_t sw, size_t dh)\n{\n   const uint32x4x2_t a = vtrnq_u32(vld1q_u32(src), vld1q_u32(src + sw));\n   const uint32x4x2_t b = vtrnq_u32(vld1q_u32(src + 2 * sw), vld1q_u32(src + 3 * sw));\n   vst1q_u32(dst, vcombine_u32(vget_low_u32(a.val[0]), vget_low_u32(b.val[0])));\n   vst1q_u32(dst - dh, vcombine_u32(vget_low_u32(a.val[1]), vget_low_u32(b.val[1])));\n   vst1q_u32(dst - 2 * dh, vcombine_u32(vget_high_u32(a.val[0]), vget_high_u32(b.val[0])));\n   vst1q_u32(dst - 3 * dh, vcombine_u32(vget_high_u32(a.val[1]), vget_high_u32(b.val[1])));\n\n}\n\n#define AMBIENT_WS_ROTATE_DEFINE(type, name, tile) \\\nstatic void name(const type *src, size_t width, size_t height, type *dst) \\\n{ \\\n   size_t x, y = 0, dy; \\\n   for (; height - y >= 4; y += 4) \\\n   { \\\n      for (x = 0; width - x >= 4; x += 4) \\\n         tile(src + y * width + x, dst + (width - 1 - x) * height + y, width, height); \\\n      for (; x < width; ++x) \\\n         for (dy = 0; dy < 4; ++dy) \\\n            dst[(width - 1 - x) * height + y + dy] = src[(y + dy) * width + x]; \\\n   } \\\n   for (; y < height; ++y) \\\n      for (x = 0; x < width; ++x) \\\n         dst[(width - 1 - x) * height + y] = src[y * width + x]; \\\n}\nAMBIENT_WS_ROTATE_DEFINE(uint16_t, ambient_ws_rotate_uint16_t, ambient_ws_rotate4_u16)\nAMBIENT_WS_ROTATE_DEFINE(uint32_t, ambient_ws_rotate_uint32_t, ambient_ws_rotate4_u32)\n#undef AMBIENT_WS_ROTATE_DEFINE\n\n#define ROTATE_PIXEL_BUF(type, src, width, height, dst) \\\n   { ambient_ws_rotate_##type((const type *)(src), (width), (height), (type *)(dst)); }\n#else\n#define ROTATE_PIXEL_BUF(typename_t, src, width, height, dst)                            \\\n   {                                                                                     \\\n      typename_t *in_ptr  = (typename_t*)src;                                            \\\n      typename_t *out_ptr = (typename_t*)dst;                                            \\\n      size_t x, y;                                                                       \\\n      for (x = 0; x < width; x++)                                                        \\\n         for (y = 0; y < height; y++)                                                    \\\n            *(out_ptr + y + (((width - 1) - x) * height)) = *(in_ptr + x + (y * width)); \\\n   }\n#endif"


NGP_SCANLINE_OLD = "bool ngpgfx_draw(ngpgfx_t *gfx, void *data, bool skip)\n{"
NGP_SCANLINE_NEW = "/* RGB444 to the two negotiated 16-bit pixel formats. Arithmetic replaces\n * a per-pixel gather from the 16 KiB colour table on NEON targets. */\n#if defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_NGP_NEON 1\nstatic inline uint16x8_t ambient_ngp_expand5(uint16x8_t p)\n{\n   return vorrq_u16(vshlq_n_u16(p, 1), vshrq_n_u16(p, 3));\n}\nstatic inline uint16x8_t ambient_ngp_expand6(uint16x8_t p)\n{\n   return vorrq_u16(vshlq_n_u16(p, 2), vshrq_n_u16(p, 2));\n}\nstatic void ambient_ngp_scanline(uint16_t *dst, const uint16_t *src,\n      unsigned count, const uint32_t *palette, bool rgb565)\n{\n   unsigned x = 0;\n   const uint16x8_t mask = vdupq_n_u16(15);\n   if (rgb565)\n   {\n      for (; count - x >= 8; x += 8)\n      {\n         const uint16x8_t p = vld1q_u16(src + x);\n         const uint16x8_t r = ambient_ngp_expand5(vandq_u16(p, mask));\n         const uint16x8_t g = ambient_ngp_expand6(vandq_u16(vshrq_n_u16(p, 4), mask));\n         const uint16x8_t b = ambient_ngp_expand5(vandq_u16(vshrq_n_u16(p, 8), mask));\n         vst1q_u16(dst + x, vorrq_u16(vorrq_u16(vshlq_n_u16(r, 11),\n                     vshlq_n_u16(g, 5)), b));\n      }\n   }\n   else\n   {\n      for (; count - x >= 8; x += 8)\n      {\n         const uint16x8_t p = vld1q_u16(src + x);\n         const uint16x8_t r = ambient_ngp_expand5(vandq_u16(p, mask));\n         const uint16x8_t g = ambient_ngp_expand5(vandq_u16(vshrq_n_u16(p, 4), mask));\n         const uint16x8_t b = ambient_ngp_expand5(vandq_u16(vshrq_n_u16(p, 8), mask));\n         vst1q_u16(dst + x, vorrq_u16(vorrq_u16(vshlq_n_u16(r, 10),\n                     vshlq_n_u16(g, 5)), b));\n      }\n   }\n   for (; x < count; ++x)\n      dst[x] = (uint16_t)palette[src[x] & 4095];\n}\n#endif\n\nbool ngpgfx_draw(ngpgfx_t *gfx, void *data, bool skip)\n{"
NGP_DRAW_OLD = "            uint16_t *dest = surface->pixels + surface->pitch * gfx->raster_line;\n\n            for (x = 0; x < SCREEN_WIDTH; x++)\n               dest[x] = gfx->ColorMap[cfb_scanline[x] & 4095];"
NGP_DRAW_NEW = "            uint16_t *dest = surface->pixels + surface->pitch * gfx->raster_line;\n#ifdef AMBIENT_NGP_NEON\n            /* Match the initialized palette, not a possibly pending frontend format. */\n            if (gfx->ColorMap[15] == 0xf800 || gfx->ColorMap[15] == 0x7c00)\n               ambient_ngp_scanline(dest, cfb_scanline, SCREEN_WIDTH,\n                     gfx->ColorMap, gfx->ColorMap[15] == 0xf800);\n            else\n#endif\n            for (x = 0; x < SCREEN_WIDTH; x++)\n               dest[x] = gfx->ColorMap[cfb_scanline[x] & 4095];"


VB_BRIGHT_OLD = "static void RecalcBrightnessCache(void)\n{\n   unsigned i, lr;\n   int32 CumulativeTime = (BRTA + 1 + BRTB + 1 + BRTC + 1 + REST + 1) + 1;\n   int32 MaxTime = 128;\n\n   BrightnessCache[0] = 0;\n   BrightnessCache[1] = 0;\n   BrightnessCache[2] = 0;\n   BrightnessCache[3] = 0;\n\n   for(i = 0; i < Repeat + 1; i++)\n   {\n      int32 btemp[4];\n\n      if((i * CumulativeTime) >= MaxTime)\n         break;\n\n      btemp[1] = (i * CumulativeTime) + BRTA;\n      if(btemp[1] > MaxTime)\n         btemp[1] = MaxTime;\n      btemp[1] -= (i * CumulativeTime);\n      if(btemp[1] < 0)\n         btemp[1] = 0;\n\n\n      btemp[2] = (i * CumulativeTime) + BRTA + 1 + BRTB;\n      if(btemp[2] > MaxTime)\n         btemp[2] = MaxTime;\n      btemp[2] -= (i * CumulativeTime) + BRTA + 1;\n      if(btemp[2] < 0)\n         btemp[2] = 0;\n\n      btemp[3] = (i * CumulativeTime) + BRTA + BRTB + BRTC + 1;\n      if(btemp[3] > MaxTime)\n         btemp[3] = MaxTime;\n      btemp[3] -= (i * CumulativeTime) + 1;\n      if(btemp[3] < 0)\n         btemp[3] = 0;\n\n      BrightnessCache[1] += btemp[1];\n      BrightnessCache[2] += btemp[2];\n      BrightnessCache[3] += btemp[3];\n   }\n\n   for(i = 0; i < 4; i++)\n      BrightnessCache[i] = 255 * BrightnessCache[i] / MaxTime;\n\n   for(lr = 0; lr < 2; lr++)\n      for(i = 0; i < 4; i++)\n         BrightCLUT[lr][i] = ColorLUT[lr][BrightnessCache[i]];\n}"
VB_BRIGHT_NEW = "/* At most one repetition is clipped by the 128-clock visible interval.\n * Sum all complete periods and the remaining clipped pulse exactly. */\nstatic unsigned ambient_vb_min(unsigned a, unsigned b)\n{\n   return a < b ? a : b;\n}\n\nstatic void ambient_vb_brightness(unsigned a, unsigned b, unsigned c,\n      unsigned rest, unsigned repeat, int32 output[4])\n{\n   const unsigned period = a + b + c + rest + 5;\n   const unsigned count = repeat + 1;\n   const unsigned full = ambient_vb_min(count, 128 / period);\n   const unsigned rem = full < count ? 128 - full * period : 0;\n   const unsigned second = rem > a + 1 ? rem - a - 1 : 0;\n   const unsigned third = rem > 1 ? rem - 1 : 0;\n   const unsigned total = a + b + c;\n   output[0] = 0;\n   output[1] = (255 * (full * a + ambient_vb_min(a, rem))) / 128;\n   output[2] = (255 * (full * b + ambient_vb_min(b, second))) / 128;\n   output[3] = (255 * (full * total + ambient_vb_min(total, third))) / 128;\n}\n\nstatic void RecalcBrightnessCache(void)\n{\n   unsigned i, lr;\n   ambient_vb_brightness(BRTA, BRTB, BRTC, REST, Repeat, BrightnessCache);\n   for(lr = 0; lr < 2; lr++)\n      for(i = 0; i < 4; i++)\n         BrightCLUT[lr][i] = ColorLUT[lr][BrightnessCache[i]];\n}"
VB_LUT_OLD = "static void MakeColorLUT(void)\n{\n   unsigned lr, i, l_b, r_b;\n\n   for(lr = 0; lr < 2; lr++)\n   {\n      for(i = 0; i < 256; i++)\n      {\n         double prod    = (double)i / 255;\n         double r       = prod; \n         double g       = prod; \n         double b       = prod;\n         /* TODO: Use correct gamma curve, instead of approximation. */\n         double r_prime = pow(r, 1.0 / 2.2);\n         double g_prime = pow(g, 1.0 / 2.2);\n         double b_prime = pow(b, 1.0 / 2.2);\n\n         switch(VB3DMode)\n         {\n            case VB3DMODE_ANAGLYPH:\n               r_prime = r_prime * ((Anaglyph_Colors[lr ^ VB3DReverse] >> 16) & 0xFF) / 255;\n               g_prime = g_prime * ((Anaglyph_Colors[lr ^ VB3DReverse] >> 8) & 0xFF) / 255;\n               b_prime = b_prime * ((Anaglyph_Colors[lr ^ VB3DReverse] >> 0) & 0xFF) / 255;\n               break;\n            default:\n               r_prime = r_prime * ((Default_Color >> 16) & 0xFF) / 255;\n               g_prime = g_prime * ((Default_Color >> 8) & 0xFF) / 255;\n               b_prime = b_prime * ((Default_Color >> 0) & 0xFF) / 255;\n               break;\n         }\n         ColorLUTNoGC[lr][i][0] = pow(r_prime, 2.2 / 1.0);\n         ColorLUTNoGC[lr][i][1] = pow(g_prime, 2.2 / 1.0);\n         ColorLUTNoGC[lr][i][2] = pow(b_prime, 2.2 / 1.0);\n\n         ColorLUT[lr][i] = MAKECOLOR((int)(r_prime * 255), (int)(g_prime * 255), (int)(b_prime * 255), 0);\n      }\n   }\n\n   /* Anaglyph slow-mode LUT calculation */\n   for(l_b = 0; l_b < 256; l_b++)\n   {\n      for(r_b = 0; r_b < 256; r_b++)\n      {\n         double r_prime, g_prime, b_prime;\n         double r = ColorLUTNoGC[0][l_b][0] + ColorLUTNoGC[1][r_b][0];\n         double g = ColorLUTNoGC[0][l_b][1] + ColorLUTNoGC[1][r_b][1];\n         double b = ColorLUTNoGC[0][l_b][2] + ColorLUTNoGC[1][r_b][2];\n\n         if(r > 1.0)\n            r = 1.0;\n         if(g > 1.0)\n            g = 1.0;\n         if(b > 1.0)\n            b = 1.0;\n\n         r_prime = pow(r, 1.0 / 2.2);\n         g_prime = pow(g, 1.0 / 2.2);\n         b_prime = pow(b, 1.0 / 2.2);\n\n         AnaSlowColorLUT[l_b][r_b] = MAKECOLOR(((int)(r_prime * 255)), ((int)(g_prime * 255)), ((int)(b_prime * 255)), 0);\n      }\n   }\n}"
VB_LUT_NEW = "/* Only the slow anaglyph renderer reads the expensive combined LUT. */\nstatic bool ambient_vb_needs_slow_lut(bool non_rgb_output)\n{\n   switch (VB3DMode)\n   {\n      case VB3DMODE_CSCOPE:\n      case VB3DMODE_SIDEBYSIDE:\n      case VB3DMODE_VLI:\n      case VB3DMODE_HLI:\n         return false;\n      default:\n         return non_rgb_output ||\n            ((Anaglyph_Colors[0] & 0xFF) && (Anaglyph_Colors[1] & 0xFF)) ||\n            ((Anaglyph_Colors[0] & 0xFF00) && (Anaglyph_Colors[1] & 0xFF00)) ||\n            ((Anaglyph_Colors[0] & 0xFF0000) && (Anaglyph_Colors[1] & 0xFF0000));\n   }\n}\n\nstatic void MakeColorLUT(bool build_slow_lut)\n{\n   unsigned lr, i, l_b, r_b;\n\n   for(lr = 0; lr < 2; lr++)\n   {\n      for(i = 0; i < 256; i++)\n      {\n         double prod    = (double)i / 255;\n         double r       = prod; \n         double g       = prod; \n         double b       = prod;\n         /* TODO: Use correct gamma curve, instead of approximation. */\n         double r_prime = pow(r, 1.0 / 2.2);\n         double g_prime = pow(g, 1.0 / 2.2);\n         double b_prime = pow(b, 1.0 / 2.2);\n\n         switch(VB3DMode)\n         {\n            case VB3DMODE_ANAGLYPH:\n               r_prime = r_prime * ((Anaglyph_Colors[lr ^ VB3DReverse] >> 16) & 0xFF) / 255;\n               g_prime = g_prime * ((Anaglyph_Colors[lr ^ VB3DReverse] >> 8) & 0xFF) / 255;\n               b_prime = b_prime * ((Anaglyph_Colors[lr ^ VB3DReverse] >> 0) & 0xFF) / 255;\n               break;\n            default:\n               r_prime = r_prime * ((Default_Color >> 16) & 0xFF) / 255;\n               g_prime = g_prime * ((Default_Color >> 8) & 0xFF) / 255;\n               b_prime = b_prime * ((Default_Color >> 0) & 0xFF) / 255;\n               break;\n         }\n         if (build_slow_lut)\n         {\n            ColorLUTNoGC[lr][i][0] = pow(r_prime, 2.2 / 1.0);\n            ColorLUTNoGC[lr][i][1] = pow(g_prime, 2.2 / 1.0);\n            ColorLUTNoGC[lr][i][2] = pow(b_prime, 2.2 / 1.0);\n         }\n\n         ColorLUT[lr][i] = MAKECOLOR((int)(r_prime * 255), (int)(g_prime * 255), (int)(b_prime * 255), 0);\n      }\n   }\n\n   if (!build_slow_lut)\n      return;\n\n   /* Anaglyph slow-mode LUT calculation */\n   for(l_b = 0; l_b < 256; l_b++)\n   {\n      for(r_b = 0; r_b < 256; r_b++)\n      {\n         double r_prime, g_prime, b_prime;\n         double r = ColorLUTNoGC[0][l_b][0] + ColorLUTNoGC[1][r_b][0];\n         double g = ColorLUTNoGC[0][l_b][1] + ColorLUTNoGC[1][r_b][1];\n         double b = ColorLUTNoGC[0][l_b][2] + ColorLUTNoGC[1][r_b][2];\n\n         if(r > 1.0)\n            r = 1.0;\n         if(g > 1.0)\n            g = 1.0;\n         if(b > 1.0)\n            b = 1.0;\n\n         r_prime = pow(r, 1.0 / 2.2);\n         g_prime = pow(g, 1.0 / 2.2);\n         b_prime = pow(b, 1.0 / 2.2);\n\n         AnaSlowColorLUT[l_b][r_b] = MAKECOLOR(((int)(r_prime * 255)), ((int)(g_prime * 255)), ((int)(b_prime * 255)), 0);\n      }\n   }\n}"
VB_SELECT_OLD = "         if(((Anaglyph_Colors[0] & 0xFF) && (Anaglyph_Colors[1] & 0xFF)) ||\n               ((Anaglyph_Colors[0] & 0xFF00) && (Anaglyph_Colors[1] & 0xFF00)) ||\n               ((Anaglyph_Colors[0] & 0xFF0000) && (Anaglyph_Colors[1] & 0xFF0000)) ||\n               non_rgb_output)"
VB_SELECT_NEW = "         if(ambient_vb_needs_slow_lut(non_rgb_output))"
VB_CALL_OLD = "      MakeColorLUT();\n      Recalc3DModeStuff(espec->surface->format.colorspace != MDFN_COLORSPACE_RGB);"
VB_CALL_NEW = "      const bool non_rgb = espec->surface->format.colorspace != MDFN_COLORSPACE_RGB;\n      MakeColorLUT(ambient_vb_needs_slow_lut(non_rgb));\n      Recalc3DModeStuff(non_rgb);"


VB_PRESCALE_OLD = "void VIP_Set3DMode(uint32 mode, bool reverse, uint32 prescale, uint32 sbs_separation)\n{\n   uint32_t p;\n\n   VB3DMode         = mode;\n   VB3DReverse      = reverse ? 1 : 0;\n   VBPrescale       = prescale;\n   VBSBS_Separation = sbs_separation;\n\n   VidSettingsDirty = true;\n\n   for(p = 0; p < 256; p++)\n   {\n      unsigned i, ps, shifty;\n      uint8 s[4];\n      uint32 v   = 0;\n\n      s[0] = (p >> 0) & 0x3;\n      s[1] = (p >> 2) & 0x3;\n      s[2] = (p >> 4) & 0x3;\n      s[3] = (p >> 6) & 0x3;\n\n      for(i = 0, shifty = 0; i < 4; i++)\n      {\n         for(ps = 0; ps < prescale; ps++)\n         {\n            v |= s[i] << shifty;\n            shifty += 2;\n         }\n      }\n\n      HLILUT[p] = v;\n   }\n}"
VB_PRESCALE_NEW = "void VIP_Set3DMode(uint32 mode, bool reverse, uint32 prescale, uint32 sbs_separation)\n{\n   uint32_t p;\n\n   VB3DMode         = mode;\n   VB3DReverse      = reverse ? 1 : 0;\n   VBPrescale       = prescale;\n   VBSBS_Separation = sbs_separation;\n\n   VidSettingsDirty = true;\n\n   /* The wide prescale renderer expands pixels directly. A 32-bit table\n    * cannot represent more than four repeats of each 2-bit pixel. */\n   if (mode != VB3DMODE_HLI || prescale > 4)\n      return;\n\n   for(p = 0; p < 256; p++)\n   {\n      unsigned i, ps, shifty;\n      uint8 s[4];\n      uint32 v   = 0;\n\n      s[0] = (p >> 0) & 0x3;\n      s[1] = (p >> 2) & 0x3;\n      s[2] = (p >> 4) & 0x3;\n      s[3] = (p >> 6) & 0x3;\n\n      for(i = 0, shifty = 0; i < 4; i++)\n      {\n         for(ps = 0; ps < prescale; ps++)\n         {\n            v |= (uint32)s[i] << shifty;\n            shifty += 2;\n         }\n      }\n\n      HLILUT[p] = v;\n   }\n}"


def prepare_fixed_states(root, core):
    state = root / ("mednafen/state.cpp" if core == "mednafen_lynx" else "mednafen/state.c")
    header = root / "mednafen/state.h"
    entry = root / ("libretro.cpp" if core in {"mednafen_vb", "mednafen_lynx"} else "libretro.c")
    source = state.read_bytes().decode("utf-8")
    declarations = header.read_bytes().decode("utf-8")
    frontend = entry.read_bytes().decode("utf-8")
    if core == "mednafen_ngp":
        frontend = replace_once(frontend, NGP_OLD, NGP_NEW, core + " AV update")
    if core == "mednafen_wswan":
        frontend = replace_once(frontend, WSWAN_ROTATE_OLD, WSWAN_ROTATE_NEW, core + " tiled rotation")
    declaration = re.findall(r"^int MDFNSS_SaveSM\([^\n]+\);$", declarations, re.M)
    if len(declaration) != 1:
        raise ValueError(f"{core}: unexpected state API declaration")
    declarations = replace_once(declarations, declaration[0],
                                declaration[0] + "\nbool AmbientSaveFixed(void *data, uint32_t capacity);",
                                core + " fixed state declaration")
    signature = "static int32_t smem_write(StateMem *st, void *buffer, uint32_t len)\n{\n"
    source = replace_once(source, signature, FIXED_STATE_DECL + signature, core + " fixed state writer")
    bounds_old, bounds_new = FIXED_WRITE_OLD, FIXED_WRITE_NEW
    old = FIXED_RETRO_OLD
    if core == "mednafen_vb":
        if VB_FIXED_RETRO_OLD in frontend:
            old = VB_FIXED_RETRO_OLD
            bounds_old = bounds_old.replace("> st->malloced)", "> st->malloced && !st->fixed)")
            # Keep upstream's fixed, null-buffer sizing pass.
            bounds_new = bounds_new.replace(
                "   if (st->loc > st->malloced || len > st->malloced - st->loc)",
                "   if ((st == ambient_fixed_state || !st->fixed) &&\n"
                "         (st->loc > st->malloced || len > st->malloced - st->loc))",
            )
        else:
            old = old.replace("   st.initial_malloc = 0;\n", "")
    source = replace_once(source, bounds_old, bounds_new, core + " bounds guard")
    source = replace_once(source, FIXED_GROW_OLD, FIXED_GROW_NEW, core + " allocation guard")
    frontend = replace_once(frontend, old, FIXED_RETRO_NEW, core + " zero-copy serialize")
    # Validate every upstream anchor before writing any file, including the
    # graphics hotpaths. A failed updater probe must leave the checkout intact.
    pending = {state: source + FIXED_SAVE, header: declarations, entry: frontend}
    if core == "mednafen_wswan":
        graphics = root / "mednafen/wswan/tcache.c"
        pixels = graphics.read_bytes().decode("utf-8")
        pixels = replace_once(pixels, WSWAN_TCACHE_TABLE_OLD, WSWAN_TCACHE_TABLE_NEW,
                              core + " compact bitplane table")
        pending[graphics] = replace_once(pixels, WSWAN_TCACHE_OLD, WSWAN_TCACHE_NEW,
                                         core + " packed tile rows")
        graphics = root / "mednafen/wswan/gfx.c"
        pixels = graphics.read_bytes().decode("utf-8")
        for old, new in ((WSWAN_COLOR_HEAD_OLD, WSWAN_COLOR_HEAD_NEW),
                         (WSWAN_COLOR_BG_OLD, WSWAN_COLOR_BG_NEW),
                         (WSWAN_COLOR_FG_OLD, WSWAN_COLOR_FG_NEW),
                         (WSWAN_WINDOW_OLD, WSWAN_WINDOW_NEW),
                         (WSWAN_SPRITE_HEAD_OLD, WSWAN_SPRITE_HEAD_NEW),
                         (WSWAN_SPRITE_OLD, WSWAN_SPRITE_NEW),
                         (WSWAN_RESOLVED_HEAD_OLD, WSWAN_RESOLVED_HEAD_NEW),
                         (WSWAN_RESOLVED_WRITE_OLD, WSWAN_RESOLVED_WRITE_NEW),
                         (WSWAN_RESOLVED_FORMAT_OLD, WSWAN_RESOLVED_FORMAT_NEW),
                         (WSWAN_RESOLVED_RESET_OLD, WSWAN_RESOLVED_RESET_NEW),
                         (WSWAN_RESOLVED_SCAN_OLD, WSWAN_RESOLVED_SCAN_NEW),
                         (WSWAN_MONO_HEAD_OLD, WSWAN_MONO_HEAD_NEW),
                         (WSWAN_MONO_SCAN_OLD, WSWAN_MONO_SCAN_NEW)):
            pixels = replace_once(pixels, old, new, core + " color tile composition")
        pending[graphics] = pixels
    if core == "mednafen_ngp":
        graphics = root / "mednafen/ngp/gfx.c"
        pixels = graphics.read_bytes().decode("utf-8")
        pixels = replace_once(pixels, NGP_SCANLINE_OLD, NGP_SCANLINE_NEW, core + " NEON conversion")
        pixels = replace_once(pixels, NGP_DRAW_OLD, NGP_DRAW_NEW, core + " scanline dispatch")
        pending[graphics] = pixels
    if core == "mednafen_vb":
        graphics = root / "mednafen/vb/vip.c"
        pixels = graphics.read_bytes().decode("utf-8")
        for old, new in ((VB_BRIGHT_OLD, VB_BRIGHT_NEW), (VB_LUT_OLD, VB_LUT_NEW),
                         (VB_SELECT_OLD, VB_SELECT_NEW), (VB_CALL_OLD, VB_CALL_NEW)):
            pixels = replace_once(pixels, old, new, core + " VIP brightness/LUT")
        # Upstream added a prescale limit to the LUT loop. Apply the same
        # mode check and unsigned shifts to either reviewed implementation.
        prescale_old = VB_PRESCALE_OLD
        if prescale_old not in pixels:
            prescale_old = prescale_old.replace(
                "   for(p = 0; p < 256; p++)",
                "   /* HLILUT packs 4 * prescale 2-bit pixels into 32 bits; the HLI path only\n"
                "    * reads it for prescale <= 4. */\n"
                "   for(p = 0; prescale <= 4 && p < 256; p++)",
            )
        pixels = replace_once(pixels, prescale_old, VB_PRESCALE_NEW, core + " VIP HLI prescale")
        pending[graphics] = pixels
    if core == "mednafen_lynx":
        graphics = root / "mednafen/lynx/mikie.cpp"
        pixels = graphics.read_bytes().decode("utf-8")
        pending[graphics] = replace_once(pixels, LYNX_LINE_OLD, LYNX_LINE_NEW,
                                         core + " scanline palette")
        graphics = root / "mednafen/lynx/susie.cpp"
        pixels = graphics.read_bytes().decode("utf-8")
        pending[graphics] = replace_once(pixels, LYNX_COLLISION_OLD, LYNX_COLLISION_NEW,
                                         core + " collision read-modify-write")
    for path, content in pending.items():
        path.write_bytes(content.encode("utf-8"))


from core_vulkan_frame_contract import CORE_SOURCES as VULKAN_FRAME_SOURCES


def patched_sources(core, abi, profile):
    """Files that must participate in the selected linked core, including headers.
    Build recipe changes are checked by the separate effective-macro audit.
    """
    full = profile in {"core-hotpaths", "optimized", "optimized-a57", "pgo-generate",
                       "pgo-use", "citra-arm64-jit", "yabause-arm64-jit",
                       "picodrive-sh2", "snes9x2010-threaded"}
    if core == "boom3":  # Compatibility lifecycle applies in every build profile.
        return set(VULKAN_FRAME_SOURCES[core])
    if core in PATCHES:
        files = {path for path, old, _ in PATCHES[core]
                 if full or remaining_compatibility_patch(core, path, old)}
        # Mupen builds ParaLLEl-RDP only on ARM; x86 builds do not link rdp.cpp.
        if core != "mupen64plus_next_gles3" or abi in {"arm64-v8a", "armeabi-v7a"}:
            files.update(VULKAN_FRAME_SOURCES.get(core, ()))
        if core == "ppsspp":
            files.update(("libretro/LibretroVulkanPresentation.cpp", "libretro/LibretroVulkanPresentation.h"))
        if core == "picodrive" and not (abi == "armeabi-v7a" or
                (abi == "arm64-v8a" and profile in {"picodrive-sh2", "optimized",
                                                    "optimized-a57", "pgo-generate", "pgo-use"})):
            # Upstream Android recipe deliberately uses the SH2 interpreter here.
            files.discard("cpu/sh2/compiler.c")
        return {p for p in files if not p.endswith((".mk", ".cmake"))}
    if not full:
        return set()
    if core == "bsnes":
        result = {"bsnes/target-libretro/libretro.cpp", "bsnes/target-libretro/program.cpp"}
        if abi == "armeabi-v7a":
            result.add("libco/arm.c")
        return result
    if core == "mesen":
        return {"Libretro/libretro.cpp", "Core/DefaultVideoFilter.cpp"}
    if core == "mednafen_pce_fast":
        return {"libretro.c", "mednafen/pce_fast/vdc.c"}
    if core == "mednafen_supergrafx":
        return {"libretro.cpp", "mednafen/pce_fast/vdc.cpp",
                "mednafen/pce_fast/vpc_mix_inner.inc"}
    if core in {"mednafen_ngp", "mednafen_wswan", "mednafen_vb", "mednafen_lynx"}:
        result = {"mednafen/state.h",
                  "mednafen/state.cpp" if core == "mednafen_lynx" else "mednafen/state.c",
                  "libretro.cpp" if core in {"mednafen_vb", "mednafen_lynx"} else "libretro.c"}
        if core == "mednafen_wswan":
            result.update(("mednafen/wswan/tcache.c", "mednafen/wswan/gfx.c"))
        if core == "mednafen_ngp":
            result.add("mednafen/ngp/gfx.c")
        if core == "mednafen_vb":
            result.add("mednafen/vb/vip.c")
        if core == "mednafen_lynx":
            result.update(("mednafen/lynx/mikie.cpp", "mednafen/lynx/susie.cpp"))
        return result
    raise ValueError(f"No source evidence recipe for {core}")


def prepare_hotpaths(root, core):
    if core in PATCHES:
        prepare_remaining(root, core, replace_once)
        return
    if core == "bsnes":
        prepare_bsnes(root)
    elif core == "mesen":
        path = root / "Libretro/libretro.cpp"
        source = path.read_bytes().decode("utf-8")
        source = replace_once(source, MESEN_OLD, MESEN_NEW, "Mesen save-state copy")
        video = root / "Core/DefaultVideoFilter.cpp"
        video_source = replace_once(video.read_bytes().decode("utf-8"),
                                    MESEN_SCANLINE_OLD, MESEN_SCANLINE_NEW, "Mesen scanline palette")
        video.write_bytes(video_source.encode("utf-8"))
        path.write_bytes(source.encode("utf-8"))
    elif core in {"mednafen_pce_fast", "mednafen_supergrafx"}:
        relative, old, new = {
            "mednafen_pce_fast": ("libretro.c", PCE_OLD, PCE_NEW),
            "mednafen_supergrafx": ("libretro.cpp", SGX_OLD, SGX_NEW),
        }[core]
        path = root / relative
        source = replace_once(path.read_bytes().decode("utf-8"), old, new, core)
        if core == "mednafen_pce_fast":
            vdc = root / "mednafen/pce_fast/vdc.c"
            vdc_source = vdc.read_bytes().decode("utf-8")
            for before, after in ((PCE_SPRITE_HEADER_OLD, PCE_SPRITE_HEADER_NEW),
                                  (PCE_SPRITE_LOOP_OLD, PCE_SPRITE_LOOP_NEW),
                                  (PCE_SAT_DMA_OLD, PCE_SAT_DMA_NEW)):
                vdc_source = replace_once(vdc_source, before, after, "PCE Fast sprite blend")
            vdc.write_bytes(vdc_source.encode("utf-8"))
        if core == "mednafen_supergrafx":
            vdc = root / "mednafen/pce_fast/vdc.cpp"
            vdc_source = replace_once(vdc.read_bytes().decode("utf-8"),
                                      SGX_VDC_OLD, SGX_VDC_NEW, "SuperGrafx VDC cache")
            vdc_source = replace_once(vdc_source, SGX_VPC_OLD, SGX_VPC_NEW,
                                      "SuperGrafx VPC priority spans")
            for before, after in ((SGX_SPRITE_HEADER_OLD, SGX_SPRITE_HEADER_NEW),
                                  (SGX_SPRITE_LOOP_OLD, SGX_SPRITE_LOOP_NEW),
                                  (SGX_SAT_DMA_OLD, SGX_SAT_DMA_NEW)):
                vdc_source = replace_once(vdc_source, before, after, "SuperGrafx sprite blend")
            inner = root / "mednafen/pce_fast/vpc_mix_inner.inc"
            if inner.read_bytes().decode("utf-8") != SGX_VPC_INNER_OLD:
                raise ValueError("SuperGrafx VPC inner mixer changed")
            inner.write_bytes(SGX_VPC_INNER_NEW.encode("utf-8"))
            vdc.write_bytes(vdc_source.encode("utf-8"))
        path.write_bytes(source.encode("utf-8"))
    elif core not in {"mednafen_ngp", "mednafen_wswan", "mednafen_vb", "mednafen_lynx"}:
        raise ValueError(f"No reviewed source-level hotpath patch for {core}")
    if core in {"mednafen_ngp", "mednafen_wswan", "mednafen_vb", "mednafen_lynx"}:
        prepare_fixed_states(root, core)

