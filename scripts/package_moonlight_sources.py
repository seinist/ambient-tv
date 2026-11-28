#!/usr/bin/env python3
"""Archive the exact Moonlight corresponding sources and validate full release APKs.

This covers the Moonlight integration and its native source inputs, not an
automatic compliance certification for every other library in the combined app.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
NOTICES = {"moonlight-android-LICENSE.txt", "moonlight-common-c-LICENSE.txt",
           "SOURCE-NOTICE.txt", "OpenSSL-LICENSE.txt", "Opus-LICENSE.txt",
           "native-artifacts.git-blobs"}
OPUS = "22244de5a79bd1d6d623c32e72bf1954b56235be"
OPENSSL = "f089acdf4bc7ba94a79f4bf6eb7362c3e7d14aa9"
MOBILE_DEPS = "419349aa689e8749a9fb91a22dc45531ddd3df45"


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], text=True, timeout=60).strip()


def require_pin(root, pin):
    if not re.fullmatch(r"[a-f0-9]{40}", pin) or git(root, "rev-parse", "HEAD") != pin:
        raise ValueError(f"Unexpected source pin: {root.name}")
    if Path(git(root, "rev-parse", "--show-toplevel")).resolve() != root.resolve():
        raise ValueError(f"Not an independent source checkout: {root.name}")


def gitlink(root, path):
    fields = git(root, "ls-tree", "HEAD", path).split()
    if len(fields) != 4 or fields[:2] != ["160000", "commit"] or not re.fullmatch(r"[a-f0-9]{40}", fields[2]):
        raise ValueError(f"Missing pinned submodule: {path}")
    return fields[2]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def archive_checkout(root, pin, name, out):
    require_pin(root, pin)
    target = out / f"{name}-{pin[:12]}.tar.gz"
    # Archive only committed source. Ambient's own archive includes all reviewed
    # patch files and the scripts needed to reconstruct the patched source.
    with tempfile.TemporaryFile() as tar:
        subprocess.run(["git", "-C", str(root), "archive", "--format=tar",
                        f"--prefix={name}/", pin], stdout=tar, check=True, timeout=180)
        tar.seek(0)
        with target.open("wb") as raw, gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0) as compressed:
            shutil.copyfileobj(tar, compressed)
    return {"component": name, "commit": pin, "archive": target.name, "sha256": digest(target)}


def fetch_checkout(root, url, pin):
    root.mkdir()
    subprocess.run(["git", "init", "-q", str(root)], check=True)
    subprocess.run(["git", "-C", str(root), "fetch", "--depth=1", url, pin], check=True, timeout=600)
    subprocess.run(["git", "-C", str(root), "checkout", "--detach", "FETCH_HEAD"], check=True, timeout=120)
    require_pin(root, pin)


def prepared_notices(root):
    files = {path.relative_to(root).as_posix(): digest(path)
             for path in root.rglob("*") if path.is_file() and not path.is_symlink()}
    if not NOTICES <= files.keys():
        raise ValueError("Prepared Moonlight source notices incomplete")
    return files


def collect_apks(dist, expected_notices=None):
    results = {}
    for apk in sorted(dist.glob("*.apk")):
        with zipfile.ZipFile(apk) as package:
            names = set(package.namelist())
            if not all("assets/moonlight-licenses/" + notice in names and
                       package.getinfo("assets/moonlight-licenses/" + notice).file_size > 0
                       for notice in NOTICES):
                raise ValueError(f"Missing Moonlight source notices: {apk.name}")
            if expected_notices is not None:
                prefix = "assets/moonlight-licenses/"
                entries = [n for n in package.namelist() if n.startswith(prefix) and not n.endswith("/")]
                if len(entries) != len(set(entries)) or {n[len(prefix):] for n in entries} != expected_notices.keys():
                    raise ValueError(f"Unexpected or duplicate Moonlight license assets: {apk.name}")
                for entry in entries:
                    with package.open(entry) as stream:
                        actual = hashlib.file_digest(stream, "sha256").hexdigest()
                    if actual != expected_notices[entry[len(prefix):]]:
                        raise ValueError(f"Moonlight license bytes mismatch: {apk.name}: {entry}")
            native = [n for n in names if n.startswith("lib/") and n.endswith("/libmoonlight-core.so")]
            if len(native) != 1:
                raise ValueError(f"Expected exactly one Moonlight ABI: {apk.name}")
            abi = native[0].split("/")[1]
            if abi not in ABIS or abi in results or package.getinfo(native[0]).file_size <= 0:
                raise ValueError(f"Invalid or duplicate ABI: {apk.name}")
            results[abi] = {"apk": apk.name, "sha256": digest(apk)}
    if set(results) != ABIS:
        raise ValueError("Full release must contain one Moonlight APK for every ABI")
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dist", type=Path, default=ROOT / "dist")
    args = parser.parse_args()
    dist = args.dist.resolve()
    moon = ROOT / "third_party/moonlight-android"
    notices = moon / "app/protocol-only-assets/moonlight-licenses"
    notice_hashes = prepared_notices(notices)
    apks = collect_apks(dist, notice_hashes)
    common_path = "app/src/main/jni/moonlight-core/moonlight-common-c"
    common = moon / common_path
    opus = moon / "app/src/main/jni/moonlight-core/opus/source"
    pins = dict(line.split("=", 1) for line in
                (ROOT / "gradle/external-versions.properties").read_text().splitlines()
                if "=" in line and not line.startswith("#"))
    with tempfile.TemporaryDirectory(prefix="moonlight-corresponding-", dir=dist) as temporary:
        temp = Path(temporary)
        out = temp / "sources"
        out.mkdir()
        sources = []
        checkouts = [(ROOT, git(ROOT, "rev-parse", "HEAD"), "ambient-tv"),
                     (moon, pins["MOONLIGHT_ANDROID_REF"], "moonlight-android"),
                     (common, gitlink(moon, common_path), "moonlight-common-c"),
                     (common / "enet", gitlink(common, "enet"), "modified-enet"),
                     (common / "nanors", gitlink(common, "nanors"), "nanors"),
                     (opus, OPUS, "opus")]
        for root, pin, name in checkouts:
            sources.append(archive_checkout(root, pin, name, out))
        for name, url, pin in (
            ("openssl", "https://github.com/openssl/openssl.git", OPENSSL),
            ("moonlight-mobile-deps", "https://github.com/cgutman/moonlight-mobile-deps.git", MOBILE_DEPS),
        ):
            root = temp / name
            fetch_checkout(root, url, pin)
            sources.append(archive_checkout(root, pin, name, out))
        # Bind package inputs to their audited files, not only file names.
        inputs = {}
        for path in [ROOT / "gradle/external-versions.properties", ROOT / "build.sh",
                     ROOT / "scripts/fetch_moonlight_sources.sh", ROOT / "scripts/build_moonlight_opus.sh",
                     *sorted((ROOT / "scripts/patches/moonlight").rglob("*.patch"))]:
            inputs[path.relative_to(ROOT).as_posix()] = digest(path)
        shutil.copytree(notices, out / "notices")
        (out / "manifest.json").write_text(json.dumps({
            "scope": "Moonlight and Ambient integration source; other combined-app obligations require separate review",
            "apks": apks, "sources": sources, "license_sha256": notice_hashes,
            "build_input_sha256": inputs,
            "build_environment": {key: __import__("os").environ.get(key) for key in (
                "NDK_VERSION", "ORG_GRADLE_PROJECT_versionName", "ORG_GRADLE_PROJECT_versionCode",
                "MOONLIGHT_NATIVE", "MONOGRAM_NATIVE")},
        }, indent=2, sort_keys=True) + "\n")
        destination = dist / "moonlight-sources"
        if destination.exists():
            raise ValueError("Remove previous moonlight-sources before generating a new package")
        out.rename(destination)


if __name__ == "__main__":
    main()
