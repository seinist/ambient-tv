"""Response-file snapshots shared by compiler and linked-output evidence."""
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import core_acceleration_audit as audit


class ResponseSnapshotTest(unittest.TestCase):
    def test_nested_alias_and_hardlink_references_preserve_order_and_budgets(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            leaf = root / "leaf.rsp"
            leaf.write_bytes(b"'a\r\nb' -c #literal")
            (root / "alias.rsp").symlink_to(leaf)
            os.link(leaf, root / "hard.rsp")
            (root / "nested.rsp").write_text("@leaf.rsp @alias.rsp @hard.rsp")
            expected = ["a\nb", "-c", "#literal"] * 3
            self.assertEqual(audit.expand_response(["@nested.rsp"], root, root), expected)
            with patch.object(audit, "RESPONSE_TOTAL_LIMIT", leaf.stat().st_size * 3):
                self.assertEqual(audit.expand_response(["@leaf.rsp", "@alias.rsp", "@hard.rsp"], root, root), expected)
                with self.assertRaisesRegex(ValueError, "byte budget"):
                    audit.expand_response(["@leaf.rsp"] * 4, root, root)
            with patch.object(audit, "RESPONSE_FILE_LIMIT", leaf.stat().st_size - 1):
                with self.assertRaisesRegex(ValueError, "byte budget"):
                    audit.expand_response(["@leaf.rsp"], root, root)

    def test_hardlink_cycles_and_nonregular_or_outside_paths(self):
        with tempfile.TemporaryDirectory() as tmp:
            parent = Path(tmp)
            root = parent / "root"
            root.mkdir()
            a = root / "a.rsp"
            a.write_text("@hard.rsp")
            os.link(a, root / "hard.rsp")
            with self.assertRaisesRegex(ValueError, "cycle"):
                audit.expand_response(["@a.rsp"], root, root)
            (parent / "outside.rsp").write_text("-c outside.c")
            (root / "outside.rsp").symlink_to(parent / "outside.rsp")
            (root / "dangling.rsp").symlink_to(root / "absent")
            (root / "loop.rsp").symlink_to("loop.rsp")
            (root / "directory.rsp").mkdir()
            os.mkfifo(root / "fifo.rsp")
            for name in ("outside", "dangling", "loop", "directory", "fifo"):
                with self.subTest(name=name), self.assertRaises(ValueError):
                    audit.expand_response(["@" + name + ".rsp"], root, root)

    def test_swap_between_observation_and_open_never_credits_new_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            file = root / "args.rsp"
            file.write_text("-c first.c")
            actual_open = os.open
            for kind in ("regular", "fifo", "symlink"):
                with self.subTest(kind=kind):
                    file.unlink(missing_ok=True)
                    file.write_text("-c first.c")
                    (root / "other.rsp").write_text("-c other.c")

                    def opened(path, flags, *args, **kwargs):
                        if path == file:
                            file.unlink()
                            if kind == "regular":
                                file.write_text("-c other.c")
                            elif kind == "fifo":
                                os.mkfifo(file)
                            else:
                                file.symlink_to(root / "other.rsp")
                        return actual_open(path, flags, *args, **kwargs)

                    with patch.object(audit.os, "open", side_effect=opened):
                        with self.assertRaises((ValueError, OSError)):
                            audit.expand_response(["@args.rsp"], root, root)

    def test_earlier_reference_rechecked_after_later_read(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            first, second = root / "first.rsp", root / "second.rsp"
            alias = root / "alias.rsp"
            original = audit.read_response_snapshot
            for mutation in ("rewrite", "replace", "retarget"):
                with self.subTest(mutation=mutation):
                    first.write_text("-c first.c")
                    second.write_text("-o first.o")
                    alias.unlink(missing_ok=True)
                    alias.symlink_to(first)

                    def read(path, identity, limit):
                        data = original(path, identity, limit)
                        if path == second:
                            if mutation == "rewrite":
                                first.write_text("-c other.c")
                            elif mutation == "replace":
                                replacement = root / "replacement"
                                replacement.write_bytes(first.read_bytes())
                                os.replace(replacement, first)
                            else:
                                alias.unlink()
                                alias.symlink_to(second)
                        return data

                    with patch.object(audit, "read_response_snapshot", side_effect=read):
                        with self.assertRaisesRegex(ValueError, "changed"):
                            audit.expand_response(["@alias.rsp", "@second.rsp"], root, root)

    def test_repeated_inode_cannot_supply_different_bytes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            first = root / "first.rsp"
            first.write_text("-c first.c")
            os.link(first, root / "alias.rsp")
            original = audit.read_response_snapshot
            reads = 0

            def read(path, identity, limit):
                nonlocal reads
                data = original(path, identity, limit)
                reads += 1
                return data if reads == 1 else b"-c other.c"

            # A mocked read simulates a provider returning inconsistent bytes
            # while exposing unchanged metadata. Both aliases bind one inode.
            with patch.object(audit, "read_response_snapshot", side_effect=read):
                with self.assertRaisesRegex(ValueError, "changed"):
                    audit.expand_response(["@first.rsp", "@alias.rsp"], root, root)

    def test_plain_compiler_arguments_do_not_resolve_paths(self):
        args = ["-O3", "-c", "src/a.c", "-o", "a.o"]
        with patch.object(Path, "resolve", side_effect=AssertionError("unexpected path resolution")):
            self.assertEqual(audit.expand_response(args, Path("."), Path(".")), args)


if __name__ == "__main__":
    unittest.main()
