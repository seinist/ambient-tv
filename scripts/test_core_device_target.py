import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from core_device_target import ABIS, select_target


class TargetTest(unittest.TestCase):
    def query(self, devices, changed=None):
        def query(*args):
            if args == ("devices",):
                return "List of devices attached\n" + "\n".join(f"{name}\t{state}" for name, state, _, _ in devices)
            self.assertEqual(args[0], "-s")
            name = args[1]
            state, abis, page = next((s, a, p) for n, s, a, p in devices if n == name)
            self.assertEqual(state, "device")
            if args[2:] == ("get-serialno",):
                return changed or name
            if args[2:] == ("shell", "getprop", "ro.product.cpu.abilist"):
                return abis
            if args[2:] == ("shell", "getconf", "PAGE_SIZE"):
                return str(page)
            self.fail(f"Unexpected ADB call {args}")
        return query

    def test_selects_all_abi_page_targets(self):
        devices = [(abi, "device", abi, 4096) for abi in ABIS]
        devices += [("arm16", "device", "arm64-v8a,armeabi-v7a", 16384), ("off", "offline", "arm64-v8a", 4096), ("locked", "unauthorized", "arm64-v8a", 4096)]
        for abi in ABIS:
            with self.subTest(abi=abi):
                self.assertEqual(select_target(abi, 4096, query=self.query(devices)), abi)
        self.assertEqual(select_target("arm64-v8a", 16384, query=self.query(devices)), "arm16")
        for abi in ABIS[1:]:
            with self.assertRaises(ValueError):
                select_target(abi, 16384, query=self.query(devices))

    def test_ambiguity_and_explicit_target(self):
        devices = [("one", "device", "arm64-v8a", 4096), ("two", "device", "arm64-v8a", 4096)]
        with self.assertRaises(ValueError):
            select_target("arm64-v8a", 4096, query=self.query(devices))
        self.assertEqual(select_target("arm64-v8a", 4096, "two", self.query(devices)), "two")
        for serial in ("absent", "-s", "one\nINJECT=1", "one two"):
            with self.subTest(serial=serial), self.assertRaises(ValueError):
                select_target("arm64-v8a", 4096, serial, self.query(devices))
        with self.assertRaises(ValueError):
            select_target("arm64-v8a", 16384, "one", self.query(devices))
        with self.assertRaises(ValueError):
            select_target("arm64-v8a", 4096, "one", self.query(devices, changed="other"))

    def test_cli_with_real_subprocess_and_mock_adb(self):
        with tempfile.TemporaryDirectory() as folder:
            adb = Path(folder) / "adb"
            adb.write_text("""#!/bin/sh
set -eu
if [ "$1" = devices ]; then
    printf 'List of devices attached\\narm4\\tdevice\\narm16\\tdevice\\n'
else
    [ "$1" = -s ]
    serial=$2
    shift 2
    case "$*" in
        get-serialno) echo "$serial" ;;
        'shell getprop ro.product.cpu.abilist') echo arm64-v8a,armeabi-v7a ;;
        'shell getconf PAGE_SIZE')
            if [ "$serial" = arm4 ]; then echo 4096; else echo 16384; fi ;;
        *) exit 99 ;;
    esac
fi
""")
            adb.chmod(0o755)
            env = dict(os.environ, PATH=folder + os.pathsep + os.environ["PATH"])
            env.pop("ANDROID_SERIAL", None)
            command = [sys.executable, str(Path(__file__).with_name("core_device_target.py")), "--abi", "arm64-v8a"]
            for page, target in (("4096", "arm4"), ("16384", "arm16")):
                result = subprocess.run(command + ["--page-size", page], env=env, text=True, capture_output=True, timeout=10)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(result.stdout.strip(), target)
            result = subprocess.run(command + ["--page-size", "16384"], env=dict(env, ANDROID_SERIAL="arm4"), text=True, capture_output=True, timeout=10)
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual(result.stdout, "")

    def test_bad_inventory_or_transport(self):
        for inventory in ("", "wrong header", "List of devices attached\nx", "List of devices attached\nx device\nx offline"):
            with self.subTest(inventory=inventory), self.assertRaises(ValueError):
                select_target("arm64-v8a", 4096, query=lambda *args: inventory)
        with self.assertRaises(ValueError):
            select_target("arm64-v8a", 4096, query=self.query([]))
        def failed(*args):
            raise subprocess.TimeoutExpired("adb", 15)
        with self.assertRaises(subprocess.TimeoutExpired):
            select_target("arm64-v8a", 4096, query=failed)


if __name__ == "__main__":
    unittest.main()
