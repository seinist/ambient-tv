"""Publish the already-signed complete release manifest as one atomic Git ref."""
import argparse
import base64
from datetime import datetime
import json
from pathlib import Path
import re
import subprocess
import tempfile

# Public release channels only. JIT/PGO/renderer candidates remain artifacts.
PROFILES = {"baseline", "optimized", "optimized-a57"}
MAX_INDEX_BYTES = 8 * 1024 * 1024
MAX_CORE_ZIP_BYTES = 128 * 1024 * 1024
MAX_MANIFEST_ENTRIES = 16_384

def strict_json(raw):
    """Use one unambiguous UTF-8 JSON representation for channel metadata."""
    def unique_object(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"Duplicate channel JSON key: {key}")
            result[key] = value
        return result

    def reject_constant(value):
        raise ValueError(f"Invalid channel JSON constant: {value}")

    if isinstance(raw, bytes):
        raw = raw.decode("utf-8", errors="strict")
    try:
        value = json.loads(raw, object_pairs_hook=unique_object, parse_constant=reject_constant)
    except RecursionError as error:
        raise ValueError("Channel JSON nesting exceeds parser limit") from error
    if not isinstance(value, dict):
        raise ValueError("Channel JSON must be an object")
    return value


def bounded_index_file(path):
    with path.open("rb") as stream:
        raw = stream.read(MAX_INDEX_BYTES + 1)
    if len(raw) > MAX_INDEX_BYTES:
        raise ValueError("Channel metadata exceeds Android size limit")
    return raw


def validate_index_structure(value):
    """Match the Android grammar resource limits, including unknown fields."""
    def string_units(text):
        if text.isascii():
            return len(text)
        try:
            return len(text.encode("utf-16-le")) // 2
        except UnicodeEncodeError as error:
            raise ValueError("Invalid Unicode in channel metadata") from error

    def visit(node, depth):
        if depth > 64:
            raise ValueError("Channel JSON nesting exceeds Android limit")
        if isinstance(node, dict):
            if len(node) > 16_384:
                raise ValueError("Too many channel JSON keys")
            for key, child in node.items():
                if string_units(key) > 1024:
                    raise ValueError("Channel JSON key exceeds Android limit")
                visit(child, depth + 1)
        elif isinstance(node, list):
            for child in node:
                visit(child, depth + 1)
        elif isinstance(node, str):
            string_units(node)

    visit(value, 0)


