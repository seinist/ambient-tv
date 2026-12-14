"""SameBoy audio buffer: exercise the exact source patch with fault injection."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import (SAMEBOY_AUDIO_OLD, SAMEBOY_AUDIO_NEW,
                                  SAMEBOY_OLD, SAMEBOY_NEW, patched_sources,
                                  prepare_hotpaths, replace_once)
from core_hotpath_remaining import prepare_remaining
from core_build_policy import COMPATIBILITY_HOTPATH_CORES

PREAMBLE = "#include <assert.h>\n#include <stdint.h>\n#include <stdbool.h>\n#include <stdlib.h>\n#include <stdio.h>\n#include <string.h>\ntypedef struct {int unused;} GB_gameboy_t;\ntypedef struct {int16_t left,right;} GB_sample_t;\nenum {GB_1=1,GB_2=2,RETRO_LOG_DEBUG=0};\nstatic GB_gameboy_t gameboy[2];\nstatic unsigned audio_out=GB_1;\nstatic struct {int16_t *data; int32_t size,capacity;} output_audio_buffer;\nstatic bool fail_alloc;\nstatic unsigned allocs;\nstatic void *test_realloc(void *ptr,size_t bytes) { ++allocs; return fail_alloc ? NULL : realloc(ptr,bytes); }\n#define realloc test_realloc\nstatic void log_cb(int level,const char *fmt,...) {(void)level;(void)fmt;}\nstatic size_t (*audio_batch_cb)(const int16_t*,size_t);\n"
HARNESS = "static unsigned calls,received,limit,stop_at;\nstatic bool oversized;\nstatic size_t sink(const int16_t *pos,size_t frames) {\n    ++calls;\n    if (oversized) return frames+1;\n    if (received >= stop_at) return 0;\n    size_t n=frames<limit?frames:limit;\n    if (n>stop_at-received) n=stop_at-received;\n    for(size_t i=0;i<n;++i) {\n        assert(pos[2*i]==(int16_t)(received+i));\n        assert(pos[2*i+1]==(int16_t)~(received+i));\n    }\n    received+=n;return n;\n}\nstatic void add(unsigned n,unsigned device) {\n    for(unsigned i=0;i<n;++i) {\n        GB_sample_t sample={(int16_t)i,(int16_t)~i};\n        audio_callback(&gameboy[device],&sample);\n    }\n}\nint main(void) {\n    audio_batch_cb=sink;\n    for(unsigned capacity=0;capacity<33;++capacity) {\n        init_output_audio_buffer(capacity);\n        for(unsigned n=0;n<513;++n) {\n            add(n,1);assert(output_audio_buffer.size==0);\n            add(n,0);assert(output_audio_buffer.size==(int32_t)(n*2));\n            for(unsigned i=0;i<n;++i) {\n                assert(output_audio_buffer.data[2*i]==(int16_t)i);\n                assert(output_audio_buffer.data[2*i+1]==(int16_t)~i);\n            }\n            calls=received=0;limit=1+n%31;stop_at=n;\n            upload_output_audio_buffer();assert(received==n && output_audio_buffer.size==0);\n        }\n        free_output_audio_buffer();assert(!output_audio_buffer.data && !output_audio_buffer.capacity);\n    }\n    init_output_audio_buffer(2);add(1,0);\n    int16_t *old=output_audio_buffer.data;fail_alloc=true;\n    add(1,0);assert(output_audio_buffer.data==old && output_audio_buffer.size==2 && output_audio_buffer.capacity==2);\n    fail_alloc=false;free_output_audio_buffer();\n    fail_alloc=true;init_output_audio_buffer(16384);add(1,0);\n    assert(!output_audio_buffer.data && output_audio_buffer.size==0 && output_audio_buffer.capacity==0);\n    fail_alloc=false;add(10,0);assert(output_audio_buffer.size==20);\n    calls=received=0;limit=3;stop_at=5;upload_output_audio_buffer();assert(calls==3 && received==5 && output_audio_buffer.size==0);\n    add(10,0);calls=received=0;stop_at=0;upload_output_audio_buffer();assert(calls==1 && received==0 && output_audio_buffer.size==0);\n    add(10,0);calls=received=0;oversized=true;upload_output_audio_buffer();assert(calls==1 && output_audio_buffer.size==0);oversized=false;\n    add(10,0);audio_batch_cb=NULL;upload_output_audio_buffer();assert(output_audio_buffer.size==0);\n    audio_out=GB_2;add(10,0);assert(output_audio_buffer.size==0);add(10,1);assert(output_audio_buffer.size==20);\n    audio_batch_cb=sink;calls=received=0;stop_at=10;limit=10;upload_output_audio_buffer();assert(calls==1 && received==10);\n    free_output_audio_buffer();puts(\"16929 growth/upload cases, failure/backpressure/device cases passed\");return 0;\n}\n"


class SameBoyAudioTest(unittest.TestCase):
    def test_default_and_optimized_source_contract(self):
        self.assertIn("sameboy", COMPATIBILITY_HOTPATH_CORES)
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "libretro/libretro.c"
            source.parent.mkdir()
            original = SAMEBOY_AUDIO_OLD + "\n" + SAMEBOY_OLD
            source.write_text(original)
            prepare_remaining(root, "sameboy", replace_once, compatibility_only=True)
            self.assertEqual(source.read_text(), SAMEBOY_AUDIO_NEW + "\n" + SAMEBOY_OLD)
            source.write_text(original)
            prepare_hotpaths(root, "sameboy")
            self.assertEqual(source.read_text(), SAMEBOY_AUDIO_NEW + "\n" + SAMEBOY_NEW)
            for profile in ("baseline", "optimized", "optimized-a57"):
                self.assertIn("libretro/libretro.c",
                              patched_sources("sameboy", "arm64-v8a", profile))

    def test_native_audio_buffer(self):
        compiler = shutil.which("cc")
        if not compiler:
            self.skipTest("C compiler unavailable")
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "audio.c"
            exe = path.with_suffix("")
            path.write_text(PREAMBLE + SAMEBOY_AUDIO_NEW + HARNESS)
            subprocess.run([compiler, "-std=c99", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=30)


if __name__ == "__main__":
    unittest.main()
