"""Run the public core CI build and report before updating local pins.

By default only the LOCAL_PROFILE/LOCAL_ABI variant is built; pull-request CI
builds every other variant. Builds that already passed with an identical
fingerprint are skipped, and unchanged objects come from a private ccache.
"""
import contextlib
import fcntl
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from textwrap import dedent

from core_build_policy import plan
from core_release_incremental import fingerprint
from core_update_preflight import PUBLIC_PROFILES

LOCAL_PROFILE = "optimized"
LOCAL_ABI = "arm64-v8a"
CCACHE_MAX_SIZE = "20G"


class CoreToolchainError(ValueError):
    """The local build environment is unusable, so no core can be validated."""


def cache_root():
    base = os.environ.get("XDG_CACHE_HOME", "")
    return (Path(base) if os.path.isabs(base) else Path.home() / ".cache") / "ambient-tv-cores"


def ndk_for_ci(root):
    workflow = (root / ".github/workflows/cores.yml").read_text()
    versions = re.findall(r'^  NDK_VERSION: "([0-9.]+)"$', workflow, re.MULTILINE)
    if len(versions) != 1:
        raise CoreToolchainError("Cannot determine the NDK version used by core CI")
    version = versions[0]
    candidates = [Path(os.environ[key]) for key in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT")
                  if os.environ.get(key)]
    sdks = [Path(os.environ[key]) for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT")
            if os.environ.get(key)]
    properties = root / "local.properties"
    if properties.is_file():
        sdk = re.search(r"^sdk\.dir=(.+)$", properties.read_text(), re.MULTILINE)
        if sdk:
            sdks.append(Path(sdk[1].strip().replace(r"\ ", " ")))
    sdks.append(Path.home() / "Android/Sdk")
    candidates.extend(sdk / "ndk" / version for sdk in sdks)
    for ndk in candidates:
        metadata = ndk / "source.properties"
        if (ndk / "ndk-build").is_file() and metadata.is_file() and re.search(
                rf"^Pkg\.Revision\s*=\s*{re.escape(version)}\s*$", metadata.read_text(), re.MULTILINE):
            return ndk.resolve(), version
    raise CoreToolchainError(f"Android NDK {version} is required for core build validation (set ANDROID_NDK_HOME)")


def worker_script(workflow, step, end):
    # These are literal Bash blocks from the checked-in worker. Require the
    # named step and boundary so a workflow edit cannot silently skip validation.
    _, found, block = workflow.partition(f"      - name: {step}\n")
    _, run, block = block.partition("        run: |\n")
    script, stop, _ = block.partition(end)
    if not (found and run and stop and script.startswith("          set -euo pipefail\n")
            and all(line.startswith("          ") for line in script.splitlines() if line)):
        raise ValueError(f"Cannot read the CI core recipe for {step}")
    return dedent(script)


def run_worker(script, directory, env, label):
    log = directory / "worker.log"
    with log.open("wb") as stream:
        result = subprocess.run(["bash", "-c", script], cwd=directory, env=env,
                                stdout=stream, stderr=subprocess.STDOUT, check=False)
    if result.returncode:
        with log.open("rb") as stream:
            stream.seek(max(0, log.stat().st_size - 32768))
            tail = stream.read().decode(errors="replace").splitlines()[-30:]
        raise ValueError(f"{label} failed (exit {result.returncode}):\n" + "\n".join(tail))


