#!/usr/bin/env python3
"""One-command release from a local build (./build.sh full-release).

candidates  Module candidates (one per engine) from the signed Full APKs of this build,
            exactly as the GitHub "Build release" module candidates are made.
publish     Uploads the app release, the language packs and one release of every changed engine
            (modules-<date>-<run ID>, "Ambient TV Engines – <date>") as drafts, then lets the
            "Finalize full release" workflow sign the engines' catalog
            (CORES_SIGNING_KEY only exists on GitHub) and publish everything together.
            Nothing becomes public unless every part was uploaded, verified and signed.
            Re-running continues: existing drafts are completed, never duplicated.
reserve     Reserve the engine release provenance and tag using a GitHub run of this commit.
check       Used by the finalize workflow: the drafts it is about to publish are complete.
"""
import argparse
import datetime
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

import module_bundle  # noqa: E402
from module_bundle import BLOCKED_MODULES  # noqa: E402
APP_TAG = re.compile(r"v[0-9][0-9A-Za-z._+-]{0,63}")
LANG_RELEASE = re.compile(r"lang-packs-[0-9a-f]{12}")
SHA = re.compile(r"[0-9a-f]{40}")
FINALIZE_WORKFLOW = "finalize-release.yml"
RELEASE_ID_WORKFLOW = "release-id.yml"

# Network failures that a later attempt can fix; anything else (bad input, missing rights,
# verification errors) fails at once.
TRANSIENT = re.compile(
    r"HTTP (?:5\d\d|429)|rate limit|timed? ?out|timeout|connection (?:reset|refused|closed)|"
    r"could not resolve host|temporar(?:y|ily)|EOF|TLS handshake|unexpected end|broken pipe|"
    r"network is unreachable|502 Bad Gateway|503 Service|504 Gateway",
    re.IGNORECASE)


def is_transient(output: str) -> bool:
    return bool(TRANSIENT.search(output or ""))


def run(command, *, attempts=6, capture=True, sleep=time.sleep, runner=subprocess.run):
    """Runs a command, retrying network failures with a growing pause (5 s … 160 s)."""
    delay = 5
    for attempt in range(1, attempts + 1):
        result = runner(command, cwd=ROOT, text=True, capture_output=capture)
        if result.returncode == 0:
            return result.stdout if capture else ""
        output = (result.stderr or "") + (result.stdout or "") if capture else ""
        if attempt == attempts or (capture and not is_transient(output)):
            raise RuntimeError(f"{' '.join(map(str, command[:4]))} … failed: {output.strip()[-2000:]}")
        print(f"Network error, retry {attempt}/{attempts - 1} in {delay} s: {output.strip()[-300:]}", file=sys.stderr)
        sleep(delay)
        delay = min(delay * 2, 160)
    raise AssertionError("unreachable")


def gh_json(path, **kwargs):
    return json.loads(run(["gh", "api", path], **kwargs) or "null")


def releases(repo):
    """Every release including drafts (visible to an authenticated writer)."""
    found = {}
    for page in range(1, 21):
        rows = gh_json(f"repos/{repo}/releases?per_page=100&page={page}")
        for row in rows:
            found.setdefault(row["tag_name"], row)
        if len(rows) < 100:
            return found
    raise RuntimeError("Release history exceeds the bounded search")


def dispatch(repo, sha, workflow, inputs, *, sleep=time.sleep, now=None):
    """Starts a workflow on main and returns the ID of exactly that run."""
    now = now or (lambda: datetime.datetime.now(datetime.timezone.utc))
    started = now() - datetime.timedelta(seconds=30)
    known = {row["databaseId"] for row in recent_runs(repo, workflow)}
    command = ["gh", "workflow", "run", workflow, "--repo", repo, "--ref", "main"]
    for key, value in inputs.items():
        command += ["-f", f"{key}={value}"]
    run(command)
    for _ in range(60):
        fresh = [row for row in recent_runs(repo, workflow) if row["databaseId"] not in known
                 and datetime.datetime.fromisoformat(row["createdAt"].replace("Z", "+00:00")) >= started]
        ours = [row for row in fresh if row["headSha"] == sha]
        if ours:
            return str(min(ours, key=lambda row: row["databaseId"])["databaseId"])
        if fresh:
            # The run starts on the head of main: a merge since the build makes it another commit's run.
            raise SystemExit(f"main moved to {fresh[0]['headSha'][:9]} since this build ({sha[:9]}); "
                             "build again from the new main.")
        sleep(5)
    raise SystemExit(f"{workflow} did not start; run the command again.")


