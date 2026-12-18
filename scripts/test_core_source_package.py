import json
import random
import os
import io
import hashlib
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch
from core_source_package import package, digest, checkout_inventory, dependency_sources, scan_dependency_tree, BoundedAssetWriter, SourceSnapshotTar

class SourcePackageTests(unittest.TestCase):
    def test_patched_source_recipe_and_license_are_bound(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root/directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml", ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py"):
                (root/name).write_text("recipe")
            (root/"src/LICENSE").write_text("license")
            (root/"src/core.c").write_text("patched")
            (root/"src/core.o").write_bytes(b"compiled")
            report, output = root/"build.json", root/"source.tar.gz"
            report.write_text(json.dumps({"linked_source_files":["src/core.c"]}))
            package(root, output, report)
            with tarfile.open(output) as archive:
                self.assertIn("src/LICENSE", archive.getnames())
                self.assertIn("src/core.c", archive.getnames())
                self.assertNotIn("src/core.o", archive.getnames())
                self.assertIn("recipe/.github/workflows/cores.yml", archive.getnames())
                self.assertIn("recipe/.github/workflows/cores-build-shard.yml", archive.getnames())
                self.assertIn("recipe/source-inventory.json", archive.getnames())
            data = json.loads(report.read_text())
            self.assertEqual(data["source_sha256"], digest(output))
            self.assertEqual(data["source_size"], output.stat().st_size)
            first = digest(output)
            with patch("core_source_package.digest", side_effect=AssertionError("Unexpected archive reread")):
                package(root,output,report)
            self.assertEqual(first,digest(output))
            self.assertEqual(json.loads(report.read_text())["source_sha256"], first)
            report.write_text(json.dumps({"linked_source_files":["src/missing.h"]}))
            with self.assertRaisesRegex(ValueError,"Linked source files"):
                package(root,output,report)
            report.write_text("{}")
            (root/"src/LICENSE").unlink()
            with self.assertRaisesRegex(ValueError, "license"):
                package(root, output, report)
            self.assertFalse(output.exists())


    def test_xrick_upstream_readme_is_recorded_as_a_source_notice(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root / directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml",
                         ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py"):
                (root / name).write_text("recipe")
            notice = b"xrick upstream distribution terms"
            (root / "src/README").write_bytes(notice)
            (root / "src/core.c").write_text("source")
            report, output = root / "report.json", root / "source.tar.gz"
            linked = {"linked_source_files": ["src/core.c"]}
            report.write_text(json.dumps({**linked, "core": "other"}))
            with self.assertRaisesRegex(ValueError, "No license/notice"):
                package(root, output, report)
            self.assertFalse(output.exists())

            report.write_text(json.dumps({**linked, "core": "xrick"}))
            package(root, output, report)
            self.assertEqual(json.loads(report.read_text())["source_license_files"], ["src/README"])
            with tarfile.open(output) as archive:
                self.assertEqual(archive.extractfile("src/README").read(), notice)

    def test_filtered_hardlink_sources_and_license_aliases_are_readable(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root/directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml",
                         ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py"):
                (root/name).write_text("recipe")
            source = root/"src"
            (source/"00-excluded.o").write_bytes(b"source bytes")
            os.link(source/"00-excluded.o", source/"core.c")
            os.link(source/"core.c", source/"second.c")
            (source/"00-notice.txt").write_bytes(b"license bytes")
            os.link(source/"00-notice.txt", source/"LICENSE")
            report, output = root/"build.json", root/"source.tar.gz"
            report.write_text(json.dumps({"linked_source_files": ["src/core.c", "src/second.c"]}))
            package(root, output, report)
            with tarfile.open(output) as archive:
                self.assertNotIn("src/00-excluded.o", archive.getnames())
                for name in ("src/core.c", "src/second.c"):
                    self.assertEqual(archive.extractfile(name).read(), b"source bytes")
                self.assertTrue(archive.getmember("src/LICENSE").isfile())
                self.assertEqual(archive.extractfile("src/LICENSE").read(), b"license bytes")
            self.assertIn("src/LICENSE", json.loads(report.read_text())["source_license_files"])

            # Merely naming a symlink or directory cannot prove that a
            # linked translation unit was captured as a readable file.
            (source/"alias.c").symlink_to("missing.c")
            (source/"folder.c").mkdir()
            for bad in ("src/alias.c", "src/folder.c"):
                report.write_text(json.dumps({"linked_source_files": [bad]}))
                with self.subTest(path=bad), self.assertRaisesRegex(ValueError, "Linked source files"):
                    package(root, output, report)
                self.assertFalse(output.exists())

    def test_failed_provenance_publication_preserves_report(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root/directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml",
                         ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py"):
                (root/name).write_text("recipe")
            (root/"src/LICENSE").write_text("license")
            (root/"src/core.c").write_text("source")
            report, output = root/"report.json", root/"source.tar.gz"
            original = '{"linked_source_files": ["src/core.c"]}'
            report.write_text(original)
            replace = os.replace
            for fail_target in (output, report):
                def fail_replace(source, target):
                    if target == fail_target:
                        raise OSError("replace failed")
                    return replace(source, target)
                with self.subTest(target=fail_target):
                    with patch("core_source_package.os.replace", side_effect=fail_replace):
                        with self.assertRaisesRegex(OSError, "replace failed"):
                            package(root, output, report)
                    self.assertEqual(report.read_text(), original)
                    self.assertFalse(output.exists())
                    self.assertEqual(list(root.glob(".core-report-*")), [])
                    self.assertEqual(list(root.glob(".core-source-*")), [])
            package(root, output, report)
            self.assertEqual(json.loads(report.read_text())["source_sha256"], digest(output))
            self.assertEqual(list(root.glob(".core-report-*")), [])

    def test_symlink_output_leaves_are_rejected_without_touching_targets(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for leaf in ("archive", "report"):
                for exists in (False, True):
                    with self.subTest(leaf=leaf, exists=exists):
                        output, report = root/"source.tar.gz", root/"report.json"
                        report.write_text("{}")
                        target = root/"unrelated"
                        if exists:
                            target.write_bytes(b"untouched")
                        link = output if leaf == "archive" else report
                        link.unlink(missing_ok=True)
                        link.symlink_to(target)
                        with self.assertRaisesRegex(ValueError, "must not be symlinks"):
                            package(root, output, report)
                        self.assertTrue(link.is_symlink())
                        self.assertEqual(link.readlink(), target)
                        if exists:
                            self.assertEqual(target.read_bytes(), b"untouched")
                        else:
                            self.assertFalse(target.exists())
                        if leaf == "archive":
                            self.assertEqual(report.read_text(), "{}")
                        else:
                            self.assertFalse(output.exists())
                        link.unlink()
                        target.unlink(missing_ok=True)

    def test_inventory_prunes_git_objects_and_excluded_caches(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for relative in ("src/.git", "src/sub/.git", "src/.git/objects/fake/.git",
                             "src/.ccache/fake/.git", "build/dependency"):
                (root / relative).mkdir(parents=True)
            (root / "build/dependency/.git").write_text("gitdir: fixture\n")
            with patch("core_source_package.subprocess.check_output", return_value="a"*40+"\n") as git:
                self.assertEqual(checkout_inventory(root), {
                    "src": "a"*40, "src/sub": "a"*40, "build/dependency": "a"*40})
                self.assertEqual(git.call_count, 3)

    def test_asset_limit_and_overlapping_output_paths(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root/directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml",
                         ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py"):
                (root/name).write_text("recipe")
            source = root/"src/core.c"
            source.write_bytes(random.Random(27).randbytes(8192))
            (root/"src/LICENSE").write_text("license")
            report, output = root/"report.json", root/"source.tar.gz"
            report.write_text("{}")
            for bad in (source, root/"src/archive.tar.gz", root/"scripts/check_elf_pages.py", report):
                with self.subTest(path=bad), self.assertRaisesRegex(ValueError, "distinct and outside"):
                    package(root, bad, report)
            self.assertEqual(source.read_bytes(), random.Random(27).randbytes(8192))
            self.assertEqual(report.read_text(), "{}")
            os.link(source, output)
            with self.assertRaisesRegex(ValueError, "unshared files"):
                package(root, output, report)
            output.unlink()
            self.assertEqual(source.read_bytes(), random.Random(27).randbytes(8192))
            with patch("core_source_package.SOURCE_ASSET_LIMIT", 1024):
                with self.assertRaisesRegex(ValueError, "asset limit"):
                    package(root, output, report)
            self.assertFalse(output.exists())
            self.assertEqual(report.read_text(), "{}")
            package(root, output, report)
            self.assertGreater(output.stat().st_size, 1024)

    def test_dependency_inventory_reuses_port_scan_and_ignores_excluded_licenses(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root/"build/vcpkg_buildtrees/openssl/src"
            source.mkdir(parents=True)
            (source/"crypto.c").write_text("source")
            (source/".ccache").mkdir()
            (source/".ccache/LICENSE").write_text("excluded")
            library = root/"build/installed/lib"
            library.mkdir(parents=True)
            data = {"core": "cemu", "external_archive_evidence": {}}
            for name in ("libcrypto.a", "libssl.a"):
                path = library/name
                path.write_bytes(name.encode())
                data["external_archive_evidence"][str(path.relative_to(root))] = {"sha256": digest(path)}
            with self.assertRaisesRegex(ValueError, "Missing linked dependency licenses"):
                dependency_sources(root, data)
            (source/"LICENSE").write_text("included")
            with patch("core_source_package.scan_dependency_tree", wraps=scan_dependency_tree) as scan:
                inventory = dependency_sources(root, data)
                self.assertEqual(len(inventory), 2)
                self.assertEqual(sum(call.args[0] == source for call in scan.call_args_list), 1)
                for item in inventory.values():
                    self.assertEqual(item["licenses"], [str((source/"LICENSE").relative_to(root))])
            for bad in ("../libcrypto.a", str(library/"libcrypto.a")):
                with self.subTest(path=bad), self.assertRaisesRegex(ValueError, "outside build tree"):
                    dependency_sources(root, {"core": "cemu", "external_archive_evidence": {bad: {}}})

    def test_dependency_inventory_skips_symlink_sources_and_licenses(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            first = root/"src/dependencies/vcpkg/buildtrees/openssl/src"
            second = root/"build/vcpkg_buildtrees/openssl/src"
            first.mkdir(parents=True)
            second.mkdir(parents=True)
            (second/"crypto.c").write_text("real source")
            (second/"LICENSE").write_text("real license")
            (first/"alias.c").symlink_to(second/"crypto.c")
            (first/"LICENSE").symlink_to(second/"LICENSE")
            self.assertEqual(scan_dependency_tree(first), (False, []))
            self.assertEqual(scan_dependency_tree(second), (True, [second/"LICENSE"]))
            alias = root/"alias"
            alias.symlink_to(second, target_is_directory=True)
            self.assertEqual(scan_dependency_tree(alias), (False, []))

            library = root/"build/installed/lib/libcrypto.a"
            library.parent.mkdir(parents=True)
            library.write_bytes(b"fixture")
            name = str(library.relative_to(root))
            data = {"core": "cemu", "external_archive_evidence": {name: {"sha256": digest(library)}}}
            inventory = dependency_sources(root, data)
            self.assertEqual(inventory[name]["source_root"], str(second.relative_to(root)))
            self.assertEqual(inventory[name]["licenses"], [str((second/"LICENSE").relative_to(root))])

    def test_recipe_roots_and_required_files_cannot_follow_symlinks(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            outside = Path(temp) / "outside"
            outside.mkdir()
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root / directory).mkdir(parents=True)
            recipe_paths = ("cores/cores.json", ".github/workflows/cores.yml",
                            ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py",
                            "scripts/core_fixture.py")
            for name in recipe_paths:
                (root / name).write_text("recipe")
            (root / "src/LICENSE").write_text("license")
            (root / "src/core.c").write_text("source")
            report, output = root / "report.json", root / "source.tar.gz"
            report.write_text("{}")
            for relative in (*recipe_paths, "scripts/native_core_candidates", "scripts",
                             ".github", "cores", "src"):
                with self.subTest(path=relative):
                    path = root / relative
                    target = outside / "moved"
                    path.rename(target)
                    path.symlink_to(target, target_is_directory=target.is_dir())
                    try:
                        with self.assertRaisesRegex(ValueError, "symlinked"):
                            package(root, output, report)
                        self.assertFalse(output.exists())
                        self.assertEqual(report.read_text(), "{}")
                    finally:
                        path.unlink()
                        target.rename(path)
            build = root / "build"
            build.symlink_to(outside, target_is_directory=True)
            try:
                with self.assertRaisesRegex(ValueError, "Invalid source package build tree"):
                    package(root, output, report)
                self.assertFalse(output.exists())
            finally:
                build.unlink()
            missing = root / "scripts/check_elf_pages.py"
            missing.unlink()
            with self.assertRaisesRegex(ValueError, "Missing or symlinked core build recipe"):
                package(root, output, report)
            self.assertFalse(output.exists())
            missing.write_text("recipe")
            package(root, output, report)
            with tarfile.open(output) as archive:
                for name in recipe_paths:
                    self.assertEqual(archive.extractfile("recipe/" + name).read(), b"recipe")
                self.assertTrue(archive.getmember("recipe/scripts/native_core_candidates").isdir())
            self.assertEqual(json.loads(report.read_text())["source_sha256"], digest(output))

    def test_dependency_inventory_skips_symlinked_ancestors_and_git_metadata(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            outside = Path(temp) / "outside"
            first = outside / "vcpkg/buildtrees/openssl/src"
            second = root / "build/vcpkg_buildtrees/openssl/src"
            first.mkdir(parents=True)
            second.mkdir(parents=True)
            (root / "src").mkdir()
            (root / "src/dependencies").symlink_to(outside, target_is_directory=True)
            (first / "wrong.c").write_text("external")
            (first / "LICENSE").write_text("external license")
            (second / "right.c").write_text("source")
            (second / "LICENSE").write_text("license")
            library = root / "build/installed/lib/libcrypto.a"
            library.parent.mkdir(parents=True)
            library.write_bytes(b"fixture")
            name = library.relative_to(root).as_posix()
            data = {"core": "cemu", "external_archive_evidence": {name: {"sha256": digest(library)}}}
            inventory = dependency_sources(root, data)
            self.assertEqual(inventory[name]["source_root"], second.relative_to(root).as_posix())
            self.assertEqual(inventory[name]["licenses"], [(second / "LICENSE").relative_to(root).as_posix()])
            (second / "right.c").unlink()
            with self.assertRaisesRegex(ValueError, "Missing linked dependency source"):
                dependency_sources(root, data)
            (outside / ".git").mkdir()
            (root / "src/.git").symlink_to(outside / ".git", target_is_directory=True)
            with patch("core_source_package.subprocess.check_output") as git:
                with self.assertRaisesRegex(ValueError, "Symlinked Git metadata"):
                    checkout_inventory(root)
                git.assert_not_called()

    def test_archive_omits_transitive_symlink_escapes_and_preserves_safe_links(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src/dir", "build", "cores", ".github/workflows",
                              "scripts/native_core_candidates"):
                (root / directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml",
                         ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py"):
                (root / name).write_text("recipe")
            (root / "src/LICENSE").write_text("license")
            (root / "src/core.c").write_text("source")
            (root / "build/generated.h").write_text("header")
            (root / "outside.txt").write_text("not packaged")
            candidates = root / "scripts/native_core_candidates"
            (candidates / "patch.txt").write_text("patch")
            links = {
                "src/safe.c": "core.c",
                "src/safe-generated.h": "../build/generated.h",
                "src/dir/anchor": "..",
                "src/escape": "dir/anchor/../outside.txt",
                "src/direct-escape": "../outside.txt",
                "src/absolute": str(root / "src/core.c"),
                "src/cycle": "cycle",
                "src/cycle-a": "cycle-b",
                "src/cycle-b": "cycle-a",
                "src/dangling": "missing",
                "src/backslash": "x\\\\y",
                "src/not-archived": "../scripts/check_elf_pages.py",
                "scripts/native_core_candidates/safe": "patch.txt",
                "scripts/native_core_candidates/escape": "../../src/core.c",
            }
            for path, target in links.items():
                (root / path).symlink_to(target)
            report, output = root / "report.json", root / "source.tar.gz"
            report.write_text("{}")
            package(root, output, report)
            with tarfile.open(output) as archive:
                names = set(archive.getnames())
                safe = ("src/safe.c", "src/safe-generated.h", "src/dir/anchor",
                        "recipe/scripts/native_core_candidates/safe")
                for name in safe:
                    self.assertTrue(archive.getmember(name).issym(), name)
                for name in ("src/escape", "src/direct-escape", "src/absolute", "src/cycle",
                             "src/cycle-a", "src/cycle-b", "src/dangling", "src/backslash",
                             "src/not-archived", "recipe/scripts/native_core_candidates/escape"):
                    self.assertNotIn(name, names)
                extracted = root / "extracted"
                archive.extractall(extracted, filter="data")
                self.assertEqual((extracted / "src/safe.c").read_text(), "source")
                self.assertEqual((extracted / "src/safe-generated.h").read_text(), "header")
                self.assertEqual((extracted / "recipe/scripts/native_core_candidates/safe").read_text(), "patch")

    def test_compression_is_staged_and_failure_cleans_partial_output(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root / directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml",
                         ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py"):
                (root / name).write_text("recipe")
            (root / "src/LICENSE").write_text("license")
            (root / "src/core.c").write_text("source")
            report, output = root / "report.json", root / "source.tar.gz"
            report.write_text("{}")
            output.write_bytes(b"old")
            write = BoundedAssetWriter.write
            observed = []
            def inspect_write(writer, data):
                self.assertEqual(output.read_bytes(), b"old")
                self.assertEqual(len(list(root.glob(".core-source-*"))), 1)
                observed.append(len(data))
                return write(writer, data)
            with patch.object(BoundedAssetWriter, "write", inspect_write):
                package(root, output, report)
            self.assertTrue(observed)
            self.assertEqual(json.loads(report.read_text())["source_sha256"], digest(output))
            self.assertEqual(list(root.glob(".core-source-*")), [])
            old_report = report.read_bytes()
            with patch("core_source_package.SOURCE_ASSET_LIMIT", 16):
                with self.assertRaisesRegex(ValueError, "asset limit"):
                    package(root, output, report)
            self.assertFalse(output.exists())
            self.assertEqual(report.read_bytes(), old_report)
            self.assertEqual(list(root.glob(".core-source-*")), [])

    def test_streaming_hash_and_write_boundary(self):
        stream = io.BytesIO()
        writer = BoundedAssetWriter(stream, 7)
        self.assertEqual(writer.write(b"abc"), 3)
        self.assertEqual(writer.write(b"def"), 3)
        self.assertEqual(writer.tell(), 6)
        self.assertEqual(writer.sha256.hexdigest(), hashlib.sha256(b"abcdef").hexdigest())
        with self.assertRaisesRegex(ValueError, "asset limit"):
            writer.write(b"g")
        self.assertEqual(stream.getvalue(), b"abcdef")
        self.assertEqual(writer.tell(), 6)
        with patch.object(stream, "write", return_value=0):
            with self.assertRaisesRegex(OSError, "Short write"):
                BoundedAssetWriter(stream, 10).write(b"z")

    def test_archive_excludes_links_through_filtered_or_unarchived_links(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src/dir", "src/.ccache", "src/cache.o", "build", "cores",
                              ".github/workflows", "scripts/native_core_candidates"):
                (root / directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml",
                         ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py",
                         "src/LICENSE", "src/core.c", "src/ignored.o", "src/.ccache/hidden.c",
                         "src/cache.o/hidden.c", "build/generated.h",
                         "scripts/native_core_candidates/patch.txt"):
                (root / name).write_text("data")
            links = {
                "src/dir/anchor": "..",
                "src/safe": "core.c",
                "src/chain": "safe",
                "src/safe-generated": "../build/generated.h",
                "src/abs": str(root / "src/core.c"),
                "src/abs-chain": "abs",
                "src/filtered": "ignored.o",
                "src/filtered-dir": ".ccache/hidden.c",
                "src/filtered-suffix-dir": "cache.o/hidden.c",
                "src/filtered-dotdot": ".ccache/../core.c",
                "src/cycle": "cycle",
                "src/bad-parent": "dir/anchor/../outside.txt",
                "src/safe-parent": "dir/anchor/core.c",
                "scripts/native_core_candidates/safe": "patch.txt",
                "scripts/native_core_candidates/escape": "../../src/core.c",
            }
            for name, target in links.items():
                (root / name).symlink_to(target)
            expected = {"src/dir/anchor", "src/safe", "src/chain", "src/safe-generated",
                        "src/safe-parent", "scripts/native_core_candidates/safe"}
            report, output = root / "report.json", root / "source.tar.gz"
            report.write_text("{}")
            package(root, output, report)
            with tarfile.open(output) as archive:
                archive.extractall(root / "extracted", filter="data")
                names = set(archive.getnames())
                for name in links:
                    arcname = "recipe/" + name if name.startswith("scripts/") else name
                    with self.subTest(name=name):
                        if name in expected:
                            self.assertTrue(archive.getmember(arcname).issym())
                            self.assertTrue((root / "extracted" / arcname).exists())
                        else:
                            self.assertNotIn(arcname, names)

    def test_changed_source_member_aborts_publication(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root / directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml",
                         ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py",
                         "src/LICENSE"):
                (root / name).write_text("data")
            source, second = root / "src/first.c", root / "src/second.c"
            source.write_bytes(b"old")
            os.link(source, second)
            report, output = root / "report.json", root / "source.tar.gz"
            original = '{"linked_source_files": ["src/first.c", "src/second.c"]}'
            report.write_text(original)
            addfile = SourceSnapshotTar.addfile
            def mutate(archive, info, fileobj=None):
                result = addfile(archive, info, fileobj)
                if info.name == "src/first.c":
                    source.write_bytes(b"new")
                return result
            with patch.object(SourceSnapshotTar, "addfile", mutate):
                with self.assertRaisesRegex(ValueError, "Source archive member changed"):
                    package(root, output, report)
            self.assertFalse(output.exists())
            self.assertEqual(report.read_text(), original)
            self.assertEqual(list(root.glob(".core-source-*")), [])
            # A stable hardlink remains readable and is emitted only once.
            package(root, output, report)
            with tarfile.open(output) as archive:
                self.assertTrue(archive.getmember("src/second.c").islnk())
                self.assertEqual(archive.extractfile("src/second.c").read(), b"new")

    def test_hardlink_rejects_changed_previous_member(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source, alias = root / "first.c", root / "second.c"
            source.write_bytes(b"old")
            os.link(source, alias)
            with SourceSnapshotTar.open(fileobj=io.BytesIO(), mode="w|", dereference=False) as archive:
                archive.add(source, arcname="src/first.c")
                source.write_bytes(b"new")
                with self.assertRaisesRegex(ValueError, "Source hardlink changed"):
                    archive.add(alias, arcname="src/second.c")

    def test_snapshot_open_does_not_follow_replaced_source_leaf(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source, outside = root / "core.c", root / "outside"
            source.write_bytes(b"old")
            outside.write_bytes(b"private")
            original_open = os.open
            def replace(path, flags, *args, **kwargs):
                if os.fspath(path) == os.fspath(source):
                    source.unlink()
                    source.symlink_to(outside)
                return original_open(path, flags, *args, **kwargs)
            with SourceSnapshotTar.open(fileobj=io.BytesIO(), mode="w|", dereference=False) as archive:
                with patch("core_source_package.os.open", replace):
                    with self.assertRaises(OSError):
                        archive.add(source, arcname="src/core.c")
            self.assertEqual(outside.read_bytes(), b"private")

    def test_materialized_hardlink_cannot_capture_two_versions(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source, alias = root / "first.c", root / "LICENSE"
            source.write_bytes(b"old")
            os.link(source, alias)
            from core_source_package import repair_filtered_hardlink
            with SourceSnapshotTar.open(fileobj=io.BytesIO(), mode="w|", dereference=False) as archive:
                archive.add(source, arcname="first.c")
                source.write_bytes(b"new")
                def materialize(info):
                    repair_filtered_hardlink(info, root, {"first.c"})
                    return info
                with self.assertRaisesRegex(ValueError, "Source hardlink changed"):
                    archive.add(alias, arcname="LICENSE", filter=materialize)

    def package_fixture(self, temp):
        root = Path(temp)
        for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
            (root/directory).mkdir(parents=True)
        for name in ("cores/cores.json", ".github/workflows/cores.yml",
                     ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py",
                     "src/LICENSE", "src/core.c"):
            (root/name).write_text("fixture")
        (root/"report.json").write_text('{"linked_source_files":["src/core.c"]}')
        return root

    def test_late_source_or_recipe_change_aborts_package(self):
        for changed in ("src/core.c", "src/LICENSE", "cores/cores.json", "src"):
            with self.subTest(changed=changed), tempfile.TemporaryDirectory() as temp:
                root = self.package_fixture(temp)
                report, output = root/"report.json", root/"source.tar.gz"
                original = report.read_bytes()
                addfile = SourceSnapshotTar.addfile

                def mutate(archive, info, fileobj=None):
                    result = addfile(archive, info, fileobj)
                    if info.name == "recipe/source-inventory.json":
                        path = root/changed
                        if path.is_dir():
                            (path/"late.c").write_text("late")
                        else:
                            path.write_text("changed")
                    return result

                with patch.object(SourceSnapshotTar, "addfile", mutate):
                    with self.assertRaisesRegex(ValueError, "Source archive member changed"):
                        package(root, output, report)
                self.assertEqual(report.read_bytes(), original)
                self.assertFalse(output.exists())
                self.assertEqual(list(root.glob(".core-source-*")), [])

    def test_late_report_and_destination_replacements_preserve_foreign_data(self):
        for changed in ("report.json", "source.tar.gz"):
            with self.subTest(changed=changed), tempfile.TemporaryDirectory() as temp:
                root = self.package_fixture(temp)
                report, output = root/"report.json", root/"source.tar.gz"
                output.write_bytes(b"old")
                original = report.read_bytes()
                verify = SourceSnapshotTar.verify_members

                def mutate(archive):
                    verify(archive)
                    path = root/changed
                    path.unlink()
                    path.write_bytes(b"foreign")

                with patch.object(SourceSnapshotTar, "verify_members", mutate):
                    with self.assertRaisesRegex(ValueError, "changed"):
                        package(root, output, report)
                self.assertEqual((root/changed).read_bytes(), b"foreign")
                if changed == "report.json":
                    self.assertFalse(output.exists())
                else:
                    self.assertEqual(report.read_bytes(), original)
                self.assertEqual(list(root.glob(".core-source-*")), [])

    def test_replaced_archive_stage_is_not_published_or_deleted(self):
        with tempfile.TemporaryDirectory() as temp:
            root = self.package_fixture(temp)
            report, output = root/"report.json", root/"source.tar.gz"
            original = report.read_bytes()
            verify = SourceSnapshotTar.verify_members

            def mutate(archive):
                verify(archive)
                stage, = root.glob(".core-source-*")
                stage.rename(root/"original-stage")
                stage.write_bytes(b"foreign")

            with patch.object(SourceSnapshotTar, "verify_members", mutate):
                with self.assertRaisesRegex(ValueError, "stage changed"):
                    package(root, output, report)
            stage, = root.glob(".core-source-*")
            self.assertEqual(stage.read_bytes(), b"foreign")
            self.assertFalse(output.exists())
            self.assertEqual(report.read_bytes(), original)

    def test_external_archive_snapshot_rechecks_excluded_link_input(self):
        for changed in ("stable", "content", "target"):
            with self.subTest(changed=changed), tempfile.TemporaryDirectory() as temp:
                root = self.package_fixture(temp)
                source = root/"src/deps-build/freetype"
                source.mkdir(parents=True)
                (source/"LICENSE").write_text("license")
                (source/"lib.c").write_text("code")
                library = root/"build/libfreetype.a"
                library.parent.mkdir()
                target = root/"build/original.a"
                target.write_bytes(b"archive")
                library.symlink_to(target.name)
                report, output = root/"report.json", root/"source.tar.gz"
                report.write_text(json.dumps({"core": "armsx2", "external_archive_evidence": {
                    "build/libfreetype.a": {"sha256": digest(target)}}}))
                original = report.read_bytes()
                addfile = SourceSnapshotTar.addfile

                def mutate(archive, info, fileobj=None):
                    result = addfile(archive, info, fileobj)
                    if info.name == "recipe/source-inventory.json":
                        if changed == "content":
                            target.write_bytes(b"changed")
                        elif changed == "target":
                            alternate = target.with_name("alternate.a")
                            alternate.write_bytes(b"archive")
                            library.unlink()
                            library.symlink_to(alternate.name)
                    return result

                with patch.object(SourceSnapshotTar, "addfile", mutate):
                    if changed == "stable":
                        package(root, output, report)
                        self.assertEqual(json.loads(report.read_text())["source_sha256"], digest(output))
                        with tarfile.open(output) as archive:
                            self.assertNotIn("build/libfreetype.a", archive.getnames())
                            self.assertIn("src/deps-build/freetype/LICENSE", archive.getnames())
                    else:
                        with self.assertRaisesRegex(ValueError, "External linked archive"):
                            package(root, output, report)
                        self.assertFalse(output.exists())
                        self.assertEqual(report.read_bytes(), original)

    def test_nested_checkout_and_recipe_inventory_rechecked(self):
        for changed in ("stable", "head", "new_checkout", "missing_git", "new_recipe", "new_build"):
            with self.subTest(changed=changed), tempfile.TemporaryDirectory() as temp:
                root = self.package_fixture(temp)
                (root/"src/.git").mkdir()
                report, output = root/"report.json", root/"source.tar.gz"
                original = report.read_bytes()
                add = SourceSnapshotTar.add
                heads = ["a"*40, "b"*40 if changed == "head" else "a"*40]

                def mutate(archive, name, arcname=None, recursive=True, *, filter=None):
                    if arcname == "src":
                        if changed == "new_checkout":
                            (root/"src/extra/.git").mkdir(parents=True)
                        elif changed == "new_recipe":
                            (root/"scripts/core_late.py").write_text("recipe")
                        elif changed == "new_build":
                            (root/"build").mkdir()
                    return add(archive, name, arcname, recursive, filter=filter)

                addfile = SourceSnapshotTar.addfile

                def remove_git(archive, info, fileobj=None):
                    result = addfile(archive, info, fileobj)
                    if changed == "missing_git" and info.name == "recipe/source-inventory.json":
                        (root/"src/.git").rmdir()
                    return result

                with patch("core_source_package.subprocess.check_output", side_effect=heads), \
                     patch.object(SourceSnapshotTar, "add", mutate), \
                     patch.object(SourceSnapshotTar, "addfile", remove_git):
                    if changed == "stable":
                        package(root, output, report)
                        self.assertEqual(json.loads(report.read_text())["source_checkouts"], {"src": "a"*40})
                    else:
                        with self.assertRaisesRegex(ValueError, "checkout|recipe root|Git metadata"):
                            package(root, output, report)
                        self.assertFalse(output.exists())
                        self.assertEqual(report.read_bytes(), original)

    def test_archive_replacement_during_report_staging_is_rejected(self):
        import core_source_package as module
        with tempfile.TemporaryDirectory() as temp:
            root = self.package_fixture(temp)
            report, output = root/"report.json", root/"source.tar.gz"
            original = report.read_bytes()
            dumps = json.dumps

            def mutate(*args, **kwargs):
                result = dumps(*args, **kwargs)
                if output.exists():
                    output.rename(root/"original-archive")
                    output.write_bytes(b"foreign")
                return result

            with patch.object(module.json, "dumps", mutate):
                with self.assertRaisesRegex(ValueError, "destination changed"):
                    package(root, output, report)
            self.assertEqual(output.read_bytes(), b"foreign")
            self.assertEqual(report.read_bytes(), original)
            self.assertEqual(list(root.glob(".core-report-*")), [])

    def test_dependency_scan_prunes_binary_suffix_directories(self):
        from core_source_package import scan_dependency_tree, checkout_inventory
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            hidden = root / "src/cache.o"
            (hidden / ".git").mkdir(parents=True)
            (hidden / "fake.c").write_text("source")
            (hidden / "LICENSE").write_text("license")
            self.assertEqual(scan_dependency_tree(root / "src"), (False, []))
            self.assertEqual(checkout_inventory(root), {})
            (root / "src/real.c").write_text("source")
            (root / "src/LICENSE").write_text("license")
            self.assertEqual(scan_dependency_tree(root / "src"), (True, [root / "src/LICENSE"]))
