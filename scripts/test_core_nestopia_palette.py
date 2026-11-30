"""Nestopia custom palette reads tolerate short reads without stale colors."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch

PREAMBLE = r"""#include <cassert>
#include <stdint.h>
#include <cstdio>
#include <cstring>
struct RFILE { unsigned size, offset, step, mode, calls; };
static int64_t filestream_read(RFILE *f, void *ptr, size_t count)
{
   ++f->calls;
   if (f->offset == f->size)
      return f->mode == 1 ? -1 : f->mode == 2 ? INT64_MAX : 0;
   unsigned n = f->size - f->offset;
   if (n > f->step) n = f->step;
   if (n > count) n = count;
   for (unsigned i=0;i<n;++i) static_cast<unsigned char*>(ptr)[i]=(f->offset+i)&255;
   f->offset+=n;
   return n;
}
"""
HARNESS = r"""int main()
{
   unsigned cases=0;
   for (unsigned size=0;size<=193;++size)
      for (unsigned step=1;step<=193;++step)
         for (unsigned mode=0;mode<3;++mode)
         {
            RFILE f={size,0,step,mode,0};
            unsigned char buf[194];memset(buf,0x55,sizeof(buf));
            const bool valid=ambient_nestopia_read_palette(&f,buf+1,192);
            assert(valid==(size>=192));
            assert(buf[0]==0x55 && buf[193]==0x55);
            const unsigned written=size<192?size:192;
            assert(f.offset==written);
            for(unsigned i=0;i<192;++i)assert(buf[i+1]==(i<written?i:0x55));
            assert(f.calls==(written+step-1)/step+(valid?0:1));
            ++cases;
         }
   printf("%u palette read checks passed\n",cases);
}
"""

class NestopiaPaletteTest(unittest.TestCase):
    def test_native(self):
        path, old, new = next(p for p in PATCHES["nestopia"]
                              if p[2].startswith("static bool ambient_nestopia_read_palette"))
        self.assertTrue(remaining_compatibility_patch("nestopia",path,old))
        self.assertTrue(new.endswith(old))
        helper=new[:-len(old)]
        cxx=shutil.which("c++")
        self.assertIsNotNone(cxx)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"palette.cpp"
            path.write_text(PREAMBLE+helper+HARNESS)
            subprocess.run([cxx,"-std=c++98","-O1","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            "-no-pie",str(path),"-o",str(path.with_suffix(""))],check=True)
            subprocess.run([str(path.with_suffix(""))],check=True)

if __name__=="__main__":
    unittest.main()
