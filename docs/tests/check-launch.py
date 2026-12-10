"""Offline structural checks for launch materials."""
from html.parser import HTMLParser
from pathlib import Path
import re
import xml.etree.ElementTree as ET

docs = Path(__file__).resolve().parents[1]
root = docs.parent
html = (docs / "index.html").read_text()
js = (docs / "main.js").read_text()

class Page(HTMLParser):
    def __init__(self):
        super().__init__()
        self.keys = []
        self.ids = set()
        self.links = []
    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if "data-i18n" in a:
            self.keys.append(a["data-i18n"])
        if "id" in a:
            assert a["id"] not in self.ids, a["id"]
            self.ids.add(a["id"])
        for attr in ("href", "src"):
            if attr in a:
                self.links.append(a[attr])

p = Page()
p.feed(html)
assert len(p.keys) == len(set(p.keys))
for key in p.keys:
    assert re.search(r"\b" + re.escape(key) + r"\s*:", js), key
for link in p.links:
    if link.startswith("#"):
        assert not link[1:] or link[1:] in p.ids, link
    elif "://" not in link:
        assert (docs / link.split("#", 1)[0].split("?", 1)[0]).exists(), link

ET.parse(docs / "sitemap.xml")
ET.parse(docs / "assets/install-qr.svg")
for locale in ("en-US", "de-DE"):
    meta = root / "fastlane/metadata/android" / locale
    assert (meta / "title.txt").read_text().strip() == "Ambient TV"
    assert 0 < len((meta / "short_description.txt").read_text().strip()) <= 80
    assert 0 < len((meta / "full_description.txt").read_text().strip()) <= 4000
    assert (meta / "images/icon.png").is_file()
print(f"OK: {len(p.keys)} translation keys, local resources, metadata and XML")
