"""Publish the already-signed complete release manifest as one atomic Git ref."""
import argparse
import base64
import json
from pathlib import Path
import re
import subprocess

# Public release channels only. JIT/PGO/renderer candidates remain artifacts.
PROFILES = {"baseline", "optimized", "optimized-a57"}

def encode(release, profile):
    if profile not in PROFILES:
        raise ValueError("Internal core profile is not publishable")
    manifest = (release/"manifest.json").read_bytes()
    signature = (release/"manifest.json.sig").read_bytes()
    data = json.loads(manifest)
    tag = data["tag"]
    prefix = "cores-" if profile=="baseline" else "core-experiments-"+profile+"--"
    if (data.get("profile")!=profile or not tag.startswith(prefix)
            or not re.fullmatch(r"[a-z0-9-]{1,160}",tag) or not signature):
        raise ValueError("Invalid channel index manifest")
    return (json.dumps({"manifest":base64.b64encode(manifest).decode(),
                        "signature":base64.b64encode(signature).decode()},separators=(",",":"))+"\n").encode()

def git(*args, input=None):
    return subprocess.check_output(["git",*args],input=input).decode().strip()

def publish(release, profile):
    payload = encode(release, profile)
    subprocess.run(["openssl","dgst","-sha256","-verify","cores/signing-public.pem",
                    "-signature",str(release/"manifest.json.sig"),str(release/"manifest.json")],check=True)
    ref = "refs/heads/core-index-"+profile
    rows = git("ls-remote","--heads","origin",ref).splitlines()
    if len(rows)>1:
        raise ValueError("Ambiguous channel index branch")
    old = rows[0].split()[0] if rows else ""
    if old:
        git("fetch","--no-tags","--depth=1","origin",ref)
        if git("rev-parse","FETCH_HEAD")!=old:
            raise ValueError("Channel index advanced concurrently")
        previous=json.loads(git("show",old+":index.json"))
        prior=json.loads(base64.b64decode(previous["manifest"]))
        incoming=json.loads((release/"manifest.json").read_bytes())
        if prior.get("profile")!=profile or (prior["tag"]!=incoming["tag"] and prior.get("created","")>=incoming.get("created","")):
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
