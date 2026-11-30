"""Exercise the actual Gearcoleco frontend frame loan and fallback state machine."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""#include <cassert>
#include <cstdint>
#include <cstddef>
#include <cstring>
#include <cstdio>
#include <algorithm>
using u8=uint8_t;using u16=uint16_t;using s16=int16_t;
#define GC_VIDEO_MAX_WIDTH 512
#define GC_VIDEO_MAX_HEIGHT 288
#define GC_AUDIO_BUFFER_SIZE 4096
#define GC_MACHINE_ADAM 1
#define MIN(a,b) std::min(a,b)
#define RETRO_MEMORY_ACCESS_WRITE 1
#define RETRO_PIXEL_FORMAT_RGB565 2
#define RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER 40
#define RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE 17
#define RETRO_ENVIRONMENT_SET_GEOMETRY 37
struct GC_RuntimeInfo {int screen_width,screen_height;double fps;};
struct retro_framebuffer {void* data;unsigned width,height;size_t pitch;unsigned format,access_flags;};
struct retro_system_av_info {struct {unsigned base_width,base_height,max_width,max_height;float aspect_ratio;} geometry;};
static u16 heap[GC_VIDEO_MAX_WIDTH*GC_VIDEO_MAX_HEIGHT],loan[(GC_VIDEO_MAX_WIDTH+64)*GC_VIDEO_MAX_HEIGHT+2];
static u8* frame_buffer=reinterpret_cast<u8*>(heap);
static bool ambient_gearcoleco_heap_stale=false,content_loaded=true;
static s16 audio_buf[GC_AUDIO_BUFFER_SIZE];static int audio_sample_count;
static int current_screen_width,current_screen_height;
static float current_aspect_ratio,aspect_ratio=1.25f;
static unsigned query_count,geometry_count,callback_count,audio_count,render_count,tick_count,key_updates,media_updates;
static int mode;static bool updated_flag;
struct Mapper {bool open=false;bool IsOpen(){return open;}};
struct Core {
    bool ready=true,paused=false;int machine=0,w=256,h=192;unsigned frame=0;Mapper mapper;u8* retained=nullptr;
    bool IsReady(){return ready;}bool IsPaused(){return paused;}int GetMachine(){return machine;}Mapper* GetKeyMapper(){return &mapper;}
    void GetRuntimeInfo(GC_RuntimeInfo& i){i={w,h,60.0};}
    u16 pixel() const {return mapper.open?u16(0xcafe):!ready?u16(0xbabe):u16(frame+w+h);}
    void RenderFrameBuffer(u8* p,size_t pitch=0){++render_count;assert(p==frame_buffer||p==reinterpret_cast<u8*>(loan));if(!pitch)pitch=w*2;for(int y=0;y<h;++y)std::fill_n(reinterpret_cast<u16*>(p+y*pitch),w,pixel());}
    bool RunToVBlank(u8*p,s16*a,int*n,void*,bool render){retained=p;assert(p==frame_buffer);if(mapper.open&&!ready)mapper.open=false;if(mapper.open){*n=0;if(render)RenderFrameBuffer(p);return false;}if(!ready){if(render)RenderFrameBuffer(p);return false;}if(!paused){++frame;++tick_count;*n=4;std::fill_n(a,4,s16(7));if(render)RenderFrameBuffer(p);}return false;}
};
static Core instance,*core=&instance;
static bool env(unsigned cmd,void* data){if(cmd==RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE){*static_cast<bool*>(data)=updated_flag;return true;}if(cmd==RETRO_ENVIRONMENT_SET_GEOMETRY){++geometry_count;return true;}assert(cmd==RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER);++query_count;auto& f=*static_cast<retro_framebuffer*>(data);assert(f.width==(unsigned)core->w&&f.height==(unsigned)core->h&&f.access_flags==RETRO_MEMORY_ACCESS_WRITE);assert(current_screen_width==core->w&&current_screen_height==core->h);f.data=loan;f.pitch=f.width*2;f.format=RETRO_PIXEL_FORMAT_RGB565;switch(mode){case 1:return false;case 2:f.data=nullptr;break;case 3:f.width++;break;case 4:f.height++;break;case 5:f.pitch+=2;break;case 6:f.format=0;break;case 7:f.access_flags=0;break;case 8:f.data=reinterpret_cast<u8*>(loan)+1;break;case 9:f.pitch=SIZE_MAX;break;case 10:f.pitch-=2;break;case 11:f.pitch++;break;case 12:f.pitch=(GC_VIDEO_MAX_WIDTH*4)+2;break;case 13:f.data=reinterpret_cast<void*>(UINTPTR_MAX-1);break;case 14:f.data=frame_buffer;break;}return true;}
static bool (*environ_cb)(unsigned,void*)=env;
static const void* submitted;
static void video_cb(const void*p,unsigned w,unsigned h,size_t pitch){++callback_count;submitted=p;assert(w==(unsigned)core->w&&h==(unsigned)core->h&&pitch==w*2+(p==loan&&mode==5?2:0));assert(p==heap||p==loan);const u8* bytes=static_cast<const u8*>(p);for(unsigned y=0;y<h;++y){const u16* pixels=reinterpret_cast<const u16*>(bytes+y*pitch);for(unsigned x=0;x<w;++x)assert(pixels[x]==core->pixel());}}
static void audio_batch_cb(const s16*,size_t n){assert(n>0);++audio_count;}
static void check_variables(){}
static void update_input(){}
static void key_map_update(){++key_updates;}
static void update_adam_media(){++media_updates;}
"""
HARNESS = r"""int main(){unsigned cases=0;
 for(int w: {256,284,320,512})for(int h: {192,240,288})for(int m=0;m<15;m++)for(int machine=0;machine<2;machine++){
   instance=Core();instance.w=w;instance.h=h;instance.machine=machine;content_loaded=true;mode=m;
   ambient_gearcoleco_heap_stale=false;current_screen_width=current_screen_height=0;current_aspect_ratio=0;
   std::fill_n(heap,GC_VIDEO_MAX_WIDTH*GC_VIDEO_MAX_HEIGHT,u16(10));std::fill_n(loan,(GC_VIDEO_MAX_WIDTH+64)*GC_VIDEO_MAX_HEIGHT+2,u16(0xa5a5));
   unsigned q=query_count,g=geometry_count,r=render_count,t=tick_count;
   retro_run();
#if defined(__LIBRETRO__) && !defined(PS2)
   assert(query_count==q+1&&submitted==((m==0||m==5)?static_cast<void*>(loan):static_cast<void*>(heap)));
#else
   assert(query_count==q&&submitted==heap);
#endif
   assert(render_count==r+1&&tick_count==t+1&&geometry_count==g+1&&instance.retained==frame_buffer);
   if(submitted==loan&&m==5)for(int y=0;y<h;++y)assert(loan[y*(w+1)+w]==0xa5a5);
   assert(loan[(GC_VIDEO_MAX_WIDTH+64)*GC_VIDEO_MAX_HEIGHT]==0xa5a5);
   instance.paused=true;q=query_count;t=tick_count;retro_run();assert(query_count==q&&tick_count==t&&submitted==heap&&!ambient_gearcoleco_heap_stale);
   instance.mapper.open=true;retro_run();assert(query_count==q&&tick_count==t&&submitted==heap&&ambient_gearcoleco_heap_stale);
   instance.mapper.open=false;retro_run();assert(query_count==q&&tick_count==t&&submitted==heap&&!ambient_gearcoleco_heap_stale);
   instance.ready=false;retro_run();assert(query_count==q&&tick_count==t&&submitted==heap&&ambient_gearcoleco_heap_stale);
   instance.ready=true;retro_run();assert(query_count==q&&tick_count==t&&submitted==heap&&!ambient_gearcoleco_heap_stale);
   instance.w=(w==256?320:256);instance.h=(h==192?240:192);r=render_count;retro_run();assert(query_count==q&&tick_count==t&&submitted==heap&&render_count==r+1);
   r=render_count;retro_run();assert(render_count==r&&query_count==q&&tick_count==t);
   instance.paused=false;instance.w=256;instance.h=192;mode=0;retro_run();
   instance.w=320;instance.h=240;mode=10;retro_run();assert(submitted==heap&&!ambient_gearcoleco_heap_stale);
   instance.paused=true;retro_run();assert(submitted==heap);
   cases+=11;
 }
 assert(callback_count==cases&&key_updates==cases&&media_updates==cases/2);printf("%u frame transition scenarios passed\n",cases);
}
"""

