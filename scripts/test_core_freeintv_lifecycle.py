"""FreeIntv decoded-pixel ownership and teardown regression."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
static unsigned decode_count, decode_freed, alloc_count, free_count, reset_count;
static int fail_alloc;
static void *tracked_malloc(size_t n) {if(fail_alloc)return NULL;void *p=malloc(n);if(p)++alloc_count;return p;}
static void tracked_free(void *p){if(p)++free_count;free(p);}
static void stbi_image_free(void *p){assert(p);++decode_freed;free(p);}
static unsigned char *decoded(void){unsigned char *p=malloc(8);assert(p);++decode_count;for(unsigned i=0;i<8;++i)p[i]=(unsigned char)(i*17);return p;}
static unsigned int *overlay_buffer,*controller_base,*banner_buffer;
static void *multi_screen_buffer;
static int overlay_loaded,controller_base_loaded,banner_loaded;
static char current_rom_path[512];
static int hotspot_pressed[12],toggle_button_pressed,last_toggle_button_state;
static bool paused,keyboardDown,keyboardChange;
static int keyboardState,joypad0[20],joypad1[20],joypre0[20],joypre1[20];
static double audioBufferPos,ivoiceBufferPos;
static unsigned int frame[352*224];
static unsigned psg_count,voice_count;
static void Reset(void){++reset_count;}
static void MemoryInit(void){++reset_count;}
static void PSGInit(void){assert(reset_count==2*(psg_count+1));++psg_count;}
static int ivoice_init(int pal,double scale){assert(!pal&&scale==1.0&&psg_count==voice_count+1);++voice_count;return 0;}
#define malloc tracked_malloc
#define free tracked_free
"""
HARNESS = r"""
int main(void) {
    assert(!ambient_freeintv_take_rgba(NULL,2,1));
    for (unsigned trial=0;trial<1024;++trial) {
        assert(!ambient_freeintv_take_rgba(decoded(),0,1));
        assert(!ambient_freeintv_take_rgba(decoded(),2,-1));
        fail_alloc=1;assert(!ambient_freeintv_take_rgba(decoded(),2,1));fail_alloc=0;
        overlay_buffer=ambient_freeintv_take_rgba(decoded(),2,1);
        controller_base=ambient_freeintv_take_rgba(decoded(),2,1);
        banner_buffer=ambient_freeintv_take_rgba(decoded(),2,1);
        assert(overlay_buffer&&controller_base&&banner_buffer);
        assert(overlay_buffer[0]==0x33001122u&&overlay_buffer[1]==0x77445566u);
        assert(!memcmp(overlay_buffer,controller_base,8)&&!memcmp(overlay_buffer,banner_buffer,8));
        multi_screen_buffer=malloc(32);assert(multi_screen_buffer);
        overlay_loaded=controller_base_loaded=banner_loaded=1;
        strcpy(current_rom_path,"game.rom");memset(hotspot_pressed,1,sizeof hotspot_pressed);
        toggle_button_pressed=last_toggle_button_state=1;
        paused=keyboardDown=keyboardChange=true;keyboardState=13;
        memset(joypad0,1,sizeof joypad0);memset(joypad1,2,sizeof joypad1);
        memset(joypre0,3,sizeof joypre0);memset(joypre1,4,sizeof joypre1);
        memset(frame,0xcd,sizeof frame);audioBufferPos=123.5;ivoiceBufferPos=345.5;
        quit(0);quit(0);
        assert(!overlay_buffer&&!controller_base&&!banner_buffer&&!multi_screen_buffer);
        assert(!overlay_loaded&&!controller_base_loaded&&!banner_loaded&&!current_rom_path[0]);
        assert(!toggle_button_pressed&&!last_toggle_button_state);
        for(unsigned j=0;j<12;++j)assert(!hotspot_pressed[j]);
        assert(!paused&&!keyboardDown&&!keyboardChange&&!keyboardState);
        assert(audioBufferPos==0.0&&ivoiceBufferPos==0.0);
        for(unsigned j=0;j<20;++j)assert(!joypad0[j]&&!joypad1[j]&&!joypre0[j]&&!joypre1[j]);
        for(unsigned j=0;j<352*224;++j)assert(!frame[j]);
        assert(decode_count==decode_freed&&alloc_count==free_count);
    }
    assert(reset_count==4096&&psg_count==2048&&voice_count==2048);
    puts("1024 ownership/failure/unload cycles; 6144 decode allocations released");
}
"""