def validate_publishable_manifest(manifest, profile):
    """Do not advance the public ref to a signed snapshot the app cannot read."""
    validate_manifest_identity(manifest, profile)
    validate_index_structure(manifest)
    entries = manifest.get("cores")
    if not isinstance(entries, list) or len(entries) > MAX_MANIFEST_ENTRIES:
        raise ValueError("Invalid channel core list")
    abis = {"arm64-v8a"} if profile == "optimized-a57" else {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
    seen = set()
    for entry in entries:
        if not isinstance(entry, dict):
            raise ValueError("Invalid channel core entry")
        core, abi = entry.get("core"), entry.get("abi")
        sha, size = entry.get("sha256"), entry.get("size")
        if (not isinstance(core, str) or not re.fullmatch(r"[a-z0-9_]{1,128}", core)
                or not isinstance(abi, str) or abi not in abis
                or entry.get("asset") != f"{abi}--{core}_libretro_android.so.zip"
                or not isinstance(sha, str) or not re.fullmatch(r"[a-fA-F0-9]{64}", sha)
                or type(size) is not int or not 1 <= size <= MAX_CORE_ZIP_BYTES
                or any(field in entry and not isinstance(entry[field], str) for field in ("commit", "repo"))):
            raise ValueError("Invalid channel core entry")
        if (core, abi) in seen:
            raise ValueError("Duplicate channel core entry")
        seen.add((core, abi))


def validate_index_payload_size(manifest, signature):
    # Base64 uses exactly four ASCII characters per three bytes (rounded up).
    # Check before allocating either base64 string or the final JSON envelope.
    encoded_size = (len(b'{"manifest":"","signature":""}\n')
                    + 4 * ((len(manifest) + 2) // 3 + (len(signature) + 2) // 3))
    if not manifest or not signature or encoded_size > MAX_INDEX_BYTES:
        raise ValueError("Channel index exceeds Android size limit or is empty")


def encode(release, profile):
    if profile not in PROFILES:
        raise ValueError("Internal core profile is not publishable")
    manifest = bounded_index_file(release/"manifest.json")
    signature = bounded_index_file(release/"manifest.json.sig")
    validate_index_payload_size(manifest, signature)
    data = strict_json(manifest)
    tag = data.get("tag")
    prefix = "cores-" if profile=="baseline" else "core-experiments-"+profile+"--"
    if (data.get("profile")!=profile or not isinstance(tag, str) or not tag.startswith(prefix)
            or not re.fullmatch(r"[a-z0-9-]{1,160}",tag) or not signature):
        raise ValueError("Invalid channel index manifest")
    payload = (json.dumps({"manifest":base64.b64encode(manifest).decode(),
                           "signature":base64.b64encode(signature).decode()},separators=(",",":"))+"\n").encode()
    return payload

def git(*args, input=None):
    return subprocess.check_output(["git",*args],input=input).decode().strip()

def decode_index_envelope(payload):
    """Validate the client-facing envelope before using its byte identities."""
    if len(payload) > MAX_INDEX_BYTES or (isinstance(payload, str) and len(payload.encode("utf-8")) > MAX_INDEX_BYTES):
        raise ValueError("Channel index exceeds Android size limit")
    data = strict_json(payload)
    validate_index_structure(data)
    if not all(isinstance(data.get(field), str) and data[field] for field in ("manifest", "signature")):
        raise ValueError("Invalid channel index envelope")
    manifest = base64.b64decode(data["manifest"], validate=True)
    signature = base64.b64decode(data["signature"], validate=True)
    if not manifest or not signature:
        raise ValueError("Invalid channel index envelope")
    return manifest, signature


def verified_payload(payload, profile, public_key=Path("cores/signing-public.pem")):
    """Authenticate exact index bytes before trusting their tag or timestamp."""
    manifest, signature = decode_index_envelope(payload)
    with tempfile.TemporaryDirectory(prefix="core-index-verify-") as directory:
        root = Path(directory)
        (root / "manifest.json").write_bytes(manifest)
        (root / "manifest.json.sig").write_bytes(signature)
        subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(public_key),
                        "-signature", str(root / "manifest.json.sig"), str(root / "manifest.json")],
                       check=True, stdout=subprocess.DEVNULL)
    parsed = strict_json(manifest)
    created = validate_manifest_identity(parsed, profile)
    return parsed, created, manifest


def validate_manifest_identity(parsed, profile):
    if profile not in PROFILES:
        raise ValueError("Internal core profile is not publishable")
    tag = parsed.get("tag")
    prefix = "cores-" if profile == "baseline" else "core-experiments-" + profile + "--"
    if (type(parsed.get("version")) is not int or parsed["version"] != 1
            or parsed.get("profile") != profile
            or not isinstance(tag, str) or not tag.startswith(prefix)
            or not re.fullmatch(r"[a-z0-9-]{1,160}", tag)):
        raise ValueError("Invalid signed channel index identity")
    # The publisher emits UTC second-resolution timestamps. Parse instead
    # of comparing untrusted strings lexicographically.
    stamp = parsed.get("created")
    if not isinstance(stamp, str) or not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z", stamp):
        raise ValueError("Invalid signed channel index timestamp")
    return datetime.strptime(stamp, "%Y-%m-%dT%H:%M:%SZ")


def publish(release, profile):
    payload = encode(release, profile)
    incoming, incoming_created, incoming_manifest = verified_payload(payload, profile)
    validate_publishable_manifest(incoming, profile)
    ref = "refs/heads/core-index-"+profile
    rows = git("ls-remote","--heads","origin",ref).splitlines()
    if len(rows)>1:
        raise ValueError("Ambiguous channel index branch")
    old = rows[0].split()[0] if rows else ""
    if old:
        git("fetch","--no-tags","--depth=1","origin",ref)
        if git("rev-parse","FETCH_HEAD")!=old:
            raise ValueError("Channel index advanced concurrently")
        if not 0 < int(git("cat-file", "-s", old + ":index.json")) <= MAX_INDEX_BYTES:
            raise ValueError("Previous channel index exceeds Android size limit")
        previous = git("show", old + ":index.json")
        # A corrupt or unauthenticated predecessor is a manual-repair case,
        # not permission to discard rollback protection.
        prior, prior_created, prior_manifest = verified_payload(previous, profile)
        if prior["tag"] == incoming["tag"]:
            if prior_manifest != incoming_manifest:
                raise ValueError("Refusing to replace signed manifest under the same release tag")
            # Both signatures have been verified over the exact same manifest.
            # ECDSA re-signing can produce different bytes; preserve the existing
            # authenticated ref rather than creating a redundant promotion.
            return
        elif prior_created >= incoming_created:
            raise ValueError("Refusing to roll the channel index backward")
    blob = git("hash-object","-w","--stdin",input=payload)
    tree = git("mktree",input=f"100644 blob {blob}\tindex.json\n".encode())
    parent = ["-p",old] if old else []
    commit = git("-c","user.name=Ambient Core Release","-c","user.email=core-release@users.noreply.github.com",
                 "commit-tree",tree,*parent,"-m","Promote signed "+profile+" core channel")
    git("push","--force-with-lease="+ref+":"+old,"origin",commit+":"+ref)

if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("action",choices=["publish"])
    p.add_argument("--profile",choices=sorted(PROFILES),required=True)
    p.add_argument("--release",type=Path,required=True)
    args=p.parse_args()
    publish(args.release,args.profile)
