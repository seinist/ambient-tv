#!/usr/bin/env python3
"""Android preset policy for the bundled MilkDrop pack, from the measured audit.

classify  audit TSVs (scripts/projectm_preset_audit.py) -> policy TSV (committed under
          native/ambientprojectm/preset-policy/<pack>.tsv): presets to leave out of the APK
          (fail to load or compile on GLES, crash or hang the renderer, draw nothing) and presets
          far above the pack's typical frame cost ("heavy": the rotation skips them while the
          visualizer runs constrained, see ProjectMBrowser.constrained).
apply     policy + preset checkout -> app assets: presets/<pack>/..., index.txt, heavy.txt
          (used by scripts/build_projectm_android.sh). Presets listed in <pack>-optimized.txt are
          bundled in the form scripts/projectm_preset_optimizer.py gives them: that list holds only
          presets that rendered pixel-identical to the original, for exactly this optimizer.
"""
import argparse
import hashlib
from pathlib import Path
import shutil
import statistics
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import projectm_preset_optimizer  # noqa: E402

OPTIMIZER = Path(projectm_preset_optimizer.__file__)


def optimizer_digest():
    return hashlib.sha256(OPTIMIZER.read_bytes()).hexdigest()


def read_optimized(path):
    """Verified preset names, or an empty set when the list was made by another optimizer version."""
    header, names = {}, set()
    for line in Path(path).read_text().splitlines():
        if line.startswith("# ") and "=" in line:
            key, value = line[2:].split("=", 1)
            header[key.strip()] = value.strip()
        elif line and not line.startswith("#"):
            names.add(line)
    return header, names

# A preset is heavy from this multiple of the pack's median frame time on the audit renderer.
HEAVY_FACTOR = 2.0
# Brightest luma (0-255) under which a long render counts as drawing nothing: thin lines on
# black (lasers) keep a low mean but bright pixels.
BLANK_MAX_LUMA = 8.0
EXCLUDE_STATUSES = {"failed", "glerror", "hang"}


def read_audit(path):
    rows = {}
    for line in Path(path).read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        name, status, load, frame, p90, luma, spread, *rest = line.split("\t")
        rows[name] = {"status": status, "load": float(load), "frame": float(frame), "p90": float(p90),
                      "luma": float(luma), "spread": float(spread),
                      "max": float(rest[0]) if rest else 255.0}
    return rows


def classify(audit, long_audit=None):
    """{preset: (verdict, reason)} for every preset that is not plain "keep"."""
    long_audit = long_audit or {}
    ok = [row["frame"] for row in audit.values() if row["status"] == "ok"]
    if not ok:
        raise ValueError("No successful audit rows")
    median = statistics.median(ok)
    policy = {}
    for name, row in sorted(audit.items()):
        status = row["status"]
        if status in EXCLUDE_STATUSES or status.startswith("crash"):
            policy[name] = ("exclude", status)
            continue
        # A short render is often still dark: only a long one decides "draws nothing".
        long = long_audit.get(name)
        if long is not None and long["status"] == "ok" and long["max"] < BLANK_MAX_LUMA:
            policy[name] = ("exclude", "blank")
        elif row["frame"] >= HEAVY_FACTOR * median:
            policy[name] = ("heavy", f"{row['frame'] / median:.1f}x")
    return policy, median


def read_hashes(path):
    rows = {}
    for line in Path(path).read_text().splitlines():
        parts = line.split("\t")
        if len(parts) >= 3:
            rows[parts[0]] = (parts[1], parts[2])
    return rows


def verified_identical(original, optimized):
    """Presets that loaded and produced the same checkpoint frames in both forms."""
    return sorted(name for name, (status, hashes) in optimized.items()
                  if status == "ok" and hashes and original.get(name) == (status, hashes))


def write_policy(path, policy, header):
    with Path(path).open("w") as out:
        for line in header:
            out.write(f"# {line}\n")
        for name, (verdict, reason) in sorted(policy.items()):
            out.write(f"{name}\t{verdict}\t{reason}\n")


def read_policy(path):
    header, policy = {}, {}
    for line in Path(path).read_text().splitlines():
        if line.startswith("# ") and "=" in line:
            key, value = line[2:].split("=", 1)
            header[key.strip()] = value.strip()
        elif line and not line.startswith("#"):
            name, verdict, reason = line.split("\t")
            if verdict not in ("exclude", "heavy"):
                raise ValueError(f"Unknown verdict {verdict} for {name}")
            policy[name] = (verdict, reason)
    return header, policy


