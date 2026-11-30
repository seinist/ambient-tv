"""Exercise Gambatte's real patched audio buffer and public compatibility profiles."""
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch
from core_hotpath_patches import patched_sources
from core_build_policy import COMPATIBILITY_HOTPATH_CORES

PREAMBLE = r"""#include <algorithm>
#include <cassert>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <cstdio>
#include <vector>
#define INLINE inline
static int16_t *audio_out_buffer = NULL;
static size_t audio_out_buffer_size=0,audio_out_buffer_pos=0,audio_batch_frames_max=65536;
static bool fail_alloc=false;
static size_t attempts=0;
static void* test_realloc(void *ptr,size_t bytes){++attempts;return fail_alloc?NULL:std::realloc(ptr,bytes);}
static size_t (*audio_batch_cb)(const int16_t *,size_t)=NULL;
#define realloc test_realloc
"""
HARNESS = r"""#undef realloc
static std::vector<int16_t> output;
static size_t cap, max_total, calls; static bool overreport;
static size_t callback(const int16_t *p,size_t n){
  ++calls;size_t room=max_total-output.size()/2;
  size_t take=n<cap?n:cap;if(take>room)take=room;
  output.insert(output.end(),p,p+take*2);
  return overreport?n+10:take;
}
static void reset(){std::free(audio_out_buffer);audio_out_buffer=NULL;audio_out_buffer_size=audio_out_buffer_pos=0;audio_batch_frames_max=65536;audio_batch_cb=callback;output.clear();calls=0;fail_alloc=false;overreport=false;attempts=0;}
int main(){
 size_t cases=0;
 for(size_t n=0;n<=257;n++)for(size_t chunk: {1u,2u,3u,7u,32u,255u,1000u})for(size_t cutoff: {0u,1u,3u,32u,256u,1000u}){
  reset();std::vector<int16_t> src(n*2);for(size_t i=0;i<src.size();i++)src[i]=(int16_t)(i*127+3);
  for(size_t i=0;i<n;){size_t count=(n-i)<13?n-i:13;audio_out_buffer_write(src.data()+i*2,count);i+=count;}
  cap=chunk;max_total=cutoff;audio_upload_samples();size_t expected=n<cutoff?n:cutoff;
  assert(output.size()==expected*2);assert(std::equal(output.begin(),output.end(),src.begin()));assert(audio_out_buffer_pos==0);assert(calls<=n+1);++cases;
 }
 reset();audio_out_buffer_write(NULL,0);audio_out_buffer_write(NULL,1);assert(attempts==0);assert(!audio_out_buffer_resize(SIZE_MAX));assert(attempts==0);
 int16_t s[]={1,2,3,4};audio_out_buffer_write(s,2);auto p=audio_out_buffer;auto size=audio_out_buffer_size;fail_alloc=true;assert(!audio_out_buffer_resize(1000));assert(p==audio_out_buffer&&size==audio_out_buffer_size&&audio_out_buffer_pos==4&&!memcmp(p,s,sizeof s));
 assert(!audio_out_buffer_resize(SIZE_MAX/2));
 fail_alloc=false;cap=100;max_total=100;overreport=true;audio_upload_samples();assert(output.size()==4&&calls==1);
 reset();audio_out_buffer_write(s,2);audio_batch_cb=NULL;audio_upload_samples();assert(!audio_out_buffer_pos);reset();
 printf("%zu callback scenarios, overflow, allocation failure, null and overreport checks passed\n",cases);
}
"""

