"""Run a deterministic diagnostic fixture on a connected Android device.

Only user-provided, legally usable content and BIOS files are accepted.
Never install a core into the production app or modify its save data.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile
import uuid
from core_benchmark_fixture import (snapshot_tree, validate_output_location, verify_remote_tree,
                                    verify_remote_hashes, pull_verified_captures)
from core_benchmark_capture import (MAX_CAPTURE_BYTES, MAX_REPORT_BYTES, snapshot, snapshot_digest,
                                    parse_jit_counters, unique_object)

def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def fixture_identity(args, content, system, rom):
    files, directories = snapshot_tree(content)
    bios, bios_directories = snapshot_tree(system)
    name = rom.relative_to(content).as_posix()
    if name not in files:
        raise ValueError("ROM missing from fixture inventory")
    return {"content_sha256":files[name], "input_sha256":sha(args.input),
            "settings_sha256":sha(args.options), "runner_sha256":sha(args.runner),
            "runtime_sha256":sha(args.runtime) if args.runtime else None,
            "fixture_files":files, "fixture_directories":directories,
            "bios_files":bios, "bios_directories":bios_directories}

def publish_metadata(out, metadata):
    fd, temporary = tempfile.mkstemp(prefix=".metadata-", dir=out)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(metadata, stream, indent=2)
            stream.write("\n")
        os.replace(temporary, out/"metadata.json")
    finally:
        Path(temporary).unlink(missing_ok=True)


def run(args):
    report_bytes, report_digest = snapshot(args.report.parent, args.report.name, MAX_REPORT_BYTES)
    build = json.loads(report_bytes.decode('utf-8'), object_pairs_hook=unique_object)
    if not isinstance(build, dict):
        raise ValueError("Invalid build report")
    if sha(args.binary) != build["binary_sha256"]:
        raise ValueError("Core binary does not match verified build report")
    if args.training and build["profile"] != "pgo-generate":
        raise ValueError("Training requires pgo-generate")
    verify_output = getattr(args, "verify_output", False)
    export_state = getattr(args, "export_state", False)
    verify_rewind = getattr(args, "verify_rewind", False)
    rewind_budget = getattr(args, "rewind_budget_mib", 256)
    if type(rewind_budget) is not int or not 1 <= rewind_budget <= 1024:
        raise ValueError("Invalid rewind budget")
    state_input = getattr(args, "state_input", None)
    if (export_state or state_input or verify_rewind) and not verify_output:
        raise ValueError("State interchange requires correctness mode")
    if verify_output and args.training:
        raise ValueError("Correctness mode must not be used for PGO training")
    state_digest = sha(state_input) if state_input else None
    warmup = getattr(args, "warmup_frames", 0)
    if args.frames < 60 or args.frames > 1000000 or not 0 <= warmup <= args.frames - 60:
        raise ValueError("Invalid frame count or measurement window")
    content = args.content.resolve()
    rom = (content / args.rom).resolve()
    if not rom.is_relative_to(content) or not rom.is_file():
        raise ValueError("ROM must be inside fixture content directory")
    system = args.system.resolve()
    out = validate_output_location(args.output, content, system)
    if len(args.input.read_text().splitlines()) != args.frames:
        raise ValueError("Input must contain exactly one mask per frame")
    identity = fixture_identity(args, content, system, rom)
    # Resolve once: reconnects or a changed default ADB target must not mix devices.
    selection = ["adb", "-s", args.serial] if args.serial else ["adb"]
    serial = subprocess.run([*selection, "get-serialno"], check=True, text=True,
                            capture_output=True).stdout.strip()
    if not serial or serial == "unknown":
        raise ValueError("No unique ADB device")
    adb = ["adb", "-s", serial]
    def cmd(*items, capture=False, preserve_output=False):
        result = subprocess.run([*adb,*map(str,items)],check=True,text=True,capture_output=capture)
        return (result.stdout if preserve_output else result.stdout.strip()) if capture else None
    def shell(*items,capture=False):
        return cmd("shell",shlex.join(map(str,items)),capture=capture,
                   preserve_output=items[0] == "sha256sum")
    remote = "/data/local/tmp/ambient-core-"+uuid.uuid4().hex
    fingerprint = shell("getprop","ro.build.fingerprint",capture=True)
    actual_abi = shell("getprop","ro.product.cpu.abilist",capture=True).split(",")
    if not fingerprint or build["abi"] not in actual_abi:
        raise ValueError("Device cannot run selected ABI")
    out.mkdir(parents=True,exist_ok=False)
    try:
        shell("mkdir","-p",remote+"/save",remote+"/content",remote+"/system")
        for path,name in ((args.runner,"runner"),(args.binary,"core.so"),
                          (args.input,"input.txt"),(args.options,"options.txt")):
            cmd("push",path,remote+"/"+name)
        cmd("push",str(content)+"/.",remote+"/content")
        cmd("push",str(system)+"/.",remote+"/system")
        shell("chmod","700",remote+"/runner")
        staged = {"core.so": build["binary_sha256"], "runner": identity["runner_sha256"],
                  "input.txt": identity["input_sha256"], "options.txt": identity["settings_sha256"]}
        if args.runtime:
            cmd("push",args.runtime,remote+"/libc++_shared.so")
            staged["libc++_shared.so"] = identity["runtime_sha256"]
        verify_remote_hashes(shell, remote, staged)
        # Verify the actual transferred ROM, all sidecar tracks and BIOS files,
        # not just the host snapshot. Each argument is individually quoted.
        for folder, files, directories in (
                ("content", identity["fixture_files"], identity["fixture_directories"]),
                ("system", identity["bios_files"], identity["bios_directories"])):
            verify_remote_tree(shell, remote+"/"+folder, files, directories)
        prefix=remote+"/capture"
        extra=[]
        jit_diagnostics = verify_output and build["profile"] in {"citra-arm64-jit", "yabause-arm64-jit"}
        if verify_output:
            extra.append("AMBIENT_BENCHMARK_VERIFY_OUTPUT=1")
        if jit_diagnostics:
            extra.append("AMBIENT_JIT_DIAGNOSTICS="+remote+"/jit-counters.txt")
        if export_state:
            extra.append("AMBIENT_BENCHMARK_EXPORT_STATE=1")
        if verify_rewind:
            extra.extend(("AMBIENT_BENCHMARK_VERIFY_REWIND=1",
                          "AMBIENT_BENCHMARK_REWIND_BUDGET_MIB="+str(rewind_budget)))
        if state_input:
            cmd("push",state_input,remote+"/state.bin")
            verify_remote_hashes(shell, remote, {"state.bin": state_digest})
            extra.append("AMBIENT_BENCHMARK_STATE_INPUT="+remote+"/state.bin")
        shell("env",*extra,"AMBIENT_BENCHMARK_RENDERER="+getattr(args,"renderer","auto"),"LD_LIBRARY_PATH="+remote,"LLVM_PROFILE_FILE="+remote+"/training-%p-%m.profraw",
              remote+"/runner",remote+"/core.so",remote+"/content/"+str(rom.relative_to(content)),
              remote+"/system",remote+"/save",remote+"/input.txt",remote+"/options.txt",args.frames,prefix,warmup)
        limits = {"capture.csv": MAX_CAPTURE_BYTES, "capture-thermal.csv": MAX_CAPTURE_BYTES,
                  "capture-summary.json": MAX_REPORT_BYTES}
        if verify_output:
            limits["capture-output.json"] = MAX_REPORT_BYTES
        if export_state:
            limits["capture-state.bin"] = MAX_CAPTURE_BYTES
        if jit_diagnostics:
            limits["jit-counters.txt"] = MAX_REPORT_BYTES
        capture_inventory = pull_verified_captures(shell, cmd, remote, out, limits)
        if jit_diagnostics:
            counter_bytes, counter_digest = snapshot(out, "jit-counters.txt", MAX_REPORT_BYTES)
            if counter_digest != capture_inventory["jit-counters.txt"][1]:
                raise ValueError("JIT counter evidence changed after transfer")
            counters = parse_jit_counters(counter_bytes)
            (out/"jit-counters.json").write_text(json.dumps(counters)+"\n")
        if state_input and sha(state_input)!=state_digest:
            raise ValueError("Local interchange state changed during capture")
        if args.training:
            profiles=shell("sh","-c","find "+shlex.quote(remote)+" -maxdepth 1 -name 'training-*.profraw' -type f",capture=True)
            names=profiles.splitlines()
            if not names:
                raise ValueError("Instrumented core produced no profile data")
            for name in names:
                if not re.fullmatch(re.escape(remote)+r"/training-[A-Za-z0-9_.-]+\.profraw",name):
                    raise ValueError("Unexpected profile path")
                local=out/Path(name).name
                cmd("pull",name,local)
                if not local.stat().st_size:
                    raise ValueError("Empty profile data")
        if (cmd("get-serialno", capture=True) != serial or
                shell("getprop","ro.build.fingerprint",capture=True) != fingerprint or
                shell("getprop","ro.product.cpu.abilist",capture=True).split(",") != actual_abi):
            raise ValueError("Android device identity changed during capture")
        if (fixture_identity(args, content, system, rom) != identity or
                sha(args.binary) != build["binary_sha256"] or
                snapshot_digest(args.report.parent, args.report.name, MAX_REPORT_BYTES) != report_digest):
            raise ValueError("Local fixture or build changed during capture")
        metadata={"build":build,"device_fingerprint":fingerprint,"device_serial":serial,
                  "frames":args.frames,"warmup_frames":warmup,"measured_frames":args.frames-warmup,
                  "verify_output":verify_output,"verify_rewind":verify_rewind,
                  "state_input_sha256":state_digest,**identity}
        metadata["capture_sha256"] = {name: digest for name, (_, digest) in capture_inventory.items()}
        metadata["build_report_sha256"] = report_digest
    except BaseException as error:
        try:
            shell("rm","-rf",remote)
        except Exception as cleanup_error:
            error.add_note("Remote benchmark cleanup also failed: " + str(cleanup_error))
        raise
    else:
        shell("rm","-rf",remote)
    # Metadata is the completion record: publish it only after successful
    # transfer, local revalidation and remote cleanup.
    (out/"build.json").write_bytes(report_bytes)
    publish_metadata(out, metadata)

if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("runner","binary","report","content","system","input","options","output"):
        p.add_argument("--"+name,type=Path,required=True)
    p.add_argument("--runtime",type=Path,help="Matching NDK libc++_shared.so, when required")
    p.add_argument("--rom",required=True)
    p.add_argument("--serial")
    p.add_argument("--frames",type=int,required=True)
    p.add_argument("--warmup-frames",type=int,default=0,help="Exclude initial frames from workload counters")
    p.add_argument("--renderer",choices=("auto","gles","vulkan"),default="auto")
    p.add_argument("--training",action="store_true")
    p.add_argument("--verify-output",action="store_true")
    p.add_argument("--export-state",action="store_true")
    p.add_argument("--verify-rewind",action="store_true")
    p.add_argument("--rewind-budget-mib",type=int,default=256)
    p.add_argument("--state-input",type=Path)
    run(p.parse_args())
