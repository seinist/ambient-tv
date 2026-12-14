#!/usr/bin/env python3
"""Check all Android UI text resources, language packs, pending drafts and locale activation.

Enabled locales are delivered "builtin" (app/src/main/res, German and English) or as a
downloadable "pack" (localization/packs/<tag>, built by scripts/lang_packs.py).

No third-party packages, network access, or translation service required.
"""
from __future__ import annotations

import argparse
from collections import Counter
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
RES = Path("app/src/main/res")
REGISTRY = Path("app/src/main/java/com/ambient/tv/data/local/LanguagePreferences.kt")
MANIFEST = Path("app/src/main/AndroidManifest.xml")
# Languages written right to left; enabling one requires mirrored layouts (android:supportsRtl).
RTL_LANGUAGES = {"ar", "fa", "he", "ur", "ps", "sd", "ug", "yi"}
BARE_APOSTROPHE = re.compile(r"(?<!\\)'")
CATALOG = Path("localization/locales.json")
EXISTING = {"de", "en"}
RESOURCE_TYPES = {"string", "plurals", "string-array"}
TOKEN = re.compile(
    r"%(?:(?P<index>[1-9]\d*)\$)?(?P<flags>[-#+0,(<]*)(?:\d+)?"
    r"(?:\.\d+)?(?P<conversion>[tT][a-zA-Z]|[bBhHsScCdoxXeEfgGaA%n])"
)
LOCALE_DIR = re.compile(r"values-(?:[a-z]{2,3}(?:-r[A-Z]{2})?|b\+[A-Za-z0-9+]+)$")
TAG = re.compile(r"[a-z]{2,3}(?:-[A-Z][a-z]{3})?(?:-[A-Z]{2})?")
REFERENCE = re.compile(r"@(?:[\w.]+:)?string/[\w.]+")
PLURALS = {
    "ar": {"zero", "one", "two", "few", "many", "other"},
    "ru": {"one", "few", "many", "other"},
    "uk": {"one", "few", "many", "other"},
    "pl": {"one", "few", "many", "other"},
    "cs": {"one", "few", "other"},  # Android quantities are integers
    "ro": {"one", "few", "other"},
    "zh": {"other"}, "ja": {"other"}, "ko": {"other"},
    "id": {"other"}, "vi": {"other"}, "th": {"other"},
}


def text(node: ET.Element) -> str:
    return "".join(node.itertext()).strip()


def kind(node: ET.Element) -> str:
    return node.get("type", "") if node.tag == "item" else node.tag


def localizable(node: ET.Element) -> bool:
    if node.get("translatable") == "false":
        return False
    # Resource aliases follow the referred localized value automatically.
    return not (kind(node) == "string" and not len(node) and REFERENCE.fullmatch(text(node)))


def load_resources(directory: Path) -> dict[tuple[str, str], ET.Element]:
    out = {}
    for path in sorted(directory.glob("*.xml")):
        root = ET.parse(path).getroot()
        if root.tag != "resources":
            raise ValueError(f"{path}: expected resources root")
        for node in root:
            resource_type = kind(node)
            if resource_type not in RESOURCE_TYPES:
                continue
            name = node.get("name")
            if not name:
                raise ValueError(f"{path}: unnamed {resource_type}")
            key = (resource_type, name)
            if key in out:
                raise ValueError(f"{path}: duplicate {resource_type}/{name}")
            out[key] = node
    return out


def formats(node: ET.Element, formatted: bool = True) -> Counter:
    if not formatted or node.get("formatted") == "false":
        return Counter()
    ordinary = 0
    last = None
    result = Counter()
    for match in TOKEN.finditer(text(node)):
        conversion = match["conversion"]
        if conversion in {"%", "n"}:
            result[(0, conversion)] += 1
            continue
        if "<" in match["flags"]:
            if last is None:
                raise ValueError("relative format argument without previous argument")
            index = last
        elif match["index"]:
            index = int(match["index"])
        else:
            ordinary += 1
            index = ordinary
        last = index
        result[(index, conversion)] += 1
    return result


def markup(node: ET.Element) -> Counter:
    return Counter(
        (child.tag, tuple(sorted(child.attrib.items())))
        for child in node.iter() if child is not node
    )


def android_escaping(value: str) -> list[str]:
    """AAPT2 rejects bare apostrophes and treats a leading @ or ? as a resource reference."""
    errors = []
    stripped = value.strip()
    quoted = len(stripped) >= 2 and stripped[0] == '"' and stripped[-1] == '"'
    if BARE_APOSTROPHE.search(value) and not quoted:
        errors.append("unescaped apostrophe (use \u2019 or \\')")
    if stripped[:1] in {"@", "?"}:
        errors.append("leading @ or ? must be escaped")
    return errors