LIFECYCLE_FIXTURE = r"""static void audio_out_buffer_init(void)
{
   float sample_rate       = use_cc_resampler ?
         SOUND_SAMPLE_RATE_CC : SOUND_SAMPLE_RATE_BLIPPER;
   float samples_per_frame = sample_rate / VIDEO_REFRESH_RATE;
   size_t buffer_size      = ((size_t)samples_per_frame + 1) << 1;

   /* Create a buffer that is double the required size
    * to minimise the likelihood of resize operations
    * (core tends to produce very brief 'bursts' of high
    * sample counts depending upon the emulated content...) */
   buffer_size = (buffer_size << 1);

   audio_out_buffer        = (int16_t *)malloc(buffer_size * sizeof(int16_t));
   /* On allocation failure leave the buffer empty; subsequent
    * audio_out_buffer_write calls become no-ops (audio is
    * recoverable, crashing isn't). */
   audio_out_buffer_size   = audio_out_buffer ? buffer_size : 0;
   audio_out_buffer_pos    = 0;
   audio_batch_frames_max  = (1 << 16);
}

static void audio_out_buffer_deinit(void)
{
   if (audio_out_buffer)
      free(audio_out_buffer);

   audio_out_buffer       = NULL;
   audio_out_buffer_size  = 0;
   audio_out_buffer_pos   = 0;
   audio_batch_frames_max = (1 << 16);
}

static void audio_resampler_deinit(void)
{
   if (resampler_l)
      blipper_free(resampler_l);

   if (resampler_r)
      blipper_free(resampler_r);

   resampler_l = NULL;
   resampler_r = NULL;

   audio_out_buffer_deinit();
}

static void audio_resampler_init(bool startup)
{
   if (use_cc_resampler)
      CC_init();
   else
   {
      resampler_l = blipper_new(32, 0.85, 6.5, 64, BLIP_BUFFER_SIZE, NULL);
      resampler_r = blipper_new(32, 0.85, 6.5, 64, BLIP_BUFFER_SIZE, NULL);

      /* It is possible for blipper_new() to fail,
       * must handle errors */
      if (!resampler_l || !resampler_r)
      {
         /* Display warning message */
         if (libretro_msg_interface_version >= 1)
         {
            struct retro_message_ext msg = {
               "Sinc resampler unsupported on this platform - using Cosine",
               2000,
               1,
               RETRO_LOG_WARN,
               RETRO_MESSAGE_TARGET_OSD,
               RETRO_MESSAGE_TYPE_NOTIFICATION,
               -1
            };
            environ_cb(RETRO_ENVIRONMENT_SET_MESSAGE_EXT, &msg);
         }
         else
         {
            struct retro_message msg = {
               "Sinc resampler unsupported on this platform - using Cosine",
               120
            };
            environ_cb(RETRO_ENVIRONMENT_SET_MESSAGE, &msg);
         }

         /* Force CC resampler */
         audio_resampler_deinit();
         use_cc_resampler = true;
         CC_init();

         /* Notify frontend of option value change */
         if (libretro_supports_set_variable)
         {
            struct retro_variable var = {0};
            var.key   = "gambatte_audio_resampler";
            var.value = "cc";
            environ_cb(RETRO_ENVIRONMENT_SET_VARIABLE, &var);
         }

         /* Notify frontend of sample rate change.
          * Previously this was only done when !startup, on the
          * theory that the frontend would re-query AV info after
          * retro_load_game returns. In practice the AV info has
          * already been cached by the time retro_load_game runs
          * (the frontend reads it earlier in the load sequence),
          * so the cache is wrong until the next time something
          * changes it. Always notify so the frontend's cached
          * sample rate matches reality. */
         struct retro_system_av_info av_info;
         retro_get_system_av_info(&av_info);
         environ_cb(RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO, &av_info);
         (void)startup;
      }
   }

   audio_out_buffer_init();
}

void retro_unload_game()
{
   rom_loaded = false;
   /* Clear per-game state so a subsequent retro_load_game with
    * a different ROM doesn't see leftovers (palette autodetect
    * keying off internal_game_name, frame-pacing ratio, cached
    * state size, residual cheat slots). */
   frame_pacing_reset();
   invalidate_serialize_size();
   reset_frame_blending_buffers();
   libretro_cheats.clear();
   memset(internal_game_name, 0, sizeof(internal_game_name));
   rom_path.clear();
}
"""
LIFECYCLE_PREAMBLE = r"""#include <cassert>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <cstdio>
#include <string>
#include <vector>
#include <set>
#define SOUND_SAMPLE_RATE_CC 65536.0
#define SOUND_SAMPLE_RATE_BLIPPER 32768.0
#define VIDEO_REFRESH_RATE (4194304.0/70224.0)
#define BLIP_BUFFER_SIZE 1536
#define RETRO_LOG_WARN 2
#define RETRO_MESSAGE_TARGET_OSD 1
#define RETRO_MESSAGE_TYPE_NOTIFICATION 0
#define RETRO_ENVIRONMENT_SET_MESSAGE_EXT 1
#define RETRO_ENVIRONMENT_SET_MESSAGE 2
#define RETRO_ENVIRONMENT_SET_VARIABLE 3
#define RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO 4
struct retro_message_ext { const char *msg; int duration,priority,level,target,type,progress; };
struct retro_message { const char *msg; int frames; };
struct retro_variable { const char *key,*value; };
struct retro_system_av_info { int sample_rate; };
struct blipper_t { int n; };
static int16_t *audio_out_buffer=NULL;
static size_t audio_out_buffer_size=0,audio_out_buffer_pos=0,audio_batch_frames_max=65536;
static blipper_t *resampler_l=NULL,*resampler_r=NULL;
static bool use_cc_resampler=false,libretro_supports_set_variable=true,rom_loaded=false,fail_malloc=false;
static unsigned libretro_msg_interface_version=1;
static int fail_blip=0,blip_attempt=0,cc_calls=0,notifies[5]={};
static std::set<void*> buffers,blippers;
static std::vector<int> libretro_cheats;
static char internal_game_name[17];
static std::string rom_path;
static void *test_malloc(size_t n){if(fail_malloc)return NULL;void *p=std::malloc(n);assert(p);assert(buffers.insert(p).second);return p;}
static void test_free(void *p){assert(buffers.erase(p)==1);std::free(p);}
static blipper_t *blipper_new(int,double,double,int,int,void*){if(++blip_attempt==fail_blip)return NULL;auto *p=new blipper_t{1};assert(blippers.insert(p).second);return p;}
static void blipper_free(blipper_t *p){assert(blippers.erase(p)==1);delete p;}
static void CC_init(){++cc_calls;}
static bool environ_cb(unsigned n,void *p){assert(p&&n>0&&n<=4);++notifies[n];return true;}
static void retro_get_system_av_info(retro_system_av_info *p){p->sample_rate=use_cc_resampler?65536:32768;}
static void frame_pacing_reset(){}
static void invalidate_serialize_size(){}
static void reset_frame_blending_buffers(){}
#define malloc test_malloc
#define free test_free
"""
LIFECYCLE_HARNESS = r"""#undef malloc
#undef free
int main(){
 unsigned cases=0;
 for(unsigned i=0;i<1000;i++)for(int fail=0;fail<3;fail++)for(int cc=0;cc<2;cc++)for(int mem=0;mem<2;mem++){
   use_cc_resampler=cc;fail_blip=fail;blip_attempt=0;fail_malloc=mem;
   int prior_cc=cc_calls;audio_resampler_init(i&1);
   assert(use_cc_resampler==bool(cc||fail));assert(cc_calls==prior_cc+int(cc||fail));
   assert(blippers.size()==((cc||fail)?0:2));assert(buffers.size()==(mem?0:1));
   assert(audio_out_buffer_pos==0&&audio_batch_frames_max==65536);
   if(i%3==0){rom_loaded=true;retro_unload_game();assert(!rom_loaded&&buffers.empty()&&blippers.empty());retro_unload_game();}
   ++cases;
 }
 retro_unload_game();assert(buffers.empty()&&blippers.empty());
 printf("%u repeated init/failure/unload scenarios passed\n",cases);
}
"""

