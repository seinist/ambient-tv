#!/usr/bin/env python3
"""Channel-aware release history; display metadata only."""
import argparse
import json
import re
import subprocess
from pathlib import Path
from urllib.parse import quote

CHANNELS = {
    "app": r"v[0-9][0-9A-Za-z._+-]*",
    "baseline": r"cores-[0-9]{8}-[0-9]+(?:-[0-9]+)?",
    "optimized": r"core-experiments-optimized--[0-9]{8}-[0-9]+-[0-9]+",
    "optimized-a57": r"core-experiments-optimized-a57--[0-9]{8}-[0-9]+-[0-9]+",
    "shaders": r"shader-packs-(?:[0-9]{8}-[0-9]+-[0-9]+|[0-9a-f]{40})",
    "languages": r"lang-packs-[0-9a-f]{12}",
}
PATHS = {
    "baseline": ["cores/", "scripts/core*", "scripts/check_elf_pages.py", "scripts/check_core_policy.sh", "scripts/native_core_candidates/", ".github/workflows/cores*.yml", "libretrodroid_wrapper/"],
    "shaders": ["shader_packs/", "third_party_assets/game_shaders/", "app/src/main/assets/games/slang/", "scripts/*shader*", "scripts/import_game_upscalers.py", "cores/signing-public.pem", ".github/workflows/game-shaders.yml"],
    "languages": ["localization/", "app/src/main/res/values/", "scripts/lang_packs.py", ".github/workflows/lang-packs.yml"],
}
PATHS["optimized"] = PATHS["baseline"]
PATHS["optimized-a57"] = PATHS["baseline"]


def channel(tag):
    return next((name for name, pattern in CHANNELS.items() if re.fullmatch(pattern, tag)), None)


def published(releases, kind, current):
    return sorted(
        (r for r in releases if not r.get("draft") and r.get("published_at")
         and channel(r["tag_name"]) == kind and r["tag_name"] != current),
        key=lambda r: (r["published_at"], r["tag_name"]), reverse=True)


def run(*args, check=True):
    return subprocess.run(args, check=check, text=True, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE)


def git(*args):
    return run("git", *args).stdout.strip()


def previous_ancestor(releases, kind, current, head):
    for release in published(releases, kind, current):
        tag = release["tag_name"]
        result = run("git", "rev-parse", "--verify", "refs/tags/" + tag + "^{commit}", check=False)
        if result.returncode:
            raise RuntimeError(f"Cannot resolve previous published release tag {tag}")
        sha = result.stdout.strip()
        status = run("git", "merge-base", "--is-ancestor", sha, head, check=False)
        if status.returncode == 0:
            return tag, sha
        if status.returncode != 1:
            raise RuntimeError(f"Cannot compare release {tag} with {head}")
    return None, None


def releases(repo):
    pages = json.loads(run("gh", "api", "--paginate", "--slurp",
                           f"repos/{repo}/releases?per_page=100").stdout)
    return [release for page in pages for release in page]


def make_notes(repo, kind, tag, head, summary, items):
    if channel(tag) != kind:
        raise ValueError(f"Tag {tag} does not match release channel {kind}")
    if not re.fullmatch(r"[0-9a-f]{40}", head):
        raise ValueError("Expected full build commit SHA")
    old, sha = previous_ancestor(items, kind, tag, head)
    lines = [summary, "", "## Changes since previous release", ""]
    if not old:
        lines.extend(["Initial release on this history; no earlier published ancestor.", "",
                      f"[Source revision](https://github.com/{repo}/commit/{head})"])
        return "\n".join(lines) + "\n"
    lines.append(f"Compared with [{old}](https://github.com/{repo}/releases/tag/{quote(old, safe='')}).")
    lines.append("")
    args = ["log", "--no-merges", "--format=%H%x09%s", f"{sha}..{head}"]
    if kind in PATHS:
        args += ["--", *PATHS[kind]]
    commits = git(*args).splitlines()
    for entry in commits[:80]:
        commit, subject = entry.split("\t", 1)
        subject = re.sub(r"[\x00-\x1f\x7f]", " ", subject)
        subject = re.sub(r"([\\\[\]<>*_\x60])", r"\\\1", subject)
        lines.append(f"- {subject} ([{commit[:7]}](https://github.com/{repo}/commit/{commit}))")
    if not commits:
        lines.append("- No matching repository commits; see the full comparison for context.")
    if len(commits) > 80:
        lines.append(f"- {len(commits)-80} additional matching commits in the full comparison.")
    lines.extend(["", f"[Full comparison](https://github.com/{repo}/compare/{quote(old, safe='')}...{head})"])
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", required=True)
    parser.add_argument("--channel", choices=CHANNELS, required=True)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--head", required=True)
    parser.add_argument("--summary", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.write_text(make_notes(args.repo, args.channel, args.tag, args.head,
                                      args.summary, releases(args.repo)), encoding="utf-8")


if __name__ == "__main__":
    main()
