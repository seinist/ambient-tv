#!/usr/bin/env python3
"""Exercise the complete resident benchmark runner with controlled tool output."""
import hashlib
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
RUNNER = ROOT / 'scripts/benchmark_svp_resident_android.sh'
CARGO = r'''#!/usr/bin/env python3
import json, os, pathlib
binary = pathlib.Path(os.environ['CARGO_TARGET_DIR']) / 'test'
binary.parent.mkdir(parents=True, exist_ok=True)
binary.write_text('fixture executable')
print(json.dumps({'reason':'compiler-artifact','profile':{'test':True},'executable':str(binary),'target':{'name':'ambientsvp'}}))
'''
ADB = r'''#!/usr/bin/env bash
set -euo pipefail
[[ "$1" == -s && "$2" == physical-fixture ]]
shift 2
case "$1" in
    get-state) echo device; exit 0;;
    push) exit 0;;
    shell) ;;
    *) exit 2;;
esac
case "$2" in
    getprop)
        case "$3" in
            ro.kernel.qemu) echo 0;;
            ro.product.cpu.abilist) echo arm64-v8a,armeabi-v7a;;
            *) echo fixture;;
        esac
        exit 0;;
    mkdir|chmod|rm) exit 0;;
esac
cmd="$2"
[[ "$cmd" == *AMBIENT_SVP_REQUIRE_HARDWARE=1* ]]
[[ "$cmd" == *'--ignored --exact resident_vulkan::gpu_tests::held_cache_and_submission_benchmark --nocapture' ]]
read -r _ width height run_count algorithm _ <<< "$cmd"
w="${width#*=}"; h="${height#*=}"; runs="${run_count#*=}"; algo="${algorithm#*=}"
fault="${BENCH_FAULT:-}"
# Only the final workload is malformed. Earlier valid measurements cannot
# compensate for absent or incorrect evidence from the final workload.
[[ "$algo" == 23 ]] || fault=''
name='Fixture GPU'; vendor=1; device=2; driver=3
case "$fault" in
    exit) exit 7;;
    empty) exit 0;;
    width) w=$((w+2));;
    runs) runs=$((runs-1));;
    algorithm) algo=11;;
    gpu_name) name='Other GPU';;
    vendor) vendor=4;;
    device) device=5;;
    driver) driver=6;;
esac
printf 'SVP_DEVICE name=%s vendor=%s device=%s driver=%s width=%s height=%s runs=%s\n' "$name" "$vendor" "$device" "$driver" "$w" "$h" "$runs"
modes=(sync_uncached async_uncached async_cached)
case "$fault" in
    missing_mode) unset 'modes[2]';;
    duplicate_mode) modes[2]=sync_uncached;;
esac
for mode in "${modes[@]}"; do
    printf 'SVP_BENCH mode=%s algorithm=%s host_submit_mean_us=12 complete_mean_us=34\n' "$mode" "$algo"
done
[[ "$fault" == missing_parity ]] || echo 'SVP_PARITY exact'
if [[ "$fault" == duplicate_parity ]]; then echo 'SVP_PARITY exact'; fi
passed=1
if [[ "$fault" == zero_tests ]]; then passed=0; fi
printf 'test result: ok. %s passed; 0 failed; 0 ignored; 0 measured; 200 filtered out; finished in 0.12s\n' "$passed"
'''


class ResidentBenchmarkRunnerTest(unittest.TestCase):
    def test_per_workload_evidence(self):
        with tempfile.TemporaryDirectory() as directory:
            tmp = pathlib.Path(directory)
            scripts = tmp / 'scripts'
            scripts.mkdir()
            (tmp / 'native/ambientsvp').mkdir(parents=True)
            runner = scripts / RUNNER.name
            shutil.copyfile(RUNNER, runner)
            (scripts / 'svp_dependency.py').write_text("print('fixture-fingerprint')\n")
            tools = tmp / 'bin'
            tools.mkdir()
            for name, source in [('adb', ADB), ('cargo', CARGO)]:
                path = tools / name
                path.write_text(source)
                path.chmod(0o755)
            # Deterministic clock ensures repeated successful attempts in
            # the same second cannot overwrite one another's reports.
            (tools / 'date').write_text('#!/bin/sh\necho 20261201T080000Z\n')
            (tools / 'date').chmod(0o755)
            dest = tmp / 'reports'
            env = dict(os.environ, PATH=str(tools)+os.pathsep+os.environ['PATH'])
            env.pop('CARGO_ENCODED_RUSTFLAGS', None)
            for encoded in ('', '-Copt-level=3'):
                result = subprocess.run(['bash', str(runner), 'arm64-v8a', str(dest), 'physical-fixture'],
                                        env=dict(env, CARGO_ENCODED_RUSTFLAGS=encoded), capture_output=True, text=True, timeout=20)
                self.assertEqual(result.returncode, 2, result.stdout+result.stderr)
                self.assertIn('Unset CARGO_ENCODED_RUSTFLAGS', result.stderr)
                self.assertFalse(dest.exists())
            def run(fault, ok):
                before = set(dest.glob('*.log'))
                result = subprocess.run(['bash', str(runner), 'arm64-v8a', str(dest), 'physical-fixture'],
                                        env=dict(env, BENCH_FAULT=fault), capture_output=True, text=True, timeout=20)
                self.assertEqual(result.returncode == 0, ok, result.stdout+result.stderr)
                report, = set(dest.glob('*.log')) - before
                content = report.read_text()
                self.assertEqual(content.count('SVP_BENCHMARK_COMPLETE workloads=5'), int(ok))
                self.assertEqual(content.count('workload='), 5)
                digest = hashlib.sha256(b'fixture executable').hexdigest()
                self.assertEqual(content.count('binary_sha256=' + digest + '\n'), 1)
                if ok:
                    self.assertEqual(content.count('SVP_BENCH mode='), 15)
                    self.assertEqual(content.count('SVP_PARITY exact'), 5)
                else:
                    self.assertIn('FAILED workload: 1280 720 12 23', content)
                return report
            first = run('', True)
            saved = first.read_bytes()
            run('', True)
            for fault in ('exit', 'empty', 'width', 'runs', 'algorithm', 'missing_mode',
                          'duplicate_mode', 'missing_parity', 'duplicate_parity', 'zero_tests',
                          'gpu_name', 'vendor', 'device', 'driver'):
                with self.subTest(fault=fault):
                    run(fault, False)
            self.assertEqual(first.read_bytes(), saved)
            self.assertEqual(len(list(dest.glob('*.log'))), 16)


if __name__ == '__main__':
    unittest.main()
