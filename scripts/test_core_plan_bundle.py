"""Verify the same plan bytes at dispatch, build and publication."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from core_matrix_shards import (
    MAX_JOBS, plan_artifact_name, verify_plan_bundle, write_shards,
)

SCRIPT = Path(__file__).with_name("core_matrix_shards.py")
ROOT = SCRIPT.resolve().parents[1]


class CorePlanBundleTest(unittest.TestCase):
    def make_plan(self, directory, count, reused=0, repair=None):
        jobs = [{"artifact": f"core-{i}", "args": "unicode \u00e9 \U0001f600"} for i in range(count)]
        matrix = {"include": jobs}
        directory.mkdir(parents=True, exist_ok=True)
        for name, value in (("matrix.json", matrix),
                            ("reuse.json", [{"tag": "old", "entry": {"core": f"old-{i}"}} for i in range(reused)]),
                            ("repair-index.json", repair)):
            (directory / name).write_text(json.dumps(value) + "\n", encoding="utf-8")
        descriptor = write_shards(matrix, directory)
        return jobs, descriptor

    def test_zero_delta_full_and_repair_plans(self):
        for count, reused, repair in ((0, 0, None), (0, 225, {"tag": "repair"}),
                                       (1, 224, None), (225, 0, None), (545, 0, None)):
            for profile in ("baseline", "optimized", "optimized-a57"):
                with self.subTest(count=count, profile=profile), tempfile.TemporaryDirectory() as temp:
                    directory = Path(temp)
                    jobs, descriptor = self.make_plan(directory, count, reused, repair)
                    name = plan_artifact_name(directory, profile, "1")
                    self.assertRegex(name, rf"^release-plan-{profile}-1-[0-9a-f]{{64}}$")
                    self.assertIsNone(verify_plan_bundle(directory, name))
                    flattened = []
                    for item in descriptor["include"]:
                        shard = json.loads(verify_plan_bundle(directory, name, item["shard"]))
                        self.assertLessEqual(len(shard["include"]), MAX_JOBS)
                        flattened.extend(shard["include"])
                    self.assertEqual(flattened, jobs)
                    self.assertEqual(plan_artifact_name(directory, profile, "1"), name)
                    with self.assertRaisesRegex(ValueError, "Unknown"):
                        verify_plan_bundle(directory, name, len(descriptor["include"]))
                    with self.assertRaisesRegex(ValueError, "Unknown"):
                        verify_plan_bundle(directory, name, -1)

    def test_changed_plan_bytes_shards_and_file_set_fail_closed(self):
        for mutation in ("matrix", "reuse", "repair", "shard", "missing", "extra", "symlink", "digest"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp)
                self.make_plan(directory, MAX_JOBS + 1, 1)
                name = plan_artifact_name(directory, "baseline", "1")
                if mutation in ("matrix", "reuse", "repair"):
                    filename = {"matrix": "matrix.json", "reuse": "reuse.json", "repair": "repair-index.json"}[mutation]
                    path = directory / filename
                    path.write_bytes(path.read_bytes() + b" ")
                elif mutation == "shard":
                    path = directory / "shard-0.json"
                    path.write_bytes((directory / "shard-1.json").read_bytes())
                elif mutation == "missing":
                    (directory / "shard-1.json").unlink()
                elif mutation == "extra":
                    (directory / "shard-02.json").write_text("{}")
                elif mutation == "symlink":
                    path = directory / "reuse.json"
                    path.unlink()
                    path.symlink_to("matrix.json")
                else:
                    name = name[:-1] + ("1" if name.endswith("0") else "0")
                for shard in (None, 0):
                    with self.assertRaises(ValueError):
                        verify_plan_bundle(directory, name, shard)

    def test_cli_dispatch_worker_and_publisher(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            jobs, _ = self.make_plan(directory, MAX_JOBS + 1)
            def run(*args):
                return subprocess.run([sys.executable, str(SCRIPT), "--output", temp, *args],
                                      capture_output=True, text=True, timeout=15)
            dispatch = run("--name-plan", "optimized-a57", "2")
            self.assertEqual(dispatch.returncode, 0, dispatch.stderr)
            name = dispatch.stdout.strip()
            for index in (0, 1):
                worker = run("--verify-plan", name, "--shard", str(index))
                self.assertEqual(worker.returncode, 0, worker.stderr)
                self.assertEqual(json.loads(worker.stdout)["include"], jobs[index*MAX_JOBS:(index+1)*MAX_JOBS])
            publisher = run("--verify-plan", name)
            self.assertEqual(publisher.returncode, 0, publisher.stderr)
            self.assertEqual(publisher.stdout, "")
            (directory / "repair-index.json").write_text('{"tag":"different"}')
            for args in (("--verify-plan", name), ("--verify-plan", name, "--shard", "0")):
                failed = run(*args)
                self.assertNotEqual(failed.returncode, 0)
                self.assertEqual(failed.stdout, "")

    def test_publication_preflight_counts_profiles_identities_and_repair(self):
        for profile in ("baseline", "optimized", "optimized-a57"):
            for mutation in ("valid", "reuse-only", "repair", "count", "total",
                             "empty", "wrong-profile", "duplicate", "bad-abi",
                             "bad-entry", "mixed-repair", "wrong-repair-tag"):
                with self.subTest(profile=profile, mutation=mutation), tempfile.TemporaryDirectory() as temp:
                    directory = Path(temp)
                    prefix = "core" if profile == "baseline" else "candidate-" + profile
                    job = {"artifact": f"{prefix}-mgba-arm64-v8a", "core": "mgba",
                           "abi": "arm64-v8a", "profile": profile}
                    record = {"tag": "old", "entry": {"core": "snes9x", "abi": "arm64-v8a"}}
                    jobs, reuse, repair = [job], [record], None
                    if mutation in ("reuse-only", "repair", "wrong-repair-tag", "empty"):
                        jobs = []
                    if mutation in ("repair", "mixed-repair", "wrong-repair-tag"):
                        repair = {"tag": "different" if mutation == "wrong-repair-tag" else "old"}
                    if mutation == "empty":
                        reuse = []
                    elif mutation == "wrong-profile":
                        job["profile"] = "thinlto"
                    elif mutation == "duplicate":
                        record["entry"]["core"] = "mgba"
                    elif mutation == "bad-abi":
                        record["entry"]["abi"] = "mips"
                    elif mutation == "bad-entry":
                        record["entry"] = []
                    matrix = {"include": jobs}
                    for name, value in (("matrix.json", matrix), ("reuse.json", reuse), ("repair-index.json", repair)):
                        (directory / name).write_text(json.dumps(value), encoding="utf-8")
                    write_shards(matrix, directory)
                    name = plan_artifact_name(directory, profile, "1")
                    count, total = len(jobs), len(jobs) + len(reuse)
                    count += mutation == "count"
                    total += mutation == "total"
                    args = (profile, count, total)
                    if mutation in ("valid", "reuse-only", "repair"):
                        self.assertIsNone(verify_plan_bundle(directory, name, publication=args))
                    else:
                        with self.assertRaises(ValueError):
                            verify_plan_bundle(directory, name, publication=args)
                    with self.assertRaises(ValueError):
                        verify_plan_bundle(directory, name, publication=("thinlto", count, total))

    def test_real_catalog_incremental_plan_to_worker_and_publisher(self):
        # Exercise the actual catalog planner and selection logic, while
        # replacing only the external build fingerprint computation.
        import hashlib
        from unittest.mock import patch
        from core_build_policy import plan
        from core_release_incremental import key, select

        catalog = json.loads((ROOT / "cores/cores.json").read_text())
        def fixture_fingerprint(job, *args, **kwargs):
            return hashlib.sha256(job["commit"].encode()).hexdigest()

        for profile in ("baseline", "optimized", "optimized-a57"):
            desired = plan(catalog, "push", "refs/heads/main", False, profile=profile)
            jobs = desired["include"]
            expected = {(entry["core"], abi) for entry in catalog["cores"]
                        for abi in entry.get("abis", catalog["abis"])
                        if profile != "optimized-a57" or abi == "arm64-v8a"}
            self.assertEqual({key(job) for job in jobs}, expected)
            self.assertEqual(len(jobs), len(expected))
            records = {key(job): {"tag": "old", "entry": {
                "core": job["core"], "abi": job["abi"], "fingerprint": fixture_fingerprint(job)}}
                       for job in jobs}
            changed_jobs = [dict(job) for job in jobs]
            changed_jobs[0]["commit"] = "0" * 40 if jobs[0]["commit"] != "0" * 40 else "1" * 40
            with patch("core_release_incremental.fingerprint", side_effect=fixture_fingerprint):
                unchanged = select(desired, records, expected, profile, "fixture")
                delta = select({"include": changed_jobs}, records, expected, profile, "fixture")
                full = select(desired, records, expected, profile, "fixture", force=True)
            self.assertFalse(unchanged["publish"])
            self.assertTrue(delta["publish"])
            self.assertTrue(full["publish"])
            for result, rebuilt in ((unchanged, 0), (delta, 1), (full, len(expected))):
                with self.subTest(profile=profile, rebuilt=rebuilt), tempfile.TemporaryDirectory() as temp:
                    directory = Path(temp)
                    matrix = result["matrix"]
                    for name, value in (("matrix.json", matrix), ("reuse.json", result["reuse"]),
                                        ("repair-index.json", None)):
                        (directory / name).write_text(json.dumps(value), encoding="utf-8")
                    descriptor = write_shards(matrix, directory)
                    name = plan_artifact_name(directory, profile, "1")
                    self.assertIsNone(verify_plan_bundle(directory, name,
                                                        publication=(profile, rebuilt, len(expected))))
                    actual = [job for item in descriptor["include"]
                              for job in json.loads(verify_plan_bundle(directory, name, item["shard"]))["include"]]
                    self.assertEqual(len(actual), rebuilt)
                    self.assertEqual(actual, matrix["include"])
                    combined = [key(job) for job in actual] + [key(record["entry"]) for record in result["reuse"]]
                    self.assertEqual(len(combined), len(expected))
                    self.assertEqual(set(combined), expected)

    def test_workflows_verify_before_consuming_plan(self):
        single = (ROOT / ".github/workflows/cores.yml").read_text()
        worker = (ROOT / ".github/workflows/cores-build-shard.yml").read_text()
        self.assertIn('--name-plan "$PROFILE" "$GITHUB_RUN_ATTEMPT"', single)
        publish = single.split("\n  publish:\n", 1)[1]
        self.assertLess(publish.index('--verify-plan "$PLAN_ARTIFACT"'),
                        publish.index("Download exact planned core artifacts"))
        self.assertLess(publish.index('--publication "$PROFILE" "$COUNT" "$TOTAL"'),
                        publish.index("Download exact planned core artifacts"))
        shard = worker.split("\n  build:\n", 1)[0]
        self.assertLess(shard.index("actions/checkout"), shard.index("actions/download-artifact"))
        self.assertLess(shard.index('--verify-plan "$PLAN_ARTIFACT" --shard "$SHARD"'),
                        shard.index('echo "matrix=$matrix"'))

    def test_strict_json_and_snapshot_budgets(self):
        from unittest.mock import patch
        import core_matrix_shards as shards

        for filename, malformed in (
            ("matrix.json", b'{"include":[],"include":[]}'),
            ("reuse.json", b'[{"entry":{"core":"a","core":"b"}}]'),
            ("reuse.json", b'[{"x":NaN}]'),
            ("repair-index.json", b'{"x":1e999}'),
            ("repair-index.json", b'{"x":-Infinity}'),
            ("repair-index.json", b'{"x":"\xff"}'),
            ("matrix.json", b'[' * 2000 + b']' * 2000),
        ):
            with self.subTest(filename=filename, malformed=malformed[:50]), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp)
                self.make_plan(directory, 1)
                (directory / filename).write_bytes(malformed)
                with self.assertRaises(ValueError):
                    plan_artifact_name(directory, "baseline", "1")
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            self.make_plan(directory, 1)
            name = plan_artifact_name(directory, "baseline", "1")
            total = sum(path.stat().st_size for path in directory.iterdir())
            with patch.object(shards, "MAX_PLAN_TOTAL_BYTES", total):
                verify_plan_bundle(directory, name)
            with patch.object(shards, "MAX_PLAN_TOTAL_BYTES", total - 1):
                with self.assertRaisesRegex(ValueError, "total byte limit"):
                    verify_plan_bundle(directory, name)
            path = directory / "matrix.json"
            size = path.stat().st_size
            self.assertEqual(shards.read_plan_file(path, size), path.read_bytes())
            with self.assertRaisesRegex(ValueError, "byte limit"):
                shards.read_plan_file(path, size - 1)

    def test_directory_and_member_replacement_during_verification(self):
        import os
        from unittest.mock import patch
        import core_matrix_shards as shards

        for mutation in ("replace-member", "rewrite-member", "add-member", "replace-root"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp) / "plan"
                self.make_plan(directory, MAX_JOBS + 1)
                artifact = plan_artifact_name(directory, "baseline", "1")
                original = shards.read_plan_file
                changed = False

                def read(*args, **kwargs):
                    nonlocal changed
                    data = original(*args, **kwargs)
                    if args[0] == "shard-1.json" and not changed:
                        changed = True
                        if mutation == "replace-root":
                            directory.rename(Path(temp) / "retired")
                            directory.mkdir()
                        elif mutation == "replace-member":
                            path = directory / "matrix.json"
                            backup = directory / "replacement"
                            backup.write_bytes(path.read_bytes())
                            os.replace(backup, path)
                        elif mutation == "rewrite-member":
                            path = directory / "reuse.json"
                            path.write_bytes(b"{}")
                        else:
                            (directory / "extra").write_text("extra")
                    return data

                with patch.object(shards, "read_plan_file", side_effect=read):
                    with self.assertRaisesRegex(ValueError, "changed"):
                        verify_plan_bundle(directory, artifact, 0)
                self.assertTrue(changed)

    def test_root_symlink_and_special_plan_members_rejected(self):
        import os
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            directory = root / "plan"
            self.make_plan(directory, 1)
            artifact = plan_artifact_name(directory, "baseline", "1")
            alias = root / "alias"
            alias.symlink_to(directory, target_is_directory=True)
            with self.assertRaises(ValueError):
                verify_plan_bundle(alias, artifact)
            before = {path.name: path.read_bytes() for path in directory.iterdir()}
            with self.assertRaises(ValueError):
                write_shards({"include": []}, alias)
            self.assertEqual({path.name: path.read_bytes() for path in directory.iterdir()}, before)
            for name in ("reuse.json", "shard-0.json"):
                path = directory / name
                original = path.read_bytes()
                path.unlink()
                os.mkfifo(path)
                with self.assertRaises(ValueError):
                    verify_plan_bundle(directory, artifact)
                path.unlink()
                path.write_bytes(original)

    def test_matrix_cli_rejects_duplicate_keys_before_output_mutation(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            jobs, _ = self.make_plan(directory, 1)
            old_shard = (directory / "shard-0.json").read_bytes()
            path = directory / "matrix.json"
            path.write_bytes(b'{"include":[],"include":[{"artifact":"bad"}]}')
            result = subprocess.run([sys.executable, str(SCRIPT), "--output", temp,
                                     "--matrix-file", str(path)], capture_output=True,
                                    text=True, timeout=15)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(result.stdout, "")
            self.assertEqual((directory / "shard-0.json").read_bytes(), old_shard)

    def test_inventory_preflight_rejects_before_any_payload_read(self):
        from unittest.mock import patch
        import core_matrix_shards as shards

        for mutation in ("logical-budget", "shard-budget", "unexpected"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as temp:
                directory = Path(temp)
                self.make_plan(directory, 1)
                if mutation == "logical-budget":
                    limit = (directory / "matrix.json").stat().st_size - 1
                    budget = patch.object(shards, "MAX_PLAN_FILE_BYTES", limit)
                elif mutation == "shard-budget":
                    limit = (directory / "shard-0.json").stat().st_size * 2 - 1
                    budget = patch.object(shards, "MAX_OUTPUT_BYTES", limit)
                else:
                    (directory / "unrelated.json").write_text("{}")
                    budget = patch.object(shards, "MAX_PLAN_TOTAL_BYTES", 384 * 1024 * 1024)
                with budget, patch.object(shards, "read_plan_file") as read:
                    with self.assertRaises(ValueError):
                        plan_artifact_name(directory, "baseline", "1")
                    read.assert_not_called()


    def test_closed_matrix_and_unicode_scalar_contract(self):
        from core_matrix_shards import partition, strict_plan_json
        good = {"include": [{"artifact": "core", "args": "é😀", "nested": {"😀": [True, None]}}]}
        self.assertEqual(partition(good), [good["include"]])
        self.assertEqual(strict_plan_json(json.dumps(good).encode()), good)
        for raw in (br'{"x":"\ud800"}', br'{"\udfff":0}', br'[{"nested":["\udc00"]}]'):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                strict_plan_json(raw)
        for job in ({"artifact": "bad", "nested": ["\ud800"]},
                    {"artifact": "bad", "\udfff": 0},
                    {"artifact": "bad", "nested": {1: "x", "1": "y"}},
                    {"artifact": "bad", "nested": (1, 2)}):
            with self.subTest(job=repr(job)), self.assertRaises(ValueError):
                partition({"include": [job]})
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            write_shards(good, directory)
            before = (directory / "shard-0.json").read_bytes()
            with self.assertRaises(ValueError):
                write_shards({**good, "exclude": [{}]}, directory)
            self.assertEqual((directory / "shard-0.json").read_bytes(), before)

    def test_publication_artifact_and_reuse_identity_before_download(self):
        from core_matrix_shards import validate_publication_plan
        for profile in ("baseline", "optimized", "optimized-a57"):
            prefix = "core" if profile == "baseline" else "candidate-" + profile
            job = {"core": "mgba", "abi": "arm64-v8a", "profile": profile,
                   "artifact": f"{prefix}-mgba-arm64-v8a"}
            record = {"tag": "old-release", "entry": {"core": "snes9x", "abi": "arm64-v8a"}}
            matrix, reuse = {"include": [job]}, [record]
            validate_publication_plan(matrix, reuse, None, profile, 1, 2)
            for artifact in ("foreign", f"{prefix}-snes9x-arm64-v8a", f"{prefix}-mgba-x86", None):
                invalid = {"include": [dict(job, artifact=artifact)]}
                with self.subTest(profile=profile, artifact=artifact), self.assertRaises(ValueError):
                    validate_publication_plan(invalid, reuse, None, profile, 1, 2)
            for tag in (None, "", " ", "-option", "bad\nname", "bad\0name", 123):
                invalid = [dict(record, tag=tag)]
                with self.subTest(tag=tag), self.assertRaises(ValueError):
                    validate_publication_plan(matrix, invalid, None, profile, 1, 2)
            for count, total in ((True, 2), (1, 2.0), (-1, 2), (1, True)):
                with self.subTest(count=count, total=total), self.assertRaises(ValueError):
                    validate_publication_plan(matrix, reuse, None, profile, count, total)
            for repair in ([], {"tag": "other"}, {"tag": "-option"}):
                with self.subTest(repair=repair), self.assertRaises(ValueError):
                    validate_publication_plan({"include": []}, reuse, repair, profile, 0, 1)
            validate_publication_plan({"include": []}, reuse, {"tag": "old-release"}, profile, 0, 1)


    def test_reuse_inventory_not_limited_by_worker_shard_capacity(self):
        from unittest.mock import patch
        from core_matrix_shards import validate_publication_plan
        import core_matrix_shards as shards

        reuse = [{"tag": "old-release", "entry": {"core": f"core_{i}",
                                                    "abi": "arm64-v8a"}}
                 for i in range(5)]
        with patch.object(shards, "MAX_JOBS", 2), patch.object(shards, "MAX_SHARDS", 2):
            validate_publication_plan({"include": []}, reuse, None, "baseline", 0, 5)
