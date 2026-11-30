"""Check Gearcoleco's shared VFS, file and memory loading paths."""
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch
from core_hotpath_patches import patched_sources
from core_build_policy import COMPATIBILITY_HOTPATH_CORES

PREAMBLE = r"""#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <new>
#include <vector>
#include <algorithm>
#include <unistd.h>
using u8=uint8_t;using s64=int64_t;
#define SafeDeleteArray(p) do {delete[] p;p=NULL;} while(0)
#define IsValidPointer(p) ((p)!=NULL)
#define fopen_utf8 fopen
#define RETRO_VFS_FILE_ACCESS_READ 1
#define RETRO_VFS_FILE_ACCESS_HINT_NONE 0
struct retro_vfs_file_handle {size_t pos;};
struct retro_vfs_interface {retro_vfs_file_handle* (*open)(const char*,unsigned,unsigned);s64 (*size)(retro_vfs_file_handle*);s64 (*read)(retro_vfs_file_handle*,void*,uint64_t);int (*close)(retro_vfs_file_handle*);};
struct retro_game_info {const char *path;const void *data;size_t size;};
static retro_vfs_interface *vfs_interface;
static int config;
static std::vector<u8> expected;
struct Core {int calls=0;bool result=true;bool LoadROMFromBuffer(const u8*p,int n,int*){++calls;assert(n>=0&&(size_t)n==expected.size()&&std::equal(expected.begin(),expected.end(),p));return result;}bool LoadROM(const char*,int*){++calls;return result;}};
static Core instance,*core=&instance;
static bool fail_alloc=false;
void* operator new[](size_t n,const std::nothrow_t&) noexcept {if(fail_alloc)return NULL;try{return ::operator new[](n);}catch(...){return NULL;}}
"""
HARNESS = r"""static retro_vfs_file_handle handle;
static s64 declared;
static size_t chunk,cut;
static int opens,closes,reads,mode,close_result;static bool open_fail;
static retro_vfs_file_handle* vopen(const char*,unsigned,unsigned){++opens;handle.pos=0;return open_fail?NULL:&handle;}
static s64 vsize(retro_vfs_file_handle*){return declared;}
static s64 vread(retro_vfs_file_handle*h,void*p,uint64_t n){++reads;if(h->pos>=cut){if(mode==1)return -1;if(mode==2)return INT64_MAX;return 0;}size_t take=std::min({(size_t)n,chunk,cut-h->pos,expected.size()-h->pos});memcpy(p,expected.data()+h->pos,take);h->pos+=take;return take;}
static int vclose(retro_vfs_file_handle*){++closes;return close_result;}
static retro_vfs_interface vfs={vopen,vsize,vread,vclose};
static void reset(size_t n){expected.resize(n);for(size_t i=0;i<n;i++)expected[i]=(u8)(i*13+1);declared=n;chunk=n;cut=n;opens=closes=reads=mode=close_result=0;open_fail=fail_alloc=false;instance.calls=0;instance.result=true;vfs_interface=&vfs;}
int main(){unsigned cases=0;
 for(size_t n: {1u,2u,7u,32u,257u,1024u})for(size_t step: {1u,2u,7u,256u,4096u})for(size_t cutoff: {0u,1u,3u,128u,2048u})for(int err=0;err<3;err++)for(int close_err=0;close_err<2;close_err++)for(int direct=0;direct<2;direct++){
  reset(n);chunk=step;cut=std::min(n,cutoff);mode=err;close_result=close_err;retro_game_info info={"fake",NULL,0};bool ok=cut==n&&!close_err;
  if(direct){assert(load_rom(&info)==ok);assert(instance.calls==int(ok));}else{u8*data=(u8*)1;size_t size=999;assert(read_game_info(&info,&data,&size)==ok);if(ok){assert(size==n&&!memcmp(data,expected.data(),n));delete[] data;}else assert(!data&&!size);}
  assert(opens==1&&closes==1);++cases;
 }
 for(s64 n: {s64(-1),s64(0),s64(0x80000000),INT64_MAX}){reset(8);declared=n;u8*p=(u8*)1;size_t z=999;assert(!read_file("x",&p,&z)&&!p&&!z&&opens==1&&closes==1&&reads==0);++cases;}
 reset(8);fail_alloc=true;u8*p=(u8*)1;size_t z=999;assert(!read_file("x",&p,&z)&&!p&&!z&&closes==1&&reads==0);retro_game_info info={"fake",expected.data(),expected.size()};assert(!read_game_info(&info,&p,&z)&&!p&&!z);info.size=0x80000000ull;assert(!load_rom(&info)&&instance.calls==0);assert(!read_game_info(&info,&p,&z)&&!p&&!z);++cases;
 reset(8);open_fail=true;assert(!read_file("x",&p,&z)&&opens==1&&closes==0);++cases;
 reset(8);info.size=expected.size();assert(load_rom(&info)&&instance.calls==1&&opens==0);assert(read_game_info(&info,&p,&z)&&z==expected.size()&&!memcmp(p,expected.data(),z));delete[]p;++cases;
 reset(128);vfs_interface=NULL;char name[]="/tmp/gear-read-XXXXXX";int fd=mkstemp(name);assert(fd>=0);assert(write(fd,expected.data(),expected.size())==(ssize_t)expected.size());close(fd);assert(read_file(name,&p,&z)&&z==expected.size()&&!memcmp(p,expected.data(),z));delete[]p;fail_alloc=true;assert(!read_file(name,&p,&z)&&!p&&!z);unlink(name);++cases;
 printf("%u file and ROM loading scenarios passed\n",cases);
}
"""

