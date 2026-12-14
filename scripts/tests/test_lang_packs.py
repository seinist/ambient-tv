"""Language pack builder: AAPT2 text semantics, source binding, signing and archive layout."""
from pathlib import Path
import io
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_ui_localization as check  # noqa: E402
import lang_packs  # noqa: E402


def decode(xml):
    return lang_packs.decode(ET.fromstring(xml))


class DecodeTests(unittest.TestCase):
    def test_whitespace_collapses_and_trims(self):
        self.assertEqual("Hello world", decode("<string>  Hello \n\t  world  </string>"))

    def test_quotes_keep_whitespace_and_are_removed(self):
        self.assertEqual("  two  spaces ", decode('<string>"  two  spaces "</string>'))
        self.assertEqual("It's", decode("<string>\"It's\"</string>"))

    def test_escapes(self):
        self.assertEqual("a\nb\tc'd\"e\\f@g?h", decode(r"<string>a\nb\tc\'d\"e\\f\@g\?h</string>"))
        self.assertEqual("é", decode(r"<string>é</string>"))
        self.assertEqual("x", decode(r"<string>\x</string>"))

    def test_escaped_newline_is_not_trimmed(self):
        self.assertEqual("a\n", decode(r"<string>a\n </string>"))

    def test_entities_and_child_text(self):
        self.assertEqual("A & B %1$s", decode('<string xmlns:xliff="urn:oasis:names:tc:xliff:document:1.2">'
                                              'A &amp; B <xliff:g id="x">%1$s</xliff:g></string>'))

    def test_non_ascii_spaces_are_kept(self):
        self.assertEqual("10 %", decode("<string>10 %</string>"))

    def test_real_catalogue_has_no_markup(self):
        # The overlay returns plain text; styled spans would need a richer pack format.
        for node in lang_packs.source_entries(lang_packs.ROOT).values():
            for child in node.iter():
                if child is not node and child.tag not in {"item"} and not child.tag.endswith("}g"):
                    self.fail(f"styled resource {node.get('name')} needs span support in language packs")


