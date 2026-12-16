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
    def test_shader_publisher_and_app_use_one_complete_archive_per_revision(self):
        workflow = (WORKFLOWS / "game-shaders.yml").read_text()
        channel = (ROOT / "app/src/main/java/com/ambient/tv/games/GameShaderPackChannel.kt").read_text()
        tag = "shader-packs-37f9468720bc0a7146afea5be86c94142e78839e"
        self.assertIn("LEGACY_TAG: " + tag, workflow)
        self.assertIn('const val LEGACY_TAG = "' + tag + '"', channel)
        self.assertIn("releases?per_page=10&page=$page", channel)
        self.assertIn("published > current.publishedAt", channel)
        self.assertIn("VERSION_TAG.matches(release.tag)", channel)
        self.assertIn("group: game-shader-publish\n", workflow)
        self.assertIn('archive=dist/shader-pack.zip', workflow)
        self.assertIn('assets=("$archive" "$archive.manifest.json" "$archive.manifest.sig")', workflow)
        self.assertIn('--output "$RUNNER_TEMP/shader-pack-v3.zip"', workflow)
        self.assertNotIn('--output dist/shader-pack-v', workflow)
        self.assertNotIn('--extended', workflow)
        self.assertIn('const val ARCHIVE_NAME = "shader-pack.zip"', channel)
        self.assertIn('const val PACK_FORMAT = 4', channel)
        self.assertNotIn('shader-pack-v', channel)
        self.assertNotIn('hasMetadata', channel)
        self.assertIn('store.remoteRevision(fetch(asset(manifestName).url', channel)
        self.assertIn('for version in 2 3 4;', workflow)
        self.assertLess(workflow.index('gh release upload "$LEGACY_TAG"'),
                        workflow.index('gh release delete-asset "$LEGACY_TAG"'))
        self.assertIn('["shader-pack.zip","shader-pack.zip.manifest.json","shader-pack.zip.manifest.sig"]', workflow)
        self.assertIn('cmp -s "$archive.manifest.json"', workflow)
        self.assertIn('release_date="$(date -u +%F)"', workflow)
        self.assertIn('release_tag="shader-packs-${release_date//-/}-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"', workflow)
        self.assertIn('scripts/release_titles.sh "$release_tag" "$release_date"', workflow)
        self.assertIn("- 'scripts/release_titles.sh'", workflow)
        self.assertIn('test("^shader-pack-v[234][.]zip([.]manifest[.](json|sig))?$")', workflow)
        self.assertLess(workflow.index("Never remove historical assets"),
                        workflow.index('gh release delete-asset "$LEGACY_TAG"'))
        for filename in ("game-shaders.yml", "game-shader-pack-check.yml"):
            content = (WORKFLOWS / filename).read_text()
            with self.subTest(workflow=filename):
                self.assertIn("shader_packs/advanced-catalog.json", content)
                self.assertIn("ref: ${{ steps.shader_upstream.outputs.revision }}", content)
                self.assertRegex(content, r"test\(\"\^\[0-9a-f\]\{40\}\$\"\)")
        shell = textwrap.dedent(workflow.split("      - name: Sign bounded pack and publish", 1)[1]
                                .split("        run: |\n", 1)[1])
        subprocess.run(["bash", "-n"], input=shell, text=True, check=True)
        self.assertIn('--draft --latest=false', workflow)
        self.assertLess(workflow.index('verify_assets "$release_tag"'),
                        workflow.index('gh release edit "$release_tag" --draft=false'))
        self.assertLess(workflow.index("openssl dgst -sha256 -verify"),
                        workflow.index('gh release create "$release_tag"'))

    def test_shader_legacy_migration_only_when_obsolete_assets_exist(self):
        import json
        workflow = (WORKFLOWS / "game-shaders.yml").read_text()
        predicate = next(line.split("'")[1] for line in workflow.splitlines()
                         if "jq -e 'any(.assets[]; .name | test(" in line)
        replacement = next(line.split("'")[1] for line in workflow.splitlines()
                           if "as $names | all(" in line)
        canonical = ["shader-pack.zip", "shader-pack.zip.manifest.json",
                     "shader-pack.zip.manifest.sig"]
        for names, obsolete, complete in (
            (canonical, False, True),
            (canonical + ["shader-pack-v4.zip"], True, True),
            (["shader-pack-v4.zip"], True, False),
            (canonical[:2] + ["shader-pack-v3.zip.manifest.sig"], True, False),
        ):
            with self.subTest(names=names):
                payload = json.dumps({"assets": [{"name": name} for name in names]})
                for expression, expected in ((predicate, obsolete), (replacement, complete)):
                    result = subprocess.run(["jq", "-e", expression], input=payload, text=True,
                                            capture_output=True)
                    self.assertEqual(result.returncode, 0 if expected else 1, result.stderr)

    def workflow_block(self, label):
        content = (WORKFLOWS / "cores-build-shard.yml").read_text()
        return textwrap.dedent(content.split(f"# BEGIN {label}\n", 1)[1]
                               .split(f"            # END {label}", 1)[0])

    def test_ymir_vendored_submodule_filter(self):
        workflow = (WORKFLOWS / "cores-build-shard.yml").read_text()
        block = "# Ymir vendors" + workflow.split("# Ymir vendors", 1)[1].split("\n          if [ -n \"$paths\" ]; then", 1)[0]
        stale = "vendor/dr_libs/dr_libs"
        repo = "https://github.com/warmenhoven/Emir"
        for paths, tracked, missing, source, expected, success in (
            (stale, False, False, repo, "", True),
            (stale + "\nother/submodule", False, False, repo, "other/submodule", True),
            ("other/submodule\n" + stale + "\nthird/submodule", False, False, repo, "other/submodule\nthird/submodule", True),
            (stale, True, True, repo, stale, True),
            (stale, False, True, repo, "", False),
            (stale, False, True, "https://github.com/example/core", stale, True),
            ("", False, False, repo, "", True),
        ):
            with self.subTest(paths=paths, tracked=tracked, missing=missing, source=source), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                src = root / "src"
                subprocess.run(["git", "init", "-q", str(src)], check=True)
                for header in ("dr_flac.h", "dr_mp3.h", "dr_wav.h"):
                    if missing and header == "dr_wav.h":
                        continue
                    target = src / "vendor/dr_libs/include/dr_libs" / header
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_text("fixture")
                    subprocess.run(["git", "-C", str(src), "add", str(target)], check=True)
                if tracked:
                    subprocess.run(["git", "-C", str(src), "update-index", "--add", "--cacheinfo", "160000," + "1" * 40 + "," + stale], check=True)
                result = subprocess.run(["bash", "-euo", "pipefail", "-c", block + '\nprintf "%s" "$paths"'],
                                        cwd=root, env=dict(os.environ, CORE_REPO=source, paths=paths),
                                        capture_output=True, text=True)
                if success:
                    self.assertEqual((result.returncode, result.stdout), (0, expected), result.stderr)
                else:
                    self.assertNotEqual(result.returncode, 0)
                    self.assertEqual(result.stdout, "")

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

    def test_release_display_titles(self):
        helper = ROOT / "scripts/release_titles.sh"
        cases = [
            ("cores-20261128-46128696977-1", "", "Ambient TV Retro Cores – 2026-11-28"),
            ("cores-20261128-46128696977", "", "Ambient TV Retro Cores – 2026-11-28"),
            ("core-experiments-optimized--20261128-46128696977-1", "",
             "Ambient TV Retro Cores – optimized – 2026-11-28"),
            ("core-experiments-optimized-a57--20261128-46128696977-1", "",
             "Ambient TV Retro Cores – optimized-a57 – 2026-11-28"),
            ("core-experiments-citra-arm64-jit--20261128-1-2", "",
             "Ambient TV Retro Cores – citra-arm64-jit – 2026-11-28"),
            ("shader-packs-37f9468720bc0a7146afea5be86c94142e78839e",
             "2026-11-25T21:52:07Z", "Optional game shaders – 2026-11-25"),
            ("shader-packs-v2", "2026-11-29", "Optional game shaders – 2026-11-29"),
            ("modules-20261216-49850899150", "", "Ambient TV Engines – 2026-12-16"),
        ]
        for tag, stamp, title in cases:
            with self.subTest(tag=tag):
                result = subprocess.run(["bash", str(helper), tag, stamp],
                                        text=True, capture_output=True, check=True)
                self.assertEqual(result.stdout.strip(), title)
        for tag in ("v1.0.0-beta", "cores-other", "shader-packs-../bad", "modules-mpv-v123", "modules-local-x"):
            result = subprocess.run(["bash", str(helper), tag, "2026-11-29"], capture_output=True)
            self.assertEqual(result.returncode, 1)
        result = subprocess.run(["bash", str(helper), "shader-packs-v2", "invalid"], capture_output=True)
        self.assertEqual(result.returncode, 2)
        for workflow in ("cores.yml", "game-shaders.yml"):
            self.assertIn("bash scripts/release_titles.sh", (WORKFLOWS / workflow).read_text())
        self.assertIn("bash scripts/release_titles.sh", (ROOT / "build.sh").read_text())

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

    def test_native_arm64_gate_requires_every_shard_and_auxiliary_job(self):
        workflow = (WORKFLOWS / "core-jit-candidates.yml").read_text()
        shards = workflow.split("\n  differential-arm64-shards:\n", 1)[1].split(
            "\n  differential-arm64-aux:\n", 1)[0]
        auxiliary = workflow.split("\n  differential-arm64-aux:\n", 1)[1].split(
            "\n  differential-arm64:\n", 1)[0]
        gate = workflow.split("\n  differential-arm64:\n", 1)[1].split(
            "\n  candidates:\n", 1)[0]
        self.assertIn("fail-fast: false", shards)
        self.assertIn("shard: [0, 1, 2, 3]", shards)
        self.assertIn('AMBIENT_ARM64_SHARD_COUNT: "4"', shards)
        self.assertIn("AMBIENT_ARM64_SHARD_INDEX: $" + "{{ matrix.shard }}", shards)
        for job in (shards, auxiliary):
            self.assertIn("runs-on: ubuntu-24.04-arm", job)
            self.assertIn('AMBIENT_REQUIRE_NATIVE_NEON: "1"', job)
        self.assertIn("NativeArm64Hotpaths.test_existing_core_arm64_differentials", shards)
        self.assertIn("NativeArm64Hotpaths.test_auxiliary_core_arm64_differentials", auxiliary)
        self.assertIn("/tmp/sh2-arm64-test", auxiliary)
        self.assertIn("needs: [core-policy, differential-arm64-shards, differential-arm64-aux]", gate)
        self.assertIn("always()", gate)
        self.assertIn("needs.core-policy.result", gate)
        self.assertIn("needs.differential-arm64-shards.result", gate)
        self.assertIn("needs.differential-arm64-aux.result", gate)
        script = textwrap.dedent(gate.split("        run: |\n", 1)[1])
        states = ("success", "failure", "cancelled", "skipped", "")
        for policy_status in states:
            for shard_status in states:
                for aux_status in states:
                    with self.subTest(policy=policy_status, shards=shard_status, aux=aux_status):
                        result = subprocess.run(
                            ["bash", "-c", script],
                            env=dict(os.environ, POLICY=policy_status, SHARDS=shard_status, AUX=aux_status),
                            capture_output=True, timeout=5)
                        self.assertEqual(result.returncode == 0,
                                         policy_status == shard_status == aux_status == "success")

    def test_citra_test_artifact_is_executed_only_on_trusted_device(self):
        single = (WORKFLOWS / "cores.yml").read_text()
        device = (WORKFLOWS / "core-device-validation.yml").read_text()
        worker = (WORKFLOWS / "cores-build-shard.yml").read_text()
        self.assertIn("name: citra-arm64-jit-native-tests", worker)
        self.assertIn("path: build/bin/tests", worker)
        self.assertIn("if: github.ref == 'refs/heads/main'", device)
        self.assertIn(".head_sha==$sha", device)
        self.assertIn('check_run "$JIT_RUN" core-jit-candidates.yml', device)
        self.assertIn('gh run download "$JIT_RUN" -n citra-arm64-jit-native-tests', device)
        self.assertIn("./tests --reporter compact", device)

    def test_build_shards_are_artifact_only_and_publication_waits_for_all(self):
        single = (WORKFLOWS / "cores.yml").read_text()
        worker = (WORKFLOWS / "cores-build-shard.yml").read_text()
        self.assertIn("scripts/core_matrix_shards.py --matrix-file release-plan/matrix.json", single)
        self.assertLess(single.index("core_release_incremental.py plan"), single.index("core_matrix_shards.py --matrix-file"))
        self.assertIn("uses: ./.github/workflows/cores-build-shard.yml", single)
        self.assertIn("matrix: ${{ fromJson(needs.plan.outputs.shards) }}", single)
        self.assertIn("needs: [plan, build]", single)
        self.assertIn("needs.build.result == 'success'", single)
        self.assertIn("name: ${{ inputs.plan_artifact }}", worker)
        self.assertIn("matrix: ${{ fromJson(needs.shard-plan.outputs.matrix) }}", worker)
        self.assertNotIn("contents: write", worker)
        self.assertNotIn("CORES_SIGNING_KEY", worker)
        self.assertNotIn("gh release", worker)
        for name in ("cores.yml", "cores-all.yml", "core-jit-candidates.yml", "core-catalog-validation.yml"):
            self.assertIn("- .github/workflows/cores-build-shard.yml", (WORKFLOWS / name).read_text())

    def test_index_recovery_runs_before_release_creation_and_without_builds(self):
        workflow = (WORKFLOWS / "cores.yml").read_text()
        self.assertIn("repair-index.json", workflow)
        self.assertIn("repair_index=$(jq -c '.repair_index // null'", workflow)
        publish = workflow.split("\n  publish:\n", 1)[1]
        repair = publish.split("if jq -e 'type == \"object\"' release-plan/repair-index.json", 1)[1].split("\n          fi", 1)[0]
        self.assertIn('test "$(jq', repair)
        self.assertIn('prepare-index-repair', repair)
        self.assertIn("assert_current_recipe", repair)
        self.assertIn("core_channel_index.py publish", repair)
        self.assertIn("exit 0", repair)
        self.assertNotIn("gh release create", repair)
        self.assertLess(publish.index("prepare-index-repair"), publish.index("gh release create"))

    def test_visible_release_rechecks_recipe_before_index_promotion(self):
        workflow = (WORKFLOWS / "cores.yml").read_text()
        promotion = workflow.split("          # A successful CLI mutation alone", 1)[1]
        loop = "for attempt in " + promotion.split("          for attempt in ", 1)[1].split("\n          done", 1)[0].strip() + "\ndone"
        # Run the actual workflow fragment, substituting only external services.
        stubs = """
            set -euo pipefail
            tag=fixture
            PROFILE=baseline
            EXPERIMENT=false
            GITHUB_REPOSITORY=fixture/repo
            verify_uploaded_snapshot() { [[ "$1" == false ]] && [[ "$VISIBLE" == 0 ]] && [[ "$ASSETS" == 0 ]]; }
            sleep() { :; }
            assert_current_recipe() { echo checked; return "$CURRENT"; }
            python3() { echo promoted; }
        """
        for visible, assets, current, expected in (
            (0, 0, 0, (0, "checked\npromoted\n")),
            (0, 0, 7, (7, "checked\n")),
            (1, 0, 0, (9, "")),
            (0, 1, 0, (9, "")),
        ):
            with self.subTest(visible=visible, assets=assets, current=current), tempfile.TemporaryDirectory() as temp:
                result = subprocess.run(
                    ["bash", "-c", textwrap.dedent(stubs) + "\n" + loop + "\nexit 9"],
                    env=dict(os.environ, RUNNER_TEMP=temp, VISIBLE=str(visible),
                             ASSETS=str(assets), CURRENT=str(current)),
                    capture_output=True, text=True,
                )
                self.assertEqual((result.returncode, result.stdout), expected, result.stderr)

    def test_release_device_and_pgo_isolation_contract(self):
        single = (WORKFLOWS / "cores.yml").read_text()
        device = (WORKFLOWS / "core-device-validation.yml").read_text()
        pgo = (WORKFLOWS / "core-pgo-train.yml").read_text()
        native = (WORKFLOWS / "libretro-native-profiles.yml").read_text()
        self.assertNotIn("jit_release_proof", single)
        self.assertNotIn('gh run download "$jit_run" -n "$artifact"', single)
        self.assertIn("device_validation:$device[0]", single)
        self.assertIn("JIT candidates remain artifact-only", single)
        self.assertIn("Internal core profiles cannot be published", single)
        publish_job = single.split("\n  publish:\n", 1)[1]
        self.assertNotIn("citra-arm64-jit", publish_job)
        self.assertNotIn("yabause-arm64-jit", publish_job)
        self.assertIn("baseline|optimized|optimized-a57)", publish_job)
        self.assertIn("core_verified_candidates.py", single)
        self.assertIn("core_channel_index.py publish", single)
        self.assertIn("Optimized publication requires a complete channel snapshot", single)
        self.assertIn("catalog_run_id:$catalog", device)
        self.assertIn("source_sha:$sha,jit_run_id:$jit,device_run_id:$run", device)
        self.assertIn("group: trusted-core-device-validation", pgo)
        self.assertIn("group: trusted-core-device-validation", device)
        self.assertIn('rm -rf -- "$CORE_PGO_WORK"', pgo)
        self.assertIn("test_game_rewind.py --native-dir third_party/libretrodroid/src/main/cpp", native)
        self.assertIn('--pr-diagnostics-only', single)
        policy = (ROOT / 'scripts/core_build_policy.py').read_text()
        self.assertIn('if pr_diagnostics_only:', policy)
        self.assertIn('job["profile"] not in {"baseline", "optimized", "optimized-a57"}', policy)
