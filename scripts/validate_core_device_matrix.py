#!/usr/bin/env python3
"""Validate actual signed-candidate build artifacts against local Android fixtures.
No content, BIOS or save state is published. A failure is never treated as a skip.
"""
import argparse
import json
import os
import hashlib
import re
from pathlib import Path
import subprocess
from types import SimpleNamespace
from core_build_policy import validate_catalog
from benchmark_core_matrix import matrix
from run_core_benchmark import sha
from core_benchmark_fixture import snapshot_tree, validate_output_location

ROOT=Path(__file__).resolve().parents[1]
JITS={"citra2018":"citra-arm64-jit","yabause":"yabause-arm64-jit"}


def selection(catalog, abi, cores="", include_jit=False):
    abis, entries, ids=validate_catalog(catalog)
    if abi not in abis:
        raise ValueError("Unknown validation ABI")
    eligible={c["core"]:c for c in entries if abi in c.get("abis",abis)}
    requested=cores.split(",") if cores else sorted(eligible)
    if not requested or len(set(requested))!=len(requested) or not set(requested)<=eligible.keys():
        raise ValueError("Unknown, duplicate or unsupported validation core")
    result={}
    for core in requested:
        profiles=["baseline","optimized"]
        if abi=="arm64-v8a":
            profiles.append("optimized-a57")
            if include_jit and core in JITS:
                profiles.append(JITS[core])
        result[core]=profiles
    return result


def artifact_name(core, abi, profile):
    return ("core" if profile=="baseline" else "candidate-"+profile)+"-"+core+"-"+abi


def fixture_for(args, core, profiles, entry):
    directory=(args.fixture_root/core).resolve()
    if directory.parent!=args.fixture_root.resolve() or not directory.is_dir():
        raise ValueError("Missing or unsafe local core fixture")
    config=json.loads((directory/"fixture.json").read_text())
    # Do not let fixture JSON replace trusted candidate paths or the runner.
    out={key:config[key] for key in ("rom","frames","warmup_frames","renderer",
          "verify_states","verify_rewind","rewind_budget_mib") if key in config}
    for key in ("content","system","input","options"):
        path=(directory/config[key]).resolve()
        if not path.is_relative_to(directory) or not path.exists():
            raise ValueError("Fixture path escapes the core's local directory")
        out[key]=str(path)
    for check in ("verify_states","verify_rewind"):
        if type(config.get(check)) is not bool:
            raise ValueError("Fixture must explicitly declare "+check)
    if not config["verify_states"] or not config["verify_rewind"]:
        reason=config.get("state_validation_limitation")
        if not isinstance(reason,str) or not reason.strip():
            raise ValueError("Unsupported state/rewind validation needs an explicit reason")
    out.update(verify_output=True,require_video_hash=True,runner=str(args.runner.resolve()),
               required_profiles=profiles,profiles={})
    if args.runtime:
        out["runtime"]=str(args.runtime.resolve())
    for profile in profiles:
        folder=args.artifacts/artifact_name(core,args.abi,profile)
        binary=folder/(core+"_libretro_android.so")
        report=folder/"build.json"
        identity=json.loads(report.read_text())
        if any(identity.get(key)!=value for key,value in
               dict(core=core,abi=args.abi,profile=profile,commit=entry["commit"],ndk=args.ndk).items()):
            raise ValueError("Unexpected core build identity")
        if sha(binary)!=identity.get("binary_sha256"):
            raise ValueError("Candidate binary digest mismatch")
        out["profiles"][profile]={"binary":str(binary.resolve()),"report":str(report.resolve())}
    return out,config.get("state_validation_limitation")


