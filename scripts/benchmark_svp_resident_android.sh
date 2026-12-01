#!/usr/bin/env bash
# Standalone resident Vulkan measurement, not an installed app.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
abi="${1:-arm64-v8a}"
dest="${2:?Usage: benchmark_svp_resident_android.sh ABI OUTPUT_DIRECTORY DEVICE_SERIAL}"
serial="${3:-${ANDROID_SERIAL:-}}"
[[ -n "$serial" ]] || { echo "Select a physical Android device serial" >&2; exit 2; }
case "$abi" in
    arm64-v8a|armeabi-v7a|x86|x86_64) ;;
    *) echo "Unsupported ABI: $abi" >&2; exit 2;;
esac
# Cargo gives encoded flags precedence over RUSTFLAGS, including an empty value.
[[ -z "${CARGO_ENCODED_RUSTFLAGS+x}" ]] || { echo "Unset CARGO_ENCODED_RUSTFLAGS to preserve required Android link flags" >&2; exit 2; }
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}/ndk/30.0.16248370}"
adb=(adb -s "$serial")
"${adb[@]}" get-state >/dev/null
[[ "$serial" != emulator-* && "$("${adb[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]] || { echo "Emulators are not physical measurements" >&2; exit 2; }
device_abis="$("${adb[@]}" shell getprop ro.product.cpu.abilist | tr -d '\r')"
case ",$device_abis," in *",$abi,"*) ;; *) echo "Device ABI mismatch" >&2; exit 2;; esac
mkdir -p "$dest"
dest="$(cd "$dest" && pwd)"
tmp="$(mktemp -d)"
remote="/data/local/tmp/ambient-svp-bench-$(basename "$tmp" | tr -cd '[:alnum:]')"
created=0
cleanup() {
    if [[ "$created" == 1 ]]; then "${adb[@]}" shell rm -rf "$remote" >/dev/null 2>&1 || true; fi
    rm -rf "$tmp"
}
trap cleanup EXIT
export CARGO_TARGET_DIR="$tmp/target"
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"
fingerprint="$(python3 "$ROOT/scripts/svp_dependency.py" --fingerprint)"
(cd "$ROOT/native/ambientsvp"; cargo ndk -t "$abi" -P 29 test --release --locked --lib --no-run --message-format=json) >"$tmp/build.json"
binary="$(python3 - "$tmp/build.json" <<'PY'
import json,sys
found=[]
for line in open(sys.argv[1]):
    try: x=json.loads(line)
    except ValueError: continue
    if x.get("reason")=="compiler-artifact" and x.get("profile",{}).get("test") and x.get("executable") and x.get("target",{}).get("name")=="ambientsvp":
        found.append(x["executable"])
assert len(found)==1,found
print(found[0])
PY
)"
[[ -s "$binary" ]]
binary_sha256="$(python3 - "$binary" <<'PYHASH'
import hashlib,sys
with open(sys.argv[1], "rb") as binary:
    print(hashlib.file_digest(binary, "sha256").hexdigest())
PYHASH
)"
"${adb[@]}" shell mkdir "$remote"
created=1
"${adb[@]}" push "$binary" "$remote/test"
"${adb[@]}" shell chmod 700 "$remote/test"
# Keep each attempt's evidence separate, including concurrent or failed runs.
report="$(mktemp "$dest/svp-resident-$abi-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX.log")"
validate_workload() {
    local log="$1" w="$2" h="$3" runs="$4" algorithm="$5" mode
    [[ "$(grep -c '^SVP_DEVICE ' "$log")" == 1 ]] || return 1
    grep -Eq "^SVP_DEVICE name=.+ vendor=[0-9]+ device=[0-9]+ driver=[0-9]+ width=$w height=$h runs=$runs$" "$log" || return 1
    [[ "$(grep -c '^SVP_BENCH ' "$log")" == 3 ]] || return 1
    for mode in sync_uncached async_uncached async_cached; do
        [[ "$(grep -Ec "^SVP_BENCH mode=$mode algorithm=$algorithm host_submit_mean_us=[0-9]+ complete_mean_us=[0-9]+$" "$log")" == 1 ]] || return 1
    done
    [[ "$(grep -c '^SVP_PARITY ' "$log")" == 1 ]] && grep -qx 'SVP_PARITY exact' "$log" || return 1
    [[ "$(grep -c '^test result: ' "$log")" == 1 ]] || return 1
    grep -Eq '^test result: ok\. 1 passed; 0 failed; 0 ignored; 0 measured; [0-9]+ filtered out; finished in .+$' "$log"
}
{
    printf 'source_fingerprint=%s\nabi=%s\nbinary_sha256=%s\n' "$fingerprint" "$abi" "$binary_sha256"
    device_identity=''
    for prop in ro.product.manufacturer ro.product.model ro.build.version.release ro.build.fingerprint; do
        printf '%s=' "$prop"; "${adb[@]}" shell getprop "$prop"
    done
    for workload in '640 360 12 11' '1280 720 12 11' '1920 1080 12 11' '3840 2160 8 11' '1280 720 12 23'; do
        read -r w h runs algorithm <<<"$workload"
        printf 'workload=%sx%s runs=%s algorithm=%s\n' "$w" "$h" "$runs" "$algorithm"
        log="$tmp/workload.log"
        rc=0
        "${adb[@]}" shell "AMBIENT_SVP_REQUIRE_HARDWARE=1 AMBIENT_SVP_BENCH_WIDTH=$w AMBIENT_SVP_BENCH_HEIGHT=$h AMBIENT_SVP_BENCH_RUNS=$runs AMBIENT_SVP_BENCH_ALGORITHM=$algorithm $remote/test --ignored --exact resident_vulkan::gpu_tests::held_cache_and_submission_benchmark --nocapture" 2>&1 | tr -d '\r' > "$log" || rc=$?
        cat "$log"
        if (( rc != 0 )) || ! validate_workload "$log" "$w" "$h" "$runs" "$algorithm"; then
            echo "FAILED workload: $workload (adb status $rc)"
            exit 1
        fi
        device_line="$(grep '^SVP_DEVICE ' "$log")"
        identity="${device_line% width=*}"
        if [[ -n "$device_identity" && "$identity" != "$device_identity" ]]; then
            echo "FAILED workload: $workload (Vulkan device or driver changed)"
            exit 1
        fi
        device_identity="$identity"
    done
    [[ "$(python3 "$ROOT/scripts/svp_dependency.py" --fingerprint)" == "$fingerprint" ]]
    printf 'SVP_BENCHMARK_COMPLETE workloads=5\n'
} | tee "$report"
echo "Report: $report"
