"""The generated Boom3 NDK recipe shares the upstream GLES2 source manifest."""
from pathlib import Path
import tempfile
import subprocess
import shutil
import unittest

from core_vulkan_frame_contract import prepare_boom3_android
from core_update_preflight import required_entrypoints
from core_hotpath_patches import patched_sources
from core_vulkan_frame_contract import CORE_SOURCES

class Boom3AndroidTest(unittest.TestCase):
    def test_source_evidence_in_all_public_profiles(self):
        for profile in ("baseline", "optimized", "optimized-a57"):
            self.assertEqual(patched_sources("boom3", "arm64-v8a", profile), CORE_SOURCES["boom3"])

    def test_adapter_routes_unified_gles2_sources_and_abis(self):
        if not shutil.which("make"):
            self.skipTest("GNU make required")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "Makefile").write_text(
                "else ifneq (,$(findstring android,$(platform)))\n"
                "CORE =\n   ifeq ($(origin CC), default)\n")
            (root / "Makefile.common").write_text(
                "SRC_GAME\t:=\t$(SRC_GAME_D3XP)\n"
                "ifeq ($(GLES),1)\nifeq ($(GLES_VER),3)\n"
                "SRC_RENDERER := $(CORE_DIR)/vr.cpp\nelse\n"
                "SRC_RENDERER := $(CORE_DIR)/gles2.cpp $(CORE_DIR)/shader.o\nendif\nendif\n"
                "SOURCES_CXX\t:=\\\n $(SRC_RENDERER) $(CORE_DIR)/game.cpp\n"
                "SOURCES_C\t:=\\\n $(CORE_DIR)/common.c\n")
            prepare_boom3_android(root)
            mk = root / "probe.mk"
            mk.write_text(f"my-dir = {root}/jni\nCLEAR_VARS := /dev/null\n"
                          f"BUILD_SHARED_LIBRARY := /dev/null\ninclude {root}/jni/Android.mk\n"
                          "all:\n\t@echo $(LOCAL_SRC_FILES)\n"
                          "\t@echo $(D3_ARCH) $(D3_SIZEOFPTR) $(LOCAL_LDLIBS)\n")
            for abi, arch, ptr in (("arm64-v8a", "arm64", 8), ("armeabi-v7a", "arm", 4),
                                   ("x86", "x86", 4), ("x86_64", "x86_64", 8)):
                output = subprocess.check_output(["make", "-s", "-f", str(mk),
                    f"TARGET_ARCH_ABI={abi}", f"TARGET_ARCH={arch}"], text=True).splitlines()
                self.assertEqual(set(output[0].split()), {"../gles2.cpp", "../shader.cpp", "../game.cpp", "../common.c"})
                self.assertTrue(output[1].startswith(f"{'aarch64' if arch == 'arm64' else arch} {ptr} "))
                self.assertIn("-lGLESv2", output[1])
                self.assertNotIn("-lvulkan", output[1])
            with self.assertRaises(ValueError):
                prepare_boom3_android(root)
        self.assertEqual(required_entrypoints({"core": "boom3", "build": "ndk", "jni": "neo"}),
                         {"neo/Makefile", "neo/Makefile.common", "neo/link.T"})

if __name__ == "__main__":
    unittest.main()