def validate(args):
    catalog=json.loads(args.catalog.read_text())
    targets=selection(catalog,args.abi,args.cores,args.include_jit)
    entries={c["core"]:c for c in catalog["cores"]}
    validate_output_location(args.output, args.fixture_root).mkdir(parents=True,exist_ok=False)
    adb=["adb"]+(["-s",args.serial] if args.serial else [])
    serial=subprocess.check_output([*adb,"get-serialno"],text=True).strip()
    if not serial or serial=="unknown":
        raise ValueError("No unique connected Android device")
    expected_page = getattr(args, "expected_page_size", None)
    if expected_page is not None:
        from core_device_target import select_target
        select_target(args.abi, expected_page, serial)
    result={"abi":args.abi,"requested_cores":list(targets),"results":{}}
    if expected_page is not None:
        result["expected_page_size"] = expected_page
    # Validate independently so a broken core cannot hide the remaining results.
    for core,profiles in targets.items():
        try:
            config,limitation=fixture_for(args,core,profiles,entries[core])
            # Generated fixtures contain trusted local paths; keep them separate
            # from uploaded reports. They contain no actual content bytes.
            fixture=args.output/(core+"-fixture.json")
            fixture.write_text(json.dumps(config))
            matrix(SimpleNamespace(fixture=fixture,output=args.output/core,
                                   serial=serial,rounds=args.rounds,cooldown=args.cooldown))
            report=json.loads((args.output/core/"comparison.json").read_text())
            if expected_page is not None and report.get("page_size") != expected_page:
                raise ValueError("Measured Android page size differs from requested target")
            if report.get("correctness_verified") is not True:
                raise ValueError("No functional output proof")
            from core_device_qualification import validate_capture_receipts
            validate_capture_receipts(report, profiles)
            if config["verify_states"] and ("state_interchange" not in report or "reverse_state_interchange" not in report):
                raise ValueError("Missing bidirectional state proof")
            if config["verify_rewind"] and any(p.get("rewind_checked",0)<4
                    for p in report["output_correctness"].values()):
                raise ValueError("Missing rewind proof")
            # Preserve identity evidence without exporting local filenames,
            # serial numbers or arbitrary fixture metadata in a CI artifact.
            fixture_record=report.pop("fixture",{})
            report["fixture_sha256"]=hashlib.sha256(
                json.dumps(fixture_record,sort_keys=True,separators=(",",":")).encode()).hexdigest()
            report["app_fixture_sha256"] = app_fixture_digest(fixture_record["files"], fixture_record["bios"], report["identity"], fixture_record["device_serial"], fixture_record["directories"], fixture_record["bios_directories"])
            result["results"][core]={"status":"pass","profiles":profiles,
                "state_validation": "verified" if config["verify_states"] and config["verify_rewind"] else "limited",
                "state_validation_limitation":limitation,"comparison":report}
        except Exception as error:
            print(f"{core}: {type(error).__name__}: {error}",flush=True)
            result["results"][core]={"status":"failed","profiles":profiles,"error":type(error).__name__}
        finally:
            # Generated local paths and captured state bytes are not retained
            # in the publishable summary.
            (args.output/(core+"-fixture.json")).unlink(missing_ok=True)
            (args.output/"summary.json").write_text(json.dumps(result,indent=2)+"\n")
    result["complete"]=all(r["status"]=="pass" for r in result["results"].values())
    result["full_state_coverage"]=result["complete"] and all(r.get("state_validation")=="verified"
                                                            for r in result["results"].values())
    (args.output/"summary.json").write_text(json.dumps(result,indent=2)+"\n")
    return 0 if result["complete"] else 1


def app_fixture_digest(files, bios, identity, serial, directories=(), bios_directories=()):
    value = {"files":files,"bios":bios,"directories":list(directories),"bios_directories":list(bios_directories),"content_sha256":identity["content_sha256"],
             "input_sha256":identity["input_sha256"],"settings_sha256":identity["settings_sha256"],
             "device_serial":serial}
    return hashlib.sha256(json.dumps(value,sort_keys=True,separators=(",",":")).encode()).hexdigest()


