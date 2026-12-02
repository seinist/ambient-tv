"""ProSystem BupChip resampling: exact interpolation and final-frame bounds."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_remaining import PATCHES

ORIGINAL = r"""
static short sound_Lerp(short a, short b, float t) {
   return (short)floorf((float)a + (float)(b - a) * t + 0.5f);
}

static void sound_ResampleBupChip(const short* source, short* target, int length)
{
   int targetIndex;
   uint32_t bupchipBufferSize = CORETONE_BUFFER_SAMPLES * 4;

   for(targetIndex = 0; targetIndex < length; targetIndex++)
   {
      float t;
      int channel;
      float sourceIndex = (float)targetIndex / (float)length * (float)bupchipBufferSize;
      uint32_t sourceLo = (uint32_t)floorf(sourceIndex), sourceHi = (uint32_t)ceilf(sourceIndex);
      if(sourceHi >= bupchipBufferSize)
         sourceHi = bupchipBufferSize;
      t = sourceIndex - (float)sourceLo;

      for (channel = 0; channel < 2; channel++)
      {
         int sample = sound_Lerp(source[sourceLo * 2 + channel], source[sourceHi * 2 + channel], t);
         sample += target[targetIndex * 2 + channel];
         if(sample > INT16_MAX)
            sample = INT16_MAX;
         else if(sample < INT16_MIN)
            sample = INT16_MIN;
         target[targetIndex * 2 + channel] = sample;
      }
   }
}

"""

HARNESS = r"""
static uint32_t seed=1;
static short next(void) {
    seed=seed*1664525u+1013904223u;
    return (short)(seed>>16);
}
int main(void) {
    enum { SAMPLES=CORETONE_BUFFER_SAMPLES*4*2, MAX=2048 };
    short source[SAMPLES], saved[SAMPLES], a[2*MAX+2], b[2*MAX+2];
    for(int length=0;length<=MAX;length++) {
        for(int i=0;i<SAMPLES;i++)source[i]=i%3==0?INT16_MIN:i%3==1?INT16_MAX:next();
        memcpy(saved,source,sizeof source);
        for(int i=0;i<2*MAX+2;i++)a[i]=b[i]=next();
        reference(source,a+1,length);
        sound_ResampleBupChip(source,b+1,length);
        assert(!memcmp(a,b,sizeof a));
        assert(!memcmp(source,saved,sizeof source));
    }
}
"""


class ProsystemResampleTest(unittest.TestCase):
    def test_default_profile_only_applies_safe_resampler(self):
        # The full NEON recipe has other required anchors which are deliberately
        # absent from this fixture. The baseline CLI must apply only this fix.
        old,new=next((old,new) for path,old,new in PATCHES["prosystem"]
                     if path=="core/libretro.c" and "uint32_t sourceLo =" in old)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"core/libretro.c"
            path.parent.mkdir()
            path.write_text(ORIGINAL)
            policy=Path(__file__).with_name("core_build_policy.py")
            import sys
            subprocess.run([sys.executable,str(policy),"prepare-hotpaths",
                            "--root",temp,"--core","prosystem","--profile","baseline"],check=True)
            self.assertEqual(path.read_text(),ORIGINAL.replace(old,new))

    def test_bupchip_interpolation(self):
        old,new=next((old,new) for path,old,new in PATCHES["prosystem"]
                     if path=="core/libretro.c" and "uint32_t sourceLo =" in old)
        self.assertEqual(ORIGINAL.count(old),1)
        candidate=ORIGINAL.replace(old,new)
        # Keep the independent original floor/ceil implementation, correcting
        # only its one-past-end access to establish the safe reference.
        reference=ORIGINAL[ORIGINAL.index("static void sound_ResampleBupChip"):]
        reference=reference.replace("sound_ResampleBupChip","reference").replace(
            "sourceHi = bupchipBufferSize;",
            "sourceHi = bupchipBufferSize - 1;")
        reference=reference.replace("      t = sourceIndex - (float)sourceLo;",
            "      if(sourceLo >= bupchipBufferSize) sourceLo = bupchipBufferSize - 1;\n"
            "      t = sourceHi == sourceLo ? 0.0f : sourceIndex - (float)sourceLo;")
        cc=shutil.which("cc")
        self.assertIsNotNone(cc)
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)/"test.c"
            path.write_text("#include <stdint.h>\n#include <math.h>\n#include <assert.h>\n"
                            "#include <string.h>\n#define CORETONE_BUFFER_SAMPLES 200\n"
                            +candidate+reference+HARNESS)
            binary=path.with_suffix("")
            subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=address,undefined","-fno-sanitize-recover=all",
                            str(path),"-lm","-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)


if __name__=="__main__":
    unittest.main()
