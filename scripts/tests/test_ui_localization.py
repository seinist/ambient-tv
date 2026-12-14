"""Regression tests for the locale inventory and activation gate."""
from pathlib import Path
import json
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_ui_localization as check


def node(xml):
    return ET.fromstring(xml)


class FormatTests(unittest.TestCase):
    def test_explicit_reordering_and_literal_percent(self):
        src = node('<string name="a">%1$s: %2$d%%</string>')
        dst = node('<string name="a">%2$d%% — %1$s</string>')
        self.assertEqual([], check.validate_entry(src, dst, "fr"))
        self.assertIn("format arguments differ", check.validate_entry(
            src, node('<string name="a">%2$s%% — %1$s</string>'), "fr"))

    def test_implicit_and_relative_arguments(self):
        src = node('<string name="a">%s %d</string>')
        dst = node('<string name="a">%2$d %1$s</string>')
        self.assertEqual([], check.validate_entry(src, dst, "es"))
        self.assertEqual(check.formats(node('<string>%1$s %1$s</string>')),
                         check.formats(node('<string>%1$s %&lt;s</string>')))

    def test_inline_markup_and_no_format(self):
        src = node('<string name="a">Hello <b>%1$s</b></string>')
        self.assertIn("inline markup differs", check.validate_entry(
            src, node('<string name="a">Bonjour %1$s</string>'), "fr"))
        self.assertEqual([], check.validate_entry(
            node('<string name="a" formatted="false">80% battery</string>'),
            node('<string name="a" formatted="false">80 % de batterie</string>'), "fr"))

    def test_plural_categories_and_fallback(self):
        src = node('<plurals name="a"><item quantity="one">%d title</item><item quantity="other">%d titles</item></plurals>')
        zh = node('<plurals name="a"><item quantity="other">%d 个标题</item></plurals>')
        self.assertEqual([], check.validate_entry(src, zh, "zh-Hans"))
        self.assertTrue(check.validate_entry(src, zh, "ar"))
        ru = node('<plurals name="a"><item quantity="one">%d заголовок</item><item quantity="few">%d заголовка</item><item quantity="many">%d заголовков</item><item quantity="other">%d заголовка</item></plurals>')
        self.assertEqual([], check.validate_entry(src, ru, "ru"))

    def test_array_lengths_and_formats(self):
        src = node('<string-array name="a"><item>One</item><item>%d files</item></string-array>')
        self.assertTrue(check.validate_entry(src, node('<string-array name="a"><item>Uno</item></string-array>'), "es"))
        dst = node('<string-array name="a"><item>Uno</item><item>%d archivos</item></string-array>')
        self.assertEqual([], check.validate_entry(src, dst, "es"))

    def test_exclude_nontranslatable_and_reference_alias(self):
        self.assertFalse(check.localizable(node('<string name="a" translatable="false">X</string>')))
        self.assertFalse(check.localizable(node('<string name="a">@string/brand</string>')))
        self.assertTrue(check.localizable(node('<string name="a">Home</string>')))

    def test_android_escaping(self):
        src = node('<string name="a">Do not stop</string>')
        self.assertIn("unescaped apostrophe (use \u2019 or \\')", check.validate_entry(
            src, node("<string name=\"a\">N'arrêtez pas</string>"), "fr"))
        self.assertEqual([], check.validate_entry(src, node("<string name=\"a\">N\\'arrêtez pas</string>"), "fr"))
        self.assertEqual([], check.validate_entry(src, node('<string name="a">N’arrêtez pas</string>'), "fr"))
        self.assertEqual([], check.validate_entry(src, node("<string name=\"a\">\"N'arrêtez pas\"</string>"), "fr"))
        self.assertIn("leading @ or ? must be escaped", check.validate_entry(
            src, node('<string name="a">@home</string>'), "fr"))

    def test_qualifiers(self):
        self.assertEqual("values-in", check.qualifier("id"))
        self.assertEqual("values-pt-rBR", check.qualifier("pt-BR"))
        self.assertEqual("values-b+zh+Hans", check.qualifier("zh-Hans"))


class GateTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.rows = [
            {"tag": tag, "qualifier": check.qualifier(tag), "enabled": tag != "fr"}
            for tag in ("de", "en", "fr")
        ]
        self.write(check.RES / "values/base.xml",
                   '<resources><string name="a">Hello %1$s</string><string name="b">Home</string>'
                   '<string name="brand" translatable="false">Ambient TV</string></resources>')
        self.write(check.RES / "values/module.xml", '<resources><string name="c">Play</string></resources>')
        self.write(check.RES / "values-de/base.xml", '<resources><string name="b">Start</string></resources>')
        self.write(check.RES / "values-en/base.xml", '<resources><string name="b">Home</string></resources>')
        self.write("localization/pending/fr/core.xml", '<resources><string name="a">Bonjour %1$s</string></resources>')
        self.registry()

    def write(self, path, content):
        path = self.root / path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def registry(self):
        self.write(check.CATALOG, json.dumps({"schema": 1, "locales": self.rows}))
        tags = ", ".join(json.dumps(r["tag"]) for r in self.rows if r["enabled"])
        builtin = ", ".join(json.dumps(r["tag"]) for r in self.rows
                            if r["enabled"] and r.get("delivery", "builtin") == "builtin")
        self.write(check.REGISTRY, f"val UI_LANGUAGE_TAGS: List<String> = listOf({tags})\n"
                                   f"val BUILTIN_UI_LANGUAGE_TAGS: List<String> = listOf({builtin})")

    def test_inventory_and_missing_export(self):
        reports, errors, missing = check.audit(self.root, "fr")
        self.assertEqual([], errors)
        self.assertEqual(3, reports[-1]["total"])
        self.assertEqual(1, reports[-1]["translated_entries"])
        self.assertEqual(["b", "c"], [m["name"] for m in missing])

    def test_draft_cannot_leak_into_apk(self):
        self.write(check.RES / "values-fr/core.xml", '<resources><string name="a">Bonjour %1$s</string></resources>')
        self.assertTrue(any("already published" in e for e in check.audit(self.root)[1]))

    def test_activation_rejects_missing_and_copied_strings(self):
        (self.root / "localization/pending/fr/core.xml").unlink()
        self.rows[-1]["enabled"] = True
        self.registry()
        self.write(check.RES / "values-fr/core.xml",
                   '<resources><string name="a">Bonjour %1$s</string><string name="b">Home</string></resources>')
        errors = check.audit(self.root)[1]
        self.assertTrue(any("missing resources" in e for e in errors))
        self.assertTrue(any("identical values" in e for e in errors))

    def test_reviewed_complete_locale_can_be_enabled(self):
        (self.root / "localization/pending/fr/core.xml").unlink()
        self.rows[-1]["enabled"] = True
        self.rows[-1]["reviewed_unchanged"] = ["string/b"]
        self.registry()
        self.write(check.RES / "values-fr/core.xml",
                   '<resources><string name="a">Bonjour %1$s</string><string name="b">Home</string><string name="c">Lire</string></resources>')
        self.assertEqual([], check.audit(self.root)[1])

    def test_invalid_key_or_format_rejected(self):
        self.write("localization/pending/fr/core.xml",
                   '<resources><string name="a">Bonjour %1$d</string><string name="x">Inconnu</string></resources>')
        errors = check.audit(self.root)[1]
        self.assertTrue(any("unknown" in e for e in errors))
        self.assertTrue(any("format arguments differ" in e for e in errors))

    def test_right_to_left_locale_requires_rtl_layouts(self):
        self.rows.append({"tag": "ar", "qualifier": check.qualifier("ar"), "enabled": True,
                          "reviewed_unchanged": ["string/b", "string/c"]})
        self.registry()
        self.write(check.RES / "values-ar/core.xml",
                   '<resources><string name="a">مرحبا %1$s</string><string name="b">Home</string><string name="c">Play</string></resources>')
        self.assertTrue(any("supportsRtl" in e for e in check.audit(self.root)[1]))
        self.write(check.MANIFEST, '<manifest><application android:supportsRtl="true" /></manifest>')
        self.assertFalse(any("supportsRtl" in e for e in check.audit(self.root)[1]))

    def enable_pack(self):
        (self.root / "localization/pending/fr/core.xml").unlink()
        self.rows[-1].update(enabled=True, delivery="pack", reviewed_unchanged=["string/b"])
        self.registry()

    def test_pack_locale_is_checked_in_its_pack_folder(self):
        self.enable_pack()
        self.write("localization/packs/fr/core.xml",
                   '<resources><string name="a">Bonjour %1$s</string><string name="b">Home</string><string name="c">Lire</string></resources>')
        self.assertEqual([], check.audit(self.root)[1])
        self.write("localization/packs/fr/core.xml",
                   '<resources><string name="a">Bonjour %1$d</string><string name="b">Home</string><string name="c">Lire</string></resources>')
        self.assertTrue(any("format arguments differ" in e for e in check.audit(self.root)[1]))

    def test_pack_locale_must_not_reach_the_apk(self):
        self.enable_pack()
        self.write("localization/packs/fr/core.xml",
                   '<resources><string name="a">Bonjour %1$s</string><string name="b">Home</string><string name="c">Lire</string></resources>')
        self.write(check.RES / "values-fr/core.xml", '<resources><string name="a">Bonjour %1$s</string></resources>')
        self.assertTrue(any("must not be in Android resources" in e for e in check.audit(self.root)[1]))

    def test_builtin_registry_and_pack_folders(self):
        self.enable_pack()
        self.write("localization/packs/fr/core.xml",
                   '<resources><string name="a">Bonjour %1$s</string><string name="b">Home</string><string name="c">Lire</string></resources>')
        self.write(check.REGISTRY, 'val UI_LANGUAGE_TAGS: List<String> = listOf("de", "en", "fr")\n'
                                   'val BUILTIN_UI_LANGUAGE_TAGS: List<String> = listOf("de", "en", "fr")')
        self.assertTrue(any("BUILTIN_UI_LANGUAGE_TAGS" in e for e in check.audit(self.root)[1]))
        self.registry()
        self.write("localization/packs/de/core.xml", '<resources><string name="b">Start</string></resources>')
        errors = check.audit(self.root)[1]
        self.assertTrue(any("without pack delivery" in e for e in errors))
        self.assertTrue(any("builtin locale must not have" in e for e in errors))
        self.rows[0]["delivery"] = "pack"
        self.registry()
        self.assertTrue(any("must stay built into the APK" in e for e in check.audit(self.root)[1]))

    def test_duplicate_keys_rejected(self):
        self.write("localization/pending/fr/duplicate.xml",
                   '<resources><string name="a">Bonjour %1$s</string></resources>')
        with self.assertRaisesRegex(ValueError, "duplicate"):
            check.audit(self.root)


if __name__ == "__main__":
    unittest.main()
