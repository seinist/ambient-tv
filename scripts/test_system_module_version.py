import tempfile
import unittest
from pathlib import Path
import zipfile

import system_module_version as version


class SystemModuleVersionTest(unittest.TestCase):
    def test_reserved_integer_namespace(self):
        self.assertTrue(version.stamped(version.new_stamp()))
        self.assertTrue(version.stamped(version.BASE + version.MIN_MS))
        self.assertTrue(version.stamped(version.BASE + version.MAX_MS))
        for value in (True, 1800000000, 50658624014, str(version.new_stamp()), version.BASE, version.BASE + version.MAX_MS + 1):
            self.assertFalse(version.stamped(value))

    def test_all_apks_must_share_an_exact_stamp(self):
        with tempfile.TemporaryDirectory() as folder:
            a, b = [Path(folder) / name for name in ("a.apk", "b.apk")]
            stamp = version.new_stamp()

            def write(path, value):
                with zipfile.ZipFile(path, "w") as apk:
                    apk.writestr(version.ASSET, value)

            write(a, f"{stamp}\n")
            write(b, str(stamp))
            self.assertEqual(stamp, version.apk_stamp([a, b]))
            write(b, str(stamp + 1))
            with self.assertRaises(ValueError):
                version.apk_stamp([a, b])
            for value in ("0", "1800000000", f" {stamp}", f"{stamp}x"):
                write(b, value)
                with self.assertRaises(ValueError):
                    version.apk_stamp([a, b])
            with zipfile.ZipFile(b, "w"):
                pass
            with self.assertRaises(ValueError):
                version.apk_stamp([a, b])
            with self.assertRaises(ValueError):
                version.apk_stamp([])