class GearcolecoLoanTest(unittest.TestCase):
    def test_exact_frame_transitions(self):
        block = next(new for path, old, new in PATCHES["gearcoleco"]
                     if old.startswith("void retro_run(void)") and
                     "ambient_gearcoleco_frame_target" in new)
        source = PREAMBLE + block + HARNESS
        cc = shutil.which("c++")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "loan.cpp"
            path.write_text(source)
            binary = path.with_suffix("")
            for flags in (["-D__LIBRETRO__"], ["-D__LIBRETRO__", "-DPS2"], []):
                subprocess.run([cc, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                                "-fsanitize=undefined", "-fno-sanitize-recover=all",
                                *flags, str(path), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=90)

    def test_missing_firmware_geometry(self):
        mandatory = [new for path, old, new in PATCHES["gearcoleco"]
                     if path == "src/GearcolecoCore.cpp" and remaining_compatibility_patch("gearcoleco", path, old)]
        self.assertEqual(len(mandatory), 4)
        source = r"""#include <cassert>
#include <cstdint>
#include <cstdio>
using u8 = uint8_t;
using u16 = uint16_t;
#define GC_RESOLUTION_WIDTH 256
#define GC_RESOLUTION_HEIGHT 192
struct Runtime { int screen_width, screen_height; };
struct Video {
    int w,h,kind=0;
    bool expected=false;
    int GetScreenWidth() {return w;}
    int GetScreenHeight() {return h;}
    void Render16bit(u16*,u8*,int,int size,bool overscan) {assert(kind==0 && overscan==expected && size==(expected?w*h:256*192));}
    void Render32bit(u16*,u8*,int,int size,bool overscan) {assert(kind==1 && overscan==expected && size==(expected?w*h:256*192));}
    void RenderIndices(u16*,u8*,int size,bool overscan) {assert(kind==2 && overscan==expected && size==(expected?w*h:256*192));}
};
struct Core {
    Video video,*m_pVideo=&video;
    bool ready;
    int m_pixelFormat=0;
    bool IsReady(){return ready;}
    void Check(){
        Runtime runtime_info;
GEOMETRY
        assert(runtime_info.screen_width==(ready?video.w:256));
        assert(runtime_info.screen_height==(ready?video.h:192));
        int size=runtime_info.screen_width*runtime_info.screen_height;
        u16* srcBuffer=nullptr;
        u8* finalFrameBuffer=nullptr;
        u8* finalIndexBuffer=nullptr;
        video.kind=0;
RENDER16
        video.kind=1;
RENDER32
        video.kind=2;
INDICES
    }
};
int main(){
    unsigned count=0;
    for(int w=256;w<=512;w+=64)
        for(int h=192;h<=288;h+=24)
            for(int ready=0;ready<2;++ready){
                Core c;c.ready=ready;c.video.w=w;c.video.h=h;c.video.expected=ready;
                c.Check();++count;
            }
    printf("%u firmware geometry and conversion cases passed\n",count);
}
"""
        for key, block in zip(("GEOMETRY", "RENDER16", "RENDER32", "INDICES"), mandatory):
            source = source.replace(key, block)
        cc = shutil.which("c++")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "firmware.cpp"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([cc, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=90)

if __name__ == "__main__":
    unittest.main()
