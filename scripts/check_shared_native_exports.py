#!/usr/bin/env python3
"""Verify exported registration symbols that a DEX-isolated module ABI needs."""
import re
import subprocess
import tempfile

# The Libretro frontend DEX binds the host-owned librashader resolver.
LIBRETRO = {"Java_com_swordfish_libretrodroid_LibretroDroid_ambientBindSharedShader"}


def symbols(data):
    with tempfile.NamedTemporaryFile() as binary:
        binary.write(data)
        binary.flush()
        out = subprocess.check_output(["readelf", "--dyn-syms", "--wide", binary.name], text=True)
    return {match[1].split("@")[0] for line in out.splitlines()
            if (match := re.search(r"\b(?:GLOBAL|WEAK)\s+DEFAULT\s+\d+\s+(\S+)", line))}


def require_exports(data, required, label):
    missing = required - symbols(data)
    if missing:
        raise ValueError(f"{label}: missing exports {sorted(missing)}")