def recent_runs(repo, workflow):
    return json.loads(run(["gh", "run", "list", "--repo", repo, "--workflow", workflow, "--event", "workflow_dispatch",
                           "--limit", "20", "--json", "databaseId,createdAt,headSha"]))


def wait_for(repo, run_id):
    """The run's conclusion. Watching only reads: a dropped connection re-attaches instead of failing."""
    for _ in range(240):
        subprocess.run(["gh", "run", "watch", run_id, "--repo", repo, "--exit-status", "--interval", "15"], cwd=ROOT,
                       stdout=subprocess.DEVNULL if not sys.stdout.isatty() else None)
        state = gh_json(f"repos/{repo}/actions/runs/{run_id}")
        if state.get("status") == "completed":
            return state.get("conclusion")
        time.sleep(10)
    raise SystemExit(f"Run {run_id} is still running; check it on GitHub (drafts stay private until it succeeds).")


def reserve(args):
    """The release provenance: a GitHub run of this main commit, like a "Build release" run's ID.

    Local and GitHub-built modules so share one rising sequence (a later GitHub build is newer),
    and their engine releases look the same (modules-<date>-<run ID>)."""
    if not SHA.fullmatch(args.sha):
        raise SystemExit("Invalid commit")
    run_id = dispatch(args.repo, args.sha, RELEASE_ID_WORKFLOW, {"commit": args.sha})
    if wait_for(args.repo, run_id) != "success":
        raise SystemExit(f"Release ID run {run_id} failed: is {args.sha[:9]} still the head of main?")
    print(run_id)


# ---------------------------------------------------------------- module candidates

def module_included(module, full_apk):
    """True when the Full APK carries the module's engine (e.g. Spotify only with SPOTIFY_NATIVE=1)."""
    import package_system_modules as packages
    roots = packages.NATIVE_ROOTS.get(module) or {
        "monogram": ("libmonogram_mtproto.so",), "smarttube": ("libj2v8.so",)}[module]
    with zipfile.ZipFile(full_apk) as apk:
        names = set(apk.namelist())
    return all(f"lib/arm64-v8a/{root}" in names for root in roots)


def candidates(args):
    from prepare_native_module_release import MODULES
    full = args.full.resolve()
    apks = sorted(full.glob("ambient-tv-full-arm64-*.apk"))
    if len(apks) != 1:
        raise SystemExit("Expected exactly one signed arm64 Full APK")
    tools = ["--aapt2", str(args.aapt2), "--apksigner", str(args.apksigner)]
    summary = {"runId": args.run_id, "commit": args.sha, "bundleTag": module_bundle.bundle_tag(args.run_id),
               "modules": {}, "skipped": {}}
    for module in MODULES:
        if module in BLOCKED_MODULES:
            summary["skipped"][module] = BLOCKED_MODULES[module]
            continue
        if not module_included(module, apks[0]):
            summary["skipped"][module] = "not part of this build"
            continue
        print(f"\n==> Module candidate: {module}", flush=True)
        work = args.out / module
        source = work / "source"
        candidate = work / "candidate"
        # The corresponding source downloads pinned upstream archives: a failure may be the network.
        for attempt in range(1, 4):
            shutil.rmtree(source, ignore_errors=True)
            done = subprocess.run([sys.executable, "scripts/module_corresponding_source.py", "--module", module,
                                   "--sha", args.sha, "--output", str(source / "corresponding-source.tar.gz"),
                                   "--notices", str(source / "notices"), "--dist", str(full)], cwd=ROOT)
            if done.returncode == 0:
                break
            if attempt == 3:
                raise SystemExit(f"Corresponding source of {module} failed three times")
            print(f"Corresponding source of {module} failed, retry {attempt}/2 in {30 * attempt} s", file=sys.stderr)
            time.sleep(30 * attempt)
        subprocess.run([sys.executable, "scripts/prepare_native_module_release.py", "build", "--module", module,
                        "--run-id", args.run_id, "--sha", args.sha, "--output", str(candidate), "--dist", str(full),
                        *tools, "--notices", str(source / "notices"),
                        "--source", str(source / "corresponding-source.tar.gz")], cwd=ROOT, check=True)
        summary["modules"][module] = str(candidate.relative_to(args.out))
    # Asset-only modules (the Shadertoy presets): one "any" package from the checkout, like the
    # GitHub "System module packages" workflow; no APK, provenance or corresponding source.
    import package_system_modules as packages
    import system_module_version as module_version
    version = module_version.apk_stamp(apks)
    for module in packages.ASSET_ONLY_MODULES:
        print(f"\n==> Module candidate: {module}", flush=True)
        candidate = args.out / module / "candidate"
        shutil.rmtree(candidate, ignore_errors=True)
        candidate.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run([sys.executable, "scripts/package_system_modules.py", "--module", module,
                        "--tag", f"modules-{module}-v{version}", "--version", str(version),
                        "--output", str(candidate)], cwd=ROOT, check=True)
        summary["modules"][module] = str(candidate.relative_to(args.out))
    (args.out / "modules.json").write_text(json.dumps(summary, indent=2, sort_keys=True) + "\n")
    for module, reason in summary["skipped"].items():
        print(f"Module {module} left out: {reason}")


