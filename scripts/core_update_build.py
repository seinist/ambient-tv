"""Run the public core CI build and report before updating local pins."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from textwrap import dedent

from core_build_policy import plan
from core_update_preflight import PUBLIC_PROFILES


def ndk_for_ci(root):
    workflow = (root / ".github/workflows/cores.yml").read_text()
    versions = re.findall(r'^  NDK_VERSION: "([0-9.]+)"$', workflow, re.MULTILINE)
    if len(versions) != 1:
        raise ValueError("Cannot determine the NDK version used by core CI")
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
    raise ValueError(f"Android NDK {version} is required for core build validation (set ANDROID_NDK_HOME)")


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


def validate_core_builds(root, catalog, selected):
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
    checked = 0
    for core in catalog["cores"]:
        name = core["core"]
        if name not in selected:
            continue
        abis = core.get("abis", catalog["abis"])
        jobs = [job for profile in PUBLIC_PROFILES
                if profile != "optimized-a57" or "arm64-v8a" in abis
                for job in plan(catalog, "workflow_dispatch", "refs/heads/main", False,
                                cores=name, profile=profile)["include"]]
        with tempfile.TemporaryDirectory(prefix=f"ambient-core-build-{name}-") as temporary:
            scratch = Path(temporary)
            env = {**os.environ, "NDK": str(ndk), "NDK_VERSION": version, "CORE_CCACHE": "",
                   "CORE_REPO": jobs[0]["repo"], "CORE_COMMIT": jobs[0]["commit"]}
            print(f"  Fetching {name} at {env['CORE_COMMIT']} for native validation.", flush=True)
            run_worker(fetch, scratch, env, f"{name} source checkout")
            for job in jobs:
                label = f"{name}/{job['abi']}/{job['profile']}"
                print(f"  Building {label} …", flush=True)
                with tempfile.TemporaryDirectory(dir=scratch) as work:
                    work = Path(work)
                    shutil.copytree(scratch / "src", work / "src", symlinks=True)
                    (work / "scripts").symlink_to(root / "scripts", target_is_directory=True)
                    run_worker(build, work, {**env, **{key: job.get(field, "") for key, field in fields.items()}}, label)
                    if not (work / "reports/build.json").is_file():
                        raise ValueError(f"{label} did not produce the CI build report")
                checked += 1
                print(f"  PASS {label}", flush=True)
    print(f"Native core validation: {checked} CI build reports passed.")
