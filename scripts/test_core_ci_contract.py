"""Guard the CI gate and test-only workflow triggers."""
from pathlib import Path
import os
import subprocess
import tempfile
import textwrap
import unittest

ROOT = Path(__file__).resolve().parents[1]
WORKFLOWS = ROOT / ".github/workflows"


class CoreCIContract(unittest.TestCase):
    def workflow_block(self, label):
        content = (WORKFLOWS / "cores.yml").read_text()
        return textwrap.dedent(content.split(f"# BEGIN {label}\n", 1)[1]
                               .split(f"            # END {label}", 1)[0])

    def test_sameboy_keeps_generated_linked_sources(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            mk = root / "src/libretro/jni/Android.mk"
            mk.parent.mkdir(parents=True)
            mk.write_text("GENERATED_SOURCES := boot.c\n"
                          "all: final.o\n"
                          "final.o: boot.c\n\tcp $< $@\n"
                          "boot.c: boot.bin\n\tcp $< $@\n"
                          ".INTERMEDIATE: $(GENERATED_SOURCES)\n")
            (mk.parent / "boot.bin").write_text("exact generated source")
            subprocess.run(["bash", "-euc", self.workflow_block("SAMEBOY GENERATED SOURCES")],
                           cwd=root, env=dict(os.environ, CORE="sameboy", JNI="libretro"), check=True)
            subprocess.run(["make", "-f", "Android.mk"], cwd=mk.parent, check=True)
            self.assertEqual((mk.parent / "boot.c").read_text(), "exact generated source")

    def test_cemu_configure_retries_only_rate_limits(self):
        for mode, count, status in (("recover", 2, 0), ("rate-limit", 3, 17), ("other", 1, 17)):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / "reports").mkdir()
                fake = root / "cmake"
                fake.write_text("""#!/usr/bin/env bash
echo "$*" >> calls
n=$(wc -l < calls)
if [[ "$MODE" == recover && "$n" == 2 ]]; then exit 0; fi
if [[ "$MODE" == other ]]; then echo "compiler error"; else
  echo "error: curl operation failed with response code 429."
fi
exit 17
""")
                fake.chmod(0o755)
                script = "sleep() { :; }\n" + self.workflow_block("CEMU RATE LIMIT RETRY") + '\n"${configure[@]}" -G test'
                result = subprocess.run(["bash", "-euo", "pipefail", "-c", script], cwd=root,
                                        env=dict(os.environ, CORE="cemu", MODE=mode,
                                                 PATH=str(root) + os.pathsep + os.environ["PATH"]))
                self.assertEqual(result.returncode, status)
                self.assertEqual((root / "calls").read_text().splitlines(),
                                 ["-G test"] + ["--fresh -G test"] * (count - 1))

    def test_artifact_matrices_depend_on_shared_gate(self):
        for workflow in ("core-catalog-validation.yml", "core-jit-candidates.yml"):
            content = (WORKFLOWS / workflow).read_text()
            with self.subTest(workflow=workflow):
                self.assertIn("uses: ./.github/workflows/core-policy-validation.yml", content)
                self.assertIn("needs: core-policy", content)
                self.assertIn("shared_policy_validated: true", content)
                self.assertIn("publish: false", content)
                self.assertIn("publish_experimental: false", content)
                self.assertIn("- scripts/test_core_*.py", content)
                self.assertIn("- scripts/check_core_policy.sh", content)
        single = (WORKFLOWS / "cores.yml").read_text()
        self.assertIn("!inputs.shared_policy_validated || inputs.publish || inputs.publish_experimental", single)
        self.assertIn("run: bash scripts/check_core_policy.sh", single)
        pr = (WORKFLOWS / "pr-checks.yml").read_text()
        self.assertIn("run: bash scripts/check_core_policy.sh", pr)
        unit_job = pr.split("\n  unit-tests:\n", 1)[1].split("\n    steps:", 1)[0]
        self.assertNotIn("needs:", unit_job)

    def test_citra_test_artifact_is_executed_only_on_trusted_device(self):
        single = (WORKFLOWS / "cores.yml").read_text()
        device = (WORKFLOWS / "core-device-validation.yml").read_text()
        self.assertIn("name: citra-arm64-jit-native-tests", single)
        self.assertIn("path: build/bin/tests", single)
        self.assertIn("if: github.ref == 'refs/heads/main'", device)
        self.assertIn(".head_sha==$sha", device)
        self.assertIn('check_run "$JIT_RUN" core-jit-candidates.yml', device)
        self.assertIn('gh run download "$JIT_RUN" -n citra-arm64-jit-native-tests', device)
        self.assertIn("./tests --reporter compact", device)

    def test_release_device_and_pgo_isolation_contract(self):
        single = (WORKFLOWS / "cores.yml").read_text()
        device = (WORKFLOWS / "core-device-validation.yml").read_text()
        pgo = (WORKFLOWS / "core-pgo-train.yml").read_text()
        native = (WORKFLOWS / "libretro-native-profiles.yml").read_text()
        self.assertIn("jit_release_proof", single)
        self.assertIn('gh run download "$jit_run" -n "$artifact"', single)
        self.assertIn("device_validation:$device[0]", single)
        self.assertIn('expected_report=$(jq -r', single)
        self.assertIn("JIT releases reuse the exact device-tested candidate", single)
        self.assertIn("core_verified_candidates.py", single)
        self.assertIn("core_channel_index.py publish", single)
        self.assertIn("Optimized publication requires a complete channel snapshot", single)
        self.assertIn("catalog_run_id:$catalog", device)
        self.assertIn("source_sha:$sha,jit_run_id:$jit,device_run_id:$run", device)
        self.assertIn("group: trusted-core-device-validation", pgo)
        self.assertIn("group: trusted-core-device-validation", device)
        self.assertIn('rm -rf -- "$CORE_PGO_WORK"', pgo)
        self.assertIn("test_game_rewind.py --native-dir third_party/libretrodroid/src/main/cpp", native)
        self.assertIn('.profile != "baseline" and .profile != "optimized" and .profile != "optimized-a57"', single)
