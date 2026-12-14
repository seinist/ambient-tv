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
            if args == ("devices", "-l"):
                return "List of devices attached\n" + "\n".join(f"{name}\t{state} transport_id:{index + 1}" for index, (name, state, _, _) in enumerate(devices))
            self.assertEqual(args[0], "-t")
            name, state, abis, page = devices[int(args[1]) - 1]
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
    printf 'List of devices attached\\narm4\\tdevice transport_id:1\\narm16\\tdevice transport_id:2\\n'
else
    [ "$1" = -t ]
    case "$2" in 1) serial=arm4 ;; 2) serial=arm16 ;; *) exit 98 ;; esac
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


    def test_inventory_and_properties_revalidated(self):
        stable = [("one", "device", "arm64-v8a", 4096),
                  ("two", "device", "arm64-v8a", 16384)]
        for change in ("added", "removed", "unauthorized", "final-inventory",
                       "selected-page", "other-page", "other-abi", "serial"):
            with self.subTest(change=change):
                inventories = 0
                def query(*args):
                    nonlocal inventories
                    if args == ("devices", "-l"):
                        inventories += 1
                        devices = stable
                        if inventories >= 2:
                            if change == "added" or (change == "final-inventory" and inventories == 3):
                                devices = stable + [("three", "device", "arm64-v8a", 4096)]
                            elif change == "removed":
                                devices = stable[:1]
                            elif change == "unauthorized":
                                devices = [("one", "unauthorized", "arm64-v8a", 4096), stable[1]]
                        return self.query(devices)(*args)
                    if inventories >= 2:
                        if change == "selected-page" and args[1:] == ("1", "shell", "getconf", "PAGE_SIZE"):
                            return "16384"
                        if change == "other-page" and args[1:] == ("2", "shell", "getconf", "PAGE_SIZE"):
                            return "4096"
                        if change == "other-abi" and args[1:] == ("2", "shell", "getprop", "ro.product.cpu.abilist"):
                            return "x86"
                        if change == "serial" and args[1:] == ("1", "get-serialno"):
                            return "different"
                    return self.query(stable)(*args)
                with self.assertRaises(ValueError):
                    select_target("arm64-v8a", 4096, query=query)

    def test_malformed_properties_and_serial_change(self):
        for abis in ("", "arm64-v8a,", "arm64-v8a,arm64-v8a", "arm64-v8a,x86\n",
                     "arm64-v8a, x86"):
            with self.subTest(abis=abis), self.assertRaises(ValueError):
                select_target("arm64-v8a", 4096, query=self.query([("one", "device", abis, 4096)]))
        for page in ("", "04096", "4096\n", "4096 extra", "4097", "-4096", "0"):
            with self.subTest(page=page), self.assertRaises(ValueError):
                select_target("arm64-v8a", 4096, query=self.query([("one", "device", "arm64-v8a", page)]))
        base = self.query([("one", "device", "arm64-v8a", 4096)])
        serial_queries = 0
        def query(*args):
            nonlocal serial_queries
            if args[-1] == "get-serialno":
                serial_queries += 1
                if serial_queries == 2:
                    return "different"
            return base(*args)
        with self.assertRaises(ValueError):
            select_target("arm64-v8a", 4096, query=query)

    def test_transport_identity_and_inventory_validation(self):
        stable = [("one", "device", "arm64-v8a", 4096)]
        base = self.query(stable)
        for changed_at in (2, 3):
            for explicit in (None, "one"):
                inventories = 0
                def query(*args):
                    nonlocal inventories
                    answer = base(*args)
                    if args == ("devices", "-l"):
                        inventories += 1
                        if inventories >= changed_at:
                            return answer.replace("transport_id:1", "transport_id:42")
                    return answer
                with self.subTest(changed_at=changed_at, explicit=explicit), self.assertRaises(ValueError):
                    select_target("arm64-v8a", 4096, explicit, query)
        for suffix in ("", "transport_id:0", "transport_id:01", "transport_id:-1",
                       "transport_id:18446744073709551616", "transport_id:1 transport_id:2",
                       "transport_id:1\ntwo device transport_id:1"):
            inventory = "List of devices attached\none device " + suffix
            with self.subTest(suffix=suffix), self.assertRaises(ValueError):
                select_target("arm64-v8a", 4096, query=lambda *args: inventory)

    def test_explicit_target_ignores_unrelated_changes(self):
        stable = [("one", "device", "arm64-v8a", 4096)]
        inventories = 0
        def query(*args):
            nonlocal inventories
            if args == ("devices", "-l"):
                inventories += 1
                devices = stable + ([("two", "device", "arm64-v8a", 4096)] if inventories > 1 else [])
                return self.query(devices)(*args)
            return self.query(stable)(*args)
        self.assertEqual(select_target("arm64-v8a", 4096, "one", query), "one")
        self.assertEqual(inventories, 3)


if __name__ == "__main__":
    unittest.main()
