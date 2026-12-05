from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_modular_build as check  # noqa: E402
import package_system_modules as packages  # noqa: E402

ABI = "arm64-v8a"
NEEDED = {"liblibretrodroid.so": {"libc++_shared.so", "liboboe.so"},
          "libambientmpv.so": {"libmpv.so"}, "libmpv.so": {"libavcodec.so"}}


def apk(path, libs, assets=()):
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("classes.dex", b"dex")
        for name, data in libs.items():
            archive.writestr(f"lib/{ABI}/{name}", data)
        for name in assets:
            archive.writestr(name, b"preset")
    return path


FULL = {"liblibretrodroid.so": b"retro", "libc++_shared.so": b"cxx", "liboboe.so": b"oboe",
        "libambientvulkan.so": b"probe", "libprojectM-4.so": b"pm", "libambientprojectm.so": b"apm"}
PRESETS = ("assets/projectm/presets/a.milk",)


class CheckModularBuildTest(unittest.TestCase):
    def run_check(self, full, modular, external, full_assets=PRESETS, modular_assets=()):
        with tempfile.TemporaryDirectory() as root, \
                mock.patch.object(packages, "native_dependencies", side_effect=lambda data, name: set(NEEDED.get(name, ()))):
            root = Path(root)
            return check.check(apk(root / "full.apk", full, full_assets),
                               apk(root / "modular.apk", modular, modular_assets), external)

    def modular(self, **changes):
        libs = {k: v for k, v in FULL.items() if k not in
                ("liblibretrodroid.so", "libprojectM-4.so", "libambientprojectm.so")}
        libs.update(changes)
        return {k: v for k, v in libs.items() if v is not None}

    def test_full_minus_packages_passes(self):
        problems, summary = self.run_check(FULL, self.modular(), {"libretrodroid", "projectm", "mpv"})
        self.assertEqual(problems, [])
        self.assertIn("libretrodroid: external, arm64-v8a", summary)
        self.assertIn("mpv: external, not in this build", summary)

    def test_engine_left_in_the_modular_apk_fails(self):
        problems, _ = self.run_check(FULL, self.modular(**{"liblibretrodroid.so": b"retro"}), {"libretrodroid", "projectm"})
        self.assertTrue(any("still has liblibretrodroid.so" in p for p in problems), problems)
        problems, _ = self.run_check(FULL, self.modular(), {"libretrodroid", "projectm"}, modular_assets=PRESETS)
        self.assertTrue(any("still has assets/projectm/" in p for p in problems), problems)

    def test_pinned_library_that_differs_between_the_two_builds_fails(self):
        problems, _ = self.run_check(FULL, self.modular(**{"liboboe.so": b"rebuilt"}), {"libretrodroid", "projectm"})
        self.assertTrue(any("pins liboboe.so" in p for p in problems), problems)
        self.assertTrue(any("liboboe.so: differs" in p for p in problems), problems)

    def test_embedded_engine_and_other_libraries_must_be_identical(self):
        problems, _ = self.run_check(FULL, self.modular(**{"liblibretrodroid.so": b"retro"}), {"projectm"})
        self.assertEqual(problems, [])
        problems, _ = self.run_check(FULL, self.modular(**{"libambientvulkan.so": None, "libextra.so": b"x"}), {"libretrodroid", "projectm"})
        self.assertTrue(any("libambientvulkan.so: missing" in p for p in problems), problems)
        self.assertTrue(any("libextra.so: only in the Modular APK" in p for p in problems), problems)

    def test_a_pin_may_come_from_another_external_package(self):
        full = dict(FULL, **{"libmpv.so": b"mpv", "libambientmpv.so": b"ampv", "libavcodec.so": b"av",
                             "libavformat.so": b"f", "libavfilter.so": b"fi", "libavutil.so": b"u",
                             "libswresample.so": b"r", "libswscale.so": b"s"})
        modular = self.modular()
        problems, _ = self.run_check(full, modular, {"libretrodroid", "projectm", "mpv", "ffmpeg"})
        self.assertEqual(problems, [])
        # Without the FFmpeg package nothing provides libavcodec.so to MPV.
        problems, _ = self.run_check(full, dict(modular, **{k: full[k] for k in packages.NATIVE_ROOTS["ffmpeg"]}),
                                     {"libretrodroid", "projectm", "mpv"})
        self.assertEqual(problems, [])
        problems, _ = self.run_check(full, modular, {"libretrodroid", "projectm", "mpv"})
        self.assertTrue(any("mpv/arm64-v8a: pins libavcodec.so" in p for p in problems), problems)

    def test_unknown_external_engine_fails(self):
        problems, _ = self.run_check(FULL, self.modular(), {"libretrodroid", "projectm", "nonsense"})
        self.assertTrue(any("unknown engines: nonsense" in p for p in problems), problems)


if __name__ == "__main__":
    unittest.main()