def parse_app_process_evidence(stdout, binary_sha, renderer, comparison):
    """Use only the final successful instrumentation result, not live status logs."""
    lines = stdout.splitlines()
    success = "INSTRUMENTATION_RESULT: stream=CORE APP PROCESS AUDIT PASSED"
    ends = [i for i, line in enumerate(lines) if line.startswith("INSTRUMENTATION_CODE:")]
    starts = [i for i, line in enumerate(lines) if line == success]
    if (len(starts) != 1 or len(ends) != 1 or starts[0] >= ends[0]
            or lines[ends[0]] != "INSTRUMENTATION_CODE: -1"
            or any(line.strip() for line in lines[ends[0] + 1:])
            or any("FAIL:" in line for line in lines)):
        raise ValueError("Missing successful final app instrumentation result")
    # log() publishes a live status and repeats it in the final result.
    # Require exactly one final proof and reject conflicting live copies.
    final = lines[starts[0] + 1:ends[0]]
    candidates = [line for line in final if "CORE APP EVIDENCE" in line]
    if len(candidates) != 1:
        raise ValueError("Missing or ambiguous final app-process evidence")
    evidence = candidates[0]
    for line in lines[:starts[0]]:
        if "CORE APP EVIDENCE" in line and line not in (
                evidence, "INSTRUMENTATION_STATUS: stream=" + evidence):
            raise ValueError("Conflicting live app-process evidence")
    pattern = (r"CORE APP EVIDENCE sha=" + re.escape(binary_sha)
               + r" page_size=([0-9]+) renderer=" + re.escape(renderer)
               + r" frames=([0-9]+) rewind=true state=true input_frames=([0-9]+)"
               + r" audio_frames=([0-9]+) nonzero_audio_frames=([0-9]+)")
    match = re.fullmatch(pattern, evidence)
    if not match:
        raise ValueError("Malformed final app-process evidence")
    page, frames, inputs, audio, nonzero = map(int, match.groups())
    if (page != comparison["page_size"] or frames < 10
            or inputs != comparison["warmup_frames"] + comparison["measured_frames"]
            or not 0 < nonzero <= audio):
        raise ValueError("Incompatible final app-process evidence")
    return dict(page_size=page, frames=frames, input_frames=inputs,
                audio_frames=audio, nonzero_audio_frames=nonzero)