class Fixture(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        rows = [{"tag": "de", "qualifier": "values-de", "enabled": True, "delivery": "builtin"},
                {"tag": "en", "qualifier": "values-en", "enabled": True, "delivery": "builtin"},
                {"tag": "fr", "qualifier": "values-fr", "enabled": True, "delivery": "pack"}]
        self.write(check.CATALOG, json.dumps({"schema": 1, "locales": rows}))
        self.write(check.REGISTRY, 'val UI_LANGUAGE_TAGS: List<String> = listOf("de", "en", "fr")\n'
                                   'val BUILTIN_UI_LANGUAGE_TAGS: List<String> = listOf("de", "en")')
        self.write(lang_packs.SOURCE / "strings.xml",
                   '<resources><string name="a">Hello %1$s</string><string name="b">It\\\'s  late</string>'
                   '<string name="brand" translatable="false">Ambient</string>'
                   '<plurals name="p"><item quantity="one">%d file</item><item quantity="other">%d files</item></plurals>'
                   '</resources>')
        self.write("app/src/main/res/values-de/strings.xml",
                   '<resources><string name="a">Hallo %1$s</string><string name="b">Spät</string>'
                   '<plurals name="p"><item quantity="one">%d Datei</item><item quantity="other">%d Dateien</item></plurals>'
                   '</resources>')
        self.write("localization/packs/fr/strings.xml",
                   '<resources><string name="a">Bonjour %1$s</string><string name="b">Il est \\\'tard\\\'</string>'
                   '<plurals name="p"><item quantity="one">%d fichier</item><item quantity="other">%d fichiers</item></plurals>'
                   '</resources>')

    def write(self, path, content):
        path = self.root / path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")


class IndexTests(Fixture):
    def test_index_lists_translatable_sources_and_binds_catalog(self):
        out = self.root / "build/index.txt"
        catalog = lang_packs.write_index(self.root, out, self.root / "build/en.json")
        lines = out.read_text().splitlines()
        self.assertEqual(f"{lang_packs.INDEX_HEADER}\t1\t{catalog}", lines[0])
        self.assertEqual(["plurals/p", "string/a", "string/b"], [line.split("\t")[0] for line in lines[1:]])
        self.assertEqual({"a": "Hello %1$s", "b": "It's late"}, json.loads((self.root / "build/en.json").read_text()))
        # Formatting-only edits keep the binding; text edits change it.
        self.write(lang_packs.SOURCE / "strings.xml", (self.root / lang_packs.SOURCE / "strings.xml").read_text()
                   .replace("It\\'s  late", "It\\'s\n   late"))
        self.assertEqual(catalog, lang_packs.catalog_id(lang_packs.source_index(self.root)))
        self.write(lang_packs.SOURCE / "strings.xml", (self.root / lang_packs.SOURCE / "strings.xml").read_text()
                   .replace("late", "early"))
        self.assertNotEqual(catalog, lang_packs.catalog_id(lang_packs.source_index(self.root)))


@unittest.skipUnless(shutil.which("openssl"), "openssl required")
class BuildTests(Fixture):
    def setUp(self):
        super().setUp()
        self.key = self.root / "key.pem"
        self.cert = self.root / "cert.pem"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                        "-nodes", "-keyout", str(self.key), "-out", str(self.cert), "-days", "1", "-subj", "/CN=test"],
                       check=True, capture_output=True)

    def test_signed_archive(self):
        signer = lang_packs.Signer(key_pem=self.key)
        try:
            manifest = lang_packs.build(self.root, ["all"], self.root / "dist", signer, "1.0.1")
        finally:
            signer.close()
        self.assertEqual(["fr"], list(manifest["packs"]))
        self.assertEqual("lang-packs-" + manifest["catalog"], manifest["release"])
        data = (self.root / "dist" / lang_packs.archive_name("fr")).read_bytes()
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            self.assertEqual([lang_packs.PACK_ENTRY, lang_packs.SIGNATURE_ENTRY], archive.namelist())
            payload = archive.read(lang_packs.PACK_ENTRY)
            signature = archive.read(lang_packs.SIGNATURE_ENTRY)
        self.assertTrue(lang_packs.verify(payload, signature, self.cert))
        self.assertFalse(lang_packs.verify(payload.replace(b"Bonjour", b"Salut!!"), signature, self.cert))
        pack = json.loads(payload)
        index = lang_packs.source_index(self.root)
        self.assertEqual(["Bonjour %1$s", index["string/a"]], pack["strings"]["a"])
        self.assertEqual("Il est 'tard'", pack["strings"]["b"][0])
        self.assertEqual({"one": "%d fichier", "other": "%d fichiers"}, pack["plurals"]["p"][0])
        self.assertEqual(index["plurals/p"], pack["plurals"]["p"][1])
        self.assertNotIn("brand", pack["strings"])
        self.assertEqual("fr", pack["tag"])
        self.assertEqual(manifest["catalog"], pack["catalog"])

    def test_reproducible_and_rejects_unknown_language(self):
        signer = lang_packs.Signer(key_pem=self.key)
        try:
            first = lang_packs.build_pack(self.root, "fr", "c", "x", "1")
            self.assertEqual(first, lang_packs.build_pack(self.root, "fr", "c", "x", "1"))
            self.assertEqual(lang_packs.zip_pack(first, b"s"), lang_packs.zip_pack(first, b"s"))
            with self.assertRaisesRegex(ValueError, "not a pack language"):
                lang_packs.build(self.root, ["de"], self.root / "dist", signer, "")
        finally:
            signer.close()


@unittest.skipUnless(shutil.which("openssl") and shutil.which("keytool"), "openssl and keytool required")
class KeystoreSignerTests(unittest.TestCase):
    """Only the release key may sign; the SDK debug key (public in practice) is refused."""

    def keystore(self, root, name, dname):
        path = root / name
        subprocess.run(["keytool", "-genkeypair", "-noprompt", "-keystore", str(path), "-storetype", "PKCS12",
                        "-storepass", "secret1", "-keypass", "secret1", "-alias", "key", "-keyalg", "EC",
                        "-groupname", "secp256r1", "-validity", "1", "-dname", dname],
                       check=True, capture_output=True)
        return path

    def test_release_key_signs_and_debug_key_is_refused(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            release = self.keystore(root, "release.p12", "CN=Ambient TV, O=seinist")
            signer = lang_packs.Signer(keystore=release, store_password="secret1", alias="key", key_password="secret1")
            try:
                self.assertFalse(lang_packs.is_debug_certificate(signer.certificate))
                self.assertTrue(lang_packs.verify(b"payload", signer.sign(b"payload"), signer.certificate))
            finally:
                signer.close()
            debug = self.keystore(root, "debug.p12", "CN=Android Debug, O=Android, C=US")
            with self.assertRaisesRegex(ValueError, "Android debug key"):
                lang_packs.Signer(keystore=debug, store_password="secret1", alias="key", key_password="secret1")

    def test_cli_has_no_free_pem_key(self):
        result = subprocess.run([sys.executable, str(Path(lang_packs.__file__)), "build", "fr", "--out", "x",
                                 "--keystore", "release.p12", "--key-pem", "key.pem"], capture_output=True, text=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("--key-pem", result.stderr)

if __name__ == "__main__":
    unittest.main()
