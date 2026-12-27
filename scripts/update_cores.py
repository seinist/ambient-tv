#!/usr/bin/env python3
"""Check or update only pinned emulator cores; no library or Maven changes."""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

from update_external_libraries import github_repo
from core_update_download import fetch_core_source as get_bytes, SourceDownloadBudget
from svp_dependency import apply_files
from core_build_policy import unique_catalog_object, validate_catalog, validate_update_ref
from core_update_build import CoreToolchainError, LOCAL_ABI, LOCAL_PROFILE, validate_core_builds
from core_update_preflight import (required_entrypoints, preflight_public_profiles,
                                   public_profiles, prepare_public_source, validate_checkout_links)

ROOT = Path(__file__).resolve().parents[1]


def cores_path() -> Path:
    return ROOT / "cores" / "cores.json"


def remote_head(repo: str, ref: str = "HEAD") -> str:
    # git ls-remote instead of the GitHub API: one call per core would exhaust the 60/h limit.
    validate_update_ref(ref)
    if not re.fullmatch(r"https://github\.com/[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*", repo, re.ASCII):
        raise ValueError("Invalid upstream repository")
    out = subprocess.run(["git", "ls-remote", "--exit-code", repo, ref], capture_output=True, text=True, timeout=120,
                         env={**os.environ, "GIT_TERMINAL_PROMPT": "0"})
    lines = [line.split() for line in out.stdout.splitlines() if line.strip()]
    sha = lines[0][0] if out.returncode == 0 and len(lines) == 1 and len(lines[0]) == 2 and lines[0][1] == ref else ""
    if not re.fullmatch(r"[0-9a-f]{40}", sha):
        raise RuntimeError(f"Could not resolve {ref} of {repo}: {out.stderr.strip() or 'no unique matching ref'}")
    return sha


