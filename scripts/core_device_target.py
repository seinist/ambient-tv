"""Select exactly one authorized ADB target for a requested ABI and page size."""
import argparse
import os
import re
import subprocess

ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
SERIAL = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:\[\]-]*\Z")


def adb_output(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=15).strip()


def select_target(abi, page_size, serial=None, query=adb_output):
    if abi not in ABIS or type(page_size) is not int or page_size not in (4096, 16384):
        raise ValueError("Invalid target ABI or page size")
    if page_size == 16384 and abi != "arm64-v8a":
        raise ValueError("16 KiB qualification is required only for ARM64")
    if serial is not None and not SERIAL.fullmatch(serial):
        raise ValueError("Invalid ADB serial")
    lines = query("devices").splitlines()
    if not lines or lines[0].strip() != "List of devices attached":
        raise ValueError("Unexpected ADB device inventory")
    devices = {}
    for line in lines[1:]:
        if not line.strip():
            continue
        fields = line.split()
        if len(fields) < 2 or not SERIAL.fullmatch(fields[0]) or fields[0] in devices:
            raise ValueError("Malformed or duplicate ADB device")
        devices[fields[0]] = fields[1]
    candidates = [serial] if serial is not None else sorted(devices)
    matches = []
    for candidate in candidates:
        if devices.get(candidate) != "device":
            continue
        prefix = ("-s", candidate)
        if query(*prefix, "get-serialno") != candidate:
            raise ValueError("ADB target identity changed")
        abis = query(*prefix, "shell", "getprop", "ro.product.cpu.abilist").split(",")
        if abi not in abis:
            continue
        page = query(*prefix, "shell", "getconf", "PAGE_SIZE")
        if page == str(page_size):
            matches.append(candidate)
    if len(matches) != 1:
        raise ValueError("Expected exactly one authorized device matching ABI and page size; configure ANDROID_SERIAL when ambiguous")
    return matches[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--abi", required=True, choices=ABIS)
    parser.add_argument("--page-size", required=True, type=int, choices=(4096, 16384))
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL") or None)
    args = parser.parse_args()
    print(select_target(args.abi, args.page_size, args.serial))


if __name__ == "__main__":
    main()
