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
    value = json.loads(raw, object_pairs_hook=unique_object, parse_constant=reject_constant)
    if not isinstance(value, dict):
        raise ValueError("Channel JSON must be an object")
    return value


def encode(release, profile):
    if profile not in PROFILES:
        raise ValueError("Internal core profile is not publishable")
    manifest = (release/"manifest.json").read_bytes()
    signature = (release/"manifest.json.sig").read_bytes()
    data = strict_json(manifest)
    tag = data.get("tag")
    prefix = "cores-" if profile=="baseline" else "core-experiments-"+profile+"--"
    if (data.get("profile")!=profile or not isinstance(tag, str) or not tag.startswith(prefix)
            or not re.fullmatch(r"[a-z0-9-]{1,160}",tag) or not signature):
        raise ValueError("Invalid channel index manifest")
    return (json.dumps({"manifest":base64.b64encode(manifest).decode(),
                        "signature":base64.b64encode(signature).decode()},separators=(",",":"))+"\n").encode()

def git(*args, input=None):
    return subprocess.check_output(["git",*args],input=input).decode().strip()

def verified_payload(payload, profile, public_key=Path("cores/signing-public.pem")):
    """Authenticate exact index bytes before trusting their tag or timestamp."""
    data = strict_json(payload)
    if not all(isinstance(data.get(field), str) and data[field] for field in ("manifest", "signature")):
        raise ValueError("Invalid channel index envelope")
    manifest = base64.b64decode(data["manifest"], validate=True)
    signature = base64.b64decode(data["signature"], validate=True)
    with tempfile.TemporaryDirectory(prefix="core-index-verify-") as directory:
        root = Path(directory)
        (root / "manifest.json").write_bytes(manifest)
        (root / "manifest.json.sig").write_bytes(signature)
        subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(public_key),
                        "-signature", str(root / "manifest.json.sig"), str(root / "manifest.json")],
                       check=True, stdout=subprocess.DEVNULL)
    parsed = strict_json(manifest)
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
    created = datetime.strptime(stamp, "%Y-%m-%dT%H:%M:%SZ")
    return parsed, created, manifest


def publish(release, profile):
    payload = encode(release, profile)
    incoming, incoming_created, incoming_manifest = verified_payload(payload, profile)
    ref = "refs/heads/core-index-"+profile
    rows = git("ls-remote","--heads","origin",ref).splitlines()
    if len(rows)>1:
        raise ValueError("Ambiguous channel index branch")
    old = rows[0].split()[0] if rows else ""
    if old:
        git("fetch","--no-tags","--depth=1","origin",ref)
        if git("rev-parse","FETCH_HEAD")!=old:
            raise ValueError("Channel index advanced concurrently")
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
