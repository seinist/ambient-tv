#!/usr/bin/env python3
"""Inventory unchanged media published by Dolby Laboratories.

The manufacturer origin applies to the source files, not the output of this
script. No local or open-source decoder can certify unpublished Type-3 syntax.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
from urllib.parse import quote

from audit_dovi_reference import inspect, inventory

MANIFEST = Path(__file__).with_name("dolby_manufacturer_manifest.json")
DOLBY_DEMUX_REVISION = "fd5ddf9bab4c54c4abe10e3b508ce04346362f67"

def download(entry, revision, dest):
    url = ("https://media.githubusercontent.com/media/DolbyLaboratories/"
           "dolby-vision-contents/" + revision + "/" + quote(entry["path"], safe="/"))
    subprocess.run(["curl","--proto","=https","--proto-redir","=https",
                    "--fail","--location","--silent","--show-error",
                    "--retry","2","--connect-timeout","20","--max-time","300",
                    "--max-filesize",str(entry["bytes"]),"--output",str(dest),url],
                   check=True,timeout=950)

def verify_identity(source, entry):
    if source.stat().st_size != entry["bytes"]:
        raise ValueError("Manufacturer LFS size mismatch")
    with source.open("rb") as f:
        actual = hashlib.file_digest(f,"sha256").hexdigest()
    if actual != entry["sha256"]:
        raise ValueError("Manufacturer LFS SHA-256 mismatch")

def probe(source, entry):
    # Independent upstream demux/decoder output; never represented as Dolby's
    # own reconstruction. Read a bounded number of packets, not every frame.
    result = subprocess.run(["ffprobe","-v","error","-select_streams","v:0",
        "-read_intervals","%+#24","-show_streams","-show_frames",
        "-show_entries","stream=codec_name,width,height:stream_side_data:frame=pts:frame_side_data=side_data_type",
        "-of","json",str(source)],check=True,capture_output=True,text=True,timeout=90)
    data = json.loads(result.stdout)
    stream, = data["streams"]
    w,h=map(int,entry["resolution"].split("x"))
    if stream.get("codec_name")!="hevc" or (stream.get("width"),stream.get("height"))!=(w,h):
        raise ValueError("Manufacturer stream geometry/codec mismatch")
    cfg=[s for s in stream.get("side_data_list",[]) if "dv_profile" in s]
    if len(cfg)!=1:
        raise ValueError("Missing or ambiguous independent Dolby configuration")
    prof=int(entry["profile"].split(".")[0])
    compat={"5":0,"8.1":1,"8.4":4}[entry["profile"]]
    if cfg[0].get("dv_profile")!=prof or cfg[0].get("dv_bl_signal_compatibility_id")!=compat:
        raise ValueError("Independent Dolby profile/compatibility mismatch")
    counts={}
    for frame in data.get("frames",[]):
        for sd in frame.get("side_data_list",[]):
            name=sd.get("side_data_type","")
            if "Dolby Vision" in name:
                counts[name]=counts.get(name,0)+1
    if not counts:
        raise ValueError("Independent decoder did not report Dolby frame metadata")
    version=subprocess.check_output(["ffprobe","-version"],text=True).splitlines()[0]
    return {"tool":version,"scope":"bounded independent decoder metadata probe",
            "profile":prof,"compatibility_id":compat,"decoded_side_data":counts}

def compare_inventory(expected, observed):
    for key in ("pictures", "rpu_types", "invalid_rpus", "ordered_rpu_sha256", "type3_pairs"):
        if expected[key] != observed[key]:
            raise ValueError(f"Manufacturer demux and FFmpeg disagree: {key}")
    if observed["invalid_rpus"] or not observed["rpu_types"].get(2):
        raise ValueError("No clean manufacturer-demuxed RPU sequence")

def manufacturer_demux(source, executable, expected, limit):
    # The deprecated Dolby demux is used only for pinned official test media,
    # never as a shipped player component or arbitrary-user-file parser.
    executable = executable.resolve(strict=True)
    with tempfile.TemporaryDirectory() as work:
        dest=Path(work)/"out"
        dest.mkdir()
        subprocess.run([str(executable),"--input-file",str(source.resolve()),
                        "--output-folder",str(dest)],
                       check=True,timeout=180,capture_output=True)
        files=list(dest.glob("*.h265"))
        if len(files)!=1 or not 0 < files[0].stat().st_size < limit:
            raise ValueError("Unexpected manufacturer demux HEVC output")
        observed=inventory(files[0].read_bytes())
    compare_inventory(expected, observed)
    return {"tool":"DolbyLaboratories/dlb_mp4demux","revision":DOLBY_DEMUX_REVISION,
            "scope":"original RPU sequence and picture association, not Dolby color decode",
            "ordered_rpu_sha256":observed["ordered_rpu_sha256"],
            "pictures":observed["pictures"],"rpu_types":observed["rpu_types"],
            "matches_ffmpeg":True}

def run(entry, revision, source, demux=None):
    verify_identity(source,entry)
    # Pinned 4K sources are ~290 MB; remain bounded, one source per job.
    limit=384*1024*1024
    report=inspect(source,entry["sha256"],limit=limit)
    independent=probe(source,entry)
    manufacturer=manufacturer_demux(source,demux,report,limit) if demux else None
    types=report["rpu_types"]
    paired=report["type3_pairs"]
    if report["invalid_rpus"] or not types.get(2):
        raise ValueError("Original sample failed strict RPU inventory")
    # Discovery only. A matching original bitstream is not itself proof of
    # proprietary float semantics or manufacturer reference color output.
    return {"schema":1,"source_kind":"manufacturer_published_original",
        "source_repository":"DolbyLaboratories/dolby-vision-contents",
        "source_revision":revision,"sample":entry["id"],"expected_profile":entry["profile"],
        "manufacturer_reference_output":False,
        "type3_qualification":False,
        "type3_status":"candidate_found_not_qualified" if types.get(3) else "not_observed",
        "independent_probe":independent,"manufacturer_demux":manufacturer,"inventory":report,
        "paired_type3_candidates":sum(bool(p["primary"]) for p in paired)}

def main():
    manifest=json.loads(MANIFEST.read_text())
    entries={e["id"]:e for e in manifest["samples"]}
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("sample",choices=entries)
    p.add_argument("--local",type=Path,help="Use exact original LFS bytes instead of downloading")
    p.add_argument("--report",type=Path,required=True)
    p.add_argument("--dolby-demux",type=Path,help="Pinned Dolby MP4 demux executable for independent RPU comparison")
    p.add_argument("--require-type3",action="store_true")
    args=p.parse_args()
    args.report.unlink(missing_ok=True)
    entry=entries[args.sample]
    with tempfile.TemporaryDirectory() as work:
        source=args.local or Path(work)/"original.mp4"
        if not args.local:
            download(entry,manifest["revision"],source)
        report=run(entry,manifest["revision"],source,args.dolby_demux)
    args.report.write_text(json.dumps(report,indent=2)+"\n")
    print(json.dumps({k:v for k,v in report.items() if k!="inventory"}))
    print("RPU types:",report["inventory"]["rpu_types"])
    if args.require_type3 and not report["paired_type3_candidates"]:
        raise SystemExit("No authentic adjacent Type-3 RPU found; not qualified")

if __name__=="__main__":
    main()
