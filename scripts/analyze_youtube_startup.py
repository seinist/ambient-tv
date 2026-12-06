"""Aggregate numeric YouTube startup evidence from one adb logcat capture.

Run separately for each device, renderer policy, cold/warm scenario and build.
This is descriptive evidence, not a paired benchmark or a first-frame detector.
"""
import argparse
from collections import Counter, defaultdict
import json
import math
import re
import sys

# threadtime and brief prefixes are accepted; never parse arbitrary message bodies.
LINE = re.compile(r"^(?:(?:\d\d-\d\d\s+\S+\s+(?P<pid>\d+)\s+\d+\s+[VDIWEF]\s+)"
                  r"|(?:[VDIWEF]/))?playback-startup(?:\s*\((?P<brief_pid>\s*\d+)\))?\s*:\s*"
                  r"renderer=(?P<renderer>[a-z0-9-]+) stage=(?P<stage>[a-z0-9_]+) "
                  r"open=(?P<open>-?\d+) elapsed_ms=(?P<elapsed>\d+)(?:\s+(?P<facts>.*))?$")
MOTION = re.compile(r"\bYOUTUBE_STARTUP_SURFACE_MOTION trace_ns=(-?\d+) "
                    r"elapsed_upper_bound_ms=(\d+) backend=(media3|mpv|vlc) "
                    r"output=(media3|vlc|mediacodec_embed|gpu|gpu-next_/_Vulkan|gpu-next_/_OpenGL) "
                    r"composed_motion_verified=true\s*$")
BACKENDS = ("media3", "mpv", "vlc")
OUTPUTS = {"media3": {"media3"}, "vlc": {"vlc"},
           "mpv": {"mediacodec_embed", "gpu", "gpu-next_/_Vulkan", "gpu-next_/_OpenGL"}}
PHASES = frozenset(("transport_warmup", "load_slot", "hls_variant_ready", "service_ready", "manager_slot", "manager_services",
                    "account_restore", "auth_ready", "engine_init", "format_slot",
                    "format_response", "dash_manifest", "progress_ready", "native_initialized",
                    "native_file_loaded", "cdn_dns", "cdn_connect", "cdn_tls",
                    "cdn_connection", "cdn_response_headers", "cdn_response_body",
                    "cdn_call_end", "cdn_call_failed"))
EVIDENCE = {("youtube-media3", "first_frame_callback"): "media3_frame_callback",
            ("youtube-vlc", "first_picture_observed"): "vlc_picture_observed",
            ("youtube-mpv", "native_playback_restart"): "mpv_readiness_only",
            ("youtube-mpv", "playing_observed"): "mpv_playing_only",
            ("youtube-vlc", "playing_observed"): "vlc_playing_only"}


def stats(values):
    values = sorted(values)
    if not values:
        return {"samples": 0}
    return {"samples": len(values),
            **{f"p{p}_ms": values[math.ceil(len(values) * p / 100) - 1] for p in (50, 95)}}