def validate_app_process(args):
    """Run the same tested JIT binary in the isolated app UID and bind its proof."""
    summary_path = args.output / "summary.json"
    from core_device_qualification import read_json
    summary = read_json(summary_path)
    if summary.get("abi") != args.abi or summary.get("complete") is not True:
        raise ValueError("Incomplete shell-runner validation")
    if summary.get("source_sha") != os.environ.get("GITHUB_SHA"):
        raise ValueError("App validation source mismatch")
    serial = args.serial
    if not serial:
        raise ValueError("Explicit Android device required")
    app = ROOT/"app/build/outputs/apk/coreAudit"/f"app-{args.abi}-coreAudit.apk"
    test = ROOT/"app/build/outputs/apk/androidTest/coreAudit/app-coreAudit-androidTest.apk"
    apk_sha, test_sha = sha(app), sha(test)
    app_evidence = {}
    for core, record in summary["results"].items():
        profile = JITS.get(core)
        if profile not in record["profiles"]:
            continue
        comparison = record["comparison"]
        binary = args.artifacts/artifact_name(core,args.abi,profile)/(core+"_libretro_android.so")
        binary_sha = comparison["profiles"][profile]["binary_sha256"]
        if sha(binary) != binary_sha:
            raise ValueError("App test candidate differs from measured binary")
        directory = (args.fixture_root/core).resolve()
        if directory.parent != args.fixture_root.resolve():
            raise ValueError("Unsafe fixture directory")
        config = json.loads((directory/"fixture.json").read_text())
        paths = {}
        for key in ("content","system","input","options"):
            path = (directory/config[key]).resolve()
            if not path.is_relative_to(directory) or not path.exists():
                raise ValueError("Unsafe app fixture path")
            paths[key] = str(path)
        renderer = config.get("renderer","auto")
        def fixture_digest():
            content, bios = Path(paths["content"]), Path(paths["system"])
            rom = (content/config["rom"]).resolve()
            if not rom.is_relative_to(content):
                raise ValueError("Unsafe replay fixture")
            files, directories = snapshot_tree(content)
            firmware, bios_directories = snapshot_tree(bios)
            name = rom.relative_to(content).as_posix()
            if name not in files:
                raise ValueError("ROM missing from replay fixture")
            identity = dict(content_sha256=files[name],input_sha256=sha(Path(paths["input"])),
                            settings_sha256=sha(Path(paths["options"])))
            return app_fixture_digest(files,firmware,identity,serial,directories,bios_directories)
        expected_fixture = comparison["app_fixture_sha256"]
        if fixture_digest() != expected_fixture:
            raise ValueError("App fixture or device differs from paired benchmark")
        env = dict(os.environ, CORE_AUDIT_CONTENT=paths["content"], CORE_AUDIT_BIOS=paths["system"],
                   CORE_AUDIT_OPTIONS=paths["options"], CORE_AUDIT_INPUT=paths["input"])
        fingerprint = subprocess.check_output(["adb","-s",serial,"shell","getprop","ro.build.fingerprint"],text=True).strip()
        if fingerprint != comparison["identity"]["device_fingerprint"]:
            raise ValueError("App test device differs from measured device")
        result = subprocess.run(["bash",str(ROOT/"scripts/test_core_app_device.sh"),serial,str(binary),
                                 str(directory),config["rom"],renderer,"citra" if core=="citra2018" else "yabause"],
                                env=env,check=True,text=True,capture_output=True,timeout=900)
        evidence = parse_app_process_evidence(result.stdout, binary_sha, renderer, comparison)
        if fixture_digest()!=expected_fixture or sha(binary)!=binary_sha or sha(app)!=apk_sha or sha(test)!=test_sha:
            raise ValueError("App or candidate changed during test")
        app_evidence[core] = {**evidence, "verified":True, "binary_sha256":binary_sha,
                              "renderer":renderer, "source_sha":summary["source_sha"],
                              "apk_sha256":apk_sha, "test_apk_sha256":test_sha,
                              "fixture_sha256":expected_fixture, "non_debuggable":True}
        print(f"{core}: app-process state, rewind and rendered frame validation passed",flush=True)
    summary["app_process"] = app_evidence
    summary_path.write_text(json.dumps(summary,indent=2)+"\n")
    return 0


