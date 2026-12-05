from pathlib import Path
import shutil
import subprocess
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
            with mock.patch.object(check, "elf_findings", return_value=([], [])):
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



@unittest.skipUnless(shutil.which("gcc") and shutil.which("readelf") and subprocess.run(
    ["gcc", "-dumpmachine"], capture_output=True, text=True).stdout.startswith("x86_64"), "needs an x86_64 gcc")
class ElfRulesTest(unittest.TestCase):
    """The app's load-time ELF rules, on libraries built here for x86_64."""

    def library(self, *flags, soname="libt.so"):
        with tempfile.TemporaryDirectory() as root:
            source, out = Path(root) / "t.c", Path(root) / "t.so"
            source.write_text("int f(void) { return 1; }\n")
            subprocess.run(["gcc", "-shared", "-fPIC", "-o", str(out), str(source),
                            f"-Wl,-soname,{soname}", *flags], check=True)
            return out.read_bytes()

    def test_clean_library_passes(self):
        problems, notes = check.elf_findings(self.library("-Wl,-z,max-page-size=16384"), "libt.so", "x86_64")
        self.assertEqual((problems, notes), ([], []))

    def test_4k_alignment_is_noted_on_64_bit(self):
        problems, notes = check.elf_findings(self.library("-Wl,-z,max-page-size=4096"), "libt.so", "x86_64")
        self.assertEqual(problems, [])
        self.assertTrue(any("4 KiB-page devices only" in n for n in notes), notes)

    def test_violations_are_reported(self):
        def problems(data, name="libt.so", abi="x86_64"):
            return check.elf_findings(data, name, abi)[0]
        self.assertIn("executable stack", problems(self.library("-Wl,-z,execstack")))
        self.assertIn("RUNPATH", problems(self.library("-Wl,-rpath,/data/x", "-Wl,--enable-new-dtags")))
        self.assertIn("RPATH", problems(self.library("-Wl,-rpath,/data/x", "-Wl,--disable-new-dtags")))
        self.assertTrue(any(p.startswith("SONAME") for p in problems(self.library(), "libother.so")))
        self.assertIn("not a shared object for this ABI", problems(self.library(), abi="arm64-v8a"))

    def test_j2v8_alias_soname_is_allowed(self):
        data = self.library(soname="libj2v8-android-x86_64.so")
        self.assertFalse(any(p.startswith("SONAME") for p in check.elf_findings(data, "libj2v8.so", "x86_64")[0]))
        data = self.library(soname="libj2v8-android-x86.so")
        self.assertTrue(any(p.startswith("SONAME") for p in check.elf_findings(data, "libj2v8.so", "x86_64")[0]))


if __name__ == "__main__":
    unittest.main()
