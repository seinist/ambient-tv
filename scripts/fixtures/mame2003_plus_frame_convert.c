/* Upstream libretro/mame2003-plus-libretro src/mame2003/video.c (pinned), frame_convert region;
 * Two marker tokens (SWAP and PASS, wrapped in @@) mark the spans the Ambient patches replace. */
static INLINE void pix_convert_pass8888(uint32_t *from, uint32_t *to)
{
   *to = *from;
}

static INLINE void pix_convert_pass1555(uint16_t *from, uint16_t *to)
{
   *to = *from;
}

static INLINE void pix_convert_passpal(uint16_t *from, uint32_t *to)
{
   *to = video_palette[*from];
}

static INLINE void pix_convert_palto565(uint16_t *from, uint16_t *to)
{
   const uint32_t color = video_palette[*from];
   *to = (color & 0x00F80000) >> 8 | /* red */
         (color & 0x0000FC00) >> 5 | /* green */
         (color & 0x000000F8) >> 3;  /* blue */
}

static void frame_convert(struct mame_display *display)
{
   int x, y;

   bool flip_x = video_flip_x;
   bool flip_y = video_flip_y;

   struct rectangle visible_area = display->game_visible_area;
   int x0 = visible_area.min_x, y0 = visible_area.min_y;
   int x1 = visible_area.max_x, y1 = visible_area.max_y;
   int w = x1 - x0 + 1, h = y1 - y0 + 1;

   signed pitch = display->game_bitmap->rowpixels;
   char *input = (char*)display->game_bitmap->base;
   char *output = (char*)video_buffer;

   /* Pixel conversion loop macro for best possible inlining, w/o XY swap */
   #define CONVERT_NOSWAP(CONVERT_FUNC, TYPE_IN, TYPE_OUT, FLIP_X, FLIP_Y)\
      {\
         signed skip;\
         TYPE_IN *in = (TYPE_IN*)input;\
         TYPE_OUT *out = (TYPE_OUT*)output;\
         \
         /* Swaps are handled by iterating over input backwards */\
         in += (!FLIP_X ? x0 : x1) + (!FLIP_Y ? y0 * pitch : y1 * pitch);\
         /* After each line, reset the pointer to start, then to next line */\
         skip = (!FLIP_X ? -w : w) + (!FLIP_Y ? pitch : -pitch);\
         \
         for (y = 0; y < h; y++)\
         {\
            if (!FLIP_X)\
               for (x = 0; x < w; x++)\
                  CONVERT_FUNC(in++, out++);\
            else\
               for (x = 0; x < w; x++)\
                  CONVERT_FUNC(in--, out++);\
            in += skip;\
         }\
      }

@@SWAP@@   /* Do a conversion accounting for XY flips */
   #define CONVERT_CHOOSE(CONVERT_MACRO, CONVERT_FUNC, TYPE_IN, TYPE_OUT)\
      {\
         if (!flip_x && !flip_y)\
            CONVERT_MACRO(CONVERT_FUNC, TYPE_IN, TYPE_OUT, false, false)\
         else if (!flip_x && flip_y)\
            CONVERT_MACRO(CONVERT_FUNC, TYPE_IN, TYPE_OUT, false, true)\
         else if (flip_x && !flip_y)\
            CONVERT_MACRO(CONVERT_FUNC, TYPE_IN, TYPE_OUT, true, false)\
         else if (flip_x && flip_y)\
            CONVERT_MACRO(CONVERT_FUNC, TYPE_IN, TYPE_OUT, true, true);\
      }

   /* Do a conversion accounting for XY swap */
   #define CONVERT(CONVERT_FUNC, TYPE_IN, TYPE_OUT)\
      if (!video_swap_xy)\
         CONVERT_CHOOSE(CONVERT_NOSWAP, CONVERT_FUNC, TYPE_IN, TYPE_OUT)\
      else\
         CONVERT_CHOOSE(CONVERT_SWAP, CONVERT_FUNC, TYPE_IN, TYPE_OUT)

@@PASS@@
         CONVERT(pix_convert_pass8888, uint32_t, uint32_t);
         break;
      case VCT_PASS1555:
         CONVERT(pix_convert_pass1555, uint16_t, uint16_t);
         break;
      case VCT_PASSPAL:
         CONVERT(pix_convert_passpal, uint16_t, uint32_t);
         break;
      case VCT_PALTO565:
         CONVERT(pix_convert_palto565, uint16_t, uint16_t);
         break;
   }
}

