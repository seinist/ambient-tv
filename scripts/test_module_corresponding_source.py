import tempfile
from pathlib import Path
import unittest
from unittest import mock
import json
import io
import tarfile
import zipfile
import module_corresponding_source as sources


class CorrespondingSourceTest(unittest.TestCase):
    def test_excludes_generated_binary_credentials_and_symlink(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for name in ("src/main.c", "LICENSE", "build/lib.c", "target/generated.c", "local.properties", "foo.jks", ".git/config", "lib.so"):
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("test")
            (root / "link").symlink_to(root / "LICENSE")
            self.assertEqual({"src/main.c", "LICENSE"}, {p.as_posix() for _, p in sources.source_files(root)})

    def test_mpv_excludes_sdk_and_generated_builds_but_preserves_source_inputs(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            build = root / "buildscripts"
            for name in ("sdk/tools/file", "prefix/arm64/file", "deps/mpv/_vulkan-arm64/file",
                         "deps/mpv/_build_arm64/file", "deps/mpv/src/main.c", "source-archives/lua.tar.gz"):
                path = build / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b"fixture")
            self.assertEqual({"deps/mpv/src/main.c", "source-archives/lua.tar.gz"},
                {path.as_posix() for _, path in sources.source_files(build)})
            glslang = root / "glslang"
            for name in ("build-arm64-v8a/file", "glslang/main.cpp"):
                path = glslang / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b"fixture")
            self.assertEqual({"glslang/main.cpp"},
                {path.as_posix() for _, path in sources.source_files(glslang)})

    def test_mpv_source_archives_must_match_all_pins(self):
        pins = "MPV_DEP_SHA256_a.tar.gz=" + "a" * 64 + "\nMPV_DEP_SHA256_b.tar.xz=" + "b" * 64
        valid = {"a.tar.gz": "a" * 64, "b.tar.xz": "b" * 64}
        sources.verify_mpv_archives(valid, pins)
        for invalid in ({}, {"a.tar.gz": "a" * 64}, {**valid, "b.tar.xz": "0" * 64},
                        {**valid, "extra.tar": "c" * 64}):
            with self.assertRaises(ValueError):
                sources.verify_mpv_archives(invalid, pins)

    def test_rust_modules_require_resolved_workspace_source(self):
        self.assertEqual({"svp", "monogram", "spotify", "shaders"}, set(sources.CARGO_MANIFESTS))
        self.assertIsNone(sources.vendor_cargo("vlc", Path("unused")))

    def test_vendors_each_lockfile_and_records_workspace_mapping(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            candidates = sources.CARGO_MANIFESTS["monogram"]
            for index, relative in enumerate(candidates):
                manifest = root / relative
                manifest.parent.mkdir(parents=True, exist_ok=True)
                manifest.write_text("[workspace]")
                manifest.with_name("Cargo.lock").write_text(f"lock-{index}")
            def vendor(command, cwd, text):
                self.assertIn("--locked", command)
                self.assertEqual(command[-1], "vendor")
                (cwd / "vendor").mkdir()
                (cwd / "vendor" / "source.rs").write_text("source")
                return f'directory = "{cwd / "vendor"}"\n'
            with mock.patch.object(sources, "ROOT", root), mock.patch.object(
                    sources.subprocess, "check_output", side_effect=vendor) as run:
                output = sources.vendor_cargo("monogram", root / "resolved")
                self.assertEqual(run.call_count, len(candidates))
            entries = json.loads((output / "workspaces.json").read_text())
            self.assertEqual([entry["manifest"] for entry in entries], list(candidates))
            for index, entry in enumerate(entries):
                workspace = output / entry["workspace"]
                self.assertEqual((workspace / "Cargo.lock").read_text(), f"lock-{index}")
                self.assertEqual((workspace / "cargo-source-config.toml").read_text(), 'directory = "vendor"\n')

    def source_fixture(self, directory, files, counts=(2, 1)):
        path = directory / "corresponding-source.tar.gz"
        inventory = {"schema": 1, "module": "libretrodroid", "commit": "a" * 40,
                     "roots": [{"root": "third_party/libretrodroid", "files": counts[0], "notices": counts[1]}],
                     "reviewRequired": True}
        with tarfile.open(path, "w:gz") as archive:
            sources.add_bytes(archive, "ambient-tv-source.tar", b"host source")
            sources.add_bytes(archive, "source-inventory.json", json.dumps(inventory).encode())
            for name in files:
                sources.add_bytes(archive, name, b"source")
        return path, {**inventory, "asset": path.name, "size": path.stat().st_size, "sha256": sources.digest(path)}

    def test_source_archive_checks_declared_roots_and_counts(self):
        with tempfile.TemporaryDirectory() as temp:
            path, descriptor = self.source_fixture(Path(temp), [
                "upstream/third_party/libretrodroid/src/lib.rs", "upstream/third_party/libretrodroid/LICENSE"])
            notices = {}
            sources.validate_source_archive(path, descriptor, notices)
            self.assertEqual(notices, {"source-0/LICENSE": (6, sources.hashlib.sha256(b"source").hexdigest())})
            path, descriptor = self.source_fixture(Path(temp), [
                "upstream/third_party/libretrodroid/src/lib.rs"])
            with self.assertRaisesRegex(ValueError, "count mismatch"):
                sources.validate_source_archive(path, descriptor)

    def test_source_archive_rejects_duplicate_and_unsafe_members(self):
        with tempfile.TemporaryDirectory() as temp:
            for names in (["upstream/third_party/libretrodroid/LICENSE"] * 2,
                          ["upstream/third_party/libretrodroid/../LICENSE", "upstream/third_party/libretrodroid/LICENSE"],
                          ["unexpected/source", "upstream/third_party/libretrodroid/LICENSE"]):
                path, descriptor = self.source_fixture(Path(temp), names)
                with self.assertRaises(ValueError):
                    sources.validate_source_archive(path, descriptor)

    def test_cargo_inventory_matches_all_original_lockfiles(self):
        manifest = sources.CARGO_MANIFESTS["svp"][0]
        lock = str(Path(manifest).with_name("Cargo.lock"))
        original = {lock: "a" * 64}
        rows = [{"workspace": "workspace-0", "manifest": manifest, "lockSha256": "a" * 64}]
        prefix = "workspace-0/vendor/crate-1.0.0/"
        files = {"workspace-0/Cargo.lock": "a" * 64,
                 "workspace-0/cargo-source-config.toml": "b" * 64,
                 prefix + "Cargo.toml": "c" * 64,
                 prefix + "src/lib.rs": "d" * 64,
                 prefix + ".cargo-checksum.json": "e" * 64}
        checksums = {prefix + ".cargo-checksum.json": {
            "package": "f" * 64, "files": {"Cargo.toml": "c" * 64, "src/lib.rs": "d" * 64}}}
        locks = {"workspace-0/Cargo.lock": {"package": [{"name": "crate", "version": "1.0.0",
                  "source": "registry+https://github.com/rust-lang/crates.io-index", "checksum": "f" * 64}]}}
        sources.validate_cargo_inventory("svp", rows, files, original, checksums, locks)
        metadata = checksums[prefix + ".cargo-checksum.json"]
        metadata["$comment"] = "Generated by Cargo"
        sources.validate_cargo_inventory("svp", rows, files, original, checksums, locks)
        with self.assertRaisesRegex(ValueError, "checksum differs from lockfile"):
            metadata["package"] = "0" * 64
            sources.validate_cargo_inventory("svp", rows, files, original, checksums, locks)
        metadata["package"] = "f" * 64
        for invalid in ({**files, "workspace-0/Cargo.lock": "c" * 64},
                        {key: value for key, value in files.items() if "/vendor/" not in key},
                        {**files, prefix + "src/lib.rs": "0" * 64},
                        {key: value for key, value in files.items() if not key.endswith("src/lib.rs")},
                        {**files, prefix + "extra": "0" * 64},
                        {**files, "workspace-9/vendor/crate/lib.rs": None}):
            with self.assertRaises(ValueError):
                sources.validate_cargo_inventory("svp", rows, invalid, original, checksums, locks)
        with self.assertRaises(ValueError):
            sources.validate_cargo_inventory("svp", [], files, original, checksums, locks)

    def test_vendor_source_files_preserve_build_inputs(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "build").mkdir()
            (root / "build" / "helper.c").write_text("source")
            (root / "fixture.a").write_bytes(b"fixture")
            self.assertEqual({"build/helper.c", "fixture.a"},
                {path.as_posix() for _, path in sources.source_files(root, preserve_vendor=True)})
            (root / ".env").write_text("unsafe")
            with self.assertRaises(ValueError):
                list(sources.source_files(root, preserve_vendor=True))

    def test_vendor_credential_directories_preserve_only_known_source_paths(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for package in (
                "windows-0.58.0/src/Windows/Security/Credentials/mod.rs",
                "windows-sys-0.59.0/src/Windows/Win32/Security/Credentials/mod.rs",
                "librespot-protocol-0.8.0/proto/spotify/login5/v3/credentials/password.proto",
            ):
                path = root / "workspace-0/vendor" / package
                path.parent.mkdir(parents=True)
                path.write_text("source")
            self.assertEqual(len(list(sources.source_files(root, preserve_vendor=True))), 3)
            (root / "credentials").write_text("private")
            with self.assertRaisesRegex(ValueError, "Unsafe Cargo vendor input"):
                list(sources.source_files(root, preserve_vendor=True))

    def maven_fixture(self, directory, identities):
        for identity in identities:
            group, artifact = identity.split(":")
            target = directory / group / artifact / "1.2.3"
            target.mkdir(parents=True)
            with zipfile.ZipFile(target / "sources.jar", "w") as archive:
                archive.writestr("org/example/Example.java", "class Example {}")
            with zipfile.ZipFile(target / "binary.jar", "w") as archive:
                archive.writestr("org/example/Example.class", b"binary")
                archive.writestr("META-INF/LICENSE", b"license")

    def test_collect_exact_smarttube_maven_sources_and_binary_notices(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            identities = sources.SMARTTUBE_MAVEN_REQUIRED | {"net.minidev:accessors-smart", "org.ow2.asm:asm"}
            self.maven_fixture(root / "inputs", identities)
            output = sources.collect_smarttube_maven_sources(root / "inputs", root / "sources")
            rows = json.loads((output / "maven-inventory.json").read_text())
            self.assertEqual({row["coordinate"] for row in rows}, {name + ":1.2.3" for name in identities})
            self.assertTrue(all(row["sources"] == 1 and row["binaryNotices"] == 1 for row in rows))
            self.assertEqual(len(list(output.rglob("LICENSE"))), len(identities))
            self.assertFalse(list(output.rglob("*.class")))
            self.assertFalse(list(output.rglob("*.jar")))
            observed = {path.relative_to(output).as_posix(): sources.digest(path)
                        for path, _ in sources.source_files(output) if path.name != "maven-inventory.json"}
            sources.validate_maven_inventory(rows, observed)
            first = next(iter(observed))
            with self.assertRaisesRegex(ValueError, "changed Maven"):
                sources.validate_maven_inventory(rows, {**observed, first: "0" * 64})
            with self.assertRaises(ValueError):
                sources.validate_maven_inventory(rows, {key: value for key, value in observed.items() if key != first})
            with self.assertRaises(ValueError):
                sources.validate_maven_inventory(rows[:-1], observed)
            with self.assertRaises(ValueError):
                sources.validate_maven_inventory(rows, {**observed, "unknown/source": "a" * 64})

    def test_missing_smarttube_maven_sources_stop_collection(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.maven_fixture(root / "inputs", {"net.minidev:json-smart"})
            with self.assertRaisesRegex(ValueError, "Incomplete"):
                sources.collect_smarttube_maven_sources(root / "inputs", root / "sources")

    def test_j2v8_text_digest_checks_exact_section(self):
        import hashlib
        output = "  [ 4] .text PROGBITS 0000000000001000 000002 000004 00 AX 0 0 4\n"
        with mock.patch.object(sources.subprocess, "check_output", return_value=output):
            self.assertEqual(sources.elf_text_digest(b"xxcodeyy"), hashlib.sha256(b"code").hexdigest())
            with self.assertRaises(ValueError):
                sources.elf_text_digest(b"xx")
        with mock.patch.object(sources.subprocess, "check_output", return_value="no text"):
            with self.assertRaises(ValueError):
                sources.elf_text_digest(b"xxcodeyy")

    def test_j2v8_provenance_matches_full_apk_and_git_blob(self):
        import hashlib
        from package_system_modules import ABIS
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            shared, dist = root / "shared", root / "dist"
            (shared / "j2v8").mkdir(parents=True)
            (shared / "j2v8/build.gradle").write_text('versionName "6.2.1"\n')
            dist.mkdir()
            for abi in ABIS:
                source = shared / f"j2v8/src/main/jniLibs/{abi}/libj2v8.so"
                source.parent.mkdir(parents=True)
                source.write_bytes(abi.encode())
                with zipfile.ZipFile(dist / f"{abi}.apk", "w") as archive:
                    archive.writestr(f"lib/{abi}/libj2v8.so", abi.encode())
            def git(command, text):
                if command[-1] == "HEAD":
                    return "a" * 40
                data = (shared / command[-1].split(":", 1)[1]).read_bytes()
                return hashlib.sha1(f"blob {len(data)}\0".encode() + data).hexdigest()
            with mock.patch.object(sources.subprocess, "check_output", side_effect=git), mock.patch.object(
                    sources, "elf_text_digest", side_effect=lambda data: hashlib.sha256(data).hexdigest()):
                output = sources.collect_j2v8_provenance(shared, dist, root / "evidence")
                evidence = json.loads((output / "j2v8-provenance.json").read_text())
                self.assertEqual(evidence["nativeSourceCorrespondence"], "unverified")
                self.assertEqual({row["abi"] for row in evidence["libraries"]}, set(ABIS))
                with zipfile.ZipFile(dist / "x86.apk", "w") as archive:
                    archive.writestr("lib/x86/libj2v8.so", b"changed")
                with self.assertRaisesRegex(ValueError, "executable text differs"):
                    sources.collect_j2v8_provenance(shared, dist, root / "bad")

    def test_moonlight_reuses_verified_distribution_source_archives(self):
        import package_moonlight_sources as moonlight

        with tempfile.TemporaryDirectory() as temp:
            dist = Path(temp)
            prepared = dist / "moonlight-sources"
            prepared.mkdir()
            rows = []
            for name, pin in (("openssl", moonlight.OPENSSL), ("moonlight-mobile-deps", moonlight.MOBILE_DEPS)):
                archive = prepared / f"{name}-{pin[:12]}.tar.gz"
                archive.write_bytes(name.encode())
                rows.append({"component": name, "commit": pin, "archive": archive.name,
                             "sha256": sources.digest(archive)})
            (prepared / "manifest.json").write_text(json.dumps({
                "apks": {"abi": "apk"}, "update_manifest_sha256": "manifest", "sources": rows,
            }))
            with mock.patch.object(moonlight, "collect_apks", return_value={"abi": "apk"}), mock.patch.object(
                    moonlight, "verify_update_manifest", return_value="manifest"):
                destination = sources.moonlight_source_dependencies(dist, dist / "reuse")
                self.assertEqual({path.name for path in destination.iterdir()}, {row["archive"] for row in rows})
                (prepared / rows[0]["archive"]).write_bytes(b"modified")
                with self.assertRaisesRegex(ValueError, "does not match pinned openssl"):
                    sources.moonlight_source_dependencies(dist, dist / "invalid")

    def test_vlc_source_uses_build_tree_from_aar_receipt(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            libs = root / "app/libs"
            libs.mkdir(parents=True)
            aar = libs / "libvlc-vulkan.aar"
            aar.write_bytes(b"packaged VLC")
            source, toolchain = "a" * 64, "b" * 64
            build = root / ".native" / f"libvlcjni-ahb-experimental-{source[:16]}-{toolchain[:16]}"
            build.mkdir(parents=True)
            (build / ".ambient-source-hash").write_text(source)
            (build / ".ambient-toolchain-hash").write_text(toolchain)
            (libs / ".vlc-runtime.json").write_text(json.dumps({
                "version": 1, "mode": "1", "source": source, "toolchain": toolchain,
                "sha256": sources.digest(aar),
            }))
            with mock.patch.object(sources, "ROOT", root), mock.patch.dict(sources.os.environ, {"VLC_BUILD_ROOT": ""}):
                self.assertEqual(sources.vlc_build_root(), build)
                snapshot = root / "dist/full/.vlc"
                snapshot.mkdir(parents=True)
                (snapshot / aar.name).write_bytes(aar.read_bytes())
                (snapshot / ".vlc-runtime.json").write_bytes((libs / ".vlc-runtime.json").read_bytes())
                aar.write_bytes(b"replaced by another build")
                self.assertEqual(sources.vlc_build_root(snapshot.parent), build)
                (build / ".ambient-toolchain-hash").write_text("c" * 64)
                with self.assertRaisesRegex(ValueError, "does not match the AAR receipt"):
                    sources.vlc_build_root(snapshot.parent)

    def test_vlc_contrib_source_inventory_checks_recipe_and_git_pins(self):
        import hashlib
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            contrib = root / "contrib"
            tarballs = contrib / "tarballs"
            tarballs.mkdir(parents=True)
            pin = "a" * 40
            ffmpeg = tarballs / f"ffmpeg-{pin}.tar.xz"
            ffmpeg.write_bytes(b"ffmpeg")
            ffmpeg.with_name(f"ffmpeg-{pin}.githash").write_text(f"{pin} {ffmpeg}\n")
            placebo = tarballs / "libplacebo-v1.tar.bz2"
            placebo.write_bytes(b"placebo")
            sums = contrib / "src/libplacebo/SHA512SUMS"
            sums.parent.mkdir(parents=True)
            sums.write_text(f"{hashlib.sha512(b'placebo').hexdigest()}  {placebo.name}\n")
            output = sources.collect_vlc_contrib_provenance(contrib, root / "inventory", pin)
            rows = json.loads((output / "vlc-contrib-inventory.json").read_text())["archives"]
            self.assertEqual({row["recipeVerification"] for row in rows}, {"git-marker", "sha512"})
            placebo.write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "SHA512 mismatch"):
                sources.collect_vlc_contrib_provenance(contrib, root / "bad", pin)

    def test_all_modules_have_explicit_roots(self):
        self.assertEqual(11, len(sources.ROOTS))
        self.assertTrue(all(paths for paths in sources.ROOTS.values()))


if __name__ == "__main__":
    unittest.main()
