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

SAMEBOY_OLD = """            unsigned pitch = GB_get_screen_width(&gameboy[0]) * emulated_devices;
            unsigned pixels_per_device = GB_get_screen_width(&gameboy[0]) * GB_get_screen_height(&gameboy[0]);
            for (int y = 0; y < GB_get_screen_height(&gameboy[0]); y++) {
                for (unsigned i = 0; i < emulated_devices; i++) {
                    memcpy(frame_buf_copy + y * pitch + GB_get_screen_width(&gameboy[0]) * i,
                           frame_buf + pixels_per_device * i + y * GB_get_screen_width(&gameboy[0]),
                           GB_get_screen_width(&gameboy[0]) * sizeof(uint32_t));
                }
            }

            video_cb(frame_buf_copy, GB_get_screen_width(&gameboy[0]) * emulated_devices, GB_get_screen_height(&gameboy[0]), GB_get_screen_width(&gameboy[0]) * emulated_devices * sizeof(uint32_t));"""
SAMEBOY_NEW = """            const unsigned width = GB_get_screen_width(&gameboy[0]);
            const unsigned height = GB_get_screen_height(&gameboy[0]);
            const unsigned devices = emulated_devices;
            const size_t row_bytes = (size_t)width * sizeof(uint32_t);
            const size_t pitch = (size_t)width * devices;
            const size_t pixels_per_device = (size_t)width * height;
            for (unsigned y = 0; y < height; y++) {
                uint32_t *dst = frame_buf_copy + y * pitch;
                const uint32_t *src = frame_buf + (size_t)y * width;
                for (unsigned i = 0; i < devices; i++) {
                    memcpy(dst + (size_t)i * width, src + (size_t)i * pixels_per_device, row_bytes);
                }
            }

            video_cb(frame_buf_copy, width * devices, height, pitch * sizeof(uint32_t));"""


# SameBoy: bounded-progress audio submission and allocation-safe stereo writes.
SAMEBOY_AUDIO_OLD = "static void ensure_output_audio_buffer_capacity(int32_t capacity)\n{\n    if (capacity <= output_audio_buffer.capacity) {\n        return;\n    }\n    output_audio_buffer.data = realloc(\n        output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\n    output_audio_buffer.capacity = capacity;\n    log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\n}\n\nstatic void init_output_audio_buffer(int32_t capacity)\n{\n    output_audio_buffer.data = NULL;\n    output_audio_buffer.size = 0;\n    output_audio_buffer.capacity = 0;\n    ensure_output_audio_buffer_capacity(capacity);\n}\n\nstatic void free_output_audio_buffer()\n{\n    free(output_audio_buffer.data);\n    output_audio_buffer.data = NULL;\n    output_audio_buffer.size = 0;\n    output_audio_buffer.capacity = 0;\n}\n\nstatic void upload_output_audio_buffer()\n{\n    int32_t remaining_frames = output_audio_buffer.size / 2;\n    int16_t *buf_pos = output_audio_buffer.data;\n\n    while (remaining_frames > 0) {\n        size_t uploaded_frames = audio_batch_cb(buf_pos, remaining_frames);\n        buf_pos += uploaded_frames * 2;\n        remaining_frames -= uploaded_frames;\n    }\n    output_audio_buffer.size = 0;\n}\n\nstatic void audio_callback(GB_gameboy_t *gb, GB_sample_t *sample)\n{\n    if (!(audio_out == GB_1 && gb == &gameboy[0]) &&\n        !(audio_out == GB_2 && gb == &gameboy[1])) {\n        return;\n    }\n\n    if (output_audio_buffer.capacity - output_audio_buffer.size < 2) {\n        ensure_output_audio_buffer_capacity(output_audio_buffer.capacity * 1.5);\n    }\n\n    output_audio_buffer.data[output_audio_buffer.size++] = sample->left;\n    output_audio_buffer.data[output_audio_buffer.size++] = sample->right;\n}\n\n"
SAMEBOY_AUDIO_NEW = "static bool ensure_output_audio_buffer_capacity(int32_t capacity)\n{\n    if (capacity <= output_audio_buffer.capacity)\n        return true;\n    if (capacity < 0 || (size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\n        return false;\n    int16_t *data = realloc(output_audio_buffer.data,\n                            (size_t)capacity * sizeof(*output_audio_buffer.data));\n    if (!data)\n        return false;\n    output_audio_buffer.data = data;\n    output_audio_buffer.capacity = capacity;\n    log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\n    return true;\n}\n\nstatic void init_output_audio_buffer(int32_t capacity)\n{\n    output_audio_buffer.data = NULL;\n    output_audio_buffer.size = 0;\n    output_audio_buffer.capacity = 0;\n    ensure_output_audio_buffer_capacity(capacity);\n}\n\nstatic void free_output_audio_buffer()\n{\n    free(output_audio_buffer.data);\n    output_audio_buffer.data = NULL;\n    output_audio_buffer.size = 0;\n    output_audio_buffer.capacity = 0;\n}\n\nstatic void upload_output_audio_buffer()\n{\n    size_t remaining = (size_t)output_audio_buffer.size / 2;\n    const int16_t *pos = output_audio_buffer.data;\n    while (remaining && audio_batch_cb) {\n        const size_t accepted = audio_batch_cb(pos, remaining);\n        /* The frontend may be backpressured during pause or teardown.\n         * Drop the rejected suffix rather than spin or accumulate latency. */\n        if (!accepted || accepted > remaining)\n            break;\n        pos += accepted * 2;\n        remaining -= accepted;\n    }\n    output_audio_buffer.size = 0;\n}\n\nstatic void audio_callback(GB_gameboy_t *gb, GB_sample_t *sample)\n{\n    if (!(audio_out == GB_1 && gb == &gameboy[0]) &&\n        !(audio_out == GB_2 && gb == &gameboy[1])) {\n        return;\n    }\n\n    const int32_t size = output_audio_buffer.size;\n    if (output_audio_buffer.capacity - size < 2) {\n        /* Rare slow path: integer growth, minimum two samples, no overflow\n         * or loss of the old allocation when realloc fails. */\n        if (size > INT32_MAX - 2)\n            return;\n        const int32_t capacity = output_audio_buffer.capacity;\n        const int32_t half = capacity / 2;\n        int32_t next = capacity > INT32_MAX - half ? INT32_MAX : capacity + half;\n        if (next < size + 2)\n            next = size + 2;\n        if (!ensure_output_audio_buffer_capacity(next))\n            return;\n    }\n\n    int16_t *dst = output_audio_buffer.data + size;\n    dst[0] = sample->left;\n    dst[1] = sample->right;\n    output_audio_buffer.size = size + 2;\n}\n\n"


