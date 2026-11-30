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
