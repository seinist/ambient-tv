"""Keep the Monogram UniFFI export trim in step with what Ambient TV calls.

scripts/patch_monogram_leave.py unexports every upstream UniFFI function outside
AMBIENT_UNIFFI_EXPORTS and turns facade methods that would need one into throwing
stubs. A new call from the Ambient adapter must therefore extend those lists, or it
would only fail at runtime. These checks need no Monogram checkout.
"""
import ast
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PATCH = ROOT / "scripts" / "patch_monogram_leave.py"
ADAPTER = ROOT / "app" / "src" / "monogram"


def keep_list(name: str) -> set[str]:
    tree = ast.parse(PATCH.read_text(encoding="utf-8"))
    for node in tree.body:
        if isinstance(node, ast.Assign) and any(
                isinstance(target, ast.Name) and target.id == name for target in node.targets):
            call = node.value
            assert isinstance(call, ast.Call) and call.func.id == "frozenset"
            return set(ast.literal_eval(call.args[0]))
    raise AssertionError(f"{name} missing from {PATCH.name}")


def snake(name: str) -> str:
    return re.sub(r"([A-Z])", lambda m: "_" + m.group(1).lower(), name)


def adapter_sources() -> str:
    return "\n".join(path.read_text(encoding="utf-8") for path in sorted(ADAPTER.rglob("*.kt")))


class MonogramExportTrimTests(unittest.TestCase):
    def test_facade_keep_list_matches_adapter_calls(self):
        source = adapter_sources()
        called = set(re.findall(r"\bnative\.([A-Za-z0-9_]+)\(", source))
        self.assertTrue(called)
        # Exact: a missing name would throw at runtime, a stale one keeps dead code.
        self.assertEqual(keep_list("AMBIENT_FACADE_METHODS"), called)

    def test_direct_uniffi_calls_are_kept_exports(self):
        source = adapter_sources()
        direct = {snake(name) for name in re.findall(r"uniffi\.monogram_mtproto\.([a-z][A-Za-z0-9_]*)\(", source)}
        self.assertTrue(direct)
        exports = keep_list("AMBIENT_UNIFFI_EXPORTS")
        self.assertLessEqual(direct, exports)
        self.assertIn("library_version", exports)  # MtprotoNativeLoader's load check

    def test_adapter_reaches_monogram_only_through_the_checked_paths(self):
        source = adapter_sources()
        # One facade instance, named native, so every facade call is seen above.
        self.assertEqual(1, source.count("MtprotoNativeLoader.loadOrStub()"))
        self.assertIn("private val native = MtprotoNativeLoader.loadOrStub()", source)
        self.assertNotRegex(source, r"(?m)^(?!\s*//).*\bMtprotoNativeUniFfi\b")
        self.assertNotRegex(source, r"(?m)^import uniffi\.monogram_mtproto\.[a-z]")
        # The module class loader names the package only as an ownership prefix of the
        # downloadable Monogram engine's dex (strings, no calls into it).
        ownership = {ROOT / "app/src/main/java/com/ambient/tv/modules/OwnedModuleDexClassLoader.kt",
                     ROOT / "app/src/test/java/com/ambient/tv/modules/ModuleDexOwnershipTest.kt"}
        main = "\n".join(p.read_text(encoding="utf-8") for p in sorted((ROOT / "app/src").rglob("*.kt"))
                         if ADAPTER not in p.parents and p not in ownership)
        self.assertNotIn("org.monogram.mtproto", main)
        self.assertNotIn("uniffi.monogram_mtproto", main)

    def test_trim_fails_closed_and_is_documented(self):
        patch = PATCH.read_text(encoding="utf-8")
        self.assertIn("no longer exports", patch)
        self.assertIn("which needs an unexported function", patch)
        self.assertIn("still calls an unexported UniFFI function", patch)
        self.assertIn("with unexported DTOs", patch)
        self.assertIn("still names a DTO without UniFFI declaration", patch)
        self.assertIn('{"libraryVersion"}', patch)
        docs = (ROOT / "docs" / "monogram-integration.md").read_text(encoding="utf-8")
        self.assertIn("AMBIENT_UNIFFI_EXPORTS", docs)


if __name__ == "__main__":
    unittest.main()