def compare_text(source: ET.Element, translated: ET.Element, formatted: bool = True) -> list[str]:
    errors = []
    if not text(translated):
        errors.append("empty value")
    errors.extend(android_escaping("".join(translated.itertext())))
    if formats(source, formatted) != formats(translated, formatted):
        errors.append("format arguments differ")
    if markup(source) != markup(translated):
        errors.append("inline markup differs")
    if source.get("formatted") == "false" and translated.get("formatted") != "false":
        errors.append("formatted=false not preserved")
    return errors


def plural_items(node: ET.Element) -> dict[str, ET.Element]:
    result = {}
    for item in node:
        quantity = item.get("quantity")
        if item.tag != "item" or quantity not in {"zero", "one", "two", "few", "many", "other"} or quantity in result:
            raise ValueError("invalid or duplicate plural quantity")
        result[quantity] = item
    if "other" not in result:
        raise ValueError("plural has no other quantity")
    return result


def validate_entry(source: ET.Element, translated: ET.Element, tag: str) -> list[str]:
    if not localizable(translated):
        return ["translation must be a localizable value"]
    formatted = source.get("formatted") != "false"
    if kind(source) == "string":
        return compare_text(source, translated, formatted)
    if kind(source) == "string-array":
        if len(source) != len(translated):
            return ["array length differs"]
        errors = []
        for i, (src, dst) in enumerate(zip(source, translated)):
            if src.tag != "item" or dst.tag != "item":
                errors.append(f"array item {i}: invalid tag")
            errors.extend(f"array item {i}: {e}" for e in compare_text(src, dst, formatted))
        return errors
    src = plural_items(source)
    dst = plural_items(translated)
    required = PLURALS.get(tag.split("-")[0], {"one", "other"})
    errors = []
    if required - dst.keys():
        errors.append("missing plural quantities: " + ", ".join(sorted(required - dst.keys())))
    for quantity, value in dst.items():
        errors.extend(f"{quantity}: {e}" for e in compare_text(src.get(quantity, src["other"]), value, formatted))
    return errors


def qualifier(tag: str) -> str:
    if tag == "id":
        return "values-in"  # Android's legacy Indonesian resource code
    parts = tag.split("-")
    if len(parts) == 1:
        return "values-" + tag
    if len(parts) == 2 and len(parts[1]) == 2:
        return "values-" + parts[0] + "-r" + parts[1]
    return "values-b+" + "+".join(parts)


def registry_tags(path: Path, name: str = "UI_LANGUAGE_TAGS") -> list[str]:
    source = path.read_text(encoding="utf-8")
    match = re.search(r"val\s+" + name + r"\s*:\s*List<String>\s*=\s*listOf\(([^)]*)\)", source, re.S)
    if not match:
        raise ValueError(name + " registry missing")
    tags = re.findall(r'"([^"]+)"', match.group(1))
    if re.sub(r'"[^"]+"|[\s,]', "", match.group(1)):
        raise ValueError("registry must contain only literal tags")
    return tags


