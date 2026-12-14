#!/usr/bin/env python3
"""Independent inventory of real HEVC Dolby RPUs. Never infer Type-3 support
from Profile 5/8/7 or a synthetic test. No media or coefficients in reports.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile

LIMIT = 128 * 1024 * 1024
START = re.compile(rb"\x00\x00\x01")

def digest(data):
    return hashlib.sha256(data).hexdigest()

def crc32_mpeg(data):
    crc = 0xffffffff
    for byte in data:
        crc ^= byte << 24
        for _ in range(8):
            crc = ((crc << 1) ^ (0x04c11db7 if crc & 0x80000000 else 0)) & 0xffffffff
    return crc

def unescape(data):
    out = bytearray()
    zeros = 0
    i = 0
    while i < len(data):
        b = data[i]
        if zeros >= 2:
            if b == 3:
                if i+1 == len(data) or data[i+1] > 3:
                    raise ValueError("Invalid emulation prevention")
                zeros = 0
                i += 1
                continue
            if b < 3:
                raise ValueError("Unescaped forbidden start sequence")
        out.append(b)
        zeros = zeros + 1 if b == 0 else 0
        i += 1
    return bytes(out)

def nals(data):
    starts = list(START.finditer(data))
    if not starts:
        raise ValueError("No Annex-B start codes")
    if any(data[:starts[0].start()]):
        raise ValueError("Unexpected leading bytes")
    for i, match in enumerate(starts):
        end = starts[i+1].start() if i+1 < len(starts) else len(data)
        nal = data[match.end():end].rstrip(b"\0")
        if len(nal) < 2:
            raise ValueError("Truncated NAL")
        if nal[0] & 128 or nal[1] & 7 == 0:
            raise ValueError("Invalid HEVC header")
        yield nal

def inventory(data, raw_by_digest=None):
    counts = Counter()
    sequence = hashlib.sha256()
    pairs = []
    picture = -1
    prev = None
    invalid = 0
    for nal in nals(data):
        kind = (nal[0] >> 1) & 63
        layer = ((nal[0] & 1) << 5) | (nal[1] >> 3)
        if kind <= 31 and layer == 0:
            if len(nal) < 3:
                raise ValueError("Truncated VCL")
            if nal[2] & 128:
                picture += 1
        if kind != 62 or layer:
            prev = None
            continue
        if len(nal) > 65538:
            raise ValueError("Oversized RPU")
        try:
            rpu = unescape(nal[2:]).rstrip(b"\0")
            if len(rpu) < 8 or rpu[0] != 25 or rpu[-1] != 128:
                raise ValueError("Unknown RPU envelope")
            # Some legacy encoders include a final zero before the terminator
            # in their CRC; do not treat a mismatch as a verified sample.
            if crc32_mpeg(rpu[1:-1]):
                raise ValueError("CRC mismatch")
        except ValueError:
            invalid += 1
            prev = None
            continue
        typ = rpu[1] >> 2
        counts[typ] += 1
        # Domain-separated, length-delimited ordered RPU digest. Ignore only
        # Annex B start-code and emulation-prevention representation.
        sequence.update(len(rpu).to_bytes(4,"big"))
        sequence.update(rpu)
        item = {"type":typ, "picture":picture, "sha256":digest(rpu),
                "rpu_format":((rpu[1]&3)<<9)|(rpu[2]<<1)|(rpu[3]>>7)}
        if raw_by_digest is not None:
            raw_by_digest[item["sha256"]] = rpu
        if typ == 3:
            pairs.append({"companion":item, "primary":prev if prev and prev["type"] == 2 and
                          prev["picture"] == picture and picture >= 0 else None})
        prev = item
    return {"pictures":picture+1, "rpu_types":dict(sorted(counts.items())),
            "invalid_rpus":invalid, "type3_pairs":pairs,
            "ordered_rpu_sha256":sequence.hexdigest(),
            "type3_status":"candidate_found_not_qualified" if counts[3] else "not_observed"}

def inspect(source, expected_sha=None, raw_by_digest=None, *, limit=LIMIT):
    if not 0 < limit <= 384 * 1024 * 1024:
        raise ValueError("Invalid inspection limit")
    if not 0 < source.stat().st_size <= limit:
        raise ValueError("Input must be a bounded clear test sample")
    with source.open("rb") as f:
        sha = hashlib.file_digest(f, "sha256").hexdigest()
    if expected_sha and sha != expected_sha.lower():
        raise ValueError("Source SHA-256 mismatch")
    if source.suffix.lower() in {".hevc", ".h265", ".265"}:
        data = source.read_bytes()
    else:
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)/"video.hevc"
            subprocess.run(["ffmpeg","-v","error","-nostdin","-i",str(source),
                            "-map","0:v:0","-c:v","copy","-an","-sn","-dn",
                            "-bsf:v","hevc_mp4toannexb","-f","hevc","-fs",str(limit),str(out)],
                           check=True,timeout=180)
            if not 0 < out.stat().st_size < limit:
                raise ValueError("Incomplete or oversized elementary stream")
            data = out.read_bytes()
    return {"source_sha256":sha, "elementary_sha256":digest(data), **inventory(data, raw_by_digest)}

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("source",type=Path)
    p.add_argument("--sha256")
    p.add_argument("--require-type3",action="store_true")
    p.add_argument("--report",type=Path,required=True)
    args = p.parse_args()
    args.report.unlink(missing_ok=True)
    report = inspect(args.source,args.sha256)
    args.report.write_text(json.dumps(report,indent=2)+"\n")
    print(json.dumps({k:v for k,v in report.items() if k != "type3_pairs"}))
    if not report["rpu_types"].get(2) or report["invalid_rpus"]:
        raise SystemExit("No clean Type-2 reference or corrupt RPU")
    if args.require_type3 and (not report["type3_pairs"] or any(
        not pair["primary"] for pair in report["type3_pairs"])):
        raise SystemExit("No verified adjacent Type-3 candidate; not qualified")

if __name__ == "__main__":
    main()
