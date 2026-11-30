#!/usr/bin/env python3
"""Regression tests for staging transitive shared renderer dependencies."""
from pathlib import Path
import tempfile
import unittest

from core_melonds_gles import collect_shared_headers


class SharedHeaderTests(unittest.TestCase):
    def test_transitive_includes_and_cycle(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            (root / "ambient_root.h").write_text('#include "ambient_child.h"\n#include <array>\n')
            (root / "ambient_child.h").write_text('# include "ambient_root.h"\n#include "ambient_leaf.h"\n')
            (root / "ambient_leaf.h").write_text("#pragma once\n")
            (root / "ambient_unused.h").write_text('#include "ambient_missing.h"\n')
            headers = collect_shared_headers(('#include "ambient_root.h"\n',), root)
            self.assertEqual(list(headers), ["ambient_child.h", "ambient_leaf.h", "ambient_root.h"])
            for name, content in headers.items():
                self.assertEqual(content, (root / name).read_text())

    def test_missing_dependency_is_rejected(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            (root / "ambient_root.h").write_text('#include "ambient_missing.h"\n')
            with self.assertRaisesRegex(ValueError, "ambient_missing.h"):
                collect_shared_headers(('#include "ambient_root.h"\n',), root)

    def test_real_shared_capture_dependencies(self):
        headers = collect_shared_headers(('#include "ambient_ds_layers.h"\n',
                                           '#include "ambient_ds_frame.h"\n'))
        self.assertIn("ambient_ds_capture_range.h", headers)
        self.assertIn("ambient_ds_geometry.h", headers)
        self.assertIn("ambient_ds_scene.h", headers)
        self.assertNotIn("ambient_melonds_renderer.h", headers)


if __name__ == "__main__":
    unittest.main()