# ---------------------------------------------------------------- publishing

def asset_digest(path):
    import hashlib
    with path.open("rb") as stream:
        return "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest()


def sync_draft(repo, release, assets):
    """Completes an existing draft: removes foreign or differing files, uploads the missing ones."""
    wanted = {path.name: path for path in assets}
    present = {}
    for asset in release.get("assets", []):
        path = wanted.get(asset["name"])
        if (path is None or asset.get("state") != "uploaded" or asset.get("size") != path.stat().st_size
                or asset.get("digest") not in (None, asset_digest(path))):
            run(["gh", "api", "-X", "DELETE", f"repos/{repo}/releases/assets/{asset['id']}"])
        else:
            present[asset["name"]] = asset
    missing = [str(path) for name, path in sorted(wanted.items()) if name not in present]
    for path in missing:
        run(["gh", "release", "upload", release["tag_name"], path, "--repo", repo, "--clobber"])


def ensure_draft(repo, existing, tag, assets, create_args, sha):
    """True when the draft is ready; False when an earlier finalize run already published it."""
    release = existing.get(tag)
    if release is not None and not release["draft"]:
        if release.get("target_commitish") == sha:
            print(f"{tag} is already public from this build.")
            return False
        raise RuntimeError(f"{tag} is already published from another commit; build a new version.")
    if release is not None and release.get("target_commitish") != sha:
        raise RuntimeError(f"Draft {tag} belongs to another commit; delete it or build a new version.")
    if release is None:
        # Create small, upload large files one by one: a dropped upload repeats only that file.
        try:
            run(["gh", "release", "create", tag, "--repo", repo, "--draft", *create_args])
        except RuntimeError:
            # A create whose answer was lost may still have made the draft.
            if tag not in releases(repo):
                raise
        # The release list catches up with a new draft only after a few seconds.
        for delay in (0, 2, 4, 8, 16):
            time.sleep(delay)
            release = releases(repo).get(tag)
            if release is not None:
                break
        if release is None or not release["draft"] or release.get("target_commitish") != sha:
            raise RuntimeError(f"{tag} was not created as a draft of {sha[:9]}")
    sync_draft(repo, release, assets)
    return True


def verify_draft(repo, tag, sha, assets):
    run([sys.executable, "scripts/verify_release_draft.py", "--repo", repo, "--tag", tag, "--target", sha,
         *map(str, assets)])


def notes(repo, channel, tag, sha, summary, out):
    run([sys.executable, "scripts/release_notes.py", "--repo", repo, "--channel", channel, "--tag", tag,
         "--head", sha, "--summary", summary, "--output", str(out)])
    return out


