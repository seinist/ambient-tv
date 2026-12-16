#!/usr/bin/env bash
# Build a shared CPU + Vulkan interpolation engine, with no player/Python dependency.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# Refuse mixed revisions even when existing .so files happen to be present.
SOURCE_HASH="$(python3 "$ROOT/scripts/svp_dependency.py" --fingerprint)"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}/ndk/30.0.16248370}"
RUSTC_BIN="$(rustup which --toolchain stable rustc)"
export PATH="$(dirname "$RUSTC_BIN"):$HOME/.cargo/bin:$PATH"
# Cargo prefers encoded flags even when the variable is empty, bypassing our
# mandatory Android alignment and host-test target flags. Use one flag channel.
[[ -z "${CARGO_ENCODED_RUSTFLAGS+x}" ]] || { echo "SVP requires RUSTFLAGS, not CARGO_ENCODED_RUSTFLAGS" >&2; exit 2; }
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"
source "$ROOT/scripts/svp_pgo_metadata.sh"
TOOLCHAIN_KEY="$(rustc --version)|$(<"$ANDROID_NDK_HOME/source.properties")|$RUSTFLAGS|${CARGO_ENCODED_RUSTFLAGS:-}|module-soname-v1"
# Use the Android toolchain's reader; do not silently substitute an unrelated SDK.
readelf=""
for candidate in "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-readelf; do
    if [[ -x "$candidate" ]]; then readelf="$candidate"; break; fi
done
[[ -n "$readelf" ]] || { echo "Missing NDK llvm-readelf" >&2; exit 2; }

verify_svp_runtime() {
    local binary="$1" abi="$2"
    # The existing page validator verifies LOAD alignment, not ELF identity.
    python3 - "$binary" "$abi" <<'PYTHON' || return 1
import struct
import sys
from pathlib import Path

path, abi = sys.argv[1:]
elf_class, machine = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40),
                      "x86": (1, 3), "x86_64": (2, 62)}[abi]
with Path(path).open("rb") as binary:
    header = binary.read(64)
if (len(header) < (64 if elf_class == 2 else 52)
        or header[:7] != b"\x7fELF" + bytes((elf_class, 1, 1))
        or struct.unpack_from("<HHI", header, 16) != (3, machine, 1)):
    sys.exit(f"ERROR: {path}: not a little-endian shared ELF for {abi}")
PYTHON
    python3 -E "$ROOT/scripts/check_elf_page_alignment.py" "$readelf" "$binary"
}

# Bind the build key to the exact validated binary, not merely its ELF shape.
svp_runtime_receipt() {
    local binary="$1" key="$2" digest
    digest="$(sha256sum < "$binary")" || return 1
    digest="${digest%% *}"
    [[ "$digest" =~ ^[0-9a-f]{64}$ ]] || return 1
    printf '%s\n%s\n' "$key" "$digest"
}

cd "$ROOT/native/ambientsvp"

# cargo-ndk copies hashed upstream cdylibs (libsvpflow_wasm-<meta>.so,
# libsvpflow1_vs-<meta>.so). Those crates are already statically linked into
# libambientsvp.so; leave only the final engine in jniLibs.
prune_svp_dep_libs() {
    local dest="$1"
    rm -f "$dest"/libsvpflow*.so
}

# ARMv7: Rust's armv7-linux-androideabi target generates no NEON code outside explicit
# #[target_feature] blocks, and cargo-ndk has no thumbv7neon target. The 32-bit devices this ships
# to (MediaTek TVs with a 32-bit userspace on ARMv8 cores) all have NEON, and the SAD/metric loops
# of the CPU motion search vectorise with it. Keep in sync with profile_svp_android.sh.
svp_abi_rustflags() {
    case "$1" in armeabi-v7a) printf '%s' ' -C target-feature=+neon';; esac
}

build_abis=()
build_keys=()
build_flags=()
# Profile data is optional and ABI-specific. Never silently use a profile
# from another architecture or reuse a binary built from another profile.
PGO_DIR="${SVP_PGO_PROFILE_DIR:-}"
if [[ -n "$PGO_DIR" ]]; then
    PGO_DIR="$(cd "$PGO_DIR" && pwd)"
    [[ "$PGO_DIR" != *[[:space:]]* ]] || { echo "SVP PGO path must not contain whitespace" >&2; exit 2; }
