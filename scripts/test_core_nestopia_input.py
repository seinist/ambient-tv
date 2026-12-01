"""Nestopia input mapping and selective auxiliary polling."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""#include <cassert>
#include <stdint.h>
#include <cstdio>
enum { RETRO_DEVICE_ID_JOYPAD_B,RETRO_DEVICE_ID_JOYPAD_Y,RETRO_DEVICE_ID_JOYPAD_SELECT,RETRO_DEVICE_ID_JOYPAD_START,RETRO_DEVICE_ID_JOYPAD_UP,RETRO_DEVICE_ID_JOYPAD_DOWN,RETRO_DEVICE_ID_JOYPAD_LEFT,RETRO_DEVICE_ID_JOYPAD_RIGHT,RETRO_DEVICE_ID_JOYPAD_A,RETRO_DEVICE_ID_JOYPAD_X };
namespace Core { namespace Input { namespace Controllers { struct Pad { enum { A=1,B=2,SELECT=4,START=8,UP=16,DOWN=32,LEFT=64,RIGHT=128 }; }; } } }
enum { RETRO_DEVICE_MOUSE=2, RETRO_DEVICE_POINTER=6, RETRO_DEVICE_LIGHTGUN=4 };
enum { RETRO_DEVICE_ID_MOUSE_X=0, RETRO_DEVICE_ID_MOUSE_Y=1, RETRO_DEVICE_ID_MOUSE_LEFT=2 };
enum { RETRO_DEVICE_ID_POINTER_X=0, RETRO_DEVICE_ID_POINTER_Y=1, RETRO_DEVICE_ID_POINTER_PRESSED=2 };
enum { RETRO_DEVICE_ID_LIGHTGUN_IS_OFFSCREEN=15, RETRO_DEVICE_ID_LIGHTGUN_SCREEN_X=13, RETRO_DEVICE_ID_LIGHTGUN_SCREEN_Y=14, RETRO_DEVICE_ID_LIGHTGUN_TRIGGER=2, RETRO_DEVICE_ID_LIGHTGUN_RELOAD=16 };
static enum { ARKANOID_DEVICE_MOUSE, ARKANOID_DEVICE_POINTER } arkanoid_device;
static enum { ZAPPER_DEVICE_LIGHTGUN, ZAPPER_DEVICE_MOUSE, ZAPPER_DEVICE_POINTER } zapper_device;
static int16_t aux_mouse_dx, aux_mouse_dy, aux_mouse_left, aux_pointer_x, aux_pointer_y, aux_pointer_pressed, aux_gun_offscreen, aux_gun_x, aux_gun_y, aux_gun_trigger, aux_gun_reload;
static unsigned calls[8][32];
static int16_t input_state_cb(unsigned p,unsigned dev,unsigned index,unsigned id){assert(p==1&&index==0);++calls[dev][id];return (int16_t)(dev*32+id+1);}
"""
HARNESS = r"""static unsigned original(uint16_t ret,bool shifted,bool turbo){
    const unsigned ids[2][10]={{8,0,9,1,2,3,4,5,6,7},{0,1,8,9,2,3,4,5,6,7}};
    const unsigned vals[10]={1,2,1,2,4,8,16,32,64,128};
    unsigned buttons=0;
    for(unsigned i=0;i<10;i++)if(ret&(1u<<ids[shifted][i]))buttons|=vals[i];
    for(unsigned i=2;i<4;i++)if(ret&(1u<<ids[shifted][i])){if(turbo)buttons&=~vals[i];else buttons|=vals[i];}
    return buttons;
}
static void check(unsigned dev,unsigned id,int16_t actual,bool enabled){assert(calls[dev][id]==unsigned(enabled));assert(actual==(enabled?(int)(dev*32+id+1):0));}
int main(){
    unsigned mappings=0,aux=0;
    for(unsigned ret=0;ret<65536;ret++)for(unsigned shifted=0;shifted<2;shifted++)for(unsigned turbo=0;turbo<2;turbo++){
        assert(ambient_nestopia_map_pad(ret,shifted,turbo)==original(ret,shifted,turbo));++mappings;
    }
    for(unsigned round=0;round<1000;round++)for(unsigned p=0;p<2;p++)for(unsigned g=0;g<2;g++)for(unsigned a=0;a<2;a++)for(unsigned z=0;z<3;z++){
        arkanoid_device=a?ARKANOID_DEVICE_POINTER:ARKANOID_DEVICE_MOUSE;
        zapper_device=z==0?ZAPPER_DEVICE_LIGHTGUN:z==1?ZAPPER_DEVICE_MOUSE:ZAPPER_DEVICE_POINTER;
        for(unsigned d=0;d<8;d++)for(unsigned i=0;i<32;i++)calls[d][i]=0;
        ambient_nestopia_poll_aux(p,g);
        const bool m=(p&&a==0)||(g&&z==1),ptr=(p&&a==1)||(g&&z==2),gun=g&&z==0;
        check(2,0,aux_mouse_dx,m);check(2,1,aux_mouse_dy,m);check(2,2,aux_mouse_left,m);
        check(6,0,aux_pointer_x,ptr);check(6,1,aux_pointer_y,ptr);check(6,2,aux_pointer_pressed,ptr);
        check(4,15,aux_gun_offscreen,gun);check(4,13,aux_gun_x,gun);check(4,14,aux_gun_y,gun);check(4,2,aux_gun_trigger,gun);check(4,16,aux_gun_reload,gun);
        unsigned total=0;for(unsigned d=0;d<8;d++)for(unsigned i=0;i<32;i++)total+=calls[d][i];assert(total==3u*m+3u*ptr+5u*gun);++aux;
    }
    printf("%u mapping comparisons, %u auxiliary configurations passed\n",mappings,aux);
}"""

class NestopiaInputTest(unittest.TestCase):
    def test_native(self):
        patches = PATCHES["nestopia"]
        def helper(name):
            path, old, new = next(p for p in patches if p[2].startswith(name))
            self.assertFalse(remaining_compatibility_patch("nestopia",path,old))
            self.assertTrue(new.endswith(old))
            return new[:-len(old)]
        mapping=helper("static inline unsigned ambient_nestopia_map_pad")
        auxiliary=helper("static void ambient_nestopia_poll_aux")
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"input.cpp"
            path.write_text(PREAMBLE+mapping+auxiliary+HARNESS)
            subprocess.run([cxx,"-std=c++98","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(path.with_suffix(""))],check=True)
            subprocess.run([str(path.with_suffix(""))],check=True)

if __name__=="__main__":
    unittest.main()
