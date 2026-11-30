"""Verify the exact FreeIntv audio resampler and batched callback publication."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES

# Original audio block from pinned FreeIntv; apply the production resampler
# unroll and three callback changes in their actual recipe order.
ORIGINAL = "\t\t// sample audio from buffer\r\n\t\taudioInc = 3733.5 / audioSamples;\r\n\t\tivoiceInc = 1.0;\r\n\r\n\t\tj = 0;\r\n\t\tfor(i=0; i<audioSamples; i++)\r\n\t\t{\r\n\t\t\t// Sound interpolator:\r\n\t\t\t//   The PSG module generates audio at 224010 hz (3733.5 samples per frame)\r\n\t\t\t//   Very high frequencies like 0x0001 would generate chirps on output\r\n\t\t\t//   (For example, Lock&Chase) so this code interpolates audio, making\r\n\t\t\t//   these silent as in real hardware.\r\n\t\t\taudioBufferPos += audioInc;\r\n\t\t\tk = audioBufferPos;\r\n\t\t\tl = k - j;\r\n\r\n\t\t\tc = 0;\r\n\t\t\twhile (j < k)\r\n\t\t\t\tc += PSGBuffer[j++];\r\n\t\t\tc = c / l;\r\n\t\t\t// Finally it adds the Intellivoice output (properly generated at the\r\n\t\t\t// same frequency as output)\r\n\t\t\tc = (c + ivoiceBuffer[(int) ivoiceBufferPos]) / 2;\r\n\r\n\t\t\tAudio(c, c); // Audio(left, right)\r\n\r\n\t\t\tivoiceBufferPos += ivoiceInc;\r\n\r\n\t\t\tif (ivoiceBufferPos >= ivoiceBufferSize)\r\n\t\t\t\tivoiceBufferPos = 0.0;\r\n\r\n\t\t\taudioBufferPos = audioBufferPos * (audioBufferPos<(PSGBufferSize-1));\r\n\t\t}\r\n\t\taudioBufferPos = 0.0;\r\n\t\tPSGFrame();\r\n\t\tivoiceBufferPos = 0.0;\r\n\t\tivoice_frame();"
PREAMBLE = r"""#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <stddef.h>
#define AUDIO_FREQUENCY 44100
static void (*Audio)(int16_t,int16_t);
static size_t (*AudioBatch)(const int16_t *,size_t);
static int audioSamples=735,PSGBufferSize=7467,ivoiceBufferSize=1470;
static int16_t PSGBuffer[7467],ivoiceBuffer[1470];
static double audioInc,ivoiceInc,audioBufferPos,ivoiceBufferPos;
static int psg_frames,voice_frames;
static void PSGFrame(void){++psg_frames;}
static void ivoice_frame(void){++voice_frames;}
"""
HARNESS = r"""static uint32_t seed=0x9e3779b9u;
static uint32_t rnd(void){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}
static int16_t expected[2000],captured[2000];
static int sample_calls,batch_calls,count,limit;
static void sample_cb(int16_t l,int16_t r){assert(!batch_calls&&count+2<=2000);captured[count++]=l;captured[count++]=r;++sample_calls;}
static size_t batch_cb(const int16_t *p,size_t n){
    assert(n==(size_t)audioSamples&&n<=735&&count==0&&!sample_calls&&!batch_calls);
    assert(!psg_frames&&!voice_frames);
    assert(!memcmp(expected,p,n*2*sizeof(*p)));
    const size_t accepted=n<(size_t)limit?n:(size_t)limit;
    memcpy(captured,p,accepted*2*sizeof(*p));
    count=(int)accepted*2;++batch_calls;
    return accepted;
}
static void reset(void){sample_calls=batch_calls=count=psg_frames=voice_frames=0;audioBufferPos=ivoiceBufferPos=0.0;memset(captured,0x5a,sizeof captured);}
int main(void){
    const int limits[]={735,200,0};
    for(int t=0;t<2048;t++){
        audioSamples=t%7==0?736:(t%7==1?1:t%7==2?367:735);
        for(int i=0;i<7467;i++)PSGBuffer[i]=(int16_t)rnd();
        for(int i=0;i<1470;i++)ivoiceBuffer[i]=(int16_t)rnd();
        Audio=sample_cb;AudioBatch=NULL;reset();original();assert(count==2*audioSamples&&sample_calls==audioSamples&&psg_frames==1&&voice_frames==1);memcpy(expected,captured,count*sizeof(*expected));
        for(int mode=0;mode<8;mode++){
            reset();Audio=mode<4?sample_cb:NULL;AudioBatch=mode==0||mode==7?NULL:batch_cb;
            limit=limits[(mode+2)%3];
            optimized();assert(psg_frames==1&&voice_frames==1&&audioBufferPos==0.0&&ivoiceBufferPos==0.0);
            int batch=AudioBatch&&audioSamples<=735;
            int accepted=batch?(audioSamples<limit?audioSamples:limit):(Audio?audioSamples:0);
            assert(batch_calls==batch);assert(sample_calls==(!batch&&Audio?audioSamples:0));
            assert(count==2*accepted);assert(!memcmp(expected,captured,count*sizeof(*expected)));
            for(int i=count;i<2000;i++)assert(captured[i]==0x5a5a);
        }
    }
    puts("2048 frames x eight callback modes passed; offered and accepted stereo streams verified");
}
"""

class FreeIntvAudioBatchTest(unittest.TestCase):
    def test_native(self):
        optimized=ORIGINAL
        applied=0
        for path,old,new in PATCHES["freeintv"]:
            if path=="src/libretro.c" and old in optimized:
                self.assertEqual(optimized.count(old),1)
                optimized=optimized.replace(old,new,1)
                applied+=1
        self.assertEqual(applied,4)
        self.assertIn("AudioBatch(stereo",optimized)
        source=PREAMBLE
        for name,body in (("original",ORIGINAL),("optimized",optimized)):
            source+="\nstatic void "+name+"(void){\nint i,j,k,l,c;\n"+body+"\n}\n"
        compiler=shutil.which("cc")
        self.assertIsNotNone(compiler)
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/"audio_batch.c"
            path.write_text(source+HARNESS)
            exe=path.with_suffix("")
            subprocess.run([compiler,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined","-fno-sanitize-recover=all",
                            str(path),"-o",str(exe)],check=True)
            subprocess.run([str(exe)],check=True,timeout=90)

if __name__ == "__main__":
    unittest.main()
