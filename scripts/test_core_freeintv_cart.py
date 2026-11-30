"""Run the actual FreeIntv cartridge loader with stdio and a libretro VFS stub."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
int data[0x20000],size,pos;
unsigned int Memory[65536];
static unsigned char input[0x20001];
static int length, offset, max_chunk, fail_at, reads;
static int reader(void *p,unsigned char *out,int n){(void)p;++reads;if(fail_at>=0&&offset>=fail_at)return -1;if(n>max_chunk)n=max_chunk;if(n>length-offset)n=length-offset;memcpy(out,input+offset,n);offset+=n;return n;}
static void OSD_drawText(int a,int b,const char *s){(void)a;(void)b;(void)s;}
static void OSD_drawInt(int a,int b,int c,int d){(void)a;(void)b;(void)c;(void)d;}
int isIntellicart(void),isROM(void),loadIntellicart(void);
static int getLoadMethod(void){return 0;}
static void load0(void){} static void load1(void){} static void load2(void){} static void load3(void){} static void load4(void){} static void load5(void){} static void load6(void){} static void load7(void){} static void load8(void){} static void load9(void){}
#ifdef __LIBRETRO__
typedef FILE RFILE;
#define RETRO_VFS_FILE_ACCESS_READ 1
#define RETRO_VFS_FILE_ACCESS_HINT_NONE 0
static RFILE *filestream_open(const char *p,int a,int b){(void)a;(void)b;return fopen(p,"rb");}
static int64_t filestream_read(RFILE *p,void *b,int64_t n){return (int64_t)fread(b,1,(size_t)n,p);}
static int filestream_error(RFILE *p){return ferror(p);}
static int filestream_close(RFILE *p){return fclose(p);}
#endif
"""
HARNESS = r"""
static void reset_reader(int n,int step,int fail){length=n;offset=reads=0;max_chunk=step;fail_at=fail;}
int main(void){
    for(int i=0;i<(int)sizeof input;i++)input[i]=(unsigned char)(i*17+3);
    int sizes[]={0,1,2,255,256,4095,4096,4097,131071,131072,131073};
    int chunks[]={1,3,127,4096};
    for(unsigned a=0;a<sizeof sizes/sizeof *sizes;a++)for(unsigned b=0;b<sizeof chunks/sizeof *chunks;b++){
        int n=sizes[a];reset_reader(n,chunks[b],-1);assert(ambient_cart_read(NULL,reader)==(n>0&&n<=131072));
        if(n>0&&n<=131072){assert(size==n&&pos==0);for(int i=0;i<n;i++)assert(data[i]==input[i]);}else assert(size==0);
        if(n>0){reset_reader(n,chunks[b],n/2);assert(!ambient_cart_read(NULL,reader)&&!size);}
    }
    /* two segments, second at the top of address space; all truncations fail atomically. */
    int n=3+2*(2+512+2);memset(input,0,n);input[0]=0xa8;input[1]=2;input[2]=253;input[3]=0x50;input[4]=0x50;input[519]=0xff;input[520]=0xff;
    for(int j=0;j<512;j++){input[5+j]=(unsigned char)j;input[521+j]=(unsigned char)(j^0x55);}
    for(int cut=0;cut<=n;cut++){
        reset_reader(cut,17,-1);ambient_cart_read(NULL,reader);memset(Memory,0xab,sizeof Memory);
        int ok=loadIntellicart();assert(ok==(cut==n));
        for(int i=0;i<65536;i++){unsigned v=0xababababu;if(ok&&i>=0x5000&&i<=0x50ff){int j=(i-0x5000)*2;v=(input[5+j]<<8)|input[6+j];}if(ok&&i>=0xff00){int j=(i-0xff00)*2;v=(input[521+j]<<8)|input[522+j];}assert(Memory[i]==v);}
    }
    reset_reader(n,4096,-1);assert(ambient_cart_read(NULL,reader));data[519]=255;data[520]=254;assert(!loadIntellicart());
    data[520]=255;data[2]=0;assert(!loadIntellicart());
    assert(!LoadCart(NULL));assert(!LoadCart("/nonexistent-freeintv-file"));
    puts("44 read combinations, 40 error injections, 1036 truncation/full cases, full memory comparisons passed");
}
"""


class FreeIntvCartTest(unittest.TestCase):
    def test_native(self):
        patches = [(path,old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/cart.c" or old.startswith("void LoadGame(")]
        self.assertEqual(len(patches),5)
        for path,old,new in patches:
            self.assertTrue(remaining_compatibility_patch("freeintv",path,old))
        code = next(new for path,old,new in patches if "ambient_cart_read(" in new)
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "cart.c"
            path.write_text(PREAMBLE + code + "\n" + HARNESS)
            for flags in ([],["-D__LIBRETRO__"]):
                exe = path.with_suffix("")
                subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                                "-fsanitize=undefined","-fno-sanitize-recover=all",
                                *flags,str(path),"-o",str(exe)],check=True)
                subprocess.run([str(exe)],check=True,timeout=90)


if __name__ == "__main__":
    unittest.main()
