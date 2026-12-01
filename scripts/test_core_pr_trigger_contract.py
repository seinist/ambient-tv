"""Keep specialized core PR checks triggered by their policy and trust inputs."""
from pathlib import Path
import fnmatch
import unittest

ROOT = Path(__file__).resolve().parents[1]


def pull_request_paths(workflow):
    text = workflow.read_text()
    # Read only this event's filters, not unrelated push or job paths.
    lines = text.split("\n  pull_request:\n", 1)[1].splitlines()
    result = []
    in_paths = False
    for line in lines:
        if line.strip() and not line.startswith("    "):
            break
        if line == "    paths:":
            in_paths = True
        elif in_paths and line.startswith("      - "):
            result.append(line.removeprefix("      - "))
        elif in_paths and line.strip():
            break
    return result


class CorePRTriggerContract(unittest.TestCase):
    def test_policy_and_release_inputs_trigger_specialized_pr_workflows(self):
        required = (
            "cores/cores.json",
            "cores/signing-public.pem",
            "scripts/release_titles.sh",
            "scripts/prepare_core_app_audit.py",
            "scripts/validate_core_device_matrix.py",
            "scripts/run_core_benchmark.py",
            "scripts/benchmark_core_matrix.py",
            "scripts/check_elf_pages.py",
            "scripts/check_core_policy.sh",
            "scripts/core_build_policy.py",
            "scripts/test_core_pr_trigger_contract.py",
            "scripts/update_cores.py",
            "scripts/tests/test_core_updates.py",
            ".github/workflows/core-policy-validation.yml",
            ".github/workflows/cores-build-shard.yml",
        )
        for name in ("cores.yml", "core-catalog-validation.yml", "core-jit-candidates.yml"):
            patterns = pull_request_paths(ROOT / ".github/workflows" / name)
            self.assertTrue(patterns, name)
            self.assertEqual(len(patterns), len(set(patterns)), name)
            for path in required:
                with self.subTest(workflow=name, path=path):
                    self.assertTrue(any(fnmatch.fnmatchcase(path, p) for p in patterns))
