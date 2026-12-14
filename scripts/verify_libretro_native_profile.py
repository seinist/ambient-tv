"""Verify the flags on the configured native LibretroDroid Ninja target."""
import argparse
import json
from pathlib import Path
import subprocess
import shlex

from core_build_policy import audit_commands
from core_acceleration_audit import build_commands, DRIVER
from core_link_evidence import output_file, target_commands


def verify(commands, profile, cwd, root):
    libraries = set()
    for driver, args, directory in build_commands(commands, cwd, root, strict=True):
        if DRIVER.fullmatch(driver) and "-shared" in args:
            output = output_file(args, directory)
            if output is not None and output.name == "liblibretrodroid.so":
                libraries.add(output)
    if len(libraries) != 1:
        raise ValueError("Expected exactly one LibretroDroid shared-link command")
    scoped, evidence = target_commands(commands, cwd, root, next(iter(libraries)))
    if evidence["unresolved_local_inputs"]:
        raise ValueError(f"Native target has unaudited local inputs: {evidence['unresolved_local_inputs']}")
    return {**evidence, **audit_commands(commands, profile, cwd, root, scoped_commands=scoped)}


def ninja_target_commands(ninja, directory, root):
    """Expand response files but preserve Ninja's dependency-first command order."""
    def query(*args):
        return subprocess.check_output(
            [str(ninja), "-C", str(directory), "-t", *args], text=True)

    # compdb follows manifest/rule order, not build order. -t commands gives
    # dependency order but can reference response files removed after a build.
    # Join raw and expanded database entries by their exact edge identity.
    expanded = {}
    for entry in json.loads(query("compdb", "-x")):
        key = (entry["directory"], entry["output"], entry["file"])
        command = entry["command"]
        if key in expanded and expanded[key] != command:
            raise ValueError("Ambiguous expanded Ninja command")
        expanded[key] = command
    by_command = {}
    targets = set()
    for entry in json.loads(query("compdb")):
        key = (entry["directory"], entry["output"], entry["file"])
        raw = entry["command"]
        if key not in expanded:
            raise ValueError("Missing expanded Ninja command")
        if not raw:
            continue
        command = "cd " + shlex.quote(entry["directory"]) + " && " + expanded[key]
        by_command.setdefault(raw, set()).add(command)
        if Path(entry["output"]).name == "liblibretrodroid.so":
            for driver, args, cwd in build_commands(command, directory, root, strict=True):
                if DRIVER.fullmatch(driver) and "-shared" in args:
                    output = output_file(args, cwd)
                    if output is not None and output == (Path(entry["directory"]) / entry["output"]).resolve():
                        targets.add(entry["output"])
    if len(targets) != 1:
        raise ValueError("Expected exactly one LibretroDroid Ninja target")
    ordered = []
    for raw in query("commands", next(iter(targets))).splitlines():
        matches = by_command.get(raw, set())
        if len(matches) > 1:
            raise ValueError("Ambiguous ordered Ninja command")
        # compdb omits edges without explicit inputs (e.g. generated files).
        # Preserve these raw commands in order. Recognized compiler/archive
        # commands still undergo strict parsing; missing response files or
        # unresolved linked inputs cannot silently become accepted evidence.
        ordered.append(next(iter(matches)) if matches else
                       "cd " + shlex.quote(str(directory)) + " && " + raw)
    return "\n".join(ordered)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ninja", type=Path, required=True)
    parser.add_argument("--build-dir", type=Path, required=True)
    parser.add_argument("--profile", choices=("o3", "thinlto", "o3-thinlto"), required=True)
    parser.add_argument("--root", type=Path, default=Path.cwd())
    args = parser.parse_args()
    directory = args.build_dir.resolve()
    commands = ninja_target_commands(args.ninja.resolve(), directory, args.root)
    print(json.dumps(verify(commands, args.profile, directory, args.root), indent=2))


if __name__ == "__main__":
    main()