def summarize(lines):
    launches = set()
    reused = set()
    requested = set()
    resolutions = defaultdict(set)
    traces = defaultdict(list)
    motion = defaultdict(set)
    seen = set()
    for line in lines:
        line = line.rstrip()
        match = LINE.fullmatch(line)
        if not match:
            sample = MOTION.search(line)
            if sample and int(sample[1]) != 0 and sample[4] in OUTPUTS[sample[3]]:
                motion[int(sample[1])].add((sample[3], sample[4], int(sample[2])))
            continue
        pid = (match["pid"] or match["brief_pid"] or "").strip()
        trace = (pid, int(match["open"]))
        if trace[1] == 0:
            continue
        renderer, stage, elapsed = match["renderer"], match["stage"], int(match["elapsed"])
        if renderer not in ("youtube", "youtube-relay", *("youtube-" + b for b in BACKENDS)):
            continue
        # First value wins: some messages include a second renderer= fact.
        facts = {}
        for token in (match["facts"] or "").split():
            key, sep, value = token.partition("=")
            if sep:
                facts.setdefault(key, value)
        if (renderer, stage) == ("youtube", "source_requested"):
            requested.add(trace)
        if (renderer, stage) == ("youtube", "source_resolution_outcome"):
            outcome = facts.get("outcome")
            if outcome in {"published", "reused", "offline", "live_waiting", "failed", "cancelled", "superseded"}:
                resolutions[trace].add(outcome)
        if (renderer, stage) == ("youtube", "source_published"):
            (reused if facts.get("reused") == "true" else launches).add(trace)
        # Exact duplicate log entries must not inflate phase counts.
        signature = (trace, renderer, stage, elapsed, tuple(sorted(facts.items())))
        if signature not in seen:
            seen.add(signature)
            traces[trace].append((renderer, stage, elapsed, facts))

    # Only explicit source_requested records prove attempts. Legacy captures
    # remain usable without silently treating unobserved attempts as successes.
    resolution_counts = Counter()
    for trace in requested:
        candidates = resolutions[trace]
        if trace in launches:
            candidates.add("published")
        if trace in reused:
            candidates.add("reused")
        if len(candidates) > 1:
            resolution_counts["ambiguous"] += 1
        elif candidates:
            resolution_counts[next(iter(candidates))] += 1
        else:
            resolution_counts["unobserved"] += 1

    eligible = launches - reused
    # Surface audit messages may come from an instrumentation process. Join
    # by monotonic launch ID only when there is exactly one eligible owner.
    owners = Counter(trace[1] for trace in eligible)
    evidence = defaultdict(list)
    phases = defaultdict(list)
    outcomes = Counter()
    reuse = Counter()
    ambiguous_motion = sum(1 for launch, observations in motion.items()
                           if owners[launch] > 1 or (owners[launch] == 1 and len(observations) > 1))
    for trace in eligible:
        first = {}
        for renderer, stage, elapsed, facts in traces[trace]:
            label = EVIDENCE.get((renderer, stage))
            if label:
                first[label] = min(first.get(label, elapsed), elapsed)
            if stage in PHASES and facts.get("stage_ms", "").isdigit():
                phases[renderer + "/" + stage].append(int(facts["stage_ms"]))
            if renderer == "youtube-relay" and stage == "cdn_connection":
                flag = facts.get("reused_inferred")
                if flag in ("true", "false"):
                    reuse[flag] += 1
        has_motion = False
        observations = motion[trace[1]]
        if owners[trace[1]] == 1 and len(observations) == 1:
            backend, output, elapsed = next(iter(observations))
            first[backend + "_sampled_motion_upper_bound/" + output] = elapsed
            has_motion = True
        for label, elapsed in first.items():
            evidence[label].append(elapsed)
        if has_motion or any(label in first for label in ("media3_frame_callback", "vlc_picture_observed")):
            outcomes["with_picture_evidence"] += 1
        else:
            outcomes["without_picture_evidence"] += 1
    return {"source_requested_launches": len(requested),
            "source_resolution_outcomes": dict(resolution_counts),
            "published_nonreused_launches": len(eligible),
            "excluded_reused_launches": len(reused),
            "ambiguous_visual_launches": ambiguous_motion,
            "outcomes": dict(outcomes),
            "evidence_by_kind": {k: stats(v) for k, v in sorted(evidence.items())},
            "phase_events": {k: stats(v) for k, v in sorted(phases.items())},
            "relay_reuse_inferred_acquisitions": dict(reuse),
            "notes": ["Source attempts require source_requested markers; older captures may lack them.",
                      "Source resolution outcomes are distinct from decoder or presentation outcomes.",
                      "Missing picture evidence is not proof of failure; MPV readiness is not presentation.",
                      "Picture callbacks and sampled motion are different metrics; never pool them.",
                      "Sampled motion is grouped by observed output; conflicting observations are excluded.",
                      "Phase percentiles are per event, not per launch; overlapping phases are not additive.",
                      "Reuse is inferred; response_headers measures complete headers, not exact TTFB."]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("capture", nargs="?", help="threadtime logcat file (default stdin)")
    args = parser.parse_args()
    if args.capture:
        with open(args.capture, encoding="utf-8", errors="replace") as stream:
            result = summarize(stream)
    else:
        result = summarize(sys.stdin)
    print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
