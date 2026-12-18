// Single place to change the GitHub repository.
const REPO = "seinist/ambient-tv";
const T = {
  de: {
    skip: "Zum Inhalt springen",
    tagline: "Deine Mediatheken, Live-TV und Dateien auf dem großen Bildschirm. Am Handy stöbern, am TV schauen und selbst wählen, wie deine Videos abgespielt werden.",
    download: "APK-Downloads",
    apk_variants: "Wenn beide Varianten angeboten werden, kannst du zwischen Full mit mitgelieferten und Modular mit nachinstallierbaren Bibliotheken wählen.",
    meta: "Android TV &amp; Smartphone · Android 10+ (API 29) · Frei &amp; quelloffen (CC0)",
    why_h: "Warum?",
    why1: "Ambient TV begann mit ein paar Wünschen für den eigenen Filmabend: den Server vom Sofa aus wecken, den Player selbst wählen und das Bild passend zum Film einstellen.",
    why2: "Daraus ist ein gemeinsamer Ort für Mediatheken, Netzwerkordner und Live-TV geworden – mit Fernbedienungssteuerung am TV und Touch-Bedienung auf Handy und Tablet.",
    feat_h: "Was drin steckt",
    f1h: "Alle Quellen, eine App", f1: "Plex-, Jellyfin- und Emby-Mediatheken zusammen mit YouTube über SmartTube und DLNA-Quellen nutzen.",
    f13h: "Monogram (Telegram)", f13: "Telegram-Kanalmedien, sechs Home-Reihen, Beitragstexte, YouTube-Vorschaubilder und QR-/Telefonanmeldung. In Full enthalten und bei Modular als Systembibliothek verfügbar. Eigene Telegram-API-Zugangsdaten erforderlich.",
    f14h: "Internetradio", f14: "Radio-Browser-Sender nach Land, Sprache und Genre, mit Favoriten, Verlauf, Suche und Hintergrundwiedergabe – ohne Benutzerkonto.",
    f15h: "Wetter &amp; Karten", f15: "Gespeicherte Orte, Stunden- und Tagesvorhersage, frei gewählte Radar-/Satellitenquellen und animierte Karten im einheitlichen Player.",
    f16h: "Android Auto (Audio)", f16: "Radio, Musik aus Mediatheken und Netzwerkdateien im normalen Audiobrowser des Fahrzeugs hören.",
    f17h: "Retro-Spiele", f17: "Ein libretro-Spiele-Player für 41 Systeme mit 60 Cores im Katalog, von NES bis PlayStation 2, GameCube und Wii. Eigene Spieleordner werden zur Bibliothek mit Covern; Spielstände funktionieren wie Kapitel, mit Zurückspulen, Cheats und RetroAchievements.",
    f18h: "RomM-Spieleserver", f18: "Die Spiele des eigenen RomM-Servers spielen. Firmware, Speicherstände, Spielstände, Memory Cards und Favoriten bleiben auf dem Server; Anmeldung per Code vom Handy.",
    f20h: "PC-Streaming mit Moonlight", f20: "Mit einem Sunshine-Host koppeln und per Controller, Tastatur oder Touch spielen, wenn die Moonlight-Bibliothek verfügbar ist.",
    f21h: "Medien aus X", f21: 'Videos, GIFs und Fotos im Lesemodus ansehen. <a href="https://github.com/seinist/ambient-tv/blob/main/docs/x-integration.md">Einrichtung und Kontohinweis</a>.',
    f19h: "Steuerung nach Wunsch", f19: "Eigene Aktionen auf Tasten von Fernbedienung, Tastatur und Controller legen. Spielecontroller bedienen die ganze App, jede Konsole bekommt ihre eigene Belegung, und Handys bekommen Touch-Steuerung oder werden zum Gamepad für den TV.",
    spotify_note: "<strong>Spotify:</strong> derzeit deaktiviert. Spotify stellt dem Wiedergabekern von Ambient TV keine funktionierenden Audioschlüssel mehr bereit; deshalb funktioniert die Integration in regulären Builds nicht.",
    f2h: "MPV · VLC · Media3", f2: "Standardmäßig Media3, wahlweise MPV oder VLC im gemeinsamen Player, Bildeinstellungen pro Titel gemerkt. A-B-Wiederholung, Einzelbild, Lesezeichen und Bildschirmfotos.",
    f3h: "Upscaler &amp; SVP", f3: "GPU-Shader-Upscaler wie NNEDI3, RAVU, FSRCNNX, Anime4K, FSR – dazu experimentelle SVP-Zwischenbildberechnung.",
    f4h: "HDR", f4: "Bildmodus-Anpassung, HDR-Tonemapping und SDR → HDR10 (Android 14+).",
    f5h: "Wake-on-LAN", f5: "Weckt schlafende Server und NAS-Quellen vor dem Verbinden.",
    f6h: "WireGuard unterwegs", f6: "WireGuard eingebaut, pro System schaltbar – die Mediatheken auch außer Haus.",
    f7h: "Handy und TV zusammen", f7: "Im selben Heimnetz per QR-Code koppeln. Das Handy als Touchpad oder Tastatur nutzen, unterstützte Inhalte am TV starten und Konten sowie Einstellungen nach Bestätigung übertragen. Ambient TV bleibt auf beiden Geräten geöffnet.",
    f8h: "Dateien ohne Medienserver", f8: "Lokale Ordner öffnen oder per SMB, NFS, WebDAV und SFTP verbinden. Eigene Videos und Musik direkt auf dem NAS oder Netzwerkspeicher durchstöbern.",
    f9h: "Live-TV mit Pause", f9: "TVHeadend und IPTV-Listen mit Programmführer und Erinnerungen. Mit Timeshift unterstützte MPEG-TS-Streams pausieren und zurückspulen; Aufnahmen und Timer planen, bearbeiten und löschen. Videotext und experimentelles HbbTV sind bei unterstützten Sendern verfügbar.",
    f10h: "Deine eigene Startseite", f10: "Weiterschauen, neue Titel, zuletzt gesehene Sender und Mediathek-Zugänge so anordnen, wie du sie nutzen möchtest. Auch die Android-TV-System- und Sprachsuche findet deine Titel.",
    f11h: "Untertitel passend zum Film", f11: "Bevorzugte Sprachen und ein eigenes Aussehen für Text-Untertitel wählen, Untertitel neben der Videodatei laden und ihre Verzögerung anpassen – oder einen heruntergeladenen Untertitel automatisch am Server-Untertitel ausrichten lassen. Online-Suche mit eigenem OpenSubtitles-API-Schlüssel.",
    f12h: "Musik und Fotos", f12: "Musikordner mit Album-Tags und Coverbildern durchstöbern, Alben lückenlos mit mitlaufenden Songtexten hören, Spektrum oder projectM-Visualisierungen ausprobieren oder Fotos als Diashow mit sanften Schwenks und Zooms zeigen.",
    monogram_h: "Monogram einrichten",
    monogram_intro: "Full-Releases liefern Monogram mit. Bei Modular installierst du es unter Einstellungen › Systeme › Systembibliotheken und startest die App neu. Zum Aktivieren brauchst du eine eigene Telegram-API-Anwendung. Die Integration unterliegt der GPL-Lizenz.",
    monogram_build: 'Eine aktuelle <strong>Ambient-TV-Release-APK</strong> installieren. Wähle Full mit mitgeliefertem Monogram oder installiere die Monogram-Bibliothek unter Modular.',
    monogram_create: 'Unter <a href="https://my.telegram.org/apps">my.telegram.org/apps</a> eine Telegram-API-Anwendung erstellen und <strong>API-ID</strong> sowie <strong>API-Hash</strong> kopieren.',
    monogram_enter: 'Unter <strong>Einstellungen › Medienquellen &amp; Konten › Monogram</strong> die API-ID und den API-Hash speichern, danach Monogram aktivieren. Der Hash wird verschlüsselt auf dem Gerät gespeichert, nicht in der APK.',
    monogram_qr: 'Am TV <strong>Mit QR-Code anmelden</strong> wählen. Telegram auf einem bereits angemeldeten Handy öffnen und den QR-Code unter <strong>Geräte</strong> scannen. Das ist ein Telegram-Anmeldetoken.',
    monogram_phone: 'Am Handy (oder alternativ am TV) mit der Telefonnummer inklusive Ländervorwahl einen <strong>Anmeldecode</strong> anfordern und bestätigen; bei Bedarf das Passwort für die Zwei-Schritt-Verifizierung eingeben.',
    monogram_notes: 'Nach Anmeldung sind sechs Monogram-Home-Reihen möglich: Neue Medien, Kanäle, Videos, YouTube-Links, Musik und Audio sowie Fotos. Das Backup mit Zugangsdaten sichert API-ID/Hash, niemals aber die Telegram-Sitzung; auf einem neuen Gerät erneut anmelden.',
    monogram_guide: "Vollständige Monogram-Einrichtungsanleitung",
    shots_h: "Screenshots",
    disclaimer: "Ein Hobbyprojekt, ohne Gewähr. Keine Haftung für geschmolzene Fernseher, explodierende TV-Boxen, überhitzte Wohnzimmer oder plötzliche Lust auf neue Hardware.",
    support: "In der Freizeit gebaut, aus Liebe zu einem guten Fernsehabend. Wenn es deinen Fernseher ein bisschen schöner macht:",
    docs: "Dokumentation", releases: "Releases", close: "Schließen", prev: "Vorheriges Bild", next: "Nächstes Bild",
  },
};
const ARIA_EN = { close: "Close", prev: "Previous screenshot", next: "Next screenshot" };
const html = document.documentElement;
let galleryReady = false;
const nodes = [...document.querySelectorAll("[data-i18n]")];
const EN = Object.fromEntries(nodes.map(n => [n.dataset.i18n, n.innerHTML]));
function setLang(lang) {
  const dict = lang === "de" ? T.de : EN;
  nodes.forEach(n => { const v = dict[n.dataset.i18n]; if (v) n.innerHTML = v; });
  document.querySelectorAll("[data-i18n-aria]").forEach(n => n.setAttribute("aria-label", (lang === "de" ? T.de : ARIA_EN)[n.dataset.i18nAria]));
  html.lang = lang;
  document.querySelector('[data-monogram-guide]').href = `https://github.com/${REPO}/blob/main/${lang === "de" ? "README.de.md#monogram-einrichten-telegram-medien" : "README.md#monogram-setup-telegram-media"}`;
  document.querySelector('[data-docs]').href = `https://github.com/${REPO}/blob/main/docs/${lang === "de" ? "DOCUMENTATION.de.md" : "DOCUMENTATION.md"}`;
  document.querySelectorAll(".lang").forEach(b => b.setAttribute("aria-pressed", String(b.dataset.lang === lang)));
  try { localStorage.setItem("lang", lang); } catch (_) {}
  if (galleryReady) renderGallery();
}
document.querySelectorAll("[data-repo]").forEach(a => a.href = `https://github.com/${REPO}`);
document.querySelectorAll("[data-repo-releases]").forEach(a => a.href = "releases.html");
document.querySelectorAll(".lang").forEach(b => b.addEventListener("click", () => setLang(b.dataset.lang)));
let saved = new URLSearchParams(location.search).get("lang");
if (!saved) { try { saved = localStorage.getItem("lang"); } catch (_) {} }
if (saved !== "de" && saved !== "en") saved = null;
setLang(saved || ((navigator.language || "en").toLowerCase().startsWith("de") ? "de" : "en"));

