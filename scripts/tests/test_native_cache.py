import fcntl
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import native_cache as cache
import vlc_download_cache as downloads


class NativeCacheTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve() / ".native"
        self.root.mkdir()

    def tree(self, n, experimental=True):
        p = self.root / ("libvlcjni" + ("-ahb-experimental" if experimental else "")
                         + f"-{n:016x}-{'a' * 16}")
        p.mkdir()
        (p / "payload").write_text("data")
        stamp = p / cache.STAMP
        stamp.touch()
        os.utime(stamp, (n + 1, n + 1))
        return p

    def cli(self, *args, pass_fds=()):
        return subprocess.run([sys.executable, cache.__file__, *args, "--root",
                               str(self.root)], capture_output=True, text=True,
                              pass_fds=pass_fds)

    def test_retention_and_dry_run(self):
        old, middle, newest = [self.tree(i) for i in range(3)]
        other = self.tree(3, False)
        unknown = self.root / "mpv-android"
        unknown.mkdir()
        self.assertEqual(self.cli("prune", "--dry-run").returncode, 0)
        self.assertTrue(old.exists())
        self.assertEqual(self.cli("prune").returncode, 0)
        self.assertFalse(old.exists())
        for p in (middle, newest, other, unknown):
            self.assertTrue(p.exists())

    def test_active_reservation_and_budget(self):
        old, middle, newest = [self.tree(i) for i in range(3)]
        entries = [cache.Entry(p, "experimental", i, 25 * cache.GIB)
                   for i, p in enumerate((old, middle, newest))]
        self.assertEqual({e.path for e in cache.plan(entries, old, 2, 25 * cache.GIB)},
                         {middle, newest})
        future = self.root / ("libvlcjni-ahb-experimental-" + "f"*16 + "-" + "a"*16)
        self.assertEqual({e.path for e in cache.plan(entries, future, 2, 50 * cache.GIB)},
                         {old, middle})

    def test_lock_and_inherited_lock(self):
        tree = self.tree(1)
        with (self.root / cache.LOCK).open("a+b") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            self.assertNotEqual(self.cli("prune", "--all").returncode, 0)
            self.assertTrue(tree.exists())
            fd = lock.fileno()
            result = self.cli("prune", "--active", str(tree), "--lock-fd",
                              str(fd), pass_fds=(fd,))
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertNotEqual(self.cli("prune", "--all").returncode, 0)
        self.assertEqual(self.cli("prune", "--all").returncode, 0)
        self.assertFalse(tree.exists())

    def test_symlink_and_unmanaged_survive_purge(self):
        outside = Path(self.temp.name) / "outside"
        outside.mkdir()
        (outside / "keep").touch()
        link = self.root / ("libvlcjni-" + "f"*16 + "-" + "b"*16)
        link.symlink_to(outside, target_is_directory=True)
        fixed = self.root / "libvlcjni-ahb-experimental"
        fixed.mkdir()
        victim = self.tree(1)
        self.assertEqual(self.cli("prune", "--all").returncode, 0)
        self.assertFalse(victim.exists())
        self.assertTrue(link.is_symlink())
        self.assertTrue((outside / "keep").exists())
        self.assertTrue(fixed.exists())

    def test_explicit_hash_named_root_is_protected(self):
        tree = self.tree(1)
        other = self.tree(2)
        result = self.cli("protect", "--active", str(tree))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.cli("prune", "--all").returncode, 0)
        self.assertTrue(tree.exists())
        self.assertFalse(other.exists())
        self.assertIn("caller-owned", self.cli("status").stdout)

    def test_shell_inherited_lock(self):
        tree = self.tree(1)
        script = """set -eu
exec {fd}>>"$1/vlc-build.lock"
flock -x "$fd"
python3 "$2" prune --root "$1" --active "$3" --lock-fd "$fd"
if python3 "$2" prune --root "$1" --all; then exit 1; fi
"""
        result = subprocess.run(["bash", "-c", script, "_", str(self.root),
                                 cache.__file__, str(tree)], capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(tree.exists())

    def test_monogram_scope_preserves_active_and_uses_own_lock(self):
        folder = self.root / "monogram-aar-cache"
        folder.mkdir()
        entries = []
        for n in range(3):
            path = folder / f"{n:064x}"
            path.mkdir()
            (path / "payload").write_text("data")
            os.utime(path, (n + 1, n + 1))
            entries.append(path)
        vlc = self.tree(1)
        with (self.root / cache.MONOGRAM_LOCK).open("a+b") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            self.assertNotEqual(self.cli("prune", "--scope", "monogram", "--all").returncode, 0)
            result = self.cli("prune", "--scope", "monogram", "--active", str(entries[0]),
                              "--lock-fd", str(lock.fileno()), pass_fds=(lock.fileno(),))
            self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(entries[0].exists())
        self.assertFalse(entries[1].exists())
        self.assertTrue(entries[2].exists())
        self.assertTrue(vlc.exists())
        self.assertEqual(self.cli("prune", "--scope", "monogram", "--all").returncode, 0)
        self.assertTrue(vlc.exists())
        self.assertFalse(entries[0].exists())
        self.assertFalse(entries[2].exists())

    def test_aggregate_target_is_soft_and_other_lock_is_nonblocking(self):
        self.assertEqual(cache.effective_budget(50, 50, 9), 41)
        self.assertEqual(cache.effective_budget(5, 50, 49), 1)
        self.assertEqual(cache.effective_budget(5, 50, 60), 0)
        self.assertEqual(cache.effective_budget(5, 50, None), 5)
        with (self.root / cache.MONOGRAM_LOCK).open("a+b") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            self.assertIsNone(cache.other_usage(self.root, "vlc"))
        self.assertEqual(cache.other_usage(self.root, "vlc"), 0)

    def test_nested_mount_is_never_a_managed_victim(self):
        tree = self.tree(1)
        with mock.patch.object(cache, "mountpoints", return_value=[tree / "mount"]):
            self.assertEqual(cache.scan(self.root), [])
        self.assertTrue(tree.exists())

    def test_invalid_policy(self):
        p = self.tree(1)
        self.assertNotEqual(self.cli("prune", "--all", "--keep", "0").returncode, 0)
        self.assertTrue(p.exists())


class VerifiedDownloadsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.recipes = root / "src"
        self.package = self.recipes / "foo"
        self.package.mkdir(parents=True)
        self.tarballs = root / "tarballs"
        self.tarballs.mkdir()
        self.pool = root / "downloads"
        self.name = "foo.tar.xz"
        self.data = b"pinned archive"
        self.digest = hashlib.sha512(self.data).hexdigest()
        (self.package / "SHA512SUMS").write_text(f"{self.digest}  {self.name}\n")

    def test_share_only_verified_archives(self):
        src = self.tarballs / self.name
        src.write_bytes(self.data)
        (self.tarballs / "unknown.tar.xz").write_bytes(b"unknown")
        downloads.transfer("publish", self.recipes, self.tarballs, self.pool, 100)
        self.assertEqual(list(self.pool.iterdir()), [self.pool / self.digest])
        src.unlink()
        downloads.transfer("seed", self.recipes, self.tarballs, self.pool, 100)
        self.assertEqual(src.read_bytes(), self.data)
        src.write_bytes(b"locally modified")
        self.assertEqual((self.pool / self.digest).read_bytes(), self.data)

    def test_corruption_and_existing_archive(self):
        src = self.tarballs / self.name
        src.write_bytes(b"bad")
        downloads.transfer("publish", self.recipes, self.tarballs, self.pool, 100)
        self.assertFalse((self.pool / self.digest).exists())
        (self.pool / self.digest).write_bytes(b"bad cache")
        downloads.transfer("seed", self.recipes, self.tarballs, self.pool, 100)
        self.assertEqual(src.read_bytes(), b"bad")
        src.unlink()
        downloads.transfer("seed", self.recipes, self.tarballs, self.pool, 100)
        self.assertFalse(src.exists())
        self.assertFalse((self.pool / self.digest).exists())

    def test_budget_and_unsafe_names(self):
        src = self.tarballs / self.name
        src.write_bytes(self.data)
        (self.package / "SHA512SUMS").write_text(
            f"{self.digest}  {self.name}\n{self.digest}  ../escape\n")
        downloads.transfer("publish", self.recipes, self.tarballs, self.pool, 1)
        self.assertEqual(list(self.pool.iterdir()), [])
        self.assertEqual(downloads.expected_archives(self.recipes),
                         {self.name: self.digest})


if __name__ == "__main__":
    unittest.main()
