"""Check the launch kit, APK selectors and the Obtainium links on GitHub Pages."""
import json
from html.parser import HTMLParser
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit

docs = Path(__file__).resolve().parents[1]
root = docs.parent


class ReleasePage(HTMLParser):
    def __init__(self):
        super().__init__()
        self.links = {}
        self.labels = set()

    def handle_starttag(self, tag, attrs):
        attributes = dict(attrs)
        if "data-label" in attributes:
            self.labels.add(attributes["data-label"])
        if tag == "a" and "id" in attributes and "href" in attributes:
            self.links[attributes["id"]] = attributes["href"]
        for key in ("href", "src"):
            if key in attributes:
                url = urlsplit(attributes[key])
                if not url.scheme and url.path:
                    assert (docs / url.path).is_file(), attributes[key]


page = ReleasePage()
page.feed((docs / "releases.html").read_text())
javascript = (docs / "releases.js").read_text()
for label in page.labels:
    assert len(re.findall(r"(?<![\w])" + re.escape(label) + r':"', javascript)) == 2, label

arches = ("arm64", "armv7", "x86_64", "x86")
variants = ("full", "modular")
stable_assets = [f"ambient-tv-{variant}-{abi}-1.1.700.apk" for variant in variants for abi in arches]
non_app_assets = [
    "update.json", "update-modular.json", "manifest.json", "shader-pack.zip",
    "mgba-arm64-v8a.zip", "ambient-tv-lang-de.zip",
    "ambient-tv-debug-arm64-1.1.700.apk",
    "ambient-tv-full-arm64-1.1.700-beta.apk",
    "ambient-tv-modular-arm64-1.1.700-rc.apk",
    "ambient-tv-full-arm64-unsigned-1.1.700.apk",
    "ambient-tv-full-arm64-1.1.700.apk.sha256",
    "ambient-tv-arm64-1.0.0-beta.apk",
]
manual_guides = [docs / name for name in ("INSTALLATION.md", "INSTALLATION.de.md")]
for variant in variants:
    config = json.loads((docs / f"obtainium-{variant}.json").read_text())
    uri = urlsplit(page.links[f"obtainium-{variant}"])
    assert (uri.scheme, uri.netloc, uri.query, uri.fragment) == ("obtainium", "app", "", "")
    assert json.loads(unquote(uri.path.removeprefix("/"))) == config
    assert config["id"] == "com.ambient.tv"
    assert config["url"] == "https://github.com/seinist/ambient-tv"
    settings = json.loads(config["additionalSettings"])
    assert settings["autoApkFilterByArch"] is True
    assert settings["fallbackToOlderReleases"] is True
    assert settings["includePrereleases"] is False
    title_filter = re.compile(settings["filterReleaseTitlesByRegEx"])
    assert title_filter.search("Ambient TV 1.1.700")
    for title in ("Ambient TV cores", "Libretro cores optimized", "Ambient TV system libraries"):
        assert not title_filter.search(title), title
    apk_filter = re.compile(settings["apkFilterRegEx"])
    assert [name for name in stable_assets + non_app_assets if apk_filter.search(name)] == [
        name for name in stable_assets if name.startswith(f"ambient-tv-{variant}-")
    ]
    for guide in manual_guides:
        assert settings["apkFilterRegEx"] in guide.read_text()

for path in (*manual_guides, *(docs / name for name in (
    "PRESS_KIT.md", "PUBLIC_LAUNCH.md", "COMMUNITY_LAUNCH.md", "FOSS_DISTRIBUTION.md"
)), root / "distribution/fdroid/README.md"):
    for link in re.findall(r"\]\(([^\s)]+)\)", path.read_text()):
        url = urlsplit(link)
        if not url.scheme and url.path:
            assert (path.parent / unquote(url.path)).exists(), (path, link)
    assert "/ambient-tv/#install" not in path.read_text(), path

for locale in ("en-US", "de-DE"):
    meta = root / "fastlane/metadata/android" / locale
    assert (meta / "title.txt").read_text().strip() == "Ambient TV"
    assert 0 < len((meta / "short_description.txt").read_text().strip()) <= 80
    assert 0 < len((meta / "full_description.txt").read_text().strip()) <= 4000
    assert (meta / "images/icon.png").is_file()
print("Launch kit, bilingual release labels, internal links and both Obtainium APK selectors passed.")