const reveal = document.querySelectorAll(".reveal");
if ("IntersectionObserver" in window && !matchMedia("(prefers-reduced-motion: reduce)").matches) {
  const io = new IntersectionObserver(es => es.forEach(e => { if (e.isIntersecting) { e.target.classList.add("in"); io.unobserve(e.target); } }), { threshold: 0.12 });
  reveal.forEach(el => io.observe(el));
} else reveal.forEach(el => el.classList.add("in"));
// Ordered screenshots for the slider, relative to docs/index.html. The README shows a few of them.
const CHAPTERS = {
  movies: ["Movies", "Filme"], player: ["Player", "Player"], live: ["Live TV", "Live-TV"],
  music: ["Music", "Musik"], youtube: ["SmartTube", "SmartTube"], games: ["Games", "Spiele"], settings: ["Settings", "Einstellungen"],
};
const SCREENSHOTS = [
  ["01-home", "movies", "Home", "Continue watching and new titles with the artwork of the focused film.", "Startseite", "Weiterschauen und neue Titel mit dem Bild des gewählten Films."],
  ["02-movie-details", "movies", "Movie details", "Synopsis, 4K and HDR badges, cast and resume.", "Filmdetails", "Inhalt, 4K- und HDR-Hinweise, Besetzung und Fortsetzen."],
  ["03-player-osd", "player", "Player", "Title, poster and the technical details of what is playing.", "Player", "Titel, Poster und die technischen Daten der Wiedergabe."],
  ["04-player-controls", "player", "Player controls", "The button bar with every playback tool one press away.", "Player-Steuerung", "Die Leiste mit allen Wiedergabe-Werkzeugen."],
  ["05-playback-settings", "player", "Playback settings", "Audio track, subtitles, picture format and speed in one panel.", "Wiedergabe-Einstellungen", "Tonspur, Untertitel, Bildformat und Tempo in einem Panel."],
  ["06-panel-video", "player", "Video panel", "Choose the player, scaling, filters and motion smoothing.", "Video-Panel", "Player, Skalierung, Filter und Bewegungsglättung wählen."],
  ["07-panel-audio", "player", "Audio panel", "Audio track, profile, output, sound processing and equalizer.", "Audio-Panel", "Tonspur, Profil, Ausgabe, Klangbearbeitung und Equalizer."],
  ["08-stats-video", "player", "Stats for Nerds", "Codec, decoder, bitrate, dropped frames and HDR at a glance.", "Stats for Nerds", "Codec, Decoder, Bitrate, verlorene Bilder und HDR auf einen Blick."],
  ["09-stats-audio-system", "player", "Stats: audio & system", "Audio route, buffer health, refresh rate and a live bitrate graph.", "Stats: Audio & System", "Audioweg, Puffer, Bildwiederholrate und ein Live-Bitratengraph."],
  ["10-navigation", "movies", "Navigation", "All sources in one side menu.", "Navigation", "Alle Quellen in einem Seitenmenü."],
  ["11-live-tv-channels", "live", "Live TV", "TVHeadend channels with what is on now and next.", "Live-TV", "TVHeadend-Sender mit laufender und nächster Sendung."],
  ["12-tv-guide", "live", "TV guide", "Programme guide with artwork.", "Programmführer", "Programmführer mit Bildern."],
  ["13-live-tv-player", "live", "Live player", "Live TV with programme details and timeline.", "Live-Player", "Live-TV mit Sendungsinfos und Zeitleiste."],
  ["14-radio", "music", "Radio", "Radio Browser stations by popularity, genre, country and language.", "Radio", "Radio-Browser-Sender nach Beliebtheit, Genre, Land und Sprache."],
  ["15-radio-player", "music", "Now playing", "Station, track and artist over the visualizer.", "Läuft gerade", "Sender, Titel und Interpret über der Visualisierung."],
  ["16-visualizer", "music", "Visualizer", "projectM visuals for radio and music.", "Visualisierung", "projectM-Visualisierungen für Radio und Musik."],
  ["17-visualizer-preset", "music", "Visualizer presets", "A new look with every preset.", "Visualisierungs-Presets", "Jedes Preset ein neuer Look."],
  ["18-panel-visualizer", "music", "Visualizer panel", "Shadertoy shaders: browse, lock and search for new ones.", "Visualisierungs-Panel", "Shadertoy-Shader durchblättern, festhalten und neue suchen."],
  ["19-smarttube", "youtube", "SmartTube", "YouTube search and recommendations.", "SmartTube", "YouTube-Suche und Empfehlungen."],
  ["20-smarttube-player", "youtube", "SmartTube player", "YouTube in the shared player.", "SmartTube-Player", "YouTube im gemeinsamen Player."],
  ["21-games-library", "games", "Games library", "Your own game folders become a library with box art.", "Spielebibliothek", "Eigene Spieleordner werden zur Bibliothek mit Covern."],
  ["22-game-details", "games", "Game details", "Details, favorites and the emulator core per game.", "Spieldetails", "Details, Favoriten und der Emulator-Core pro Spiel."],
  ["23-game-running", "games", "Retro gaming", "libretro cores, right on the TV.", "Retro-Spiele", "libretro-Cores direkt am TV."],
  ["24-game-osd", "games", "Game controls", "Save states, rewind, shaders and controller setup in game.", "Spiel-Steuerung", "Spielstände, Zurückspulen, Shader und Controller im Spiel."],
  ["25-weather", "settings", "Weather", "Current weather, the next 24 hours and seven days.", "Wetter", "Aktuelles Wetter, die nächsten 24 Stunden und sieben Tage."],
  ["26-network-panel", "settings", "Network", "Every server's state, with checks and updates.", "Netzwerk", "Der Zustand aller Server, mit Prüfung und Updates."],
  ["27-settings", "settings", "Settings", "Overview with search, status and frequently used pages.", "Einstellungen", "Übersicht mit Suche, Status und häufig genutzten Seiten."],
  ["28-settings-sources", "settings", "Sources", "All services and their state in one place.", "Quellen", "Alle Dienste und ihr Zustand an einem Ort."],
  ["29-settings-design", "settings", "Design", "Theme, accent style and animations with a live preview.", "Design", "Thema, Akzentstil und Animationen mit Live-Vorschau."],
].map(([name, chapter, enT, enX, deT, deX]) => ({ name, chapter, en: [enT, enX], de: [deT, deX] }));
const shotsSection = document.getElementById("screens");
const lightbox = document.querySelector(".lightbox");
const stage = shotsSection.querySelector(".stage");
const strip = shotsSection.querySelector(".strip");
const chips = shotsSection.querySelector(".chips");
const caption = shotsSection.querySelector(".caption");
let current = 0;
const src = (s, thumb) => `screenshots/${thumb ? "thumbs/" : ""}${s.name}.webp`;
function show(i, focusThumb) {
  current = (i + SCREENSHOTS.length) % SCREENSHOTS.length;
  const s = SCREENSHOTS[current];
  const lang = html.lang === "de" ? "de" : "en";
  const img = stage.querySelector("img");
  img.src = src(s);
  img.alt = s[lang][0];
  caption.querySelector("h3").textContent = s[lang][0];
  caption.querySelector("p").textContent = s[lang][1];
  caption.querySelector(".count").textContent = `${current + 1} / ${SCREENSHOTS.length}`;
  strip.querySelectorAll("button").forEach((b, n) => b.setAttribute("aria-current", String(n === current)));
  chips.querySelectorAll("button").forEach(b => b.setAttribute("aria-pressed", String(b.dataset.chapter === s.chapter)));
  const thumb = strip.children[current].firstChild;
  // Scroll only the strip, never the page.
  strip.scrollTo({ left: thumb.offsetLeft - (strip.clientWidth - thumb.offsetWidth) / 2, behavior: matchMedia("(prefers-reduced-motion: reduce)").matches ? "auto" : "smooth" });
  if (focusThumb) thumb.focus({ preventScroll: true });
  const next = SCREENSHOTS[(current + 1) % SCREENSHOTS.length];
  new Image().src = src(next);
}
function renderGallery() {
  const lang = html.lang === "de" ? "de" : "en";
  chips.querySelectorAll("button").forEach(b => b.textContent = CHAPTERS[b.dataset.chapter][lang === "de" ? 1 : 0]);
  strip.querySelectorAll("button").forEach((b, n) => { const t = SCREENSHOTS[n][lang][0]; b.setAttribute("aria-label", t); b.querySelector("img").alt = ""; });
  show(current);
}
{
  Object.keys(CHAPTERS).forEach(c => {
    const b = document.createElement("button");
    b.type = "button"; b.dataset.chapter = c;
    b.addEventListener("click", () => show(SCREENSHOTS.findIndex(s => s.chapter === c)));
    chips.appendChild(b);
  });
  SCREENSHOTS.forEach((s, n) => {
    const li = document.createElement("li");
    li.innerHTML = '<button type="button"><img loading="lazy" decoding="async" width="384" height="216"></button>';
    li.querySelector("img").src = src(s, true);
    li.firstChild.addEventListener("click", () => show(n));
    strip.appendChild(li);
  });
  shotsSection.querySelector(".prev").addEventListener("click", () => show(current - 1));
  shotsSection.querySelector(".next").addEventListener("click", () => show(current + 1));
  shotsSection.addEventListener("keydown", e => {
    if (e.key === "ArrowLeft") { e.preventDefault(); show(current - 1, strip.contains(document.activeElement)); }
    if (e.key === "ArrowRight") { e.preventDefault(); show(current + 1, strip.contains(document.activeElement)); }
  });
  let x0 = null;
  stage.addEventListener("touchstart", e => { x0 = e.touches[0].clientX; }, { passive: true });
  stage.addEventListener("touchend", e => {
    if (x0 === null) return;
    const dx = e.changedTouches[0].clientX - x0; x0 = null;
    if (Math.abs(dx) > 40) show(current + (dx < 0 ? 1 : -1));
  });
  stage.querySelector(".frame").addEventListener("click", () => {
    if (!lightbox.showModal) return;
    const s = SCREENSHOTS[current], lang = html.lang === "de" ? "de" : "en";
    lightbox.querySelector("img").src = src(s);
    lightbox.querySelector("img").alt = s[lang][0];
    lightbox.querySelector("p").textContent = s[lang][1];
    lightbox.showModal();
  });
  shotsSection.hidden = false;
  galleryReady = true;
  renderGallery();
}
lightbox.querySelector(".lb-close").addEventListener("click", () => lightbox.close());
lightbox.addEventListener("click", e => { if (e.target === lightbox) lightbox.close(); });
