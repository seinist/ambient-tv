#!/usr/bin/env python3
"""Inventory actual combined APK native payload and packaged notice candidates.
This is evidence for manual license review, not a license classification or clearance.
"""
import hashlib
import json
from pathlib import Path
import sys
import zipfile


ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inventory(dist):
    result = {}
    seen_abis = set()
    for apk in sorted(dist.glob("*.apk")):
        with zipfile.ZipFile(apk) as archive:
            names = archive.namelist()
            if len(names) != len(set(names)):
                raise ValueError(f"duplicate archive entry: {apk.name}")
            native = {}
            notices = {}
            for entry in archive.infolist():
                name = entry.filename
                if entry.is_dir():
                    continue
                target = None
                if name.startswith("lib/") and name.endswith(".so"):
                    target = native
                elif "moonlight-licenses/" in name or any(
                    term in Path(name).name.lower() for term in ("license", "notice", "copying", "copyright")
                ):
                    target = notices
                if target is not None:
                    with archive.open(entry) as stream:
                        target[name] = {"size": entry.file_size, "sha256": hashlib.file_digest(stream, "sha256").hexdigest()}
            if not native or not notices:
                raise ValueError(f"missing native or notice inventory: {apk.name}")
            moonlight = [name for name in native if name.endswith("/libmoonlight-core.so")]
            if len(moonlight) != 1:
                raise ValueError(f"expected exactly one Moonlight native library: {apk.name}")
            abi = moonlight[0].split("/")[1]
            if abi not in ABIS or abi in seen_abis or any(
                len(name.split("/")) != 3 or name.split("/")[1] != abi or info["size"] <= 0
                for name, info in native.items()
            ):
                raise ValueError(f"invalid or mixed native ABI: {apk.name}")
            seen_abis.add(abi)
            result[apk.name] = {"abi": abi, "sha256": digest(apk), "size": apk.stat().st_size,
                                "native_libraries": native, "notice_candidates": notices}
    if seen_abis != ABIS:
        raise ValueError("expected four distinct distribution APK ABIs")
    return {"scope": "inventory only; manual license/source and compatibility review required", "apks": result}


def bind_evidence(dist):
    """Tie the reviewed dependency evidence to the exact APK/source manifest bytes."""
    evidence = dist / "dependency-evidence"
    manifest_path = dist / "moonlight-sources/manifest.json"
    manifest = json.loads(manifest_path.read_text())
    actual = inventory(dist)
    recorded = json.loads((evidence / "apk-inventory.json").read_text())
    if actual != recorded:
        raise ValueError("APK inventory changed since dependency collection")
    expected = manifest["apks"]
    if set(expected) != ABIS:
        raise ValueError("source package has incomplete ABI coverage")
    for name, data in actual["apks"].items():
        item = expected[data["abi"]]
        if (item["apk"], item["sha256"], item["size"]) != (name, data["sha256"], data["size"]):
            raise ValueError(f"source manifest does not describe APK: {name}")
    update_hash = digest(dist / "update.json")
    if manifest["update_manifest_sha256"] != update_hash:
        raise ValueError("source package update manifest mismatch")
    files = ("apk-inventory.json", "resolved-dependencies.json", "gradle-release-runtime.txt",
             "external-versions.properties")
    if (evidence / "license-review.json").is_file():
        files += ("license-review.json",)
    for name in files:
        if not (evidence / name).is_file() or not (evidence / name).stat().st_size:
            raise ValueError(f"missing dependency evidence: {name}")
    dependencies = json.loads((evidence / "resolved-dependencies.json").read_text())
    for item in dependencies["poms"]:
        path = item["file"]
        if not path.startswith("poms/") or Path(path).name != path.removeprefix("poms/"):
            raise ValueError("invalid POM evidence path")
        if digest(evidence / path) != item["sha256"]:
            raise ValueError(f"POM evidence hash mismatch: {path}")
    all_files = {name: digest(evidence / name) for name in files}
    all_files.update({item["file"]: item["sha256"] for item in dependencies["poms"]})
    return {"scope": "integrity evidence only; combined license review is still required",
            "source_manifest_sha256": digest(manifest_path),
            "update_manifest_sha256": update_hash,
            "evidence_sha256": all_files}


if __name__ == "__main__":
    dist = Path(sys.argv[1])
    result = bind_evidence(dist) if len(sys.argv) > 2 and sys.argv[2] == "--bind" else inventory(dist)
    print(json.dumps(result, indent=2, sort_keys=True))
