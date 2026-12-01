"""Nestopia frame-local loan routing and runtime option ordering (pinned source fixture)."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES, remaining_compatibility_patch
from core_hotpath_patches import replace_once

PREAMBLE = r"""
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <limits.h>
#include <assert.h>
#include <stdio.h>
#include <vector>
#include <algorithm>
#define SAMPLERATE 48000
#define CROSSHAIR_SIZE 3
#define MAX(a,b) ((a)>(b)?(a):(b))
#define MIN(a,b) ((a)<(b)?(a):(b))
#define NES_FAILED(r) ((r)<0)
enum { RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE=1, RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER=2,
       RETRO_PIXEL_FORMAT_XRGB8888=1, RETRO_MEMORY_ACCESS_WRITE=1, SHOW_CROSSHAIR_ON=2 };
struct retro_framebuffer { void *data; unsigned width,height; size_t pitch; unsigned format,access_flags; };
static int video_width=256;
static size_t pitch=1024;
static uint32_t *video_buffer;
static bool is_nsf,updated=true,fail,not_ready;
static int overscan_v_top,overscan_v_bottom,overscan_h_left,overscan_h_right;
static unsigned requested_width,mode,probes;
static bool cropped;
static retro_framebuffer offered;
static int show_crosshair=SHOW_CROSSHAIR_ON,crossx=255,crossy=239;
static int machine_id, *machine=&machine_id;
static int loadedsys=0,favsystem=0,loadedforced=0,forcesys=0;
struct Audio { unsigned length[1]; };
static Audio audio_storage;
static Audio *audio=&audio_storage;
static void *input;
static unsigned audio_spf=8;
static bool invalid_audio_length;
static unsigned submitted_audio_frames;
static int16_t audio_buffer[32],audio_stereo_buffer[64];
struct Emu;
namespace Api {
struct Video {
    struct Output {
        enum { WIDTH=256, HEIGHT=240, NTSC_WIDTH=602 };
        void *pixels; long pitch;
        Output(void *p,long s):pixels(p),pitch(s){}
    };
    struct RenderState {
        enum Filter { FILTER_NONE,FILTER_NTSC } filter;
        unsigned width,height;
        struct { unsigned count; struct { unsigned r,g,b; } mask; } bits;
    };
    explicit Video(Emu&){}
    int GetRenderState(RenderState& state) const;
};
struct Nsf { explicit Nsf(Emu&){} bool IsPlaying() const { return false; } };
}
static Api::Video::RenderState actual;
int Api::Video::GetRenderState(RenderState& state) const { state=actual;return not_ready?-1:0; }
static Api::Video::Output *video;
static uint32_t pixel(unsigned x,unsigned y){return 0x00123456u+x+603*y;}
struct Emu {
    int Execute(Api::Video::Output *out,Audio *a,void*) {
        assert(a->length[0]==audio_spf);
        if(invalid_audio_length)a->length[0]=UINT_MAX;
        if(is_nsf || !out)return 0;
        assert(out->pitch>=(long)video_width*4);
        if(fail || mode==16){static_cast<uint32_t*>(out->pixels)[0]=pixel(0,0);not_ready=mode==16;return fail?-1:0;}
        for(unsigned y=0;y<240;y++){
            uint32_t *row=(uint32_t*)((char*)out->pixels+y*out->pitch);
            for(unsigned x=0;x<(unsigned)video_width;x++)row[x]=pixel(x,y);
        }
        return 0;
    }
};
static Emu emulator;
static bool environment(unsigned cmd,void *arg){
    if(cmd==RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE){
        *(bool*)arg=updated;updated=false;return true;
    }
    assert(cmd==RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER);
    retro_framebuffer *fb=(retro_framebuffer*)arg;
    assert(fb->width==(unsigned)video_width && fb->height==240 &&
           fb->access_flags==RETRO_MEMORY_ACCESS_WRITE);
    ++probes;
    if(mode==0)return false;
    *fb=offered;return true;
}
static bool (*environ_cb)(unsigned,void*)=environment;
static void check_variables(){
    video_width=is_nsf?256:requested_width;
    pitch=(size_t)video_width*4;
    overscan_h_left=cropped?1:0;overscan_h_right=cropped?2:0;
    overscan_v_top=cropped?1:0;overscan_v_bottom=cropped?2:0;
    actual.width=video_width;actual.height=240;
    actual.filter=video_width==602?Api::Video::RenderState::FILTER_NTSC:Api::Video::RenderState::FILTER_NONE;
    actual.bits.count=mode==12?16:32;
    actual.bits.mask.r=0x00ff0000;actual.bits.mask.g=0x0000ff00;actual.bits.mask.b=0x000000ff;
}
static void reload_image(void);
static void update_input_snapshot(){}
static void poll_fds_buttons(){}
static void nsf_poll_transport(){}
static void nsf_draw_scope(unsigned){video_buffer[9]=42;}
static int mask_to_frame(int v){return video_width==602?(v*7+1)/3:v;}
static unsigned get_frame_width(){return video_width-mask_to_frame(overscan_h_left+overscan_h_right);}
static unsigned get_frame_height(){return 240-overscan_v_top-overscan_v_bottom;}
static const void *shown;
static size_t shown_pitch;
static void video_cb(const void *p,unsigned w,unsigned h,size_t s){
    assert(w==get_frame_width() && h==get_frame_height());
    assert(video->pixels==video_buffer && video->pitch==(long)pitch);
    shown=p;shown_pitch=s;
}
static void audio_batch_cb(const int16_t*,unsigned frames){assert(frames<=audio_spf);submitted_audio_frames=frames;}
"""
UPSTREAM_CROSSHAIR = r"""void draw_crosshair(int x, int y)
{
   uint32_t w = 0xFFFFFFFF;
   uint32_t b = 0x00000000;
   int current_width = 256;

   if (blargg_ntsc){
      x *= 2.36;
      current_width = 602;
   }

   for (int i = MAX(-CROSSHAIR_SIZE, -x); i <= MIN(CROSSHAIR_SIZE, current_width - x); i++) {
     video_buffer[current_width * y + x + i] = i % 2 == 0 ? w : b;
   }

   for (int i = MAX(-CROSSHAIR_SIZE, -y); i <= MIN(CROSSHAIR_SIZE, 239 - y); i++) {
     video_buffer[current_width * (y + i) + x] = i % 2 == 0 ? w : b;
   }
}"""
UPSTREAM_RUN = r"""void retro_run(void)
{
   /* Reassign the request every frame: length[0] comes back holding
    * what was written, and the core clamps to what it has, so leaving
    * the returned value in place would ratchet the request down and
    * back the APU's ring buffer up until it wrapped. */
   audio->length[0] = audio_spf;

   update_input_snapshot();
   poll_fds_buttons();

   if (is_nsf)
      nsf_poll_transport();

   emulator.Execute(video, audio, input);

   /* Samples actually written this frame. */
   unsigned frames = audio->length[0];

   if (is_nsf)
   {
      /* Stopping a tune leaves the APU holding whatever the channels
       * were last set to, so the frame is silenced here rather than
       * with Sound::Mute() - see nsf_event_callback(). */
      if (!Api::Nsf(emulator).IsPlaying())
         memset(audio_buffer, 0, frames * sizeof(int16_t));

      nsf_draw_scope(frames);
   }

   if (show_crosshair == SHOW_CROSSHAIR_ON)
      draw_crosshair(crossx, crossy);

   bool updated = false;
   if (environ_cb(RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE, &updated) && updated)
   {
      check_variables();

      /* The system is only read while the image is being parsed */
      if (machine && (loadedsys != favsystem || loadedforced != (forcesys != 0)))
         reload_image();

      delete video;
      video = 0;
      video = new Api::Video::Output(video_buffer, video_width * sizeof(uint32_t));
   }

   video->pixels = video_buffer;

   size_t vboffset = (video_width * overscan_v_top) +
      mask_to_frame(overscan_h_left);

   video_cb(video_buffer + vboffset,
      get_frame_width(),
      get_frame_height(),
      pitch);

   for (unsigned i = 0; i < frames; i++)
      audio_stereo_buffer[i << 1] = audio_stereo_buffer[(i << 1) + 1] = audio_buffer[i];
   audio_batch_cb(audio_stereo_buffer, frames);
}
"""
HARNESS = r"""
static void reload_image(void){loadedsys=favsystem;}
int main(){
    const uint32_t guard=0x5a5a5a5a;
    const unsigned cap=634*240;
    std::vector<uint32_t> heap(cap),loan(cap);
    video_buffer=heap.data();
    Api::Video::Output output(video_buffer,pitch);video=&output;
    unsigned cases=0;
    for(unsigned w: {256u,602u})for(unsigned c=0;c<2;c++)for(mode=0;mode<17;mode++){
        // Force a real old->new geometry transition each time.
        video_width=w==256?602:256;
        pitch=video_width*4;output.pitch=pitch;
        requested_width=w;cropped=c!=0;updated=true;is_nsf=false;
        show_crosshair=SHOW_CROSSHAIR_ON;fail=mode==14;not_ready=mode==13;
        const size_t stride=mode==15?w:w+16;
        std::fill(heap.begin(),heap.end(),guard);
        std::fill(loan.begin(),loan.end(),guard);
        offered={loan.data(),w,240,stride*4,RETRO_PIXEL_FORMAT_XRGB8888,RETRO_MEMORY_ACCESS_WRITE};
        switch(mode){
        case 2:offered.width++;break;
        case 3:offered.height++;break;
        case 4:offered.format=0;break;
        case 5:offered.access_flags=0;break;
        case 6:offered.pitch=(w-1)*4;break;
        case 7:offered.pitch++;break;
        case 8:offered.data=(char*)loan.data()+1;break;
        case 9:offered.data=NULL;break;
        case 10:offered.pitch=(size_t)LONG_MAX+1;break;
        case 11:offered.pitch=(SIZE_MAX/240+4)&~(size_t)3;break;
        default:break;
        }
        const unsigned before=probes;
        retro_run();
        assert(video_width==(int)w && output.pixels==heap.data() && output.pitch==(long)w*4);
        assert(probes-before==(unsigned)(LOANS && !cropped && mode!=12 && mode!=13));
        const bool direct=LOANS && !cropped && (mode==1 || mode==14 || mode==15 || mode==16);
        const size_t actual_stride=direct?stride:w;
        uint32_t *target=direct?loan.data():heap.data();
        uint32_t *untouched=direct?heap.data():loan.data();
        assert(shown_pitch==actual_stride*4);
        if(mode==12 || mode==13){
            assert(shown==NULL);
            for(uint32_t v:heap)assert(v==guard);
            for(uint32_t v:loan)assert(v==guard);
        }else if(fail || mode==16){
            assert(shown==NULL);
            assert(target[0]==pixel(0,0));
            for(size_t i=1;i<cap;i++)assert(target[i]==guard);
            for(size_t i=0;i<cap;i++)assert(untouched[i]==guard);
        }else{
            assert(shown==target+actual_stride*overscan_v_top+mask_to_frame(overscan_h_left));
            const int px=w==602?(int)(255*2.36):255;
            for(unsigned y=0;y<240;y++){
                for(unsigned x=0;x<w;x++){
                    int dx=(int)x-px,dy=(int)y-239;
                    const bool hit=(dy==0 && dx>=-3 && dx<=3)||(dx==0 && dy>=-3 && dy<=3);
                    assert(target[y*actual_stride+x]==(hit?((dx+dy)%2==0?UINT32_MAX:0):pixel(x,y)));
                }
                for(size_t x=w;x<actual_stride;x++)assert(target[y*actual_stride+x]==guard);
            }
            for(size_t i=0;i<cap;i++)assert(untouched[i]==guard);
        }
        cases++;
    }
    is_nsf=true;cropped=false;requested_width=602;updated=true;mode=1;fail=not_ready=false;
    show_crosshair=0;std::fill(heap.begin(),heap.end(),guard);
    std::fill(loan.begin(),loan.end(),guard);
    unsigned before=probes;
    retro_run();
    assert(probes==before && shown==heap.data() && shown_pitch==256*4 && heap[9]==42 && heap[8]==guard);
    for(uint32_t v:loan)assert(v==guard);
    retro_run();
    assert(heap[9]==42 && heap[8]==guard && probes==before);
    invalid_audio_length=true;
    retro_run();
    assert(submitted_audio_frames==0);
    invalid_audio_length=false;
    retro_run();
    assert(submitted_audio_frames==audio_spf);
    printf("%u frame routing/transition cases plus NSF persistence and audio bounds passed\n",cases);
}
"""


class NestopiaFrameTest(unittest.TestCase):
    def test_native(self):
        cxx = shutil.which("c++")
        self.assertIsNotNone(cxx)
        for compatibility in (True, False):
            source = PREAMBLE + UPSTREAM_CROSSHAIR + "\n" + UPSTREAM_RUN + HARNESS
            applied = []
            for relative, old, new in PATCHES["nestopia"]:
                if compatibility and not remaining_compatibility_patch("nestopia", relative, old):
                    continue
                if old in source:
                    source = replace_once(source, old, new, "Nestopia frame fixture")
                    applied.append(old)
            self.assertIn("void retro_run(void)\n{\n", applied)
            self.assertIn("static void reload_image(void);", applied)
            self.assertIn("   emulator.Execute(video, audio, input);", applied)
            self.assertEqual("#define AMBIENT_NESTOPIA_FRAME_LOANS 1" in source, not compatibility)
            with tempfile.TemporaryDirectory() as temp:
                path = Path(temp) / "frame.cpp"
                path.write_text(source)
                binary = path.with_suffix("")
                subprocess.run([cxx, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                                "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                                "-DLOANS=" + str(int(not compatibility)), str(path),
                                "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
