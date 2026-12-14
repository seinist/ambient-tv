#!/usr/bin/env python3
"""Prepare test-only Scale3x and Jinc2 baseline graphs from verified native snapshots.

Never modify the signed pack or production snapshot. Only pass 0 differs;
use the exact original pinned shader and the existing HDR derivation.
"""
import argparse
from pathlib import Path
import tempfile

from build_advanced_game_shader_pack import expand, optimize_jinc2, optimize_scale3x, preset_values
from game_shader_hdr_graphs import TRANSFERS, add_direct


def prepare_reference(upstream, snapshots):
    source = expand(upstream, upstream / "edge-smoothing/scalenx/shaders/scale3x.slang")
    optimized = optimize_scale3x(source)  # checks the exact pinned source hash
    candidate_sdr = (snapshots / "scale3x/sdr/pass0.slang").read_text("utf-8")
    if not candidate_sdr.startswith(optimized):
        raise ValueError("Scale3x snapshot does not contain the qualified candidate")
    suffix = candidate_sdr[len(optimized):]
    if any(line.strip() and not line.startswith("// ") for line in suffix.splitlines()):
        raise ValueError("Unexpected Scale3x license suffix")
    reference_sdr = source + suffix
    second = expand(upstream, upstream / "interpolation/shaders/bicubic.slang")
    reference = snapshots / "scale3x-reference"
    if reference.exists():
        raise ValueError("Scale3x reference already exists")
    # Validate every transfer before exposing the test fixture to the renderer.
    with tempfile.TemporaryDirectory(prefix="scale3x-audit-", dir=snapshots) as tmp:
        staging = Path(tmp) / "reference"
        for transfer in ("sdr", *TRANSFERS):
            directory = snapshots / "scale3x" / transfer
            preset = f"external-graph-{transfer}.slangp"
            values = preset_values(directory / preset)
            expected = {"shaders": "2", "shader0": "pass0.slang", "shader1": "pass1.slang",
                        "scale_type_x0": "source", "scale_type_y0": "source",
                        "filter_linear0": "false", "wrap_mode0": "clamp_to_edge",
                        "scale_type_x1": "viewport", "scale_type_y1": "viewport",
                        "filter_linear1": "false", "wrap_mode1": "clamp_to_edge"}
            if (any(values.get(k) != v for k, v in expected.items()) or
                    any(float(values[k]) != scale for k, scale in (("scale_x0", 3), ("scale_y0", 3),
                                                                  ("scale_x1", 1), ("scale_y1", 1))) or
                    any(k not in expected and k not in ("scale_x0", "scale_y0", "scale_x1", "scale_y1")
                        for k in values)):
                raise ValueError(f"Unexpected Scale3x snapshot geometry: {transfer}")
            candidate = candidate_sdr if transfer == "sdr" else add_direct(candidate_sdr, transfer, "scale3x")
            old = reference_sdr if transfer == "sdr" else add_direct(reference_sdr, transfer, "scale3x")
            second_expected = second if transfer == "sdr" else add_direct(second, transfer, "bicubic")
            if ((directory / "pass0.slang").read_bytes() != candidate.encode("utf-8") or
                    (directory / "pass1.slang").read_bytes() != second_expected.encode("utf-8") or
                    old == candidate):
                raise ValueError(f"Unexpected Scale3x shader snapshot: {transfer}")
            dest = staging / transfer
            dest.mkdir(parents=True)
            (dest / preset).write_bytes((directory / preset).read_bytes())
            (dest / "pass0.slang").write_bytes(old.encode("utf-8"))
            (dest / "pass1.slang").write_bytes((directory / "pass1.slang").read_bytes())
        staging.rename(reference)
    print("Prepared exact original Scale3x reference for SDR/PQ/HLG/scRGB (test only)")


def prepare_jinc2_reference(upstream, snapshots):
    source = expand(upstream, upstream / "interpolation/shaders/jinc2.slang")
    candidate_sdr = optimize_jinc2(source) + "\n\n"
    reference_sdr = source + "\n\n"
    reference = snapshots / "jinc2-reference"
    if reference.exists():
        raise ValueError("Jinc2 reference already exists")
    expected = {"shaders": "1", "shader0": "pass0.slang",
                "scale_type_x0": "viewport", "scale_type_y0": "viewport",
                "filter_linear0": "false", "wrap_mode0": "clamp_to_edge"}
    with tempfile.TemporaryDirectory(prefix="jinc2-audit-", dir=snapshots) as tmp:
        staging = Path(tmp) / "reference"
        for transfer in ("sdr", *TRANSFERS):
            directory = snapshots / "jinc2" / transfer
            preset = f"external-graph-{transfer}.slangp"
            values = preset_values(directory / preset)
            if (any(values.get(k) != v for k, v in expected.items()) or
                    any(float(values.get(k, "nan")) != 1 for k in ("scale_x0", "scale_y0")) or
                    set(values) != set(expected) | {"scale_x0", "scale_y0"}):
                raise ValueError(f"Unexpected Jinc2 snapshot geometry or parameters: {transfer}")
            candidate = candidate_sdr if transfer == "sdr" else add_direct(candidate_sdr, transfer, "jinc2")
            old = reference_sdr if transfer == "sdr" else add_direct(reference_sdr, transfer, "jinc2")
            if (directory / "pass0.slang").read_bytes() != candidate.encode("utf-8") or old == candidate:
                raise ValueError(f"Unexpected Jinc2 shader snapshot: {transfer}")
            dest = staging / transfer
            dest.mkdir(parents=True)
            (dest / preset).write_bytes((directory / preset).read_bytes())
            (dest / "pass0.slang").write_bytes(old.encode("utf-8"))
        staging.rename(reference)
    print("Prepared exact original Jinc2 reference for SDR/PQ/HLG/scRGB (test only)")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--upstream", type=Path, required=True)
    parser.add_argument("--snapshots", type=Path, required=True)
    args = parser.parse_args()
    prepare_reference(args.upstream, args.snapshots)
    prepare_jinc2_reference(args.upstream, args.snapshots)