def jit_release_proof(summary, source_sha, device_run_id, profile):
    """Fail closed unless a trusted device run validated the exact JIT candidate."""
    if profile not in JITS.values():
        raise ValueError("Unknown JIT profile")
    from core_device_qualification import digest, qualify, read_json, run_id
    if not digest(source_sha, 40) or not run_id(device_run_id):
        raise ValueError("Invalid JIT source or device run identity")
    core = next(core for core, candidate in JITS.items() if candidate == profile)
    if (summary.get("source_sha") != source_sha or summary.get("device_run_id") != device_run_id
            or summary.get("abi") != "arm64-v8a" or summary.get("complete") is not True):
        raise ValueError("Device run identity or completion mismatch")
    jit_run_id = summary.get("jit_run_id", "")
    if not run_id(jit_run_id):
        raise ValueError("Missing validated JIT artifact run")
    # Recompute the same catalog, paired timing, output, rewind and state
    # gates as public qualification; a boolean in a summary is not evidence.
    qualify(read_json(ROOT / "cores/cores.json"), [summary], source_sha,
            summary.get("catalog_run_id"), summary.get("runner_run_id"), require_receipts=True)
    record = summary["results"][core]
    comparison = record["comparison"]
    identity = comparison["identity"]
    if (record.get("status") != "pass" or record.get("state_validation") != "verified"
            or profile not in record["profiles"] or comparison.get("correctness_verified") is not True
            or identity.get("core") != core or identity.get("abi") != "arm64-v8a"):
        raise ValueError("Incomplete JIT functional and state validation")
    if comparison.get("page_size") != 16384:
        raise ValueError("JIT publication requires an actual 16 KiB Android device")
    if comparison.get("performance_acceptance", {}).get("verified") is not True:
        raise ValueError("Missing performance acceptance evidence")
    counters = comparison["output_correctness"][profile].get("jit_counters", {})
    required = ("native_ticks_events", "jit_runs", "fastmem_mapped", "compiled_blocks", "fastmem_blocks", "fastmem_direct_reads", "fastmem_direct_writes") if core == "citra2018" else ("native_blocks", "compiled_blocks")
    if any(type(counters.get(key)) is not int or counters[key] < 1 for key in required):
        raise ValueError("Missing active JIT execution evidence")
    measured = comparison["profiles"][profile]
    binary = measured["binary_sha256"]
    app = summary.get("app_process", {}).get(core, {})
    if (app.get("verified") is not True or app.get("source_sha") != source_sha or
            app.get("binary_sha256") != binary or app.get("page_size") != comparison["page_size"] or
            not re.fullmatch(r"[0-9a-f]{64}", app.get("fixture_sha256", "")) or
            app.get("fixture_sha256") != comparison.get("app_fixture_sha256") or
            app.get("renderer") not in ("auto", "gles", "vulkan") or
            app.get("non_debuggable") is not True or
            type(app.get("input_frames")) is not int or app["input_frames"] != comparison.get("warmup_frames",0)+comparison.get("measured_frames",0) or
            type(app.get("nonzero_audio_frames")) is not int or type(app.get("audio_frames")) is not int or
            not 0 < app["nonzero_audio_frames"] <= app["audio_frames"] or
            type(app.get("frames")) is not int or app["frames"] < 10 or
            not all(re.fullmatch(r"[0-9a-f]{64}", app.get(k, "")) for k in ("apk_sha256","test_apk_sha256"))):
        raise ValueError("Missing matching app-process validation")
    reports = {run["build_report_sha256"] for run in measured["runs"]}
    if (not re.fullmatch(r"[0-9a-f]{64}", binary) or len(measured["runs"]) < 3
            or len(reports) != 1 or not re.fullmatch(r"[0-9a-f]{64}", next(iter(reports)))):
        raise ValueError("Invalid validated binary or inconsistent build report digest")
    return {"core": core, "profile": profile, "abi": "arm64-v8a", "source_sha": source_sha,
            "device_run_id": device_run_id, "jit_run_id": jit_run_id, "binary_sha256": binary,
            "build_report_sha256": next(iter(reports)), "page_size": comparison["page_size"],
            "jit_counters": counters, "performance_acceptance": comparison["performance_acceptance"],
            "app_process": app}


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog",type=Path,default=ROOT/"cores/cores.json")
    parser.add_argument("--abi",required=True)
    parser.add_argument("--cores",default="")
    parser.add_argument("--include-jit",action="store_true")
    parser.add_argument("--list-artifacts",action="store_true")
    parser.add_argument("--app-process",action="store_true")
    parser.add_argument("--ndk",default="30.0.16248370")
    for key in ("fixture-root","artifacts","runner","runtime","output"):
        parser.add_argument("--"+key,type=Path)
    parser.add_argument("--serial")
    parser.add_argument("--expected-page-size", type=int, choices=(4096, 16384))
    parser.add_argument("--rounds",type=int,default=3)
    parser.add_argument("--cooldown",type=float,default=30)
    args=parser.parse_args()
    if args.list_artifacts:
        for core,profiles in selection(json.loads(args.catalog.read_text()),args.abi,args.cores,args.include_jit).items():
            for profile in profiles:
                print(artifact_name(core,args.abi,profile))
        return 0
    if args.app_process:
        if not all((args.fixture_root,args.artifacts,args.output,args.serial)):
            parser.error("App validation requires fixture root, artifacts, output and serial")
        return validate_app_process(args)
    if not all((args.fixture_root,args.artifacts,args.runner,args.output)):
        parser.error("Validation requires fixtures, artifacts, runner and output")
    if args.rounds<3 or args.cooldown<0:
        parser.error("Invalid paired-run settings")
    return validate(args)

if __name__=="__main__":
    raise SystemExit(main())
