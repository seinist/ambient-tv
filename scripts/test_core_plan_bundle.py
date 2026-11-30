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
                    job = {"artifact": "build-mgba", "core": "mgba",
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
