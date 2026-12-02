import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import sys
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import package_system_modules as packages  # noqa: E402


def full_apk(path, abis, extra=None):
    """A stand-in Full APK that ships the receiver and libc++ for [abis]."""
    with zipfile.ZipFile(path, "w") as archive:
        for abi in abis:
            archive.writestr(f"lib/{abi}/libspotify_receiver_core.so", f"receiver-{abi}".encode())
            archive.writestr(f"lib/{abi}/libc++_shared.so", f"cxx-{abi}".encode())
            for name, data in (extra or {}).items():
                archive.writestr(f"lib/{abi}/{name}", data)
    return path


def dependencies(mapping):
    """readelf stand-in: NEEDED entries by library name."""
    return mock.patch.object(packages, "native_dependencies", side_effect=lambda data, name: set(mapping.get(name, ())))


class SystemModulePackageTest(unittest.TestCase):
    def test_deterministic_regular_file_zip_and_digest(self):
        with tempfile.TemporaryDirectory() as root:
            a = Path(root) / "a"
            b = Path(root) / "b"
            a.mkdir()
            b.mkdir()
            files = {"assets/other presets/a.slang": b"shader", "licenses/NOTICE": b"notice"}
            first = packages.write_package(a, "shaders", "any", 1, files)
            second = packages.write_package(b, "shaders", "any", 1, dict(reversed(list(files.items()))))
            self.assertEqual(first, second)
            raw = (a / first["asset"]).read_bytes()
            self.assertEqual(raw, (b / second["asset"]).read_bytes())
            self.assertEqual(first["sha256"], hashlib.sha256(raw).hexdigest())
            self.assertEqual(first["size"], len(raw))
            with zipfile.ZipFile(a / first["asset"]) as archive:
                self.assertIsNone(archive.testzip())
                self.assertEqual(archive.comment, b"")
                self.assertTrue(all(info.external_attr >> 16 == 0o100444 for info in archive.infolist()))

    def test_reject_unsafe_paths(self):
        with tempfile.TemporaryDirectory() as root:
            for files in (
                {"assets/../bad": b"x"},
                {"assets/libc++_shared.so": b"x"},
                {"lib/libother+runtime.so": b"x"},
                {"assets/foo ": b"x"},
                {"assets/A": b"x", "assets/a": b"x"},
                {"assets/foo\\bar": b"x"},
            ):
                with self.assertRaises(ValueError):
                    packages.write_package(Path(root), "shaders", "any", 1, files)

    def test_path_policy_matches_runtime_roots_and_collisions(self):
        for names in (["assets/a", "assets/A/b"], ["unknown/file"], ["code/classes1.dex"],
                      ["lib/libnested.so/file"], ["lib/libnative.so"], ["licenses/NOTICE"]):
            with self.assertRaises(ValueError):
                packages.validate_package_paths(names, "any")
        packages.validate_package_paths(["lib/libc++_shared.so", "code/classes.dex"], "arm64-v8a")

    def test_interface_number_is_required_and_signed_into_every_entry(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            apk = full_apk(root / "full.apk", packages.ABIS)
            notice = root / "NOTICE"
            notice.write_text("licence")
            for bad in (None, 0, -1, True, "1"):
                with self.subTest(interface=bad), self.assertRaisesRegex(ValueError, "interface number"):
                    packages.native_module(root / "none", "spotify", 1, [apk], [notice], bad)
            out = root / "out"
            out.mkdir()
            with dependencies({"libspotify_receiver_core.so": {"libc++_shared.so", "liblog.so"}}):
                entries = packages.native_module(out, "spotify", 7, [apk], [notice], 3)
            self.assertEqual({e["abi"] for e in entries}, set(packages.ABIS))
            for entry in entries:
                self.assertEqual(entry["hostInterface"], 3)
                self.assertEqual(entry["version"], 7)
                self.assertNotIn("hostBindingSha256", entry)
                # The APK-owned C++ runtime is pinned by hash, not packaged.
                self.assertEqual(entry["hostNativeSha256"],
                                 {"libc++_shared.so": hashlib.sha256(f"cxx-{entry['abi']}".encode()).hexdigest()})
                with zipfile.ZipFile(out / entry["asset"]) as archive:
                    self.assertEqual(sorted(archive.namelist()), ["lib/libspotify_receiver_core.so", "licenses/NOTICE"])
                    self.assertEqual(archive.read("lib/libspotify_receiver_core.so"), f"receiver-{entry['abi']}".encode())

    def test_publication_needs_all_four_abis(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            apk = full_apk(root / "arm.apk", ("arm64-v8a", "armeabi-v7a"))
            notice = root / "NOTICE"
            notice.write_text("licence")
            out = root / "out"
            out.mkdir()
            with dependencies({}), self.assertRaisesRegex(ValueError, "exactly"):
                packages.native_module(out, "spotify", 1, [apk], [notice], 1)

    def test_local_build_packages_exactly_the_abis_it_built(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            apk = full_apk(root / "arm.apk", ("arm64-v8a", "armeabi-v7a"))
            notice = root / "NOTICE"
            notice.write_text("licence")
            out = root / "out"
            out.mkdir()
            with dependencies({}):
                entries = packages.native_module(out, "spotify", 1, [apk], [notice], 1, ("arm64-v8a", "armeabi-v7a"))
            self.assertEqual(sorted(e["abi"] for e in entries), ["arm64-v8a", "armeabi-v7a"])
            # Asking for an ABI the APKs do not contain fails instead of publishing a partial set.
            other = root / "other"
            other.mkdir()
            with dependencies({}), self.assertRaisesRegex(ValueError, "exactly"):
                packages.native_module(other, "spotify", 1, [apk], [notice], 1, ("arm64-v8a", "x86"))
            with self.assertRaisesRegex(ValueError, "unknown ABI"):
                packages.native_module(other, "spotify", 1, [apk], [notice], 1, ("mips",))

    def test_unapproved_or_circular_native_dependency_fails(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            apk = full_apk(root / "full.apk", packages.ABIS, {"libother.so": b"other"})
            notice = root / "NOTICE"
            notice.write_text("licence")
            for index, mapping in enumerate((
                {"libspotify_receiver_core.so": {"libother.so"}},
                {"libspotify_receiver_core.so": {"libc++_shared.so"}, "libc++_shared.so": {"libspotify_receiver_core.so"}},
            )):
                out = root / f"out{index}"
                out.mkdir()
                with self.subTest(mapping=mapping), dependencies(mapping), self.assertRaises(ValueError):
                    packages.native_module(out, "spotify", 1, [apk], [notice], 1)

    def test_duplicate_abi_across_apks_fails(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            first = full_apk(root / "a.apk", packages.ABIS)
            second = full_apk(root / "b.apk", ("arm64-v8a",))
            notice = root / "NOTICE"
            notice.write_text("licence")
            out = root / "out"
            out.mkdir()
            with dependencies({}), self.assertRaisesRegex(ValueError, "duplicate APK ABI"):
                packages.native_module(out, "spotify", 1, [first, second], [notice], 1)

    def test_moonlight_is_one_self_contained_library(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            apk = root / "full.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                for abi in packages.ABIS:
                    archive.writestr(f"lib/{abi}/libmoonlight-core.so", f"moon-{abi}".encode())
                    archive.writestr(f"lib/{abi}/libc++_shared.so", b"cxx")
            notice = root / "NOTICE"
            notice.write_text("licence")
            out = root / "out"
            out.mkdir()
            with dependencies({"libmoonlight-core.so": {"liblog.so", "libc.so"}}):
                entries = packages.native_module(out, "moonlight", 3, [apk], [notice], 1)
            for entry in entries:
                self.assertEqual(entry["hostNativeSha256"], {})
                self.assertEqual(entry["asset"], f"moonlight--{entry['abi']}--baseline.zip")
            # It may not start depending on an APK library unnoticed.
            other = root / "other"
            other.mkdir()
            with dependencies({"libmoonlight-core.so": {"libc++_shared.so"}}), self.assertRaisesRegex(ValueError, "unapproved"):
                packages.native_module(other, "moonlight", 3, [apk], [notice], 1)

    def test_mpv_packages_both_libraries_and_pins_the_ffmpeg_it_links(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            apk = root / "full.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                for abi in packages.ABIS:
                    for name in ("libmpv.so", "libambientmpv.so", "libavcodec.so", "libavutil.so", "libambientsvp.so"):
                        archive.writestr(f"lib/{abi}/{name}", f"{name}-{abi}".encode())
            notice = root / "NOTICE"
            notice.write_text("licence")
            out = root / "out"
            out.mkdir()
            needed = {"libambientmpv.so": {"libmpv.so", "libavcodec.so", "libavutil.so", "liblog.so"},
                      "libmpv.so": {"libavcodec.so", "libavutil.so"}, "libavcodec.so": {"libavutil.so"}}
            with dependencies(needed):
                entries = packages.native_module(out, "mpv", 1, [apk], [notice], 1)
            for entry in entries:
                self.assertEqual(set(entry["hostNativeSha256"]), {"libavcodec.so", "libavutil.so"})
                with zipfile.ZipFile(out / entry["asset"]) as archive:
                    self.assertEqual(sorted(archive.namelist()),
                                     ["lib/libambientmpv.so", "lib/libmpv.so", "licenses/NOTICE"])
            # Linking the SVP library directly (instead of opening it by name) would be a new dependency.
            other = root / "other"
            other.mkdir()
            with dependencies({"libmpv.so": {"libambientsvp.so"}}), self.assertRaisesRegex(ValueError, "unapproved"):
                packages.native_module(other, "mpv", 1, [apk], [notice], 1)

    def test_ffmpeg_packages_optional_libraries_only_where_the_apk_has_them(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            apk = root / "full.apk"
            required = packages.NATIVE_ROOTS["ffmpeg"]
            with zipfile.ZipFile(apk, "w") as archive:
                for abi in packages.ABIS:
                    for name in required + ("libmpv.so", "libc++_shared.so"):
                        archive.writestr(f"lib/{abi}/{name}", f"{name}-{abi}".encode())
                    if abi == "arm64-v8a":
                        archive.writestr(f"lib/{abi}/libplacebo.so", b"placebo")
            notice = root / "NOTICE"
            notice.write_text("licence")
            out = root / "out"
            out.mkdir()
            needed = {"libavcodec.so": {"libavutil.so", "libswresample.so"}, "libplacebo.so": {"libc++_shared.so"}}
            with dependencies(needed):
                entries = {e["abi"]: e for e in packages.native_module(out, "ffmpeg", 1, [apk], [notice], 1)}
            with zipfile.ZipFile(out / entries["arm64-v8a"]["asset"]) as archive:
                self.assertIn("lib/libplacebo.so", archive.namelist())
            self.assertEqual(set(entries["arm64-v8a"]["hostNativeSha256"]), {"libc++_shared.so"})
            with zipfile.ZipFile(out / entries["x86"]["asset"]) as archive:
                self.assertEqual(sorted(archive.namelist()),
                                 sorted(["lib/" + name for name in required] + ["licenses/NOTICE"]))
            # MPV keeps pinning exactly these libraries by hash; nothing of FFmpeg is copied into it.
            mpv = root / "mpv"
            mpv.mkdir()
            with zipfile.ZipFile(apk, "a") as archive:
                for abi in packages.ABIS:
                    archive.writestr(f"lib/{abi}/libambientmpv.so", b"shim")
            with dependencies({"libmpv.so": {"libavcodec.so"}, "libavcodec.so": {"libavutil.so"}}):
                entry = packages.native_module(mpv, "mpv", 1, [apk], [notice], 1)[0]
            self.assertEqual(set(entry["hostNativeSha256"]), {"libavcodec.so", "libavutil.so"})

    def test_projectm_presets_travel_as_one_pack_whatever_their_names(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            apk = root / "full.apk"
            odd = "presets/Aderrasi - Airhandler (Menagerie Mix), v2 & 'more' [x]!.milk"
            with zipfile.ZipFile(apk, "w") as archive:
                for abi in packages.ABIS:
                    for name in ("libprojectM-4.so", "libambientprojectm.so", "libc++_shared.so"):
                        archive.writestr(f"lib/{abi}/{name}", f"{name}-{abi}".encode())
                archive.writestr("assets/projectm/index.txt", "x.milk\n")
                archive.writestr("assets/projectm/" + odd, "preset")
                archive.writestr("assets/projectm/textures/noise.png", b"png")
                archive.writestr("assets/other/keep.txt", "not ours")
            notice = root / "NOTICE"
            notice.write_text("licence")
            first, second = root / "a", root / "b"
            first.mkdir()
            second.mkdir()
            with dependencies({}):
                entries = packages.native_module(first, "projectm", 1, [apk], [notice], 1)
                again = packages.native_module(second, "projectm", 1, [apk], [notice], 1)
            self.assertEqual(entries, again)
            with zipfile.ZipFile(first / entries[0]["asset"]) as archive:
                self.assertEqual(sorted(archive.namelist()), [
                    "assets/projectm/pack.zip", "lib/libambientprojectm.so", "lib/libprojectM-4.so", "licenses/NOTICE"])
                with zipfile.ZipFile(io.BytesIO(archive.read("assets/projectm/pack.zip"))) as pack:
                    self.assertEqual(sorted(pack.namelist()), sorted(["index.txt", odd, "textures/noise.png"]))
                    self.assertEqual(pack.read(odd), b"preset")
            # An APK without the assets (libraries only) still yields a package, without a pack.
            bare = root / "bare.apk"
            with zipfile.ZipFile(bare, "w") as archive:
                for abi in packages.ABIS:
                    for name in ("libprojectM-4.so", "libambientprojectm.so"):
                        archive.writestr(f"lib/{abi}/{name}", b"x")
            third = root / "c"
            third.mkdir()
            with dependencies({}):
                entry = packages.native_module(third, "projectm", 1, [bare], [notice], 1)[0]
            with zipfile.ZipFile(third / entry["asset"]) as archive:
                self.assertNotIn("assets/projectm/pack.zip", archive.namelist())

    def test_only_j2v8_may_carry_a_foreign_soname(self):
        import subprocess
        def readelf(soname):
            return mock.patch.object(subprocess, "check_output",
                                     return_value=f" 0x1 (NEEDED) Shared library: [libc.so]\n 0xe (SONAME) Library soname: [{soname}]\n")
        with readelf("libj2v8-android-arm64-v8a.so"):
            self.assertEqual(packages.native_dependencies(b"elf", "libj2v8.so"), {"libc.so"})
        with readelf("libother.so"), self.assertRaisesRegex(ValueError, "SONAME"):
            packages.native_dependencies(b"elf", "libmpv.so")

    def test_catalog_matches_the_app_side_schema(self):
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            apk = full_apk(root / "full.apk", packages.ABIS)
            notice = root / "NOTICE"
            notice.write_text("licence")
            out = root / "out"
            argv = ["package_system_modules.py", "--module", "spotify", "--tag", "modules-spotify-test1",
                    "--version", "2", "--interface", "1", "--output", str(out), "--apk", str(apk), "--license", str(notice)]
            with dependencies({}), mock.patch("sys.argv", argv):
                packages.main()
            manifest = json.loads((out / "manifest.json").read_text())
            self.assertEqual(manifest["schema"], 1)
            self.assertEqual(manifest["tag"], "modules-spotify-test1")
            # Field names of SystemModuleBuild in the app.
            self.assertEqual(set(manifest["modules"][0]), {
                "module", "abi", "profile", "version", "hostApi", "minSdk", "asset", "size", "sha256",
                "hostNativeSha256", "hostInterface"})
            self.assertEqual({m["asset"] for m in manifest["modules"]},
                             {f"spotify--{abi}--baseline.zip" for abi in packages.ABIS})


if __name__ == "__main__":
    unittest.main()
