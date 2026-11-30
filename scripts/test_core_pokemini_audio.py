"""Run PokeMini audio lifecycle, filter, upmix and option compatibility code."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from core_hotpath_remaining import PATCHES, remaining_compatibility_patch, prepare_remaining
from core_hotpath_patches import patched_sources, replace_once

class PokeMiniAudioTest(unittest.TestCase):
    def test_audio_compatibility(self):
        patches = [p for p in PATCHES["pokemini"] if remaining_compatibility_patch("pokemini", p[0], p[1])]
        self.assertEqual(len(patches), 5)
        for profile in ("baseline", "optimized", "optimized-a57"):
            self.assertIn("libretro/libretro.c", patched_sources("pokemini", "arm64-v8a", profile))
        new = {p[1].splitlines()[0].strip():p[2] for p in patches}
        init = new["static void DeinitialiseAudio(void)"]
        parser = new["static void SyncCoreOptionsWithCommandLine(bool startup)"].split("\nstatic void SyncCoreOptions",1)[0]
        self.assertIn("ambient_pm_filter_percent(variables.value)",new["low_pass_range = (strtol(variables.value, NULL, 10) * 65536) / 100;"])
        filter_code = next(p[2] for p in patches if p[1].startswith("static void ApplyLowPassFilterUpmix"))
        upmix = next(p[2] for p in patches if p[1].startswith("static void AudioUpmix"))
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            source=root/"libretro/libretro.c"
            source.parent.mkdir()
            source.write_text("\n\n".join(p[1] for p in patches))
            prepare_remaining(root,"pokemini",replace_once,compatibility_only=True)
            self.assertEqual(source.read_text(),"\n\n".join(p[2] for p in patches))
            cc=shutil.which("cc")
            if not cc:
                self.skipTest("C compiler unavailable")
            header=r"""
#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#define AUDIO_SAMPLES_PER_FRAME_MAX 613
#define AUDIO_SAMPLES_PER_FRAME_MIN 612
#define MINX_AUDIOFREQ 44100
#define RETRO_60HZ_FPS 60
static struct { int16_t *samples_mono,*samples_stereo; size_t samples_pos;
  uint16_t samples_per_frame_72hz[2],samples_per_frame_60hz; uint8_t per_frame_72hz_index; } retro_audio;
static int32_t low_pass_prev,low_pass_range;
"""
            cases=r"""
int main(void) {
  InitialiseAudio(); int16_t *m=retro_audio.samples_mono,*s=retro_audio.samples_stereo;
  for (int k=0;k<200;k++) {
    retro_audio.samples_pos=1225;retro_audio.per_frame_72hz_index=1;
    DeinitialiseAudio();assert(!retro_audio.samples_mono&&!retro_audio.samples_stereo);
    InitialiseAudio();assert(retro_audio.samples_mono==m&&retro_audio.samples_stereo==s);
    assert(retro_audio.samples_pos==0&&retro_audio.per_frame_72hz_index==0);
    assert(retro_audio.samples_per_frame_72hz[0]==612&&retro_audio.samples_per_frame_72hz[1]==613&&retro_audio.samples_per_frame_60hz==735);
  }
  char str[64];for(int i=-1000;i<=1000;i++){
    snprintf(str,sizeof str,"%d",i);assert(ambient_pm_filter_percent(str)==(i<0?0:i>100?100:i));
  }
  assert(ambient_pm_filter_percent(NULL)==60);assert(ambient_pm_filter_percent("garbage")==60);
  assert(ambient_pm_filter_percent("1x")==60);
  assert(ambient_pm_filter_percent("99999999999999999999999999")==100);
  assert(ambient_pm_filter_percent("-99999999999999999999999999")==0);
  uint32_t seed=42;
  for(int v=0;v<=100;v++)for(int n=-1;n<=1225;n+= n<3?1:23){
    for(int i=0;i<1225;i++){seed=seed*1664525u+1013904223u;m[i]=(int16_t)(seed>>16);}
    for(int i=0;i<2450;i++)s[i]=0x1234;
    low_pass_range=(v*65536)/100;
    low_pass_prev=(int16_t)(seed>>16);int64_t p=low_pass_prev;
    ApplyLowPassFilterUpmix(n>0?m:NULL,n>0?s:NULL,n);
    for(int i=0;i<n;i++){p=(p*low_pass_range+(int64_t)m[i]*(65536-low_pass_range))>>16;assert(s[2*i]==p&&s[2*i+1]==p);}
    assert(low_pass_prev==p);for(int i=n>0?2*n:0;i<2450;i++)assert(s[i]==0x1234);
    AudioUpmix(n>0?m:NULL,n>0?s:NULL,n);
    for(int i=0;i<n;i++)assert(s[2*i]==m[i]&&s[2*i+1]==m[i]);
  }
}
"""
            source.write_text(header+init+parser+"\n"+filter_code+"\n"+upmix+"\n"+cases)
            binary=root/"audio"
            subprocess.run([cc,"-std=c99","-O2","-Wall","-Wextra","-Werror",
                            "-fsanitize=undefined",str(source),"-o",str(binary)],check=True)
            subprocess.run([str(binary)],check=True)

if __name__=="__main__":
    unittest.main()