class FreeIntvLifecycleTest(unittest.TestCase):
    def test_native(self):
        patches = [(old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/libretro.c" and remaining_compatibility_patch("freeintv",path,old)]
        self.assertEqual(len(patches), 10)
        helper = next(new for old,new in patches
                      if old.startswith("static void load_controller_base")).split("static void load_controller_base")[0]
        cleanup = next(new for old,new in patches if old.startswith("void quit(int state)"))
        for prefix in ("bool retro_serialize", "bool retro_unserialize"):
            serializer = next(new for old,new in patches if old.startswith(prefix))
            self.assertLess(serializer.index("if (!data || size < sizeof(struct serialized))"),
                            serializer.index("all = "))
        for prefix in ("static void load_controller_base", "static void load_banner",
                       "static void load_overlay_for_rom"):
            loader = next(new for old,new in patches if old.startswith(prefix))
            self.assertIn("ambient_freeintv_take_rgba(", loader)
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "lifecycle.c"
            path.write_text(PREAMBLE + helper + cleanup + "\n" + HARNESS)
            exe = path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)


    def test_startup_asset_routing(self):
        old, loader = next((old,new) for path,old,new in PATCHES["freeintv"]
                           if old.startswith("bool retro_load_game("))
        self.assertTrue(remaining_compatibility_patch("freeintv","src/libretro.c",old))
        stub = r"""
#include <assert.h>
#include <stdbool.h>
#include <string.h>
struct retro_game_info { const char *path; };
static int multi_screen_enabled, configured, loads, base, banner, overlay, hotspots, reject;
#include <stdio.h>
#define PATH_MAX_LENGTH 128
#define RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY 1
static const char *SystemPath;
static const char *configured_path="system";
static int bios_calls, bios_ok=1;
static bool Environ(unsigned command,void *out){
    assert(command==RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY);
    *(const char **)out=configured_path;return configured_path!=NULL;
}
static void fill_pathname_join(char *out,const char *dir,const char *name,size_t n){
    assert(snprintf(out,n,"%s/%s",dir,name)>0);
}
static int loadBios(const char *exec,const char *grom){
    assert(!strcmp(exec,"system/exec.bin")&&!strcmp(grom,"system/grom.bin"));
    ++bios_calls;return bios_ok;
}
static void check_variables(bool first){assert(first);multi_screen_enabled=configured;}
static int LoadGame(const char *path){assert(!strcmp(path,"rom"));++loads;return !reject;}
static void load_controller_base(void){++base;}
static void load_banner(void){++banner;}
static void load_overlay_for_rom(const char *path,const char *system){
    assert(!strcmp(path,"rom")&&!strcmp(system,"system"));++overlay;
}
static void init_overlay_hotspots(void){++hotspots;}
"""
        harness = r"""
int main(void){
    struct retro_game_info game={"rom"};
    for (int i=0;i<1024;++i){
        configured=i&1;
        assert(retro_load_game(&game));
        assert(loads==i+1);
        assert(base==(i+1)/2 && banner==base && overlay==base && hotspots==base);
    }
    configured=1; reject=1;
    assert(!retro_load_game(&game));
    assert(loads==1025 && base==512 && banner==base && overlay==base && hotspots==base);
    assert(!retro_load_game(NULL));
    game.path=NULL;
    assert(!retro_load_game(&game));
    assert(loads==1025 && bios_calls==1025);
    game.path="rom";reject=0;bios_ok=0;
    assert(!retro_load_game(&game));
    assert(loads==1025 && bios_calls==1026);
    bios_ok=1;configured_path=NULL;
    assert(!retro_load_game(&game));
    configured_path="";
    assert(!retro_load_game(&game));
    char huge[256];memset(huge,'x',sizeof huge);huge[255]=0;configured_path=huge;
    assert(!retro_load_game(&game));
    assert(loads==1025 && bios_calls==1026);
}
"""
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/"startup.c"
            path.write_text(stub+loader+harness)
            exe=path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=30)

    def test_public_profile_patch_application(self):
        import sys
        from core_build_policy import COMPATIBILITY_HOTPATH_CORES
        from core_hotpath_patches import patched_sources
        self.assertIn("freeintv", COMPATIBILITY_HOTPATH_CORES)
        patches = PATCHES["freeintv"]
        for profile in ("baseline","optimized","optimized-a57"):
            with self.subTest(profile=profile), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                files, expected, sources = {}, {}, set()
                for path,old,new in patches:
                    selected = profile != "baseline" or remaining_compatibility_patch("freeintv",path,old)
                    files[path] = files.get(path,"") + "\n/* fixture */\n" + old + "\n"
                    expected[path] = expected.get(path,"") + "\n/* fixture */\n" + (new if selected else old) + "\n"
                    if selected:
                        sources.add(path)
                self.assertEqual(patched_sources("freeintv","arm64-v8a",profile), sources)
                self.assertEqual("src/stic.c" in sources, profile != "baseline")
                self.assertTrue({"src/cart.c","src/intv.c","src/intv.h","src/libretro.c","src/psg.c","src/ivoice.c","src/cp1610.c"} <= sources)
                for path,source in files.items():
                    target = root / path
                    target.parent.mkdir(parents=True,exist_ok=True)
                    target.write_bytes(source.encode())
                script = Path(__file__).with_name("core_build_policy.py")
                subprocess.run([sys.executable,str(script),"prepare-hotpaths","--root",str(root),
                                "--core","freeintv","--profile",profile],check=True)
                for path,source in expected.items():
                    self.assertEqual((root/path).read_bytes(),source.encode())

if __name__ == "__main__":
    unittest.main()
