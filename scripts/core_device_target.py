"""Select exactly one authorized ADB target for a requested ABI and page size."""
import argparse
import os
import re
import subprocess

ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
SERIAL = re.compile(r"[A-Za-z0-9][A-Za-z0-9._:\[\]-]*\Z")
ABI_TOKEN = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]*\Z")
PAGE_TOKEN = re.compile(r"[1-9][0-9]{0,8}\Z")
TRANSPORT_TOKEN = re.compile(r"[1-9][0-9]{0,19}\Z")


def adb_output(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=15).removesuffix("\n")


def device_inventory(query):
    lines = query("devices", "-l").splitlines()
    if not lines or lines[0].strip() != "List of devices attached":
        raise ValueError("Unexpected ADB device inventory")
    devices = {}
    transports = set()
    for line in lines[1:]:
        if not line.strip():
            continue
        fields = line.split()
        if len(fields) < 2 or not SERIAL.fullmatch(fields[0]) or fields[0] in devices:
            raise ValueError("Malformed or duplicate ADB device")
        state = fields[1]
        transport = None
        if state == "device":
            tokens = [field.partition(":")[2] for field in fields[2:]
                      if field.partition(":")[0] == "transport_id"]
            if (len(tokens) != 1 or not TRANSPORT_TOKEN.fullmatch(tokens[0])
                    or int(tokens[0]) > (1 << 64) - 1 or tokens[0] in transports):
                raise ValueError("Missing, malformed or duplicate ADB transport ID")
            transport = tokens[0]
            transports.add(transport)
        devices[fields[0]] = (state, transport)
    return devices


def observe_target(candidate, transport, abi, query):
    # A serial can be reused after disconnect; the server's transport ID cannot
    # be silently redirected to a replacement connection during these queries.
    prefix = ("-t", transport)
    if query(*prefix, "get-serialno") != candidate:
        raise ValueError("ADB target identity changed")
    abis = query(*prefix, "shell", "getprop", "ro.product.cpu.abilist").split(",")
    if any(not ABI_TOKEN.fullmatch(token) for token in abis) or len(set(abis)) != len(abis):
        raise ValueError("Malformed ADB ABI list")
    page = None
    if abi in abis:
        raw_page = query(*prefix, "shell", "getconf", "PAGE_SIZE")
        if not PAGE_TOKEN.fullmatch(raw_page):
            raise ValueError("Malformed ADB page size")
        page = int(raw_page)
        if page & (page - 1):
            raise ValueError("Invalid ADB page size")
    if query(*prefix, "get-serialno") != candidate:
        raise ValueError("ADB target identity changed")
    return tuple(abis), page


def select_target(abi, page_size, serial=None, query=adb_output):
    if abi not in ABIS or type(page_size) is not int or page_size not in (4096, 16384):
        raise ValueError("Invalid target ABI or page size")
    if page_size == 16384 and abi != "arm64-v8a":
        raise ValueError("16 KiB qualification is required only for ARM64")
    if serial is not None and (not isinstance(serial, str) or not SERIAL.fullmatch(serial)):
        raise ValueError("Invalid ADB serial")

    def authorized():
        devices = device_inventory(query)
        candidates = [serial] if serial is not None else sorted(devices)
        return tuple((candidate, devices[candidate][1]) for candidate in candidates
                     if devices.get(candidate, (None, None))[0] == "device")

    candidates = authorized()
    observed = {(candidate, transport): observe_target(candidate, transport, abi, query)
                for candidate, transport in candidates}
    matches = [candidate for (candidate, _), (abis, page) in observed.items()
               if abi in abis and page == page_size]
    if len(matches) != 1:
        raise ValueError("Expected exactly one authorized device matching ABI and page size; configure ANDROID_SERIAL when ambiguous")
    # Automatic selection also depends on all non-matching authorized devices.
    # Re-observe them, not only the selected serial, and bracket with inventories.
    if authorized() != candidates:
        raise ValueError("ADB authorized device inventory changed during selection")
    if any(observe_target(candidate, transport, abi, query) != observed[candidate, transport]
           for candidate, transport in candidates):
        raise ValueError("ADB target properties changed during selection")
    if authorized() != candidates:
        raise ValueError("ADB authorized device inventory changed during selection")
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