PCE_OLD = "if (input_state_cb(j, RETRO_DEVICE_JOYPAD, 0, map[i]))"
PCE_NEW = """if (libretro_supports_bitmasks ?
                   (joy_bits[j] & (1u << map[i])) != 0 :
                   input_state_cb(j, RETRO_DEVICE_JOYPAD, 0, map[i]) != 0)"""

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
    source = replace_once(source, FIXED_WRITE_OLD, FIXED_WRITE_NEW, core + " bounds guard")
    source = replace_once(source, FIXED_GROW_OLD, FIXED_GROW_NEW, core + " allocation guard")
    old = FIXED_RETRO_OLD
    if core == "mednafen_vb":
        old = old.replace("   st.initial_malloc = 0;\n", "")
    frontend = replace_once(frontend, old, FIXED_RETRO_NEW, core + " zero-copy serialize")
    # Validate every upstream anchor before writing any file, including the
    # graphics hotpaths. A failed updater probe must leave the checkout intact.
    pending = {state: source + FIXED_SAVE, header: declarations, entry: frontend}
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
                         (VB_SELECT_OLD, VB_SELECT_NEW), (VB_CALL_OLD, VB_CALL_NEW),
                         (VB_PRESCALE_OLD, VB_PRESCALE_NEW)):
            pixels = replace_once(pixels, old, new, core + " VIP brightness/LUT")
        pending[graphics] = pixels
    if core == "mednafen_lynx":
        graphics = root / "mednafen/lynx/mikie.cpp"
        pixels = graphics.read_bytes().decode("utf-8")
        pending[graphics] = replace_once(pixels, LYNX_LINE_OLD, LYNX_LINE_NEW,
                                         core + " scanline palette")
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
        return {"Libretro/libretro.cpp"}
    if core == "sameboy":
        return {"libretro/libretro.c"}
    if core == "mednafen_pce_fast":
        return {"libretro.c"}
    if core == "mednafen_supergrafx":
        return {"libretro.cpp", "mednafen/pce_fast/vdc.cpp"}
    if core in {"mednafen_ngp", "mednafen_wswan", "mednafen_vb", "mednafen_lynx"}:
        result = {"mednafen/state.h",
                  "mednafen/state.cpp" if core == "mednafen_lynx" else "mednafen/state.c",
                  "libretro.cpp" if core in {"mednafen_vb", "mednafen_lynx"} else "libretro.c"}
        if core == "mednafen_ngp":
            result.add("mednafen/ngp/gfx.c")
        if core == "mednafen_vb":
            result.add("mednafen/vb/vip.c")
        if core == "mednafen_lynx":
            result.add("mednafen/lynx/mikie.cpp")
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
        path.write_bytes(replace_once(source, MESEN_OLD, MESEN_NEW, "Mesen save-state copy").encode("utf-8"))
    elif core == "sameboy":
        path = root / "libretro/libretro.c"
        source = path.read_bytes().decode("utf-8")
        source = replace_once(source, SAMEBOY_OLD, SAMEBOY_NEW, "SameBoy dual-screen blit")
        source = replace_once(source, SAMEBOY_AUDIO_OLD, SAMEBOY_AUDIO_NEW, "SameBoy audio buffer")
        path.write_bytes(source.encode("utf-8"))
    elif core in {"mednafen_pce_fast", "mednafen_supergrafx"}:
        relative, old, new = {
            "mednafen_pce_fast": ("libretro.c", PCE_OLD, PCE_NEW),
            "mednafen_supergrafx": ("libretro.cpp", SGX_OLD, SGX_NEW),
        }[core]
        path = root / relative
        source = replace_once(path.read_bytes().decode("utf-8"), old, new, core)
        if core == "mednafen_supergrafx":
            vdc = root / "mednafen/pce_fast/vdc.cpp"
            vdc_source = replace_once(vdc.read_bytes().decode("utf-8"),
                                      SGX_VDC_OLD, SGX_VDC_NEW, "SuperGrafx VDC cache")
            vdc.write_bytes(vdc_source.encode("utf-8"))
        path.write_bytes(source.encode("utf-8"))
    elif core not in {"mednafen_ngp", "mednafen_wswan", "mednafen_vb", "mednafen_lynx"}:
        raise ValueError(f"No reviewed source-level hotpath patch for {core}")
    if core in {"mednafen_ngp", "mednafen_wswan", "mednafen_vb", "mednafen_lynx"}:
        prepare_fixed_states(root, core)

