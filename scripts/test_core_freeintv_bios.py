"""Read real BIOS fixture files with stdio and a short-read libretro VFS stub."""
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
unsigned int Memory[65536];
static void OSD_drawText(int a,int b,const char *s){(void)a;(void)b;(void)s;}
#ifdef __LIBRETRO__
typedef FILE RFILE;
#define RETRO_VFS_FILE_ACCESS_READ 1
#define RETRO_VFS_FILE_ACCESS_HINT_NONE 0
static unsigned int max_chunk=97;
static RFILE *filestream_open(const char *p,int a,int b){(void)a;(void)b;return fopen(p,"rb");}
static int64_t filestream_read(RFILE *p,void *b,int64_t n){if(n>max_chunk)n=max_chunk;return (int64_t)fread(b,1,(size_t)n,p);}
static int filestream_error(RFILE *p){return ferror(p);}
static int filestream_close(RFILE *p){return fclose(p);}
#endif
"""
HARNESS = r"""
static void create(const char *p,unsigned n,unsigned salt){FILE *f=fopen(p,"wb");assert(f);for(unsigned i=0;i<n;++i)assert(fputc((i*37u+salt)&255u,f)!=EOF);assert(!fclose(f));}
static void check(int ok){for(unsigned i=0;i<65536;i++){unsigned v=0xababababu;if(ok&&i>=0x1000&&i<0x2000){unsigned j=2*(i-0x1000);v=(((j*37u+3)&255u)<<8)|(((j+1)*37u+3)&255u);}if(ok&&i>=0x3000&&i<0x3800)v=((i-0x3000)*37u+17)&255u;assert(Memory[i]==v);}}
int main(int argc,char **argv){assert(argc==3);const unsigned exec_sizes[]={0,1,8191,8192,8193},grom_sizes[]={0,1,2047,2048,2049};for(unsigned e=0;e<5;e++)for(unsigned g=0;g<5;g++){create(argv[1],exec_sizes[e],3);create(argv[2],grom_sizes[g],17);memset(Memory,0xab,sizeof Memory);const int ok=e==3&&g==3;assert(loadBios(argv[1],argv[2])==ok);check(ok);}create(argv[1],8192,3);create(argv[2],2048,17);for(int i=0;i<32;i++){memset(Memory,0xab,sizeof Memory);assert(loadBios(argv[1],argv[2]));check(1);}memset(Memory,0xab,sizeof Memory);assert(!loadBios(NULL,argv[2]));check(0);assert(!loadBios(argv[1],NULL));check(0);assert(!remove(argv[2]));assert(!loadBios(argv[1],argv[2]));check(0);puts("60 complete memory comparisons: exact/missing/truncated/oversize BIOS and reloads");}
"""


class FreeIntvBiosTest(unittest.TestCase):
    def test_native(self):
        patches = [(path,old,new) for path,old,new in PATCHES["freeintv"]
                   if path == "src/intv.c" and "ambient_freeintv_read_bios" in new]
        self.assertEqual(len(patches),1)
        path,old,code = patches[0]
        self.assertTrue(remaining_compatibility_patch("freeintv",path,old))
        compiler = shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "bios.c"
            path.write_text(PREAMBLE + code + "\n" + HARNESS)
            for flags in ([],["-D__LIBRETRO__"]):
                exe = path.with_suffix("")
                subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                                "-fsanitize=undefined","-fno-sanitize-recover=all",
                                *flags,str(path),"-o",str(exe)],check=True)
                subprocess.run([str(exe),str(path.parent/"exec.bin"),str(path.parent/"grom.bin")],
                               check=True,timeout=90)


if __name__ == "__main__":
    unittest.main()
