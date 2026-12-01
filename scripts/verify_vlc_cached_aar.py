#!/usr/bin/env python3
"""Verify an exact native source/toolchain cache hit before issuing current-run provenance."""
import hashlib
import pathlib
import shutil
import subprocess
import sys
import tempfile
import zipfile

from check_elf_page_alignment import validate as valid_load_alignment

def require(condition, message):
    if not condition:
        raise ValueError(message)


abi, source_hash, toolchain_hash = sys.argv[1:]
require(abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64"), "unsupported ABI")
root = pathlib.Path("native/vlc-aar/build/experimental")
receipt = root / "native-link-receipt.txt"
lines = receipt.read_text().splitlines()
def field(name, *, optional=False):
    values = [line.split("=", 1)[1] for line in lines if line.startswith(name + "=")]
    if optional and not values:
        return None
    require(len(values) == 1 and bool(values[0]), "invalid receipt field: " + name)
    return values[0]


require(field("source_hash") == source_hash, "source identity mismatch")
require(field("toolchain_hash") == toolchain_hash, "toolchain identity mismatch")
# Re-certification must not erase the actual original build HEAD.
previous_head = field("ambient_head")
origin = field("cached_from_head", optional=True) or previous_head
require([x for x in lines if x.startswith("abi=")] == ["abi=" + abi], "ABI mismatch")
expected = dict((line.split("  ", 1)[1], line.split("  ", 1)[0])
                for line in lines if "  " in line)
aar_path = root / "libvlc-vulkan-ahb-experimental.aar"
with aar_path.open("rb") as stream:
    aar_digest = hashlib.file_digest(stream, "sha256").hexdigest()
    require(field("aar_sha256") == aar_digest, "AAR digest mismatch")
readelf = shutil.which("llvm-readelf") or shutil.which("readelf")
require(readelf is not None, "readelf required for native LOAD alignment verification")
elf_reports = []
with zipfile.ZipFile(aar_path) as aar, tempfile.TemporaryDirectory(prefix="vlc-aar-elf-") as temp:
    require(aar.testzip() is None, "corrupt ZIP member")
    require(len(aar.namelist()) == len(set(aar.namelist())), "duplicate ZIP members")
    require(aar.read("assets/ambient-vlc-extended-v1") == b"AHB DOVI FEL HDR10PLUS\n", "capability mismatch")
    require("assets/ambient-vlc-svp-hdr-v1" in aar.namelist() and
            aar.read("assets/ambient-vlc-svp-hdr-v1") == b"SVP HDR10PLUS FEL SCENE 1\n", "SVP HDR bridge capability mismatch")
    # Match the local runtime receipt policy: a single-ABI receipt must not
    # certify additional VLC libraries that were never checked below.
    expected_paths = {f"jni/{abi}/{name}" for name in ("libvlc.so", "libvlcjni.so")}
    actual_paths = {name for name in aar.namelist()
                    if name.startswith("jni/") and name.split("/")[-1] in ("libvlc.so", "libvlcjni.so")}
    require(actual_paths == expected_paths, "AAR native ABI set mismatch")
    # The receipt is single-ABI. Check actual ELF class and machine, not
    # only ZIP paths and hashes (a mislabeled binary could match its receipt).
    elf_class, elf_machine = {
        "armeabi-v7a": (1, 40), "arm64-v8a": (2, 183),
        "x86": (1, 3), "x86_64": (2, 62),
    }[abi]
    for name in ("libvlc.so", "libvlcjni.so"):
        data = aar.read(f"jni/{abi}/{name}")
        require(hashlib.sha256(data).hexdigest() == expected[name], name + " digest mismatch")
        require(len(data) >= (52 if elf_class == 1 else 64) and data[:4] == b"\x7fELF"
                and data[4] == elf_class and data[5:7] == b"\x01\x01"
                and int.from_bytes(data[16:18], "little") == 3
                and int.from_bytes(data[18:20], "little") == elf_machine,
                name + " ELF ABI mismatch")
        # A matching hash and ELF header do not establish Android 16 KiB
        # compatibility. Reuse the canonical LOAD alignment validator before
        # issuing any current-run receipt, including cache restores.
        library = pathlib.Path(temp) / name
        library.write_bytes(data)
        headers = subprocess.run([readelf, "--program-headers", "--wide", str(library)],
                                 check=True, capture_output=True, text=True)
        require(valid_load_alignment(headers.stdout), name + " ELF LOAD alignment mismatch")
        details = subprocess.run([readelf, "--file-header", "--dynamic", "--dyn-syms", "--wide", str(library)],
                                 check=True, capture_output=True, text=True)
        elf_reports.append(f"\n===== jni/{abi}/{name} sha256={expected[name]} =====\n"
                           + headers.stdout + details.stdout)
head = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
lines = [x for x in lines if not x.startswith(("ambient_head=", "cached_from_head="))]
lines.extend(("ambient_head=" + head, "cached_from_head=" + origin))
# Generate from the same verified members, not from stale build-tree libraries.
report = root / "native-link-elf.txt"
report_tmp = report.with_suffix(".tmp")
report_tmp.write_text(f"abi={abi}\naar_sha256={aar_digest}\nsource_hash={source_hash}\n"
                      f"toolchain_hash={toolchain_hash}\nambient_head={head}\ncached_from_head={origin}\n"
                      + "".join(elf_reports))
report_tmp.replace(report)
tmp = receipt.with_suffix(".tmp")
tmp.write_text("\n".join(lines) + "\n")
tmp.replace(receipt)