def apply(policy_path, source, assets, pack, commit, optimized_path=None):
    header, policy = read_policy(policy_path)
    if header.get("pack") != pack or header.get("commit") != commit:
        raise SystemExit(f"{policy_path} was audited for {header.get('pack')}@{header.get('commit')}, "
                         f"not {pack}@{commit}: run the preset audit again (docs/projectm-presets.md)")
    optimized = set()
    if optimized_path is not None and Path(optimized_path).is_file():
        verified, optimized = read_optimized(optimized_path)
        if verified.get("pack") != pack or verified.get("commit") != commit or verified.get("optimizer") != optimizer_digest():
            # Never bundle a transformation that was not compared pixel by pixel.
            raise SystemExit(f"{optimized_path} was verified for another pack or optimizer version: "
                             "verify again (docs/projectm-presets.md)")
    presets = sorted(str(p.relative_to(source)) for p in Path(source).rglob("*.milk") if ".git" not in p.parts)
    unknown = sorted((set(policy) | optimized) - set(presets))
    if unknown:
        raise SystemExit(f"Policy names presets the pack does not have: {unknown[:5]}")
    kept, heavy = [], []
    target = Path(assets) / "presets" / pack
    for name in presets:
        verdict = policy.get(name, ("keep", ""))[0]
        if verdict == "exclude":
            continue
        destination = target / name
        destination.parent.mkdir(parents=True, exist_ok=True)
        if name in optimized:
            text = (Path(source) / name).read_text(errors="surrogateescape")
            result = projectm_preset_optimizer.optimize(text)
            if result is None:
                raise SystemExit(f"Verified preset no longer optimizes: {name}")
            destination.write_text(result, errors="surrogateescape")
        else:
            shutil.copyfile(Path(source) / name, destination)
        kept.append(f"{pack}/{name}")
        if verdict == "heavy":
            heavy.append(f"{pack}/{name}")
    (Path(assets) / "index.txt").write_text("\n".join(kept) + "\n")
    (Path(assets) / "heavy.txt").write_text("".join(f"{line}\n" for line in heavy))
    return len(kept), len(heavy), len(presets) - len(kept), len(optimized - {n for n, (v, _) in policy.items() if v == "exclude"})


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="action", required=True)
    make = sub.add_parser("classify")
    make.add_argument("--audit", required=True)
    make.add_argument("--long-audit")
    make.add_argument("--pack", required=True)
    make.add_argument("--commit", required=True)
    make.add_argument("--out", required=True)
    use = sub.add_parser("apply")
    use.add_argument("--policy", required=True)
    use.add_argument("--source", required=True)
    use.add_argument("--assets", required=True)
    use.add_argument("--pack", required=True)
    use.add_argument("--commit", required=True)
    use.add_argument("--optimized")
    verify = sub.add_parser("verified", help="list of presets whose optimized form rendered identically")
    verify.add_argument("--original", required=True, help="preset_render_hash output of the originals")
    verify.add_argument("--optimized", required=True, help="preset_render_hash output of the optimized presets")
    verify.add_argument("--pack", required=True)
    verify.add_argument("--commit", required=True)
    verify.add_argument("--out", required=True)
    args = parser.parse_args()
    if args.action == "verified":
        names = verified_identical(read_hashes(args.original), read_hashes(args.optimized))
        Path(args.out).write_text("".join(f"# {line}\n" for line in (
            f"pack={args.pack}", f"commit={args.commit}", f"optimizer={optimizer_digest()}",
            "Presets whose optimized form rendered pixel-identical to the original (scripts/projectm_preset_policy.py verified)",
        )) + "".join(f"{name}\n" for name in names))
        print(f"{len(names)} optimized presets verified")
        return
    if args.action == "classify":
        audit = read_audit(args.audit)
        policy, median = classify(audit, read_audit(args.long_audit) if args.long_audit else None)
        excluded = sum(verdict == "exclude" for verdict, _ in policy.values())
        heavy = sum(verdict == "heavy" for verdict, _ in policy.values())
        write_policy(args.out, policy, [
            f"pack={args.pack}", f"commit={args.commit}",
            f"presets={len(audit)} excluded={excluded} heavy={heavy}",
            f"median_frame_ms={median:.2f} heavy_factor={HEAVY_FACTOR} (Mesa llvmpipe GLES3, 480x270, mesh 48x32)",
            "Made by scripts/projectm_preset_policy.py classify; see docs/projectm-presets.md",
        ])
        print(f"{len(audit)} presets: {excluded} excluded, {heavy} heavy (median {median:.2f} ms)")
    else:
        kept, heavy, excluded, optimized = apply(args.policy, args.source, args.assets, args.pack, args.commit, args.optimized)
        print(f"projectM presets: {kept} bundled ({heavy} heavy, {optimized} optimized), {excluded} left out by the audit")


if __name__ == "__main__":
    main()