fi
seen_abis=" "
for abi in ${SVP_ABIS:-arm64-v8a armeabi-v7a x86 x86_64}; do
    case "$abi" in arm64-v8a|armeabi-v7a|x86|x86_64) ;; *) echo "Unsupported SVP ABI: $abi" >&2; exit 2;; esac
    # One staged path per ABI; preserve the first requested order.
    [[ "$seen_abis" == *" $abi "* ]] && continue
    seen_abis+="$abi "
    dest="$ROOT/app/src/main/jniLibs/$abi"
    abi_flags="$RUSTFLAGS$(svp_abi_rustflags "$abi")"
    profile_hash="none"
    if [[ -n "$PGO_DIR" ]]; then
        profile="$PGO_DIR/$abi.profdata"
        [[ -s "$profile" ]] || { echo "Missing SVP PGO profile: $profile" >&2; exit 2; }
        profile_hash="$(sha256sum "$profile" | cut -d ' ' -f1)"
        meta="$PGO_DIR/$abi.meta"
        [[ -s "$meta" ]] || { echo "Missing SVP PGO provenance: $meta (generate with profile_svp_android.sh)" >&2; exit 2; }
        expected_meta="$(svp_pgo_metadata "$SOURCE_HASH" "$abi" "$profile" "$RUSTFLAGS$(svp_abi_rustflags "$abi")")"
        [[ "$(<"$meta")" == "$expected_meta" ]] || { echo "SVP PGO profile source, toolchain, ABI or digest mismatch: $profile" >&2; exit 2; }
        abi_flags+=" -C profile-use=$profile"
    fi
    key="$(printf '%s\n' "$SOURCE_HASH" "$TOOLCHAIN_KEY" "$abi" "$profile_hash" "$abi_flags" | sha256sum | cut -d ' ' -f1)"
    # Always drop leftover dep cdylibs, including on cache hits from older builds.
    prune_svp_dep_libs "$dest"
    if [[ "${REBUILD_SVP:-0}" != 1 && -s "$dest/libambientsvp.so" && -f "$dest/.svp-engine" ]]; then
        if receipt="$(svp_runtime_receipt "$dest/libambientsvp.so" "$key")" &&
            [[ "$(<"$dest/.svp-engine")" == "$receipt" ]] &&
            verify_svp_runtime "$dest/libambientsvp.so" "$abi"; then
            echo "SVP $abi: managed pin and build inputs unchanged; reusing runtime"
            continue
        fi
        echo "SVP $abi: invalid or stale cached runtime receipt; rebuilding" >&2
        rm -f -- "$dest/.svp-engine"
    fi
    build_abis+=("$abi")
    build_keys+=("$key")
    build_flags+=("$abi_flags")
done
if (( ${#build_abis[@]} == 0 )); then
    [[ -s "$ROOT/app/src/main/assets/licenses/open-svpflow/dependencies.tsv" ]] || bash "$ROOT/scripts/vendor_svp_licenses.sh"
    exit 0
fi
# API changes must pass the portable streaming/gating regressions before any
# Android runtime is replaced. Vulkan/device playback still needs its own audit.
# Upstream metric.rs only imports _mm_unpacklo_epi64 with ssse3/avx2, which the
# Android x86_64 target enables but the default host target does not.
host_flags="$RUSTFLAGS"
case "$(uname -m)" in x86_64|i?86) host_flags+=" -C target-feature=+ssse3";; esac
RUSTFLAGS="$host_flags" \
    cargo test --release --locked --no-default-features --lib --tests
# Stage new artifacts outside jniLibs. A failed build must not overwrite a
# working payload or leave a stale same-key marker after a forced rebuild.
mkdir -p "$ROOT/app/src/main/jniLibs"
stage="$(mktemp -d "$ROOT/app/src/main/.svp-build-XXXXXX")"
trap 'rm -rf -- "$stage"' EXIT
for abi in "${build_abis[@]}"; do
    rm -f -- "$ROOT/app/src/main/jniLibs/$abi/.svp-engine"
done
for index in "${!build_abis[@]}"; do
    abi="${build_abis[$index]}"
    # The module host loads this library by its exact SONAME.
    RUSTFLAGS="${build_flags[$index]}" cargo ndk --manifest-path "$ROOT/native/ambientsvp/Cargo.toml" -t "$abi" -P 29 \
        -o "$stage" rustc --release --locked --lib -- -C link-arg=-Wl,-soname,libambientsvp.so
    [[ -s "$stage/$abi/libambientsvp.so" ]] || { echo "Missing new SVP runtime: $abi" >&2; exit 1; }
    "$readelf" -d "$stage/$abi/libambientsvp.so" | grep -Eq 'SONAME.*\[libambientsvp\.so\]' ||
        { echo "SVP runtime lacks its SONAME: $abi" >&2; exit 1; }
    verify_svp_runtime "$stage/$abi/libambientsvp.so" "$abi"
    prune_svp_dep_libs "$stage/$abi"
    svp_runtime_receipt "$stage/$abi/libambientsvp.so" "${build_keys[$index]}" > "$stage/$abi/.svp-engine"
done
bash "$ROOT/scripts/vendor_svp_licenses.sh"
# Publish only the canonical library, then markers after every payload is in place.
# A payload move failure leaves every selected ABI unmarked. A marker move
# failure leaves only already published, complete payloads marked for reuse.
for abi in "${build_abis[@]}"; do
    dest="$ROOT/app/src/main/jniLibs/$abi"
    mkdir -p "$dest"
    mv -f -- "$stage/$abi/libambientsvp.so" "$dest/libambientsvp.so"
done
for abi in "${build_abis[@]}"; do
    mv -f -- "$stage/$abi/.svp-engine" "$ROOT/app/src/main/jniLibs/$abi/.svp-engine"
done