class GearcolecoLoaderTest(unittest.TestCase):
    def test_exact_loader(self):
        prefixes = ("static bool read_file(", "static bool read_game_info(", "static bool load_rom(")
        blocks = [next(new for path, old, new in PATCHES["gearcoleco"]
                       if old.startswith(prefix)) for prefix in prefixes]
        source = PREAMBLE + "".join(blocks) + HARNESS
        cc = shutil.which("c++")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "loader.cpp"
            path.write_text(source)
            binary = path.with_suffix("")
            subprocess.run([cc, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True, timeout=90)

    def test_public_profile_loader(self):
        core = "gearcoleco"
        path = "platforms/libretro/libretro.cpp"
        self.assertIn(core, COMPATIBILITY_HOTPATH_CORES)
        mandatory = [(p, old, new) for p, old, new in PATCHES[core]
                     if p == path and remaining_compatibility_patch(core, p, old)]
        self.assertEqual(len(mandatory), 4)
        definitions = [(old, new) for _, old, new in mandatory if old.startswith("static bool ")]
        self.assertEqual(len(definitions), 3)
        for old, new in definitions:
            self.assertEqual(old.splitlines()[1], "{")
            self.assertEqual(new.splitlines()[1], "{")
            self.assertNotIn("void retro_init(void)", old)
            self.assertNotIn("void retro_deinit(void)", old)
        self.assertEqual(patched_sources(core, "arm64-v8a", "baseline"), {path, "src/GearcolecoCore.cpp"})
        for profile in ("baseline", "optimized", "optimized-a57"):
            self.assertIn(path, patched_sources(core, "arm64-v8a", profile))
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            target = root / path
            target.parent.mkdir(parents=True)
            # Preserve the declarations and unrelated frontend lifecycle between
            # declarations and definitions, including on the compatibility-only path.
            untouched = ("static bool read_file(const char* path, u8** data, size_t* size);\n"
                         "static bool read_game_info(const struct retro_game_info* info, u8** data, size_t* size);\n"
                         "void retro_init(void) { /* sentinel */ }\n"
                         "void retro_deinit(void) { /* sentinel */ }\n")
            target.write_bytes((untouched + "".join(old + "\n/* fixture */\n" for _, old, new in mandatory)).encode())
            video = root / "src/GearcolecoCore.cpp"
            video.parent.mkdir(parents=True)
            video_changes = [(old, new) for p, old, new in PATCHES[core]
                             if p == "src/GearcolecoCore.cpp" and remaining_compatibility_patch(core, p, old)]
            self.assertEqual(len(video_changes), 4)
            video.write_text("".join(old + "\n/* fixture */\n" for old, new in video_changes))
            script = Path(__file__).with_name("core_build_policy.py")
            subprocess.run([sys.executable, str(script), "prepare-hotpaths", "--root", str(root),
                            "--core", core, "--profile", "baseline"], check=True)
            self.assertEqual(target.read_bytes(),
                             (untouched + "".join(new + "\n/* fixture */\n" for _, old, new in mandatory)).encode())
            self.assertEqual(video.read_text(), "".join(new + "\n/* fixture */\n" for old, new in video_changes))

if __name__ == "__main__":
    unittest.main()
