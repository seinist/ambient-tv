"""Pin-checked additional core hotpaths; no changes to emulated clocks or default core options."""

PATCHES = {
    "vecx": [["libretro.c","   poll_cb();\n\n   /* Player 1 */\n   alg_jch0 = 128;\n   if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_LEFT))\n      alg_jch0 = 0x00;\n   else if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_RIGHT))\n      alg_jch0 = 0xff;\n\n   alg_jch1 = 128;\n   if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_UP))\n      alg_jch1 = 0xff;\n   else if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_DOWN))\n      alg_jch1 = 0x00;\n\n   if (alg_jch0 == 128 && alg_jch1 == 128)\n   {\n      alg_jch0 = (unsigned)(128 + input_state_cb(0, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_X) / 256);\n      alg_jch1 = (unsigned)(128 - input_state_cb(0, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_Y) / 256);\n   }\n\n   if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_A ))\n      buttons &= ~0x01;\n   if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_B ))\n      buttons &= ~0x02;\n   if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_X ))\n      buttons &= ~0x04;\n   if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_Y ))\n      buttons &= ~0x08;\n\n   /* Player 2 */\n   alg_jch2 = 128;\n   if (input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_LEFT))\n      alg_jch2 = 0x00;\n   else if (input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_RIGHT))\n      alg_jch2 = 0xff;\n\n   alg_jch3 = 128;\n   if (input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_UP))\n      alg_jch3 = 0xff;\n   else if (input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_DOWN))\n      alg_jch3 = 0x00;\n\n   if (alg_jch2 == 128 && alg_jch3 == 128)\n   {\n      alg_jch2 = (unsigned)(128 + input_state_cb(1, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_X) / 256);\n      alg_jch3 = (unsigned)(128 - input_state_cb(1, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_Y) / 256);\n   }\n\n   if (input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_A ))\n      buttons &= ~0x10;\n   if (input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_B ))\n      buttons &= ~0x20;\n   if (input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_X ))\n      buttons &= ~0x40;\n   if (input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_Y ))\n      buttons &= ~0x80;\n\n","   poll_cb();\n   const bool ambient_masks = environ_cb && environ_cb(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS, NULL);\n   const uint16_t ambient_pad0 = ambient_masks ? (uint16_t)input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK) : 0;\n   const uint16_t ambient_pad1 = ambient_masks ? (uint16_t)input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK) : 0;\n\n   /* Player 1 */\n   alg_jch0 = 128;\n   if ((ambient_masks ? (ambient_pad0 & (1u << RETRO_DEVICE_ID_JOYPAD_LEFT)) : input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_LEFT)))\n      alg_jch0 = 0x00;\n   else if ((ambient_masks ? (ambient_pad0 & (1u << RETRO_DEVICE_ID_JOYPAD_RIGHT)) : input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_RIGHT)))\n      alg_jch0 = 0xff;\n\n   alg_jch1 = 128;\n   if ((ambient_masks ? (ambient_pad0 & (1u << RETRO_DEVICE_ID_JOYPAD_UP)) : input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_UP)))\n      alg_jch1 = 0xff;\n   else if ((ambient_masks ? (ambient_pad0 & (1u << RETRO_DEVICE_ID_JOYPAD_DOWN)) : input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_DOWN)))\n      alg_jch1 = 0x00;\n\n   if (alg_jch0 == 128 && alg_jch1 == 128)\n   {\n      alg_jch0 = (unsigned)(128 + input_state_cb(0, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_X) / 256);\n      alg_jch1 = (unsigned)(128 - input_state_cb(0, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_Y) / 256);\n   }\n\n   if ((ambient_masks ? (ambient_pad0 & (1u << RETRO_DEVICE_ID_JOYPAD_A)) : input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_A)))\n      buttons &= ~0x01;\n   if ((ambient_masks ? (ambient_pad0 & (1u << RETRO_DEVICE_ID_JOYPAD_B)) : input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_B)))\n      buttons &= ~0x02;\n   if ((ambient_masks ? (ambient_pad0 & (1u << RETRO_DEVICE_ID_JOYPAD_X)) : input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_X)))\n      buttons &= ~0x04;\n   if ((ambient_masks ? (ambient_pad0 & (1u << RETRO_DEVICE_ID_JOYPAD_Y)) : input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_Y)))\n      buttons &= ~0x08;\n\n   /* Player 2 */\n   alg_jch2 = 128;\n   if ((ambient_masks ? (ambient_pad1 & (1u << RETRO_DEVICE_ID_JOYPAD_LEFT)) : input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_LEFT)))\n      alg_jch2 = 0x00;\n   else if ((ambient_masks ? (ambient_pad1 & (1u << RETRO_DEVICE_ID_JOYPAD_RIGHT)) : input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_RIGHT)))\n      alg_jch2 = 0xff;\n\n   alg_jch3 = 128;\n   if ((ambient_masks ? (ambient_pad1 & (1u << RETRO_DEVICE_ID_JOYPAD_UP)) : input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_UP)))\n      alg_jch3 = 0xff;\n   else if ((ambient_masks ? (ambient_pad1 & (1u << RETRO_DEVICE_ID_JOYPAD_DOWN)) : input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_DOWN)))\n      alg_jch3 = 0x00;\n\n   if (alg_jch2 == 128 && alg_jch3 == 128)\n   {\n      alg_jch2 = (unsigned)(128 + input_state_cb(1, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_X) / 256);\n      alg_jch3 = (unsigned)(128 - input_state_cb(1, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_Y) / 256);\n   }\n\n   if ((ambient_masks ? (ambient_pad1 & (1u << RETRO_DEVICE_ID_JOYPAD_A)) : input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_A)))\n      buttons &= ~0x10;\n   if ((ambient_masks ? (ambient_pad1 & (1u << RETRO_DEVICE_ID_JOYPAD_B)) : input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_B)))\n      buttons &= ~0x20;\n   if ((ambient_masks ? (ambient_pad1 & (1u << RETRO_DEVICE_ID_JOYPAD_X)) : input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_X)))\n      buttons &= ~0x40;\n   if ((ambient_masks ? (ambient_pad1 & (1u << RETRO_DEVICE_ID_JOYPAD_Y)) : input_state_cb(1, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_Y)))\n      buttons &= ~0x80;\n\n"]],
    "o2em": [["libretro.c","#include <string.h>\n","#include <string.h>\n#if defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_O2EM_NEON 1\n#endif\n"],["libretro.c","   for (y = 0; y < EMUHEIGHT; y++)\n   {\n      for (x = 0; x < EMUWIDTH; x++)\n      {\n","   for (y = 0; y < EMUHEIGHT; y++)\n   {\n      x = 0;\n#ifdef AMBIENT_O2EM_NEON\n#if defined(SUPPORT_ABGR1555)\n      const uint16x8_t mask = vdupq_n_u16(0x521);\n#else\n      const uint16x8_t mask = vdupq_n_u16(0x821);\n#endif\n      for (; x + 8 <= EMUWIDTH; x += 8)\n      {\n         const uint16x8_t a = vld1q_u16(curr);\n         const uint16x8_t b = vld1q_u16(prev);\n         const uint16x8_t correction = vandq_u16(veorq_u16(a, b), mask);\n         /* Parity of correction is parity of a+b. Widening sum is equivalent\n          * to unsigned halving add plus rounded halving of correction. */\n         vst1q_u16(prev, a);\n         vst1q_u16(curr, vaddq_u16(vhaddq_u16(a, b), vrshrq_n_u16(correction, 1)));\n         curr += 8;\n         prev += 8;\n      }\n#endif\n      for (; x < EMUWIDTH; x++)\n      {\n"],["libretro.c","static void update_input_virtual_keyboard(unsigned joypad_bits)\n{\n  bool select = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_SELECT)) >> RETRO_DEVICE_ID_JOYPAD_SELECT;\n  bool start  = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_START)) >> RETRO_DEVICE_ID_JOYPAD_START;\n  bool y      = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_Y)) >> RETRO_DEVICE_ID_JOYPAD_Y;\n  bool up     = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_UP)) >> RETRO_DEVICE_ID_JOYPAD_UP;\n  bool down   = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_DOWN)) >> RETRO_DEVICE_ID_JOYPAD_DOWN;\n  bool left   = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_LEFT)) >> RETRO_DEVICE_ID_JOYPAD_LEFT;\n  bool right  = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_RIGHT)) >> RETRO_DEVICE_ID_JOYPAD_RIGHT;\n  bool b      = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_B)) >> RETRO_DEVICE_ID_JOYPAD_B;\n  bool click  = input_state_cb(2, RETRO_DEVICE_POINTER, 0, RETRO_DEVICE_ID_POINTER_PRESSED);\n\n  /* Show the virtual keyboard? */\n  if (select && !last_btn_state.select)\n  {\n     vkb_show = !vkb_show;\n     /* Release current key when virtual keyboard hidden */\n     if (!vkb_show)\n        key[vkb_get_current_key_scancode()] = false;\n  }\n\n  if (vkb_show)\n  {\n     /* Move keyboard */\n     if (y && !last_btn_state.y)\n        vkb_set_virtual_keyboard_position((vkb_get_virtual_keyboard_position() + 1) % 2);\n\n     /* Direct click on the keyboard (touch screen) */\n     if (click)\n     {\n        int xpointer, ypointer;\n        xpointer = input_state_cb(2, RETRO_DEVICE_POINTER, 0, RETRO_DEVICE_ID_POINTER_X);\n        ypointer = input_state_cb(2, RETRO_DEVICE_POINTER, 0, RETRO_DEVICE_ID_POINTER_Y);\n        pointerToScreenCoordinates(&xpointer, &ypointer);\n\n        /* A key was touched: act as if the \"Action\" button was pushed */\n        if (vkb_move_at(xpointer, ypointer))\n           b = true;\n     }\n\n     /* Press key */\n     if ((b && !last_btn_state.b) || (!b && last_btn_state.b))\n        key[vkb_get_current_key_scancode()] = b;\n\n     if (!b)\n     {\n        /* Move current key */\n        if (right && !last_btn_state.right)\n           vkb_move_key(VKB_MOVE_RIGHT);\n        else if (left && !last_btn_state.left)\n           vkb_move_key(VKB_MOVE_LEFT);\n        else if (down && !last_btn_state.down)\n           vkb_move_key(VKB_MOVE_DOWN);\n        else if (up && !last_btn_state.up)\n           vkb_move_key(VKB_MOVE_UP);\n\n        /* If start is pressed than press the Enter key */\n        if ((start && !last_btn_state.start) || (!start && last_btn_state.start))\n           key[RETROK_RETURN] = start;\n     }\n  }\n\n  last_btn_state.select = select;\n  last_btn_state.start  = start;\n  last_btn_state.y      = y;\n  last_btn_state.b      = b;\n  last_btn_state.left   = left;\n  last_btn_state.right  = right;\n  last_btn_state.up     = up;\n  last_btn_state.down   = down;\n}","static void update_input_virtual_keyboard(unsigned joypad_bits)\n{\n  bool select = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_SELECT)) >> RETRO_DEVICE_ID_JOYPAD_SELECT;\n  bool start  = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_START)) >> RETRO_DEVICE_ID_JOYPAD_START;\n  bool y      = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_Y)) >> RETRO_DEVICE_ID_JOYPAD_Y;\n  bool up     = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_UP)) >> RETRO_DEVICE_ID_JOYPAD_UP;\n  bool down   = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_DOWN)) >> RETRO_DEVICE_ID_JOYPAD_DOWN;\n  bool left   = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_LEFT)) >> RETRO_DEVICE_ID_JOYPAD_LEFT;\n  bool right  = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_RIGHT)) >> RETRO_DEVICE_ID_JOYPAD_RIGHT;\n  bool b      = (joypad_bits & (1 << RETRO_DEVICE_ID_JOYPAD_B)) >> RETRO_DEVICE_ID_JOYPAD_B;\n  bool click  = input_state_cb(2, RETRO_DEVICE_POINTER, 0, RETRO_DEVICE_ID_POINTER_PRESSED);\n\n  /* Show the virtual keyboard? */\n  if (select && !last_btn_state.select)\n  {\n     vkb_show = !vkb_show;\n     /* Release virtual keys when the overlay closes. A physical Return\n      * may remain held independently of the virtual keyboard. */\n     if (!vkb_show)\n     {\n        key[vkb_get_current_key_scancode()] = false;\n        key[RETROK_RETURN] = input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, RETROK_RETURN) != 0;\n     }\n  }\n\n  if (vkb_show)\n  {\n     /* Move keyboard */\n     if (y && !last_btn_state.y)\n        vkb_set_virtual_keyboard_position((vkb_get_virtual_keyboard_position() + 1) % 2);\n\n     /* Direct click on the keyboard (touch screen) */\n     if (click)\n     {\n        int xpointer, ypointer;\n        xpointer = input_state_cb(2, RETRO_DEVICE_POINTER, 0, RETRO_DEVICE_ID_POINTER_X);\n        ypointer = input_state_cb(2, RETRO_DEVICE_POINTER, 0, RETRO_DEVICE_ID_POINTER_Y);\n        pointerToScreenCoordinates(&xpointer, &ypointer);\n\n        /* A key was touched: act as if the \"Action\" button was pushed */\n        if (vkb_move_at(xpointer, ypointer))\n           b = true;\n     }\n\n     /* Press key */\n     if ((b && !last_btn_state.b) || (!b && last_btn_state.b))\n        key[vkb_get_current_key_scancode()] = b;\n\n     if (!b)\n     {\n        /* Move current key */\n        if (right && !last_btn_state.right)\n           vkb_move_key(VKB_MOVE_RIGHT);\n        else if (left && !last_btn_state.left)\n           vkb_move_key(VKB_MOVE_LEFT);\n        else if (down && !last_btn_state.down)\n           vkb_move_key(VKB_MOVE_DOWN);\n        else if (up && !last_btn_state.up)\n           vkb_move_key(VKB_MOVE_UP);\n\n     }\n     /* Return has three independent sources. Sample their levels rather\n      * than losing a START release while the action button is held. */\n     key[RETROK_RETURN] = start ||\n        (b && vkb_get_current_key_scancode() == RETROK_RETURN) ||\n        input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, RETROK_RETURN);\n  }\n\n  last_btn_state.select = select;\n  last_btn_state.start  = start;\n  last_btn_state.y      = y;\n  last_btn_state.b      = b;\n  last_btn_state.left   = left;\n  last_btn_state.right  = right;\n  last_btn_state.up     = up;\n  last_btn_state.down   = down;\n}"],["libretro.c","   /* Get ROM CRC */\n   app_data.crc = encoding_crc32(0, data, size);","   /* Validate bank geometry before hashing or indexing rom_table[nb-1].\n    * MegaCART uses its separately allocated one-megabyte backing store. */\n   const bool ambient_mega = size >= 32768 && size <= 1048576 &&\n                             (size & (size - 1)) == 0;\n   const size_t ambient_banks = sizeof(rom_table) / sizeof(rom_table[0]);\n   const bool ambient_standard = size != 0 &&\n       (size % 3072 == 0 ? size / 3072 <= ambient_banks :\n        size % 2048 == 0 && size / 2048 <= ambient_banks);\n   if (!data || (!ambient_mega && !ambient_standard))\n   {\n      log_cb(RETRO_LOG_ERROR, \"[O2EM]: Invalid ROM bank geometry.\\n\");\n      return false;\n   }\n\n   /* Get ROM CRC */\n   app_data.crc = encoding_crc32(0, data, size);"],["libretro.c","#define BLEND_FRAMES_GHOST(persistence)                                                               \\\n{                                                                                                     \\\n   uint16_t *curr = mbmp;                                                                             \\\n   uint16_t *prev = mbmp_prev;                                                                        \\\n   size_t x, y;                                                                                       \\\n                                                                                                      \\\n   for (y = 0; y < EMUHEIGHT; y++)                                                                    \\\n   {                                                                                                  \\\n      for (x = 0; x < EMUWIDTH; x++)                                                                  \\\n      {                                                                                               \\\n         /* Get colours from current + previous frames */                                             \\\n         uint16_t color_curr = *(curr);                                                               \\\n         uint16_t color_prev = *(prev);                                                               \\\n                                                                                                      \\\n         /* Unpack colours */                                                                         \\\n         uint16_t r_curr     = (color_curr      ) & 0x1F;                                             \\\n         uint16_t g_curr     = (color_curr >>  5) & 0x1F;                                             \\\n         uint16_t b_curr     = (color_curr >> 10) & 0x1F;                                             \\\n                                                                                                      \\\n         uint16_t r_prev     = (color_curr      ) & 0x1F;                                             \\\n         uint16_t g_prev     = (color_curr >>  5) & 0x1F;                                             \\\n         uint16_t b_prev     = (color_curr >> 10) & 0x1F;                                             \\\n                                                                                                      \\\n         /* Mix colors */                                                                             \\\n         uint16_t r_mix      = ((r_curr * (128 - persistence)) >> 7) + ((r_prev * persistence) >> 7); \\\n         uint16_t g_mix      = ((g_curr * (128 - persistence)) >> 7) + ((g_prev * persistence) >> 7); \\\n         uint16_t b_mix      = ((b_curr * (128 - persistence)) >> 7) + ((b_prev * persistence) >> 7); \\\n                                                                                                      \\\n         /* Output colour is the maximum of the input                                                 \\\n          * and decayed values */                                                                     \\\n         uint16_t r_out      = (r_mix > r_curr) ? r_mix : r_curr;                                     \\\n         uint16_t g_out      = (g_mix > g_curr) ? g_mix : g_curr;                                     \\\n         uint16_t b_out      = (b_mix > b_curr) ? b_mix : b_curr;                                     \\\n         uint16_t color_out  = b_out << 10 | g_out << 5 | r_out;                                      \\\n                                                                                                      \\\n         /* Assign colour and store for next frame */                                                 \\\n         *(prev++)           = color_out;                                                             \\\n         *(curr++)           = color_out;                                                             \\\n      }                                                                                               \\\n                                                                                                      \\\n      curr += (TEX_WIDTH - EMUWIDTH);                                                                 \\\n      prev += (TEX_WIDTH - EMUWIDTH);                                                                 \\\n   }                                                                                                  \\\n}","#define BLEND_FRAMES_GHOST(persistence)                                                               \\\n{                                                                                                     \\\n   uint16_t *curr = mbmp;                                                                             \\\n   uint16_t *prev = mbmp_prev;                                                                        \\\n   size_t x, y;                                                                                       \\\n                                                                                                      \\\n   for (y = 0; y < EMUHEIGHT; y++)                                                                    \\\n   {                                                                                                  \\\n      for (x = 0; x < EMUWIDTH; x++)                                                                  \\\n      {                                                                                               \\\n         /* Get colours from current + previous frames */                                             \\\n         uint16_t color_curr = *(curr);                                                               \\\n         uint16_t color_prev = *(prev);                                                               \\\n                                                                                                      \\\n         /* Unpack colours */                                                                         \\\n         uint16_t r_curr     = (color_curr      ) & 0x1F;                                             \\\n         uint16_t g_curr     = (color_curr >>  5) & 0x1F;                                             \\\n         uint16_t b_curr     = (color_curr >> 10) & 0x1F;                                             \\\n                                                                                                      \\\n         uint16_t r_prev     = (color_prev      ) & 0x1F;                                             \\\n         uint16_t g_prev     = (color_prev >>  5) & 0x1F;                                             \\\n         uint16_t b_prev     = (color_prev >> 10) & 0x1F;                                             \\\n                                                                                                      \\\n         /* Mix colors */                                                                             \\\n         uint16_t r_mix      = ((r_curr * (128 - persistence)) >> 7) + ((r_prev * persistence) >> 7); \\\n         uint16_t g_mix      = ((g_curr * (128 - persistence)) >> 7) + ((g_prev * persistence) >> 7); \\\n         uint16_t b_mix      = ((b_curr * (128 - persistence)) >> 7) + ((b_prev * persistence) >> 7); \\\n                                                                                                      \\\n         /* Output colour is the maximum of the input                                                 \\\n          * and decayed values */                                                                     \\\n         uint16_t r_out      = (r_mix > r_curr) ? r_mix : r_curr;                                     \\\n         uint16_t g_out      = (g_mix > g_curr) ? g_mix : g_curr;                                     \\\n         uint16_t b_out      = (b_mix > b_curr) ? b_mix : b_curr;                                     \\\n         uint16_t color_out  = b_out << 10 | g_out << 5 | r_out;                                      \\\n                                                                                                      \\\n         /* Assign colour and store for next frame */                                                 \\\n         *(prev++)           = color_out;                                                             \\\n         *(curr++)           = color_out;                                                             \\\n      }                                                                                               \\\n                                                                                                      \\\n      curr += (TEX_WIDTH - EMUWIDTH);                                                                 \\\n      prev += (TEX_WIDTH - EMUWIDTH);                                                                 \\\n   }                                                                                                  \\\n}"],["libretro.c","static void upate_audio(void)\n{\n   uint8_t *audio_samples_ptr = soundBuffer;\n   int16_t *audio_out_ptr     = audioOutBuffer;\n   size_t i;\n\n   /* Convert 8u mono to 16s stereo */\n   if (low_pass_enabled)\n   {\n      /* Restore previous sample */\n      int32_t low_pass = low_pass_prev;\n      /* Single-pole low-pass filter (6 dB/octave) */\n      int32_t factor_a = low_pass_range;\n      int32_t factor_b = 0x10000 - factor_a;\n\n      for(i = 0; i < SOUND_BUFFER_LEN; i += 3)\n      {\n         /* 3:2 decimation to 2/3 of the internal rate for resampler\n          * performance, at uniform output positions: each triplet\n          * (a,b,c) emits a and (b+c)/2, the exact positions 0 and 1.5,\n          * so decimation adds no timing jitter. Samples are unipolar\n          * with 0 as silence (see audio_process()); scale from zero so\n          * silence stays at 0. Peak at 100% volume is +30720. */\n         int32_t s[2];\n         size_t k;\n         s[0] = audio_samples_ptr[0];\n         s[1] = (audio_samples_ptr[1] + audio_samples_ptr[2] + 1) >> 1;\n         audio_samples_ptr += 3;\n\n         for (k = 0; k < 2; k++)\n         {\n            int16_t sample16 = (int16_t)((s[k] * audio_volume * 128) / 100);\n\n            /* Apply low-pass filter */\n            low_pass = (low_pass * factor_a) + (sample16 * factor_b);\n\n            /* 16.16 fixed point */\n            low_pass >>= 16;\n\n            /* Update output buffer */\n            *(audio_out_ptr++) = (int16_t)low_pass;\n            *(audio_out_ptr++) = (int16_t)low_pass;\n         }\n      }\n\n      /* Save last sample for next frame */\n      low_pass_prev = low_pass;\n   }\n   else\n   {\n      for(i = 0; i < SOUND_BUFFER_LEN; i += 3)\n      {\n         /* 3:2 decimation at uniform output positions, as above */\n         int32_t s[2];\n         size_t k;\n         s[0] = audio_samples_ptr[0];\n         s[1] = (audio_samples_ptr[1] + audio_samples_ptr[2] + 1) >> 1;\n         audio_samples_ptr += 3;\n\n         for (k = 0; k < 2; k++)\n         {\n            int16_t sample16 = (int16_t)((s[k] * audio_volume * 128) / 100);\n            *(audio_out_ptr++) = (int16_t)sample16;\n            *(audio_out_ptr++) = (int16_t)sample16;\n         }\n      }\n   }\n\n","static void ambient_o2em_convert_audio(const uint8_t *input, int16_t *output,\n      size_t length, int16_t volume, bool filtered, int32_t factor_a,\n      int32_t *previous)\n{\n   /* The 8-bit domain fits in 512 bytes. Rebuild only on an option change. */\n   static int16_t cached_volume = -1;\n   static int16_t scale[256];\n   size_t i = 0;\n   if (cached_volume != volume)\n   {\n      for (unsigned sample = 0; sample < 256; ++sample)\n         scale[sample] = (int16_t)((sample * (int32_t)volume * 128) / 100);\n      cached_volume = volume;\n   }\n   if (filtered)\n   {\n      int32_t low_pass = *previous;\n      const int32_t factor_b = 0x10000 - factor_a;\n      for (; i + 3 <= length; i += 3)\n      {\n         const int16_t a = scale[input[0]];\n         const int16_t b = scale[(input[1] + input[2] + 1) >> 1];\n         input += 3;\n         low_pass = (low_pass * factor_a + a * factor_b) >> 16;\n         *output++ = (int16_t)low_pass;\n         *output++ = (int16_t)low_pass;\n         low_pass = (low_pass * factor_a + b * factor_b) >> 16;\n         *output++ = (int16_t)low_pass;\n         *output++ = (int16_t)low_pass;\n      }\n      *previous = low_pass;\n      return;\n   }\n#ifdef AMBIENT_O2EM_NEON\n   /* Eight triplets -> sixteen stereo samples; exactly the scalar rounding. */\n   if (volume == 100)\n      for (; i + 24 <= length; i += 24)\n      {\n         const uint8x8x3_t samples = vld3_u8(input);\n         const int16x8_t a = vreinterpretq_s16_u16(vshll_n_u8(samples.val[0], 7));\n         const int16x8_t b = vreinterpretq_s16_u16(vshll_n_u8(vrhadd_u8(samples.val[1], samples.val[2]), 7));\n         const int16x8x4_t stereo = {{a, a, b, b}};\n         vst4q_s16(output, stereo);\n         input += 24;\n         output += 32;\n      }\n#endif\n   for (; i + 3 <= length; i += 3)\n   {\n      const int16_t a = scale[input[0]];\n      const int16_t b = scale[(input[1] + input[2] + 1) >> 1];\n      input += 3;\n      *output++ = a;\n      *output++ = a;\n      *output++ = b;\n      *output++ = b;\n   }\n}\n\nstatic void upate_audio(void)\n{\n   ambient_o2em_convert_audio(soundBuffer, audioOutBuffer, SOUND_BUFFER_LEN,\n      audio_volume, low_pass_enabled, low_pass_range, &low_pass_prev);\n\n"],["libretro.c","static void check_variables(bool startup)","static int32_t ambient_o2em_percent(const char *text, int32_t fallback)\n{\n   char *end;\n   long value;\n   if (!text || !*text)\n      return fallback;\n   value = strtol(text, &end, 10);\n   if (end == text || *end != '\\0')\n      return fallback;\n   if (value < 0)\n      return 0;\n   if (value > 100)\n      return 100;\n   return (int32_t)value;\n}\n\nstatic void check_variables(bool startup)"],["libretro.c","      audio_volume = atoi(var.value);\n      audio_volume = (audio_volume > 100) ? 100 : audio_volume;\n      audio_volume = (audio_volume < 0)   ? 0   : audio_volume;","      audio_volume = (int16_t)ambient_o2em_percent(var.value, 100);"],["libretro.c","      low_pass_range = (strtol(var.value, NULL, 10) * 0x10000) / 100;","      low_pass_range = (ambient_o2em_percent(var.value, 60) * 0x10000) / 100;"]],
    "gearcoleco": [["src/TMS9918A.cpp","    for (int i = 0, j = 0; j < buffer_size; j += 2)\n    {\n        u16 src_color = 0;","    // The usual no-overscan path is a contiguous palette lookup; keep\n    // overscan coordinate bookkeeping out of the inner pixel loop.\n    if (!overscan_enabled)\n    {\n        u16* dst = reinterpret_cast<u16*>(dstFrameBuffer);\n        int i = 0;\n        for (; i + 4 <= size; i += 4)\n        {\n            dst[i] = pal[srcFrameBuffer[i]];\n            dst[i + 1] = pal[srcFrameBuffer[i + 1]];\n            dst[i + 2] = pal[srcFrameBuffer[i + 2]];\n            dst[i + 3] = pal[srcFrameBuffer[i + 3]];\n        }\n        for (; i < size; ++i)\n            dst[i] = pal[srcFrameBuffer[i]];\n        return;\n    }\n\n    for (int i = 0, j = 0; j < buffer_size; j += 2)\n    {\n        u16 src_color = 0;"],["src/F18A.cpp","    for (int i = 0, j = 0; j < buffer_size; j += 2)\n    {\n        u16 src_color = 0;","    // The usual no-overscan path is a contiguous palette lookup; keep\n    // overscan coordinate bookkeeping out of the inner pixel loop.\n    if (!overscan_enabled)\n    {\n        u16* dst = reinterpret_cast<u16*>(dstFrameBuffer);\n        int i = 0;\n        for (; i + 4 <= size; i += 4)\n        {\n            dst[i] = pal[srcFrameBuffer[i]];\n            dst[i + 1] = pal[srcFrameBuffer[i + 1]];\n            dst[i + 2] = pal[srcFrameBuffer[i + 2]];\n            dst[i + 3] = pal[srcFrameBuffer[i + 3]];\n        }\n        for (; i < size; ++i)\n            dst[i] = pal[srcFrameBuffer[i]];\n        return;\n    }\n\n    for (int i = 0, j = 0; j < buffer_size; j += 2)\n    {\n        u16 src_color = 0;"]],
  "virtualjaguar": [["libretro.c","         // for buttons remapped to analogs\n         analog_val[player][0] = input_state_cb(player, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_Y);\n         analog_val[player][1] = input_state_cb(player, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_X);\n         analog_val[player][2] = input_state_cb(player, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_RIGHT, RETRO_DEVICE_ID_ANALOG_Y);\n         analog_val[player][3] = input_state_cb(player, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_RIGHT, RETRO_DEVICE_ID_ANALOG_X);","         // Only sample axes that can affect this pad's current mapping.\n         analog_val[player][0] = (jag_retropad[player][RETRO_DEVICE_ID_JOYPAD_LU] != BUTTON_NONE ||\n                                 jag_retropad[player][RETRO_DEVICE_ID_JOYPAD_LD] != BUTTON_NONE) ?\n            input_state_cb(player, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_Y) : 0;\n         analog_val[player][1] = (jag_retropad[player][RETRO_DEVICE_ID_JOYPAD_LL] != BUTTON_NONE ||\n                                 jag_retropad[player][RETRO_DEVICE_ID_JOYPAD_LR] != BUTTON_NONE) ?\n            input_state_cb(player, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_X) : 0;\n         analog_val[player][2] = (jag_retropad[player][RETRO_DEVICE_ID_JOYPAD_RU] != BUTTON_NONE ||\n                                 jag_retropad[player][RETRO_DEVICE_ID_JOYPAD_RD] != BUTTON_NONE) ?\n            input_state_cb(player, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_RIGHT, RETRO_DEVICE_ID_ANALOG_Y) : 0;\n         analog_val[player][3] = (jag_retropad[player][RETRO_DEVICE_ID_JOYPAD_RL] != BUTTON_NONE ||\n                                 jag_retropad[player][RETRO_DEVICE_ID_JOYPAD_RR] != BUTTON_NONE) ?\n            input_state_cb(player, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_RIGHT, RETRO_DEVICE_ID_ANALOG_X) : 0;"]],
  "opera": [["lr_input.c","static\nuint8_t\npoll_joypad(const int port_,\n            const int id_)\n{\n  return retro_input_state_cb(port_,RETRO_DEVICE_JOYPAD,0,id_);\n}","/* One digital snapshot per active port and input poll. Analog/mouse/gun paths\n * remain untouched. Re-negotiate at each poll so a reused core never inherits\n * capability state from an old frontend/session. */\nstatic bool ambient_input_masks;\nstatic uint16_t ambient_pad_masks[LR_INPUT_MAX_DEVICES];\nstatic uint8_t ambient_pad_valid[LR_INPUT_MAX_DEVICES];\n\nstatic\nuint8_t\npoll_joypad(const int port_,\n            const int id_)\n{\n  if (ambient_input_masks && port_ >= 0 && (unsigned)port_ < LR_INPUT_MAX_DEVICES &&\n      id_ >= 0 && id_ < 16)\n    {\n      if (!ambient_pad_valid[port_])\n        {\n          ambient_pad_masks[port_] = (uint16_t)retro_input_state_cb(port_,RETRO_DEVICE_JOYPAD,0,RETRO_DEVICE_ID_JOYPAD_MASK);\n          ambient_pad_valid[port_] = 1;\n        }\n      return (uint8_t)((ambient_pad_masks[port_] >> id_) & 1u);\n    }\n  return retro_input_state_cb(port_,RETRO_DEVICE_JOYPAD,0,id_);\n}"],["lr_input.c","  retro_input_poll_cb();\n  active_devices = lr_input_get_active_devices(active_devices_);","  retro_input_poll_cb();\n  ambient_input_masks = retro_environment_cb &&\n    retro_environment_cb(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS,NULL);\n  memset(ambient_pad_valid,0,sizeof(ambient_pad_valid));\n  active_devices = lr_input_get_active_devices(active_devices_);"]],
  "prboom": [["libretro/libretro.c","      if (input_state_cb(0, RETRO_DEVICE_MOUSE, 0, RETRO_DEVICE_ID_MOUSE_LEFT))\n         event_mouse.data1 = 1;\n      if (input_state_cb(0, RETRO_DEVICE_MOUSE, 0, RETRO_DEVICE_ID_MOUSE_RIGHT))\n         event_mouse.data1 = 2;\n      if (input_state_cb(0, RETRO_DEVICE_MOUSE, 0, RETRO_DEVICE_ID_MOUSE_LEFT) &&\n            input_state_cb(0, RETRO_DEVICE_MOUSE, 0, RETRO_DEVICE_ID_MOUSE_RIGHT))\n         event_mouse.data1 = 3;","      /* Snapshot each button once for this input poll. */\n      event_mouse.data1 =\n         (input_state_cb(0, RETRO_DEVICE_MOUSE, 0, RETRO_DEVICE_ID_MOUSE_LEFT) ? 1 : 0) |\n         (input_state_cb(0, RETRO_DEVICE_MOUSE, 0, RETRO_DEVICE_ID_MOUSE_RIGHT) ? 2 : 0);"]],
  "tyrquake": [["common/libretro.c","      for (x = 0; x < width; ++x)\n         out[x] = pal[in[x]];","      /* Unroll independent palette lookups; preserve the exact RGB565 values. */\n      for (x = 0; x + 3 < width; x += 4)\n      {\n         out[x] = pal[in[x]];\n         out[x + 1] = pal[in[x + 1]];\n         out[x + 2] = pal[in[x + 2]];\n         out[x + 3] = pal[in[x + 3]];\n      }\n      for (; x < width; ++x)\n         out[x] = pal[in[x]];"]],
  "vitaquake2": [["libretro/libretro.c","      float *out_f = audio_out_buffer_f;\n      float *p_f;","      float *p_f;"],["libretro/libretro.c","         for (i = 0; i < frame_samps; i++)\n         {\n            unsigned idx = ((prev + i) & ringmask) << 1;\n            *(out_f++) = audio_buffer_f[idx];\n            *(out_f++) = audio_buffer_f[idx + 1];\n         }","         /* Split at the ring boundary rather than masking every stereo pair. */\n         unsigned remaining = frame_samps;\n         unsigned offset = 0;\n         while (remaining)\n         {\n            unsigned start = (prev + offset) & ringmask;\n            unsigned span = ringmask + 1 - start;\n            if (span > remaining)\n               span = remaining;\n            memcpy(audio_out_buffer_f + (offset << 1),\n                   audio_buffer_f + (start << 1), (span << 1) * sizeof(float));\n            offset += span;\n            remaining -= span;\n         }"]],
  "pokemini": [["libretro/libretro.c","static void AudioUpmix(int16_t *buf_in, int16_t *buf_out, int32_t length)\n{\n   do\n   {\n      *buf_out++ = *buf_in;\n      *buf_out++ = *buf_in++;\n   }\n   while (--length);\n}","static void AudioUpmix(int16_t *buf_in, int16_t *buf_out, int32_t length)\n{\n   /* Mono and stereo are separate allocated buffers. A counted loop\n    * lets Clang vectorize the exact duplicate-channel conversion. */\n   const int16_t * restrict input = buf_in;\n   int16_t * restrict output = buf_out;\n   for (int32_t i = 0; i < length; ++i)\n   {\n      output[2 * i] = input[i];\n      output[2 * i + 1] = input[i];\n   }\n}"],["libretro/libretro.c","// Set specified area of array to zero\nstatic void ZeroArray(uint16_t array[], int size)\n{\n\tint i;\n\tfor (i = 0; i < size; i++)\n\t\tarray[i] = 0;\n}\n\n///////////////////////////////////////////////////////////\n\n// Classic 'reverse' function, from 'Programming Pearls' by Jon Bentley\nstatic void ReverseArray(uint16_t array[], int size)\n{\n\tint i, j;\n\tfor (i = 0, j = size; i < j; i++, j--)\n\t{\n\t\tuint16_t tmp = array[i];\n\t\tarray[i] = array[j];\n\t\tarray[j] = tmp;\n\t}\n}\n\n///////////////////////////////////////////////////////////\n\n// Apply screen shake effect\nstatic void SetPixelOffset(void)\n{\n\tif (CommandLine.rumblelvl)\n\t{\n\t\tint row_offset = PokeMini_GenRumbleOffset(pix_pitch) * video_scale;\n\t\tint buffer_size = video_width * video_height;\n\t\t\n\t\t// Derived from the classic 'rotate array' technique\n\t\t// from 'Programming Pearls' by Jon Bentley\n\t\tif (row_offset < 0)\n\t\t{\n\t\t\trow_offset = buffer_size + row_offset;\n\t\t\tZeroArray(video_buffer, buffer_size - row_offset - 1);\n\t\t\tReverseArray(video_buffer + buffer_size - row_offset, row_offset - 1);\n\t\t}\n\t\telse\n\t\t{\n\t\t\tReverseArray(video_buffer, buffer_size - row_offset - 1);\n\t\t\tZeroArray(video_buffer + buffer_size - row_offset, row_offset - 1);\n\t\t}\n\n\t\tReverseArray(video_buffer, buffer_size - 1);\n\t}\n}\n\n///////////////////////////////////////////////////////////\n\n","/* Shift once, clear the entire exposed border, and never form an out-of-range pointer. */\nstatic void ambient_pm_shift_pixels(uint16_t *pixels, size_t count, int64_t offset)\n{\n   if (!pixels || !count || !offset)\n      return;\n   const uint64_t distance = offset < 0 ? (uint64_t)(-(offset + 1)) + 1 : (uint64_t)offset;\n   if (distance >= count)\n   {\n      memset(pixels, 0, count * sizeof(*pixels));\n      return;\n   }\n   const size_t shift = (size_t)distance;\n   const size_t remaining = count - shift;\n   if (offset < 0)\n   {\n      memmove(pixels, pixels + shift, remaining * sizeof(*pixels));\n      memset(pixels + remaining, 0, shift * sizeof(*pixels));\n   }\n   else\n   {\n      memmove(pixels + shift, pixels, remaining * sizeof(*pixels));\n      memset(pixels, 0, shift * sizeof(*pixels));\n   }\n}\n\n///////////////////////////////////////////////////////////\n\n// Apply screen shake effect\nstatic void SetPixelOffset(void)\n{\n   if (CommandLine.rumblelvl)\n   {\n      const int64_t offset = (int64_t)PokeMini_GenRumbleOffset(pix_pitch) * video_scale;\n      ambient_pm_shift_pixels(video_buffer, (size_t)video_width * video_height, offset);\n   }\n}\n\n///////////////////////////////////////////////////////////\n\n"],["libretro/libretro.c","static void DeinitialiseAudio(void)\n{\n\tif (retro_audio.samples_mono)\n\t\tfree(retro_audio.samples_mono);\n\tretro_audio.samples_mono = NULL;\n\n\tif (retro_audio.samples_stereo)\n\t\tfree(retro_audio.samples_stereo);\n\tretro_audio.samples_stereo = NULL;\n\n\tretro_audio.samples_pos          = 0;\n\tretro_audio.per_frame_72hz_index = 0;\n}\n\n///////////////////////////////////////////////////////////\n\nstatic void InitialiseAudio(void)\n{\n\tuint16_t samples_size;\n\n\tDeinitialiseAudio();\n\n\t// Native refresh rate: 72Hz\n\t// Audio sample rate: 44100Hz\n\t// - 612.5 samples per frame\n\t// - Have to alternate between 612 and 613\n\t//   samples on successive frames\n\tretro_audio.samples_per_frame_72hz[0] = AUDIO_SAMPLES_PER_FRAME_MIN;\n\tretro_audio.samples_per_frame_72hz[1] = AUDIO_SAMPLES_PER_FRAME_MAX;\n\n\t// Get expected number of samples per frame\n\t// in 60Hz mode\n\t// > Round down - any excess samples will be read\n\t//   out at the end of each 5/6 frame cycle\n\tretro_audio.samples_per_frame_60hz = ((uint16_t)(MINX_AUDIOFREQ /\n\t\t\tRETRO_60HZ_FPS));\n\n\t// - At native 72Hz, mono buffer must be large enough\n\t//   to hold AUDIO_SAMPLES_PER_FRAME_MAX samples\n\t// - At 60Hz, mono buffer must be large enough to\n\t//   cache two frames worth of data:\n\t//   AUDIO_SAMPLES_PER_FRAME_MAX + AUDIO_SAMPLES_PER_FRAME_MIN\n\tsamples_size = retro_60hz_enabled ?\n\t\t\t(AUDIO_SAMPLES_PER_FRAME_MAX + AUDIO_SAMPLES_PER_FRAME_MIN) :\n\t\t\tAUDIO_SAMPLES_PER_FRAME_MAX;\n\n\t// Allocate buffers\n\t// > Stereo must be twice the size of mono\n\tretro_audio.samples_mono   = (int16_t*)malloc(\n\t\t\tsamples_size * sizeof(int16_t));\n\tretro_audio.samples_stereo = (int16_t*)malloc(\n\t\t\t(samples_size << 1) * sizeof(int16_t));\n}\n\n///////////////////////////////////////////////////////////\n\n","static void DeinitialiseAudio(void)\n{\n   retro_audio.samples_mono = NULL;\n   retro_audio.samples_stereo = NULL;\n   retro_audio.samples_pos = 0;\n   retro_audio.per_frame_72hz_index = 0;\n}\n\nstatic void InitialiseAudio(void)\n{\n   /* The 60 Hz scheduler caches at most two native 72 Hz frames. Keep one\n    * fixed pair of buffers for either mode; no heap allocation on a toggle. */\n   static int16_t mono[AUDIO_SAMPLES_PER_FRAME_MAX + AUDIO_SAMPLES_PER_FRAME_MIN];\n   static int16_t stereo[2 * (AUDIO_SAMPLES_PER_FRAME_MAX + AUDIO_SAMPLES_PER_FRAME_MIN)];\n   DeinitialiseAudio();\n   retro_audio.samples_per_frame_72hz[0] = AUDIO_SAMPLES_PER_FRAME_MIN;\n   retro_audio.samples_per_frame_72hz[1] = AUDIO_SAMPLES_PER_FRAME_MAX;\n   retro_audio.samples_per_frame_60hz = (uint16_t)(MINX_AUDIOFREQ / RETRO_60HZ_FPS);\n   retro_audio.samples_mono = mono;\n   retro_audio.samples_stereo = stereo;\n}\n\n"],["libretro/libretro.c","static void SyncCoreOptionsWithCommandLine(bool startup)","static int32_t ambient_pm_filter_percent(const char *text)\n{\n   char *end;\n   long value;\n   if (!text || !*text)\n      return 60;\n   value = strtol(text, &end, 10);\n   if (end == text || *end != '\\0')\n      return 60;\n   return value < 0 ? 0 : value > 100 ? 100 : (int32_t)value;\n}\n\nstatic void SyncCoreOptionsWithCommandLine(bool startup)"],["libretro/libretro.c","\t\tlow_pass_range = (strtol(variables.value, NULL, 10) * 65536) / 100;","\t\tlow_pass_range = (ambient_pm_filter_percent(variables.value) * 65536) / 100;"],["libretro/libretro.c","static void ApplyLowPassFilterUpmix(int16_t *buf_in, int16_t *buf_out, int32_t length)\n{\n   /* Restore previous sample */\n   int32_t low_pass = low_pass_prev;\n\n   /* Single-pole low-pass filter (6 dB/octave) */\n   int32_t factor_a = low_pass_range;\n   int32_t factor_b = 0x10000 - factor_a;\n\n   do\n   {\n      /* Apply low-pass filter */\n      low_pass = (low_pass * factor_a) + (*buf_in++ * factor_b);\n\n      /* 16.16 fixed point */\n      low_pass >>= 16;\n\n      /* Update sound buffer\n       * > Note: Sound is mono, converted to\n       *   stereo by duplicating the left/right\n       *   channels */\n      *buf_out++ = (int16_t)low_pass;\n      *buf_out++ = (int16_t)low_pass;\n   }\n   while (--length);\n\n   /* Save last sample for next frame */\n   low_pass_prev = low_pass;\n}\n","static void ApplyLowPassFilterUpmix(int16_t *buf_in, int16_t *buf_out, int32_t length)\n{\n   /* Restore previous sample */\n   int32_t low_pass = low_pass_prev;\n\n   /* Single-pole low-pass filter (6 dB/octave) */\n   int32_t factor_a = low_pass_range;\n   int32_t factor_b = 0x10000 - factor_a;\n\n   if (length <= 0)\n      return;\n\n   do\n   {\n      /* Apply low-pass filter */\n      low_pass = (low_pass * factor_a) + (*buf_in++ * factor_b);\n\n      /* 16.16 fixed point */\n      low_pass >>= 16;\n\n      /* Update sound buffer\n       * > Note: Sound is mono, converted to\n       *   stereo by duplicating the left/right\n       *   channels */\n      *buf_out++ = (int16_t)low_pass;\n      *buf_out++ = (int16_t)low_pass;\n   }\n   while (--length);\n\n   /* Save last sample for next frame */\n   low_pass_prev = low_pass;\n}\n"]],
  "freeintv": [["src/libretro.c","\t\t\tc = 0;\r\n\t\t\twhile (j < k)\r\n\t\t\t\tc += PSGBuffer[j++];","\t\t\tc = 0;\r\n\t\t\t/* Four independent samples per loop, with scalar tail. */\r\n\t\t\twhile (k - j >= 4)\r\n\t\t\t{\r\n\t\t\t\tc += PSGBuffer[j];\r\n\t\t\t\tc += PSGBuffer[j + 1];\r\n\t\t\t\tc += PSGBuffer[j + 2];\r\n\t\t\t\tc += PSGBuffer[j + 3];\r\n\t\t\t\tj += 4;\r\n\t\t\t}\r\n\t\t\twhile (j < k)\r\n\t\t\t\tc += PSGBuffer[j++];"]],
  "nestopia": [
      [
          "libretro/libretro.cpp",
          "   std::string state = ss.str();\n   if (state.size() + tracked_input_state_size_bytes > size)\n      return false;\n\n   std::copy(state.begin(), state.end(), reinterpret_cast<char*>(data));",
          "   // Read the existing stream buffer directly into frontend storage.\n   ss.seekg(0, std::ios::end);\n   const std::streamoff length = ss.tellg();\n   if (!data || length < 0 || size < tracked_input_state_size_bytes ||\n       static_cast<uint64_t>(length) > size - tracked_input_state_size_bytes)\n      return false;\n   const size_t state_length = static_cast<size_t>(length);\n   ss.seekg(0, std::ios::beg);\n   if (!ss.read(reinterpret_cast<char*>(data), length))\n      return false;"
      ],
      [
          "libretro/libretro.cpp",
          "reinterpret_cast<unsigned char*>(data) + state.size();",
          "reinterpret_cast<unsigned char*>(data) + state_length;"
      ],
      [
          "libretro/libretro.cpp",
          "size - state.size() - 8",
          "size - state_length - 8"
      ],
      [
          "libretro/libretro.cpp",
          "#include <stdint.h>",
          "#include <stdint.h>\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_NESTOPIA_NEON 1\n#endif\n\nstatic inline void ambient_nestopia_stereo(const int16_t *mono, int16_t *stereo, unsigned frames)\n{\n   unsigned i = 0;\n#ifdef AMBIENT_NESTOPIA_NEON\n   for (; frames - i >= 8; i += 8)\n   {\n      const int16x8_t samples = vld1q_s16(mono + i);\n      const int16x8x2_t pairs = {{samples, samples}};\n      vst2q_s16(stereo + 2 * i, pairs);\n   }\n#endif\n   for (; i < frames; ++i)\n      stereo[2 * i] = stereo[2 * i + 1] = mono[i];\n}"
      ],
      [
          "libretro/libretro.cpp",
          "   for (unsigned i = 0; i < frames; i++)\n      audio_stereo_buffer[i << 1] = audio_stereo_buffer[(i << 1) + 1] = audio_buffer[i];",
          "   ambient_nestopia_stereo(audio_buffer, audio_stereo_buffer, frames);"
      ]
  ],
  "snes9x": [
    [
      "libretro/libretro.cpp",
      "                uint16 l, r;\n\n                for (int x = 0; x < (width >> 1); x++)\n                {\n                    l = *input++;\n                    r = *input++;\n                    *output++ = AVERAGE_565 (l, r);\n                }",
      "                int x = 0;\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n                const uint16x8_t mask = vdupq_n_u16(0xF7DE);\n                for (; x + 8 <= (width >> 1); x += 8)\n                {\n                    const uint16x8x2_t pairs = vld2q_u16(input);\n                    const uint16x8_t common = vandq_u16(pairs.val[0], pairs.val[1]);\n                    const uint16x8_t diff = vandq_u16(veorq_u16(pairs.val[0], pairs.val[1]), mask);\n                    vst1q_u16(output, vaddq_u16(common, vshrq_n_u16(diff, 1)));\n                    input += 16;\n                    output += 8;\n                }\n#endif\n                for (; x < (width >> 1); x++)\n                {\n                    uint16 l = *input++, r = *input++;\n                    *output++ = AVERAGE_565 (l, r);\n                }"
    ],
    [
      "libretro/libretro.cpp",
      "#include \"libretro.h\"",
      "#include \"libretro.h\"\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#endif"
    ],
    [
      "libretro/libretro.cpp",
      "                uint16 l, r;\n\n                l = 0;\n                for (int x = 0; x < (width >> 1); x++)\n                {\n                    r = *input++;\n                    *output++ = AVERAGE_565 (l, r);\n                    l = r;\n\n                    r = *input++;\n                    *output++ = AVERAGE_565 (l, r);\n                    l = r;\n                }",
      "                uint16 l = 0;\n                int x = 0;\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n                const uint16x8_t mask = vdupq_n_u16(0xF7DE);\n                uint16x8_t previous = vdupq_n_u16(0);\n                for (; x + 8 <= width; x += 8)\n                {\n                    const uint16x8_t current = vld1q_u16(input);\n                    const uint16x8_t left = vextq_u16(previous, current, 7);\n                    const uint16x8_t common = vandq_u16(left, current);\n                    const uint16x8_t diff = vandq_u16(veorq_u16(left, current), mask);\n                    vst1q_u16(output, vaddq_u16(common, vshrq_n_u16(diff, 1)));\n                    previous = current;\n                    input += 8;\n                    output += 8;\n                }\n                l = vgetq_lane_u16(previous, 7);\n#endif\n                for (; x < width; ++x)\n                {\n                    const uint16 r = *input++;\n                    *output++ = AVERAGE_565(l, r);\n                    l = r;\n                }"
    ]
  ],
  "mgba": [
    [
      "src/platform/libretro/libretro.c",
      "/* Video post processing */\n#if defined(COLOR_16_BIT) && defined(COLOR_5_6_5)\n",
      "/* Video post processing */\n#if defined(COLOR_16_BIT) && defined(COLOR_5_6_5)\n\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_MGBA_NEON 1\n#endif\n#ifdef AMBIENT_MGBA_NEON\nstatic inline uint16x8_t ambient_mgba_mix8(uint16x8_t a, uint16x8_t b) {\n    // Exact packed RGB565 scalar rounding, including all channel carries.\n    const uint16x8_t correction = vandq_u16(veorq_u16(a, b), vdupq_n_u16(0x821));\n    return vaddq_u16(vhaddq_u16(a, b), vrshrq_n_u16(correction, 1));\n}\n#endif\n"
    ],
    [
      "src/platform/libretro/libretro.c",
      "\tmColor *srcCurr = outputBuffer;\n\tmColor *srcPrev = outputBufferPrev1;\n\tmColor *dst     = ppOutputBuffer;\n\tsize_t x, y;\n\n\tfor (y = 0; y < height; y++) {",
      "\tmColor *srcCurr = outputBuffer;\n\tmColor *srcPrev = outputBufferPrev1;\n\tmColor *dst     = ppOutputBuffer;\n\tsize_t x, y;\n\n\t// Separate the invariant no-colour-correction case from the LUT loop.\n\tif (!colorCorrectionEnabled) {\n\t\tfor (y = 0; y < height; y++) {\n\t\t\tx = 0;\n#ifdef AMBIENT_MGBA_NEON\n\t\t\tfor (; x + 8 <= width; x += 8) {\n\t\t\t\tconst uint16x8_t a = vld1q_u16(srcCurr + x), b = vld1q_u16(srcPrev + x);\n\t\t\t\tvst1q_u16(srcPrev + x, a);\n\t\t\t\tvst1q_u16(dst + x, ambient_mgba_mix8(a, b));\n\t\t\t}\n#endif\n\t\t\tfor (; x < width; x++) {\n\t\t\t\tconst mColor a = srcCurr[x], b = srcPrev[x];\n\t\t\t\tsrcPrev[x] = a;\n\t\t\t\tdst[x] = (a + b + ((a ^ b) & 0x821)) >> 1;\n\t\t\t}\n\t\t\tsrcCurr += VIDEO_WIDTH_MAX;\n\t\t\tsrcPrev += VIDEO_WIDTH_MAX;\n\t\t\tdst += VIDEO_WIDTH_MAX;\n\t\t}\n\t\treturn;\n\t}\n\n\tfor (y = 0; y < height; y++) {"
    ],
    [
      "src/platform/libretro/libretro.c",
      "*(dst + x)      = colorCorrectionEnabled ?\n\t\t\t\t\t*(ccLUT + rgbMix) : rgbMix;",
      "*(dst + x)      = *(ccLUT + rgbMix);"
    ],
    [
      "src/platform/libretro/libretro.c",
      "static void videoPostProcessMixSmart(unsigned width, unsigned height) {\n\n\tmColor *srcCurr  = outputBuffer;\n\tmColor *srcPrev1 = outputBufferPrev1;\n\tmColor *srcPrev2 = outputBufferPrev2;\n\tmColor *srcPrev3 = outputBufferPrev3;\n\tmColor *dst      = ppOutputBuffer;\n\tsize_t x, y;\n\n\tfor (y = 0; y < height; y++) {\n\t\tfor (x = 0; x < width; x++) {",
      "static void videoPostProcessMixSmart(unsigned width, unsigned height) {\n\n\tmColor *srcCurr  = outputBuffer;\n\tmColor *srcPrev1 = outputBufferPrev1;\n\tmColor *srcPrev2 = outputBufferPrev2;\n\tmColor *srcPrev3 = outputBufferPrev3;\n\tmColor *dst      = ppOutputBuffer;\n\tsize_t x, y;\n\n\tfor (y = 0; y < height; y++) {\n\t\tx = 0;\n#ifdef AMBIENT_MGBA_NEON\n\t\t// The colour-correction LUT is intentionally scalar. Without it,\n\t\t// evaluate the original temporal pattern independently in each lane.\n\t\tif (!colorCorrectionEnabled) {\n\t\t\tfor (; x + 8 <= width; x += 8) {\n\t\t\t\tconst uint16x8_t a = vld1q_u16(srcCurr + x);\n\t\t\t\tconst uint16x8_t b = vld1q_u16(srcPrev1 + x);\n\t\t\t\tconst uint16x8_t c = vld1q_u16(srcPrev2 + x);\n\t\t\t\tconst uint16x8_t d = vld1q_u16(srcPrev3 + x);\n\t\t\t\tconst uint16x8_t alternating = vorrq_u16(vceqq_u16(a, c), vceqq_u16(b, d));\n\t\t\t\tconst uint16x8_t adjacent = vorrq_u16(vceqq_u16(a, b),\n\t\t\t\t\tvorrq_u16(vceqq_u16(a, d), vceqq_u16(b, c)));\n\t\t\t\tconst uint16x8_t mix = vbicq_u16(alternating, adjacent);\n\t\t\t\tvst1q_u16(srcPrev1 + x, a);\n\t\t\t\tvst1q_u16(srcPrev2 + x, b);\n\t\t\t\tvst1q_u16(srcPrev3 + x, c);\n\t\t\t\tvst1q_u16(dst + x, vbslq_u16(mix, ambient_mgba_mix8(a, b), a));\n\t\t\t}\n\t\t}\n#endif\n\t\tfor (; x < width; x++) {"
    ],
    [
      "src/platform/libretro/libretro-audio.c",
      "#include <string.h>\n",
      "#include <string.h>\n\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_MGBA_AUDIO_NEON 1\n#endif\n\n/* Process complete groups only. A partial group is handled by the original\n * accumulator, so arbitrary audio callback boundaries remain bit exact. */\nstatic size_t ambient_audio_downsample(const int16_t* in, size_t frames, int16_t* out, unsigned factor) {\n\tsize_t i = 0;\n\tif (factor == 2) {\n#ifdef AMBIENT_MGBA_AUDIO_NEON\n\t\tfor (; frames - i >= 8; i += 8, out += 8) {\n\t\t\tconst int16x8x2_t samples = vld2q_s16(in + i * 2);\n\t\t\tconst int32x4_t l = vpaddlq_s16(samples.val[0]);\n\t\t\tconst int32x4_t r = vpaddlq_s16(samples.val[1]);\n\t\t\tint16x4x2_t result;\n\t\t\t/* Signed division truncates toward zero, not toward -infinity. */\n\t\t\tresult.val[0] = vmovn_s32(vshrq_n_s32(vaddq_s32(l, vandq_s32(vshrq_n_s32(l, 31), vdupq_n_s32(1))), 1));\n\t\t\tresult.val[1] = vmovn_s32(vshrq_n_s32(vaddq_s32(r, vandq_s32(vshrq_n_s32(r, 31), vdupq_n_s32(1))), 1));\n\t\t\tvst2_s16(out, result);\n\t\t}\n#endif\n\t\tfor (; frames - i >= 2; i += 2, out += 2) {\n\t\t\tconst int16_t* p = in + i * 2;\n\t\t\tout[0] = (int16_t)(((int32_t)p[0] + p[2]) / 2);\n\t\t\tout[1] = (int16_t)(((int32_t)p[1] + p[3]) / 2);\n\t\t}\n\t} else if (factor == 4) {\n#ifdef AMBIENT_MGBA_AUDIO_NEON\n\t\tfor (; frames - i >= 16; i += 16, out += 8) {\n\t\t\tconst int16x8x2_t a = vld2q_s16(in + i * 2);\n\t\t\tconst int16x8x2_t b = vld2q_s16(in + i * 2 + 16);\n\t\t\tconst int32x4_t al = vpaddlq_s16(a.val[0]), ar = vpaddlq_s16(a.val[1]);\n\t\t\tconst int32x4_t bl = vpaddlq_s16(b.val[0]), br = vpaddlq_s16(b.val[1]);\n\t\t\tconst int32x4_t l = vcombine_s32(vpadd_s32(vget_low_s32(al), vget_high_s32(al)),\n\t\t\t                               vpadd_s32(vget_low_s32(bl), vget_high_s32(bl)));\n\t\t\tconst int32x4_t r = vcombine_s32(vpadd_s32(vget_low_s32(ar), vget_high_s32(ar)),\n\t\t\t                               vpadd_s32(vget_low_s32(br), vget_high_s32(br)));\n\t\t\tint16x4x2_t result;\n\t\t\tresult.val[0] = vmovn_s32(vshrq_n_s32(vaddq_s32(l, vandq_s32(vshrq_n_s32(l, 31), vdupq_n_s32(3))), 2));\n\t\t\tresult.val[1] = vmovn_s32(vshrq_n_s32(vaddq_s32(r, vandq_s32(vshrq_n_s32(r, 31), vdupq_n_s32(3))), 2));\n\t\t\tvst2_s16(out, result);\n\t\t}\n#endif\n\t\tfor (; frames - i >= 4; i += 4, out += 2) {\n\t\t\tconst int16_t* p = in + i * 2;\n\t\t\tout[0] = (int16_t)(((int32_t)p[0] + p[2] + p[4] + p[6]) / 4);\n\t\t\tout[1] = (int16_t)(((int32_t)p[1] + p[3] + p[5] + p[7]) / 4);\n\t\t}\n\t}\n\treturn i;\n}\n"
    ],
    [
      "src/platform/libretro/libretro-audio.c",
      "\tcase CONV_DOWNSAMPLE: // 2:1 or 4:1 averaging\n\t\tfor (i = 0; i < nFrames; ++i) {\n",
      "\tcase CONV_DOWNSAMPLE: // 2:1 or 4:1 averaging\n\t\tfor (i = 0; i < nFrames; ++i) {\n\t\t\tif (conv->accCount == 0) {\n\t\t\t\tconst size_t consumed = ambient_audio_downsample(in + i * 2, nFrames - i,\n\t\t\t\t                                                  out + outFrames * 2, conv->factor);\n\t\t\t\tif (consumed) {\n\t\t\t\t\ti += consumed;\n\t\t\t\t\toutFrames += consumed / conv->factor;\n\t\t\t\t\tif (i == nFrames) break;\n\t\t\t\t}\n\t\t\t}\n"
    ],
    [
      "src/platform/libretro/libretro-audio.c",
      "\tcase CONV_UPSAMPLE: // 2x linear interpolation\n\t\tfor (i = 0; i < nFrames; ++i) {\n",
      "\tcase CONV_UPSAMPLE: // 2x linear interpolation\n\t\ti = 0;\n#ifdef AMBIENT_MGBA_AUDIO_NEON\n\t\tif (nFrames >= 4) {\n\t\t\tif (!conv->havePrev) {\n\t\t\t\tconv->prevLeft = in[0];\n\t\t\t\tconv->prevRight = in[1];\n\t\t\t\tconv->havePrev = true;\n\t\t\t}\n\t\t\tint16x8_t prior = vdupq_n_s16(0);\n\t\t\tprior = vsetq_lane_s16(conv->prevLeft, prior, 6);\n\t\t\tprior = vsetq_lane_s16(conv->prevRight, prior, 7);\n\t\t\tfor (; nFrames - i >= 4; i += 4, outFrames += 8) {\n\t\t\t\tconst int16x8_t current = vld1q_s16(in + i * 2);\n\t\t\t\tconst int16x8_t previous = vextq_s16(prior, current, 6);\n\t\t\t\tconst int16x8_t floor = vhaddq_s16(previous, current);\n\t\t\t\tconst uint16x8_t odd = vandq_u16(vreinterpretq_u16_s16(veorq_s16(previous, current)), vdupq_n_u16(1));\n\t\t\t\tconst uint16x8_t adjust = vandq_u16(vcltq_s16(floor, vdupq_n_s16(0)), odd);\n\t\t\t\tconst int16x8_t mean = vaddq_s16(floor, vreinterpretq_s16_u16(adjust));\n\t\t\t\t/* Interleave whole stereo pairs, then store as int16_t:\n\t\t\t\t * no wider typed pointer or alignment assumption. */\n\t\t\t\tconst int32x4x2_t pairs = vzipq_s32(vreinterpretq_s32_s16(mean), vreinterpretq_s32_s16(current));\n\t\t\t\tvst1q_s16(out + outFrames * 2, vreinterpretq_s16_s32(pairs.val[0]));\n\t\t\t\tvst1q_s16(out + outFrames * 2 + 8, vreinterpretq_s16_s32(pairs.val[1]));\n\t\t\t\tprior = current;\n\t\t\t}\n\t\t\tconv->prevLeft = vgetq_lane_s16(prior, 6);\n\t\t\tconv->prevRight = vgetq_lane_s16(prior, 7);\n\t\t}\n#endif\n\t\tfor (; i < nFrames; ++i) {\n"
    ]
  ],
  "handy": [
      [
          "libretro/libretro.cpp",
          "static void lcd_ghosting_apply_2frames_555(void)\n{\n   LCD_GHOSTING_APPLY_2FRAMES(uint16_t, COLOR_MIX_LSB_555);\n}\n\nstatic void lcd_ghosting_apply_2frames_565(void)\n{\n   LCD_GHOSTING_APPLY_2FRAMES(uint16_t, COLOR_MIX_LSB_565);\n}\n\nstatic void lcd_ghosting_apply_2frames_888(void)\n{\n   LCD_GHOSTING_APPLY_2FRAMES(uint32_t, COLOR_MIX_LSB_888);\n}\n\nstatic void lcd_ghosting_apply_3frames_555(void)\n{\n   LCD_GHOSTING_APPLY_3FRAMES(uint16_t, COLOR_MIX_LSB_555);\n}\n\nstatic void lcd_ghosting_apply_3frames_565(void)\n{\n   LCD_GHOSTING_APPLY_3FRAMES(uint16_t, COLOR_MIX_LSB_565);\n}\n\nstatic void lcd_ghosting_apply_3frames_888(void)\n{\n   LCD_GHOSTING_APPLY_3FRAMES(uint32_t, COLOR_MIX_LSB_888);\n}\n\nstatic void lcd_ghosting_apply_4frames_555(void)\n{\n   LCD_GHOSTING_APPLY_4FRAMES(uint16_t, COLOR_MIX_LSB_555);\n}\n\nstatic void lcd_ghosting_apply_4frames_565(void)\n{\n   LCD_GHOSTING_APPLY_4FRAMES(uint16_t, COLOR_MIX_LSB_565);\n}\n\nstatic void lcd_ghosting_apply_4frames_888(void)\n{\n   LCD_GHOSTING_APPLY_4FRAMES(uint32_t, COLOR_MIX_LSB_888);\n}",
          "#ifdef AMBIENT_HANDY_NEON\n/* Keep the original nested floor/ceil packed-channel averages and history.\n * 16-bit sums are promoted to int upstream; 32-bit sums wrap unsigned. */\nstatic inline uint16x8_t ambient_handy_floor(uint16x8_t a, uint16x8_t b, uint16x8_t lsb)\n{\n   return vaddq_u16(vandq_u16(a, b), vshrq_n_u16(vbicq_u16(veorq_u16(a, b), lsb), 1));\n}\nstatic inline uint16x8_t ambient_handy_ceil(uint16x8_t a, uint16x8_t b, uint16x8_t lsb)\n{\n   return vaddq_u16(ambient_handy_floor(a, b, lsb), vandq_u16(veorq_u16(a, b), lsb));\n}\nstatic inline uint32x4_t ambient_handy_floor(uint32x4_t a, uint32x4_t b, uint32x4_t lsb)\n{\n   return vshrq_n_u32(vsubq_u32(vaddq_u32(a, b), vandq_u32(veorq_u32(a, b), lsb)), 1);\n}\nstatic inline uint32x4_t ambient_handy_ceil(uint32x4_t a, uint32x4_t b, uint32x4_t lsb)\n{\n   return vshrq_n_u32(vaddq_u32(vaddq_u32(a, b), vandq_u32(veorq_u32(a, b), lsb)), 1);\n}\n\ntemplate<typename T> static inline T ambient_handy_scalar_floor(T a, T b, T lsb)\n{\n   return (a + b - ((a ^ b) & lsb)) >> 1;\n}\ntemplate<typename T> static inline T ambient_handy_scalar_ceil(T a, T b, T lsb)\n{\n   return (a + b + ((a ^ b) & lsb)) >> 1;\n}\ntemplate<unsigned Frames> static inline void ambient_handy_blend(uint16_t *a, uint16_t *b,\n      uint16_t *c, uint16_t *d, size_t count, uint16_t lsb)\n{\n   const uint16x8_t mask = vdupq_n_u16(lsb);\n   size_t i = 0;\n   for (; count - i >= 8; i += 8)\n   {\n      const uint16x8_t va = vld1q_u16(a + i), vb = vld1q_u16(b + i);\n      const uint16x8_t ab = ambient_handy_floor(va, vb, mask);\n      uint16x8_t mix = ab;\n      if (Frames >= 3)\n      {\n         const uint16x8_t vc = vld1q_u16(c + i);\n         const uint16x8_t bc = ambient_handy_floor(vb, vc, mask);\n         if (Frames == 4)\n         {\n            const uint16x8_t vd = vld1q_u16(d + i);\n            const uint16x8_t cd = ambient_handy_floor(vc, vd, mask);\n            mix = ambient_handy_ceil(ambient_handy_ceil(bc, cd, mask), ab, mask);\n            vst1q_u16(d + i, vc);\n         }\n         else\n            mix = ambient_handy_ceil(ab, bc, mask);\n         vst1q_u16(c + i, vb);\n      }\n      vst1q_u16(b + i, va);\n      vst1q_u16(a + i, mix);\n   }\n   for (; i < count; ++i)\n   {\n      const uint16_t va = a[i], vb = b[i];\n      const uint16_t ab = ambient_handy_scalar_floor(va, vb, lsb);\n      uint16_t mix = ab;\n      if (Frames >= 3)\n      {\n         const uint16_t vc = c[i], bc = ambient_handy_scalar_floor(vb, vc, lsb);\n         if (Frames == 4)\n         {\n            const uint16_t cd = ambient_handy_scalar_floor(vc, d[i], lsb);\n            mix = ambient_handy_scalar_ceil(ambient_handy_scalar_ceil(bc, cd, lsb), ab, lsb);\n            d[i] = vc;\n         }\n         else\n            mix = ambient_handy_scalar_ceil(ab, bc, lsb);\n         c[i] = vb;\n      }\n      b[i] = va;\n      a[i] = mix;\n   }\n}\ntemplate<unsigned Frames> static inline void ambient_handy_blend(uint32_t *a, uint32_t *b,\n      uint32_t *c, uint32_t *d, size_t count, uint32_t lsb)\n{\n   const uint32x4_t mask = vdupq_n_u32(lsb);\n   size_t i = 0;\n   for (; count - i >= 4; i += 4)\n   {\n      const uint32x4_t va = vld1q_u32(a + i), vb = vld1q_u32(b + i);\n      const uint32x4_t ab = ambient_handy_floor(va, vb, mask);\n      uint32x4_t mix = ab;\n      if (Frames >= 3)\n      {\n         const uint32x4_t vc = vld1q_u32(c + i);\n         const uint32x4_t bc = ambient_handy_floor(vb, vc, mask);\n         if (Frames == 4)\n         {\n            const uint32x4_t vd = vld1q_u32(d + i);\n            const uint32x4_t cd = ambient_handy_floor(vc, vd, mask);\n            mix = ambient_handy_ceil(ambient_handy_ceil(bc, cd, mask), ab, mask);\n            vst1q_u32(d + i, vc);\n         }\n         else\n            mix = ambient_handy_ceil(ab, bc, mask);\n         vst1q_u32(c + i, vb);\n      }\n      vst1q_u32(b + i, va);\n      vst1q_u32(a + i, mix);\n   }\n   for (; i < count; ++i)\n   {\n      const uint32_t va = a[i], vb = b[i];\n      const uint32_t ab = ambient_handy_scalar_floor(va, vb, lsb);\n      uint32_t mix = ab;\n      if (Frames >= 3)\n      {\n         const uint32_t vc = c[i], bc = ambient_handy_scalar_floor(vb, vc, lsb);\n         if (Frames == 4)\n         {\n            const uint32_t cd = ambient_handy_scalar_floor(vc, d[i], lsb);\n            mix = ambient_handy_scalar_ceil(ambient_handy_scalar_ceil(bc, cd, lsb), ab, lsb);\n            d[i] = vc;\n         }\n         else\n            mix = ambient_handy_scalar_ceil(ab, bc, lsb);\n         c[i] = vb;\n      }\n      b[i] = va;\n      a[i] = mix;\n   }\n}\n#endif\n\nstatic void lcd_ghosting_apply_2frames_555(void)\n{\n#ifdef AMBIENT_HANDY_NEON\n   ambient_handy_blend<2>((uint16_t*)framebuffer, (uint16_t*)framebuffer_history_1,\n      (uint16_t*)0, (uint16_t*)0,\n      HANDY_SCREEN_WIDTH * HANDY_SCREEN_WIDTH, (uint16_t)COLOR_MIX_LSB_555);\n#else\n   LCD_GHOSTING_APPLY_2FRAMES(uint16_t, COLOR_MIX_LSB_555);\n#endif\n}\n\nstatic void lcd_ghosting_apply_2frames_565(void)\n{\n#ifdef AMBIENT_HANDY_NEON\n   ambient_handy_blend<2>((uint16_t*)framebuffer, (uint16_t*)framebuffer_history_1,\n      (uint16_t*)0, (uint16_t*)0,\n      HANDY_SCREEN_WIDTH * HANDY_SCREEN_WIDTH, (uint16_t)COLOR_MIX_LSB_565);\n#else\n   LCD_GHOSTING_APPLY_2FRAMES(uint16_t, COLOR_MIX_LSB_565);\n#endif\n}\n\nstatic void lcd_ghosting_apply_2frames_888(void)\n{\n#ifdef AMBIENT_HANDY_NEON\n   ambient_handy_blend<2>((uint32_t*)framebuffer, (uint32_t*)framebuffer_history_1,\n      (uint32_t*)0, (uint32_t*)0,\n      HANDY_SCREEN_WIDTH * HANDY_SCREEN_WIDTH, (uint32_t)COLOR_MIX_LSB_888);\n#else\n   LCD_GHOSTING_APPLY_2FRAMES(uint32_t, COLOR_MIX_LSB_888);\n#endif\n}\n\nstatic void lcd_ghosting_apply_3frames_555(void)\n{\n#ifdef AMBIENT_HANDY_NEON\n   ambient_handy_blend<3>((uint16_t*)framebuffer, (uint16_t*)framebuffer_history_1,\n      (uint16_t*)framebuffer_history_2, (uint16_t*)0,\n      HANDY_SCREEN_WIDTH * HANDY_SCREEN_WIDTH, (uint16_t)COLOR_MIX_LSB_555);\n#else\n   LCD_GHOSTING_APPLY_3FRAMES(uint16_t, COLOR_MIX_LSB_555);\n#endif\n}\n\nstatic void lcd_ghosting_apply_3frames_565(void)\n{\n#ifdef AMBIENT_HANDY_NEON\n   ambient_handy_blend<3>((uint16_t*)framebuffer, (uint16_t*)framebuffer_history_1,\n      (uint16_t*)framebuffer_history_2, (uint16_t*)0,\n      HANDY_SCREEN_WIDTH * HANDY_SCREEN_WIDTH, (uint16_t)COLOR_MIX_LSB_565);\n#else\n   LCD_GHOSTING_APPLY_3FRAMES(uint16_t, COLOR_MIX_LSB_565);\n#endif\n}\n\nstatic void lcd_ghosting_apply_3frames_888(void)\n{\n#ifdef AMBIENT_HANDY_NEON\n   ambient_handy_blend<3>((uint32_t*)framebuffer, (uint32_t*)framebuffer_history_1,\n      (uint32_t*)framebuffer_history_2, (uint32_t*)0,\n      HANDY_SCREEN_WIDTH * HANDY_SCREEN_WIDTH, (uint32_t)COLOR_MIX_LSB_888);\n#else\n   LCD_GHOSTING_APPLY_3FRAMES(uint32_t, COLOR_MIX_LSB_888);\n#endif\n}\n\nstatic void lcd_ghosting_apply_4frames_555(void)\n{\n#ifdef AMBIENT_HANDY_NEON\n   ambient_handy_blend<4>((uint16_t*)framebuffer, (uint16_t*)framebuffer_history_1,\n      (uint16_t*)framebuffer_history_2, (uint16_t*)framebuffer_history_3,\n      HANDY_SCREEN_WIDTH * HANDY_SCREEN_WIDTH, (uint16_t)COLOR_MIX_LSB_555);\n#else\n   LCD_GHOSTING_APPLY_4FRAMES(uint16_t, COLOR_MIX_LSB_555);\n#endif\n}\n\nstatic void lcd_ghosting_apply_4frames_565(void)\n{\n#ifdef AMBIENT_HANDY_NEON\n   ambient_handy_blend<4>((uint16_t*)framebuffer, (uint16_t*)framebuffer_history_1,\n      (uint16_t*)framebuffer_history_2, (uint16_t*)framebuffer_history_3,\n      HANDY_SCREEN_WIDTH * HANDY_SCREEN_WIDTH, (uint16_t)COLOR_MIX_LSB_565);\n#else\n   LCD_GHOSTING_APPLY_4FRAMES(uint16_t, COLOR_MIX_LSB_565);\n#endif\n}\n\nstatic void lcd_ghosting_apply_4frames_888(void)\n{\n#ifdef AMBIENT_HANDY_NEON\n   ambient_handy_blend<4>((uint32_t*)framebuffer, (uint32_t*)framebuffer_history_1,\n      (uint32_t*)framebuffer_history_2, (uint32_t*)framebuffer_history_3,\n      HANDY_SCREEN_WIDTH * HANDY_SCREEN_WIDTH, (uint32_t)COLOR_MIX_LSB_888);\n#else\n   LCD_GHOSTING_APPLY_4FRAMES(uint32_t, COLOR_MIX_LSB_888);\n#endif\n}"
      ],
      [
          "libretro/libretro.cpp",
          "#include \"libretro.h\"",
          "#include \"libretro.h\"\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_HANDY_NEON 1\n#endif"
      ]
  ],
  "pcsx_rearmed": [
    [
      "frontend/libretro.c",
      "      if (type == PSE_PAD_TYPE_NONE)\n         continue;\n\n      if (libretro_supports_bitmasks)",
      "      if (type == PSE_PAD_TYPE_NONE)\n         continue;\n\n      // These peripheral handlers query their own device, not the RetroPad.\n      if (type == PSE_PAD_TYPE_GUNCON || type == PSE_PAD_TYPE_GUN || type == PSE_PAD_TYPE_MOUSE)\n      {\n         if (type == PSE_PAD_TYPE_GUNCON)\n            update_input_guncon(i, 0);\n         else if (type == PSE_PAD_TYPE_GUN)\n            update_input_justifier(i, 0);\n         else\n            update_input_mouse(i, 0);\n         continue;\n      }\n\n      if (libretro_supports_bitmasks)"
    ]
  ],
  "race": [
      [
          "libretro/libretro.c",
          "      for (i = 0; i < samplesPerFrame; i++)\n      {\n         p[0] = sampleBuffer[i];\n         p[1] = sampleBuffer[i];\n         p += 2;\n      }",
          "      i = 0;\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n      for (; i + 8 <= samplesPerFrame; i += 8, p += 16)\n      {\n         const int16x8_t samples = vld1q_s16(sampleBuffer + i);\n         const int16x8x2_t stereo = {{samples, samples}};\n         vst2q_s16(p, stereo);\n      }\n#endif\n      for (; i < samplesPerFrame; i++)\n      {\n         p[0] = sampleBuffer[i];\n         p[1] = sampleBuffer[i];\n         p += 2;\n      }"
      ],
      [
          "libretro/libretro.c",
          "#include \"libretro.h\"",
          "#include \"libretro.h\"\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#endif"
      ],
      [
          "graphics.c",
          "#include \"race-memory.h\"",
          "#include \"race-memory.h\"\n#if (defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)) && defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\n#include <arm_neon.h>\n#define AMBIENT_RACE_NEON 1\n#endif\n\n#ifdef AMBIENT_RACE_NEON\n/* Eight 2-bit indices, one four-colour palette and one transparency mask.\n * Only full, already clipped rows use this path; preserve priority for index 0. */\nstatic inline void ambient_race_plot8(uint16_t *dst, const uint16_t *pal,\n      uint16_t pattern, int flip)\n{\n   static const int16_t forward[8] = {-14,-12,-10,-8,-6,-4,-2,0};\n   static const int16_t reverse[8] = {0,-2,-4,-6,-8,-10,-12,-14};\n   const uint16x8_t index = vandq_u16(vshlq_u16(vdupq_n_u16(pattern),\n      vld1q_s16(flip ? reverse : forward)), vdupq_n_u16(3));\n   const uint8x8_t offsets = vshl_n_u8(vmovn_u16(index), 1);\n   const uint8x8_t palette = vreinterpret_u8_u16(vld1_u16(pal));\n   const uint8x8_t lo = vtbl1_u8(palette, offsets);\n   const uint8x8_t hi = vtbl1_u8(palette, vadd_u8(offsets, vdup_n_u8(1)));\n   const uint8x8x2_t bytes = vzip_u8(lo, hi);\n   const uint16x8_t pixels = vreinterpretq_u16_u8(vcombine_u8(bytes.val[0], bytes.val[1]));\n   const uint16x8_t transparent = vceqq_u16(index, vdupq_n_u16(0));\n   vst1q_u16(dst, vbslq_u16(transparent, vld1q_u16(dst), pixels));\n}\n#endif"
      ],
      [
          "graphics.c",
          "\t\t\tunsigned short* gb = &draw[cx];\n\t\t\tconst unsigned char* p2;\n\t\t\tunsigned char lo = pattern & 0xff;\n\t\t\tunsigned char hi = (pattern >> 8) & 0xff;\n\t\t\tif (spr->flip&0x80)\n\t\t\t{\n\t\t\t\tp2 = &mypatterns[lo<<2];\n\t\t\t\tif (p2[3]) gb[0] = pal[p2[3]];\n\t\t\t\tif (p2[2]) gb[1] = pal[p2[2]];\n\t\t\t\tif (p2[1]) gb[2] = pal[p2[1]];\n\t\t\t\tif (p2[0]) gb[3] = pal[p2[0]];\n\t\t\t\tp2 = &mypatterns[hi<<2];\n\t\t\t\tif (p2[3]) gb[4] = pal[p2[3]];\n\t\t\t\tif (p2[2]) gb[5] = pal[p2[2]];\n\t\t\t\tif (p2[1]) gb[6] = pal[p2[1]];\n\t\t\t\tif (p2[0]) gb[7] = pal[p2[0]];\n\t\t\t}\n\t\t\telse\n\t\t\t{\n\t\t\t\tp2 = &mypatterns[hi<<2];\n\t\t\t\tif (p2[0]) gb[0] = pal[p2[0]];\n\t\t\t\tif (p2[1]) gb[1] = pal[p2[1]];\n\t\t\t\tif (p2[2]) gb[2] = pal[p2[2]];\n\t\t\t\tif (p2[3]) gb[3] = pal[p2[3]];\n\t\t\t\tp2 = &mypatterns[lo<<2];\n\t\t\t\tif (p2[0]) gb[4] = pal[p2[0]];\n\t\t\t\tif (p2[1]) gb[5] = pal[p2[1]];\n\t\t\t\tif (p2[2]) gb[6] = pal[p2[2]];\n\t\t\t\tif (p2[3]) gb[7] = pal[p2[3]];\n\t\t\t}",
          "#ifdef AMBIENT_RACE_NEON\n\t\t\tambient_race_plot8(&draw[cx], pal, (uint16_t)pattern, spr->flip & 0x80);\n#else\n\t\t\tunsigned short* gb = &draw[cx];\n\t\t\tconst unsigned char* p2;\n\t\t\tunsigned char lo = pattern & 0xff;\n\t\t\tunsigned char hi = (pattern >> 8) & 0xff;\n\t\t\tif (spr->flip&0x80)\n\t\t\t{\n\t\t\t\tp2 = &mypatterns[lo<<2];\n\t\t\t\tif (p2[3]) gb[0] = pal[p2[3]];\n\t\t\t\tif (p2[2]) gb[1] = pal[p2[2]];\n\t\t\t\tif (p2[1]) gb[2] = pal[p2[1]];\n\t\t\t\tif (p2[0]) gb[3] = pal[p2[0]];\n\t\t\t\tp2 = &mypatterns[hi<<2];\n\t\t\t\tif (p2[3]) gb[4] = pal[p2[3]];\n\t\t\t\tif (p2[2]) gb[5] = pal[p2[2]];\n\t\t\t\tif (p2[1]) gb[6] = pal[p2[1]];\n\t\t\t\tif (p2[0]) gb[7] = pal[p2[0]];\n\t\t\t}\n\t\t\telse\n\t\t\t{\n\t\t\t\tp2 = &mypatterns[hi<<2];\n\t\t\t\tif (p2[0]) gb[0] = pal[p2[0]];\n\t\t\t\tif (p2[1]) gb[1] = pal[p2[1]];\n\t\t\t\tif (p2[2]) gb[2] = pal[p2[2]];\n\t\t\t\tif (p2[3]) gb[3] = pal[p2[3]];\n\t\t\t\tp2 = &mypatterns[lo<<2];\n\t\t\t\tif (p2[0]) gb[4] = pal[p2[0]];\n\t\t\t\tif (p2[1]) gb[5] = pal[p2[1]];\n\t\t\t\tif (p2[2]) gb[6] = pal[p2[2]];\n\t\t\t\tif (p2[3]) gb[7] = pal[p2[3]];\n\t\t\t}\n#endif"
      ],
      [
          "graphics.c",
          "\t\t\t\tunsigned short* gb = &draw[i];\n\t\t\t\tconst unsigned char* p2;\n\t\t\t\tunsigned char lo = pattern & 0xff;\n\t\t\t\tunsigned char hi = (pattern >> 8) & 0xff;\n\t\t\t\tif (tile&0x8000)\n\t\t\t\t{\n\t\t\t\t\t/* horizontal flip: reverse pixel order */\n\t\t\t\t\tp2 = &mypatterns[lo<<2];\n\t\t\t\t\tif (p2[3]) gb[0] = pal[p2[3]];\n\t\t\t\t\tif (p2[2]) gb[1] = pal[p2[2]];\n\t\t\t\t\tif (p2[1]) gb[2] = pal[p2[1]];\n\t\t\t\t\tif (p2[0]) gb[3] = pal[p2[0]];\n\t\t\t\t\tp2 = &mypatterns[hi<<2];\n\t\t\t\t\tif (p2[3]) gb[4] = pal[p2[3]];\n\t\t\t\t\tif (p2[2]) gb[5] = pal[p2[2]];\n\t\t\t\t\tif (p2[1]) gb[6] = pal[p2[1]];\n\t\t\t\t\tif (p2[0]) gb[7] = pal[p2[0]];\n\t\t\t\t}\n\t\t\t\telse\n\t\t\t\t{\n\t\t\t\t\tp2 = &mypatterns[hi<<2];\n\t\t\t\t\tif (p2[0]) gb[0] = pal[p2[0]];\n\t\t\t\t\tif (p2[1]) gb[1] = pal[p2[1]];\n\t\t\t\t\tif (p2[2]) gb[2] = pal[p2[2]];\n\t\t\t\t\tif (p2[3]) gb[3] = pal[p2[3]];\n\t\t\t\t\tp2 = &mypatterns[lo<<2];\n\t\t\t\t\tif (p2[0]) gb[4] = pal[p2[0]];\n\t\t\t\t\tif (p2[1]) gb[5] = pal[p2[1]];\n\t\t\t\t\tif (p2[2]) gb[6] = pal[p2[2]];\n\t\t\t\t\tif (p2[3]) gb[7] = pal[p2[3]];\n\t\t\t\t}",
          "#ifdef AMBIENT_RACE_NEON\n\t\t\t\tambient_race_plot8(&draw[i], pal, (uint16_t)pattern, tile & 0x8000);\n#else\n\t\t\t\tunsigned short* gb = &draw[i];\n\t\t\t\tconst unsigned char* p2;\n\t\t\t\tunsigned char lo = pattern & 0xff;\n\t\t\t\tunsigned char hi = (pattern >> 8) & 0xff;\n\t\t\t\tif (tile&0x8000)\n\t\t\t\t{\n\t\t\t\t\t/* horizontal flip: reverse pixel order */\n\t\t\t\t\tp2 = &mypatterns[lo<<2];\n\t\t\t\t\tif (p2[3]) gb[0] = pal[p2[3]];\n\t\t\t\t\tif (p2[2]) gb[1] = pal[p2[2]];\n\t\t\t\t\tif (p2[1]) gb[2] = pal[p2[1]];\n\t\t\t\t\tif (p2[0]) gb[3] = pal[p2[0]];\n\t\t\t\t\tp2 = &mypatterns[hi<<2];\n\t\t\t\t\tif (p2[3]) gb[4] = pal[p2[3]];\n\t\t\t\t\tif (p2[2]) gb[5] = pal[p2[2]];\n\t\t\t\t\tif (p2[1]) gb[6] = pal[p2[1]];\n\t\t\t\t\tif (p2[0]) gb[7] = pal[p2[0]];\n\t\t\t\t}\n\t\t\t\telse\n\t\t\t\t{\n\t\t\t\t\tp2 = &mypatterns[hi<<2];\n\t\t\t\t\tif (p2[0]) gb[0] = pal[p2[0]];\n\t\t\t\t\tif (p2[1]) gb[1] = pal[p2[1]];\n\t\t\t\t\tif (p2[2]) gb[2] = pal[p2[2]];\n\t\t\t\t\tif (p2[3]) gb[3] = pal[p2[3]];\n\t\t\t\t\tp2 = &mypatterns[lo<<2];\n\t\t\t\t\tif (p2[0]) gb[4] = pal[p2[0]];\n\t\t\t\t\tif (p2[1]) gb[5] = pal[p2[1]];\n\t\t\t\t\tif (p2[2]) gb[6] = pal[p2[2]];\n\t\t\t\t\tif (p2[3]) gb[7] = pal[p2[3]];\n\t\t\t\t}\n#endif"
      ]
  ],
  "swanstation": [
    [
      "src/libretro/libretro_host_interface.cpp",
      "  const std::string path = no_disc ? std::string() : info.image_paths[info.image_index];",
      "  static const std::string empty_path;\n  const std::string& path = no_disc ? empty_path : info.image_paths[info.image_index];"
    ]
  ],
  "mednafen_psx_hw": [
    [
      "libretro.c",
      "      for (bi = 0; bi < sizeof(vcd_ids) / sizeof(vcd_ids[0]); bi++)\n         if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, vcd_ids[bi]))\n            vcd_pad |= (uint16_t)(1u << bi);",
      "      if (libretro_supports_bitmasks)\n      {\n         const uint16_t mask = (uint16_t)input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK);\n         for (bi = 0; bi < sizeof(vcd_ids) / sizeof(vcd_ids[0]); bi++)\n            if (mask & (1u << vcd_ids[bi]))\n               vcd_pad |= (uint16_t)(1u << bi);\n      }\n      else\n      {\n         for (bi = 0; bi < sizeof(vcd_ids) / sizeof(vcd_ids[0]); bi++)\n            if (input_state_cb(0, RETRO_DEVICE_JOYPAD, 0, vcd_ids[bi]))\n               vcd_pad |= (uint16_t)(1u << bi);\n      }"
    ]
  ],
  "gambatte": [
      [
          "libgambatte/libretro/libretro.cpp",
          "   gambatte::video_pixel_t *curr = video_buf;\n   gambatte::video_pixel_t *prev = video_buf_prev_1;\n   size_t x, y;\n\n   for (y = 0; y < VIDEO_HEIGHT; y++)\n   {\n      for (x = 0; x < VIDEO_WIDTH; x++)",
          "   gambatte::video_pixel_t *curr = video_buf;\n   gambatte::video_pixel_t *prev = video_buf_prev_1;\n   size_t x, y;\n\n   for (y = 0; y < VIDEO_HEIGHT; y++)\n   {\n      x = 0;\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#if defined(VIDEO_RGB565) || defined(VIDEO_ABGR1555)\n#if defined(VIDEO_RGB565)\n      const uint16x8_t lsb = vdupq_n_u16(0x0821);\n#else\n      const uint16x8_t lsb = vdupq_n_u16(0x0521);\n#endif\n      for (; x + 8 <= VIDEO_WIDTH; x += 8)\n      {\n         const uint16x8_t a = vld1q_u16(curr + x), b = vld1q_u16(prev + x);\n         const uint16x8_t diff = veorq_u16(a, b);\n         const uint16x8_t result = vaddq_u16(vaddq_u16(vandq_u16(a, b),\n             vshrq_n_u16(vbicq_u16(diff, lsb), 1)), vandq_u16(diff, lsb));\n         vst1q_u16(prev + x, a);\n         vst1q_u16(curr + x, result);\n      }\n#else\n      const uint32x4_t lsb = vdupq_n_u32(0x010101);\n      for (; x + 4 <= VIDEO_WIDTH; x += 4)\n      {\n         const uint32x4_t a = vld1q_u32(curr + x), b = vld1q_u32(prev + x);\n         /* Preserve the original unsigned 32-bit addition and rounding. */\n         const uint32x4_t result = vshrq_n_u32(vaddq_u32(vaddq_u32(a, b),\n             vandq_u32(veorq_u32(a, b), lsb)), 1);\n         vst1q_u32(prev + x, a);\n         vst1q_u32(curr + x, result);\n      }\n#endif\n#endif\n      for (; x < VIDEO_WIDTH; x++)"
      ],
      [
          "libgambatte/libretro/libretro.cpp",
          "#include <stdlib.h>",
          "#include <stdlib.h>\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#endif"
      ]
  ],
  "genesis_plus_gx": [
    [
      "core/sound/sound.c",
      "    if (!audio_hard_disable)\r\n    {\r\n      /* flush FM samples */\r\n      if (config.hq_fm)\r\n      {\r\n        /* high-quality Band-Limited synthesis */\r\n        do\r\n        {\r\n          /* left & right channels */\r\n          l = ((*ptr++ * preamp) / 100);\r\n          r = ((*ptr++ * preamp) / 100);\r\n          blip_add_delta(snd.blips[0], time, l - prev_l, r - prev_r);\r\n          prev_l = l;\r\n          prev_r = r;\r\n\r\n          /* increment time counter */\r\n          time += fm_cycles_ratio;\r\n        } while (time < cycles);\r\n      }\r\n      else\r\n      {\r\n        /* faster Linear Interpolation */\r\n        do\r\n        {\r\n          /* left & right channels */\r\n          l = ((*ptr++ * preamp) / 100);\r\n          r = ((*ptr++ * preamp) / 100);\r\n          blip_add_delta_fast(snd.blips[0], time, l - prev_l, r - prev_r);\r\n          prev_l = l;\r\n          prev_r = r;\r\n\r\n          /* increment time counter */\r\n          time += fm_cycles_ratio;\r\n        } while (time < cycles);\r\n      }\r\n    }",
      "    if (!audio_hard_disable)\r\n    {\r\n      /* At unity gain the FM samples need no multiply/divide. */\r\n      if (preamp == 100)\r\n      {\r\n        /* flush FM samples */\r\n        if (config.hq_fm)\r\n        {\r\n          /* high-quality Band-Limited synthesis */\r\n          do\r\n          {\r\n            /* left & right channels */\r\n            l = *ptr++;\r\n            r = *ptr++;\r\n            blip_add_delta(snd.blips[0], time, l - prev_l, r - prev_r);\r\n            prev_l = l;\r\n            prev_r = r;\r\n  \r\n            /* increment time counter */\r\n            time += fm_cycles_ratio;\r\n          } while (time < cycles);\r\n        }\r\n        else\r\n        {\r\n          /* faster Linear Interpolation */\r\n          do\r\n          {\r\n            /* left & right channels */\r\n            l = *ptr++;\r\n            r = *ptr++;\r\n            blip_add_delta_fast(snd.blips[0], time, l - prev_l, r - prev_r);\r\n            prev_l = l;\r\n            prev_r = r;\r\n  \r\n            /* increment time counter */\r\n            time += fm_cycles_ratio;\r\n          } while (time < cycles);\r\n        }\r\n      }\r\n      else\r\n      {\r\n        /* flush FM samples */\r\n        if (config.hq_fm)\r\n        {\r\n          /* high-quality Band-Limited synthesis */\r\n          do\r\n          {\r\n            /* left & right channels */\r\n            l = ((*ptr++ * preamp) / 100);\r\n            r = ((*ptr++ * preamp) / 100);\r\n            blip_add_delta(snd.blips[0], time, l - prev_l, r - prev_r);\r\n            prev_l = l;\r\n            prev_r = r;\r\n  \r\n            /* increment time counter */\r\n            time += fm_cycles_ratio;\r\n          } while (time < cycles);\r\n        }\r\n        else\r\n        {\r\n          /* faster Linear Interpolation */\r\n          do\r\n          {\r\n            /* left & right channels */\r\n            l = ((*ptr++ * preamp) / 100);\r\n            r = ((*ptr++ * preamp) / 100);\r\n            blip_add_delta_fast(snd.blips[0], time, l - prev_l, r - prev_r);\r\n            prev_l = l;\r\n            prev_r = r;\r\n  \r\n            /* increment time counter */\r\n            time += fm_cycles_ratio;\r\n          } while (time < cycles);\r\n        }\r\n      }\r\n    }"
    ]
  ],
  "stella2014": [
      [
          "libretro.cxx",
          "    std::string s = state.get();\n    if(size < s.size() + AF_TRAILER_SIZE)\n        return false;\n    memcpy(data, s.data(), s.size());\n\n    uint8_t *trailer = (uint8_t*)data + s.size();",
          "    const uint32_t state_size = state.size();\n    if (!data || !state_size || size < AF_TRAILER_SIZE ||\n        state_size > size - AF_TRAILER_SIZE)\n        return false;\n    try\n    {\n        state.setPosition(0);\n        state.getByteArray((uint8_t*)data, state_size);\n    }\n    catch (...)\n    {\n        return false;\n    }\n\n    uint8_t *trailer = (uint8_t*)data + state_size;"
      ],
      [
          "libretro.cxx",
          "#include <libretro.h>",
          "#include <libretro.h>\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#define AMBIENT_STELLA_NEON 1\n#endif\n\n/* Resolve the palette exactly as before, then vectorize packed mixing and\n * independent channel decay. P=0 denotes the simple 50:50 mix, not ghosting. */\ntemplate<unsigned P> static inline int ambient_stella_blend16(const uint8_t *in,\n      const uint16_t *pal, uint16_t *prev, uint16_t *out, int count)\n{\n#ifdef AMBIENT_STELLA_NEON\n   int i = 0;\n   const uint16x8_t mask = vdupq_n_u16(31);\n   for (; count - i >= 8; i += 8)\n   {\n      const uint16_t colors[8] = {pal[in[i + 0]], pal[in[i + 1]], pal[in[i + 2]], pal[in[i + 3]], pal[in[i + 4]], pal[in[i + 5]], pal[in[i + 6]], pal[in[i + 7]]};\n      const uint16x8_t a = vld1q_u16(colors), b = vld1q_u16(prev + i);\n      uint16x8_t result;\n      if (P == 0)\n      {\n         const uint16x8_t lsb = vdupq_n_u16(0x821);\n         const uint16x8_t diff = veorq_u16(a, b);\n         result = vaddq_u16(vaddq_u16(vandq_u16(a, b),\n            vshrq_n_u16(vbicq_u16(diff, lsb), 1)), vandq_u16(diff, lsb));\n         vst1q_u16(prev + i, a);\n      }\n      else\n      {\n         const uint16x8_t ra = vandq_u16(vshrq_n_u16(a, 11), mask);\n         const uint16x8_t rb = vandq_u16(vshrq_n_u16(b, 11), mask);\n         const uint16x8_t r = vmaxq_u16(ra, vaddq_u16(\n            vshrq_n_u16(vmulq_n_u16(ra, 128 - P), 7),\n            vshrq_n_u16(vmulq_n_u16(rb, P), 7)));\n         const uint16x8_t ga = vandq_u16(vshrq_n_u16(a, 6), mask);\n         const uint16x8_t gb = vandq_u16(vshrq_n_u16(b, 6), mask);\n         const uint16x8_t g = vmaxq_u16(ga, vaddq_u16(\n            vshrq_n_u16(vmulq_n_u16(ga, 128 - P), 7),\n            vshrq_n_u16(vmulq_n_u16(gb, P), 7)));\n         const uint16x8_t ba = vandq_u16(a, mask);\n         const uint16x8_t bb = vandq_u16(b, mask);\n         const uint16x8_t blue = vmaxq_u16(ba, vaddq_u16(\n            vshrq_n_u16(vmulq_n_u16(ba, 128 - P), 7),\n            vshrq_n_u16(vmulq_n_u16(bb, P), 7)));\n         result = vorrq_u16(vorrq_u16(vshlq_n_u16(r, 11), vshlq_n_u16(g, 6)), blue);\n         vst1q_u16(prev + i, result);\n      }\n      vst1q_u16(out + i, result);\n   }\n   return i;\n#else\n   (void)in; (void)pal; (void)prev; (void)out; (void)count;\n   return 0;\n#endif\n}\n\ntemplate<unsigned P> static inline int ambient_stella_blend32(const uint8_t *in,\n      const uint32_t *pal, uint32_t *prev, uint32_t *out, int count)\n{\n#ifdef AMBIENT_STELLA_NEON\n   int i = 0;\n   const uint32x4_t mask = vdupq_n_u32(255);\n   for (; count - i >= 4; i += 4)\n   {\n      const uint32_t colors[4] = {pal[in[i + 0]], pal[in[i + 1]], pal[in[i + 2]], pal[in[i + 3]]};\n      const uint32x4_t a = vld1q_u32(colors), b = vld1q_u32(prev + i);\n      uint32x4_t result;\n      if (P == 0)\n      {\n         const uint32x4_t lsb = vdupq_n_u32(0x1010101);\n         result = vshrq_n_u32(vaddq_u32(vaddq_u32(a, b),\n            vandq_u32(veorq_u32(a, b), lsb)), 1);\n         vst1q_u32(prev + i, a);\n      }\n      else\n      {\n         const uint32x4_t ra = vandq_u32(vshrq_n_u32(a, 16), mask);\n         const uint32x4_t rb = vandq_u32(vshrq_n_u32(b, 16), mask);\n         const uint32x4_t r = vmaxq_u32(ra, vaddq_u32(\n            vshrq_n_u32(vmulq_n_u32(ra, 128 - P), 7),\n            vshrq_n_u32(vmulq_n_u32(rb, P), 7)));\n         const uint32x4_t ga = vandq_u32(vshrq_n_u32(a, 8), mask);\n         const uint32x4_t gb = vandq_u32(vshrq_n_u32(b, 8), mask);\n         const uint32x4_t g = vmaxq_u32(ga, vaddq_u32(\n            vshrq_n_u32(vmulq_n_u32(ga, 128 - P), 7),\n            vshrq_n_u32(vmulq_n_u32(gb, P), 7)));\n         const uint32x4_t ba = vandq_u32(a, mask);\n         const uint32x4_t bb = vandq_u32(b, mask);\n         const uint32x4_t blue = vmaxq_u32(ba, vaddq_u32(\n            vshrq_n_u32(vmulq_n_u32(ba, 128 - P), 7),\n            vshrq_n_u32(vmulq_n_u32(bb, P), 7)));\n         result = vorrq_u32(vorrq_u32(vshlq_n_u32(r, 16), vshlq_n_u32(g, 8)), blue);\n         vst1q_u32(prev + i, result);\n      }\n      vst1q_u32(out + i, result);\n   }\n   return i;\n#else\n   (void)in; (void)pal; (void)prev; (void)out; (void)count;\n   return 0;\n#endif\n}"
      ],
      [
          "libretro.cxx",
          "#define BLEND_FRAMES_GHOST_16(persistence)                                                         \\\n{                                                                                                  \\\n   const uint32_t *palette32 = console->getPalette(0);                                             \\\n   uint16_t *palette16       = currentPalette16;                                                   \\\n   uint8_t *in                 = stella_fb;                                                          \\\n   uint16_t *prev            = (uint16_t*)frameBufferPrev;                                         \\\n   uint16_t *out             = (uint16_t*)frameBuffer;                                             \\\n   int i;                                                                                          \\\n                                                                                                   \\\n   /* If palette has changed, re-cache converted                                                   \\\n    * RGB565 values */                                                                             \\\n   if (palette32 != currentPalette32)                                                              \\\n   {                                                                                               \\\n      currentPalette32 = palette32;                                                                \\\n      convert_palette(palette32, palette16);                                                       \\\n   }                                                                                               \\\n                                                                                                   \\\n   for (i = 0; i < width * height; i++)                                                            \\\n   {                                                                                               \\\n      /* Get colours from current + previous frames */                                             \\\n      uint16_t color_curr = *(palette16 + *(in + i));                                              \\\n      uint16_t color_prev = *(prev + i);                                                           \\\n                                                                                                   \\\n      /* Unpack colours */                                                                         \\\n      uint16_t r_curr     = (color_curr >> 11) & 0x1F;                                             \\\n      uint16_t g_curr     = (color_curr >>  6) & 0x1F;                                             \\\n      uint16_t b_curr     = (color_curr      ) & 0x1F;                                             \\\n                                                                                                   \\\n      uint16_t r_prev     = (color_prev >> 11) & 0x1F;                                             \\\n      uint16_t g_prev     = (color_prev >>  6) & 0x1F;                                             \\\n      uint16_t b_prev     = (color_prev      ) & 0x1F;                                             \\\n                                                                                                   \\\n      /* Mix colors */                                                                             \\\n      uint16_t r_mix      = ((r_curr * (128 - persistence)) >> 7) + ((r_prev * persistence) >> 7); \\\n      uint16_t g_mix      = ((g_curr * (128 - persistence)) >> 7) + ((g_prev * persistence) >> 7); \\\n      uint16_t b_mix      = ((b_curr * (128 - persistence)) >> 7) + ((b_prev * persistence) >> 7); \\\n                                                                                                   \\\n      /* Output colour is the maximum of the input                                                 \\\n       * and decayed values */                                                                     \\\n      uint16_t r_out      = (r_mix > r_curr) ? r_mix : r_curr;                                     \\\n      uint16_t g_out      = (g_mix > g_curr) ? g_mix : g_curr;                                     \\\n      uint16_t b_out      = (b_mix > b_curr) ? b_mix : b_curr;                                     \\\n      uint16_t color_out  = r_out << 11 | g_out << 6 | b_out;                                      \\\n                                                                                                   \\\n      /* Assign colour and store for next frame */                                                 \\\n      *(out++)            = color_out;                                                             \\\n      *(prev + i)         = color_out;                                                             \\\n   }                                                                                               \\\n}",
          "#define BLEND_FRAMES_GHOST_16(persistence)                                                         \\\n{                                                                                                  \\\n   const uint32_t *palette32 = console->getPalette(0);                                             \\\n   uint16_t *palette16       = currentPalette16;                                                   \\\n   uint8_t *in                 = stella_fb;                                                          \\\n   uint16_t *prev            = (uint16_t*)frameBufferPrev;                                         \\\n   uint16_t *out             = (uint16_t*)frameBuffer;                                             \\\n   int i;                                                                                          \\\n                                                                                                   \\\n   /* If palette has changed, re-cache converted                                                   \\\n    * RGB565 values */                                                                             \\\n   if (palette32 != currentPalette32)                                                              \\\n   {                                                                                               \\\n      currentPalette32 = palette32;                                                                \\\n      convert_palette(palette32, palette16);                                                       \\\n   }                                                                                               \\\n                                                                                                   \\\n   i = ambient_stella_blend16<persistence>(in, palette16, prev, out, width * height);               \\\n   out += i;                                                                                        \\\n   for (; i < width * height; i++)                                                                  \\\n   {                                                                                               \\\n      /* Get colours from current + previous frames */                                             \\\n      uint16_t color_curr = *(palette16 + *(in + i));                                              \\\n      uint16_t color_prev = *(prev + i);                                                           \\\n                                                                                                   \\\n      /* Unpack colours */                                                                         \\\n      uint16_t r_curr     = (color_curr >> 11) & 0x1F;                                             \\\n      uint16_t g_curr     = (color_curr >>  6) & 0x1F;                                             \\\n      uint16_t b_curr     = (color_curr      ) & 0x1F;                                             \\\n                                                                                                   \\\n      uint16_t r_prev     = (color_prev >> 11) & 0x1F;                                             \\\n      uint16_t g_prev     = (color_prev >>  6) & 0x1F;                                             \\\n      uint16_t b_prev     = (color_prev      ) & 0x1F;                                             \\\n                                                                                                   \\\n      /* Mix colors */                                                                             \\\n      uint16_t r_mix      = ((r_curr * (128 - persistence)) >> 7) + ((r_prev * persistence) >> 7); \\\n      uint16_t g_mix      = ((g_curr * (128 - persistence)) >> 7) + ((g_prev * persistence) >> 7); \\\n      uint16_t b_mix      = ((b_curr * (128 - persistence)) >> 7) + ((b_prev * persistence) >> 7); \\\n                                                                                                   \\\n      /* Output colour is the maximum of the input                                                 \\\n       * and decayed values */                                                                     \\\n      uint16_t r_out      = (r_mix > r_curr) ? r_mix : r_curr;                                     \\\n      uint16_t g_out      = (g_mix > g_curr) ? g_mix : g_curr;                                     \\\n      uint16_t b_out      = (b_mix > b_curr) ? b_mix : b_curr;                                     \\\n      uint16_t color_out  = r_out << 11 | g_out << 6 | b_out;                                      \\\n                                                                                                   \\\n      /* Assign colour and store for next frame */                                                 \\\n      *(out++)            = color_out;                                                             \\\n      *(prev + i)         = color_out;                                                             \\\n   }                                                                                               \\\n}"
      ],
      [
          "libretro.cxx",
          "static void blend_frames_mix_16(uint8_t *stella_fb, int width, int height)\n{\n   const uint32_t *palette32 = console->getPalette(0);\n   uint16_t *palette16       = currentPalette16;\n   uint8_t *in                 = stella_fb;\n   uint16_t *prev            = (uint16_t*)frameBufferPrev;\n   uint16_t *out             = (uint16_t*)frameBuffer;\n   int i;\n\n   /* If palette has changed, re-cache converted\n    * RGB565 values */\n   if (palette32 != currentPalette32)\n   {\n      currentPalette32 = palette32;\n      convert_palette(palette32, palette16);\n   }\n\n   for (i = 0; i < width * height; i++)\n   {\n      /* Get colours from current + previous frames */\n      uint16_t color_curr = *(palette16 + *(in + i));\n      uint16_t color_prev = *(prev + i);\n\n      /* Store colours for next frame */\n      *(prev + i) = color_curr;\n\n      /* Mix colours */\n      *(out++) = (color_curr + color_prev + ((color_curr ^ color_prev) & 0x821)) >> 1;\n   }\n}",
          "static void blend_frames_mix_16(uint8_t *stella_fb, int width, int height)\n{\n   const uint32_t *palette32 = console->getPalette(0);\n   uint16_t *palette16       = currentPalette16;\n   uint8_t *in                 = stella_fb;\n   uint16_t *prev            = (uint16_t*)frameBufferPrev;\n   uint16_t *out             = (uint16_t*)frameBuffer;\n   int i;\n\n   /* If palette has changed, re-cache converted\n    * RGB565 values */\n   if (palette32 != currentPalette32)\n   {\n      currentPalette32 = palette32;\n      convert_palette(palette32, palette16);\n   }\n\n   i = ambient_stella_blend16<0>(in, palette16, prev, out, width * height);\n   out += i;\n   for (; i < width * height; i++)\n   {\n      /* Get colours from current + previous frames */\n      uint16_t color_curr = *(palette16 + *(in + i));\n      uint16_t color_prev = *(prev + i);\n\n      /* Store colours for next frame */\n      *(prev + i) = color_curr;\n\n      /* Mix colours */\n      *(out++) = (color_curr + color_prev + ((color_curr ^ color_prev) & 0x821)) >> 1;\n   }\n}"
      ],
      [
          "libretro.cxx",
          "#define BLEND_FRAMES_GHOST_32(persistence)                                                         \\\n{                                                                                                  \\\n   const uint32_t *palette = console->getPalette(0);                                               \\\n   uint8_t *in               = stella_fb;                                                            \\\n   uint32_t *prev          = (uint32_t*)frameBufferPrev;                                           \\\n   uint32_t *out           = (uint32_t*)frameBuffer;                                               \\\n   int i;                                                                                          \\\n                                                                                                   \\\n   for (i = 0; i < width * height; i++)                                                            \\\n   {                                                                                               \\\n      /* Get colours from current + previous frames */                                             \\\n      uint32_t color_curr = *(palette + *(in + i));                                                \\\n      uint32_t color_prev = *(prev + i);                                                           \\\n                                                                                                   \\\n      /* Unpack colours */                                                                         \\\n      uint32_t r_curr     = (color_curr >> 16) & 0xFF;                                             \\\n      uint32_t g_curr     = (color_curr >>  8) & 0xFF;                                             \\\n      uint32_t b_curr     = (color_curr      ) & 0xFF;                                             \\\n                                                                                                   \\\n      uint32_t r_prev     = (color_prev >> 16) & 0xFF;                                             \\\n      uint32_t g_prev     = (color_prev >>  8) & 0xFF;                                             \\\n      uint32_t b_prev     = (color_prev      ) & 0xFF;                                             \\\n                                                                                                   \\\n      /* Mix colors */                                                                             \\\n      uint32_t r_mix      = ((r_curr * (128 - persistence)) >> 7) + ((r_prev * persistence) >> 7); \\\n      uint32_t g_mix      = ((g_curr * (128 - persistence)) >> 7) + ((g_prev * persistence) >> 7); \\\n      uint32_t b_mix      = ((b_curr * (128 - persistence)) >> 7) + ((b_prev * persistence) >> 7); \\\n                                                                                                   \\\n      /* Output colour is the maximum of the input                                                 \\\n       * and decayed values */                                                                     \\\n      uint32_t r_out      = (r_mix > r_curr) ? r_mix : r_curr;                                     \\\n      uint32_t g_out      = (g_mix > g_curr) ? g_mix : g_curr;                                     \\\n      uint32_t b_out      = (b_mix > b_curr) ? b_mix : b_curr;                                     \\\n      uint32_t color_out  = r_out << 16 | g_out << 8 | b_out;                                      \\\n                                                                                                   \\\n      /* Assign colour and store for next frame */                                                 \\\n      *(out++)            = color_out;                                                             \\\n      *(prev + i)         = color_out;                                                             \\\n   }                                                                                               \\\n}",
          "#define BLEND_FRAMES_GHOST_32(persistence)                                                         \\\n{                                                                                                  \\\n   const uint32_t *palette = console->getPalette(0);                                               \\\n   uint8_t *in               = stella_fb;                                                            \\\n   uint32_t *prev          = (uint32_t*)frameBufferPrev;                                           \\\n   uint32_t *out           = (uint32_t*)frameBuffer;                                               \\\n   int i;                                                                                          \\\n                                                                                                   \\\n   i = ambient_stella_blend32<persistence>(in, palette, prev, out, width * height);                 \\\n   out += i;                                                                                        \\\n   for (; i < width * height; i++)                                                                  \\\n   {                                                                                               \\\n      /* Get colours from current + previous frames */                                             \\\n      uint32_t color_curr = *(palette + *(in + i));                                                \\\n      uint32_t color_prev = *(prev + i);                                                           \\\n                                                                                                   \\\n      /* Unpack colours */                                                                         \\\n      uint32_t r_curr     = (color_curr >> 16) & 0xFF;                                             \\\n      uint32_t g_curr     = (color_curr >>  8) & 0xFF;                                             \\\n      uint32_t b_curr     = (color_curr      ) & 0xFF;                                             \\\n                                                                                                   \\\n      uint32_t r_prev     = (color_prev >> 16) & 0xFF;                                             \\\n      uint32_t g_prev     = (color_prev >>  8) & 0xFF;                                             \\\n      uint32_t b_prev     = (color_prev      ) & 0xFF;                                             \\\n                                                                                                   \\\n      /* Mix colors */                                                                             \\\n      uint32_t r_mix      = ((r_curr * (128 - persistence)) >> 7) + ((r_prev * persistence) >> 7); \\\n      uint32_t g_mix      = ((g_curr * (128 - persistence)) >> 7) + ((g_prev * persistence) >> 7); \\\n      uint32_t b_mix      = ((b_curr * (128 - persistence)) >> 7) + ((b_prev * persistence) >> 7); \\\n                                                                                                   \\\n      /* Output colour is the maximum of the input                                                 \\\n       * and decayed values */                                                                     \\\n      uint32_t r_out      = (r_mix > r_curr) ? r_mix : r_curr;                                     \\\n      uint32_t g_out      = (g_mix > g_curr) ? g_mix : g_curr;                                     \\\n      uint32_t b_out      = (b_mix > b_curr) ? b_mix : b_curr;                                     \\\n      uint32_t color_out  = r_out << 16 | g_out << 8 | b_out;                                      \\\n                                                                                                   \\\n      /* Assign colour and store for next frame */                                                 \\\n      *(out++)            = color_out;                                                             \\\n      *(prev + i)         = color_out;                                                             \\\n   }                                                                                               \\\n}"
      ],
      [
          "libretro.cxx",
          "static void blend_frames_mix_32(uint8_t *stella_fb, int width, int height)\n{\n   const uint32_t *palette = console->getPalette(0);\n   uint8_t *in               = stella_fb;\n   uint32_t *prev          = (uint32_t*)frameBufferPrev;\n   uint32_t *out           = (uint32_t*)frameBuffer;\n   int i;\n\n   for (i = 0; i < width * height; i++)\n   {\n      /* Get colours from current + previous frames */\n      uint32_t color_curr = *(palette + *(in + i));\n      uint32_t color_prev = *(prev + i);\n\n      /* Store colours for next frame */\n      *(prev + i) = color_curr;\n\n      /* Mix colours */\n      *(out++) = (color_curr + color_prev + ((color_curr ^ color_prev) & 0x1010101)) >> 1;\n   }\n}",
          "static void blend_frames_mix_32(uint8_t *stella_fb, int width, int height)\n{\n   const uint32_t *palette = console->getPalette(0);\n   uint8_t *in               = stella_fb;\n   uint32_t *prev          = (uint32_t*)frameBufferPrev;\n   uint32_t *out           = (uint32_t*)frameBuffer;\n   int i;\n\n   i = ambient_stella_blend32<0>(in, palette, prev, out, width * height);\n   out += i;\n   for (; i < width * height; i++)\n   {\n      /* Get colours from current + previous frames */\n      uint32_t color_curr = *(palette + *(in + i));\n      uint32_t color_prev = *(prev + i);\n\n      /* Store colours for next frame */\n      *(prev + i) = color_curr;\n\n      /* Mix colours */\n      *(out++) = (color_curr + color_prev + ((color_curr ^ color_prev) & 0x1010101)) >> 1;\n   }\n}"
      ]
  ],
  "mupen64plus_next_gles3": [
    [
      "custom/mupen64plus-core/plugin/emulate_game_controller_via_libretro.c",
      "   // Convert cartesian coordinate analog stick to polar coordinates\n   radius = sqrt(analogX * analogX + analogY * analogY);\n   angle = atan2(analogY, analogX);\n\n   if (radius > astick_deadzone)\n   {",
      "   // An idle stick needs neither sqrt nor atan2. Widen before squaring\n   // so the two -32768 inputs cannot overflow a signed 32-bit sum.\n   const double radius_squared = (double)analogX * analogX + (double)analogY * analogY;\n   if (astick_deadzone < 0 || radius_squared > (double)astick_deadzone * astick_deadzone)\n   {\n      radius = sqrt(radius_squared);\n      angle = atan2(analogY, analogX);"
    ]
  ],
  "fceumm": [
    [
      "src/drivers/libretro/libretro.c",
      "               if (input_cb(player, RETRO_DEVICE_JOYPAD, 0, turbomap[i].retro) || input_cb(player, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_R3))",
      "               if (libretro_supports_bitmasks ?\n                     (ret & ((1u << turbomap[i].retro) | (1u << RETRO_DEVICE_ID_JOYPAD_R3))) != 0 :\n                     (input_cb(player, RETRO_DEVICE_JOYPAD, 0, turbomap[i].retro) ||\n                      input_cb(player, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_R3)))"
    ],
    [
      "src/drivers/libretro/libretro.c",
      "#include <stdint.h>\n",
      "#include <stdint.h>\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#endif\n"
    ],
    [
      "src/drivers/libretro/libretro.c",
      "      for (k = 0; k < run; k++)\n      {\n         int32_t cur        = sound_buffer[i + k];\n         uint16_t dly       = ring[pos + k];\n         ring[pos + k]      = (uint16_t)cur;\n         sound_buffer[i + k] = STEREO_PACK_PAIR(cur, dly);\n      }",
      "      k = 0;\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n      for (; k + 8 <= run; k += 8)\n      {\n         const uint16x8_t cur = vcombine_u16(vmovn_u32(vreinterpretq_u32_s32(vld1q_s32(sound_buffer + i + k))),\n                                             vmovn_u32(vreinterpretq_u32_s32(vld1q_s32(sound_buffer + i + k + 4))));\n         const uint16x8_t dly = vld1q_u16(ring + pos + k);\n         vst1q_u16(ring + pos + k, cur);\n#ifdef MSB_FIRST\n         const uint16x8_t high = dly, low = cur;\n#else\n         const uint16x8_t high = cur, low = dly;\n#endif\n         const uint32x4_t a = vorrq_u32(vshll_n_u16(vget_low_u16(high), 16), vmovl_u16(vget_low_u16(low)));\n         const uint32x4_t b = vorrq_u32(vshll_n_u16(vget_high_u16(high), 16), vmovl_u16(vget_high_u16(low)));\n         vst1q_s32(sound_buffer + i + k, vreinterpretq_s32_u32(a));\n         vst1q_s32(sound_buffer + i + k + 4, vreinterpretq_s32_u32(b));\n      }\n#endif\n      for (; k < run; k++)\n      {\n         int32_t cur        = sound_buffer[i + k];\n         uint16_t dly       = ring[pos + k];\n         ring[pos + k]      = (uint16_t)cur;\n         sound_buffer[i + k] = STEREO_PACK_PAIR(cur, dly);\n      }"
    ]
  ],
  "gpsp": [
    [
      "libretro/libretro.c",
      "   for (i = 0; i < npx; i++)\n   {\n      uint16_t rgb_curr = src_curr[i];\n      uint16_t rgb_prev = src_prev[i];\n\n      /* Mix colours:",
      "   i = 0;\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n   {\n      const uint16x8_t lsb = vdupq_n_u16(0x0821);\n      const uint16x8_t other = vdupq_n_u16(0xF7DE);\n      for (; i + 8 <= npx; i += 8)\n      {\n         const uint16x8_t a = vld1q_u16(src_curr + i), b = vld1q_u16(src_prev + i);\n         const uint16x8_t diff = veorq_u16(a, b);\n         const uint16x8_t mix = vaddq_u16(vaddq_u16(vandq_u16(a, b),\n             vshrq_n_u16(vandq_u16(diff, other), 1)), vandq_u16(diff, lsb));\n         vst1q_u16(dst + i, mix);\n      }\n   }\n#endif\n   for (; i < npx; i++)\n   {\n      uint16_t rgb_curr = src_curr[i];\n      uint16_t rgb_prev = src_prev[i];\n\n      /* Mix colours:"
    ],
    [
      "libretro/libretro.c",
      "#include <stdio.h>",
      "#include <stdio.h>\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#endif"
    ],
    [
      "libretro/libretro.c",
      "   for (i = 0; i < npx; i++)\n   {\n      uint16_t rgb_curr = src_curr[i];\n      uint16_t rgb_prev = src_prev[i];\n\n      uint16_t rgb_mix  = (rgb_curr + rgb_prev + ((rgb_curr ^ rgb_prev) & 0x821)) >> 1;\n\n      /* Convert colour to RGB555 and perform lookup */\n      dst[i] = gba_cc_lut[((rgb_mix & 0xFFC0) >> 1) | (rgb_mix & 0x1F)];\n   }",
      "   i = 0;\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n   {\n      const uint16x8_t lsb = vdupq_n_u16(0x0821);\n      const uint16x8_t upper = vdupq_n_u16(0xFFC0);\n      const uint16x8_t lower = vdupq_n_u16(0x001F);\n      for (; i + 8 <= npx; i += 8)\n      {\n         const uint16x8_t a = vld1q_u16(src_curr + i), b = vld1q_u16(src_prev + i);\n         const uint16x8_t correction = vandq_u16(veorq_u16(a, b), lsb);\n         const uint16x8_t rgb = vaddq_u16(vhaddq_u16(a, b), vrshrq_n_u16(correction, 1));\n         uint16_t indices[8];\n         vst1q_u16(indices, vorrq_u16(vshrq_n_u16(vandq_u16(rgb, upper), 1), vandq_u16(rgb, lower)));\n         /* NEON has no general 32K-entry gather; retain the exact scalar LUT. */\n         for (unsigned lane = 0; lane < 8; ++lane)\n            dst[i + lane] = gba_cc_lut[indices[lane]];\n      }\n   }\n#endif\n   for (; i < npx; i++)\n   {\n      uint16_t rgb_curr = src_curr[i];\n      uint16_t rgb_prev = src_prev[i];\n      uint16_t rgb_mix  = (rgb_curr + rgb_prev + ((rgb_curr ^ rgb_prev) & 0x821)) >> 1;\n      dst[i] = gba_cc_lut[((rgb_mix & 0xFFC0) >> 1) | (rgb_mix & 0x1F)];\n   }"
    ]
  ],
  "parallel_n64": [
    [
      "mupen64plus-core/src/plugin/emulate_game_controller_via_libretro.c",
      "   // Integer stick radius (replaces the polar sqrt/atan2 round-trip)\n   radius = analog_isqrt64( (uint64_t)((int64_t)x * x)\n                          + (uint64_t)((int64_t)y * y) );",
      "   // floor(sqrt(r2)) <= deadzone iff r2 < (deadzone+1)^2.\n   const uint64_t r2 = (uint64_t)((int64_t)x * x) + (uint64_t)((int64_t)y * y);\n   if (astick_deadzone >= 0)\n   {\n      const uint64_t limit = (uint64_t)astick_deadzone + 1;\n      if (r2 < limit * limit)\n      {\n         *outX = 0;\n         *outY = 0;\n         return;\n      }\n   }\n   radius = analog_isqrt64(r2);"
    ]
  ],
  "armsx2": [
    [
      "pcsx2-libretro/Main.cpp",
      "static retro_input_state_t input_state_cb;",
      "static retro_input_state_t input_state_cb;\nstatic bool ambient_input_bitmasks;"
    ],
    [
      "pcsx2-libretro/Main.cpp",
      "RETRO_API void retro_init(void)\n{",
      "RETRO_API void retro_init(void)\n{\n\tambient_input_bitmasks = environ_cb && environ_cb(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS, nullptr);"
    ],
    [
      "pcsx2-libretro/Main.cpp",
      "\t\t\tfor (const auto& m : bmap)\n\t\t\t\tpad->Set(m.ds2, input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, m.retro) ? 1.0f : 0.0f);",
      "\t\t\tconst u16 mask = ambient_input_bitmasks ? static_cast<u16>(input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK)) : 0;\n\t\t\tfor (const auto& m : bmap)\n\t\t\t\tpad->Set(m.ds2, (ambient_input_bitmasks ? ((mask >> m.retro) & 1u) :\n\t\t\t\t\t(input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, m.retro) != 0)) ? 1.0f : 0.0f);"
    ],
    [
      "pcsx2/GS/Renderers/Vulkan/GSTextureVK.cpp",
      "\tconst u32 size = upload_pitch * height;\n\tconst VkBufferCreateInfo bci",
      "\t// Compressed formats have one storage row per block, not per pixel.\n\tconst u32 size = CalcUploadSize(height, upload_pitch);\n\tconst VkBufferCreateInfo bci"
    ],
    [
      "pcsx2/GS/Renderers/Vulkan/GSTextureVK.cpp",
      "\tStringUtil::StrideMemCpy(dst, upload_pitch, src, pitch, std::min(upload_pitch, pitch), count);",
      "\tif (upload_pitch == pitch)\n\t\tstd::memcpy(dst, src, static_cast<size_t>(pitch) * count);\n\telse\n\t\tStringUtil::StrideMemCpy(dst, upload_pitch, src, pitch, std::min(upload_pitch, pitch), count);"
    ],
    [
      "pcsx2/GS/Renderers/Vulkan/GSTextureVK.cpp",
      "bool GSTextureVK::DoUpdate(const GSVector4i& r, const void* data, int pitch, int layer)\n{\n\tif (layer >= m_mipmap_levels)",
      "bool GSTextureVK::DoUpdate(const GSVector4i& r, const void* data, int pitch, int layer)\n{\n\tif (!data || pitch <= 0 || layer < 0 || layer >= 32 ||\n\t    r.width() <= 0 || r.height() <= 0 || layer >= m_mipmap_levels)"
    ],
    [
      "pcsx2/GS/Renderers/Vulkan/GSTextureVK.cpp",
      "\tconst u32 required_size = CalcUploadSize(height, upload_pitch);\n\n\t// If the texture is larger",
      "\tconst GSTexture::BlockInfo upload_block = GetBlockInfo(m_format);\n\tconst u64 rows = (static_cast<u64>(height) + upload_block.height - 1) / upload_block.height;\n\tif (upload_pitch < static_cast<u32>(pitch) || !upload_pitch ||\n\t    rows * upload_pitch > 0xffffffffu)\n\t\treturn false;\n\tconst u32 required_size = CalcUploadSize(height, upload_pitch);\n\n\t// If the texture is larger"
    ]
  ],
  "cemu": [
    [
      "src/libretro/CemuLibretro.cpp",
      "static retro_input_state_t input_state_cb = nullptr;",
      "static retro_input_state_t input_state_cb = nullptr;\nstatic bool ambient_input_bitmasks = false;"
    ],
    [
      "src/libretro/CemuLibretro.cpp",
      "RETRO_API void retro_init()\n{\n\tif (s_initialized)",
      "RETRO_API void retro_init()\n{\n\tambient_input_bitmasks = environ_cb && environ_cb(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS, nullptr);\n\tif (s_initialized)"
    ],
    [
      "src/libretro/CemuLibretro.cpp",
      "\t\tfor (uint32_t id = 0; id < 16; ++id)\n\t\t\tpad.buttons[id] = input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, id);",
      "\t\tif (ambient_input_bitmasks)\n\t\t{\n\t\t\tconst uint16_t mask = static_cast<uint16_t>(input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK));\n\t\t\tfor (uint32_t id = 0; id < 16; ++id)\n\t\t\t\tpad.buttons[id] = (mask >> id) & 1u;\n\t\t}\n\t\telse\n\t\t\tfor (uint32_t id = 0; id < 16; ++id)\n\t\t\t\tpad.buttons[id] = input_state_cb(port, RETRO_DEVICE_JOYPAD, 0, id);"
    ],
    [
      "src/Cafe/HW/Latte/Renderer/Vulkan/VulkanPipelineStableCache.cpp",
      "#include <openssl/sha.h>",
      "#include <openssl/sha.h>\n#ifdef __ANDROID__\n#include <sched.h>\n#endif"
    ],
    [
      "src/Cafe/HW/Latte/Renderer/Vulkan/VulkanPipelineStableCache.cpp",
      "\tuint32 cpuCoreCount = GetPhysicalCoreCount();\n\tm_numCompilationThreads = std::clamp(cpuCoreCount, 1u, 8u);",
      "\tuint32 cpuCoreCount = std::max(1u, GetPhysicalCoreCount());\n#ifdef __ANDROID__\n\tcpu_set_t available;\n\tCPU_ZERO(&available);\n\tif (sched_getaffinity(0, sizeof(available), &available) == 0) {\n\t\tint count = CPU_COUNT(&available);\n\t\tif (count > 0) cpuCoreCount = std::min(cpuCoreCount, static_cast<uint32>(count));\n\t}\n\t// Preserve emulation and presentation headroom on Android TV.\n\tcpuCoreCount = cpuCoreCount > 2 ? cpuCoreCount - 2 : 1;\n#endif\n\tm_numCompilationThreads = std::clamp(cpuCoreCount, 1u, 8u);"
    ],
    [
      "src/Cafe/HW/Latte/Renderer/Vulkan/VulkanPipelineStableCache.cpp",
      "\twhile (g_vkCacheState.pipelineLoadIndex <= g_vkCacheState.pipelineMaxFileIndex)\n\t{",
      "\t// Refill a bounded batch instead of scheduling only one pipeline per UI tick.\n\tconst uint32 workers = m_numCompilationThreads.load();\n\tif (!workers) return false;\n\tconst uint32 batch = std::clamp(workers * 2u, 2u, 16u);\n\tconst uint32 outstandingLimit = std::clamp(workers * 4u, 4u, 32u);\n\tuint32 queued = 0, scanned = 0;\n\twhile (g_vkCacheState.pipelineLoadIndex <= g_vkCacheState.pipelineMaxFileIndex)\n\t{\n\t\tif (queued >= batch || scanned++ >= 64) return true;"
    ],
    [
      "src/Cafe/HW/Latte/Renderer/Vulkan/VulkanPipelineStableCache.cpp",
      "\t\t\tg_vkCacheState.pipelineLoadIndex++;\n\t\t\treturn true;\n\t\t}\n\t\tg_vkCacheState.pipelineLoadIndex++;",
      "\t\t\t++queued;\n\t\t}\n\t\tg_vkCacheState.pipelineLoadIndex++;"
    ],
    [
      "src/Cafe/HW/Latte/Renderer/Vulkan/VulkanPipelineStableCache.cpp",
      "\t\tif (m_compilationQueue.size() >= 50)\n\t\t{\n\t\t\tstd::this_thread::sleep_for(std::chrono::milliseconds(10));\n\t\t\treturn true; // queue up to 50 entries at a time\n\t\t}",
      "\t\t// Bound queued PLUS actively compiling pipelines. Loading ticks may\n\t\t// run faster than worker completion; avoid unbounded staging memory.\n\t\tconst uint32 issued = g_vkCacheState.pipelinesQueued.load();\n\t\tconst uint32 finished = g_vkCacheState.pipelinesLoaded.load();\n\t\tif (issued >= finished && issued - finished >= outstandingLimit)\n\t\t{\n\t\t\tif (!queued) std::this_thread::sleep_for(std::chrono::milliseconds(1));\n\t\t\treturn true;\n\t\t}"
    ]
  ],
  "noods": [
    [
      "src/libretro/libretro.cpp",
      "#include <cstring>",
      "#include <cstring>\n#if defined(__ARM_NEON) || defined(__aarch64__)\n#include <arm_neon.h>\n#endif"
    ],
    [
      "src/libretro/libretro.cpp",
      "static retro_input_state_t inputStateCallback;",
      "static retro_input_state_t inputStateCallback;\nstatic bool ambientInputBitmasks;\nstatic uint16_t ambientJoypadMask;"
    ],
    [
      "src/libretro/libretro.cpp",
      "  return inputStateCallback(0, RETRO_DEVICE_JOYPAD, 0, id);",
      "  return ambientInputBitmasks ? ((ambientJoypadMask >> id) & 1u) != 0 :\n      inputStateCallback(0, RETRO_DEVICE_JOYPAD, 0, id) != 0;"
    ],
    [
      "src/libretro/libretro.cpp",
      "void retro_init(void)\n{",
      "void retro_init(void)\n{\n  ambientInputBitmasks = envCallback(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS, nullptr);"
    ],
    [
      "src/libretro/libretro.cpp",
      "  inputPollCallback();",
      "  inputPollCallback();\n  if (ambientInputBitmasks)\n    ambientJoypadMask = static_cast<uint16_t>(inputStateCallback(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK));"
    ],
    [
      "src/libretro/libretro.cpp",
      "      for (int x = 0; x < sw; ++x)\n      {\n        for (int cx = 0; cx < scaleX; ++cx)\n          *newRow++ = srcRow[x];\n      }",
      "      if (scaleX == 1)\n        memcpy(dstRow, srcRow, sw * sizeof(uint32_t));\n      else if (scaleX == 2) {\n        int x = 0;\n#if defined(__ARM_NEON) || defined(__aarch64__)\n        // Interleave identical lanes to expand four input pixels to eight\n        // output pixels, without unaligned scalar stores or a temporary row.\n        for (; x + 4 <= sw; x += 4) {\n          const uint32x4_t pixels = vld1q_u32(srcRow + x);\n          const uint32x4x2_t doubled = vzipq_u32(pixels, pixels);\n          vst1q_u32(newRow, doubled.val[0]);\n          vst1q_u32(newRow + 4, doubled.val[1]);\n          newRow += 8;\n        }\n#endif\n        for (; x < sw; ++x) {\n          const uint32_t pixel = srcRow[x];\n          *newRow++ = pixel;\n          *newRow++ = pixel;\n        }\n      } else\n        for (int x = 0; x < sw; ++x) {\n          const uint32_t pixel = srcRow[x];\n          for (int cx = 0; cx < scaleX; ++cx)\n            *newRow++ = pixel;\n        }"
    ],
    [
      "src/memfile.h",
      "#include <vector>",
      "#include <vector>\n#include <cstring>\n#include <cstddef>"
    ],
    [
      "src/memfile.h",
      "        MemFile() : stream(), file(nullptr) {}",
      "        MemFile() : stream(), file(nullptr) {}\n        // Libretro's saveState methods write sequentially. Bypass the growing\n        // stringstream and write directly into the caller's bounded buffer.\n        MemFile(void* destination, size_t capacity) : stream(), file(nullptr),\n            directMode(true), directData(static_cast<unsigned char*>(destination)),\n            directCapacity(capacity), directFailed(!destination) {}\n        // Loading uses a read-only view over the existing frontend buffer.\n        MemFile(const void* source, size_t length) : stream(), file(nullptr),\n            directMode(true), directReadData(static_cast<const unsigned char*>(source)),\n            directCapacity(length), directFailed(!source) {}"
    ],
    [
      "src/memfile.h",
      "            stream.write(static_cast<const char*>(buffer), size * count);\n            return size;",
      "            if (directMode)\n            {\n                if (directFailed || directReadData) { directFailed = true; return 0; }\n                if (size != 0 && count > (directCapacity - directPos) / size)\n                {\n                    directFailed = true;\n                    return 0;\n                }\n                const size_t bytes = size * count;\n                if (bytes != 0)\n                {\n                    if (!buffer) { directFailed = true; return 0; }\n                    std::memcpy(directData + directPos, buffer, bytes);\n                    directPos += bytes;\n                }\n                return size;\n            }\n            stream.write(static_cast<const char*>(buffer), size * count);\n            return size;"
    ],
    [
      "src/memfile.h",
      "            stream.read(static_cast<char*>(buffer), size * count);",
      "            if (directMode)\n            {\n                if (directFailed || !directReadData ||\n                    (size != 0 && count > (directCapacity - directPos) / size))\n                {\n                    directFailed = true;\n                    return 0;\n                }\n                const size_t bytes = size * count;\n                if (bytes != 0)\n                {\n                    if (!buffer) { directFailed = true; return 0; }\n                    std::memcpy(buffer, directReadData + directPos, bytes);\n                    directPos += bytes;\n                }\n                return size;\n            }\n            stream.read(static_cast<char*>(buffer), size * count);"
    ],
    [
      "src/memfile.h",
      "            std::ios_base::seekdir dir;",
      "            if (directMode)\n            {\n                if (directFailed || !directReadData) { directFailed = true; return -1; }\n                size_t base;\n                switch (origin)\n                {\n                    case SEEK_SET: base = 0; break;\n                    case SEEK_CUR: base = directPos; break;\n                    case SEEK_END: base = directCapacity; break;\n                    default: directFailed = true; return -1;\n                }\n                if (offset < 0)\n                {\n                    const size_t distance = static_cast<size_t>(-(offset + 1)) + 1;\n                    if (distance > base) { directFailed = true; return -1; }\n                    directPos = base - distance;\n                }\n                else\n                {\n                    const size_t distance = static_cast<size_t>(offset);\n                    if (distance > directCapacity - base) { directFailed = true; return -1; }\n                    directPos = base + distance;\n                }\n                return 0;\n            }\n            std::ios_base::seekdir dir;"
    ],
    [
      "src/memfile.h",
      "            return static_cast<long>(stream.tellg());",
      "            if (directMode) return static_cast<long>(directPos);\n            return static_cast<long>(stream.tellg());"
    ],
    [
      "src/memfile.h",
      "    private:\n        std::stringstream stream;\n        FILE* file;",
      "        bool finishDirect()\n        {\n            if (!directMode || !directData || directFailed) return false;\n            // Preserve the serialized prefix and make unused fixed-size bytes deterministic.\n            if (directPos < directCapacity)\n                std::memset(directData + directPos, 0, directCapacity - directPos);\n            return true;\n        }\n\n        bool finishDirectRead() const\n        {\n            return directMode && directReadData && !directFailed;\n        }\n\n    private:\n        std::stringstream stream;\n        FILE* file;\n        bool directMode = false;\n        unsigned char* directData = nullptr;\n        const unsigned char* directReadData = nullptr;\n        size_t directCapacity = 0;\n        size_t directPos = 0;\n        bool directFailed = false;"
    ],
    [
      "src/libretro/savestate.cpp",
      "  if (size == 0) return false;",
      "  if (!data || size < 8) return false;"
    ],
    [
      "src/libretro/savestate.cpp",
      "bool SaveState::save(void* data, size_t& size)\n{\n  // Open the state file and write the header\n  MemFile file;",
      "bool SaveState::save(void* data, size_t& size)\n{\n  if (!data || size < 8) return false;\n  // Serialize the same version-3 byte stream directly into frontend memory.\n  MemFile file(data, size);"
    ],
    [
      "src/libretro/savestate.cpp",
      "  // Write save data to buffer\n  file.read(data, size, 1);\n\n  return true;",
      "  return file.finishDirect();"
    ],
    [
      "src/libretro/libretro.cpp",
      "  // HACK: Usually around 6MB but can vary frame to frame!\n  return 1024 * 1024 * 8;",
      "  // DS keeps its existing 8 MiB state size. DSi has 16 MiB of main RAM\n  // alone, so the former 8 MiB bound silently truncated every DSi state.\n  return 1024 * 1024 * (core && core->dsiMode ? 32 : 8);"
    ],
    [
      "src/libretro/savestate.cpp",
      "  // Open the state file and read past the header\n  MemFile file;\n\n  file.write(data, size, 1);\n  file.seek(8, SEEK_SET);",
      "  if (!data || size < 8) return false;\n  // Read directly from the frontend buffer instead of copying the entire state.\n  MemFile file(data, size);\n  if (file.seek(8, SEEK_SET) != 0) return false;"
    ],
    [
      "src/libretro/savestate.cpp",
      "  core->loadState(file);\n\n  return true;",
      "  core->loadState(file);\n\n  return file.finishDirectRead();"
    ],
    [
      "src/spu.h",
      "    uint32_t *getSamples(int count);",
      "    uint32_t *getSamples(int count);\n    void getSamples(int count, uint32_t *out);"
    ],
    [
      "src/spu.cpp",
      "uint32_t *Spu::getSamples(int count) {\n    // Initialize the buffers",
      "uint32_t *Spu::getSamples(int count) {\n    uint32_t *out = new uint32_t[count];\n    getSamples(count, out);\n    return out;\n}\n\nvoid Spu::getSamples(int count, uint32_t *out) {\n    // Initialize the buffers"
    ],
    [
      "src/spu.cpp",
      "    uint32_t *out = new uint32_t[count];\n\n    if (wait) {",
      "    if (wait) {"
    ],
    [
      "src/spu.cpp",
      "    return out;\n}\n\nvoid Spu::runGbaSample()",
      "}\n\nvoid Spu::runGbaSample()"
    ],
    [
      "src/libretro/libretro.cpp",
      "  uint32_t *original = core->spu.getSamples(547);",
      "  // Reuse caller-owned storage; do not allocate/free an audio block per frame.\n  static uint32_t original[547];\n  core->spu.getSamples(547, original);"
    ],
    [
      "src/libretro/libretro.cpp",
      "  delete[] original;\n\n  uint32_t size",
      "  uint32_t size"
    ]
  ],
  "panda3ds": [
    [
      "src/libretro_core.cpp",
      "static retro_input_state_t inputStateCallback;",
      "static retro_input_state_t inputStateCallback;\nstatic bool ambientInputBitmasks;\nstatic uint16_t ambientJoypadMask;"
    ],
    [
      "src/libretro_core.cpp",
      "static bool getButtonState(uint id) { return inputStateCallback(0, RETRO_DEVICE_JOYPAD, 0, id); }",
      "static bool getButtonState(uint id) {\n\treturn ambientInputBitmasks ? ((ambientJoypadMask >> id) & 1u) != 0 :\n\t\tinputStateCallback(0, RETRO_DEVICE_JOYPAD, 0, id) != 0;\n}"
    ],
    [
      "src/libretro_core.cpp",
      "void retro_init() {",
      "void retro_init() {\n\tambientInputBitmasks = envCallback(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS, nullptr);"
    ],
    [
      "src/libretro_core.cpp",
      "\tinputPollCallback();",
      "\tinputPollCallback();\n\tif (ambientInputBitmasks)\n\t\tambientJoypadMask = static_cast<uint16_t>(inputStateCallback(0, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK));"
    ],
    [
      "include/PICA/dynapica/shader_rec.hpp",
      "#pragma once\n#include \"PICA/shader.hpp\"\n\n#if defined(PANDA3DS_DYNAPICA_SUPPORTED) && (defined(PANDA3DS_X64_HOST) || defined(PANDA3DS_ARM64_HOST))\n#define PANDA3DS_SHADER_JIT_SUPPORTED\n#include <memory>\n#include <unordered_map>\n\n#ifdef PANDA3DS_X64_HOST\n#include \"shader_rec_emitter_x64.hpp\"\n#elif defined(PANDA3DS_ARM64_HOST)\n#include \"shader_rec_emitter_arm64.hpp\"\n#endif\n#endif\n\nclass ShaderJIT {\n#ifdef PANDA3DS_SHADER_JIT_SUPPORTED\n\tusing Hash = PICAShader::Hash;\n\tusing ShaderCache = std::unordered_map<Hash, std::unique_ptr<ShaderEmitter>>;\n\tShaderEmitter::PrologueCallback prologueCallback;\n\tShaderEmitter::InstructionCallback entrypointCallback;\n\n\tShaderCache cache;\n#endif\n\tbool accurateMul = false;\n\n  public:\n\tvoid setAccurateMul(bool value) { accurateMul = value; }\n\n#ifdef PANDA3DS_SHADER_JIT_SUPPORTED\n\t// Call this before starting to process a batch of vertices\n\t// This will read the PICA config (uploaded shader and shader operand descriptors) and search if we've already compiled this shader\n\t// If yes, it sets it as the active shader. if not, then it compiles it, adds it to the cache, and sets it as active,\n\t// The caller must make sure the entrypoint has been properly set beforehand\n\tvoid prepare(PICAShader& shaderUnit);\n\tvoid reset();\n\tvoid run(PICAShader& shaderUnit) { prologueCallback(shaderUnit, entrypointCallback); }\n\n\tstatic constexpr bool isAvailable() { return true; }\n#else\n\tvoid prepare(PICAShader& shaderUnit) {\n\t\tHelpers::panic(\"Shader JIT: Tried to run ShaderJIT::Prepare on platform that does not support shader jit\");\n\t}\n\n\tvoid run(PICAShader& shaderUnit) {\n\t\tHelpers::panic(\"Shader JIT: Tried to run ShaderJIT::Run on platform that does not support shader jit\");\n\t}\n\n\t// Define dummy callback. This should never be called if the shader JIT is not supported\n\tusing Callback = void (*)(PICAShader& shaderUnit);\n\tCallback activeShaderCallback = nullptr;\n\n\tvoid reset() {}\n\tstatic constexpr bool isAvailable() { return false; }\n#endif\n};",
      "#pragma once\n#include \"PICA/shader.hpp\"\n\n#if defined(PANDA3DS_DYNAPICA_SUPPORTED) && (defined(PANDA3DS_X64_HOST) || defined(PANDA3DS_ARM64_HOST))\n#define PANDA3DS_SHADER_JIT_SUPPORTED\n#include <memory>\n#include <unordered_map>\n#include <cstdint>\n#if defined(__ANDROID__)\n#include <unistd.h>\n#endif\n\n#ifdef PANDA3DS_X64_HOST\n#include \"shader_rec_emitter_x64.hpp\"\n#elif defined(PANDA3DS_ARM64_HOST)\n#include \"shader_rec_emitter_arm64.hpp\"\n#endif\n#endif\n\nclass ShaderJIT {\n#ifdef PANDA3DS_SHADER_JIT_SUPPORTED\n\tusing Hash = PICAShader::Hash;\n\tstruct CacheEntry {\n\t\tstd::array<u32, PICAShader::maxInstructionCount> code;\n\t\tstd::array<u32, 128> descriptors;\n\t\tbool accurate;\n\t\tstd::unique_ptr<ShaderEmitter> emitter;\n\t\tuint64_t used;\n\t};\n\tusing ShaderCache = std::unordered_multimap<Hash, CacheEntry>;\n\t// Each ARM64 emitter reserves about 388 KiB of executable address space.\n\t// Bound the cache while retaining frequently used shaders across draws.\n\tstatic size_t CacheLimit() {\n#if defined(__ANDROID__)\n\t\t// Cache addresses are reserved per emitter, even for short shaders.\n\t\t// Choose a conservative cap once per core on low-memory Android TV.\n\t\tstatic const size_t limit = [] {\n\t\t\tconst long pages = sysconf(_SC_PHYS_PAGES), page = sysconf(_SC_PAGESIZE);\n\t\t\tif (pages <= 0 || page <= 0) return size_t{24};\n\t\t\tconst uint64_t mib = static_cast<uint64_t>(pages) * static_cast<uint64_t>(page) / (1024*1024);\n\t\t\treturn mib < 3072 ? size_t{24} : mib < 6144 ? size_t{40} : size_t{64};\n\t\t}();\n\t\treturn limit;\n#else\n\t\treturn 64;\n#endif\n\t}\n\tCacheEntry* lastEntry = nullptr;\n\tHash lastHash{};\n\tu32 lastEntrypoint = 0;\n\tuint64_t useCounter = 0;\n\tShaderEmitter::PrologueCallback prologueCallback;\n\tShaderEmitter::InstructionCallback entrypointCallback;\n\n\tShaderCache cache;\n#endif\n\tbool accurateMul = false;\n\n  public:\n\tvoid setAccurateMul(bool value) { accurateMul = value; }\n\n#ifdef PANDA3DS_SHADER_JIT_SUPPORTED\n\t// Call this before starting to process a batch of vertices\n\t// This will read the PICA config (uploaded shader and shader operand descriptors) and search if we've already compiled this shader\n\t// If yes, it sets it as the active shader. if not, then it compiles it, adds it to the cache, and sets it as active,\n\t// The caller must make sure the entrypoint has been properly set beforehand\n\tvoid prepare(PICAShader& shaderUnit);\n\tvoid reset();\n\tvoid run(PICAShader& shaderUnit) { prologueCallback(shaderUnit, entrypointCallback); }\n\n\tstatic constexpr bool isAvailable() { return true; }\n#else\n\tvoid prepare(PICAShader& shaderUnit) {\n\t\tHelpers::panic(\"Shader JIT: Tried to run ShaderJIT::Prepare on platform that does not support shader jit\");\n\t}\n\n\tvoid run(PICAShader& shaderUnit) {\n\t\tHelpers::panic(\"Shader JIT: Tried to run ShaderJIT::Run on platform that does not support shader jit\");\n\t}\n\n\t// Define dummy callback. This should never be called if the shader JIT is not supported\n\tusing Callback = void (*)(PICAShader& shaderUnit);\n\tCallback activeShaderCallback = nullptr;\n\n\tvoid reset() {}\n\tstatic constexpr bool isAvailable() { return false; }\n#endif\n};"
    ],
    [
      "src/core/PICA/dynapica/shader_rec.cpp",
      "#include \"PICA/dynapica/shader_rec.hpp\"\n#include <bit>\n\n#ifdef PANDA3DS_SHADER_JIT_SUPPORTED\nvoid ShaderJIT::reset() {\n\tcache.clear();\n}\n\nvoid ShaderJIT::prepare(PICAShader& shaderUnit) {\n\tshaderUnit.pc = shaderUnit.entrypoint;\n\t// We combine the code and operand descriptor hashes into a single hash\n\t// This is so that if only one of them changes, we still properly recompile the shader\n\t// The combine does rotl(x, 1) ^ y for the merging instead of x ^ y because xor is commutative, hence creating possible collisions\n\t// re: https://github.com/wheremyfoodat/Panda3DS/pull/15#discussion_r1229925372\n\tHash hash = std::rotl(shaderUnit.getCodeHash(), 1) ^ shaderUnit.getOpdescHash();\n\tauto it = cache.find(hash);\n\n\tif (it == cache.end()) { // Block has not been compiled yet\n\t\tauto emitter = std::make_unique<ShaderEmitter>(accurateMul);\n\t\temitter->compile(shaderUnit);\n\t\t// Get pointer to callbacks\n\t\tentrypointCallback = emitter->getInstructionCallback(shaderUnit.entrypoint);\n\t\tprologueCallback = emitter->getPrologueCallback();\n\n\t\tcache.emplace_hint(it, hash, std::move(emitter));\n\t} else { // Block has been compiled and found, use it\n\t\tauto emitter = it->second.get();\n\t\tentrypointCallback = emitter->getInstructionCallback(shaderUnit.entrypoint);\n\t\tprologueCallback = emitter->getPrologueCallback();\n\t}\n}\n#endif // PANDA3DS_SHADER_JIT_SUPPORTED",
      "#include \"PICA/dynapica/shader_rec.hpp\"\n#include <bit>\n\n#ifdef PANDA3DS_SHADER_JIT_SUPPORTED\nvoid ShaderJIT::reset() {\n\tlastEntry = nullptr;\n\tuseCounter = 0;\n\tcache.clear();\n}\n\nvoid ShaderJIT::prepare(PICAShader& shaderUnit) {\n\tshaderUnit.pc = shaderUnit.entrypoint;\n\t// We combine the code and operand descriptor hashes into a single hash\n\t// This is so that if only one of them changes, we still properly recompile the shader\n\t// The combine does rotl(x, 1) ^ y for the merging instead of x ^ y because xor is commutative, hence creating possible collisions\n\t// re: https://github.com/wheremyfoodat/Panda3DS/pull/15#discussion_r1229925372\n\tHash hash = std::rotl(shaderUnit.getCodeHash(), 1) ^ shaderUnit.getOpdescHash();\n\t// The combined hash is an index, not proof of shader identity. In\n\t// particular, the accuracy mode must never reuse a fast-multiply binary.\n\tauto matches = [&](const CacheEntry& entry) {\n\t\treturn entry.accurate == accurateMul &&\n\t\t       entry.code == shaderUnit.loadedShader &&\n\t\t       entry.descriptors == shaderUnit.operandDescriptors;\n\t};\n\tCacheEntry* selected = nullptr;\n\tif (lastEntry && lastHash == hash && matches(*lastEntry)) {\n\t\tselected = lastEntry;\n\t} else {\n\t\tauto range = cache.equal_range(hash);\n\t\tfor (auto it = range.first; it != range.second; ++it) {\n\t\t\tif (matches(it->second)) {\n\t\t\t\tselected = &it->second;\n\t\t\t\tbreak;\n\t\t\t}\n\t\t}\n\t}\n\tif (!selected) {\n\t\t// Compile first, so an allocation failure does not invalidate the\n\t\t// current entry. Evict only at draw-batch preparation boundaries.\n\t\tauto emitter = std::make_unique<ShaderEmitter>(accurateMul);\n\t\temitter->compile(shaderUnit);\n\t\tif (cache.size() >= CacheLimit()) {\n\t\t\tauto victim = cache.begin();\n\t\t\tfor (auto it = cache.begin(); it != cache.end(); ++it)\n\t\t\t\tif (it->second.used < victim->second.used) victim = it;\n\t\t\tif (lastEntry == &victim->second) lastEntry = nullptr;\n\t\t\tcache.erase(victim);\n\t\t}\n\t\tauto it = cache.emplace(hash, CacheEntry{shaderUnit.loadedShader,\n\t\t\tshaderUnit.operandDescriptors, accurateMul, std::move(emitter), 0});\n\t\tselected = &it->second;\n\t}\n\tselected->used = ++useCounter;\n\t// Exact identity has already been checked above. A repeated draw at\n\t// the same entrypoint can retain both native callbacks.\n\tif (lastEntry == selected && lastEntrypoint == shaderUnit.entrypoint)\n\t\treturn;\n\tentrypointCallback = selected->emitter->getInstructionCallback(shaderUnit.entrypoint);\n\tif (lastEntry != selected)\n\t\tprologueCallback = selected->emitter->getPrologueCallback();\n\tlastHash = hash;\n\tlastEntry = selected;\n\tlastEntrypoint = shaderUnit.entrypoint;\n}\n#endif // PANDA3DS_SHADER_JIT_SUPPORTED"
    ]
  ],
  "vice_x128": [
    [
      "libretro/libretro-mapper.c",
      "      /* Key down */\n      if (input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && !kbt[i] && mapper_keys[mk])",
      "      /* Sample each mapped hotkey once; unmapped keys need no callback. */\n      const int key_down = mapper_keys[mk] && input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]);\n      /* Key down */\n      if (key_down && !kbt[i])"
    ],
    [
      "libretro/libretro-mapper.c",
      "      else if (!input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && kbt[i] && mapper_keys[mk])",
      "      else if (!key_down && kbt[i] && mapper_keys[mk])"
    ],
    [
      "libretro/libretro-core.c",
      "static void ensure_output_audio_buffer_capacity(int32_t capacity)\r\n{\r\n   if (capacity <= output_audio_buffer.capacity) {\r\n      return;\r\n   }\r\n\r\n   output_audio_buffer.data = realloc(output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\r\n   output_audio_buffer.capacity = capacity;\r\n   log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\r\n}",
      "static bool ensure_output_audio_buffer_capacity(int32_t additional)\r\n{\r\n   if (additional < 0 || output_audio_buffer.size > INT32_MAX - additional)\r\n      return false;\r\n   int32_t required = output_audio_buffer.size + additional;\r\n   if (required <= output_audio_buffer.capacity)\r\n      return true;\r\n   int32_t growth = output_audio_buffer.capacity / 2;\r\n   int32_t capacity = required;\r\n   if (output_audio_buffer.capacity <= INT32_MAX - growth &&\r\n       output_audio_buffer.capacity + growth > capacity)\r\n      capacity = output_audio_buffer.capacity + growth;\r\n   if ((size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\r\n      return false;\r\n   int16_t *data = realloc(output_audio_buffer.data, (size_t)capacity * sizeof(*data));\r\n   if (!data)\r\n      return false;\r\n   output_audio_buffer.data = data;\r\n   output_audio_buffer.capacity = capacity;\r\n   return true;\r\n}"
    ],
    [
      "libretro/libretro-core.c",
      "   audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;",
      "   if (output_audio_buffer.size > 0)\r\n      audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;"
    ],
    [
      "libretro/libretro-core.c",
      "   if (output_audio_buffer.capacity - output_audio_buffer.size < samples)\r\n      ensure_output_audio_buffer_capacity((output_audio_buffer.capacity + samples) * 1.5);\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, samples * sizeof(*output_audio_buffer.data));",
      "   if (!data || !ensure_output_audio_buffer_capacity(samples))\r\n      return;\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, (size_t)samples * sizeof(*output_audio_buffer.data));"
    ],
    [
      "libretro/libretro-core.c",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n#ifdef RETRO_AUDIO_BATCH\r\n   if (!data || samples > INT32_MAX / 2 || !ensure_output_audio_buffer_capacity(samples * 2))\r\n      return;\r\n   int16_t *dest = output_audio_buffer.data + output_audio_buffer.size;\r\n   for (int32_t x = 0; x < samples; ++x) {\r\n      dest[2 * x] = data[x];\r\n      dest[2 * x + 1] = data[x];\r\n   }\r\n   output_audio_buffer.size += samples * 2;\r\n#else\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*w_return) ||\r\n            snapshot_read(f, w_return, (size_t)num * sizeof(*w_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*dw_return) ||\r\n            snapshot_read(f, dw_return, (size_t)num * sizeof(*dw_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ]
  ],
  "vice_x64": [
    [
      "libretro/libretro-mapper.c",
      "      /* Key down */\n      if (input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && !kbt[i] && mapper_keys[mk])",
      "      /* Sample each mapped hotkey once; unmapped keys need no callback. */\n      const int key_down = mapper_keys[mk] && input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]);\n      /* Key down */\n      if (key_down && !kbt[i])"
    ],
    [
      "libretro/libretro-mapper.c",
      "      else if (!input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && kbt[i] && mapper_keys[mk])",
      "      else if (!key_down && kbt[i] && mapper_keys[mk])"
    ],
    [
      "libretro/libretro-core.c",
      "static void ensure_output_audio_buffer_capacity(int32_t capacity)\r\n{\r\n   if (capacity <= output_audio_buffer.capacity) {\r\n      return;\r\n   }\r\n\r\n   output_audio_buffer.data = realloc(output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\r\n   output_audio_buffer.capacity = capacity;\r\n   log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\r\n}",
      "static bool ensure_output_audio_buffer_capacity(int32_t additional)\r\n{\r\n   if (additional < 0 || output_audio_buffer.size > INT32_MAX - additional)\r\n      return false;\r\n   int32_t required = output_audio_buffer.size + additional;\r\n   if (required <= output_audio_buffer.capacity)\r\n      return true;\r\n   int32_t growth = output_audio_buffer.capacity / 2;\r\n   int32_t capacity = required;\r\n   if (output_audio_buffer.capacity <= INT32_MAX - growth &&\r\n       output_audio_buffer.capacity + growth > capacity)\r\n      capacity = output_audio_buffer.capacity + growth;\r\n   if ((size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\r\n      return false;\r\n   int16_t *data = realloc(output_audio_buffer.data, (size_t)capacity * sizeof(*data));\r\n   if (!data)\r\n      return false;\r\n   output_audio_buffer.data = data;\r\n   output_audio_buffer.capacity = capacity;\r\n   return true;\r\n}"
    ],
    [
      "libretro/libretro-core.c",
      "   audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;",
      "   if (output_audio_buffer.size > 0)\r\n      audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;"
    ],
    [
      "libretro/libretro-core.c",
      "   if (output_audio_buffer.capacity - output_audio_buffer.size < samples)\r\n      ensure_output_audio_buffer_capacity((output_audio_buffer.capacity + samples) * 1.5);\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, samples * sizeof(*output_audio_buffer.data));",
      "   if (!data || !ensure_output_audio_buffer_capacity(samples))\r\n      return;\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, (size_t)samples * sizeof(*output_audio_buffer.data));"
    ],
    [
      "libretro/libretro-core.c",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n#ifdef RETRO_AUDIO_BATCH\r\n   if (!data || samples > INT32_MAX / 2 || !ensure_output_audio_buffer_capacity(samples * 2))\r\n      return;\r\n   int16_t *dest = output_audio_buffer.data + output_audio_buffer.size;\r\n   for (int32_t x = 0; x < samples; ++x) {\r\n      dest[2 * x] = data[x];\r\n      dest[2 * x + 1] = data[x];\r\n   }\r\n   output_audio_buffer.size += samples * 2;\r\n#else\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*w_return) ||\r\n            snapshot_read(f, w_return, (size_t)num * sizeof(*w_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*dw_return) ||\r\n            snapshot_read(f, dw_return, (size_t)num * sizeof(*dw_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ]
  ],
  "vice_x64sc": [
    [
      "libretro/libretro-mapper.c",
      "      /* Key down */\n      if (input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && !kbt[i] && mapper_keys[mk])",
      "      /* Sample each mapped hotkey once; unmapped keys need no callback. */\n      const int key_down = mapper_keys[mk] && input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]);\n      /* Key down */\n      if (key_down && !kbt[i])"
    ],
    [
      "libretro/libretro-mapper.c",
      "      else if (!input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && kbt[i] && mapper_keys[mk])",
      "      else if (!key_down && kbt[i] && mapper_keys[mk])"
    ],
    [
      "libretro/libretro-core.c",
      "static void ensure_output_audio_buffer_capacity(int32_t capacity)\r\n{\r\n   if (capacity <= output_audio_buffer.capacity) {\r\n      return;\r\n   }\r\n\r\n   output_audio_buffer.data = realloc(output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\r\n   output_audio_buffer.capacity = capacity;\r\n   log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\r\n}",
      "static bool ensure_output_audio_buffer_capacity(int32_t additional)\r\n{\r\n   if (additional < 0 || output_audio_buffer.size > INT32_MAX - additional)\r\n      return false;\r\n   int32_t required = output_audio_buffer.size + additional;\r\n   if (required <= output_audio_buffer.capacity)\r\n      return true;\r\n   int32_t growth = output_audio_buffer.capacity / 2;\r\n   int32_t capacity = required;\r\n   if (output_audio_buffer.capacity <= INT32_MAX - growth &&\r\n       output_audio_buffer.capacity + growth > capacity)\r\n      capacity = output_audio_buffer.capacity + growth;\r\n   if ((size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\r\n      return false;\r\n   int16_t *data = realloc(output_audio_buffer.data, (size_t)capacity * sizeof(*data));\r\n   if (!data)\r\n      return false;\r\n   output_audio_buffer.data = data;\r\n   output_audio_buffer.capacity = capacity;\r\n   return true;\r\n}"
    ],
    [
      "libretro/libretro-core.c",
      "   audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;",
      "   if (output_audio_buffer.size > 0)\r\n      audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;"
    ],
    [
      "libretro/libretro-core.c",
      "   if (output_audio_buffer.capacity - output_audio_buffer.size < samples)\r\n      ensure_output_audio_buffer_capacity((output_audio_buffer.capacity + samples) * 1.5);\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, samples * sizeof(*output_audio_buffer.data));",
      "   if (!data || !ensure_output_audio_buffer_capacity(samples))\r\n      return;\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, (size_t)samples * sizeof(*output_audio_buffer.data));"
    ],
    [
      "libretro/libretro-core.c",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n#ifdef RETRO_AUDIO_BATCH\r\n   if (!data || samples > INT32_MAX / 2 || !ensure_output_audio_buffer_capacity(samples * 2))\r\n      return;\r\n   int16_t *dest = output_audio_buffer.data + output_audio_buffer.size;\r\n   for (int32_t x = 0; x < samples; ++x) {\r\n      dest[2 * x] = data[x];\r\n      dest[2 * x + 1] = data[x];\r\n   }\r\n   output_audio_buffer.size += samples * 2;\r\n#else\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*w_return) ||\r\n            snapshot_read(f, w_return, (size_t)num * sizeof(*w_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*dw_return) ||\r\n            snapshot_read(f, dw_return, (size_t)num * sizeof(*dw_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ]
  ],
  "vice_xcbm2": [
    [
      "libretro/libretro-mapper.c",
      "      /* Key down */\n      if (input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && !kbt[i] && mapper_keys[mk])",
      "      /* Sample each mapped hotkey once; unmapped keys need no callback. */\n      const int key_down = mapper_keys[mk] && input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]);\n      /* Key down */\n      if (key_down && !kbt[i])"
    ],
    [
      "libretro/libretro-mapper.c",
      "      else if (!input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && kbt[i] && mapper_keys[mk])",
      "      else if (!key_down && kbt[i] && mapper_keys[mk])"
    ],
    [
      "libretro/libretro-core.c",
      "static void ensure_output_audio_buffer_capacity(int32_t capacity)\r\n{\r\n   if (capacity <= output_audio_buffer.capacity) {\r\n      return;\r\n   }\r\n\r\n   output_audio_buffer.data = realloc(output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\r\n   output_audio_buffer.capacity = capacity;\r\n   log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\r\n}",
      "static bool ensure_output_audio_buffer_capacity(int32_t additional)\r\n{\r\n   if (additional < 0 || output_audio_buffer.size > INT32_MAX - additional)\r\n      return false;\r\n   int32_t required = output_audio_buffer.size + additional;\r\n   if (required <= output_audio_buffer.capacity)\r\n      return true;\r\n   int32_t growth = output_audio_buffer.capacity / 2;\r\n   int32_t capacity = required;\r\n   if (output_audio_buffer.capacity <= INT32_MAX - growth &&\r\n       output_audio_buffer.capacity + growth > capacity)\r\n      capacity = output_audio_buffer.capacity + growth;\r\n   if ((size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\r\n      return false;\r\n   int16_t *data = realloc(output_audio_buffer.data, (size_t)capacity * sizeof(*data));\r\n   if (!data)\r\n      return false;\r\n   output_audio_buffer.data = data;\r\n   output_audio_buffer.capacity = capacity;\r\n   return true;\r\n}"
    ],
    [
      "libretro/libretro-core.c",
      "   audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;",
      "   if (output_audio_buffer.size > 0)\r\n      audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;"
    ],
    [
      "libretro/libretro-core.c",
      "   if (output_audio_buffer.capacity - output_audio_buffer.size < samples)\r\n      ensure_output_audio_buffer_capacity((output_audio_buffer.capacity + samples) * 1.5);\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, samples * sizeof(*output_audio_buffer.data));",
      "   if (!data || !ensure_output_audio_buffer_capacity(samples))\r\n      return;\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, (size_t)samples * sizeof(*output_audio_buffer.data));"
    ],
    [
      "libretro/libretro-core.c",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n#ifdef RETRO_AUDIO_BATCH\r\n   if (!data || samples > INT32_MAX / 2 || !ensure_output_audio_buffer_capacity(samples * 2))\r\n      return;\r\n   int16_t *dest = output_audio_buffer.data + output_audio_buffer.size;\r\n   for (int32_t x = 0; x < samples; ++x) {\r\n      dest[2 * x] = data[x];\r\n      dest[2 * x + 1] = data[x];\r\n   }\r\n   output_audio_buffer.size += samples * 2;\r\n#else\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*w_return) ||\r\n            snapshot_read(f, w_return, (size_t)num * sizeof(*w_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*dw_return) ||\r\n            snapshot_read(f, dw_return, (size_t)num * sizeof(*dw_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ]
  ],
  "vice_xcbm5x0": [
    [
      "libretro/libretro-mapper.c",
      "      /* Key down */\n      if (input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && !kbt[i] && mapper_keys[mk])",
      "      /* Sample each mapped hotkey once; unmapped keys need no callback. */\n      const int key_down = mapper_keys[mk] && input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]);\n      /* Key down */\n      if (key_down && !kbt[i])"
    ],
    [
      "libretro/libretro-mapper.c",
      "      else if (!input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && kbt[i] && mapper_keys[mk])",
      "      else if (!key_down && kbt[i] && mapper_keys[mk])"
    ],
    [
      "libretro/libretro-core.c",
      "static void ensure_output_audio_buffer_capacity(int32_t capacity)\r\n{\r\n   if (capacity <= output_audio_buffer.capacity) {\r\n      return;\r\n   }\r\n\r\n   output_audio_buffer.data = realloc(output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\r\n   output_audio_buffer.capacity = capacity;\r\n   log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\r\n}",
      "static bool ensure_output_audio_buffer_capacity(int32_t additional)\r\n{\r\n   if (additional < 0 || output_audio_buffer.size > INT32_MAX - additional)\r\n      return false;\r\n   int32_t required = output_audio_buffer.size + additional;\r\n   if (required <= output_audio_buffer.capacity)\r\n      return true;\r\n   int32_t growth = output_audio_buffer.capacity / 2;\r\n   int32_t capacity = required;\r\n   if (output_audio_buffer.capacity <= INT32_MAX - growth &&\r\n       output_audio_buffer.capacity + growth > capacity)\r\n      capacity = output_audio_buffer.capacity + growth;\r\n   if ((size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\r\n      return false;\r\n   int16_t *data = realloc(output_audio_buffer.data, (size_t)capacity * sizeof(*data));\r\n   if (!data)\r\n      return false;\r\n   output_audio_buffer.data = data;\r\n   output_audio_buffer.capacity = capacity;\r\n   return true;\r\n}"
    ],
    [
      "libretro/libretro-core.c",
      "   audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;",
      "   if (output_audio_buffer.size > 0)\r\n      audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;"
    ],
    [
      "libretro/libretro-core.c",
      "   if (output_audio_buffer.capacity - output_audio_buffer.size < samples)\r\n      ensure_output_audio_buffer_capacity((output_audio_buffer.capacity + samples) * 1.5);\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, samples * sizeof(*output_audio_buffer.data));",
      "   if (!data || !ensure_output_audio_buffer_capacity(samples))\r\n      return;\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, (size_t)samples * sizeof(*output_audio_buffer.data));"
    ],
    [
      "libretro/libretro-core.c",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n#ifdef RETRO_AUDIO_BATCH\r\n   if (!data || samples > INT32_MAX / 2 || !ensure_output_audio_buffer_capacity(samples * 2))\r\n      return;\r\n   int16_t *dest = output_audio_buffer.data + output_audio_buffer.size;\r\n   for (int32_t x = 0; x < samples; ++x) {\r\n      dest[2 * x] = data[x];\r\n      dest[2 * x + 1] = data[x];\r\n   }\r\n   output_audio_buffer.size += samples * 2;\r\n#else\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*w_return) ||\r\n            snapshot_read(f, w_return, (size_t)num * sizeof(*w_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*dw_return) ||\r\n            snapshot_read(f, dw_return, (size_t)num * sizeof(*dw_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ]
  ],
  "vice_xpet": [
    [
      "libretro/libretro-mapper.c",
      "      /* Key down */\n      if (input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && !kbt[i] && mapper_keys[mk])",
      "      /* Sample each mapped hotkey once; unmapped keys need no callback. */\n      const int key_down = mapper_keys[mk] && input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]);\n      /* Key down */\n      if (key_down && !kbt[i])"
    ],
    [
      "libretro/libretro-mapper.c",
      "      else if (!input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && kbt[i] && mapper_keys[mk])",
      "      else if (!key_down && kbt[i] && mapper_keys[mk])"
    ],
    [
      "libretro/libretro-core.c",
      "static void ensure_output_audio_buffer_capacity(int32_t capacity)\r\n{\r\n   if (capacity <= output_audio_buffer.capacity) {\r\n      return;\r\n   }\r\n\r\n   output_audio_buffer.data = realloc(output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\r\n   output_audio_buffer.capacity = capacity;\r\n   log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\r\n}",
      "static bool ensure_output_audio_buffer_capacity(int32_t additional)\r\n{\r\n   if (additional < 0 || output_audio_buffer.size > INT32_MAX - additional)\r\n      return false;\r\n   int32_t required = output_audio_buffer.size + additional;\r\n   if (required <= output_audio_buffer.capacity)\r\n      return true;\r\n   int32_t growth = output_audio_buffer.capacity / 2;\r\n   int32_t capacity = required;\r\n   if (output_audio_buffer.capacity <= INT32_MAX - growth &&\r\n       output_audio_buffer.capacity + growth > capacity)\r\n      capacity = output_audio_buffer.capacity + growth;\r\n   if ((size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\r\n      return false;\r\n   int16_t *data = realloc(output_audio_buffer.data, (size_t)capacity * sizeof(*data));\r\n   if (!data)\r\n      return false;\r\n   output_audio_buffer.data = data;\r\n   output_audio_buffer.capacity = capacity;\r\n   return true;\r\n}"
    ],
    [
      "libretro/libretro-core.c",
      "   audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;",
      "   if (output_audio_buffer.size > 0)\r\n      audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;"
    ],
    [
      "libretro/libretro-core.c",
      "   if (output_audio_buffer.capacity - output_audio_buffer.size < samples)\r\n      ensure_output_audio_buffer_capacity((output_audio_buffer.capacity + samples) * 1.5);\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, samples * sizeof(*output_audio_buffer.data));",
      "   if (!data || !ensure_output_audio_buffer_capacity(samples))\r\n      return;\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, (size_t)samples * sizeof(*output_audio_buffer.data));"
    ],
    [
      "libretro/libretro-core.c",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n#ifdef RETRO_AUDIO_BATCH\r\n   if (!data || samples > INT32_MAX / 2 || !ensure_output_audio_buffer_capacity(samples * 2))\r\n      return;\r\n   int16_t *dest = output_audio_buffer.data + output_audio_buffer.size;\r\n   for (int32_t x = 0; x < samples; ++x) {\r\n      dest[2 * x] = data[x];\r\n      dest[2 * x + 1] = data[x];\r\n   }\r\n   output_audio_buffer.size += samples * 2;\r\n#else\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*w_return) ||\r\n            snapshot_read(f, w_return, (size_t)num * sizeof(*w_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*dw_return) ||\r\n            snapshot_read(f, dw_return, (size_t)num * sizeof(*dw_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ]
  ],
  "vice_xplus4": [
    [
      "libretro/libretro-mapper.c",
      "      /* Key down */\n      if (input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && !kbt[i] && mapper_keys[mk])",
      "      /* Sample each mapped hotkey once; unmapped keys need no callback. */\n      const int key_down = mapper_keys[mk] && input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]);\n      /* Key down */\n      if (key_down && !kbt[i])"
    ],
    [
      "libretro/libretro-mapper.c",
      "      else if (!input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && kbt[i] && mapper_keys[mk])",
      "      else if (!key_down && kbt[i] && mapper_keys[mk])"
    ],
    [
      "libretro/libretro-core.c",
      "static void ensure_output_audio_buffer_capacity(int32_t capacity)\r\n{\r\n   if (capacity <= output_audio_buffer.capacity) {\r\n      return;\r\n   }\r\n\r\n   output_audio_buffer.data = realloc(output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\r\n   output_audio_buffer.capacity = capacity;\r\n   log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\r\n}",
      "static bool ensure_output_audio_buffer_capacity(int32_t additional)\r\n{\r\n   if (additional < 0 || output_audio_buffer.size > INT32_MAX - additional)\r\n      return false;\r\n   int32_t required = output_audio_buffer.size + additional;\r\n   if (required <= output_audio_buffer.capacity)\r\n      return true;\r\n   int32_t growth = output_audio_buffer.capacity / 2;\r\n   int32_t capacity = required;\r\n   if (output_audio_buffer.capacity <= INT32_MAX - growth &&\r\n       output_audio_buffer.capacity + growth > capacity)\r\n      capacity = output_audio_buffer.capacity + growth;\r\n   if ((size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\r\n      return false;\r\n   int16_t *data = realloc(output_audio_buffer.data, (size_t)capacity * sizeof(*data));\r\n   if (!data)\r\n      return false;\r\n   output_audio_buffer.data = data;\r\n   output_audio_buffer.capacity = capacity;\r\n   return true;\r\n}"
    ],
    [
      "libretro/libretro-core.c",
      "   audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;",
      "   if (output_audio_buffer.size > 0)\r\n      audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;"
    ],
    [
      "libretro/libretro-core.c",
      "   if (output_audio_buffer.capacity - output_audio_buffer.size < samples)\r\n      ensure_output_audio_buffer_capacity((output_audio_buffer.capacity + samples) * 1.5);\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, samples * sizeof(*output_audio_buffer.data));",
      "   if (!data || !ensure_output_audio_buffer_capacity(samples))\r\n      return;\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, (size_t)samples * sizeof(*output_audio_buffer.data));"
    ],
    [
      "libretro/libretro-core.c",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n#ifdef RETRO_AUDIO_BATCH\r\n   if (!data || samples > INT32_MAX / 2 || !ensure_output_audio_buffer_capacity(samples * 2))\r\n      return;\r\n   int16_t *dest = output_audio_buffer.data + output_audio_buffer.size;\r\n   for (int32_t x = 0; x < samples; ++x) {\r\n      dest[2 * x] = data[x];\r\n      dest[2 * x + 1] = data[x];\r\n   }\r\n   output_audio_buffer.size += samples * 2;\r\n#else\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*w_return) ||\r\n            snapshot_read(f, w_return, (size_t)num * sizeof(*w_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*dw_return) ||\r\n            snapshot_read(f, dw_return, (size_t)num * sizeof(*dw_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ]
  ],
  "vice_xscpu64": [
    [
      "libretro/libretro-mapper.c",
      "      /* Key down */\n      if (input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && !kbt[i] && mapper_keys[mk])",
      "      /* Sample each mapped hotkey once; unmapped keys need no callback. */\n      const int key_down = mapper_keys[mk] && input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]);\n      /* Key down */\n      if (key_down && !kbt[i])"
    ],
    [
      "libretro/libretro-mapper.c",
      "      else if (!input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && kbt[i] && mapper_keys[mk])",
      "      else if (!key_down && kbt[i] && mapper_keys[mk])"
    ],
    [
      "libretro/libretro-core.c",
      "static void ensure_output_audio_buffer_capacity(int32_t capacity)\r\n{\r\n   if (capacity <= output_audio_buffer.capacity) {\r\n      return;\r\n   }\r\n\r\n   output_audio_buffer.data = realloc(output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\r\n   output_audio_buffer.capacity = capacity;\r\n   log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\r\n}",
      "static bool ensure_output_audio_buffer_capacity(int32_t additional)\r\n{\r\n   if (additional < 0 || output_audio_buffer.size > INT32_MAX - additional)\r\n      return false;\r\n   int32_t required = output_audio_buffer.size + additional;\r\n   if (required <= output_audio_buffer.capacity)\r\n      return true;\r\n   int32_t growth = output_audio_buffer.capacity / 2;\r\n   int32_t capacity = required;\r\n   if (output_audio_buffer.capacity <= INT32_MAX - growth &&\r\n       output_audio_buffer.capacity + growth > capacity)\r\n      capacity = output_audio_buffer.capacity + growth;\r\n   if ((size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\r\n      return false;\r\n   int16_t *data = realloc(output_audio_buffer.data, (size_t)capacity * sizeof(*data));\r\n   if (!data)\r\n      return false;\r\n   output_audio_buffer.data = data;\r\n   output_audio_buffer.capacity = capacity;\r\n   return true;\r\n}"
    ],
    [
      "libretro/libretro-core.c",
      "   audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;",
      "   if (output_audio_buffer.size > 0)\r\n      audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;"
    ],
    [
      "libretro/libretro-core.c",
      "   if (output_audio_buffer.capacity - output_audio_buffer.size < samples)\r\n      ensure_output_audio_buffer_capacity((output_audio_buffer.capacity + samples) * 1.5);\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, samples * sizeof(*output_audio_buffer.data));",
      "   if (!data || !ensure_output_audio_buffer_capacity(samples))\r\n      return;\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, (size_t)samples * sizeof(*output_audio_buffer.data));"
    ],
    [
      "libretro/libretro-core.c",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n#ifdef RETRO_AUDIO_BATCH\r\n   if (!data || samples > INT32_MAX / 2 || !ensure_output_audio_buffer_capacity(samples * 2))\r\n      return;\r\n   int16_t *dest = output_audio_buffer.data + output_audio_buffer.size;\r\n   for (int32_t x = 0; x < samples; ++x) {\r\n      dest[2 * x] = data[x];\r\n      dest[2 * x + 1] = data[x];\r\n   }\r\n   output_audio_buffer.size += samples * 2;\r\n#else\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*w_return) ||\r\n            snapshot_read(f, w_return, (size_t)num * sizeof(*w_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*dw_return) ||\r\n            snapshot_read(f, dw_return, (size_t)num * sizeof(*dw_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ]
  ],
  "vice_xvic": [
    [
      "libretro/libretro-mapper.c",
      "      /* Key down */\n      if (input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && !kbt[i] && mapper_keys[mk])",
      "      /* Sample each mapped hotkey once; unmapped keys need no callback. */\n      const int key_down = mapper_keys[mk] && input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]);\n      /* Key down */\n      if (key_down && !kbt[i])"
    ],
    [
      "libretro/libretro-mapper.c",
      "      else if (!input_state_cb(0, RETRO_DEVICE_KEYBOARD, 0, mapper_keys[mk]) && kbt[i] && mapper_keys[mk])",
      "      else if (!key_down && kbt[i] && mapper_keys[mk])"
    ],
    [
      "libretro/libretro-core.c",
      "static void ensure_output_audio_buffer_capacity(int32_t capacity)\r\n{\r\n   if (capacity <= output_audio_buffer.capacity) {\r\n      return;\r\n   }\r\n\r\n   output_audio_buffer.data = realloc(output_audio_buffer.data, capacity * sizeof(*output_audio_buffer.data));\r\n   output_audio_buffer.capacity = capacity;\r\n   log_cb(RETRO_LOG_DEBUG, \"Output audio buffer capacity set to %d\\n\", capacity);\r\n}",
      "static bool ensure_output_audio_buffer_capacity(int32_t additional)\r\n{\r\n   if (additional < 0 || output_audio_buffer.size > INT32_MAX - additional)\r\n      return false;\r\n   int32_t required = output_audio_buffer.size + additional;\r\n   if (required <= output_audio_buffer.capacity)\r\n      return true;\r\n   int32_t growth = output_audio_buffer.capacity / 2;\r\n   int32_t capacity = required;\r\n   if (output_audio_buffer.capacity <= INT32_MAX - growth &&\r\n       output_audio_buffer.capacity + growth > capacity)\r\n      capacity = output_audio_buffer.capacity + growth;\r\n   if ((size_t)capacity > SIZE_MAX / sizeof(*output_audio_buffer.data))\r\n      return false;\r\n   int16_t *data = realloc(output_audio_buffer.data, (size_t)capacity * sizeof(*data));\r\n   if (!data)\r\n      return false;\r\n   output_audio_buffer.data = data;\r\n   output_audio_buffer.capacity = capacity;\r\n   return true;\r\n}"
    ],
    [
      "libretro/libretro-core.c",
      "   audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;",
      "   if (output_audio_buffer.size > 0)\r\n      audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\r\n   output_audio_buffer.size = 0;"
    ],
    [
      "libretro/libretro-core.c",
      "   if (output_audio_buffer.capacity - output_audio_buffer.size < samples)\r\n      ensure_output_audio_buffer_capacity((output_audio_buffer.capacity + samples) * 1.5);\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, samples * sizeof(*output_audio_buffer.data));",
      "   if (!data || !ensure_output_audio_buffer_capacity(samples))\r\n      return;\r\n   memcpy(output_audio_buffer.data + output_audio_buffer.size, data, (size_t)samples * sizeof(*output_audio_buffer.data));"
    ],
    [
      "libretro/libretro-core.c",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif",
      "#elif ARCHDEP_SOUND_OUTPUT_MODE == SOUND_OUTPUT_MONO\r\n#ifdef RETRO_AUDIO_BATCH\r\n   if (!data || samples > INT32_MAX / 2 || !ensure_output_audio_buffer_capacity(samples * 2))\r\n      return;\r\n   int16_t *dest = output_audio_buffer.data + output_audio_buffer.size;\r\n   for (int32_t x = 0; x < samples; ++x) {\r\n      dest[2 * x] = data[x];\r\n      dest[2 * x + 1] = data[x];\r\n   }\r\n   output_audio_buffer.size += samples * 2;\r\n#else\r\n   for (int x = 0; x < samples; x++) audio_cb(data[x], data[x]);\r\n#endif\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_word_array(snapshot_stream_t *f, const uint16_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_word_array(snapshot_stream_t *f, uint16_t *w_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*w_return) ||\r\n            snapshot_read(f, w_return, (size_t)num * sizeof(*w_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_write_dword_array(snapshot_stream_t *f, const uint32_t *data, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    /* Android's little-endian arrays already match the snapshot wire format.\r\n       One stream operation also makes size-only snapshots O(1) per array. */\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*data) ||\r\n            snapshot_write(f, data, (size_t)num * sizeof(*data)) != 1) {\r\n            snapshot_error = SNAPSHOT_WRITE_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ],
    [
      "retrodep/snapshot_stream.c",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);",
      "static int snapshot_read_dword_array(snapshot_stream_t *f, uint32_t *dw_return, unsigned int num)\r\n{\r\n    unsigned int i;\r\n\r\n    current_fpos = snapshot_ftell(f);\r\n#if defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\r\n    if (f->ops == &snapshot_memory_ops) {\r\n        if (num == 0)\r\n            return 0;\r\n        if ((size_t)num > SIZE_MAX / sizeof(*dw_return) ||\r\n            snapshot_read(f, dw_return, (size_t)num * sizeof(*dw_return)) != 1) {\r\n            snapshot_error = SNAPSHOT_READ_EOF_ERROR;\r\n            return -1;\r\n        }\r\n        return 0;\r\n    }\r\n#endif"
    ]
  ],
  "yabasanshiro": [
    [
      "yabause/src/libretro/libretro.c",
      "static int16_t libretro_input_bitmask[12] = {-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1};",
      "static int32_t libretro_input_bitmask[12] = {-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1};"
    ],
    [
      "yabause/src/libretro/libretro.c",
      "libretro_input_bitmask[port] = input_state_cb(port, RETRO_DEVICE_JOYPAD, index, RETRO_DEVICE_ID_JOYPAD_MASK);",
      "libretro_input_bitmask[port] = (uint16_t)input_state_cb(port, RETRO_DEVICE_JOYPAD, index, RETRO_DEVICE_ID_JOYPAD_MASK);"
    ]
  ],
  "yabause": [
    [
      "yabause/src/libretro/libretro.c",
      "static int16_t libretro_input_bitmask[12] = {-1,};",
      "static int32_t libretro_input_bitmask[12] = {-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1,-1};"
    ],
    [
      "yabause/src/libretro/libretro.c",
      "libretro_input_bitmask[port] = input_state_cb(port, RETRO_DEVICE_JOYPAD, index, RETRO_DEVICE_ID_JOYPAD_MASK);",
      "libretro_input_bitmask[port] = (uint16_t)input_state_cb(port, RETRO_DEVICE_JOYPAD, index, RETRO_DEVICE_ID_JOYPAD_MASK);"
    ],
    [
      "yabause/src/sh2int.c",
      "   while(context->cycles < cycles)\n   {\n      int cycles_before = context->cycles;\n      int cycles_diff = 0;\n      // Fetch Instruction\n\n      if (yabsys.sh2_cache_enabled)\n      {\n         if ((context->regs.PC & 0xC0000000) == 0xC0000000)\n            context->instruction = DataArrayReadWord(context, context->regs.PC);\n         else\n            context->instruction = ((fetchfunc *)context->fetchlist)[(context->regs.PC >> 20) & 0x0FF](context, context->regs.PC);\n      }\n      else\n      {\n         context->instruction = ((fetchfunc *)context->fetchlist)[(context->regs.PC >> 20) & 0x0FF](context, context->regs.PC);\n      }\n\n      // Execute it\n      ((opcodefunc *)context->opcodes)[context->instruction](context);\n\n      cycles_diff = context->cycles - cycles_before;\n\n      if (context->model == SHMT_SH1)\n         sh1_dma_exec(cycles_diff);\n   }",
      "   // The CPU model is fixed for the lifetime of a context. Keep the CD\n   // controller's SH1 DMA accounting out of both Saturn SH2 dispatch loops.\n   if (context->model != SHMT_SH1)\n   {\n      while (context->cycles < cycles)\n      {\n         const u32 pc = context->regs.PC;\n         if (yabsys.sh2_cache_enabled && (pc & 0xC0000000) == 0xC0000000)\n            context->instruction = DataArrayReadWord(context, pc);\n         else\n            context->instruction = ((fetchfunc *)context->fetchlist)[(pc >> 20) & 0x0FF](context, pc);\n         ((opcodefunc *)context->opcodes)[context->instruction](context);\n      }\n   }\n   else\n   {\n      while (context->cycles < cycles)\n      {\n         const int cycles_before = context->cycles;\n         const u32 pc = context->regs.PC;\n         if (yabsys.sh2_cache_enabled && (pc & 0xC0000000) == 0xC0000000)\n            context->instruction = DataArrayReadWord(context, pc);\n         else\n            context->instruction = ((fetchfunc *)context->fetchlist)[(pc >> 20) & 0x0FF](context, pc);\n         ((opcodefunc *)context->opcodes)[context->instruction](context);\n         sh1_dma_exec(context->cycles - cycles_before);\n      }\n   }"
    ]
  ],
  "ymir": [
    [
      "apps/ymir-libretro/src/libretro.cpp",
      "    bool bitmasks = false;\n    if (cb(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS, &bitmasks))\n        core.use_input_bitmasks = bitmasks;",
      "    // GET_INPUT_BITMASKS returns support in the return value, not through data.\n    core.use_input_bitmasks = cb(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS, nullptr);"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "#include <cassert>\n#include <limits>",
      "#include <cassert>\n#include <cstring>\n#include <limits>"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "FORCE_INLINE static void Color888ShadowMasked(",
      "#if defined(_M_ARM64) || defined(__aarch64__)\n// Load exactly four bytes (unaligned-safe), expand each into an all-bit mask.\nFORCE_INLINE static uint8x16_t AmbientMask4(const bool* mask) {\n    uint32 packed;\n    std::memcpy(&packed, mask, sizeof(packed));\n    const uint16x8_t wide16 = vmovl_u8(vcreate_u8(packed));\n    const uint32x4_t wide32 = vmovl_u16(vget_low_u16(wide16));\n    return vreinterpretq_u8_u32(vcgtq_u32(wide32, vdupq_n_u32(0)));\n}\n#endif\n\nFORCE_INLINE static void Color888ShadowMasked("
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "(vmaxvq_u8(vec64.val[0]) != 0u) || (vmaxvq_u8(vec64.val[1]) != 0u) || (vmaxvq_u8(vec64.val[2]) != 0u) ||\n            (vmaxvq_u8(vec64.val[3]) != 0u)) {\n            return false;",
      "vmaxvq_u8(vorrq_u8(vorrq_u8(vec64.val[0], vec64.val[1]), vorrq_u8(vec64.val[2], vec64.val[3]))) != 0u) {\n            return false;"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "(vmaxvq_u8(vec64.val[0]) != 0u) || (vmaxvq_u8(vec64.val[1]) != 0u) || (vmaxvq_u8(vec64.val[2]) != 0u) ||\n            (vmaxvq_u8(vec64.val[3]) != 0u)) {\n            return true;",
      "vmaxvq_u8(vorrq_u8(vorrq_u8(vec64.val[0], vec64.val[1]), vorrq_u8(vec64.val[2], vec64.val[3]))) != 0u) {\n            return true;"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "(vminvq_u8(vec64.val[0]) == 0u) || (vminvq_u8(vec64.val[1]) == 0u) || (vminvq_u8(vec64.val[2]) == 0u) ||\n            (vminvq_u8(vec64.val[3]) == 0u)",
      "vminvq_u8(vandq_u8(vandq_u8(vec64.val[0], vec64.val[1]), vandq_u8(vec64.val[2], vec64.val[3]))) == 0u"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time\n    for (; (i + 4) < pixels.size(); i += 4) {\n        // Load four mask values and expand each byte into 32-bit 000... or 111...\n        uint32x4_t mask_x4 = vld1q_lane_u32(reinterpret_cast<const uint32 *>(mask.data() + i), vdupq_n_u32(0), 0);\n        mask_x4 = vmovl_u16(vget_low_u16(vmovl_u8(vget_low_u8(mask_x4))));\n        mask_x4 = vnegq_s32(mask_x4);\n\n        const uint32x4_t pixel_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&pixels[i]));\n        const uint32x4_t shadowed_x4 = vshrq_n_u8(pixel_x4, 1);\n\n        // Blend with mask\n        const uint32x4_t dstColor_x4 = vbslq_u32(mask_x4, shadowed_x4, pixel_x4);\n\n        // Write\n        vst1q_u32(reinterpret_cast<uint32 *>(&pixels[i]), dstColor_x4);\n    }",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time; byte lanes avoid implicit vector-type conversions.\n    for (; i + 4 <= pixels.size(); i += 4) {\n        const uint8x16_t mask_x4 = AmbientMask4(mask.data() + i);\n        const uint8x16_t pixel_x4 = vld1q_u8(reinterpret_cast<const uint8 *>(&pixels[i]));\n        vst1q_u8(reinterpret_cast<uint8 *>(&pixels[i]), vbslq_u8(mask_x4, vshrq_n_u8(pixel_x4, 1), pixel_x4));\n    }"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time\n    for (; (i + 4) < dest.size(); i += 4) {\n        // Load four mask values and expand each byte into 32-bit 000... or 111...\n        uint32x4_t mask_x4 = vld1q_lane_u32(reinterpret_cast<const uint32 *>(mask.data() + i), vdupq_n_u32(0), 0);\n        mask_x4 = vmovl_u16(vget_low_u16(vmovl_u8(vget_low_u8(mask_x4))));\n        mask_x4 = vnegq_s32(mask_x4);\n\n        const uint32x4_t topColor_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&topColors[i]));\n        const uint32x4_t btmColor_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&btmColors[i]));\n\n        // Saturated add\n        const uint32x4_t add_x4 = vqaddq_u8(topColor_x4, btmColor_x4);\n\n        // Blend with mask\n        const uint32x4_t dstColor_x4 = vbslq_u32(mask_x4, add_x4, topColor_x4);\n\n        // Write\n        vst1q_u32(reinterpret_cast<uint32 *>(&dest[i]), dstColor_x4);\n    }",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time; byte lanes avoid implicit vector-type conversions.\n    for (; i + 4 <= dest.size(); i += 4) {\n        const uint8x16_t mask_x4 = AmbientMask4(mask.data() + i);\n        const uint8x16_t top = vld1q_u8(reinterpret_cast<const uint8 *>(&topColors[i]));\n        const uint8x16_t bottom = vld1q_u8(reinterpret_cast<const uint8 *>(&btmColors[i]));\n        vst1q_u8(reinterpret_cast<uint8 *>(&dest[i]), vbslq_u8(mask_x4, vqaddq_u8(top, bottom), top));\n    }"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time\n    for (; (i + 4) < dest.size(); i += 4) {\n        // Load four mask values and expand each byte into 32-bit 000... or 111...\n        uint32x4_t mask_x4 = vld1q_lane_u32(reinterpret_cast<const uint32 *>(mask.data() + i), vdupq_n_u32(0), 0);\n        mask_x4 = vmovl_u16(vget_low_u16(vmovl_u8(vget_low_u8(mask_x4))));\n        mask_x4 = vnegq_s32(mask_x4);\n\n        const uint32x4_t topColor_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&topColors[i]));\n        const uint32x4_t btmColor_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&btmColors[i]));\n\n        // Blend with mask\n        const uint32x4_t dstColor_x4 = vbslq_u32(mask_x4, btmColor_x4, topColor_x4);\n\n        // Write\n        vst1q_u32(reinterpret_cast<uint32 *>(&dest[i]), dstColor_x4);\n    }",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time; byte lanes avoid implicit vector-type conversions.\n    for (; i + 4 <= dest.size(); i += 4) {\n        const uint8x16_t mask_x4 = AmbientMask4(mask.data() + i);\n        const uint8x16_t top = vld1q_u8(reinterpret_cast<const uint8 *>(&topColors[i]));\n        const uint8x16_t bottom = vld1q_u8(reinterpret_cast<const uint8 *>(&btmColors[i]));\n        vst1q_u8(reinterpret_cast<uint8 *>(&dest[i]), vbslq_u8(mask_x4, bottom, top));\n    }"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time\n    for (; (i + 4) < dest.size(); i += 4) {\n        // Load four mask values and expand each byte into 32-bit 000... or 111...\n        uint32x4_t mask_x4 = vld1q_lane_u32(reinterpret_cast<const uint32 *>(mask.data() + i), vdupq_n_u32(0), 0);\n        mask_x4 = vmovl_u16(vget_low_u16(vmovl_u8(vget_low_u8(mask_x4))));\n        mask_x4 = vnegq_s32(mask_x4);\n\n        const uint32x4_t color0_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&src[i]));\n        const uint32x4_t color1_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&src[i + 1]));\n        const uint32x4_t color2_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&src[i + 2]));\n\n        // Halving average\n        const uint32x4_t blend01_x4 = vhaddq_u8(color0_x4, color1_x4);\n        const uint32x4_t blend2_x4 = vhaddq_u8(blend01_x4, color2_x4);\n\n        // Blend with mask\n        const uint32x4_t dstColor_x4 = vbslq_u32(mask_x4, color2_x4, blend2_x4);\n\n        // Write\n        vst1q_u32(reinterpret_cast<uint32 *>(&dest[i]), dstColor_x4);\n    }",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time; byte lanes avoid implicit vector-type conversions.\n    for (; i + 4 <= dest.size(); i += 4) {\n        const uint8x16_t mask_x4 = AmbientMask4(mask.data() + i);\n        const uint8x16_t color0 = vld1q_u8(reinterpret_cast<const uint8 *>(&src[i]));\n        const uint8x16_t color1 = vld1q_u8(reinterpret_cast<const uint8 *>(&src[i + 1]));\n        const uint8x16_t color2 = vld1q_u8(reinterpret_cast<const uint8 *>(&src[i + 2]));\n        const uint8x16_t blended = vhaddq_u8(vhaddq_u8(color0, color1), color2);\n        vst1q_u8(reinterpret_cast<uint8 *>(&dest[i]), vbslq_u8(mask_x4, blended, color2));\n    }"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time\n    for (; (i + 4) < dest.size(); i += 4) {\n        // Load four mask values and expand each byte into 32-bit 000... or 111...\n        uint32x4_t mask_x4 = vld1q_lane_u32(reinterpret_cast<const uint32 *>(mask.data() + i), vdupq_n_u32(0), 0);\n        mask_x4 = vmovl_u16(vget_low_u16(vmovl_u8(vget_low_u8(mask_x4))));\n        mask_x4 = vnegq_s32(mask_x4);\n\n        const uint32x4_t topColor_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&topColors[i]));\n        const uint32x4_t btmColor_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&btmColors[i]));\n\n        // Halving average\n        const uint32x4_t average_x4 = vhaddq_u8(topColor_x4, btmColor_x4);\n\n        // Blend with mask\n        const uint32x4_t dstColor_x4 = vbslq_u32(mask_x4, average_x4, topColor_x4);\n\n        // Write\n        vst1q_u32(reinterpret_cast<uint32 *>(&dest[i]), dstColor_x4);\n    }",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time; byte lanes avoid implicit vector-type conversions.\n    for (; i + 4 <= dest.size(); i += 4) {\n        const uint8x16_t mask_x4 = AmbientMask4(mask.data() + i);\n        const uint8x16_t top = vld1q_u8(reinterpret_cast<const uint8 *>(&topColors[i]));\n        const uint8x16_t bottom = vld1q_u8(reinterpret_cast<const uint8 *>(&btmColors[i]));\n        vst1q_u8(reinterpret_cast<uint8 *>(&dest[i]), vbslq_u8(mask_x4, vhaddq_u8(top, bottom), top));\n    }"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time\n    for (; (i + 4) < dest.size(); i += 4) {\n        // Load four mask values and expand each byte into 32-bit 000... or 111...\n        uint32x4_t mask_x4 = vld1q_lane_u32(reinterpret_cast<const uint32 *>(mask.data() + i), vdupq_n_u32(0), 0);\n        mask_x4 = vmovl_u16(vget_low_u16(vmovl_u8(vget_low_u8(mask_x4))));\n        mask_x4 = vnegq_s32(mask_x4);\n\n        // Load four ratios and splat each byte into 32-bit lanes\n        uint32x4_t ratio_x4 = vld1q_lane_u32(reinterpret_cast<const uint32 *>(ratios.data() + i), vdupq_n_u32(0), 0);\n        // 8 -> 16\n        ratio_x4 = vzip1q_u8(ratio_x4, ratio_x4);\n        // 16 -> 32\n        ratio_x4 = vzip1q_u16(ratio_x4, ratio_x4);\n\n        const uint32x4_t topColor_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&topColors[i]));\n        const uint32x4_t btmColor_x4 = vld1q_u32(reinterpret_cast<const uint32 *>(&btmColors[i]));\n\n        const uint16x8_t topColor16lo = vmovl_u8(vget_low_u8(topColor_x4));\n        const uint16x8_t btmColor16lo = vmovl_u8(vget_low_u8(btmColor_x4));\n\n        const uint16x8_t topColor16hi = vmovl_high_u8(topColor_x4);\n        const uint16x8_t btmColor16hi = vmovl_high_u8(btmColor_x4);\n\n        // Composite\n        int16x8_t composite16lo = vsubq_s16(topColor16lo, btmColor16lo);\n        int16x8_t composite16hi = vsubq_s16(topColor16hi, btmColor16hi);\n\n        composite16lo = vmulq_u16(composite16lo, vmovl_u8(vget_low_s8(ratio_x4)));\n        composite16hi = vmulq_u16(composite16hi, vmovl_high_u8(ratio_x4));\n\n        composite16lo = vsraq_n_s16(vmovl_s8(vget_low_s8(btmColor_x4)), composite16lo, 5);\n        composite16hi = vsraq_n_s16(vmovl_high_s8(btmColor_x4), composite16hi, 5);\n\n        int8x16_t composite_x4 = vmovn_high_s16(vmovn_s16(composite16lo), composite16hi);\n\n        // Blend with mask\n        const uint32x4_t dstColor_x4 = vbslq_u32(mask_x4, composite_x4, topColor_x4);\n\n        // Write\n        vst1q_u32(reinterpret_cast<uint32 *>(&dest[i]), dstColor_x4);\n    }",
      "#elif defined(_M_ARM64) || defined(__aarch64__)\n    // Four pixels at a time; byte lanes avoid implicit vector-type conversions.\n    for (; i + 4 <= dest.size(); i += 4) {\n        const uint8x16_t mask_x4 = AmbientMask4(mask.data() + i);\n        const uint8x16_t top = vld1q_u8(reinterpret_cast<const uint8 *>(&topColors[i]));\n        const uint8x16_t bottom = vld1q_u8(reinterpret_cast<const uint8 *>(&btmColors[i]));\n        uint32 packed;\n        std::memcpy(&packed, ratios.data() + i, sizeof(packed));\n        const uint8x16_t ratio = vreinterpretq_u8_u32(vmulq_n_u32(\n            vmovl_u16(vget_low_u16(vmovl_u8(vcreate_u8(packed)))), 0x01010101u));\n        const uint16x8_t bottomLo = vmovl_u8(vget_low_u8(bottom));\n        const uint16x8_t bottomHi = vmovl_high_u8(bottom);\n        // Match the x86 lane arithmetic, including wrap and truncation.\n        const uint16x8_t resultLo = vaddq_u16(bottomLo, vshrq_n_u16(vmulq_u16(\n            vsubq_u16(vmovl_u8(vget_low_u8(top)), bottomLo),\n            vmovl_u8(vget_low_u8(ratio))), 5));\n        const uint16x8_t resultHi = vaddq_u16(bottomHi, vshrq_n_u16(vmulq_u16(\n            vsubq_u16(vmovl_high_u8(top), bottomHi), vmovl_high_u8(ratio)), 5));\n        const uint8x16_t blended = vmovn_high_u16(vmovn_u16(resultLo), resultHi);\n        vst1q_u8(reinterpret_cast<uint8 *>(&dest[i]), vbslq_u8(mask_x4, blended, top));\n    }"
    ],
    [
      "libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp",
      "_mm_or_si128(_mm_and_si128(color2_x4, blend2_x4), _mm_andnot_si128(mask_x4, color2_x4))",
      "_mm_or_si128(_mm_and_si128(mask_x4, blend2_x4), _mm_andnot_si128(mask_x4, color2_x4))"
    ],
    [
      "libs/ymir-core/include/ymir/hw/scsp/scsp.hpp",
      "#include <array>",
      "#include <array>\n#include <vector>"
    ],
    [
      "libs/ymir-core/include/ymir/hw/scsp/scsp.hpp",
      "    void SetSampleCallback(CBOutputSample callback) {\n        m_cbOutputSample = callback;\n    }",
      "    void SetSampleCallback(CBOutputSample callback) {\n        SyncSCSPThread();\n        m_bufferedSampleOutput = nullptr;\n        m_cbOutputSample = callback;\n    }\n\n    // Libretro consumes a whole frame at a time. The caller must synchronize\n    // SCSP before reading/clearing this buffer and keep it alive until teardown.\n    void SetBufferedSampleOutput(std::vector<sint16>& buffer) {\n        SyncSCSPThread();\n        m_bufferedSampleOutput = &buffer;\n    }"
    ],
    [
      "libs/ymir-core/include/ymir/hw/scsp/scsp.hpp",
      "    CBOutputSample m_cbOutputSample;",
      "    CBOutputSample m_cbOutputSample;\n    std::vector<sint16>* m_bufferedSampleOutput = nullptr;"
    ],
    [
      "libs/ymir-core/src/ymir/hw/scsp/scsp.cpp",
      "        m_cbOutputSample(m_out[0], m_out[1]);\n        m_out.fill(0);",
      "        if (m_bufferedSampleOutput) {\n            m_bufferedSampleOutput->push_back(static_cast<sint16>(m_out[0]));\n            m_bufferedSampleOutput->push_back(static_cast<sint16>(m_out[1]));\n        } else {\n            m_cbOutputSample(m_out[0], m_out[1]);\n        }\n        m_out.fill(0);"
    ],
    [
      "apps/ymir-libretro/src/libretro.cpp",
      "static void on_audio_sample(sint16 left, sint16 right, void *) {\n    core.audio_buffer.push_back(left);\n    core.audio_buffer.push_back(right);\n}\n",
      ""
    ],
    [
      "apps/ymir-libretro/src/libretro.cpp",
      "    core.audio_buffer.reserve(882 * 2); // PAL worst case per frame",
      "    core.audio_buffer.reserve(2048 * 2); // Reserve headroom for PAL frames and scheduler jitter"
    ],
    [
      "apps/ymir-libretro/src/libretro.cpp",
      "    core.saturn->SCSP.SetSampleCallback({on_audio_sample});",
      "    core.saturn->SCSP.SetBufferedSampleOutput(core.audio_buffer);"
    ],
    [
      "apps/ymir-libretro/src/libretro.cpp",
      "    // Clear per-frame state\n    core.frame_ready = false;\n    core.audio_buffer.clear();",
      "    // No SCSP worker may still write while the frontend clears its buffer.\n    core.saturn->SCSP.SyncSCSPThreadPublic();\n    // Clear per-frame state\n    core.frame_ready = false;\n    core.audio_buffer.clear();"
    ],
    [
      "apps/ymir-libretro/src/libretro.cpp",
      "    // Run one frame\n    core.saturn->RunFrame();",
      "    // Run one frame and publish all audio before handing the buffer to libretro.\n    core.saturn->RunFrame();\n    core.saturn->SCSP.SyncSCSPThreadPublic();"
    ]
  ],
  "a5200": [
      [
          "libretro/libretro.c",
          "#include <math.h>",
          "#include <math.h>\n#if defined(__ARM_NEON) || defined(__aarch64__)\n#include <arm_neon.h>\n#endif"
      ],
      [
          "libretro/libretro.c",
          "static void blend_frames_mix(void)\n{\n   uint16_t *curr = video_buffer;\n   uint16_t *prev = video_buffer_prev;\n   size_t x, y;\n\n   for (y = 0; y < A5200_VIDEO_HEIGHT; y++)\n   {\n      for (x = 0; x < A5200_VIDEO_WIDTH; x++)",
          "static void blend_frames_mix(void)\n{\n   uint16_t *curr = video_buffer;\n   uint16_t *prev = video_buffer_prev;\n   size_t x, y;\n\n   for (y = 0; y < A5200_VIDEO_HEIGHT; y++)\n   {\n      x = 0;\n#if defined(__ARM_NEON) || defined(__aarch64__)\n      const uint16x8_t lsb = vdupq_n_u16(0x0821);\n      const uint16x8_t rest = vdupq_n_u16(0xF7DE);\n      for (; x + 8 <= A5200_VIDEO_WIDTH; x += 8) {\n         const uint16x8_t a = vld1q_u16(curr), b = vld1q_u16(prev);\n         const uint16x8_t diff = veorq_u16(a, b);\n         const uint16x8_t mixed = vaddq_u16(vaddq_u16(vandq_u16(a, b), vshrq_n_u16(vandq_u16(diff, rest), 1)), vandq_u16(diff, lsb));\n         vst1q_u16(prev, a); vst1q_u16(curr, mixed);\n         prev += 8; curr += 8;\n      }\n#endif\n      for (; x < A5200_VIDEO_WIDTH; x++)"
      ],
      [
          "libretro/libretro.c",
          "         /* Convert 8u mono to 16s stereo */\n         int16_t sample_16 = (int16_t)((*(samples_ptr++) - 128) << 8);\n\n         /* Apply low-pass filter */",
          "         /* Multiplication avoids a left shift of a negative signed value. */\n         int16_t sample_16 = (int16_t)((*(samples_ptr++) - 128) * 256);\n\n         /* Apply low-pass filter */"
      ],
      [
          "libretro/libretro.c",
          "      for(i = 0; i < A5200_AUDIO_BUFFER_SIZE; i++)\n      {\n         /* Convert 8u mono to 16s stereo */\n         int16_t sample_16 = (int16_t)((*(samples_ptr++) - 128) << 8);\n\n         /* Update output buffer */",
          "      i = 0;\n#if defined(__ARM_NEON) || defined(__aarch64__)\n      for (; i + 8 <= A5200_AUDIO_BUFFER_SIZE; i += 8) {\n         const uint16x8_t raw = vshll_n_u8(vld1_u8(samples_ptr), 8);\n         const int16x8_t samples = vreinterpretq_s16_u16(veorq_u16(raw, vdupq_n_u16(0x8000)));\n         int16x8x2_t stereo; stereo.val[0] = samples; stereo.val[1] = samples;\n         vst2q_s16(out_ptr, stereo);\n         samples_ptr += 8; out_ptr += 16;\n      }\n#endif\n      for(; i < A5200_AUDIO_BUFFER_SIZE; i++)\n      {\n         int16_t sample_16 = (int16_t)((*(samples_ptr++) - 128) * 256);\n\n         /* Update output buffer */"
      ],
      [
          "libretro/libretro.c",
          "#define BLEND_FRAMES_GHOST(persistence)                                                               \\\n{                                                                                                     \\\n   uint16_t *curr = video_buffer;                                                                     \\\n   uint16_t *prev = video_buffer_prev;                                                                \\\n   size_t x, y;                                                                                       \\\n                                                                                                      \\\n   for (y = 0; y < A5200_VIDEO_HEIGHT; y++)                                                           \\\n   {                                                                                                  \\\n      for (x = 0; x < A5200_VIDEO_WIDTH; x++)                                                         \\\n      {                                                                                               \\\n         /* Get colours from current + previous frames */                                             \\\n         uint16_t color_curr = *(curr);                                                               \\\n         uint16_t color_prev = *(prev);                                                               \\\n                                                                                                      \\\n         /* Unpack colours */                                                                         \\\n         uint16_t r_curr     = (color_curr >> 11) & 0x1F;                                             \\\n         uint16_t g_curr     = (color_curr >>  5) & 0x3F;                                             \\\n         uint16_t b_curr     = (color_curr      ) & 0x1F;                                             \\\n                                                                                                      \\\n         uint16_t r_prev     = (color_prev >> 11) & 0x1F;                                             \\\n         uint16_t g_prev     = (color_prev >>  5) & 0x3F;                                             \\\n         uint16_t b_prev     = (color_prev      ) & 0x1F;                                             \\\n                                                                                                      \\\n         /* Mix colors */                                                                             \\\n         uint16_t r_mix      = ((r_curr * (128 - persistence)) + (r_prev * persistence)) >> 7;       \\\n         uint16_t g_mix      = ((g_curr * (128 - persistence)) + (g_prev * persistence)) >> 7;       \\\n         uint16_t b_mix      = ((b_curr * (128 - persistence)) + (b_prev * persistence)) >> 7;       \\\n                                                                                                      \\\n         /* Output colour is the maximum of the input                                                 \\\n          * and decayed values */                                                                     \\\n         uint16_t r_out      = (r_mix > r_curr) ? r_mix : r_curr;                                     \\\n         uint16_t g_out      = (g_mix > g_curr) ? g_mix : g_curr;                                     \\\n         uint16_t b_out      = (b_mix > b_curr) ? b_mix : b_curr;                                     \\\n         uint16_t color_out  = r_out << 11 | g_out << 5 | b_out;                                      \\\n                                                                                                      \\\n         /* Assign colour and store for next frame */                                                 \\\n         *(prev++)           = color_out;                                                             \\\n         *(curr++)           = color_out;                                                             \\\n      }                                                                                               \\\n   }                                                                                                  \\\n}",
          "/* Preserve the upstream 6-bit green channel and the single shift after\n * adding both weighted components (unlike Stella's two separate shifts). */\nstatic inline size_t ambient_a5200_ghost(uint16_t *curr, uint16_t *prev,\n      size_t count, unsigned persistence)\n{\n#if defined(__ARM_NEON) || defined(__aarch64__)\n   size_t i = 0;\n   const uint16x8_t m5 = vdupq_n_u16(31), m6 = vdupq_n_u16(63);\n   for (; count - i >= 8; i += 8)\n   {\n      const uint16x8_t a = vld1q_u16(curr + i), b = vld1q_u16(prev + i);\n      const uint16x8_t ar = vshrq_n_u16(a, 11), br = vshrq_n_u16(b, 11);\n      const uint16x8_t ag = vandq_u16(vshrq_n_u16(a, 5), m6), bg = vandq_u16(vshrq_n_u16(b, 5), m6);\n      const uint16x8_t ab = vandq_u16(a, m5), bb = vandq_u16(b, m5);\n      const uint16x8_t r = vmaxq_u16(ar, vshrq_n_u16(vaddq_u16(vmulq_n_u16(ar, 128 - persistence), vmulq_n_u16(br, persistence)), 7));\n      const uint16x8_t g = vmaxq_u16(ag, vshrq_n_u16(vaddq_u16(vmulq_n_u16(ag, 128 - persistence), vmulq_n_u16(bg, persistence)), 7));\n      const uint16x8_t blue = vmaxq_u16(ab, vshrq_n_u16(vaddq_u16(vmulq_n_u16(ab, 128 - persistence), vmulq_n_u16(bb, persistence)), 7));\n      const uint16x8_t result = vorrq_u16(vorrq_u16(vshlq_n_u16(r, 11), vshlq_n_u16(g, 5)), blue);\n      vst1q_u16(curr + i, result);\n      vst1q_u16(prev + i, result);\n   }\n   return i;\n#else\n   (void)curr; (void)prev; (void)count; (void)persistence;\n   return 0;\n#endif\n}\n\n#define BLEND_FRAMES_GHOST(persistence)                                                               \\\n{                                                                                                     \\\n   uint16_t *curr = video_buffer;                                                                     \\\n   uint16_t *prev = video_buffer_prev;                                                                \\\n   size_t x, y;                                                                                       \\\n                                                                                                      \\\n   for (y = 0; y < A5200_VIDEO_HEIGHT; y++)                                                           \\\n   {                                                                                                  \\\n      x = ambient_a5200_ghost(curr, prev, A5200_VIDEO_WIDTH, persistence);                          \\\n      curr += x; prev += x;                                                                         \\\n      for (; x < A5200_VIDEO_WIDTH; x++)                                                            \\\n      {                                                                                               \\\n         /* Get colours from current + previous frames */                                             \\\n         uint16_t color_curr = *(curr);                                                               \\\n         uint16_t color_prev = *(prev);                                                               \\\n                                                                                                      \\\n         /* Unpack colours */                                                                         \\\n         uint16_t r_curr     = (color_curr >> 11) & 0x1F;                                             \\\n         uint16_t g_curr     = (color_curr >>  5) & 0x3F;                                             \\\n         uint16_t b_curr     = (color_curr      ) & 0x1F;                                             \\\n                                                                                                      \\\n         uint16_t r_prev     = (color_prev >> 11) & 0x1F;                                             \\\n         uint16_t g_prev     = (color_prev >>  5) & 0x3F;                                             \\\n         uint16_t b_prev     = (color_prev      ) & 0x1F;                                             \\\n                                                                                                      \\\n         /* Mix colors */                                                                             \\\n         uint16_t r_mix      = ((r_curr * (128 - persistence)) + (r_prev * persistence)) >> 7;       \\\n         uint16_t g_mix      = ((g_curr * (128 - persistence)) + (g_prev * persistence)) >> 7;       \\\n         uint16_t b_mix      = ((b_curr * (128 - persistence)) + (b_prev * persistence)) >> 7;       \\\n                                                                                                      \\\n         /* Output colour is the maximum of the input                                                 \\\n          * and decayed values */                                                                     \\\n         uint16_t r_out      = (r_mix > r_curr) ? r_mix : r_curr;                                     \\\n         uint16_t g_out      = (g_mix > g_curr) ? g_mix : g_curr;                                     \\\n         uint16_t b_out      = (b_mix > b_curr) ? b_mix : b_curr;                                     \\\n         uint16_t color_out  = r_out << 11 | g_out << 5 | b_out;                                      \\\n                                                                                                      \\\n         /* Assign colour and store for next frame */                                                 \\\n         *(prev++)           = color_out;                                                             \\\n         *(curr++)           = color_out;                                                             \\\n      }                                                                                               \\\n   }                                                                                                  \\\n}"
      ]
  ],
  "citra2018": [
    [
      "src/audio_core/libretro_sink.cpp",
      "    std::vector<s16> buffer(frames * 2);\n\n    this->impl->cb(buffer.data(), buffer.size() / 2);\n\n    LibRetro::SubmitAudio(buffer.data(), buffer.size() / 2);",
      "    // Typical submissions fit on the stack. Preserve the zero-filled buffer\n    // and allocate only for exceptional block sizes; no shared scratch state.\n    s16 local[2048];\n    if (frames <= 1024) {\n        std::fill_n(local, frames * 2, s16{0});\n        this->impl->cb(local, frames);\n        LibRetro::SubmitAudio(local, frames);\n    } else {\n        std::vector<s16> buffer(frames * 2);\n        this->impl->cb(buffer.data(), frames);\n        LibRetro::SubmitAudio(buffer.data(), frames);\n    }"
    ],
    [
      "src/audio_core/libretro_sink.cpp",
      "#include <list>",
      "#include <algorithm>\n#include <list>"
    ],
    [
      "src/video_core/renderer_opengl/gl_shader_util.cpp",
      "// Copyright 2014 Citra Emulator Project\n// Licensed under GPLv2 or any later version\n// Refer to the license.txt file included.\n\n#include <vector>\n#include <glad/glad.h>\n#include \"common/assert.h\"\n#include \"common/logging/log.h\"\n#include \"video_core/renderer_opengl/gl_shader_util.h\"\n\nnamespace GLShader {\n\nGLuint LoadShader(const char* source, GLenum type) {\n    const char* debug_type;\n    switch (type) {\n    case GL_VERTEX_SHADER:\n        debug_type = \"vertex\";\n        break;\n    case GL_GEOMETRY_SHADER:\n        debug_type = \"geometry\";\n        break;\n    case GL_FRAGMENT_SHADER:\n        debug_type = \"fragment\";\n        break;\n    default:\n        UNREACHABLE();\n    }\n\n    GLuint shader_id = glCreateShader(type);\n    glShaderSource(shader_id, 1, &source, nullptr);\n    LOG_DEBUG(Render_OpenGL, \"Compiling {} shader...\", debug_type);\n    glCompileShader(shader_id);\n\n    GLint result = GL_FALSE;\n    GLint info_log_length;\n    glGetShaderiv(shader_id, GL_COMPILE_STATUS, &result);\n    glGetShaderiv(shader_id, GL_INFO_LOG_LENGTH, &info_log_length);\n\n    if (info_log_length > 1) {\n        std::vector<char> shader_error(info_log_length);\n        glGetShaderInfoLog(shader_id, info_log_length, nullptr, &shader_error[0]);\n        if (result == GL_TRUE) {\n            LOG_DEBUG(Render_OpenGL, \"{}\", &shader_error[0]);\n        } else {\n            LOG_ERROR(Render_OpenGL, \"Error compiling {} shader:\\n{}\", debug_type,\n                      &shader_error[0]);\n            LOG_ERROR(Render_OpenGL, \"Shader source code:\\n{}\", source);\n        }\n    }\n    return shader_id;\n}\n\nGLuint LoadProgram(bool separable_program, const std::vector<GLuint>& shaders) {\n    // Link the program\n    LOG_DEBUG(Render_OpenGL, \"Linking program...\");\n\n    GLuint program_id = glCreateProgram();\n\n    for (GLuint shader : shaders) {\n        if (shader != 0) {\n            glAttachShader(program_id, shader);\n        }\n    }\n\n    if (separable_program) {\n        glProgramParameteri(program_id, GL_PROGRAM_SEPARABLE, GL_TRUE);\n    }\n\n    glLinkProgram(program_id);\n\n    // Check the program\n    GLint result = GL_FALSE;\n    GLint info_log_length;\n    glGetProgramiv(program_id, GL_LINK_STATUS, &result);\n    glGetProgramiv(program_id, GL_INFO_LOG_LENGTH, &info_log_length);\n\n    if (info_log_length > 1) {\n        std::vector<char> program_error(info_log_length);\n        glGetProgramInfoLog(program_id, info_log_length, nullptr, &program_error[0]);\n        if (result == GL_TRUE) {\n            LOG_DEBUG(Render_OpenGL, \"{}\", &program_error[0]);\n        } else {\n            LOG_ERROR(Render_OpenGL, \"Error linking shader:\\n{}\", &program_error[0]);\n        }\n    }\n\n    ASSERT_MSG(result == GL_TRUE, \"Shader not linked\");\n\n    for (GLuint shader : shaders) {\n        if (shader != 0) {\n            glDetachShader(program_id, shader);\n        }\n    }\n\n    return program_id;\n}\n\n} // namespace GLShader\n",
      "// Copyright 2014 Citra Emulator Project\n// Licensed under GPLv2 or any later version\n// Refer to the license.txt file included.\n\n#include <vector>\n#include <glad/glad.h>\n#ifdef __ANDROID__\n#include <cstdint>\n#include <cstdio>\n#include <cstdlib>\n#include <string>\n#include <unistd.h>\n#include \"common/file_util.h\"\n#endif\n#include \"common/assert.h\"\n#include \"common/logging/log.h\"\n#include \"video_core/renderer_opengl/gl_shader_util.h\"\n\nnamespace GLShader {\n\nstatic GLuint CreateShaderSource(const char* source, GLenum type) {\n    GLuint shader_id = glCreateShader(type);\n    glShaderSource(shader_id, 1, &source, nullptr);\n    return shader_id;\n}\n\nstatic void CompileShader(GLuint shader_id, const char* source, GLenum type) {\n    const char* debug_type;\n    switch (type) {\n    case GL_VERTEX_SHADER:\n        debug_type = \"vertex\";\n        break;\n    case GL_GEOMETRY_SHADER:\n        debug_type = \"geometry\";\n        break;\n    case GL_FRAGMENT_SHADER:\n        debug_type = \"fragment\";\n        break;\n    default:\n        UNREACHABLE();\n    }\n\n    LOG_DEBUG(Render_OpenGL, \"Compiling {} shader...\", debug_type);\n    glCompileShader(shader_id);\n\n    GLint result = GL_FALSE;\n    GLint info_log_length;\n    glGetShaderiv(shader_id, GL_COMPILE_STATUS, &result);\n    glGetShaderiv(shader_id, GL_INFO_LOG_LENGTH, &info_log_length);\n\n    if (info_log_length > 1) {\n        std::vector<char> shader_error(info_log_length);\n        glGetShaderInfoLog(shader_id, info_log_length, nullptr, &shader_error[0]);\n        if (result == GL_TRUE) {\n            LOG_DEBUG(Render_OpenGL, \"{}\", &shader_error[0]);\n        } else {\n            LOG_ERROR(Render_OpenGL, \"Error compiling {} shader:\\n{}\", debug_type,\n                      &shader_error[0]);\n            LOG_ERROR(Render_OpenGL, \"Shader source code:\\n{}\", source);\n        }\n    }\n}\n\nGLuint LoadShader(const char* source, GLenum type) {\n    GLuint shader_id = CreateShaderSource(source, type);\n    CompileShader(shader_id, source, type);\n    return shader_id;\n}\n\n#ifdef __ANDROID__\nnamespace {\n// Bound cache size (128 slots, each at most 1 MiB) even for a game emitting\n// unbounded shader variants. Exact keys are checked, so slot collisions miss.\nconstexpr size_t AmbientCacheLimit = 1024 * 1024;\nconstexpr unsigned AmbientCacheSlots = 128;\n\nuint64_t AmbientHash(const char* bytes, size_t count) {\n    uint64_t hash = 14695981039346656037ull;\n    for (size_t i = 0; i < count; ++i) {\n        hash ^= static_cast<unsigned char>(bytes[i]);\n        hash *= 1099511628211ull;\n    }\n    return hash;\n}\n\nbool AmbientProgramCacheKey(bool separable, const std::vector<GLuint>& shaders, std::string& key) {\n    if (!glGetProgramBinary || !glProgramBinary || !glGetShaderSource || !glProgramParameteri)\n        return false;\n    GLint formats = 0;\n    glGetIntegerv(GL_NUM_PROGRAM_BINARY_FORMATS, &formats);\n    if (formats <= 0)\n        return false;\n    key = \"ambient-citra-program-v1:\";\n    key += separable ? '1' : '0';\n    auto append = [&](const char* bytes, size_t count) {\n        if (count > AmbientCacheLimit || key.size() > AmbientCacheLimit - count ||\n            key.size() + count > AmbientCacheLimit - 32)\n            return false;\n        key += std::to_string(count);\n        key += ':';\n        key.append(bytes, count);\n        return true;\n    };\n    for (GLenum field : {GL_VENDOR, GL_RENDERER, GL_VERSION, GL_SHADING_LANGUAGE_VERSION}) {\n        const auto* value = reinterpret_cast<const char*>(glGetString(field));\n        if (!value || !append(value, std::char_traits<char>::length(value)))\n            return false;\n    }\n    for (GLuint shader : shaders) {\n        if (!shader)\n            continue;\n        GLint length = 0, type = 0;\n        glGetShaderiv(shader, GL_SHADER_SOURCE_LENGTH, &length);\n        glGetShaderiv(shader, GL_SHADER_TYPE, &type);\n        if (length <= 1 || static_cast<size_t>(length) > AmbientCacheLimit)\n            return false;\n        std::string source(static_cast<size_t>(length), '\\0');\n        GLsizei written = 0;\n        glGetShaderSource(shader, length, &written, &source[0]);\n        if (written <= 0 || written >= length)\n            return false;\n        if (!append(reinterpret_cast<const char*>(&type), sizeof(type)) ||\n            !append(source.data(), static_cast<size_t>(written)))\n            return false;\n    }\n    return !shaders.empty();\n}\n\nstd::string AmbientProgramCachePath(const std::string& key) {\n    const auto& base = FileUtil::GetUserPath(FileUtil::UserPath::CacheDir);\n    if (base.empty() || base.front() != '/')\n        return {};\n    const auto dir = base + \"ambient-gl-program-v1/\";\n    if (!FileUtil::CreateFullPath(dir))\n        return {};\n    return dir + std::to_string(AmbientHash(key.data(), key.size()) % AmbientCacheSlots) + \".bin\";\n}\n\nbool AmbientLoadProgram(GLuint program, const std::string& path, const std::string& key) {\n    FileUtil::IOFile file(path, \"rb\");\n    if (!file.IsOpen() || file.GetSize() > AmbientCacheLimit || file.GetSize() < 24)\n        return false;\n    uint32_t header[4] = {};\n    uint64_t checksum = 0;\n    if (file.ReadArray(header, 4) != 4 || file.ReadArray(&checksum, 1) != 1 ||\n        header[0] != 0x41474331u || header[1] != key.size() || !header[2] ||\n        uint64_t(header[1]) + header[2] + 24 != file.GetSize())\n        return false;\n    std::string stored(key.size(), '\\0');\n    std::vector<char> binary(header[2]);\n    if (file.ReadArray(&stored[0], stored.size()) != stored.size() || stored != key ||\n        file.ReadArray(binary.data(), binary.size()) != binary.size() ||\n        AmbientHash(binary.data(), binary.size()) != checksum)\n        return false;\n    GLint formats_count = 0;\n    glGetIntegerv(GL_NUM_PROGRAM_BINARY_FORMATS, &formats_count);\n    if (formats_count <= 0 || formats_count > 256)\n        return false;\n    std::vector<GLint> formats(static_cast<size_t>(formats_count));\n    glGetIntegerv(GL_PROGRAM_BINARY_FORMATS, formats.data());\n    bool supported = false;\n    for (GLint format : formats)\n        supported |= static_cast<uint32_t>(format) == header[3];\n    if (!supported)\n        return false;\n    glProgramBinary(program, header[3], binary.data(), static_cast<GLsizei>(binary.size()));\n    GLint linked = GL_FALSE;\n    glGetProgramiv(program, GL_LINK_STATUS, &linked);\n    return linked == GL_TRUE;\n}\n\nvoid AmbientStoreProgram(GLuint program, const std::string& path, const std::string& key) {\n    GLint length = 0;\n    glGetProgramiv(program, GL_PROGRAM_BINARY_LENGTH, &length);\n    if (length <= 0 || uint64_t(length) + key.size() + 24 > AmbientCacheLimit)\n        return;\n    std::vector<char> binary(static_cast<size_t>(length));\n    GLsizei written = 0;\n    GLenum format = 0;\n    glGetProgramBinary(program, length, &written, &format, binary.data());\n    if (written <= 0 || written > length)\n        return;\n    const uint32_t header[] = {0x41474331u, static_cast<uint32_t>(key.size()),\n                               static_cast<uint32_t>(written), static_cast<uint32_t>(format)};\n    const uint64_t checksum = AmbientHash(binary.data(), static_cast<size_t>(written));\n    // Unique temporary file + atomic rename: interrupted writes are never cache hits.\n    std::string temp = path + \".tmp.XXXXXX\";\n    int fd = mkstemp(&temp[0]);\n    if (fd < 0)\n        return;\n    FILE* file = fdopen(fd, \"wb\");\n    if (!file) {\n        close(fd);\n        unlink(temp.c_str());\n        return;\n    }\n    const bool ok = fwrite(header, sizeof(header), 1, file) == 1 &&\n                    fwrite(&checksum, sizeof(checksum), 1, file) == 1 &&\n                    fwrite(key.data(), 1, key.size(), file) == key.size() &&\n                    fwrite(binary.data(), 1, static_cast<size_t>(written), file) == static_cast<size_t>(written);\n    const bool closed = fclose(file) == 0;\n    if (ok && closed)\n        rename(temp.c_str(), path.c_str());\n    unlink(temp.c_str());\n}\n} // namespace\n#endif\n\nstatic GLuint LoadProgramInternal(bool separable_program, const std::vector<GLuint>& shaders,\n                                  bool compile_sources) {\n    // Link the program\n    LOG_DEBUG(Render_OpenGL, \"Linking program...\");\n\n    GLuint program_id = glCreateProgram();\n#ifdef __ANDROID__\n    std::string key, cache_path;\n    if (AmbientProgramCacheKey(separable_program, shaders, key))\n        cache_path = AmbientProgramCachePath(key);\n    if (!cache_path.empty()) {\n        if (separable_program)\n            glProgramParameteri(program_id, GL_PROGRAM_SEPARABLE, GL_TRUE);\n        if (AmbientLoadProgram(program_id, cache_path, key))\n            return program_id;\n        // A rejected driver binary may leave partial state. Recreate before linking.\n        glDeleteProgram(program_id);\n        program_id = glCreateProgram();\n        glProgramParameteri(program_id, GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL_TRUE);\n    }\n#endif\n\n    for (GLuint shader : shaders) {\n        if (shader != 0) {\n            if (compile_sources) {\n                GLint type = 0, length = 0;\n                glGetShaderiv(shader, GL_SHADER_TYPE, &type);\n                glGetShaderiv(shader, GL_SHADER_SOURCE_LENGTH, &length);\n                std::vector<char> source(length > 0 ? length : 1, '\\0');\n                glGetShaderSource(shader, static_cast<GLsizei>(source.size()), nullptr, source.data());\n                CompileShader(shader, source.data(), static_cast<GLenum>(type));\n            }\n            glAttachShader(program_id, shader);\n        }\n    }\n\n    if (separable_program) {\n        glProgramParameteri(program_id, GL_PROGRAM_SEPARABLE, GL_TRUE);\n    }\n\n    glLinkProgram(program_id);\n\n    // Check the program\n    GLint result = GL_FALSE;\n    GLint info_log_length;\n    glGetProgramiv(program_id, GL_LINK_STATUS, &result);\n    glGetProgramiv(program_id, GL_INFO_LOG_LENGTH, &info_log_length);\n\n    if (info_log_length > 1) {\n        std::vector<char> program_error(info_log_length);\n        glGetProgramInfoLog(program_id, info_log_length, nullptr, &program_error[0]);\n        if (result == GL_TRUE) {\n            LOG_DEBUG(Render_OpenGL, \"{}\", &program_error[0]);\n        } else {\n            LOG_ERROR(Render_OpenGL, \"Error linking shader:\\n{}\", &program_error[0]);\n        }\n    }\n\n    ASSERT_MSG(result == GL_TRUE, \"Shader not linked\");\n#ifdef __ANDROID__\n    if (result == GL_TRUE && !cache_path.empty())\n        AmbientStoreProgram(program_id, cache_path, key);\n#endif\n\n    for (GLuint shader : shaders) {\n        if (shader != 0) {\n            glDetachShader(program_id, shader);\n        }\n    }\n\n    return program_id;\n}\n\nGLuint LoadProgram(bool separable_program, const std::vector<GLuint>& shaders) {\n    return LoadProgramInternal(separable_program, shaders, false);\n}\n\nGLuint LoadProgramFromSources(bool separable_program,\n                              const std::vector<std::pair<GLenum, const char*>>& sources) {\n    std::vector<GLuint> shaders;\n    shaders.reserve(sources.size());\n    for (const auto& source : sources)\n        if (source.second)\n            shaders.push_back(CreateShaderSource(source.second, source.first));\n    // Shader objects carry exact source and type but have not been compiled.\n    // On a validated binary cache hit, neither shader compile nor link runs.\n    GLuint program = LoadProgramInternal(separable_program, shaders, true);\n    for (GLuint shader : shaders)\n        glDeleteShader(shader);\n    return program;\n}\n\n} // namespace GLShader\n"
    ],
    [
      "src/video_core/renderer_opengl/gl_shader_util.h",
      "#include <vector>",
      "#include <vector>\n#include <utility>"
    ],
    [
      "src/video_core/renderer_opengl/gl_shader_util.h",
      "GLuint LoadProgram(bool separable_program, const std::vector<GLuint>& shaders);",
      "GLuint LoadProgram(bool separable_program, const std::vector<GLuint>& shaders);\nGLuint LoadProgramFromSources(bool separable_program,\n                              const std::vector<std::pair<GLenum, const char*>>& sources);"
    ],
    [
      "src/video_core/renderer_opengl/gl_resource_manager.h",
      "        OGLShader vert, frag;\n        vert.Create(vert_shader, GL_VERTEX_SHADER);\n        frag.Create(frag_shader, GL_FRAGMENT_SHADER);\n        Create(false, {vert.handle, frag.handle});",
      "        if (handle != 0)\n            return;\n        handle = GLShader::LoadProgramFromSources(false, {{GL_VERTEX_SHADER, vert_shader},\n                                                         {GL_FRAGMENT_SHADER, frag_shader}});"
    ],
    [
      "src/video_core/renderer_opengl/gl_shader_manager.cpp",
      "            OGLShader shader;\n            shader.Create(source, type);\n            OGLProgram& program = boost::get<OGLProgram>(shader_or_program);\n            program.Create(true, {shader.handle});",
      "            OGLProgram& program = boost::get<OGLProgram>(shader_or_program);\n            if (program.handle == 0)\n                program.handle = GLShader::LoadProgramFromSources(true, {{type, source}});"
    ]
  ],
  "dolphin": [
    [
      "Source/Core/DolphinLibretro/Input.cpp",
      "#include <array>",
      "#include <array>\n#include <atomic>"
    ],
    [
      "Source/Core/DolphinLibretro/Input.cpp",
      "static retro_input_state_t input_cb = nullptr;",
      "static retro_input_state_t input_cb = nullptr;\nstatic std::atomic<bool> ambient_input_bitmasks{false};\n// One snapshot per port, published by Update() for the emulation thread.\n// A negative value means no snapshot, not an all-buttons-pressed mask.\nstatic std::atomic<int> ambient_joypad[8]{{-1}, {-1}, {-1}, {-1}, {-1}, {-1}, {-1}, {-1}};\nstatic void AmbientInvalidateJoypads()\n{\n  for (auto& mask : ambient_joypad)\n    mask.store(-1, std::memory_order_relaxed);\n}"
    ],
    [
      "Source/Core/DolphinLibretro/Input.cpp",
      "    ControlState GetState() const override { return input_cb(m_port, m_device, m_index, m_id); }",
      "    ControlState GetState() const override\n    {\n      if (m_device == RETRO_DEVICE_JOYPAD && m_index == 0 && m_id < 16 && m_port < 8)\n      {\n        const int mask = ambient_joypad[m_port].load(std::memory_order_relaxed);\n        if (mask >= 0)\n          return (mask >> m_id) & 1;\n      }\n      return input_cb(m_port, m_device, m_index, m_id);\n    }"
    ],
    [
      "Source/Core/DolphinLibretro/Input.cpp",
      "void Init(const WindowSystemInfo& wsi)\n{",
      "void Init(const WindowSystemInfo& wsi)\n{\n  AmbientInvalidateJoypads();\n  ambient_input_bitmasks = environ_cb && environ_cb(RETRO_ENVIRONMENT_GET_INPUT_BITMASKS, nullptr);"
    ],
    [
      "Source/Core/DolphinLibretro/Input.cpp",
      "void Shutdown()\n{",
      "void Shutdown()\n{\n  ambient_input_bitmasks.store(false, std::memory_order_relaxed);\n  AmbientInvalidateJoypads();"
    ],
    [
      "Source/Core/DolphinLibretro/Input.cpp",
      "#endif\n\n  for (int i = 0; i < port_max; ++i)\n  {\n    UpdateAccelerometer(i);",
      "#endif\n\n  if (ambient_input_bitmasks && input_cb)\n  {\n    for (int i = 0; i < 8; ++i)\n      ambient_joypad[i].store(i < port_max ? static_cast<uint16_t>(input_cb(i, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK)) : -1,\n                             std::memory_order_relaxed);\n  }\n  else\n    AmbientInvalidateJoypads();\n\n  for (int i = 0; i < port_max; ++i)\n  {\n    UpdateAccelerometer(i);"
    ],
    [
      "Source/Core/VideoCommon/VideoConfig.cpp",
      "#include <optional>",
      "#include <optional>\n#ifdef __ANDROID__\n#include <sched.h>\n#endif"
    ],
    [
      "Source/Core/VideoCommon/VideoConfig.cpp",
      "static u32 GetNumAutoShaderCompilerThreads()\n{",
      "static int AmbientEffectiveShaderCores()\n{\n  int cores = std::max(1, static_cast<int>(cpu_info.num_cores));\n#ifdef __ANDROID__\n  cpu_set_t available;\n  CPU_ZERO(&available);\n  if (sched_getaffinity(0, sizeof(available), &available) == 0)\n  {\n    const int count = CPU_COUNT(&available);\n    if (count > 0)\n      cores = std::min(cores, count);\n  }\n#endif\n  return cores;\n}\n\nstatic u32 GetNumAutoShaderCompilerThreads()\n{"
    ],
    [
      "Source/Core/VideoCommon/VideoConfig.cpp",
      "std::clamp(cpu_info.num_cores - 3, 1, 4)",
      "std::clamp(AmbientEffectiveShaderCores() - 3, 1, 4)"
    ],
    [
      "Source/Core/VideoCommon/VideoConfig.cpp",
      "std::max(cpu_info.num_cores - 2, 1)",
      "std::max(AmbientEffectiveShaderCores() - 2, 1)"
    ],
    [
      "Source/Core/VideoCommon/AsyncShaderCompiler.cpp",
      "    m_worker_thread_wake.wait(pending_lock);",
      "    // Work may have been queued before a newly started worker reached wait.\n    m_worker_thread_wake.wait(pending_lock, [this] {\n      return m_exit_flag.IsSet() || !m_pending_work.empty();\n    });"
    ],
    [
      "Source/Core/VideoBackends/Vulkan/VKTexture.cpp",
      "  const u32 source_pitch = CalculateStrideForFormat(m_config.format, row_length);\n  const u32 upload_size = source_pitch * num_rows;",
      "  const u32 source_pitch = CalculateStrideForFormat(m_config.format, row_length);\n  const u32 copy_pitch = CalculateStrideForFormat(m_config.format, width);\n  // Pack only meaningful compressed/uncompressed blocks, not source row padding.\n  const u64 required = static_cast<u64>(source_pitch) * (num_rows - 1) + copy_pitch;\n  const u64 packed = static_cast<u64>(copy_pitch) * num_rows;\n  if (!buffer || !num_rows || row_length < width || !copy_pitch || source_pitch < copy_pitch || required > buffer_size || packed > 0xffffffffu)\n    return;\n  const u32 upload_size = static_cast<u32>(packed);\n  const auto copy_rows = [&](u8* destination) {\n    if (source_pitch == copy_pitch)\n      std::memcpy(destination, buffer, upload_size);\n    else\n      for (u32 row = 0; row < num_rows; ++row)\n        std::memcpy(destination + static_cast<size_t>(row) * copy_pitch,\n                    buffer + static_cast<size_t>(row) * source_pitch, copy_pitch);\n  };"
    ],
    [
      "Source/Core/VideoBackends/Vulkan/VKTexture.cpp",
      "      if (!stream_buffer->ReserveMemory(upload_size, upload_alignment))\n        PanicAlertFmt(\"Failed to allocate space in texture upload buffer\");",
      "      if (!stream_buffer->ReserveMemory(upload_size, upload_alignment))\n      {\n        PanicAlertFmt(\"Failed to allocate space in texture upload buffer\");\n        return;\n      }"
    ],
    [
      "Source/Core/VideoBackends/Vulkan/VKTexture.cpp",
      "    std::memcpy(stream_buffer->GetCurrentHostPointer(), buffer, upload_size);",
      "    copy_rows(stream_buffer->GetCurrentHostPointer());"
    ],
    [
      "Source/Core/VideoBackends/Vulkan/VKTexture.cpp",
      "    temp_buffer->Write(0, buffer, upload_size, true);\n    temp_buffer->Unmap();",
      "    copy_rows(reinterpret_cast<u8*>(temp_buffer->GetMapPointer()));\n    temp_buffer->FlushCPUCache(0, upload_size);\n    temp_buffer->Unmap();"
    ],
    [
      "Source/Core/VideoBackends/Vulkan/VKTexture.cpp",
      "      row_length,                                    // uint32_t                 bufferRowLength",
      "      0,                                             // tightly packed bufferRowLength"
    ],
    [
      "Source/Core/VideoCommon/AsyncShaderCompiler.h",
      "  std::condition_variable m_worker_thread_wake;",
      "  std::condition_variable m_worker_thread_wake;\n  std::condition_variable ambient_work_completed;"
    ],
    [
      "Source/Core/VideoCommon/AsyncShaderCompiler.cpp",
      "  // Wait a second before opening a progress dialog.\n  // This way, if the operation completes quickly, we don't annoy the user.\n  constexpr u32 CHECK_INTERVAL_MS = 1000 / 30;\n  constexpr auto CHECK_INTERVAL = std::chrono::milliseconds(CHECK_INTERVAL_MS);\n  for (u32 i = 0; i < (1000 / CHECK_INTERVAL_MS); i++)\n  {\n    std::this_thread::sleep_for(std::chrono::milliseconds(CHECK_INTERVAL));\n    if (!HasPendingWork())\n      return true;\n  }",
      "  // Wake immediately when the last queued/active shader finishes.\n  // Keep the original one-second delay before showing progress.\n  constexpr auto CHECK_INTERVAL = std::chrono::milliseconds(1000 / 30);\n  {\n    std::unique_lock lock(m_pending_work_lock);\n    if (ambient_work_completed.wait_for(lock, std::chrono::seconds(1), [this] {\n          return m_pending_work.empty() && m_busy_workers.load() == 0;\n        }))\n      return true;\n  }"
    ],
    [
      "Source/Core/VideoCommon/AsyncShaderCompiler.cpp",
      "      remaining_items = m_pending_work.size();",
      "      remaining_items = m_pending_work.size() + m_busy_workers.load();"
    ],
    [
      "Source/Core/VideoCommon/AsyncShaderCompiler.cpp",
      "    progress_callback(total_items - remaining_items, total_items);\n    std::this_thread::sleep_for(CHECK_INTERVAL);",
      "    progress_callback(total_items > remaining_items ? total_items - remaining_items : 0, total_items);\n    std::unique_lock lock(m_pending_work_lock);\n    ambient_work_completed.wait_for(lock, CHECK_INTERVAL, [this] {\n      return m_pending_work.empty() && m_busy_workers.load() == 0;\n    });"
    ],
    [
      "Source/Core/VideoCommon/AsyncShaderCompiler.cpp",
      "      pending_lock.lock();\n      m_busy_workers--;",
      "      pending_lock.lock();\n      m_busy_workers--;\n      if (m_pending_work.empty() && m_busy_workers.load() == 0)\n        ambient_work_completed.notify_all();"
    ],
    [
      "Source/Core/VideoCommon/AsyncShaderCompiler.cpp",
      "    m_pending_work.clear();",
      "    m_pending_work.clear();\n    if (m_busy_workers.load() == 0)\n      ambient_work_completed.notify_all();"
    ],
    [
      "Source/Core/VideoBackends/Vulkan/VKTexture.cpp",
      "  // Can't copy data larger than the texture extents.\n  width = std::max(1u, std::min(width, GetWidth() >> level));",
      "  if (!buffer || !width || !height || level >= m_config.levels ||\n      level >= 32 || layer >= m_config.layers)\n    return;\n  // Can't copy data larger than the texture extents.\n  width = std::max(1u, std::min(width, GetWidth() >> level));"
    ],
    [
      "Source/Core/VideoBackends/Vulkan/VKTexture.cpp",
      "  TransitionToLayout(g_command_buffer_mgr->GetCurrentInitCommandBuffer(),\n                     VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);\n\n  // For unaligned textures,",
      "  // Defer the image transition until upload allocation and validation succeed.\n\n  // For unaligned textures,"
    ],
    [
      "Source/Core/VideoBackends/Vulkan/VKTexture.cpp",
      "  // Copy from the streaming buffer to the actual image.\n  VkBufferImageCopy image_copy = {",
      "  TransitionToLayout(g_command_buffer_mgr->GetCurrentInitCommandBuffer(),\n                     VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);\n  // Copy from the streaming buffer to the actual image.\n  VkBufferImageCopy image_copy = {"
    ]
  ],
  "flycast": [
    [
      "shell/libretro/audiostream.cpp",
      "#include <vector>\r\n#include <mutex>",
      "#include <array>\r\n#include <atomic>\r\n#include <limits>\r\n#include <mutex>"
    ],
    [
      "shell/libretro/audiostream.cpp",
      "static std::mutex audio_buffer_mutex;\r\nstatic std::vector<int16_t> audio_buffer;\r\nstatic size_t audio_buffer_idx;\r\nstatic size_t audio_batch_frames_max;\r\nstatic bool drop_samples = true;\r\n\r\nstatic int16_t *audio_out_buffer = nullptr;\r\n",
      "// AICA is the sole producer and retro_run is the sole consumer. Use\r\n// monotonic frame counters and a power-of-two ring so wrap is well-defined.\r\nstatic constexpr uint32_t audio_ring_capacity = 32768;\r\nstatic constexpr uint32_t audio_frame_limit = (44100 / 25) * 10;\r\nstatic std::array<int16_t, audio_ring_capacity * 2> audio_ring;\r\nstatic std::atomic<uint32_t> audio_write_pos{0};\r\nstatic std::atomic<uint32_t> audio_read_pos{0};\r\nstatic std::atomic<bool> audio_enabled{false};\r\nstatic std::atomic<bool> audio_overflow{false};\r\n// Exceptional overflow/flush synchronization; ordinary SPSC writes remain lock-free.\r\nstatic std::mutex audio_overflow_mutex;\r\nstatic size_t audio_batch_frames_max;"
    ],
    [
      "shell/libretro/audiostream.cpp",
      "void retro_audio_init(void)\r\n{\r\n\tconst std::lock_guard<std::mutex> lock(audio_buffer_mutex);\r\n\r\n\t/* Worst case is 25 fps content with an audio sample rate\r\n\t * of 44.1 kHz -> 1764 stereo samples\r\n\t * But flycast can stop rendering for arbitrary lengths of\r\n\t * time, leading to multiple 'frames' worth of audio being\r\n\t * uploaded in retro_run(). We therefore require some leniency,\r\n\t * but must limit the total number of samples that can be\r\n\t * uploaded since the libretro frontend can 'hang' if too\r\n\t * many samples are sent during a single call of retro_run().\r\n\t * We therefore (arbitrarily) choose to allow up to 10 frames\r\n\t * worth of 'worst case' stereo samples... */\r\n\tsize_t audio_buffer_size = (44100 / 25) * 2 * 10;\r\n\r\n\taudio_buffer.resize(audio_buffer_size);\r\n\taudio_buffer_idx = 0;\r\n\taudio_batch_frames_max = std::numeric_limits<size_t>::max();\r\n\r\n\taudio_out_buffer = (int16_t*)malloc(audio_buffer_size * sizeof(int16_t));\r\n\r\n\tdrop_samples = false;\r\n\r\n\taudio_samples_per_frame_avg = 0.0f;\r\n\tvsync_swap_interval_last = 1;\r\n\tvsync_swap_interval_conter = 0;\r\n}\r\n\r\nvoid retro_audio_deinit(void)\r\n{\r\n\tconst std::lock_guard<std::mutex> lock(audio_buffer_mutex);\r\n\r\n\taudio_buffer.clear();\r\n\taudio_buffer_idx = 0;\r\n\r\n\tif (audio_out_buffer != nullptr)\r\n\t\tfree(audio_out_buffer);\r\n\r\n\taudio_out_buffer = nullptr;\r\n\r\n\tdrop_samples = true;\r\n\r\n\taudio_samples_per_frame_avg = 0.0f;\r\n\tvsync_swap_interval_last = 1;\r\n\tvsync_swap_interval_conter = 0;\r\n}\r\n\r\nvoid retro_audio_flush_buffer(void)\r\n{\r\n\tconst std::lock_guard<std::mutex> lock(audio_buffer_mutex);\r\n\taudio_buffer_idx = 0;\r\n\r\n\t/* We are manually 'resetting' the audio buffer\r\n\t * -> any 'drop samples' lock can be released */\r\n\tdrop_samples = false;\r\n}\r\n\r\n",
      "void retro_audio_init(void)\r\n{\r\n\t// Libretro init/deinit occur with the emulation producer stopped.\r\n\taudio_enabled.store(false, std::memory_order_release);\r\n\taudio_read_pos.store(0, std::memory_order_relaxed);\r\n\taudio_write_pos.store(0, std::memory_order_relaxed);\r\n\taudio_overflow.store(false, std::memory_order_relaxed);\r\n\taudio_batch_frames_max = std::numeric_limits<size_t>::max();\r\n\taudio_samples_per_frame_avg = 0.0f;\r\n\tvsync_swap_interval_last = 1;\r\n\tvsync_swap_interval_conter = 0;\r\n\taudio_enabled.store(true, std::memory_order_release);\r\n}\r\n\r\nvoid retro_audio_deinit(void)\r\n{\r\n\taudio_enabled.store(false, std::memory_order_release);\r\n\taudio_samples_per_frame_avg = 0.0f;\r\n\tvsync_swap_interval_last = 1;\r\n\tvsync_swap_interval_conter = 0;\r\n}\r\n\r\nvoid retro_audio_flush_buffer(void)\r\n{\r\n\t// Serialize overflow publication with discard, but not ordinary sample writes.\r\n\tconst std::lock_guard<std::mutex> lock(audio_overflow_mutex);\r\n\taudio_read_pos.store(audio_write_pos.load(std::memory_order_acquire), std::memory_order_release);\r\n\taudio_overflow.store(false, std::memory_order_release);\r\n}\r\n\r\n"
    ],
    [
      "shell/libretro/audiostream.cpp",
      "void retro_audio_upload(void)\r\n{\r\n\taudio_buffer_mutex.lock();\r\n\r\n\tfor (size_t i = 0; i < audio_buffer_idx; i++)\r\n\t\taudio_out_buffer[i] = audio_buffer[i];\r\n\r\n\tsize_t num_frames = audio_buffer_idx >> 1;\r\n\taudio_buffer_idx = 0;\r\n\r\n\t/* Uploading audio 'resets' the audio buffer\r\n\t * -> any 'drop samples' lock can be released */\r\n\tdrop_samples = false;\r\n\r\n\taudio_buffer_mutex.unlock();\r\n\r\n",
      "void retro_audio_upload(void)\r\n{\r\n\tuint32_t read = audio_read_pos.load(std::memory_order_relaxed);\r\n\tuint32_t end;\r\n\t{\r\n\t\t// Take one coherent consumer snapshot with respect to overflow publication.\r\n\t\t// Ordinary producer samples and the frontend callback do not take this lock.\r\n\t\tconst std::lock_guard<std::mutex> lock(audio_overflow_mutex);\r\n\t\tend = audio_write_pos.load(std::memory_order_acquire);\r\n\t\tif (audio_overflow.load(std::memory_order_acquire))\r\n\t\t{\r\n\t\t\taudio_read_pos.store(end, std::memory_order_release);\r\n\t\t\taudio_overflow.store(false, std::memory_order_release);\r\n\t\t\treturn;\r\n\t\t}\r\n\t}\r\n\tsize_t num_frames = end - read;\r\n\r\n"
    ],
    [
      "shell/libretro/audiostream.cpp",
      "\tint16_t *audio_out_buffer_ptr = audio_out_buffer;\r\n\twhile (num_frames > 0)\r\n\t{\r\n\t\tsize_t frames_to_write = (num_frames > audio_batch_frames_max) ?\r\n\t\t\t\taudio_batch_frames_max : num_frames;\r\n\t\tsize_t frames_written = audio_batch_cb(audio_out_buffer_ptr,\r\n\t\t\t\tframes_to_write);\r\n\r\n\t\tif ((frames_written < frames_to_write) &&\r\n\t\t\t (frames_written > 0))\r\n\t\t\taudio_batch_frames_max = frames_written;\r\n\r\n\t\tnum_frames -= frames_to_write;\r\n\t\taudio_out_buffer_ptr += frames_to_write << 1;\r\n\t}\r\n}\r\n\r\nvoid WriteSample(s16 r, s16 l)\r\n{\r\n\tconst std::lock_guard<std::mutex> lock(audio_buffer_mutex);\r\n\r\n\tif (drop_samples)\r\n\t\treturn;\r\n\r\n\tif (audio_buffer.size() < audio_buffer_idx + 2)\r\n\t{\r\n\t\t/* Audio buffer overflow...\r\n\t\t * > Drop any existing samples\r\n\t\t * > Drop any future samples until the next\r\n\t\t *   call of retro_audio_upload() */\r\n\t\taudio_buffer_idx = 0;\r\n\t\tdrop_samples = true;\r\n\t\treturn;\r\n\t}\r\n\r\n\taudio_buffer[audio_buffer_idx++] = l;\r\n\taudio_buffer[audio_buffer_idx++] = r;\r\n}\r\n",
      "\twhile (num_frames > 0)\r\n\t{\r\n\t\tconst uint32_t index = read & (audio_ring_capacity - 1);\r\n\t\tsize_t frames_to_write = num_frames;\r\n\t\tif (frames_to_write > audio_batch_frames_max)\r\n\t\t\tframes_to_write = audio_batch_frames_max;\r\n\t\tif (frames_to_write > audio_ring_capacity - index)\r\n\t\t\tframes_to_write = audio_ring_capacity - index;\r\n\t\tconst size_t frames_written = audio_batch_cb(audio_ring.data() + index * 2, frames_to_write);\r\n\r\n\t\tif ((frames_written < frames_to_write) && (frames_written > 0))\r\n\t\t\taudio_batch_frames_max = frames_written;\r\n\r\n\t\tnum_frames -= frames_to_write;\r\n\t\tread += static_cast<uint32_t>(frames_to_write);\r\n\t\t// The callback has returned, so the producer may reuse this segment.\r\n\t\taudio_read_pos.store(read, std::memory_order_release);\r\n\t}\r\n}\r\n\r\nvoid WriteSample(s16 r, s16 l)\r\n{\r\n\tif (!audio_enabled.load(std::memory_order_acquire) ||\r\n\t    audio_overflow.load(std::memory_order_acquire))\r\n\t\treturn;\r\n\r\n\tconst uint32_t write = audio_write_pos.load(std::memory_order_relaxed);\r\n\tconst uint32_t read = audio_read_pos.load(std::memory_order_acquire);\r\n\tif (write - read >= audio_frame_limit)\r\n\t{\r\n\t\tconst std::lock_guard<std::mutex> lock(audio_overflow_mutex);\r\n\t\t// A concurrent flush may have freed space after the first read.\r\n\t\tif (write - audio_read_pos.load(std::memory_order_acquire) >= audio_frame_limit)\r\n\t\t{\r\n\t\t\taudio_overflow.store(true, std::memory_order_release);\r\n\t\t\treturn;\r\n\t\t}\r\n\t}\r\n\r\n\tconst uint32_t index = (write & (audio_ring_capacity - 1)) * 2;\r\n\taudio_ring[index] = l;\r\n\taudio_ring[index + 1] = r;\r\n\taudio_write_pos.store(write + 1, std::memory_order_release);\r\n}\r\n"
    ]
  ],
  "mednafen_saturn": [
    [
      "mednafen/ss/vdp2_render.c",
      "   const uint64_t mxor = masks[0] ^ masks[1];\n   for(; MDFN_LIKELY(x < WinPieces[piece]); x++)",
      "   const uint64_t mxor = masks[0] ^ masks[1];\n#if defined(__aarch64__)\n   const uint64x2_t vmor = vdupq_n_u64(mor);\n   const uint64x2_t vmxor = vdupq_n_u64(mxor);\n   for (; x + 2 <= WinPieces[piece]; x += 2)\n   {\n    const uint64x2_t spr = vld1q_u64(LB.spr + x);\n    const uint64x2_t sel = vreinterpretq_u64_s64(vshrq_n_s64(vreinterpretq_s64_u64(vshlq_n_u64(spr, 63 - PIX_SWBIT_SHIFT)), 63));\n    const uint64x2_t value = vld1q_u64(buf + x);\n    vst1q_u64(buf + x, vandq_u64(value, veorq_u64(vmor, vandq_u64(sel, vmxor))));\n   }\n#endif\n   for(; MDFN_LIKELY(x < WinPieces[piece]); x++)"
    ],
    [
      "jni/Android.mk",
      "FLAGS                    :=\n\ninclude $(CORE_DIR)/Makefile.common",
      "FLAGS                    :=\n\n# Match the pinned GNU Makefile's DSP-JIT configuration on ARM64.\nifeq ($(TARGET_ARCH_ABI),arm64-v8a)\n  FLAGS += -DWANT_JIT=1\nendif\n\ninclude $(CORE_DIR)/Makefile.common"
    ]
  ],
  "melondsds": [
    [
      "src/libretro/render/software.cpp",
      "    for (uint32_t y = start.y; y < end.y; y++) {\n        for (uint32_t x = start.x; x < end.x; x++) {\n            // TODO: Replace with SIMD (does GLM have a SIMD version of this?)\n            uint32_t& pixel = buffer[uvec2(x, y)];\n            pixel = (0xFFFFFF - pixel) | 0xFF000000;\n        }\n    }",
      "    // Contiguous rows let Clang vectorize the exact RGB inversion without\n    // repeating address calculations. The alpha byte remains forced to 0xff.\n    for (uint32_t y = start.y; y < end.y; y++) {\n        uint32_t* row = buffer[y];\n        for (uint32_t x = start.x; x < end.x; x++)\n            row[x] = ~row[x] | 0xFF000000u;\n    }"
    ],
    [
      "src/libretro/render/software.cpp",
      "    buffer.Clear();\n    ScreenLayout layout = screenLayout.Layout();",
      "    ScreenLayout layout = screenLayout.Layout();\n\n    // A tightly packed full-screen copy overwrites every pixel. Avoid clearing\n    // the same memory first, but preserve blank regions for all other layouts.\n    if ((layout == ScreenLayout::TopOnly || layout == ScreenLayout::BottomOnly) &&\n        LayoutSupportsDirectCopy(layout) &&\n        buffer.Width() == NDS_SCREEN_WIDTH && buffer.Height() == NDS_SCREEN_HEIGHT) {\n        const auto translation = layout == ScreenLayout::TopOnly\n            ? screenLayout.GetTopScreenTranslation() : screenLayout.GetBottomScreenTranslation();\n        if (translation.x == 0 && translation.y == 0) {\n            buffer.CopyDirect(layout == ScreenLayout::TopOnly ? topBuffer.data() : bottomBuffer.data(), translation);\n            return;\n        }\n    }\n\n    // The usual unscaled two-screen layouts can also cover the full output.\n    // Test the actual geometry, not only the layout enum: gaps, scaling and\n    // hybrid layouts must still receive a cleared background.\n    if (layout != ScreenLayout::TopOnly && layout != ScreenLayout::BottomOnly &&\n        !IsHybridLayout(layout) && !IsLargeScreenLayout(layout) &&\n        (!LayoutSupportsSecondaryScreenScale(layout) || screenLayout.SecondaryScreenScale() >= 100)) {\n        const auto top = screenLayout.GetTopScreenTranslation();\n        const auto bottom = screenLayout.GetBottomScreenTranslation();\n        const bool stacked = buffer.Width() == NDS_SCREEN_WIDTH &&\n            buffer.Height() == 2 * NDS_SCREEN_HEIGHT && top.x == 0 && bottom.x == 0 &&\n            ((top.y == 0 && bottom.y == NDS_SCREEN_HEIGHT) ||\n             (bottom.y == 0 && top.y == NDS_SCREEN_HEIGHT));\n        const bool sideBySide = !LayoutSupportsDirectCopy(layout) &&\n            buffer.Width() == 2 * NDS_SCREEN_WIDTH && buffer.Height() == NDS_SCREEN_HEIGHT &&\n            top.y == 0 && bottom.y == 0 &&\n            ((top.x == 0 && bottom.x == NDS_SCREEN_WIDTH) ||\n             (bottom.x == 0 && top.x == NDS_SCREEN_WIDTH));\n        if (stacked || sideBySide) {\n            CopyScreen(topBuffer.data(), top, layout);\n            CopyScreen(bottomBuffer.data(), bottom, layout);\n            return;\n        }\n    }\n\n    buffer.Clear();"
    ]
  ],
  "ppsspp": [
    [
      "libretro/libretro.cpp",
      "} output_audio_buffer = {NULL, 0, 0};",
      "} output_audio_buffer = {NULL, 0, 0};\n// Owned by the libretro thread between swaps; the producer never writes it.\nstatic decltype(output_audio_buffer) ambient_upload_buffer = {NULL, 0, 0};"
    ],
    [
      "libretro/libretro.cpp",
      "      output_audio_buffer.data = NULL;\n      output_audio_buffer.size = 0;\n      output_audio_buffer.capacity = 0;\n      ensure_output_audio_buffer_capacity(capacity);",
      "      free(output_audio_buffer.data);\n      output_audio_buffer = {NULL, 0, 0};\n      free(ambient_upload_buffer.data);\n      ambient_upload_buffer = {NULL, 0, 0};\n      ensure_output_audio_buffer_capacity(capacity);\n      ambient_upload_buffer.data = static_cast<int16_t*>(malloc(capacity * sizeof(int16_t)));\n      if (ambient_upload_buffer.data)\n         ambient_upload_buffer.capacity = capacity;"
    ],
    [
      "libretro/libretro.cpp",
      "      free(output_audio_buffer.data);\n      output_audio_buffer.data = NULL;\n      output_audio_buffer.size = 0;\n      output_audio_buffer.capacity = 0;",
      "      free(output_audio_buffer.data);\n      output_audio_buffer = {NULL, 0, 0};\n      free(ambient_upload_buffer.data);\n      ambient_upload_buffer = {NULL, 0, 0};"
    ],
    [
      "libretro/libretro.cpp",
      "      std::lock_guard<std::mutex> lock(output_audio_buffer_mutex);\n      if (output_audio_buffer.data && output_audio_buffer.size > 0)\n         audio_batch_cb(output_audio_buffer.data, output_audio_buffer.size / 2);\n      output_audio_buffer.size = 0;",
      "      {\n         std::lock_guard<std::mutex> lock(output_audio_buffer_mutex);\n         if (!output_audio_buffer.data || output_audio_buffer.size <= 0)\n            return;\n         auto filled = output_audio_buffer;\n         output_audio_buffer = ambient_upload_buffer;\n         ambient_upload_buffer = filled;\n         output_audio_buffer.size = 0;\n      }\n      // Do not block the emulation thread while the frontend consumes audio.\n      audio_batch_cb(ambient_upload_buffer.data, ambient_upload_buffer.size / 2);\n      ambient_upload_buffer.size = 0;"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "#include <atomic>",
      "#include <atomic>\n#ifdef __ANDROID__\n#include <sched.h>\n#endif"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "\tnumComputeThreads_ = std::min(32, numRealCores * numLogicalCoresPerCpu);\n\t// Double it for the IO blocking threads.\n\tconst int numIOThreads = std::min(32, std::max(MIN_IO_BLOCKING_THREADS, numComputeThreads_) * 2);",
      "\tconst int configured = std::max(1, std::min(32, std::min(32, std::max(1, numRealCores)) *\n\t    std::min(32, std::max(1, numLogicalCoresPerCpu))));\n\tnumComputeThreads_ = configured;\n#ifdef __ANDROID__\n\t// Keep stable worker indices for pinned tasks; adapt the width of\n\t// future parallel loops to the frontend's current Android cpuset.\n\t// Allocate stable capacity; only dispatch width follows the current affinity.\n\tbudgetRefreshFrames_ = 0;\n\tRefreshComputeBudget();\n\tconst int numIOThreads = std::min(16, std::max(MIN_IO_BLOCKING_THREADS, configured));\n#else\n\tconst int numIOThreads = std::min(32, std::max(MIN_IO_BLOCKING_THREADS, numComputeThreads_) * 2);\n\tglobal_->activeComputeThreads.store(numComputeThreads_, std::memory_order_relaxed);\n#endif"
    ],
    [
      "libretro/libretro.cpp",
      "static std::mutex output_audio_buffer_mutex;",
      "static std::mutex output_audio_buffer_mutex;\n#if defined(__ARM_NEON) || defined(__aarch64__)\n#include <arm_neon.h>\n#endif\n// All frontend lifecycle methods are serialized with retro_run. Only\n// the producer accesses output_audio_buffer on another thread.\nstatic void ambient_clear_audio()\n{\n   std::lock_guard<std::mutex> lock(output_audio_buffer_mutex);\n   output_audio_buffer.size = 0;\n}"
    ],
    [
      "libretro/libretro.cpp",
      "\tPSP_CoreParameter().graphicsContext = nullptr;\n\tpresentedDSStretch = DSStretch::Off;",
      "\tPSP_CoreParameter().graphicsContext = nullptr;\n\tambient_clear_audio();\n\tpresentedDSStretch = DSStretch::Off;"
    ],
    [
      "libretro/libretro.cpp",
      "   if (PollBootState() != BootState::Off)\n      PSP_Shutdown(true);\n\n   if (BootState::Complete != PSP_Init",
      "   if (PollBootState() != BootState::Off)\n      PSP_Shutdown(true);\n   ambient_clear_audio();\n\n   if (BootState::Complete != PSP_Init"
    ],
    [
      "libretro/libretro.cpp",
      "void System_AudioClear() {}",
      "void System_AudioClear() { ambient_clear_audio(); }"
    ],
    [
      "libretro/libretro.cpp",
      "   int32_t values = numSamples * 2; // stereo\n   if (output_audio_buffer.capacity - output_audio_buffer.size < values) {\n      if (!ensure_output_audio_buffer_capacity((int32_t)((output_audio_buffer.capacity + values) * 1.5f)))\n         return;\n   }\n\n   // Convert straight into the output buffer.\n   int16_t *dst = output_audio_buffer.data + output_audio_buffer.size;\n   for (int32_t i = 0; i < values; i++)\n      dst[i] = Clamp16(audio[i]);\n   output_audio_buffer.size += values;",
      "   // Bound exceptional backlog to one second of stereo audio. Avoid\n   // signed overflow or an enormous allocation after a stalled frontend.\n   constexpr int32_t maxValues = SAMPLERATE * 2;\n   if (numSamples > maxValues / 2)\n      return;\n   const int32_t values = numSamples * 2;\n   if (output_audio_buffer.size > maxValues - values)\n      return;\n   const int32_t required = output_audio_buffer.size + values;\n   if (output_audio_buffer.capacity < required) {\n      const int32_t grown = output_audio_buffer.capacity + output_audio_buffer.capacity / 2;\n      const int32_t capacity = std::min(maxValues, std::max(required, grown));\n      if (!ensure_output_audio_buffer_capacity(capacity))\n         return;\n   }\n\n   // Preserve the PSP core's unusual -32767 lower clamp exactly.\n   int16_t *dst = output_audio_buffer.data + output_audio_buffer.size;\n   int32_t i = 0;\n#if defined(__ARM_NEON) || defined(__aarch64__)\n   const int16x8_t lower = vdupq_n_s16(-32767);\n   for (; i + 8 <= values; i += 8) {\n      const int16x8_t packed = vcombine_s16(vqmovn_s32(vld1q_s32(audio + i)),\n                                          vqmovn_s32(vld1q_s32(audio + i + 4)));\n      vst1q_s16(dst + i, vmaxq_s16(packed, lower));\n   }\n#endif\n   for (; i < values; ++i)\n      dst[i] = Clamp16(audio[i]);\n   output_audio_buffer.size += values;"
    ],
    [
      "Common/Thread/ThreadManager.h",
      "#include <cstdint>",
      "#include <cstdint>\n#include <atomic>"
    ],
    [
      "Common/Thread/ThreadManager.h",
      "\tint GetNumLooperThreads() const;",
      "\tint GetNumLooperThreads() const;\n\t// Call from the serialized frontend frame boundary, not from workers.\n\tvoid RefreshComputeBudget();"
    ],
    [
      "Common/Thread/ThreadManager.h",
      "\tint numComputeThreads_ = 0;",
      "\tint numComputeThreads_ = 0;\n\tuint32_t budgetRefreshFrames_ = 0;"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "void ThreadManager::Init(int numRealCores, int numLogicalCoresPerCpu) {",
      "[[maybe_unused]] static int ambient_compute_width(int capacity, int available) {\n\tavailable = std::max(1, available);\n\treturn std::max(1, std::min(capacity, available - (available >= 4 ? 2 : 1)));\n}\n\nvoid ThreadManager::RefreshComputeBudget() {\n#ifdef __ANDROID__\n\tif (budgetRefreshFrames_++ % 60 != 0)\n\t\treturn;\n\tcpu_set_t available;\n\tCPU_ZERO(&available);\n\tint count = 0;\n\tif (sched_getaffinity(0, sizeof(available), &available) == 0)\n\t\tcount = CPU_COUNT(&available);\n\tconst int width = ambient_compute_width(numComputeThreads_, count > 0 ? count : numComputeThreads_);\n\tint previous;\n\t{\n\t\t// Synchronize the width change with workers claiming global tasks.\n\t\tstd::lock_guard<std::mutex> lock(global_->mutex);\n\t\tprevious = global_->activeComputeThreads.exchange(width, std::memory_order_acq_rel);\n\t}\n\tif (width != previous && global_->compute_queue_size.load() > 0) {\n\t\t// On growth wake newly eligible workers; on shrink wake the retained\n\t\t// workers in case an older notification targeted a removed worker.\n\t\tfor (int i = width > previous ? previous : 0; i < width && i < static_cast<int>(global_->threads_.size()); ++i) {\n\t\t\tauto *thread = global_->threads_[i];\n\t\t\tstd::lock_guard<std::mutex> lock(thread->mutex);\n\t\t\tthread->cond.notify_one();\n\t\t}\n\t}\n#endif\n}\n\nvoid ThreadManager::Init(int numRealCores, int numLogicalCoresPerCpu) {"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "\t\tmaxThread = numComputeThreads_;",
      "\t\tmaxThread = GetNumLooperThreads();"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "\tconst auto global_queue_size = [isCompute, &global]() -> int {\n\t\treturn isCompute ? global->compute_queue_size.load() : global->io_queue_size.load();\n\t};",
      "\tconst auto global_queue_size = [isCompute, &global, thread]() -> int {\n\t\tif (isCompute && thread->index >= global->activeComputeThreads.load(std::memory_order_acquire))\n\t\t\treturn 0; // inactive compute workers still process their pinned private tasks\n\t\treturn isCompute ? global->compute_queue_size.load() : global->io_queue_size.load();\n\t};"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "\t\t\tfor (size_t p = 0; p < TASK_PRIORITY_COUNT; ++p) {\n\t\t\t\tif (!queue[p].empty()) {",
      "\t\t\tfor (size_t p = 0; p < TASK_PRIORITY_COUNT && (!isCompute ||\n\t\t\t     thread->index < global->activeComputeThreads.load(std::memory_order_relaxed)); ++p) {\n\t\t\t\tif (!queue[p].empty()) {"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "\tstd::atomic<int> roundRobin;",
      "\tstd::atomic<uint32_t> roundRobin;\n\tstd::atomic<int> activeComputeThreads{1};"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "\t}\n\n\tint chosenIndex = global_->roundRobin++;\n\tchosenIndex = minThread + (chosenIndex % (maxThread - minThread));\n\tTaskThreadContext *&chosenThread = global_->threads_[chosenIndex];\n\n\t// Lock the thread to ensure it gets the message.\n\tstd::unique_lock<std::mutex> lock(chosenThread->mutex);\n\tchosenThread->cond.notify_one();",
      "\t\t// Choose and notify while holding the same global lock as width\n\t\t// publication. Never leave work queued for a newly inactive worker.\n\t\tif (task->Type() == TaskType::CPU_COMPUTE)\n\t\t\tmaxThread = global_->activeComputeThreads.load(std::memory_order_relaxed);\n\t\tconst uint32_t ticket = global_->roundRobin.fetch_add(1, std::memory_order_relaxed);\n\t\tconst int chosenIndex = minThread + static_cast<int>(ticket % static_cast<uint32_t>(maxThread - minThread));\n\t\tauto *chosenThread = global_->threads_[chosenIndex];\n\t\tstd::unique_lock<std::mutex> threadLock(chosenThread->mutex);\n\t\tchosenThread->cond.notify_one();\n\t}"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "\t\t\tstd::unique_lock<std::mutex> lock(thread->mutex);\n\t\t\tthread->private_queue[queueIndex].push_back(task);",
      "\t\t\tstd::unique_lock<std::mutex> lock(thread->mutex);\n\t\t\tif (thread->queue_size.load() != 0)\n\t\t\t\tcontinue;\n\t\t\tthread->private_queue[queueIndex].push_back(task);"
    ],
    [
      "Common/Thread/ThreadManager.cpp",
      "int ThreadManager::GetNumLooperThreads() const {\n\treturn numComputeThreads_;\n}",
      "int ThreadManager::GetNumLooperThreads() const {\n\treturn global_->activeComputeThreads.load(std::memory_order_acquire);\n}"
    ],
    [
      "libretro/libretro.cpp",
      "void retro_run(void) {\n   // Hold the graphics context",
      "void retro_run(void) {\n   g_threadManager.RefreshComputeBudget();\n   // Hold the graphics context"
    ]
  ],
  "prosystem": [
    [
      "core/libretro.c",
      "#include <math.h>",
      "#include <math.h>\n#if defined(__ARM_NEON) || defined(__aarch64__)\n#include <arm_neon.h>\n#endif"
    ],
    [
      "core/libretro.c",
      "      for(j = 0; j < tia_size; j++)\n         *(pokey_mix_buf++) = (*(tia_samples_buf++) + *(pokey_samples_buf++)) >> 1;",
      "      j = 0;\n#if defined(__ARM_NEON) || defined(__aarch64__)\n      for (; j + 16 <= tia_size; j += 16) {\n         vst1q_u8(pokey_mix_buf, vhaddq_u8(vld1q_u8(tia_samples_buf), vld1q_u8(pokey_samples_buf)));\n         pokey_mix_buf += 16; tia_samples_buf += 16; pokey_samples_buf += 16;\n      }\n#endif\n      for(; j < tia_size; j++)\n         *(pokey_mix_buf++) = (*(tia_samples_buf++) + *(pokey_samples_buf++)) >> 1;"
    ],
    [
      "core/libretro.c",
      "      for(i = 0; i < tia_size; i++)\n      {\n         int16_t sample_16 = (int16_t)(*(tia_samples_buf++) << 8);\n\n         *(audio_out_buf++) = sample_16;\n         *(audio_out_buf++) = sample_16;\n      }",
      "      i = 0;\n#if defined(__ARM_NEON) || defined(__aarch64__)\n      for (; i + 8 <= tia_size; i += 8) {\n         const int16x8_t samples = vreinterpretq_s16_u16(vshll_n_u8(vld1_u8(tia_samples_buf), 8));\n         int16x8x2_t stereo; stereo.val[0] = samples; stereo.val[1] = samples;\n         vst2q_s16(audio_out_buf, stereo);\n         tia_samples_buf += 8; audio_out_buf += 16;\n      }\n#endif\n      for(; i < tia_size; i++)\n      {\n         int16_t sample_16 = (int16_t)(*(tia_samples_buf++) << 8);\n         *(audio_out_buf++) = sample_16;\n         *(audio_out_buf++) = sample_16;\n      }"
    ]
  ],
  "picodrive": [
    [
      "cpu/sh2/compiler.c",
      "#define HASH_FUNC(hash_tab, addr, mask) \\\n  (hash_tab)[((addr) >> 1) & (mask)]",
      "/* Fold higher guest-PC bits into the index. The old low-bit-only hash\n * put mirrored RAM/ROM offsets and regularly spaced blocks in one bucket.\n * All insertion, removal and unresolved-link lookup sites use this macro. */\nstatic inline u32 ambient_sh2_hash(u32 addr, u32 mask)\n{\n  return ((addr >> 1) ^ (addr >> 10) ^ (addr >> 19) ^ (addr >> 28)) & mask;\n}\n#define HASH_FUNC(hash_tab, addr, mask) \\\n  (hash_tab)[ambient_sh2_hash((addr), (mask))]"
    ],
    [
      "pico/sound/mix.c",
      "#include <string.h>\n",
      "#include <string.h>\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n#include <arm_neon.h>\n#endif\n"
    ],
    [
      "pico/sound/mix.c",
      "void mix_16h_to_32(s32 *dest_buf, s16 *mp3_buf, int count)\n{\n\twhile (count--)\n\t{\n\t\t*dest_buf++ += (*mp3_buf++ * 5) >> 3;\n\t}\n}\n\nvoid mix_16h_to_32_s1(s32 *dest_buf, s16 *mp3_buf, int count)\n{\n\tcount >>= 1;\n\twhile (count--)\n\t{\n\t\t*dest_buf++ += (*mp3_buf++ * 5) >> 3;\n\t\t*dest_buf++ += (*mp3_buf++ * 5) >> 3;\n\t\tmp3_buf += 1*2;\n\t}\n}\n\nvoid mix_16h_to_32_s2(s32 *dest_buf, s16 *mp3_buf, int count)\n{\n\tcount >>= 1;\n\twhile (count--)\n\t{\n\t\t*dest_buf++ += (*mp3_buf++ * 5) >> 3;\n\t\t*dest_buf++ += (*mp3_buf++ * 5) >> 3;\n\t\tmp3_buf += 3*2;\n\t}\n}\n",
      "#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\nstatic inline void ambient_cdda_mix8(s32 *dest, int16x8_t src)\n{\n\tconst int32x4_t lo = vshrq_n_s32(vmull_n_s16(vget_low_s16(src), 5), 3);\n\tconst int32x4_t hi = vshrq_n_s32(vmull_n_s16(vget_high_s16(src), 5), 3);\n\tvst1q_s32(dest, vaddq_s32(vld1q_s32(dest), lo));\n\tvst1q_s32(dest + 4, vaddq_s32(vld1q_s32(dest + 4), hi));\n}\n#endif\n\nvoid mix_16h_to_32(s32 *dest_buf, s16 *mp3_buf, int count)\n{\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n\tfor (; count >= 8; count -= 8, dest_buf += 8, mp3_buf += 8)\n\t\tambient_cdda_mix8(dest_buf, vld1q_s16(mp3_buf));\n#endif\n\twhile (count-- > 0)\n\t\t*dest_buf++ += (*mp3_buf++ * 5) >> 3;\n}\n\nvoid mix_16h_to_32_s1(s32 *dest_buf, s16 *mp3_buf, int count)\n{\n\tif (count <= 0) return;\n\tcount >>= 1;\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n\t/* Leave the last group scalar: avoid loading skipped samples past the\n\t * last selected stereo pair if the caller provides only that pair. */\n\tfor (; count > 4; count -= 4, dest_buf += 8, mp3_buf += 16)\n\t{\n\t\tconst int16x4x4_t block = vld4_s16(mp3_buf);\n\t\tconst int16x4x2_t pairs = vzip_s16(block.val[0], block.val[1]);\n\t\tambient_cdda_mix8(dest_buf, vcombine_s16(pairs.val[0], pairs.val[1]));\n\t}\n#endif\n\twhile (count-- > 0)\n\t{\n\t\t*dest_buf++ += (mp3_buf[0] * 5) >> 3;\n\t\t*dest_buf++ += (mp3_buf[1] * 5) >> 3;\n\t\tif (count) mp3_buf += 4;\n\t}\n}\n\nvoid mix_16h_to_32_s2(s32 *dest_buf, s16 *mp3_buf, int count)\n{\n\tif (count <= 0) return;\n\tcount >>= 1;\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n\tfor (; count > 4; count -= 4, dest_buf += 8, mp3_buf += 32)\n\t{\n\t\tconst int16x8x4_t block = vld4q_s16(mp3_buf);\n\t\tconst int16x4_t l = vuzp_s16(vget_low_s16(block.val[0]), vget_high_s16(block.val[0])).val[0];\n\t\tconst int16x4_t r = vuzp_s16(vget_low_s16(block.val[1]), vget_high_s16(block.val[1])).val[0];\n\t\tconst int16x4x2_t pairs = vzip_s16(l, r);\n\t\tambient_cdda_mix8(dest_buf, vcombine_s16(pairs.val[0], pairs.val[1]));\n\t}\n#endif\n\twhile (count-- > 0)\n\t{\n\t\t*dest_buf++ += (mp3_buf[0] * 5) >> 3;\n\t\t*dest_buf++ += (mp3_buf[1] * 5) >> 3;\n\t\tif (count) mp3_buf += 8;\n\t}\n}\n"
    ],
    [
      "pico/sound/mix.c",
      "void mix_16h_to_32_resample_mono(s32 *dest_buf, s16 *cdda_buf, int count, int fac16)\n{\n\tint pos16 = 0;\n\twhile (count--) {\n\t\tint pos = 2 * (pos16>>16);\n\t\t*dest_buf   += (cdda_buf[pos  ] * 5) >> 4;\n\t\t*dest_buf++ += (cdda_buf[pos+1] * 5) >> 4;\n\t\tpos16 += fac16;\n\t}\n}\n",
      "void mix_16h_to_32_resample_mono(s32 *dest_buf, s16 *cdda_buf, int count, int fac16)\n{\n\tif (fac16 == 0x10000)\n\t{\n#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)\n\t\tfor (; count >= 8; count -= 8, dest_buf += 8, cdda_buf += 16)\n\t\t{\n\t\t\tconst int16x8x2_t p = vld2q_s16(cdda_buf);\n\t\t\tconst int32x4_t lo = vaddq_s32(vshrq_n_s32(vmull_n_s16(vget_low_s16(p.val[0]), 5), 4),\n\t\t\t\t\t\t\t\t\t\t  vshrq_n_s32(vmull_n_s16(vget_low_s16(p.val[1]), 5), 4));\n\t\t\tconst int32x4_t hi = vaddq_s32(vshrq_n_s32(vmull_n_s16(vget_high_s16(p.val[0]), 5), 4),\n\t\t\t\t\t\t\t\t\t\t  vshrq_n_s32(vmull_n_s16(vget_high_s16(p.val[1]), 5), 4));\n\t\t\tvst1q_s32(dest_buf, vaddq_s32(vld1q_s32(dest_buf), lo));\n\t\t\tvst1q_s32(dest_buf + 4, vaddq_s32(vld1q_s32(dest_buf + 4), hi));\n\t\t}\n#endif\n\t\twhile (count-- > 0)\n\t\t{\n\t\t\t*dest_buf++ += ((cdda_buf[0] * 5) >> 4) + ((cdda_buf[1] * 5) >> 4);\n\t\t\tcdda_buf += 2;\n\t\t}\n\t\treturn;\n\t}\n\tint pos16 = 0;\n\twhile (count-- > 0) {\n\t\tint pos = 2 * (pos16>>16);\n\t\t*dest_buf   += (cdda_buf[pos  ] * 5) >> 4;\n\t\t*dest_buf++ += (cdda_buf[pos+1] * 5) >> 4;\n\t\tpos16 += fac16;\n\t}\n}\n"
    ]
  ],
  "snes9x2010": [
    [
      "libretro/libretro.c",
      "\t\t\t\tfor (x = 0; x < 512; x++)\n\t\t\t\t{\n\t\t\t\t\tuint16_t a = row[2 * x];\n\t\t\t\t\tuint16_t b = row[2 * x + 1];\n\t\t\t\t\trow[x] = (uint16_t) (((a & 0xF7DE) >> 1) + ((b & 0xF7DE) >> 1) + (a & b & 0x0821));\n\t\t\t\t}",
      "\t\t\t\tx = 0;\n#if defined(HIRES_BLEND_NEON)\n\t\t\t\t/* Load 16 source pixels before the eight in-place stores.\n\t\t\t\t   Deinterleave RGB565 pairs, retaining the exact scalar rounding. */\n\t\t\t\tconst uint16x8_t mask_no_low = vdupq_n_u16(0xF7DE);\n\t\t\t\tconst uint16x8_t mask_low = vdupq_n_u16(0x0821);\n\t\t\t\tfor (; x + 8 <= 512; x += 8)\n\t\t\t\t{\n\t\t\t\t\tconst uint16x8x2_t pairs = vld2q_u16(row + 2 * x);\n\t\t\t\t\tconst uint16x8_t a = vshrq_n_u16(vandq_u16(pairs.val[0], mask_no_low), 1);\n\t\t\t\t\tconst uint16x8_t b = vshrq_n_u16(vandq_u16(pairs.val[1], mask_no_low), 1);\n\t\t\t\t\tconst uint16x8_t carry = vandq_u16(vandq_u16(pairs.val[0], pairs.val[1]), mask_low);\n\t\t\t\t\tvst1q_u16(row + x, vaddq_u16(vaddq_u16(a, b), carry));\n\t\t\t\t}\n#endif\n\t\t\t\tfor (; x < 512; x++)\n\t\t\t\t{\n\t\t\t\t\tuint16_t a = row[2 * x];\n\t\t\t\t\tuint16_t b = row[2 * x + 1];\n\t\t\t\t\trow[x] = (uint16_t) (((a & 0xF7DE) >> 1) + ((b & 0xF7DE) >> 1) + (a & b & 0x0821));\n\t\t\t\t}"
    ],
    [
      "libretro/libretro.c",
      "/* scratch must hold at least 'width' uint16_t (width <= 512 here). */\nstatic void hires_blend_row(uint16_t *row, int width, uint16_t *scratch)\n{\n\tint x;\n\n\tfor (x = 0; x < width; x++)\n\t\tscratch[x] = row[x];\n\n\tx = 1;\n\n#if defined(HIRES_BLEND_SSE2)\n\t{\n\t\tconst __m128i mask_no_low = _mm_set1_epi16((short) 0xF7DE);\n\t\tconst __m128i mask_low    = _mm_set1_epi16((short) 0x0821);\n\t\tfor (; x + 8 <= width; x += 8)\n\t\t{\n\t\t\t__m128i cur  = _mm_loadu_si128((const __m128i*)(scratch + x));\n\t\t\t__m128i prev = _mm_loadu_si128((const __m128i*)(scratch + x - 1));\n\t\t\t__m128i a    = _mm_srli_epi16(_mm_and_si128(cur,  mask_no_low), 1);\n\t\t\t__m128i b    = _mm_srli_epi16(_mm_and_si128(prev, mask_no_low), 1);\n\t\t\t__m128i carry= _mm_and_si128(_mm_and_si128(cur, prev), mask_low);\n\t\t\t_mm_storeu_si128((__m128i*)(row + x),\n\t\t\t\t_mm_add_epi16(_mm_add_epi16(a, b), carry));\n\t\t}\n\t}\n#elif defined(HIRES_BLEND_NEON)\n\t{\n\t\tconst uint16x8_t mask_no_low = vdupq_n_u16(0xF7DE);\n\t\tconst uint16x8_t mask_low    = vdupq_n_u16(0x0821);\n\t\tfor (; x + 8 <= width; x += 8)\n\t\t{\n\t\t\tuint16x8_t cur  = vld1q_u16(scratch + x);\n\t\t\tuint16x8_t prev = vld1q_u16(scratch + x - 1);\n\t\t\tuint16x8_t a    = vshrq_n_u16(vandq_u16(cur,  mask_no_low), 1);\n\t\t\tuint16x8_t b    = vshrq_n_u16(vandq_u16(prev, mask_no_low), 1);\n\t\t\tuint16x8_t carry= vandq_u16(vandq_u16(cur, prev), mask_low);\n\t\t\tvst1q_u16(row + x, vaddq_u16(vaddq_u16(a, b), carry));\n\t\t}\n\t}\n#endif\n\n\tfor (; x < width; x++)\n\t\trow[x] = hires_blend_pix(scratch[x], scratch[x - 1]);\n}\n\nstatic void hires_blend_frame(uint16_t *screen, int width, int height, int pitch_px)\n{\n\t/* One row of scratch; max hires width is 512. Kept on the stack so the\n\t   pass needs no allocation and the buffer stays hot in L1. */\n\tuint16_t scratch[512];\n\tint y;\n\n\tif (width > 512)\n\t\treturn; /* defensive: never the case for pseudo-hires */\n\n\tfor (y = 0; y < height; y++)\n\t\thires_blend_row(screen + (size_t)y * pitch_px, width, scratch);\n}\n",
      "/* Traverse from right to left: the left neighbour has not been overwritten. */\nstatic void hires_blend_row(uint16_t *row, int width)\n{\n\tint x = width - 1;\n#if defined(HIRES_BLEND_SSE2)\n\tconst __m128i mask = _mm_set1_epi16((short)0xF7DE);\n\tfor (; x >= 8; x -= 8)\n\t{\n\t\tconst __m128i cur = _mm_loadu_si128((const __m128i*)(row + x - 7));\n\t\tconst __m128i prev = _mm_loadu_si128((const __m128i*)(row + x - 8));\n\t\tconst __m128i common = _mm_and_si128(cur, prev);\n\t\tconst __m128i diff = _mm_and_si128(_mm_xor_si128(cur, prev), mask);\n\t\t_mm_storeu_si128((__m128i*)(row + x - 7), _mm_add_epi16(common, _mm_srli_epi16(diff, 1)));\n\t}\n#elif defined(HIRES_BLEND_NEON)\n\tconst uint16x8_t mask = vdupq_n_u16(0xF7DE);\n\tfor (; x >= 8; x -= 8)\n\t{\n\t\tconst uint16x8_t cur = vld1q_u16(row + x - 7);\n\t\tconst uint16x8_t prev = vld1q_u16(row + x - 8);\n\t\tconst uint16x8_t common = vandq_u16(cur, prev);\n\t\tconst uint16x8_t diff = vandq_u16(veorq_u16(cur, prev), mask);\n\t\tvst1q_u16(row + x - 7, vaddq_u16(common, vshrq_n_u16(diff, 1)));\n\t}\n#endif\n\tfor (; x > 0; --x)\n\t\trow[x] = hires_blend_pix(row[x], row[x - 1]);\n}\n\nstatic void hires_blend_frame(uint16_t *screen, int width, int height, int pitch_px)\n{\n\tint y;\n\tif (width <= 0 || width > 512 || pitch_px < width)\n\t\treturn;\n\tfor (y = 0; y < height; y++)\n\t\thires_blend_row(screen + (size_t)y * pitch_px, width);\n}\n"
    ]
  ]
}


def noods_compatibility_patch(relative, old):
    return (relative in {"src/memfile.h", "src/libretro/savestate.cpp"} or
            (relative == "src/libretro/libretro.cpp" and "HACK: Usually around 6MB" in old))


def remaining_compatibility_patch(core, relative, old):
    return ((core == "noods" and noods_compatibility_patch(relative, old)) or
            (core == "o2em" and relative == "libretro.c" and
             old.startswith(("static void update_input_virtual_keyboard(",
                             "   /* Get ROM CRC */",
                             "#define BLEND_FRAMES_GHOST(",
                             "static void check_variables(bool startup)",
                             "      audio_volume = atoi(var.value);",
                             "      low_pass_range = (strtol(var.value,"))) or
            (core == "pokemini" and relative == "libretro/libretro.c" and
             old.startswith(("static void DeinitialiseAudio(void)",
                             "static void SyncCoreOptionsWithCommandLine(",
                             "\t\tlow_pass_range = (strtol(variables.value,",
                             "static void ApplyLowPassFilterUpmix(",
                             "static void AudioUpmix("))))


def prepare_remaining(root, core, replace_once, compatibility_only=False):
    pending = {}
    for relative, old, new in PATCHES[core]:
        if compatibility_only and not remaining_compatibility_patch(core, relative, old):
            continue
        path = root / relative
        source = pending[path] if path in pending else path.read_bytes().decode("utf-8")
        pending[path] = replace_once(source, old, new, f"{core}: {relative}")
    for path, source in pending.items():
        path.write_bytes(source.encode("utf-8"))

# 3DO fixed CLUT: vectorize the common packed scanline path on little-endian ARM.
PATCHES["opera"] += [
    [
        "libopera/opera_vdlp.c",
        "#include <string.h>\n",
        "#include <string.h>\n#if (defined(__ARM_NEON) || defined(__ARM_NEON__)) && defined(__BYTE_ORDER__) && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__\n#include <arm_neon.h>\n#define AMBIENT_VDLP_NEON 1\n#endif\n"
    ],
    [
        "libopera/opera_vdlp.c",
        "  for(x = 0; x < width; x++)\n    dst[x] = fixed_clut_to_0RGB1555(*(uint16_t*)&src[x]);",
        "  x = 0;\n#ifdef AMBIENT_VDLP_NEON\n  /* Interleaved VRAM halfwords: take the same low halfword as the scalar path.\n   * Keep the final pixel scalar so a vector load never reaches past the last\n   * halfword that the original renderer would have read. */\n  for(; x + 8 < width; x += 8)\n    {\n      uint16x8_t p = vld2q_u16((const uint16_t*)(src + x)).val[0];\n      vst1q_u16(dst + x, vandq_u16(p, vdupq_n_u16(0x7fff)));\n    }\n#endif\n  for(; x < width; x++)\n    dst[x] = fixed_clut_to_0RGB1555(*(uint16_t*)&src[x]);"
    ],
    [
        "libopera/opera_vdlp.c",
        "  for(x = 0; x < width; x++)\n    dst[x] = fixed_clut_to_RGB565(*(uint16_t*)&src[x]);",
        "  x = 0;\n#ifdef AMBIENT_VDLP_NEON\n  /* Interleaved VRAM halfwords: take the same low halfword as the scalar path.\n   * Keep the final pixel scalar so a vector load never reaches past the last\n   * halfword that the original renderer would have read. */\n  for(; x + 8 < width; x += 8)\n    {\n      uint16x8_t p = vld2q_u16((const uint16_t*)(src + x)).val[0];\n      uint16x8_t rg = vshlq_n_u16(vandq_u16(p, vdupq_n_u16(0x7fe0)), 1);\n      vst1q_u16(dst + x, vorrq_u16(rg, vandq_u16(p, vdupq_n_u16(31))));\n    }\n#endif\n  for(; x < width; x++)\n    dst[x] = fixed_clut_to_RGB565(*(uint16_t*)&src[x]);"
    ],
    [
        "libopera/opera_vdlp.c",
        "  for(x = 0; x < width; x++)\n    dst[x] = fixed_clut_to_XRGB8888(*(uint16_t*)&src[x]);",
        "  x = 0;\n#ifdef AMBIENT_VDLP_NEON\n  /* Interleaved VRAM halfwords: take the same low halfword as the scalar path.\n   * Keep the final pixel scalar so a vector load never reaches past the last\n   * halfword that the original renderer would have read. */\n  for(; x + 8 < width; x += 8)\n    {\n      uint16x8_t p = vld2q_u16((const uint16_t*)(src + x)).val[0];\n      uint32x4_t lo = vmovl_u16(vget_low_u16(p));\n      uint32x4_t hi = vmovl_u16(vget_high_u16(p));\n      uint32x4_t rmask = vdupq_n_u32(0x7c00), gmask = vdupq_n_u32(0x03e0), bmask = vdupq_n_u32(31);\n      vst1q_u32(dst + x, vorrq_u32(vorrq_u32(vshlq_n_u32(vandq_u32(lo, rmask), 9),\n                   vshlq_n_u32(vandq_u32(lo, gmask), 6)), vshlq_n_u32(vandq_u32(lo, bmask), 3)));\n      vst1q_u32(dst + x + 4, vorrq_u32(vorrq_u32(vshlq_n_u32(vandq_u32(hi, rmask), 9),\n                   vshlq_n_u32(vandq_u32(hi, gmask), 6)), vshlq_n_u32(vandq_u32(hi, bmask), 3)));\n    }\n#endif\n  for(; x < width; x++)\n    dst[x] = fixed_clut_to_XRGB8888(*(uint16_t*)&src[x]);"
    ]
]

