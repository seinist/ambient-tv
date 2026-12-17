#!/usr/bin/env python3
"""Exact CPU optimization of MilkDrop presets: per-vertex code that does not vary per vertex.

projectM runs a preset's per-pixel code once for every vertex of the warp mesh (49x33 = 1617
times a frame at the default quality), on one CPU core. When none of that code depends on the
vertex (x, y, rad, ang) or on values carried from one vertex to the next, every vertex computes
the same result: the code moves to the end of the per-frame code, which runs once a frame, and the
mesh takes the per-frame values (projectM's path for presets without per-pixel code).

Only provably equivalent code moves (statement by statement): plain assignments of pure
expressions (arithmetic and the side-effect-free intrinsics; no rand, memory, loops or nested
assignments) whose inputs are, at that point, the same for every vertex. Every result is then
checked by rendering original and optimized presets on the deterministic audit renderer
(scripts/projectm_preset_audit.py --compare); only pixel-identical presets are bundled.

usage: projectm_preset_optimizer.py <preset-root> <out-root> [--list names.txt]
"""
import argparse
from pathlib import Path
import re

READ_ONLY = {"time", "fps", "frame", "progress", "bass", "mid", "treb", "bass_att", "mid_att", "treb_att",
             "meshx", "meshy", "pixelsx", "pixelsy", "aspectx", "aspecty"}
MOTION = {"zoom", "zoomexp", "rot", "warp", "cx", "cy", "dx", "dy", "sx", "sy"}
VERTEX = {"x", "y", "rad", "ang"}
Q_VARS = {f"q{i}" for i in range(1, 33)}
PER_PIXEL_BUILTINS = READ_ONLY | MOTION | VERTEX | Q_VARS
PURE_FUNCTIONS = {"if", "_if", "_and", "_or", "_not", "bnot", "_equal", "equal", "_noteq", "_below", "below",
                  "_above", "above", "_beleq", "_aboeq", "_add", "_sub", "_mul", "_div", "_mod", "sin", "cos",
                  "tan", "asin", "acos", "atan", "atan2", "sqr", "sqrt", "pow", "exp", "_neg", "log", "log10",
                  "abs", "min", "max", "sign", "floor", "int", "ceil", "invsqrt", "sigmoid", "band", "bor"}
ASSIGN = {"=", "+=", "-=", "*=", "/=", "%=", "|=", "&=", "^="}
TOKEN = re.compile(r"""
    (?P<space>\s+) | (?P<comment>//[^\n]*|/\*.*?\*/) |
    (?P<const>\$[xX][0-9a-fA-F]+|\$'.'|\$(?i:pi|phi|e)\b) |
    (?P<number>(?:\d+\.\d*|\d*\.\d+|\d+)(?:[eE][+-]?\d+)?) |
    (?P<name>[_a-zA-Z][_a-zA-Z0-9]*) |
    (?P<op>\+=|-=|%=|\|=|&=|/=|\*=|\^=|==|<=|>=|!=|\|\||&&|[-+*/%^&|!<>=(),;\[\]])
""", re.S | re.X)


class Unsupported(Exception):
    pass


def tokens(code):
    out, pos = [], 0
    while pos < len(code):
        match = TOKEN.match(code, pos)
        if not match:
            raise Unsupported(f"unexpected {code[pos:pos + 10]!r}")
        pos = match.end()
        kind = match.lastgroup
        if kind in ("space", "comment"):
            continue
        out.append((kind, match.group().lower() if kind == "name" else match.group()))
    return out


def statements(code):
    """Top-level statements as token lists (empty statements dropped)."""
    result, current, depth = [], [], 0
    for token in tokens(code):
        if token[1] == "(":
            depth += 1
        elif token[1] == ")":
            depth -= 1
        if token[1] == ";" and depth == 0:
            if current:
                result.append(current)
            current = []
        else:
            current.append(token)
    if depth != 0:
        raise Unsupported("unbalanced parentheses")
    if current:
        result.append(current)
    return result


