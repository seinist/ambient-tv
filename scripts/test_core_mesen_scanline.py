"""Differential test for the exact Mesen default scanline palette patch."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_hotpath_patches import MESEN_SCANLINE_OLD, MESEN_SCANLINE_NEW, patched_sources

PREAMBLE = "#include <stdint.h>\n#include <assert.h>\n#include <string.h>\n#include <stdio.h>\n#include <chrono>\n#include <algorithm>\nstruct OverscanDimensions {uint32_t Top,Bottom,Left,Right;};\nstruct PictureSettings {double ScanlineIntensity;};\nstruct Settings {PictureSettings picture; PictureSettings GetPictureSettings(){return picture;}};\nstruct Console {Settings settings; Settings* GetSettings(){return &settings;}};\nstruct DefaultVideoFilter {\n    uint32_t _calculatedPalette[512];\n    Console *_console;\n    OverscanDimensions overscan;\n    OverscanDimensions GetOverscan(){return overscan;}\n    void DecodePpuBuffer(uint16_t*,uint32_t*,bool);\n    void Original(uint16_t*,uint32_t*,bool);\n    uint32_t ApplyScanlineEffect(uint16_t,uint8_t);\n};\nuint32_t DefaultVideoFilter::ApplyScanlineEffect(uint16_t ppuPixel, uint8_t scanlineIntensity)\n{\n    uint32_t pixelOutput = _calculatedPalette[ppuPixel];\n    uint8_t r = ((pixelOutput & 0xFF0000) >> 16) * scanlineIntensity / 255;\n    uint8_t g = ((pixelOutput & 0xFF00) >> 8) * scanlineIntensity / 255;\n    uint8_t b = (pixelOutput & 0xFF) * scanlineIntensity / 255;\n    return 0xFF000000 | (r << 16) | (g << 8) | b;\n}\n"
HARNESS = "static uint32_t seed=0x9e3779b9u;\nstatic uint32_t rnd(){seed^=seed<<13;seed^=seed>>17;seed^=seed<<5;return seed;}\nstatic uint16_t input[256*240];\nstatic uint32_t a[256*240+2],b[256*240+2];\nstatic Console console;\nstatic DefaultVideoFilter filter;\nint main(){\n    filter._console=&console;\n    for(auto &p:input)p=rnd()&511;\n    for(unsigned i=0;i<256;++i){\n        console.settings.picture.ScanlineIntensity=1.0-i/255.0;\n        for(auto &p:filter._calculatedPalette)p=rnd();\n        for(unsigned crop=0;crop<8;++crop){\n            switch(crop){\n            case 0:filter.overscan={0,0,0,0};break;\n            case 1:filter.overscan={1,3,7,9};break;\n            case 2:filter.overscan={239,0,255,0};break;\n            case 3:filter.overscan={240,0,0,0};break;\n            case 4:filter.overscan={0,0,256,0};break;\n            case 5:filter.overscan={15,17,1,2};break;\n            case 6:filter.overscan={rnd()%120,rnd()%120,rnd()%128,rnd()%128};break;\n            default:filter.overscan={238,0,0,0};break;\n            }\n            for(bool scan:{false,true}){\n                memset(a,0xa5,sizeof a);memset(b,0xa5,sizeof b);\n                filter.Original(input,a+1,scan);filter.DecodePpuBuffer(input,b+1,scan);\n                assert(!memcmp(a,b,sizeof a));\n            }\n        }\n    }\n    puts(\"4096 frames: 256 intensities, 8 crops, both scanline modes; exact output + canaries\");\n    return 0;\n}\n"


class MesenScanlineTest(unittest.TestCase):
    def test_exact_frames(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        original = MESEN_SCANLINE_OLD.replace("DefaultVideoFilter::DecodePpuBuffer",
                                              "DefaultVideoFilter::Original", 1)
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "scanline.cpp"
            exe = path.with_suffix("")
            path.write_text(PREAMBLE + original + MESEN_SCANLINE_NEW + HARNESS)
            subprocess.run([compiler, "-std=c++11", "-O2", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fno-sanitize-recover=all",
                            str(path), "-o", str(exe)], check=True)
            subprocess.run([str(exe)], check=True, timeout=90)

    def test_source_evidence(self):
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            for profile in ("optimized", "optimized-a57"):
                self.assertIn("Core/DefaultVideoFilter.cpp", patched_sources("mesen", abi, profile))
            self.assertNotIn("Core/DefaultVideoFilter.cpp", patched_sources("mesen", abi, "baseline"))


if __name__ == "__main__":
    unittest.main()
