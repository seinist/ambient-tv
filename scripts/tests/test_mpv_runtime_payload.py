"""Verify per-ABI MPV receipts against the installed bytes, using real shell/fs."""
import hashlib
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
HELPER = ROOT / "scripts/mpv_runtime_stamp.sh"


class MpvRuntimePayloadTest(unittest.TestCase):
    def test_receipt_integrity(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scripts = root / "scripts"
            scripts.mkdir()
            shutil.copyfile(HELPER, scripts / HELPER.name)
            shim = root / "native/ambientmpv/ambientmpv.c"
            shim.parent.mkdir(parents=True)
            shim.write_text("fixture")
            (scripts / "prepare_svp_sources.sh").write_text('printf "svp\\n"\n')
            (scripts / "mpv_patch_hash.sh").write_text('printf "patch\\n"\n')
            digest = hashlib.sha256(shim.read_bytes()).hexdigest()
            program = r'''
set -euo pipefail
root=$1; shim=$2
. "$root/scripts/mpv_runtime_stamp.sh"
commit=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
other=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
publish() { mpv_runtime_publish "$root" "$1" "$2" mpv ff "$3"; }
ready() { mpv_runtime_ready "$1" "$2" mpv ff "$3" svp "$shim" patch; }
reject() { if "$@"; then echo "unexpected admission: $*" >&2; exit 1; fi; }
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
    d="$root/$abi"; mkdir "$d"
    printf 'player-%s' "$abi" > "$d/libmpv.so"
    printf 'native-%s' "$abi" > "$d/libambientmpv.so"
    reject ready "$d" 1 "$commit"
    publish "$d" 1 "$commit"; ready "$d" 1 "$commit"
    reject ready "$d" 0 "$commit"; reject ready "$d" 1 "$other"
    cp "$d/.mpv-runtime" "$d/original"
    for lib in libmpv.so libambientmpv.so; do
        cp "$d/$lib" "$d/saved"
        # Same size, different bytes, then a short nonempty payload.
        printf X | dd of="$d/$lib" bs=1 count=1 conv=notrunc status=none
        reject ready "$d" 1 "$commit"
        printf x > "$d/$lib"
        reject ready "$d" 1 "$commit"
        cp "$d/saved" "$d/$lib"; ready "$d" 1 "$commit"
        rm "$d/$lib"; reject ready "$d" 1 "$commit"
        cp "$d/saved" "$d/$lib"; ready "$d" 1 "$commit"
    done
    # Old receipt format and contradictory metadata fail closed.
    head -n 4 "$d/original" > "$d/.mpv-runtime"; reject ready "$d" 1 "$commit"
    cp "$d/original" "$d/.mpv-runtime"
    printf 'vulkan_pipeline=0\n' >> "$d/.mpv-runtime"; reject ready "$d" 1 "$commit"
    cp "$d/original" "$d/.mpv-runtime"; ready "$d" 1 "$commit"
    printf 'changed' > "$d/libmpv.so"; publish "$d" 0 "$other"
    ready "$d" 0 "$other"; reject ready "$d" 1 "$commit"
    mpv_runtime_invalidate "$d"; reject ready "$d" 0 "$other"
    publish "$d" 1 "$commit"; ready "$d" 1 "$commit"
done
# A matching-mode receipt from another ABI cannot validate different bytes.
a="$root/arm64-v8a"; b="$root/x86_64"
cp "$b/.mpv-runtime" "$a/.mpv-runtime"; reject ready "$a" 1 "$commit"
ready "$b" 1 "$commit"; publish "$a" 1 "$commit"
# All verified FFmpeg/libplacebo dependencies must participate in the receipt.
for lib in libavcodec.so libavformat.so libavfilter.so libavutil.so \
           libswresample.so libswscale.so libavdevice.so libpostproc.so libplacebo.so; do
    printf 'dependency-%s' "$lib" > "$a/$lib"
    reject ready "$a" 1 "$commit" # New optional file also changes the receipt.
    publish "$a" 1 "$commit"; ready "$a" 1 "$commit"
    cp "$a/$lib" "$a/saved"
    printf X | dd of="$a/$lib" bs=1 count=1 conv=notrunc status=none
    reject ready "$a" 1 "$commit"
    : > "$a/$lib"; reject ready "$a" 1 "$commit"
    rm "$a/$lib"; reject ready "$a" 1 "$commit"
    ln -s missing "$a/$lib"; reject ready "$a" 1 "$commit"
    rm "$a/$lib"; cp "$a/saved" "$a/$lib"; ready "$a" 1 "$commit"
done
ready "$b" 1 "$commit"
# Inject only payload hashing failure, not the existing shim hash.
real_sha=$(command -v sha256sum)
mkdir "$root/bin"
cat > "$root/bin/sha256sum" <<'EOF'
#!/usr/bin/env bash
if [[ "$1" == -- ]]; then exit 7; fi
exec "$REAL_SHA" "$@"
EOF
chmod +x "$root/bin/sha256sum"
export REAL_SHA="$real_sha"
old_path=$PATH; PATH="$root/bin:$PATH"
reject ready "$a" 1 "$commit"
reject publish "$a" 1 "$commit"
[[ ! -e "$a/.mpv-runtime" ]]
[[ -z $(find "$a" -name '.mpv-runtime.*' -print) ]]
PATH=$old_path
reject ready "$a" 1 "$commit"; ready "$b" 1 "$commit"
publish "$a" 1 "$commit"; ready "$a" 1 "$commit"
'''
            subprocess.run(["bash", "-c", program, "test", str(root), digest], check=True)


if __name__ == "__main__":
    unittest.main()