class GambatteAudioTest(unittest.TestCase):
    def test_exact_audio_buffer(self):
        prefixes = ("static INLINE bool audio_out_buffer_resize(",
                    'extern "C" void audio_out_buffer_write(',
                    "static void audio_upload_samples(")
        blocks = [next(new for path, old, new in PATCHES["gambatte"]
                       if old.startswith(prefix)) for prefix in prefixes]
        source = PREAMBLE + "".join(blocks) + HARNESS
        cc = shutil.which("c++")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "audio.cpp"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([cc, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=90)

    def test_exact_resampler_lifecycle(self):
        source = LIFECYCLE_FIXTURE
        for prefix in ("static void audio_resampler_init(bool startup)", "void retro_unload_game()"):
            old, new = next((old, new) for path, old, new in PATCHES["gambatte"] if old.startswith(prefix))
            self.assertEqual(source.count(old), 1)
            source = source.replace(old, new)
        cc = shutil.which("c++")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "lifecycle.cpp"
            path.write_text(LIFECYCLE_PREAMBLE + source + LIFECYCLE_HARNESS)
            binary = path.with_suffix("")
            subprocess.run([cc, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-Wno-missing-field-initializers", "-fsanitize=undefined",
                            "-fno-sanitize-recover=all", str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=90)

    def test_public_profile_patch_application(self):
        for core, mandatory_count in (("gambatte", 7), ("race", 5)):
            self.assertIn(core, COMPATIBILITY_HOTPATH_CORES)
            self.assertEqual(sum(remaining_compatibility_patch(core, path, old)
                                 for path, old, new in PATCHES[core]), mandatory_count)
            for profile in ("baseline", "optimized", "optimized-a57"):
                with self.subTest(core=core, profile=profile), tempfile.TemporaryDirectory() as temp:
                    root = Path(temp)
                    files, expected, sources = {}, {}, set()
                    for path, old, new in PATCHES[core]:
                        selected = profile != "baseline" or remaining_compatibility_patch(core, path, old)
                        files[path] = files.get(path, "") + "\n/* fixture */\n" + old + "\n"
                        expected[path] = expected.get(path, "") + "\n/* fixture */\n" + (new if selected else old) + "\n"
                        if selected:
                            sources.add(path)
                    for path, source in files.items():
                        target = root / path
                        target.parent.mkdir(parents=True, exist_ok=True)
                        target.write_bytes(source.encode())
                    self.assertEqual(patched_sources(core, "arm64-v8a", profile), sources)
                    script = Path(__file__).with_name("core_build_policy.py")
                    subprocess.run([sys.executable, str(script), "prepare-hotpaths", "--root", str(root),
                                    "--core", core, "--profile", profile], check=True)
                    for path, source in expected.items():
                        self.assertEqual((root / path).read_bytes(), source.encode())

if __name__ == "__main__":
    unittest.main()