def audit(root: Path, missing_tag: str | None = None) -> tuple[list[dict], list[str], list[dict]]:
    errors = []
    catalogue = json.loads((root / CATALOG).read_text(encoding="utf-8"))
    if catalogue.get("schema") != 1:
        raise ValueError("unsupported locale catalogue schema")
    locales = catalogue["locales"]
    tags = [row["tag"] for row in locales]
    directories = [row["qualifier"] for row in locales]
    if len(tags) != len(set(tags)) or len(directories) != len(set(directories)):
        errors.append("duplicate locale tag or resource qualifier")
    if any(not TAG.fullmatch(row["tag"]) or row["qualifier"] != qualifier(row["tag"]) or type(row["enabled"]) is not bool for row in locales):
        raise ValueError("invalid locale tag, qualifier or enabled flag")
    if any(row.get("delivery", "builtin") not in {"builtin", "pack"} for row in locales):
        raise ValueError("invalid locale delivery (builtin or pack)")
    packed = {row["tag"] for row in locales if row.get("delivery", "builtin") == "pack"}
    if packed & EXISTING:
        errors.append("German and English must stay built into the APK")
    active = [row["tag"] for row in locales if row["enabled"]]
    if not EXISTING <= set(active):
        errors.append("existing German and English locales must remain enabled")
    rtl = [tag for tag in active if tag.split("-")[0] in RTL_LANGUAGES]
    manifest = root / MANIFEST
    manifest_text = manifest.read_text(encoding="utf-8") if manifest.exists() else ""
    if rtl and not re.search(r'android:supportsRtl\s*=\s*"true"', manifest_text):
        errors.append("right-to-left locale enabled (" + ", ".join(rtl) + ") without android:supportsRtl=\"true\"; "
                      "enable it together with a mirrored-layout review")
    if registry_tags(root / REGISTRY) != active:
        errors.append("UI_LANGUAGE_TAGS differs from enabled locales.json order")
    builtin = [tag for tag in active if tag not in packed]
    if packed and registry_tags(root / REGISTRY, "BUILTIN_UI_LANGUAGE_TAGS") != builtin:
        errors.append("BUILTIN_UI_LANGUAGE_TAGS differs from the enabled builtin locales in locales.json")
    if missing_tag is not None and missing_tag not in tags:
        raise ValueError(f"unknown locale {missing_tag}")

    all_source = load_resources(root / RES / "values")
    source = {key: node for key, node in all_source.items() if localizable(node)}
    if not source:
        raise ValueError("default resource catalogue is empty")
    resources = root / RES
    for folder in resources.iterdir():
        if folder.is_dir() and LOCALE_DIR.fullmatch(folder.name) and folder.name not in directories:
            errors.append(f"unregistered Android locale directory: {folder.name}")
    pending_root = root / "localization/pending"
    if pending_root.exists():
        for folder in pending_root.iterdir():
            if folder.is_dir() and folder.name not in tags:
                errors.append(f"unregistered pending locale: {folder.name}")
    packs_root = root / "localization/packs"
    if packs_root.exists():
        for folder in packs_root.iterdir():
            if folder.is_dir() and folder.name not in packed:
                errors.append(f"language pack folder without pack delivery: {folder.name}")

    reports, missing = [], []
    for row in locales:
        tag = row["tag"]
        enabled = row["enabled"]
        in_res = load_resources(resources / row["qualifier"])
        in_pack = load_resources(packs_root / tag)
        pending = load_resources(pending_root / tag)
        if tag in packed:
            if in_res:
                errors.append(f"{tag}: pack locale must not be in Android resources (APK size)")
            published = in_pack
        else:
            if in_pack:
                errors.append(f"{tag}: builtin locale must not have a language pack folder")
            published = in_res
        if not enabled and published:
            errors.append(f"{tag}: unfinished locale is already published")
        if enabled and pending:
            errors.append(f"{tag}: enabled locale still contains pending translations")
        target = published if enabled else pending
        known = target.keys() & source.keys()
        unchanged = {key for key in known if text(source[key]) == text(target[key])}
        absent = source.keys() - known
        reports.append({
            "tag": tag, "enabled": enabled, "translated_entries": len(known),
            "total": len(source), "missing": len(absent), "unchanged": len(unchanged),
        })
        if missing_tag == tag:
            missing = [{"type": key[0], "name": key[1],
                        "xml": ET.tostring(source[key], encoding="unicode")}
                       for key in sorted(absent)]
        # Keep legacy en/de behavior while new locales have a strict gate.
        # Existing English overrides/defaults can legitimately differ from the
        # default source layout; separate audits can tighten the legacy policy.
        if tag in EXISTING:
            continue
        for key in sorted(target.keys() - source.keys()):
            errors.append(f"{tag}/{key[0]}/{key[1]}: unknown or non-translatable resource")
        for key in sorted(known):
            try:
                for problem in validate_entry(source[key], target[key], tag):
                    errors.append(f"{tag}/{key[0]}/{key[1]}: {problem}")
            except ValueError as exc:
                errors.append(f"{tag}/{key[0]}/{key[1]}: {exc}")
        if enabled:
            if absent:
                errors.append(f"{tag}: {len(absent)} missing resources; cannot enable")
            # Some words (e.g. codec names) are legitimately identical. Review
            # those individually instead of treating copied English as progress.
            reviewed = set(row.get("reviewed_unchanged", []))
            remaining = {"/".join(key) for key in unchanged} - reviewed
            stale = reviewed - {"/".join(key) for key in unchanged}
            if remaining:
                errors.append(f"{tag}: {len(remaining)} identical values require explicit review")
            if stale:
                errors.append(f"{tag}: {len(stale)} stale unchanged-value review entries")
    return reports, errors, missing


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--report", action="store_true", help="print per-locale coverage")
    parser.add_argument("--missing", metavar="TAG", help="output missing resources as JSON lines")
    args = parser.parse_args()
    try:
        reports, errors, missing = audit(args.root, args.missing)
    except (ValueError, KeyError, TypeError, OSError, ET.ParseError) as exc:
        print(f"localization: {exc}", file=sys.stderr)
        return 1
    if args.missing:
        for entry in missing:
            print(json.dumps(entry, ensure_ascii=False))
    elif args.report or not errors:
        for row in reports:
            print(f"{row['tag']:8} {'enabled' if row['enabled'] else 'pending':7} "
                  f"{row['translated_entries']:5}/{row['total']} "
                  f"(missing {row['missing']}, identical {row['unchanged']})")
    for error in errors:
        print(error, file=sys.stderr)
    return int(bool(errors))


if __name__ == "__main__":
    sys.exit(main())
