"""Nestopia load rollback, ownership and audio output reuse."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""
#include <cassert>
#include <cstdlib>
static int alive, unloads, callbacks;
struct Resource {
    Resource(){++alive;}
    ~Resource(){--alive;}
    void Unload(){++unloads;}
};
static Resource *machine, *fds, *input, *video;
static unsigned *video_buffer;
static char g_basename[8],g_rom_dir[8],*g_save_dir;
namespace Api { struct User {
    struct Callback { void Unset(){++callbacks;} };
    static Callback fileIoCallback,eventCallback;
}; }
Api::User::Callback Api::User::fileIoCallback,Api::User::eventCallback;
struct retro_game_info { const void *data; unsigned size; };
static void retro_unload_game();
"""
BODY = r"""
   if (failure==1)return false;
   video_buffer=(unsigned*)malloc(16);
   if (failure==2)return false;
   machine=new Resource;
   input=new Resource;
   if (failure==3)return false;
   fds=new Resource;
   if (failure==4)return false;
   video=new Resource;
   if (failure==5)return false;
   load_guard.committed=true;
   return true;
}
static void retro_unload_game(){
"""
END = r"""
   machine=0;
   delete input;input=0;
   delete video;video=0;
   free(video_buffer);video_buffer=0;
}
int main(){
    int data=1;
    retro_game_info valid={&data,1},empty={&data,0},missing={0,1};
    assert(!retro_load_game(0));assert(!retro_load_game(&empty));assert(!retro_load_game(&missing));
    for(unsigned repeat=0;repeat<100;++repeat){
        for(failure=1;failure<=5;++failure){
            assert(!retro_load_game(&valid));
            assert(alive==0 && !machine && !fds && !input && !video && !video_buffer);
        }
        failure=0;assert(retro_load_game(&valid));
        assert(alive==4 && !retro_load_game(&valid) && alive==4);
        retro_unload_game();assert(alive==0 && !fds && !machine);
        retro_unload_game();assert(alive==0);
    }
    assert(unloads==400 && callbacks==1400);
}
"""
class NestopiaLifecycleTest(unittest.TestCase):
    def test_native(self):
        patches=PATCHES["nestopia"]
        def get(prefix):
            p=next(p for p in patches if p[1].startswith(prefix))
            self.assertTrue(remaining_compatibility_patch("nestopia",p[0],p[1]))
            return p[2]
        guard=get("bool retro_load_game(const struct retro_game_info")
        cleanup=get("   if (machine)\n   {\n      machine->Unload();")
        source=PREAMBLE+"static unsigned failure;\n"+guard+BODY+cleanup+END
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"load.cpp"
            path.write_text(source)
            subprocess.run([cxx,"-std=c++98","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(path.with_suffix(""))],check=True)
            subprocess.run([str(path.with_suffix(""))],check=True)

if __name__=="__main__":
    unittest.main()
