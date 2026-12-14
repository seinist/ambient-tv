"""Large-catalog planning and exact-once incremental execution coverage."""
import copy
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from core_build_policy import plan
from core_matrix_shards import MAX_JOBS, MAX_OUTPUT_BYTES, MAX_SHARDS, encode, partition, write_shards
from core_release_incremental import key, select


class CoreMatrixShardsTest(unittest.TestCase):
    def setUp(self):
        catalog = json.loads((Path(__file__).resolve().parents[1] / "cores/cores.json").read_text())
        template = next(c for c in catalog["cores"] if c["core"] == "mgba")
        for index in range(80):
            core = dict(copy.deepcopy(template), core=f"synthetic_{index}", extended=True)
            core.pop("abis", None)
            core.pop("abi_args", None)
            catalog["cores"].append(core)
        self.catalog = catalog

    def test_large_public_profiles_and_paired_diagnostics(self):
        for profile in ("baseline", "optimized", "optimized-a57"):
            with self.subTest(profile=profile):
                desired = plan(self.catalog, "push", "refs/heads/main", False, profile=profile)
                expected = sum(len(set(c.get("abis", self.catalog["abis"])) &
                                   ({"arm64-v8a"} if profile == "optimized-a57" else set(self.catalog["abis"])))
                               for c in self.catalog["cores"])
                self.assertEqual(len(desired["include"]), expected)
                if profile != "optimized-a57":
                    self.assertGreater(expected, 256)
                shards = partition(desired)
                self.assertEqual([j for shard in shards for j in shard], desired["include"])
                self.assertTrue(all(0 < len(shard) <= MAX_JOBS for shard in shards))
                self.assertTrue(all(len(encode(shard).encode("utf-16-le")) <= MAX_OUTPUT_BYTES for shard in shards))
        paired = plan(self.catalog, "workflow_dispatch", "refs/heads/main", False,
                      comparison="baseline-thinlto")
        self.assertEqual([j for shard in partition(paired) for j in shard], paired["include"])

    def test_incremental_selection_precedes_sharding(self):
        desired = plan(self.catalog, "push", "refs/heads/main", False)
        with patch("core_release_incremental.fingerprint", side_effect=lambda job, *a, **k: job["commit"]):
            records = {key(j): {"tag": "old", "entry": {"fingerprint": j["commit"]}}
                       for j in desired["include"]}
            unchanged = select(desired, records, set(records), "baseline", "test")
            self.assertFalse(unchanged["publish"])
            self.assertEqual(partition(unchanged["matrix"]), [])
            changed = {"include": [dict(j, commit="0"*40) if i == 0 else j
                                   for i, j in enumerate(desired["include"])]}
            delta = select(changed, records, set(records), "baseline", "test")
            self.assertEqual(len(delta["matrix"]["include"]), 1)
            self.assertEqual(len(delta["reuse"]), len(records) - 1)
            self.assertEqual(len(partition(delta["matrix"])), 1)
            full = select(desired, records, set(records), "baseline", "test", force=True)
            self.assertEqual(len(full["reuse"]), 0)
            self.assertEqual(len(partition(full["matrix"])), (len(records)+MAX_JOBS-1)//MAX_JOBS)
            self.assertEqual([j["artifact"] for shard in partition(full["matrix"]) for j in shard],
                             [j["artifact"] for j in desired["include"]])

    def test_shard_files_and_bounds(self):
        with tempfile.TemporaryDirectory() as temp:
            matrix = {"include": [{"artifact": f"core-{i}", "args": "x"*6000} for i in range(130)]}
            output = Path(temp)
            descriptor = write_shards(matrix, output)
            files = [json.loads((output / f"shard-{item['shard']}.json").read_text())["include"]
                     for item in descriptor["include"]]
            self.assertEqual([j for shard in files for j in shard], matrix["include"])
            self.assertTrue(all(len(encode(s).encode("utf-16-le")) <= MAX_OUTPUT_BYTES for s in files))
            self.assertEqual(write_shards({"include": []}, output), {"include": []})
            with self.assertRaisesRegex(ValueError, "Duplicate"):
                partition({"include": [matrix["include"][0]] * 2})
            with self.assertRaisesRegex(ValueError, "Single core"):
                partition({"include": [{"artifact": "large", "args": "x"*MAX_OUTPUT_BYTES}]})


class CoreMatrixSizeAccountingTest(unittest.TestCase):
    def test_exact_unicode_and_separator_boundaries(self):
        jobs = [{"artifact": str(i), "args": "é😀\\\n\"", "nested": [None, True, 42]}
                for i in range(3)]
        exact = len(encode(jobs[:2]).encode("utf-16-le"))
        for delta, first_count in ((-1, 1), (0, 2), (1, 2)):
            with self.subTest(delta=delta), patch("core_matrix_shards.MAX_OUTPUT_BYTES", exact + delta):
                shards = partition({"include": jobs})
                self.assertEqual(len(shards[0]), first_count)
                self.assertEqual([j for shard in shards for j in shard], jobs)
                self.assertTrue(all(len(encode(s).encode("utf-16-le")) <= exact + delta for s in shards))
        single = len(encode(jobs[:1]).encode("utf-16-le"))
        with patch("core_matrix_shards.MAX_OUTPUT_BYTES", single - 1):
            with self.assertRaisesRegex(ValueError, "Single core"):
                partition({"include": jobs[:1]})

    def test_each_recipe_serialized_once_during_partition(self):
        jobs = [{"artifact": str(i), "args": "x"} for i in range(MAX_JOBS * 2 + 1)]
        with patch("core_matrix_shards.json.dumps", wraps=json.dumps) as dumps:
            shards = partition({"include": jobs})
        self.assertEqual(dumps.call_count, len(jobs) + 1)
        self.assertEqual([len(s) for s in shards], [MAX_JOBS, MAX_JOBS, 1])
        self.assertEqual([j for shard in shards for j in shard], jobs)


class CoreMatrixOutputTest(unittest.TestCase):
    def test_reused_output_contains_only_current_shards(self):
        jobs = [{"artifact": f"core-{i}"} for i in range(MAX_JOBS * 2 + 1)]
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp)
            keep = {"matrix.json": "plan", "reuse.json": "reuse", "repair-index.json": "repair", "shard-notes.json": "notes"}
            for name, value in keep.items():
                (output / name).write_text(value)
            for subset in (jobs, jobs[:MAX_JOBS + 1], jobs[:1], []):
                descriptor = write_shards({"include": subset}, output)
                names = [f"shard-{item['shard']}.json" for item in descriptor["include"]]
                self.assertEqual(set(p.name for p in output.iterdir()), set(names) | set(keep))
                self.assertEqual([j for name in names for j in json.loads((output / name).read_text())["include"]], subset)
                self.assertEqual({name: (output / name).read_text() for name in keep}, keep)

    def test_shard_limit_and_invalid_plan_leave_output_unchanged(self):
        jobs = [{"artifact": f"core-{i}"} for i in range(MAX_JOBS * MAX_SHARDS + 1)]
        shards = partition({"include": jobs[:-1]})
        self.assertEqual(len(shards), MAX_SHARDS)
        self.assertEqual([j for shard in shards for j in shard], jobs[:-1])
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "plan"
            with self.assertRaisesRegex(ValueError, "Too many"):
                write_shards({"include": jobs}, output)
            self.assertFalse(output.exists())
            write_shards({"include": jobs[:1]}, output)
            before = {p.name: p.read_bytes() for p in output.iterdir()}
            for invalid, message in ((jobs, "Too many"), (jobs[:1] * 2, "Duplicate")):
                with self.assertRaisesRegex(ValueError, message):
                    write_shards({"include": invalid}, output)
                self.assertEqual({p.name: p.read_bytes() for p in output.iterdir()}, before)

    def test_links_and_nonregular_shard_entries(self):
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp)
            keep = output / "matrix.json"
            keep.write_text("original")
            shard = output / "shard-0.json"
            matrix = {"include": [{"artifact": "core"}]}
            os.link(keep, shard)
            write_shards(matrix, output)
            self.assertEqual(keep.read_text(), "original")
            self.assertEqual(json.loads(shard.read_text()), matrix)
            self.assertNotEqual(keep.stat().st_ino, shard.stat().st_ino)
            for name in ("shard-0.json", "shard-9.json"):
                target = output / name
                target.unlink(missing_ok=True)
                for kind in ("symlink", "dangling", "directory", "fifo"):
                    if kind == "symlink":
                        target.symlink_to(keep)
                    elif kind == "dangling":
                        target.symlink_to(output / "missing")
                    elif kind == "directory":
                        target.mkdir()
                    else:
                        os.mkfifo(target)
                    with self.subTest(name=name, kind=kind), self.assertRaisesRegex(ValueError, "Non-regular"):
                        write_shards(matrix, output)
                    self.assertEqual(keep.read_text(), "original")
                    if kind == "directory":
                        target.rmdir()
                    else:
                        target.unlink()
            self.assertEqual(list(output.glob(".core-shards-*")), [])

    def test_staged_write_failure_preserves_previous_plan(self):
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp)
            jobs = [{"artifact": f"core-{i}"} for i in range(MAX_JOBS * 2 + 1)]
            for size in (1, MAX_JOBS+1, len(jobs), 0):
                write_shards({"include": jobs[:size]}, output)
                old = {p.name: p.read_bytes() for p in output.iterdir()}
                for fail_at in range(3):
                    original = Path.write_text
                    def fail(path, *args, **kwargs):
                        if path.name == f"shard-{fail_at}.json":
                            original(path, "partial", encoding="utf-8")
                            raise OSError("injected")
                        return original(path, *args, **kwargs)
                    with patch.object(Path, "write_text", fail):
                        with self.assertRaisesRegex(OSError, "injected"):
                            write_shards({"include": jobs}, output)
                    self.assertEqual({p.name: p.read_bytes() for p in output.iterdir()}, old)
                write_shards({"include": jobs}, output)
                self.assertEqual([j for i in range(3) for j in json.loads(
                    (output/f"shard-{i}.json").read_text())["include"]], jobs)
                self.assertEqual(list(output.glob(".core-shards-*")), [])

    def test_invalid_json_plan_preserves_previous_output(self):
        invalid = [
            None, [], {}, {"include": None}, {"include": {}}, {"include": "job"},
            {"include": [None]}, {"include": ["job"]}, {"include": [{}]},
            *({"include": [{"artifact": value}]} for value in (None, 42, False, [], {}, "", "  ")),
            *({"include": [{"artifact": "bad", "nested": [0, {"value": value}]}]}
              for value in (float("nan"), float("inf"), -float("inf"))),
        ]
        jobs = [{"artifact": f"core-{i}", "args": {"value": 1.25, "enabled": True}}
                for i in range(MAX_JOBS + 1)]
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "plan"
            for matrix in invalid:
                with self.subTest(matrix=matrix), self.assertRaises(ValueError):
                    write_shards(matrix, output)
                self.assertFalse(output.exists())
            descriptor = write_shards({"include": jobs}, output)
            before = {p.name: p.read_bytes() for p in output.iterdir()}
            for matrix in invalid:
                with self.subTest(matrix=matrix), self.assertRaises(ValueError):
                    write_shards(matrix, output)
                self.assertEqual({p.name: p.read_bytes() for p in output.iterdir()}, before)
            self.assertEqual([j for item in descriptor["include"] for j in json.loads(
                (output / f"shard-{item['shard']}.json").read_text())["include"]], jobs)
        for value in (float("nan"), float("inf"), -float("inf")):
            with self.assertRaises(ValueError):
                encode([{"artifact": "bad", "value": value}])