@contextlib.contextmanager
def exclusive_cache(cache):
    """Build paths are fixed for ccache, so two updates must never share them."""
    cache.mkdir(parents=True, exist_ok=True)
    with (cache / "lock").open("w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise CoreToolchainError("Another cores-update is already building") from error
        yield


def build_jobs(catalog, core, full):
    abis = core.get("abis", catalog["abis"])
    if full:
        variants = [(profile, "") for profile in PUBLIC_PROFILES
                    if profile != "optimized-a57" or "arm64-v8a" in abis]
    else:
        variants = [(LOCAL_PROFILE, LOCAL_ABI if LOCAL_ABI in abis else abis[0])]
    return [job for profile, abi in variants
            for job in plan(catalog, "workflow_dispatch", "refs/heads/main", False,
                            cores=core["core"], abis=abi, profile=profile)["include"]]


def job_identity(job):
    return {key: job[key] for key in ("core", "abi", "profile", "commit")}


def already_passed(receipt, job):
    try:
        return json.loads(receipt.read_text())["job"] == job_identity(job)
    except (OSError, ValueError, KeyError, TypeError):
        return False  # Missing or damaged receipts only cost a rebuild.


def record_pass(receipt, job, report):
    receipt.parent.mkdir(parents=True, exist_ok=True)
    pending = receipt.with_suffix(".tmp")
    pending.write_text(json.dumps({"job": job_identity(job), "report": json.loads(report.read_text())}))
    os.replace(pending, receipt)


def build_environment(cache, ndk, version):
    env = {key: value for key, value in os.environ.items() if not key.startswith("CCACHE_")}
    ccache = shutil.which("ccache") or ""
    if not ccache:
        print("  ccache not found; compiling without a compiler cache.")
    return {**env, "NDK": str(ndk), "NDK_VERSION": version, "CORE_CCACHE": ccache,
            "CCACHE_DIR": str(cache / "ccache"), "CCACHE_COMPILERCHECK": "content",
            "CCACHE_MAXSIZE": CCACHE_MAX_SIZE}


def validate_core_builds(root, catalog, selected, full=False):
    ndk, version = ndk_for_ci(root)
    workflow = (root / ".github/workflows/cores-build-shard.yml").read_text()
    fetch = worker_script(workflow, "Fetch ${{ matrix.core }} at its pinned commit",
                          "      - name: Verify trusted training workflow provenance")
    build = worker_script(workflow, "Build and verify", '          if [[ -n "$CORE_FINGERPRINT" ]]; then')
    fields = {
        "ABI": "abi", "CORE": "core", "CORE_COMMIT": "commit", "BUILD_KIND": "build",
        "JNI": "jni", "ARGS": "args", "EXTRA_ENV": "env", "CPPFLAGS_EXTRA": "cppflags",
        "PROFILE": "profile", "CFLAGS_EXTRA": "cflags", "LDFLAGS_EXTRA": "ldflags",
        "MAKEVARS": "makevars",
    }
    cache = cache_root()
    built = reused = 0
    with exclusive_cache(cache):
        base_env = build_environment(cache, ndk, version)
        for core in catalog["cores"]:
            name = core["core"]
            if name not in selected:
                continue
            pending = []
            for job in build_jobs(catalog, core, full):
                receipt = cache / "passed" / f"{fingerprint(job, version, root)}.json"
                if already_passed(receipt, job):
                    print(f"  REUSED {name}/{job['abi']}/{job['profile']} (identical build already passed)", flush=True)
                    reused += 1
                else:
                    pending.append((job, receipt))
            if not pending:
                continue
            # A fixed path per variant keeps compiler command lines, and thus
            # ccache hits, stable between runs. Sources are always fresh.
            scratch = cache / "work" / name
            shutil.rmtree(scratch, ignore_errors=True)
            scratch.mkdir(parents=True)
            try:
                env = {**base_env, "CORE_REPO": pending[0][0]["repo"], "CORE_COMMIT": pending[0][0]["commit"]}
                print(f"  Fetching {name} at {env['CORE_COMMIT']} for native validation.", flush=True)
                run_worker(fetch, scratch, env, f"{name} source checkout")
                for index, (job, receipt) in enumerate(pending):
                    label = f"{name}/{job['abi']}/{job['profile']}"
                    print(f"  Building {label} …", flush=True)
                    work = scratch / f"{job['abi']}-{job['profile']}"
                    work.mkdir()
                    if index == len(pending) - 1:
                        (scratch / "src").rename(work / "src")
                    else:
                        shutil.copytree(scratch / "src", work / "src", symlinks=True)
                    (work / "scripts").symlink_to(root / "scripts", target_is_directory=True)
                    run_worker(build, work, {**env, "CCACHE_BASEDIR": str(work),
                                             **{key: job.get(field, "") for key, field in fields.items()}}, label)
                    report = work / "reports/build.json"
                    if not report.is_file():
                        raise ValueError(f"{label} did not produce the CI build report")
                    record_pass(receipt, job, report)
                    shutil.rmtree(work, ignore_errors=True)
                    built += 1
                    print(f"  PASS {label}", flush=True)
            finally:
                shutil.rmtree(scratch, ignore_errors=True)
    print(f"Native core validation: {built} CI build reports passed, {reused} reused.")