def analyse(statement):
    """(target, operator, names read) of `name op expr` with a pure expression, else Unsupported."""
    if len(statement) < 3 or statement[0][0] != "name" or statement[1][1] not in ASSIGN:
        raise Unsupported("not a plain assignment")
    target, operator, expression = statement[0][1], statement[1][1], statement[2:]
    reads = set()
    for index, (kind, value) in enumerate(expression):
        if kind == "op" and (value in ASSIGN or value in "[]"):
            raise Unsupported("nested assignment or memory access")
        if kind == "name":
            follows_call = index + 1 < len(expression) and expression[index + 1][1] == "("
            if follows_call:
                if value not in PURE_FUNCTIONS:
                    raise Unsupported(f"function {value}")
            elif value in ("gmem", "megabuf", "gmegabuf") or re.fullmatch(r"reg\d\d", value):
                raise Unsupported("shared memory or registers")
            else:
                reads.add(value)
    if not expression:
        raise Unsupported("empty expression")
    if operator != "=":
        reads.add(target)
    return target, operator, reads


def render(statement):
    return " ".join(value for _, value in statement)


def hoist_per_pixel(code):
    """Per-frame lines replacing the per-pixel code, or None when any vertex could differ."""
    invariant = READ_ONLY | MOTION | Q_VARS
    parsed = statements(code)
    if not parsed:
        return None
    for statement in parsed:
        target, _, reads = analyse(statement)
        if target in READ_ONLY or target in Q_VARS or target in VERTEX:
            raise Unsupported(f"assigns {target}")
        if re.fullmatch(r"reg\d\d", target):
            raise Unsupported("shared registers")
        if not reads <= invariant:
            raise Unsupported(f"depends on {sorted(reads - invariant)[:3]}")
        invariant.add(target)
    lines = []
    for statement in parsed:
        # Per-pixel user variables live in their own context: give them names per-frame code cannot share.
        renamed = [(kind, f"ambient_pp_{value}" if kind == "name" and value not in PER_PIXEL_BUILTINS
                    and not (index + 1 < len(statement) and statement[index + 1][1] == "(") else value)
                   for index, (kind, value) in enumerate(statement)]
        lines.append(render(renamed) + ";")
    return lines


def code_lines(text, prefix):
    """{index: line} of a preset's numbered code lines (`per_frame_1=...`)."""
    found = {}
    for line in text.splitlines():
        if "=" not in line:
            continue
        key, value = line.split("=", 1)
        match = re.fullmatch(re.escape(prefix) + r"(\d+)", key.strip().lower())
        if match:
            found.setdefault(int(match.group(1)), value)
    return found


def joined(found):
    lines, index = [], 1
    while index in found:
        value = found[index]
        lines.append(value[1:] if value.startswith("`") else value)
        index += 1
    return "\n".join(lines), index - 1


def optimize(text):
    """The optimized preset text, or None when nothing provably exact applies."""
    per_pixel, pixel_count = joined(code_lines(text, "per_pixel_"))
    if pixel_count == 0 or not per_pixel.strip():
        return None
    try:
        moved = hoist_per_pixel(per_pixel)
    except Unsupported:
        return None
    if not moved:
        return None
    per_frame, frame_count = joined(code_lines(text, "per_frame_"))
    newline = "\r\n" if "\r\n" in text else "\n"
    out, insert_at = [], None
    for line in text.splitlines():
        key = line.split("=", 1)[0].strip().lower() if "=" in line else ""
        if re.fullmatch(r"per_pixel_\d+", key):
            continue
        out.append(line)
        if frame_count and key == f"per_frame_{frame_count}":
            insert_at = len(out)
    if insert_at is None:
        insert_at = len(out)
    # The last per-frame statement need not end with ";": close it (an empty statement at the very
    # start does not compile, so only when there is one).
    try:
        frame_tokens = tokens(per_frame)
    except Unsupported:
        return None
    addition = ([";"] if frame_tokens and frame_tokens[-1][1] != ";" else []) + moved
    out[insert_at:insert_at] = [f"per_frame_{frame_count + 1 + offset}={value}" for offset, value in enumerate(addition)]
    return newline.join(out) + newline


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("root", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--list", type=Path)
    args = parser.parse_args()
    names = (args.list.read_text().splitlines() if args.list else
             sorted(str(p.relative_to(args.root)) for p in args.root.rglob("*.milk") if ".git" not in p.parts))
    changed = 0
    for name in filter(None, names):
        source = args.root / name
        result = optimize(source.read_text(errors="surrogateescape"))
        if result is None:
            continue
        target = args.out / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(result, errors="surrogateescape")
        changed += 1
        print(name)
    print(f"{changed} of {len(names)} presets optimized", file=__import__("sys").stderr)


if __name__ == "__main__":
    main()
