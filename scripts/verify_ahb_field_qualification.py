#!/usr/bin/env python3
"""Verify physical renderaudit evidence; emit a candidate, never an allowlist."""
import argparse
import json
from pathlib import Path
import re


def renderer_matrix_passed(run: str) -> bool:
    codes = re.findall(r"^INSTRUMENTATION_CODE:[^\r\n]*", run, re.MULTILINE)
    markers = re.findall(r"^(?:INSTRUMENTATION_RESULT: stream=)?RENDERER MATRIX CASE PASSED[ \t]*\r?$", run, re.MULTILINE)
    return (len(markers) == 1 and
            not re.search(r"FAIL:|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|shortMsg=", run) and
            len(codes) == 1 and re.fullmatch(r"INSTRUMENTATION_CODE: -1[ \t]*", codes[0]) is not None)


def verify(results: Path, codec: str, mode: str = "woven") -> dict:
    if mode not in {"woven", "separate"}:
        raise ValueError("Unsupported qualification mode")
    if codec not in {"mpeg2video", "h264", "hevc"}:
        raise ValueError("Unsupported codec")
    identities = set()
    cases = []
    for parity in ("T", "B"):
        stem = f"{codec}-{parity}"
        lines = (results / f"{stem}.reference.txt").read_text().splitlines()
        tag, width, height, count = lines[0].split()
        width, height, count = map(int, (width, height, count))
        if tag != "ambient-ahb-fields-v1" or count != len(lines)-1 or count < 375:
            raise ValueError("Invalid reference manifest")
        expected = {}
        for line in lines[1:]:
            pts, p, digest = line.split()
            pts = int(pts)
            if pts in expected or p != parity or not re.fullmatch(r"[a-f0-9]{64}", digest):
                raise ValueError("Invalid reference entry")
            expected[pts] = p
        times = list(expected)
        if times[0] != 0 or any(b-a != 40000 for a, b in zip(times, times[1:])):
            raise ValueError("Expected constant 25 picture/s source")
        fixture_hash = (results / f"{stem}.fixture.sha256").read_text().split()[0]
        if not re.fullmatch(r"[a-f0-9]{64}", fixture_hash):
            raise ValueError("Invalid fixture digest")
        for rate in (25, 50):
            name = f"{stem}-{rate}"
            run = (results / f"{name}.txt").read_text()
            log = (results / f"{name}.native.txt").read_text()
            if not renderer_matrix_passed(run):
                raise ValueError(f"{name}: renderer audit failed")
            if "woven field reference mismatch" in log or "separate field reference mismatch" in log:
                raise ValueError(f"{name}: GPU readback mismatch")
            pattern = r"Ambient woven audit identity: ([^|\r\n]+)\|((?:OMX\.|c2\.)[\w.-]+)\|([\w]+)\|(\d+)x(\d+)"
            ids = set(re.findall(pattern, log))
            if len(ids) != 1:
                raise ValueError(f"{name}: absent or conflicting actual decoder identity")
            fingerprint, decoder, actual_codec, w, h = ids.pop()
            allowed_heights = {height, height//2} if mode == "separate" else {height}
            if actual_codec != codec or int(w) != width or int(h) not in allowed_heights:
                raise ValueError(f"{name}: decoder/geometry mismatch")
            identities.add((fingerprint, decoder, codec, int(w), int(h), height))
            label = "separate field weave" if mode == "separate" else "woven field"
            if mode == "separate" and not re.search(rf"Ambient AHB GPU import submitted: nv12 {width}x{height//2}\b", log):
                raise ValueError(f"{name}: no half-height AHB import evidence")
            observations = re.findall(rf"Ambient AHB {label} verified at (\d+) us \(([TB])\)", log)
            seen = set()
            for pts, p in observations:
                pts = int(pts)
                if expected.get(pts) != p:
                    raise ValueError(f"{name}: unexpected field timestamp/parity")
                seen.add(pts)
            # At least ten seconds of independently verified raw pictures;
            # sample window is 15s. Require continuity, not repeated log hits.
            if len(seen) < 250:
                raise ValueError(f"{name}: insufficient unique verified pictures")
            ordered = sorted(seen)
            if any(b-a != 40000 for a,b in zip(ordered,ordered[1:])):
                raise ValueError(f"{name}: incomplete field reference coverage")
            cases.append({"case":name,"fps":rate,"verified_pictures":len(seen),"fixture_sha256":fixture_hash})
    if len(identities)!=1:
        raise ValueError("Qualification cases use different decoder/firmware/geometry")
    fingerprint, decoder, codec, width, height, output_height = identities.pop()
    return {
        "status":"reference_matrix_passed_manual_review_required",
        "fingerprint":fingerprint,"decoder":decoder,"codec":codec,
        "width":width,"height":height,"output_height":output_height,"field_output_pts":3 if mode=="separate" else 0,
        "cases":cases,
        "limitations":["seek/flush/recreation review required","no automatic allowlist update"] +
                      (["frame-coded references only","separate-field PTS mode not qualified"] if mode=="woven" else []),
    }


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("results",type=Path)
    p.add_argument("codec",choices=["mpeg2video","h264","hevc"])
    p.add_argument("--mode",choices=["woven","separate"],default="woven")
    args=p.parse_args()
    suffix=".separate" if args.mode=="separate" else ""
    candidate=args.results/f"{args.codec}{suffix}.qualification-candidate.json"
    # Never leave a stale pass if a rerun fails.
    candidate.unlink(missing_ok=True)
    report=verify(args.results,args.codec,args.mode)
    # Publish only a complete JSON document; an interrupted write is not evidence.
    pending=candidate.with_suffix(".json.tmp")
    try:
        pending.write_text(json.dumps(report,indent=2)+"\n")
        pending.replace(candidate)
    finally:
        pending.unlink(missing_ok=True)
    print(candidate)
