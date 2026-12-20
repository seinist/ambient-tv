#!/usr/bin/env python3
"""Check the signed catalogue's structure and the complete upstream inventory snapshot offline."""
import json
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
CAT = json.loads((ROOT / "app/src/main/assets/libretro-content.json").read_text())
INVENTORY = json.loads((ROOT / "docs/LIBRETRO_CONTENT_INVENTORY.json").read_text())
DIGEST = re.compile(r"[0-9a-f]{64}")
ID = re.compile(r"[a-z0-9][a-z0-9-]{0,79}")
FORBIDDEN = {"so", "dll", "apk", "dex", "sh", "bat", "cmd", "com"}
MAX_ARCHIVE = 512 * 1024**2
MAX_EXPANDED = 2 * 1024**3


def safe_path(name):
    parts = name.split("/")
    return 0 < len(name.encode()) <= 4096 and len(parts) <= 64 and all(
        p and p.strip() and not p.startswith(".")
        and not any(ord(c) < 32 or c in '\\:*?"<>|' for c in p) for p in parts
    )


def graph(paths):
    nodes = {}
    files = set()
    for path in paths:
        assert safe_path(path), f"Invalid path: {path}"
        parts = path.split("/")
        for i in range(len(parts)):
            spelling = "/".join(parts[: i + 1])
            key = spelling.casefold()
            assert nodes.setdefault(key, spelling) == spelling, f"Case collision: {path}"
            if i < len(parts) - 1:
                assert key not in files, f"File is a directory: {path}"
        key = path.casefold()
        assert key not in files and not any(x.startswith(key + "/") for x in nodes), f"Path collision: {path}"
        files.add(key)


def main():
    assert CAT["schema"] == 1 and CAT["revision"] > 0
    packages = CAT["packages"]
    by_id = {p["id"]: p for p in packages}
    assert len(by_id) == len(packages) <= 4096
    for p in packages:
        assert ID.fullmatch(p["id"]) and 0 < len(p["title"]) <= 160
        uri = urlsplit(p["url"])
        assert uri.scheme == "https" and uri.netloc == "buildbot.libretro.com" and not uri.query and not uri.fragment
        path = unquote(uri.path)
        assert path.startswith(("/assets/cores/", "/assets/system/")) and safe_path(path[1:])
        assert DIGEST.fullmatch(p["sha256"]) and 0 < p["bytes"] <= MAX_ARCHIVE
        assert p["license"] and urlsplit(p["licenseUrl"]).scheme == "https"
        assert p["cores"] and len(p["cores"]) == len(set(p["cores"]))
        members = p["files"]
        assert 0 < len(members) <= 4096
        graph([m["member"] for m in members]); graph([m["path"] for m in members])
        assert sum(m["bytes"] for m in members) <= MAX_EXPANDED
        for m in members:
            assert 0 <= m["bytes"] <= MAX_EXPANDED and DIGEST.fullmatch(m["sha256"])
            ext = m["path"].split(".")[-1].lower()
            assert ext not in FORBIDDEN and (ext != "exe" or (p["system"] == "cavestory" and m["path"].split("/")[-1].lower() == "doukutsu.exe"))
        assert p["kind"] in {"playable", "support"} and p["archive"] in {"raw", "zip"}
        if p["kind"] == "playable":
            assert p["launch"] in [m["path"] for m in members]
        else:
            assert p.get("launch") is None
        if p["archive"] == "raw":
            assert len(members) == 1 and members[0]["bytes"] == p["bytes"] and members[0]["sha256"] == p["sha256"]
        def visit(id_, stack):
            assert id_ not in stack and len(stack) < 32, "Dependency cycle"
            deps = by_id[id_].get("dependencies", [])
            assert len(deps) == len(set(deps))
            for dep in deps:
                visit(dep, stack + [id_])
        visit(p["id"], [])

    entries = INVENTORY["entries"]
    assert len(entries) >= 500
    assert len({e["url"] for e in entries}) == len(entries)
    offered = {e["id"]: e for e in entries if e["status"] == "offered"}
    assert set(offered) == set(by_id)
    for id_, e in offered.items():
        assert by_id[id_]["url"] == e["url"]
        assert by_id[id_]["system"] in e["systems"]
    print(f"Verified catalogue: {len(packages)} package records, {len(entries)} upstream entries reconciled")


if __name__ == "__main__":
    main()
