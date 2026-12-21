import datetime
import hashlib
import io
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

import module_bundle as bundle

SHA = "c" * 40
ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")


def candidate(root, module, run, legacy=False, version=None):
    version = run if version is None else version
    root.mkdir(parents=True)
    rows = []
    for abi in (("any",) if legacy else ABIS):
        asset = f"{module}--{abi}--baseline.zip"
        data = f"{module}/{abi}".encode()
        if legacy:
            # An asset-only package: a ZIP of nothing but the module's own asset tree.
            buffer = io.BytesIO()
            root_dir = {"shaders": "games/slang", "shadertoy": "visualizer/shadertoy"}[module]
            with zipfile.ZipFile(buffer, "w") as archive:
                archive.writestr(f"assets/{root_dir}/presets.json", b"{}")
            data = buffer.getvalue()
        (root / asset).write_bytes(data)
        rows.append({"module": module, "abi": abi, "profile": "baseline", "version": version, "hostApi": 1, "minSdk": 29,
                     "asset": asset, "size": len(data), "sha256": hashlib.sha256(data).hexdigest()})
    if not legacy:
        (root / "provenance.json").write_text(json.dumps({"module": module, "runId": str(run), **({"moduleBuildVersion": version} if version != run else {})}))
        (root / "corresponding-source.tar.gz").write_bytes(b"source " + module.encode())
    (root / "manifest.json").write_text(json.dumps({"schema": 1, "tag": f"modules-{module}-v{version}", "modules": rows}))
    return root


class ModuleBundleTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.checked = []

    def tearDown(self):
        self.temp.cleanup()

    def fake_verify(self, root, module, run_id, sha):
        names = {p.name for p in root.iterdir()}
        manifest = json.loads((root / "manifest.json").read_text())
        provenance = json.loads((root / "provenance.json").read_text())
        self.assertEqual(f"modules-{module}-v{provenance.get('moduleBuildVersion', run_id)}", manifest["tag"])
        self.assertEqual({"manifest.json", "provenance.json", "corresponding-source.tar.gz",
                          *(f"{module}--{abi}--baseline.zip" for abi in ABIS)}, names)
        self.assertEqual(b"source " + module.encode(), (root / "corresponding-source.tar.gz").read_bytes())
        self.checked.append((module, run_id, sha))

    def make(self):
        tag = bundle.bundle_tag("900", datetime.date(2026, 12, 16))
        self.assertEqual("modules-20261216-900", tag)
        out = self.root / "bundle"
        engines = bundle.build(out, tag, [candidate(self.root / "mpv", "mpv", 700),
                                          candidate(self.root / "vlc", "vlc", 800),
                                          candidate(self.root / "shaders", "shaders", 600, legacy=True),
                                          candidate(self.root / "shadertoy", "shadertoy", 650, legacy=True)])
        self.assertEqual(["mpv", "shaders", "shadertoy", "vlc"], engines)
        return out, tag

    def test_bundle_holds_every_engine_and_checks_each_as_its_own_candidate(self):
        out, tag = self.make()
        manifest = json.loads((out / "manifest.json").read_text())
        self.assertEqual(tag, manifest["tag"])
        self.assertEqual(10, len(manifest["modules"]))
        self.assertNotIn("shadertoy--provenance.json", {p.name for p in out.iterdir()})
        self.assertIn("mpv--provenance.json", {p.name for p in out.iterdir()})
        self.assertIn("vlc--corresponding-source.tar.gz", {p.name for p in out.iterdir()})
        (out / "manifest.json.sig").write_bytes(b"sig")
        self.assertEqual(tag, bundle.verify(out, SHA, tag, verify_module=self.fake_verify))
        self.assertEqual([("mpv", "700", SHA), ("vlc", "800", SHA)], self.checked)
        notes = bundle.notes(out, ["700", "800"])
        self.assertIn("- mpv (version 700)", notes)
        self.assertIn("Full APK build run: 700, 800.", notes)

    def test_stamp_is_separate_from_workflow_run(self):
        tag = bundle.bundle_tag("901", datetime.date(2026, 12, 16))
        out = self.root / "stamped"
        stamp = 8001800000000000
        bundle.build(out, tag, [candidate(self.root / "mpv", "mpv", 700, version=stamp)])
        manifest = json.loads((out / "manifest.json").read_text())
        self.assertEqual({stamp}, {row["version"] for row in manifest["modules"]})
        bundle.verify(out, SHA, tag, verify_module=self.fake_verify)
        self.assertEqual([("mpv", "700", SHA)], self.checked)

    def test_changed_extra_or_missing_files_fail(self):
        out, tag = self.make()
        with self.assertRaises(ValueError):
            bundle.verify(out, SHA, "modules-20261216-901", verify_module=self.fake_verify)
        (out / "stray.txt").write_text("x")
        with self.assertRaises(ValueError):
            bundle.verify(out, SHA, tag, verify_module=self.fake_verify)
        (out / "stray.txt").unlink()
        (out / "shaders--any--baseline.zip").write_bytes(b"changed")
        with self.assertRaises(ValueError):
            bundle.verify(out, SHA, tag, verify_module=self.fake_verify)

    def test_asset_package_rejects_host_binding_and_missing_index(self):
        root = candidate(self.root / "shadertoy", "shadertoy", 650, legacy=True)
        row = json.loads((root / "manifest.json").read_text())["modules"][0]
        with self.assertRaises(ValueError):
            bundle.legacy_shaders(root, dict(row, hostBindingSha256="a" * 64))
        path = root / row["asset"]
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("assets/visualizer/shadertoy/LICENSE.md", b"notice")
        row.update(size=path.stat().st_size, sha256=hashlib.sha256(path.read_bytes()).hexdigest())
        with self.assertRaises(ValueError):
            bundle.legacy_shaders(root, row)

    def test_asset_package_with_foreign_files_fails(self):
        root = candidate(self.root / "shadertoy", "shadertoy", 650, legacy=True)
        row = json.loads((root / "manifest.json").read_text())["modules"][0]
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as archive:
            archive.writestr("assets/visualizer/shadertoy/presets.json", b"{}")
            archive.writestr("lib/libevil.so", b"x")
        data = buffer.getvalue()
        (root / row["asset"]).write_bytes(data)
        row.update(size=len(data), sha256=hashlib.sha256(data).hexdigest())
        with self.assertRaises(ValueError):
            bundle.legacy_shaders(root, row)

    def test_duplicates_and_bad_tags_are_refused(self):
        with self.assertRaises(ValueError):
            bundle.build(self.root / "a", "modules-mpv-v1", [candidate(self.root / "m1", "mpv", 1)])
        with self.assertRaises(ValueError):
            bundle.build(self.root / "b", "modules-20261216-5", [candidate(self.root / "m2", "mpv", 1),
                                                                candidate(self.root / "m3", "mpv", 2)])
        self.assertTrue(bundle.is_bundle_tag("modules-20261216-5"))
        self.assertEqual("Ambient TV Engines – 2026-12-16", bundle.title("modules-20261216-5"))
        for tag in ("modules-20261316-5", "modules-mpv-v5", "modules-local-x", "modules-20261216-05"):
            self.assertFalse(bundle.is_bundle_tag(tag))


if __name__ == "__main__":
    unittest.main()