def core_candidate_compatible(core: dict, revision: str) -> bool:
    """Check all reviewed source anchors before moving a public core pin.

    Only source text is fetched; never execute unreviewed upstream code.
    Native JIT candidates additionally run the exact production source
    patchers on a disposable checkout, without compiling or executing it.
    CI must still build and differentially test the resulting catalog pin.
    """
    from core_hotpath_patches import prepare_hotpaths, patched_sources, SUPPORTED
    from core_hotpath_remaining import PATCHES
    from core_build_policy import prepare_cmake, prepare_ndk
    from core_vulkan_frame_contract import CORE_SOURCES, VITAQUAKE2_GENERATED

    name = core["core"]
    if not re.fullmatch(r"[0-9a-f]{40}", revision):
        raise ValueError("Invalid candidate core revision")
    if name in {"citra2018", "yabause"}:
        try:
            preflight_jit_core(core, revision)
        except (ImportError, OSError, ValueError, subprocess.SubprocessError) as error:
            print(f"  MANUAL: {name} remains at {core['commit']}: JIT preflight failed for {revision} ({error}).")
            return False
        return True
    # Build-system recipes have their own coverage, independent of the
    # source hotpath registry. Snes9x2010 still has a threaded NDK recipe
    # even after its source-level hotpath patch was removed.
    ndk_recipes = {"mupen64plus_next_gles3", "snes9x2010", "noods", "parallel_n64", "mednafen_psx_hw"}
    cmake_recipes = {"swanstation", "melondsds", "flycast", "ppsspp", "dolphin", "panda3ds"}
    # Real catalog entries drive production dispatch, including future cores.
    # The named sets retain compatibility with legacy preflight fixtures.
    build_kind = core.get("build") or ("ndk" if name in ndk_recipes else
                                      "cmake" if name in cmake_recipes else None)
    build_recipe = build_kind is not None
    # The catalog's build entrypoint is part of every real core's contract.
    # An upstream branch may move or remove it even if the source patch still applies.
    if name not in SUPPORTED and not build_recipe and not core.get("build"):
        return True
    if name not in SUPPORTED:
        files = set()
    elif name in PATCHES:
        files = {path for path, _, _ in PATCHES[name]}
    elif name == "bsnes":
        files = {"bsnes/target-libretro/libretro.cpp", "bsnes/target-libretro/program.cpp", "libco/arm.c"}
    else:
        # Non-table graphics and fixed-state recipes share the production
        # linked-source inventory. Collect across every supported ABI.
        files = set().union(*(patched_sources(name, abi, "optimized")
                              for abi in core.get("abis", ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"))))
    files.update(CORE_SOURCES.get(name, ()))
    if name.startswith("vitaquake2"):
        files -= VITAQUAKE2_GENERATED
    if core.get("build"):
        files.update(required_entrypoints(core))
    if core.get("build") == "ndk":
        prefix = Path(core["jni"]) / "jni"
        if name != "boom3":  # Generated from the pinned upstream Makefile.common.
            files.add((prefix / "Android.mk").as_posix())
        # These reviewed Android recipes ship an Application.mk. Use the
        # actual catalog build root, including Gearcoleco's nested port.
        if name in {"prboom", "tyrquake", "vitaquake2", "pokemini", "freeintv", "openlara",
                    "virtualjaguar", "opera", "vecx", "o2em", "gearcoleco", "vitaquake2_rogue", "vitaquake2_xatrix", "vitaquake2_zaero"}:
            files.add((prefix / "Application.mk").as_posix())
        if name in {"vecx", "o2em", "gearcoleco"}:
            files.add((prefix.parent / "Makefile.common").as_posix())
    elif core.get("build") == "cmake":
        files.add((Path(core.get("jni", ".")) / "CMakeLists.txt").as_posix())
    # Match the actual optimized profile's additional build-system recipes.
    if name == "mupen64plus_next_gles3":
        files.update({"libretro/jni/Android.mk", "libretro-common/libco/amd64.c",
                      "mupen64plus-video-paraLLEl/rdp.cpp"})
    elif name == "snes9x2010":
        files.update({"jni/Android.mk", "build/Makefile.common"})
    elif name == "swanstation":
        files.add("CMakeLists.txt")
    elif name == "melondsds":
        files.update({"src/libretro/render/software.hpp", "src/libretro/CMakeLists.txt",
                      "cmake/ConfigureFeatures.cmake", "cmake/FetchDependencies.cmake"})
    elif name == "ppsspp":
        files.update({"libretro/LibretroVulkanPresentation.cpp", "libretro/LibretroVulkanPresentation.h",
                      "Common/Input/InputState.cpp", "GPU/Common/TextureDecoder.cpp", "CMakeLists.txt"})
    elif name == "dolphin":
        files.add("Externals/mbedtls/CMakeLists.txt")
    elif name == "panda3ds":
        files.add("CMakeLists.txt")
    upstream = github_repo(core["repo"])
    try:
        with tempfile.TemporaryDirectory(prefix="ambient-core-update-") as directory:
            root = Path(directory) / "optimized"
            root.mkdir()
            budget = SourceDownloadBudget()
            budget.stage(root, sorted(files), upstream, revision, get_bytes)
            if name == "mednafen_psx_hw":
                from core_hotpath_remaining import BEETLE_GPU_SOURCE, BEETLE_RASTER_HEADER, BEETLE_RASTER_INCLUDE
                if BEETLE_RASTER_INCLUDE in (root / BEETLE_GPU_SOURCE).read_text(encoding="utf-8"):
                    budget.stage(root, [BEETLE_RASTER_HEADER], upstream, revision, get_bytes)
            if core.get("build"):
                preflight_public_profiles(root, Path(directory) / "public", core)
            else:
                # Legacy callers without a catalog build recipe.
                if name in SUPPORTED:
                    prepare_hotpaths(root, name)
                if build_kind == "ndk":
                    prepare_ndk(root / core.get("jni", "."), name, "optimized")
                elif build_kind == "cmake":
                    prepare_cmake(root, name, "optimized")
    except (OSError, ValueError) as error:
        print(f"  MANUAL: {name} remains at {core['commit']}: candidate {revision} source preflight failed ({error}).")
        return False
    return True


def preflight_jit_core(core: dict, revision: str) -> None:
    from core_hotpath_patches import prepare_hotpaths, SUPPORTED
    from core_build_policy import prepare_cmake

    # Load only the requested JIT implementation. An integration branch may
    # not yet contain the other candidate's patcher; never advance a pin
    # without validating its own production recipe.
    name = core["core"]
    if name == "citra2018":
        from core_citra_arm64 import prepare
    elif name == "yabause":
        from core_yabause_arm64 import prepare
    else:
        raise ValueError(f"No native JIT preflight for {name}")

    github_repo(core["repo"])
    with tempfile.TemporaryDirectory(prefix="ambient-jit-update-") as directory:
        root = Path(directory)
        def run(*args):
            return subprocess.check_output(
                ["git", "-c", "core.hooksPath=/dev/null", "-C", str(root), *args],
                text=True, timeout=180, env={**os.environ, "GIT_TERMINAL_PROMPT": "0"}).strip()
        run("init", "-q")
        run("remote", "add", "origin", core["repo"])
        run("fetch", "--depth", "1", "origin", revision)
        run("checkout", "--detach", "FETCH_HEAD")
        if run("rev-parse", "HEAD") != revision:
            raise ValueError("Candidate checkout pin mismatch")
        validate_checkout_links(root, run("ls-files", "--stage", "-z"))
        # Check all public source recipes as well as the narrow JIT candidate.
        # The disposable checkout is reset between profiles; never execute
        # upstream build scripts or reuse the previously patched source tree.
        for profile in public_profiles(core):
            prepare_public_source(root, core, profile)
            run("reset", "--hard", revision)
            run("clean", "-fdx")
        if name in SUPPORTED:
            prepare_hotpaths(root, name)
        prepare(root)
        if core["core"] == "citra2018":
            prepare_cmake(root, "citra2018", "citra-arm64-jit")
        else:
            from core_build_policy import prepare_ndk, ndk_flags
            jni = root / core["jni"]
            prepare_ndk(jni, "yabause", "yabause-arm64-jit")
            ndk_flags(jni / "jni/Application.mk", "yabause-arm64-jit", core.get("cppflags", ""))


def cores_latest(cores: list[dict], withheld: dict[str, str] | None = None,
                 errors: dict[str, str] | None = None) -> dict[str, str]:
    # Resolve each explicit branch separately; shared same-branch variants
    # (VICE) keep one snapshot. Never collapse independently pinned variants.
    def source(c):
        return c["repo"], c.get("update_ref", "HEAD")
    sources = list(dict.fromkeys(source(c) for c in cores))
    def resolve(item):
        repo, ref = item
        try:
            return remote_head(repo) if ref == "HEAD" else remote_head(repo, ref)
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            print(f"  ERROR: {repo} {ref}: {error}; retaining existing pins.")
            return None
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        heads = dict(zip(sources, pool.map(resolve, sources)))
    failed = {item for item, head in heads.items() if head is None}
    if errors is not None:
        errors.update({c["core"]: "remote ref unavailable" for c in cores if source(c) in failed})
    pins = {}
    for c in cores:
        pins.setdefault(source(c), set()).add(c["commit"])
    for item, revisions in pins.items():
        if len(revisions) > 1:
            print(f"  MANUAL: {item[0]} {item[1]} has different pins; specify separate update_ref values.")
    candidates = [c for c in cores if source(c) not in failed and len(pins[source(c)]) == 1
                  and c["commit"] != heads[source(c)]]
    def preflight(c):
        try:
            return core_candidate_compatible(c, heads[source(c)])
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            print(f"  MANUAL: {c['core']}: preflight unavailable ({error}); retaining existing pin.")
            return False
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        compatible = list(pool.map(preflight, candidates))
    blocked = {source(c) for c, ok in zip(candidates, compatible) if not ok}
    if withheld is not None:
        for c in cores:
            if source(c) not in failed and c["commit"] != heads[source(c)] and (len(pins[source(c)]) > 1 or source(c) in blocked):
                withheld[c["core"]] = heads[source(c)]
    return {c["core"]: c["commit"] if source(c) in failed or len(pins[source(c)]) > 1 or source(c) in blocked
            else heads[source(c)] for c in cores}


def preflight_melonds_pair(core: dict, wrapper_revision: str, engine_revision: str) -> None:
    """Check both moving revisions against the actual candidate port.

    Fetch source text only; do not execute upstream CMake or build scripts.
    The existing CI native builds remain the publication gate.
    """
    from core_melonds_gles import (ENGINE_SOURCES, WRAPPER_SOURCES,
                                  prepare_engine_sources, prepare_core_wrapper_sources)
    from core_melonds_vulkan_wrapper import (NATIVE_WRAPPER_SOURCES, prepare_native_wrapper,
                                             NATIVE_ENGINE_SOURCES, prepare_native_engine)
    from core_melonds_vulkan import RASTER_SOURCES, preflight_raster_sources
    def prepare_wrapper(target):
        prepare_core_wrapper_sources(target)
        prepare_native_wrapper(target)
    def prepare_engine(target):
        preflight_raster_sources(target)
        prepare_engine_sources(target)
        prepare_native_engine(target)
    wrapper_sources = tuple(dict.fromkeys((*WRAPPER_SOURCES, *NATIVE_WRAPPER_SOURCES)))
    engine_sources = tuple(dict.fromkeys((*ENGINE_SOURCES, *NATIVE_ENGINE_SOURCES, *RASTER_SOURCES)))
    with tempfile.TemporaryDirectory(prefix="ambient-melonds-update-") as directory:
        root = Path(directory)
        budget = SourceDownloadBudget()
        for label, repo, revision, sources, prepare in (
                ("wrapper", core["repo"], wrapper_revision, wrapper_sources, prepare_wrapper),
                ("engine", core["melonds_engine"]["repo"], engine_revision, engine_sources, prepare_engine)):
            if not re.fullmatch(r"[0-9a-f]{40}", revision):
                raise ValueError("Invalid melonDS dependency candidate")
            upstream = github_repo(repo)
            target = root / label
            budget.stage(target, sources, upstream, revision, get_bytes)
            prepare(target)


def resolve_melonds_pair(core: dict, wrapper_revision: str):
    """Return candidate wrapper, engine and dependency status.

    Either both candidate revisions pass the paired source preflight, or
    neither is advanced. A remote failure must never silently select HEAD.
    """
    engine = core["melonds_engine"]
    old = core["commit"], engine["commit"]
    try:
        candidate = remote_head(engine["repo"], engine["update_ref"])
    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
        print(f"  ERROR: melondsds engine ref unavailable ({error}); retaining pair.")
        return old[0], old[1], "ERROR", None
    if (wrapper_revision, candidate) == old:
        return old[0], old[1], "CURRENT", candidate
    try:
        preflight_melonds_pair(core, wrapper_revision, candidate)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        print(f"  MANUAL: melondsds paired preflight failed ({error}); retaining pair.")
        return old[0], old[1], "BLOCKED", candidate
    return wrapper_revision, candidate, "UPDATE" if candidate != old[1] else "CURRENT", candidate


def audit_core_pins(entries: list[dict]) -> int:
    """Check pinned revisions, including unchanged pins and paired dependencies."""
    def audit(core):
        try:
            if not core_candidate_compatible(core, core["commit"]):
                return False
            if core["core"] == "melondsds":
                preflight_melonds_pair(core, core["commit"], core["melonds_engine"]["commit"])
            return True
        except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
            print(f"  ERROR: {core['core']}: pinned source audit failed ({error}).")
            return False

    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(audit, entries))
    print("Pinned Libretro core source audit:")
    for core, passed in zip(entries, results):
        profiles = ", ".join(public_profiles(core))
        print(f"  {core['core']:24} {core['commit']} [{'PASS' if passed else 'FAIL'}] ({profiles})")
        if core["core"] == "melondsds":
            print(f"    engine: {core['melonds_engine']['commit']} (paired)")
    failed = sum(not result for result in results)
    print(f"Summary: {len(results)-failed}/{len(results)} pinned source recipes passed; {failed} failed.")
    print("Source preflight only; no native build, device test or pin change performed.")
    return int(bool(failed))


def render_cores(data: dict, commits: dict[str, str], melonds_engine: str | None = None) -> bytes:
    data = json.loads(json.dumps(data))
    for core in data["cores"]:
        core["commit"] = commits.get(core["core"], core["commit"])
        if core["core"] == "melondsds" and melonds_engine is not None:
            core["melonds_engine"]["commit"] = melonds_engine
    return (json.dumps(data, indent=2, ensure_ascii=False) + "\n").encode()


def apply_validated_groups(path: Path, original: bytes, catalog: dict, selected: list[dict], latest: dict[str, str],
                           changed: list[str], engine_update: str | None, full: bool) -> tuple[list[str], list[str]]:
    """Build and pin one upstream source at a time; a failure retains only that source.

    Variants sharing a repository and ref move together, as does the melonDS
    wrapper/engine pair. Each success is written at once, so an interrupted
    run keeps everything that was already validated.
    """
    groups: dict[tuple[str, str], list[str]] = {}
    for core in selected:
        name = core["core"]
        if name in changed or (name == "melondsds" and engine_update is not None):
            groups.setdefault((core["repo"], core.get("update_ref", "HEAD")), []).append(name)
    updated, failed = [], []
    for names in groups.values():
        engine = engine_update if "melondsds" in names else None
        proposed = render_cores(catalog, {name: latest[name] for name in names}, engine)
        try:
            validate_core_builds(ROOT, json.loads(proposed), set(names), full=full)
        except CoreToolchainError:
            raise  # Affects every core; pins written so far remain valid.
        except (OSError, ValueError) as error:
            print(f"Native core validation failed; retaining {', '.join(names)}. {error}", file=sys.stderr)
            failed += names
            continue
        apply_files({path: proposed}, {path: original})
        original, catalog = proposed, json.loads(proposed)
        updated += [name for name in names if name in changed]
        if engine is not None:
            updated.append("melondsds.engine")
        print(f"  PINNED {', '.join(names)}", flush=True)
    return updated, failed


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check", action="store_true")
    mode.add_argument("--apply", action="store_true")
    mode.add_argument("--audit-pins", action="store_true", help="Audit current pinned source recipes without moving pins")
    parser.add_argument("--full", action="store_true",
                        help=f"With --apply: build every ABI and public profile, not only {LOCAL_ABI}/{LOCAL_PROFILE}")
    parser.add_argument("cores", nargs="?", default="", help="Optional comma-separated core IDs")
    args = parser.parse_args()
    if args.full and not args.apply:
        parser.error("--full requires --apply")
    path = cores_path()
    original = path.read_bytes()
    catalog = json.loads(original.decode("utf-8"), object_pairs_hook=unique_catalog_object)
    _, entries, all_ids = validate_catalog(catalog)
    ids = set(all_ids)
    requested = args.cores.split(",") if args.cores else list(ids)
    if len(set(requested)) != len(requested) or not set(requested) <= ids:
        parser.error("Unknown, empty or duplicate core ID")
    # Keep variants sharing one upstream ref on the same snapshot. Selecting
    # a VICE variant therefore also checks its sibling variants.
    sources = {(c["repo"], c.get("update_ref", "HEAD")) for c in entries if c["core"] in requested}
    selected = [c for c in entries if (c["repo"], c.get("update_ref", "HEAD")) in sources]
    if args.audit_pins:
        return audit_core_pins(selected)
    withheld = {}
    errors = {}
    latest = cores_latest(selected, withheld, errors)
    engine_update = None
    engine_status = None
    engine_candidate = None
    melonds = next((c for c in selected if c["core"] == "melondsds"), None)
    if melonds is not None:
        if "melondsds" in errors or "melondsds" in withheld:
            # Do not silently advance the engine against a stale wrapper
            # when the actual requested wrapper update was unavailable or
            # failed its production source preflight.
            engine_update = melonds["melonds_engine"]["commit"]
            engine_status = "ERROR" if "melondsds" in errors else "BLOCKED"
        else:
            old_wrapper = latest["melondsds"]
            wrapper, engine_update, engine_status, engine_candidate = resolve_melonds_pair(melonds, old_wrapper)
            latest["melondsds"] = wrapper
            if engine_status == "ERROR":
                errors["melondsds"] = "engine ref unavailable"
            elif engine_status == "BLOCKED":
                # Engine-only drift also blocks the dependency pair. Report
                # it in the same manual-review summary as wrapper drift.
                withheld["melondsds"] = old_wrapper
    changed = [c["core"] for c in selected if c["commit"] != latest[c["core"]]]
    engine_changed = melonds is not None and engine_update != melonds["melonds_engine"]["commit"]
    print("Managed Libretro cores:")
    for c in selected:
        name, old = c["core"], c["commit"]
        new = latest[name]
        status = "ERROR" if name in errors else "UPDATE" if old != new else "BLOCKED" if name in withheld else "CURRENT"
        print(f"  {name:24} {old} -> {withheld.get(name, new)} [{status}]")
    if melonds is not None:
        print(f"  {'melondsds.engine':24} {melonds['melonds_engine']['commit']} -> "
              f"{engine_candidate or engine_update} [{engine_status}]")
    print(f"Summary: {len(changed)} compatible core updates, {len(withheld)} blocked, "
          f"{len(errors)} unavailable, {len(selected)-len(changed)-len(withheld)-len(errors)} current.")
    if withheld:
        print("Manual review required (pins retained): " + ", ".join(sorted(withheld)))
    if args.apply:
        # Changed candidates passed the source preflight above. Audit the
        # revisions that would be retained, even when no upstream ref moved.
        retained = [
            {**core, "melonds_engine": {**core["melonds_engine"], "commit": engine_update}}
            if core["core"] == "melondsds" else core
            for core in selected if core["core"] not in changed
        ]
        if retained and audit_core_pins(retained):
            print("Retained core source audit failed; no pins were written.")
            return 1
    failed = []
    if (changed or engine_changed) and args.apply:
        updated, failed = apply_validated_groups(path, original, catalog, selected, latest,
                                                 changed, engine_update if engine_changed else None, args.full)
        if updated:
            print("Updated core pins: " + ", ".join(updated))
            if args.full:
                print("Review, commit and push to main for signed releases.")
            else:
                print(f"Only {LOCAL_ABI}/{LOCAL_PROFILE} was built locally. Open a pull request and merge it "
                      "after CI has passed every ABI and profile.")
        if failed:
            print("Native build failed (pins retained): " + ", ".join(failed))
    elif changed or engine_changed:
        print("Updates available. Apply with: ./build.sh cores-update" + (f" {args.cores}" if args.cores else ""))
    else:
        print("No compatible core pin updates to apply.")
    return 1 if errors or failed or engine_status == "ERROR" else 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        raise SystemExit(1)