def publish(args):
    base = args.dir.resolve()
    state = json.loads((base / "release.json").read_text())
    repo, sha, label = args.repo, state["commit"], state["label"]
    tag = "v" + label
    if not SHA.fullmatch(sha) or not APP_TAG.fullmatch(tag):
        raise SystemExit("Invalid release state")
    main_head = run(["git", "ls-remote", f"https://github.com/{repo}", "refs/heads/main"]).split()[0]
    if main_head != sha:
        raise SystemExit(f"main moved to {main_head[:9]} since this build ({sha[:9]}); "
                         "build again from the new main (modules must name the published commit).")
    existing = releases(repo)

    print(f"\n==> App release {tag} (draft)", flush=True)
    app_assets = sorted((base / "full").glob("ambient-tv-full-*.apk")) + [base / "full/update.json"]
    app_assets += sorted((base / "modular").glob("ambient-tv-modular-*.apk")) + [base / "modular/update-modular.json"]
    if (base / "moonlight-sources.tar.gz").is_file():
        app_assets.append(base / "moonlight-sources.tar.gz")
    if len([p for p in app_assets if p.suffix == ".apk"]) != 8 or any(not p.is_file() for p in app_assets):
        raise SystemExit("Expected 4 Full and 4 Modular APKs with both update manifests")
    # Hand-written English notes (docs/release-notes/<tag>.md) replace the generated commit list.
    written = ROOT / "docs/release-notes" / f"{tag}.md"
    app_notes = written if written.is_file() else notes(repo, "app", tag, sha, f"Ambient TV {label}",
                                                        base / "notes-app.md")
    create = ["--target", sha, "--title", f"Ambient TV {label}", "--notes-file", str(app_notes)]
    if "-" in label:
        create.append("--prerelease")
    if ensure_draft(repo, existing, tag, app_assets, create, sha):
        verify_draft(repo, tag, sha, app_assets)

    lang_dir = base / "lang-packs"
    lang_release = json.loads((lang_dir / "lang-packs.json").read_text())["release"]
    if not LANG_RELEASE.fullmatch(lang_release):
        raise SystemExit("Invalid language pack release")
    lang_assets = sorted(lang_dir.glob("*.zip")) + [lang_dir / "lang-packs.json"]
    lang_draft = ""
    if lang_release in existing and not existing[lang_release]["draft"]:
        print(f"\n==> {lang_release} is already public (same English texts); refreshed after publishing.")
    else:
        print(f"\n==> Language packs {lang_release} (draft)", flush=True)
        title = run(["bash", "scripts/release_titles.sh", lang_release,
                     datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")]).strip()
        summary = (f"Language packs for the texts of Ambient TV {label} and every later version with the same texts. "
                   "The app downloads them itself; they can also be installed from a file under Settings → Language.")
        if ensure_draft(repo, existing, lang_release, lang_assets,
                        ["--target", sha, "--title", title, "--latest=false",
                         "--notes-file", str(notes(repo, "languages", lang_release, sha, summary, base / "notes-lang.md"))], sha):
            verify_draft(repo, lang_release, sha, lang_assets)
        lang_draft = lang_release

    modules = json.loads((base / "modules/modules.json").read_text())
    if modules["commit"] != sha:
        raise SystemExit("Module candidates belong to another commit")
    changed = []
    for module, relative in sorted(modules["modules"].items()):
        candidate = base / "modules" / relative
        decision = run([sys.executable, "scripts/incremental_system_modules.py", "--repo", repo, "--module", module,
                        "--candidate", str(candidate / "manifest.json"),
                        "--public-key", "cores/signing-public.pem"]).strip()
        if decision == "unchanged":
            print(f"Engine {module}: unchanged, the published version stays.")
        elif decision == "publish":
            changed.append(candidate)
        else:
            raise SystemExit(f"Unexpected module decision for {module}: {decision}")
    engines = ""
    if changed:
        # One release for all changed engines, like the Retro Cores (module_bundle.py).
        engines_tag = modules.get("bundleTag") or module_bundle.bundle_tag(modules["runId"])
        bundle = base / "engines"
        shutil.rmtree(bundle, ignore_errors=True)
        names = module_bundle.build(bundle, engines_tag, changed)
        print(f"\n==> Engines {engines_tag}: {', '.join(names)} (draft)", flush=True)
        files = sorted(p for p in bundle.iterdir())
        (base / "notes-engines.md").write_text(module_bundle.notes(bundle, [modules["runId"]]))
        title = module_bundle.title(engines_tag)
        if ensure_draft(repo, existing, engines_tag, files,
                        ["--target", sha, "--title", title, "--latest=false",
                         "--notes-file", str(base / "notes-engines.md")], sha):
            verify_draft(repo, engines_tag, sha, files)
            engines = engines_tag

    print("\n==> Finalize on GitHub: sign module catalogs, then publish everything together", flush=True)
    run_id = dispatch(repo, sha, FINALIZE_WORKFLOW, {"app_tag": tag, "commit": sha, "engines": engines,
                                                     "lang_release": lang_draft})
    print(f"Finalize run: https://github.com/{repo}/actions/runs/{run_id}", flush=True)
    if wait_for(repo, run_id) != "success":
        raise SystemExit("Finalize failed: nothing new is public. Fix the cause, then ./build.sh full-release-publish.")
    if not lang_draft:
        print(f"\n==> Refreshing the public {lang_release}", flush=True)
        for path in lang_assets:
            run(["gh", "release", "upload", lang_release, str(path), "--repo", repo, "--clobber"])
    print(f"\nPublished: {tag}" + (f", {lang_draft}" if lang_draft else "") + (f", {engines}" if engines else ""))
    for module, reason in modules.get("skipped", {}).items():
        print(f"Not published: {module} ({reason})")


# ---------------------------------------------------------------- finalize checks (GitHub)

def check(args):
    """The finalize workflow's preflight: every named release targets the commit and is complete.

    A release of this commit that an earlier, interrupted run already published counts as done;
    the remaining drafts are written to --github-output for the signing and publishing steps."""
    if not SHA.fullmatch(args.commit) or not APP_TAG.fullmatch(args.app_tag):
        raise SystemExit("Invalid app tag or commit")
    if args.lang_release and not LANG_RELEASE.fullmatch(args.lang_release):
        raise SystemExit("Invalid language pack release")
    existing = releases(args.repo)
    def pending(tag):
        release = existing.get(tag)
        if release is None or release.get("target_commitish") != args.commit:
            raise SystemExit(f"{tag} is no release of {args.commit}")
        return release["draft"], {asset["name"] for asset in release["assets"] if asset.get("state") == "uploaded"}
    app_draft, app = pending(args.app_tag)
    if (len([n for n in app if n.startswith("ambient-tv-full-") and n.endswith(".apk")]) != 4 or
            len([n for n in app if n.startswith("ambient-tv-modular-") and n.endswith(".apk")]) != 4 or
            not {"update.json", "update-modular.json"} <= app):
        raise SystemExit("App release lacks APKs or update manifests")
    lang = ""
    if args.lang_release:
        lang_draft, files = pending(args.lang_release)
        if "lang-packs.json" not in files:
            raise SystemExit("Language pack release is incomplete")
        lang = args.lang_release if lang_draft else ""
    engines = ""
    if args.engines:
        if not module_bundle.is_bundle_tag(args.engines):
            raise SystemExit(f"{args.engines} is no engine release")
        engines_draft, files = pending(args.engines)
        blocked = [name for name in files for module in BLOCKED_MODULES if name.startswith(f"{module}--")]
        if blocked:
            raise SystemExit(f"{args.engines} holds engines that may not be published: {blocked}")
        if "manifest.json" not in files:
            raise SystemExit(f"Engine release {args.engines} is incomplete")
        if engines_draft:
            engines = args.engines
        elif "manifest.json.sig" not in files:
            raise SystemExit(f"Published engine release {args.engines} has no signature")
    if args.github_output:
        with open(args.github_output, "a") as out:
            out.write(f"engines={engines}\nlang_release={lang}\napp={'draft' if app_draft else 'published'}\n")
    print(f"Pending: {args.app_tag if app_draft else 'app already public'}, {lang or 'no language draft'}, "
          f"{engines or 'no engine draft'}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="action", required=True)
    cand = sub.add_parser("candidates")
    cand.add_argument("--full", type=Path, required=True)
    cand.add_argument("--out", type=Path, required=True)
    cand.add_argument("--sha", required=True)
    cand.add_argument("--run-id", required=True)
    cand.add_argument("--aapt2", type=Path, required=True)
    cand.add_argument("--apksigner", type=Path, required=True)
    res = sub.add_parser("reserve")
    res.add_argument("--repo", required=True)
    res.add_argument("--sha", required=True)
    pub = sub.add_parser("publish")
    pub.add_argument("--dir", type=Path, required=True)
    pub.add_argument("--repo", required=True)
    chk = sub.add_parser("check")
    chk.add_argument("--repo", required=True)
    chk.add_argument("--app-tag", required=True)
    chk.add_argument("--commit", required=True)
    chk.add_argument("--engines", default="")
    chk.add_argument("--lang-release", default="")
    chk.add_argument("--github-output", default="")
    args = parser.parse_args()
    {"candidates": candidates, "reserve": reserve, "publish": publish, "check": check}[args.action](args)


if __name__ == "__main__":
    main()
