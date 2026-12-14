#!/usr/bin/env python3
"""Build, sign and describe the downloadable UI language packs.

German and English ship inside the APK. Every other UI language lives in
localization/packs/<tag>/ (same XML layout as app/src/main/res/values-*) and is
delivered as a signed pack: a ZIP with pack.json and pack.json.sig.

Binding to the app's text version:
- Each entry carries the CRC32 of the English source text it was translated from.
- The app ships a source index (same CRCs, generated at build time by `index`)
  and uses a translation only while both CRCs match; changed or new texts fall
  back to English instead of showing a stale translation.
- The catalog id (hash over all source CRCs) names the GitHub release
  "lang-packs-<catalog>", so each app version finds the packs built from its texts.

Signing uses the APK signing key (keystore/release.jks locally, the release
keystore secret on GitHub), so the app verifies packs against its own certificate.
No third-party Python packages; signing needs keytool and openssl.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_ui_localization as check  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
SOURCE = Path("app/src/main/res/values")
PACKS = Path("localization/packs")
CATALOG = Path("localization/locales.json")
FORMAT = 1
PACK_ENTRY = "pack.json"
SIGNATURE_ENTRY = "pack.json.sig"
INDEX_HEADER = "ambient-tv-language-source-index"
# Fixed timestamp: identical input gives byte-identical archives.
ZIP_TIME = (2020, 1, 1, 0, 0, 0)


def archive_name(tag: str) -> str:
    return f"ambient-tv-lang-{tag}.zip"


def release_tag(catalog: str) -> str:
    return f"lang-packs-{catalog}"


# --- AAPT2 string semantics -------------------------------------------------

def decode(node: ET.Element) -> str:
    """The text AAPT2 compiles for a <string>/<item>: quotes, escapes and whitespace.

    Mirrors aapt2's StringBuilder: unquoted runs of ASCII whitespace collapse to one
    space, double quotes toggle verbatim mode, backslash escapes (\\n \\t \\uXXXX and
    literal characters) are resolved, and unprotected whitespace at both ends is trimmed.
    """
    raw = "".join(node.itertext())
    out: list[tuple[str, bool]] = []  # (char, protected from trimming)
    quote = False
    last_space = False
    i = 0
    while i < len(raw):
        c = raw[i]
        if not quote and c in " \t\n\r\f\v":
            if not last_space:
                out.append((" ", False))
                last_space = True
            i += 1
            continue
        last_space = False
        if c == "\\" and i + 1 < len(raw):
            n = raw[i + 1]
            i += 2
            if n == "t":
                out.append(("\t", True))
            elif n == "n":
                out.append(("\n", True))
            elif n == "u":
                digits = raw[i:i + 4]
                if len(digits) == 4 and all(d in "0123456789abcdefABCDEF" for d in digits):
                    out.append((chr(int(digits, 16)), True))
                    i += 4
            else:
                out.append((n, True))
            continue
        if c == "\\":
            i += 1
            continue
        if c == '"':
            quote = not quote
            i += 1
            continue
        out.append((c, quote))
        i += 1
    while out and out[0][0] == " " and not out[0][1]:
        out.pop(0)
    while out and out[-1][0] == " " and not out[-1][1]:
        out.pop()
    return "".join(ch for ch, _ in out)


# --- Source index -------------------------------------------------------------

def crc(value: str) -> str:
    return format(zlib.crc32(value.encode("utf-8")) & 0xFFFFFFFF, "08x")


def source_crc(node: ET.Element) -> str:
    """CRC of the English source as written in XML (whitespace-normalized)."""
    kind = check.kind(node)
    if kind == "string":
        return crc(" ".join(check.text(node).split()))
    if kind == "plurals":
        items = check.plural_items(node)
        return crc("\n".join(f"{q}={' '.join(check.text(v).split())}" for q, v in sorted(items.items())))
    return crc("\n".join(" ".join(check.text(v).split()) for v in node))


def source_entries(root: Path) -> dict[tuple[str, str], ET.Element]:
    return {key: node for key, node in check.load_resources(root / SOURCE).items() if check.localizable(node)}


def source_index(root: Path) -> dict[str, str]:
    return {f"{t}/{n}": source_crc(node) for (t, n), node in sorted(source_entries(root).items())}


def catalog_id(index: dict[str, str]) -> str:
    digest = hashlib.sha256("".join(f"{k}\t{v}\n" for k, v in sorted(index.items())).encode()).hexdigest()
    return digest[:12]


def write_index(root: Path, out: Path, decoded_en: Path | None) -> str:
    index = source_index(root)
    catalog = catalog_id(index)
    out.parent.mkdir(parents=True, exist_ok=True)
    lines = [f"{INDEX_HEADER}\t{FORMAT}\t{catalog}"] + [f"{k}\t{v}" for k, v in index.items()]
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    if decoded_en is not None:
        decoded_en.parent.mkdir(parents=True, exist_ok=True)
        strings = {n: decode(node) for (t, n), node in source_entries(root).items() if t == "string"}
        decoded_en.write_text(json.dumps(strings, ensure_ascii=False, sort_keys=True), encoding="utf-8")
    return catalog


# --- Packs ----------------------------------------------------------------------

def pack_locales(root: Path) -> list[dict]:
    rows = json.loads((root / CATALOG).read_text(encoding="utf-8"))["locales"]
    return [row for row in rows if row.get("enabled") and row.get("delivery", "builtin") == "pack"]


def build_pack(root: Path, tag: str, catalog: str, commit: str, app_version: str) -> bytes:
    source = source_entries(root)
    translated = check.load_resources(root / PACKS / tag)
    strings, plurals, arrays = {}, {}, {}
    for key in sorted(translated.keys() & source.keys()):
        kind, name = key
        node, src_crc = translated[key], source_crc(source[key])
        if kind == "string":
            strings[name] = [decode(node), src_crc]
        elif kind == "plurals":
            plurals[name] = [{q: decode(v) for q, v in sorted(check.plural_items(node).items())}, src_crc]
        else:
            arrays[name] = [[decode(item) for item in node], src_crc]
    data = {
        "format": FORMAT, "tag": tag, "catalog": catalog, "commit": commit, "app_version": app_version,
        "strings": strings, "plurals": plurals, "arrays": arrays,
    }
    return json.dumps(data, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")


def zip_pack(payload: bytes, signature: bytes) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for name, data in ((PACK_ENTRY, payload), (SIGNATURE_ENTRY, signature)):
            info = zipfile.ZipInfo(name, ZIP_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            archive.writestr(info, data)
    return buffer.getvalue()


# Subject of the SDK-generated debug keystore (~/.android/debug.keystore). Its key is
# effectively public, so nothing published or installed may be signed with it.
DEBUG_CERTIFICATE_SUBJECT = {"CN": "Android Debug", "O": "Android", "C": "US"}


def is_debug_certificate(certificate: Path) -> bool:
    subject = subprocess.run(["openssl", "x509", "-in", str(certificate), "-noout", "-subject", "-nameopt", "RFC2253"],
                             check=True, capture_output=True, text=True).stdout.strip().removeprefix("subject=").strip()
    fields = dict(part.split("=", 1) for part in subject.split(",") if "=" in part)
    return fields == DEBUG_CERTIFICATE_SUBJECT


class Signer:
    """Signs with the release key extracted from the APK keystore (keytool + openssl).
    A bare PEM key is accepted only by the Python API, for unit tests."""

    def __init__(self, key_pem: Path | None = None, keystore: Path | None = None, store_password: str = "",
                 alias: str = "", key_password: str = ""):
        self._dir = tempfile.mkdtemp(prefix="ambient-lang-sign-")
        os.chmod(self._dir, 0o700)
        if key_pem is not None:
            self.key = key_pem
            self.certificate = None
            return
        if keystore is None:
            raise ValueError("signing needs a PEM key or a keystore")
        p12 = Path(self._dir, "key.p12")
        transfer = "transfer-" + os.urandom(12).hex()
        # Passwords go through the environment, never the process list.
        env = dict(os.environ, LANG_PACK_STORE_PASS=store_password, LANG_PACK_KEY_PASS=key_password or store_password,
                   LANG_PACK_TRANSFER=transfer)
        result = subprocess.run(["keytool", "-importkeystore", "-noprompt", "-srckeystore", str(keystore),
                                 "-srcstorepass:env", "LANG_PACK_STORE_PASS", "-srcalias", alias,
                                 "-srckeypass:env", "LANG_PACK_KEY_PASS", "-destkeystore", str(p12),
                                 "-deststoretype", "PKCS12", "-deststorepass:env", "LANG_PACK_TRANSFER",
                                 "-destkeypass:env", "LANG_PACK_TRANSFER"], env=env, capture_output=True, text=True)
        if result.returncode:
            self.close()
            reason = [line for line in (result.stdout + result.stderr).splitlines() if "error" in line.lower()]
            raise ValueError("cannot read the signing key (alias or passwords wrong?): " + (reason[-1] if reason else keystore.name))
        self.key = Path(self._dir, "key.pem")
        subprocess.run(["openssl", "pkcs12", "-in", str(p12), "-nocerts", "-nodes", "-passin", "env:LANG_PACK_TRANSFER",
                        "-out", str(self.key)], env=env, check=True, capture_output=True)
        self.certificate = Path(self._dir, "cert.pem")
        subprocess.run(["openssl", "pkcs12", "-in", str(p12), "-clcerts", "-nokeys", "-passin", "env:LANG_PACK_TRANSFER",
                        "-out", str(self.certificate)], env=env, check=True, capture_output=True)
        p12.unlink()
        if is_debug_certificate(self.certificate):
            self.close()
            raise ValueError("refusing the Android debug key: packs are signed with the release key only")

    def sign(self, payload: bytes) -> bytes:
        data = Path(self._dir, "payload")
        data.write_bytes(payload)
        result = subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(self.key), str(data)],
                                check=True, capture_output=True)
        data.unlink()
        return result.stdout

    def close(self) -> None:
        shutil.rmtree(self._dir, ignore_errors=True)


def verify(payload: bytes, signature: bytes, certificate: Path) -> bool:
    with tempfile.TemporaryDirectory() as work:
        pub, sig, data = Path(work, "pub.pem"), Path(work, "sig"), Path(work, "data")
        subprocess.run(["openssl", "x509", "-in", str(certificate), "-pubkey", "-noout", "-out", str(pub)],
                       check=True, capture_output=True)
        sig.write_bytes(signature)
        data.write_bytes(payload)
        result = subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(pub), "-signature", str(sig), str(data)],
                                capture_output=True)
        return result.returncode == 0


def git_commit(root: Path) -> str:
    try:
        return subprocess.run(["git", "rev-parse", "HEAD"], cwd=root, check=True, capture_output=True,
                              text=True).stdout.strip()
    except (OSError, subprocess.CalledProcessError):
        return ""


def build(root: Path, tags: list[str], out: Path, signer: Signer, app_version: str) -> dict:
    errors = check.audit(root)[1]
    if errors:
        raise ValueError("localization check failed:\n" + "\n".join(errors[:20]))
    available = {row["tag"]: row for row in pack_locales(root)}
    selected = list(available) if tags == ["all"] else tags
    unknown = [tag for tag in selected if tag not in available]
    if unknown:
        raise ValueError("not a pack language: " + ", ".join(unknown) + " (packs: " + ", ".join(available) + ")")
    index = source_index(root)
    catalog = catalog_id(index)
    commit = git_commit(root)
    out.mkdir(parents=True, exist_ok=True)
    manifest = {"format": FORMAT, "catalog": catalog, "release": release_tag(catalog), "commit": commit,
                "app_version": app_version, "packs": {}}
    for tag in selected:
        payload = build_pack(root, tag, catalog, commit, app_version)
        signature = signer.sign(payload)
        if signer.certificate is not None and not verify(payload, signature, signer.certificate):
            raise ValueError(f"{tag}: signature does not verify with the keystore certificate")
        data = zip_pack(payload, signature)
        (out / archive_name(tag)).write_bytes(data)
        count = len(json.loads(payload)["strings"]) + len(json.loads(payload)["plurals"])
        manifest["packs"][tag] = {"file": archive_name(tag), "bytes": len(data), "entries": count,
                                  "sha256": hashlib.sha256(data).hexdigest()}
    (out / "lang-packs.json").write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return manifest


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=ROOT)
    sub = parser.add_subparsers(dest="command", required=True)
    idx = sub.add_parser("index", help="write the app's source index (build time)")
    idx.add_argument("--out", type=Path, required=True)
    idx.add_argument("--decoded-en", type=Path, help="also write decoded English strings (unit-test reference)")
    sub.add_parser("catalog", help="print the catalog id of the current texts")
    sub.add_parser("list", help="print the pack languages")
    bld = sub.add_parser("build", help="build and sign packs")
    bld.add_argument("tags", nargs="*", default=["all"])
    bld.add_argument("--out", type=Path, required=True)
    bld.add_argument("--app-version", default="")
    # Release keystore only (no free-standing local keys); the Android debug key is refused.
    bld.add_argument("--keystore", type=Path, required=True)
    bld.add_argument("--alias", default=os.environ.get("AMBIENT_TV_KEY_ALIAS", ""))
    args = parser.parse_args()
    root = args.root.resolve()
    try:
        if args.command == "index":
            print(write_index(root, args.out, args.decoded_en))
        elif args.command == "catalog":
            print(catalog_id(source_index(root)))
        elif args.command == "list":
            print(" ".join(row["tag"] for row in pack_locales(root)))
        else:
            signer = Signer(keystore=args.keystore,
                            store_password=os.environ.get("AMBIENT_TV_KEYSTORE_PASSWORD", ""),
                            alias=args.alias, key_password=os.environ.get("AMBIENT_TV_KEY_PASSWORD", ""))
            try:
                manifest = build(root, args.tags or ["all"], args.out, signer, args.app_version)
            finally:
                signer.close()
            total = sum(p["bytes"] for p in manifest["packs"].values())
            print(f"{len(manifest['packs'])} packs, {total // 1024} KB, catalog {manifest['catalog']} "
                  f"(release {manifest['release']}) in {args.out}")
    except (ValueError, OSError, subprocess.CalledProcessError, ET.ParseError) as exc:
        detail = exc.stderr.decode(errors="replace").strip() if isinstance(exc, subprocess.CalledProcessError) and exc.stderr else ""
        print(f"lang-packs: {exc}{(': ' + detail) if detail else ''}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
