<div align="center">

<img src="branding/png/wordmark/ambient-tv-wordmark-readme.png" alt="Ambient TV" width="420">

**Android-TV- und Handy-Client für lokale Medien – Plex, Jellyfin, Emby, TVHeadend, SmartTube, Radio, DLNA, Dateien/NAS und Fotos in einer App, abgespielt mit MPV, VLC oder Media3, dazu Retro-Spiele über libretro aus eigenen Ordnern oder von einem RomM-Server. Monogram bringt Telegram-Medien dazu.**

[![Android 10+](https://img.shields.io/badge/Android-API%2029%2B-3DDC84?logo=android&logoColor=white)](#voraussetzungen)
[![Android TV](https://img.shields.io/badge/Android%20TV-ready-3DDC84?logo=androidtv&logoColor=white)](#funktionen)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.5-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-UI-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)

<!-- version-badge:start -->

[![Version](https://img.shields.io/badge/Version-1.1%20%28700%29-E5A00D)](#)

<!-- version-badge:end -->

[![GitHub Sponsors](https://img.shields.io/badge/GitHub%20Sponsors-Sponsor-EA4AAA?logo=githubsponsors&logoColor=white)](https://github.com/sponsors/seinist)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support-FF5E5B?logo=kofi&logoColor=white)](https://ko-fi.com/seinist)
[![License: CC0](https://img.shields.io/badge/License-CC0%201.0-lightgrey)](LICENSE)

[Screenshots](#screenshots) · [Funktionen](#funktionen) · [Warum?](#warum) · [Unterstützen](#unterstützen) · [Haftungsausschluss](#haftungsausschluss) · [Bauen](#bauen) · [Doku](#dokumentation) · [Danksagung](#danksagung) · [English](README.md)

</div>

## Screenshots

<table>
<tr>
<td width="33%" valign="top"><a href="docs/screenshots/01-home.webp"><img src="docs/screenshots/thumbs/01-home.webp" alt="Startseite" width="320"></a><br><b>Startseite</b></td>
<td width="33%" valign="top"><a href="docs/screenshots/03-player-osd.webp"><img src="docs/screenshots/thumbs/03-player-osd.webp" alt="Player" width="320"></a><br><b>Player</b></td>
<td width="33%" valign="top"><a href="docs/screenshots/08-stats-video.webp"><img src="docs/screenshots/thumbs/08-stats-video.webp" alt="Stats for Nerds" width="320"></a><br><b>Stats for Nerds</b></td>
</tr>
<tr>
<td width="33%" valign="top"><a href="docs/screenshots/12-tv-guide.webp"><img src="docs/screenshots/thumbs/12-tv-guide.webp" alt="Programmführer" width="320"></a><br><b>Programmführer</b></td>
<td width="33%" valign="top"><a href="docs/screenshots/17-visualizer-preset.webp"><img src="docs/screenshots/thumbs/17-visualizer-preset.webp" alt="Musik-Visualisierung" width="320"></a><br><b>Musik-Visualisierung</b></td>
<td width="33%" valign="top"><a href="docs/screenshots/21-games-library.webp"><img src="docs/screenshots/thumbs/21-games-library.webp" alt="Retro-Spiele" width="320"></a><br><b>Retro-Spiele</b></td>
</tr>
</table>

[Alle Screenshots auf der Website](https://seinist.github.io/ambient-tv/?lang=de#screens)

<p align="center">

**Package** `com.ambient.tv` · **Version (Repo)** <!-- version:start -->`1.1` (700)<!-- version:end --> · **Min. Android** API 29 · **Lizenz** [CC0 1.0](LICENSE)

</p>

## Warum?

Angefangen hat alles mit Plex. Jedem Client fehlte etwas – etwa Wake-on-LAN für den Server oder eine echte Bildbearbeitung mit Scalern, Upscalern und Filtern, wie sie bisher kein anderer Player auf Android TV bietet. Hier ist all das drin.

Daraus wurde eine All-in-one-Lösung: Jedes Video, egal aus welcher Quelle, läuft durch den Renderer meiner Wahl. WireGuard ist eingebaut, damit die Mediatheken auch unterwegs nur einen Klick entfernt sind. Und die guten Ideen, die sonst über ein halbes Dutzend Player verstreut sind, finden endlich in einer App zusammen.

## Unterstützen

Ambient TV entsteht in der Freizeit, aus Liebe zu einem guten Fernsehabend. Wenn es deinen Fernseher ein bisschen schöner macht, hilft ein Kaffee oder ein Sponsoring, dass es weitergeht – danke! ☕

[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support-FF5E5B?logo=kofi&logoColor=white)](https://ko-fi.com/seinist) [![GitHub Sponsors](https://img.shields.io/badge/GitHub%20Sponsors-Sponsor-EA4AAA?logo=githubsponsors&logoColor=white)](https://github.com/sponsors/seinist)

## Haftungsausschluss

> [!WARNING]
> Ambient TV ist ein Hobbyprojekt und wird so bereitgestellt, wie es ist. **Nutzung auf eigene Gefahr.** Für geschmolzene Fernseher, explodierte TV-Boxen, überhitzte Wohnzimmer oder plötzliche Lust auf neue Hardware wird keine Haftung übernommen.
>
> Bildverarbeitung ist hungrig: Wie gut Filter, Upscaler/Shader, Zwischenbildberechnung (SVP), Deinterlacing, HDR-Umwandlung und Co. laufen, hängt **stark von deiner Hardware** ab. Was auf der einen Box butterweich läuft, macht die andere zur Diashow (und zum Heizlüfter). Ruckelt es, die Einstellungen zurückdrehen oder den Leistungsmodus auf „Sparsam“ stellen.

## Funktionen

**Auf einen Blick**

- 📺 **Eine App für alles** — Plex, Jellyfin, Emby, TVHeadend-Live-TV, IPTV, YouTube (SmartTube), Radio, Telegram-Medien (Monogram), DLNA, Dateien/NAS, Fotos und Musik
- ▶️ **Drei Player in einem** — MPV, VLC und Media3 mit derselben Fernbedienung, demselben OSD und denselben Einstellungen; wählbar je Quelle oder Titel
- 🎨 **Echte Bildverarbeitung** — GPU-Upscaler, Skalierer, Debanding/Schärfen/Entrauschen, Deinterlacing, HDR-Tonemapping, SDR → HDR10 und Bewegungsglättung (SVP)
- 🔊 **Ton bis TrueHD/DTS-HD** — Passthrough, AC-3-Umwandlung, Mehrkanal-PCM und eine Ausweichkette, die immer bei funktionierendem Ton endet
- 🎮 **Spiele** — libretro-Player mit 41 Systemen und 60 Cores, Spielebibliothek aus deinen Ordnern oder RomM, Shader, Spielstände, Zurückspulen und RetroAchievements
- 🖥️ **PC-Spiele streamen** — Moonlight/Sunshine eingebaut, mit Controller, Tastatur und Touch als Maus
- 🌐 **Kennt dein Heimnetz** — Wake-on-LAN je Server, WireGuard eingebaut, Netzwerk-Symbol und -Panel mit dem Zustand jedes Servers
- 📱 **TV und Handy in einer APK** — Steuerkreuz am TV, Touch am Handy, Handy als Fernbedienung oder Gamepad, Android-Auto-Audio

<details>
<summary><b>📚 Quellen</b></summary>

- **Plex · Jellyfin · Emby** — Bibliotheken, Home-Reihen, Suche, Titelmusik, Android-TV-System- und Sprachsuche
- **TVHeadend** — Live-TV, EPG, Aufnahmen und Timer (Vor-/Nachlauf und Priorität ändern, löschen), Bilder aus dem Programm, von TMDb oder das Senderlogo
- **IPTV** — M3U-Listen mit XMLTV-Programm
- **SmartTube (YouTube)** — Feeds, SponsorBlock, Anmeldung per QR-Code, erweiterte Bildraten- und Qualitätswahl
- **Monogram (Telegram-Medien)** — Kanalmedien, voller Beitragstext, YouTube-Links, sechs Home-Reihen inklusive Fotos, Anmeldung per QR, Telefon und 2FA
- **X** — Videos, GIFs und Fotos im Lesemodus, mit Startseitenreihen und Suche. Siehe [Einrichtung und Kontohinweis](docs/x-integration.md).
- **Radio** — Internetsender nach Genre, Land und Sprache, Favoriten und zuletzt gehört, ohne Konto
- **Trailer** (TMDb) · **DLNA-Server** · **Fotos**
- **Dateien** — lokal/USB, SMB 1/2/3, NFSv3/v4, WebDAV, SFTP (Passwort oder SSH-Schlüssel); Musik mit Tags, Albumreihenfolge und Ordnerbildern

</details>

<details>
<summary><b>▶️ Wiedergabe</b></summary>

- **MPV, VLC und Media3** in einem gemeinsamen Player; Bildeinstellungen pro Titel gemerkt
- **Live-TV-Timeshift** — Pause, Spulen, zurück zu Live; EPG-Erinnerungen und TVHeadend-Direktaufnahme
- **Videotext** (mit Untertiteln) und **HbbTV / rote Taste**, wo der Sender es anbietet
- **Untertitel** — Begleitdateien, Suche bei OpenSubtitles.com (eigener API-Schlüssel), automatische Synchronisierung, eigenes Aussehen für Text-Untertitel
- **Player-Werkzeuge** — A-B-Wiederholung, Einzelbild, Lesezeichen, Bildschirmfotos, Sleep-Timer, geplante Wiedergabe
- **Als Nächstes** mit kompakter Karte, Schwellen für gesehen und Fortsetzen wie bei Kodi, flüssige Zeitleiste
- **OSD** — Statistik-Karten und Diagramme (FPS, Aussetzer, Decoder, Bildtransport, Hardware), schlichtes Layout ohne Titel und Cover
- **Musik** — lückenlose Wiedergabe, Songtexte (Plex, Jellyfin, LRCLIB), Visualizer und projectM
- **Mini-Player und Hintergrundwiedergabe**; Zurück führt zum laufenden Player
- **Klare Hinweise**, wenn eine Einstellung auf einen funktionierenden Weg ausweicht

</details>

<details>
<summary><b>🎨 Bild</b></summary>

- **MPV-Skalierer und GPU-Shader-Upscaler** — NNEDI3, RAVU, FSRCNNX, ArtCNN, Anime4K, NVIDIA NIS, AMD FSR
- **Debanding, Schärfen, Entrauschen, Filmkorn**, HDR-Tonemapping
- **Media3-GPU-Filter** mit den Kernels von MPV (EWA Lanczos, Robidoux, Splines, …), auf 4K-Panels in 4K gerendert
- **Deinterlacing** — BWDIF (auch mit Vulkan), YADIF, NNEDI, IVTC, …
- **Bewegungsglättung (SVP)** für MPV und VLC, auf der GPU, mit wählbarer Verarbeitungsauflösung
- **HDR10, HDR10+ und Dolby Vision**, soweit das Gerät es kann; **SDR → HDR10** ab Android 14
- **Anzeigemodus-Anpassung** für Bildrate und Auflösung
- **Vulkan-Ausgabe und Bildtransport ohne Kopie**, wo das Gerät es erlaubt

</details>

<details>
<summary><b>🔊 Ton</b></summary>

- **Audioprofile** je Ausgang (TV / HDMI-AVR / Kopfhörer)
- **Passthrough** — AC-3, E-AC-3, DTS, DTS-HD, TrueHD; **AC-3-Umwandlung** für Ausgänge, die nur Stereo-PCM annehmen
- **Ausweichkette** — Passthrough → AC-3-Umwandlung oder PCM → Stereo → Umwandlung am Server oder anderer Player; Fehler werden je Ausgang gemerkt
- **Upmix, Nachtmodus** (auch nach Uhrzeit), **Dialogverstärkung**, Normalisierung, 10-Band-EQ

</details>

<details>
<summary><b>🎮 Spiele & Streaming</b></summary>

- **libretro-Spieleplayer** — 41 Systeme, 60 Katalog-Cores von NES bis PlayStation 2, GameCube/Wii/Wii U, DS/3DS, PSP, Dreamcast, Saturn und die Commodore-Familie; mehrere Cores je System, drei signierte Core-Profile (Standard, Optimiert, A57)
- **Spielebibliothek** aus lokalen, USB- und NAS-Ordnern — Konsolen, Favoriten, zuletzt gespielt, A–Z, Home-Reihen, Metadaten und Cover; große Disc-Images direkt vom NAS
- **RomM** als eigenes System — Bibliothek, Firmware, Spielstände und Favoriten vom Server, offline spielbar
- **Spielstände wie Kapitel**, Zurückspulen, Vorspulen, Cheats, RetroAchievements, LAN-Spiel mit einem zweiten Ambient TV
- **Bild** — Filter (Röhre, Handheld, analoges Signal), RetroArch- und Slang-Shader-Pakete, ganzzahlige Skalierung, Vulkan-Ausgabe, SDR-Spiele als HDR10
- **Moonlight / Sunshine** — PC-Suche und Kopplung, Bibliothekskarten je Host, Hochformat am Handy, Touch als Maus oder Trackpad, klare Startfehler

</details>

<details>
<summary><b>🕹️ Steuerung</b></summary>

- **Menü-, Wiedergabe- und Spielsteuerung** — eigene Aktionen je Taste, gedrückt oder gehalten, für Fernbedienung, Tastatur und Controller, gewählt auf einem Bild des Geräts
- **Controller** bedienen die ganze App; Xbox-, PlayStation- und Nintendo-Modelle werden erkannt
- **Spiel-Layouts** je Konsole, Emulator und Spiel
- **Touch-Steuerung** am Handy und das gekoppelte **Handy als Gamepad** für den TV

</details>

<details>
<summary><b>🌐 Netzwerk</b></summary>

- **Wake-on-LAN** je Server (Rechner): ein gemeinsamer Weckvorgang für alle Dienste, Regel „beim App-Start“, „wenn ich etwas davon öffne“ oder „nur von Hand“, Wartezeit je Server; Plex, Jellyfin, Emby, TVHeadend, NAS und DLNA
- **Netzwerk-Symbol** neben Uhr und Wetter, mit **Netzwerk-Panel**: Netz, VPN, jeder Server und Internet, jeweils mit der passenden Aktion
- **WireGuard eingebaut**, je Server schaltbar
- **Offline-Server** behalten ihre gespeicherten Reihen; Erneut versuchen weckt nur einen Rechner, der wirklich aus ist
- **DLNA-Empfänger** — Wiedergabe von BubbleUPnP, VLC, …

</details>

<details>
<summary><b>📱 Oberfläche & Geräte</b></summary>

- **TV (Steuerkreuz / Seitenleiste)** und **Handy (Touch)** in einer APK; Videos am Handy mit Zoom und Verschieben per Finger
- **Handy ↔ TV koppeln** — Fernbedienung, Wiedergabe senden, Konten und Einstellungen übertragen
- **Android-Auto-Audio** — Radio, IPTV-/TVHeadend-Radio, Plex/Jellyfin/Emby-Musik, DLNA, lokale und NAS-Musik
- **Aussehen** — 14 Akzent-Materialien mit wählbarer Lichtbewegung, Lichtstimmungen über Home, Seitenübergänge, eigene TV-Oberflächenauflösung
- **Uhr und Wetter** in Seitenköpfen, auf Home und im Player; Wetter mit Vorhersagen und Radar-/Satellitenkarten, auch als Bildschirmschoner
- **Menütöne** mit Klangpaketen, Testfolge und vollständigem Klang-Editor
- **Speicherort** — Caches, Datenbanken und Spielebibliothek auf USB-Laufwerk oder SD-Karte
- **Leistungsmodi** Auto / Ausgewogen / Sparsam, Bildschirmschoner, Kanäle auf dem Startbildschirm
- **Log-Ansicht** (Suche, Filter, ZIP-Export), Sicherung der Einstellungen mit verschlüsselten Zugangsdaten, Oberfläche auf Deutsch und Englisch

</details>

**Spotify:** in regulären Builds derzeit abgeschaltet. Spotify liefert dem librespot-basierten Backend keine nutzbaren Audio-Schlüssel mehr; die Quelle ist daher ausgeblendet statt beworben.

📖 Jede Einstellung und Player-Option: **[Funktionskompendium](docs/DOCUMENTATION.de.md)** · [English](docs/DOCUMENTATION.md) · [Doku-Index](docs/README.de.md)

## Für das beste Erlebnis gebaut

Ambient TV ist keine dünne Hülle um Standard-Bibliotheken. Die App selbst, die mitgelieferten Engines und Bibliotheken, die Shader und die Spiele-Cores wurden stark optimiert, um auf jedem Gerät das bestmögliche Nutzererlebnis zu erreichen: angepasste Builds von mpv, FFmpeg, VLC und LibretroDroid, Bildtransport ohne Kopien und Vulkan-Wege, GPU-residente Bewegungsglättung, auf ARM abgestimmte Core-Profile, schneller Start und Ausweichwege, die die Wiedergabe am Laufen halten, wenn ein Gerät etwas nicht kann.

## Voraussetzungen

| Voraussetzung | Details |
| --- | --- |
| **Geräte** | Android TV / Google TV, Handys und Tablets mit **Android API 29+** |
| **ABIs** | arm64-v8a · armeabi-v7a · x86 · x86_64 |
| **Geräteabhängig** | Vulkan-Ausgabe/-Dekodierung, SDR → HDR (Android 14+, HDR10-Display), Passthrough-Formate, SVP, Vulkan für GPU-Spiele-Cores |
| **Netzwerk** | LAN zu Medienserver/NAS/RomM; Internet für Plex-Link, SmartTube, Trailer, Monogram und zum Laden von Spiele-Cores |
| **Build** | **JDK 17**, Android SDK/NDK (`ANDROID_NDK_HOME` oder `ANDROID_NDK_ROOT`); optional Keystore |

## Release-APK auswählen

[Installation und Obtainium](docs/INSTALLATION.de.md)

Die [Release-Downloads](https://seinist.github.io/ambient-tv/releases.html#app) zeigen die APKs nach Variante. Wähle die APK für die Architektur deines Geräts.

- **Full** (`ambient-tv-full-<abi>-<version>.apk`) enthält die mit dem Release ausgelieferten Bibliotheken.
- **Modular** (`ambient-tv-modular-<abi>-<version>.apk`) lädt die benötigten Bibliotheken über **Einstellungen → Systeme → Systembibliotheken**. Dort kannst du auch kompatible signierte Pakete installieren. Danach die App neu starten.

Beide Varianten verwenden dieselbe App-ID. Installiere jeweils eine Variante. Details stehen unter [APK-Updates und Variantenwechsel](docs/app-updates.md).

## Bauen

<details>
<summary><b>Bauen & starten</b></summary>

```bash
# Debug-APK (baut Native-Engines bei Bedarf mit)
./build.sh debug

# Signiertes Release (wenn keystore.properties vorhanden)
./build.sh release

# Nur ARM-Release (arm64-v8a und armeabi-v7a)
./build.sh release-arm

# Full und Modular mit lokalen Bibliothekspaketen testen
./build.sh modular-local arm
./build.sh modules-push

# Privater Build: Account-Schlüssel aus private-keys.env (git-ignoriert,
# Vorlage private-keys.env.example) einbauen; die Eingaben in den Einstellungen entfallen.
# Schlüssel in einer APK sind auslesbar: solche Builds nie veröffentlichen.
PRIVATE_KEYS=1 ./build.sh release

# Einzelne ABI (ARM TV / Geräte)
./build.sh arm64
./build.sh armv7

# Emulator-ABIs
./build.sh x86
./build.sh x86_64

# Gradle-Maven-Abhängigkeiten prüfen / aktualisieren (stabile Releases)
./build.sh deps-check
./build.sh deps-update
./build.sh deps-update media3  # optional nur Media3
MEDIA3_CHANNEL=prerelease ./build.sh deps-check media3

# Externe Engines prüfen / Pins aktualisieren
./build.sh libs-check
./build.sh libs-update
# Emulator-Core-Pins separat prüfen / aktualisieren
./build.sh cores-check
./build.sh cores-update
./build.sh cores-update ppsspp
```

Alle registrierten Cores werden über `cores/cores.json` verwaltet. `cores-update` löst die konfigurierten Upstream-Refs auf, prüft Hotpath-, Vulkan- und Build-Anker und behält inkompatible Pins bei. Signierte Core-Releases werden erst durch die CI-Builds erzeugt. Die drei öffentlichen Ambient-TV-Profile sind Ambient TV Default (`baseline`), Optimized (`optimized`) und A57 (`optimized-a57`, nur ARM64). A57 kann auf Optimized und anschließend Default zurückfallen. Buildbot ist eine separate Herkunft, kein viertes Performance-Profil. Verfügbare Binärdateien und unterstützte Architekturen sind in den [Core- und Release-Informationen](docs/LIBRETRO_FOLLOWUPS.md) beschrieben. Wii nutzt Dolphin mit getrennten Wii-/GameCube-Controller-Einstellungen und systembezogenen Handy-/Companion-Layouts für Wiimote, Querformat, Nunchuk, Classic, Classic Pro und GameCube. MotionPlus nutzt das entsprechende Layout; die Funktion hängt vom Core und den verfügbaren Bewegungssensoren ab.

**Core-Erweiterung:** Doom (PrBoom), Quake (TyrQuake), Quake II (vitaQuake II), Pokémon Mini (PokeMini), Intellivision (FreeIntv), Atari Jaguar (Virtual Jaguar), 3DO (Opera), Vectrex (vecx), Odyssey²/Videopac (o2em) und ColecoVision (Gearcoleco) sind mit Build-Rezepten und Systemintegration im Katalog erfasst. Der Katalog enthält 60 Core-IDs und 41 registrierte Spielsysteme. Die verfügbaren Binärdateien hängen vom veröffentlichten Release und der Architektur ab. Ein Vulkan-Frontend kann Software-Frames ausgeben; das bedeutet weder einen nativen Vulkan-Renderer im Emulator noch durchgängiges Zero-Copy. Direkter Bildspeicher wird zur Laufzeit ausgehandelt, bei Bedarf greift ein Kopierpfad. Siehe [Core-spezifische Nachweise und Freigabekriterien](docs/LIBRETRO_FOLLOWUPS.md#core-expansion-and-rendering-evidence-594) für technische Details.

Lokale APK-Builds mit `build.sh` reservieren eine Build-Nummer pro Aufruf und aktualisieren `version.properties` sowie beide README-Versionsanzeigen erst nach erfolgreicher Fertigstellung aller angeforderten APKs und des Release-Packagings. Fehlgeschlagene Builds erhöhen den Zähler nicht.

Artefakte landen unter `dist/` (z. B. `ambient-tv-full-arm64-<version>.apk`, `ambient-tv-full-x86_64-<version>.apk`). Vorab-Suffixe wie `beta`, `alpha` oder `rc` bleiben am Ende, die Build-Nummer steht davor (`ambient-tv-full-arm64-1.0.270-beta.apk`).

Gradle direkt (mit automatischer MPV/FFmpeg-Vorbereitung bei fehlenden Local-Audio-Headern oder -Bibliotheken): `./gradlew :app:assembleDebug` – für produktnahe Builds `./build.sh` bevorzugen. `SKIP_MPV_NATIVE=1` überspringt den nativen MPV-Build (schnelle Builds/CI), z. B. `SKIP_MPV_NATIVE=1 ./gradlew :app:assembleDebug :app:testDebugUnitTest`.

Details und Umgebungsvariablen: [docs/DOCUMENTATION.de.md §14](docs/DOCUMENTATION.de.md#14-entwicklung-und-build) · [EXTERNAL_LIBRARIES.md](EXTERNAL_LIBRARIES.md)

</details>

<details>
<summary><b>Release-Signierung</b></summary>

Der Release-Keystore und `keystore.properties` liegen nicht im Repository (beide stehen in `.gitignore`). Zum Signieren entweder eine lokale `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) neben `build.sh` ablegen oder setzen:

```bash
export AMBIENT_TV_KEYSTORE_FILE=/pfad/zu/release.jks
export AMBIENT_TV_KEYSTORE_PASSWORD=…
export AMBIENT_TV_KEY_ALIAS=…
export AMBIENT_TV_KEY_PASSWORD=…
```

Ohne beides funktionieren Debug-Builds, Release-APKs bleiben unsigniert. `./build.sh gen-keystore` erzeugt einen neuen Schlüssel.

</details>

<details>
<summary><b>Einstellungen (Kurz)</b></summary>

| Bereich | Inhalt |
| --- | --- |
| Start & Bedienung | Home-Reihen, Medienauswahl, Sprache, Bibliothek |
| Darstellung | Theme, Akzent, Skalierung, **Leistung**, Hintergrundvideo, Bildschirmschoner |
| Systeme & Konten | Plex / Jellyfin / Emby / TVH / IPTV / SmartTube / Radio / Monogram / Trailer / DLNA / RomM / Dateien |
| Geräte & Netzwerk | Handy & Geräte, UPnP-Receiver, WireGuard / VPN, Server & Wake-on-LAN |
| Wiedergabe | Player-Backend, Untertitel, „Als Nächstes“, Spulen & Fortsetzen, Spiele (Cores, BIOS, Spieleordner, Shader-Pakete) |
| Bild & Ton | Bild-/Audioprofile, Visualizer, Fotos |
| App & Daten | Backup, Diagnose, Menü-/Wiedergabe-/Spielsteuerung, Erweitert, Über |


</details>

### Monogram einrichten (Telegram-Medien)

> **Inoffizieller Client, nutzt die Telegram-API.** Monogram in Ambient TV ist keine App von Telegram.

**Lizenz:** Die Monogram-Integration steht unter **GPL-3.0-only**. Sein vollständiger Quellcode ist dieses Repository plus das festgelegte Upstream-Monogram-Release in `gradle/external-versions.properties` (`MONOGRAM_VERSION`, derzeit Release 0.5.0, mit geprüftem Tag-Commit `MONOGRAM_REF` und mono-rs-Submodul-Commit `MONOGRAM_MONO_RS_REF`), mit den Änderungen aus `scripts/patch_monogram_leave.py`; jede von diesem Skript geänderte Upstream-Datei trägt einen datierten Änderungshinweis.

<details>
<summary>Eigene Telegram-API-ID und API-Hash hinterlegen und per TV-QR-Code oder Telefoncode anmelden</summary>

**Verfügbarkeit:** Full-Releases liefern Monogram mit. Bei Modular installierst du zuerst die Monogram-Systembibliothek. Zum Aktivieren brauchst du eigene Telegram-API-Zugangsdaten. Entwickler-/Debug-Builds können Monogram auslassen; Details stehen in der [technischen Integrations- und Build-Doku](docs/monogram-integration.md). GPL-Lizenzpflichten und Telegram-API-Bedingungen gelten weiterhin. Die Wiedergabekompatibilität hängt vom Renderer, Medienformat und Gerät ab.

1. Mit deinem **Telegram-Konto** unter [my.telegram.org/apps](https://my.telegram.org/apps) anmelden und eine Telegram-API-Anwendung erstellen. **API-ID** (Zahl) und **API-Hash** (32 Hex-Zeichen) kopieren.
2. In der Ambient-TV-Release-APK **Einstellungen › Medienquellen & Konten › Monogram** öffnen. Die API-Felder sind auch bei noch deaktiviertem System verfügbar.
3. **API-ID** und **API-Hash** eintragen und **API-Zugangsdaten speichern** wählen. Der Hash wird verdeckt eingegeben; die Werte landen verschlüsselt auf dem Gerät, **nicht** fest in der APK.
4. **Monogram aktivieren**. Im Kontoabschnitt erscheint der Anmeldestatus mit den passenden Wegen:
   - **Android TV:** **Mit QR-Code anmelden** wählen. Telegram auf einem **bereits angemeldeten Handy** öffnen, unter **Einstellungen › Geräte** den QR-Code scannen und die Anmeldung bestätigen. Dies ist ein Telegram-`tg://`-Anmeldetoken.
   - **Handy oder Alternative am TV:** Telefonnummer mit Ländervorwahl eintragen, **Anmeldecode senden** wählen und den von Telegram erhaltenen Code bestätigen. Bei Bedarf das Passwort für die **Zwei-Schritt-Verifizierung** eingeben. Am Handy wird der QR-Login nicht angezeigt, da es den eigenen Bildschirm nicht scannen kann.
5. Sobald **Verbundenes Konto** erscheint, die sechs Monogram-Tabs bzw. Home-Reihen einrichten: **Neue Medien, Kanäle, Videos, YouTube-Links, Musik und Audio, Fotos**. YouTube-Videos öffnen sich über die vorhandene SmartTube-Auswahl; vollständige Telegram-Beitragstexte stehen auf der Detailseite.

**Backup:** Das normale Einstellungsbackup sichert Monogram, Menü/TV-Chips und Home-Reihen. **Export mit Zugangsdaten** enthält außerdem API-ID und API-Hash in einer passwortverschlüsselten Sicherung, **nicht** aber die Telegram-Anmeldung oder privat heruntergeladene Medien. Nach einem Gerätewechsel ist eine erneute Anmeldung erforderlich. Zum Ändern der API-Zugangsdaten zuvor abmelden.

</details>

### Releases

Ein `v*`-Tag baut die signierten Release- und Debug-APKs und veröffentlicht ein GitHub-Release – Einrichtung, Secrets und Versionierung: [Build-Doku §14.5](docs/DOCUMENTATION.de.md#145-releases-und-versionierung).


## Ausprobieren & mitgestalten

Ambient TV entsteht aus Leidenschaft – für alle, die mehr aus ihrem Mediensetup holen wollen. **Probier es aus**, kitzle das Letzte aus den Filtern heraus (mit Gefühl – siehe Haftungsausschluss) und sag mir, wie es dir gefällt: Fehler, Abstürze, Ideen und „Wäre schön, wenn …“ sind in den [Issues](../../issues) jederzeit willkommen. Jede Rückmeldung hilft, Ambient TV zum besten Medien-Client auf Android TV zu machen.

## Bekannte Grenzen

- Die NNEDI-Deinterlace-Gewichte (`app/src/main/res/raw/nnedi3_deinterlace_weights.bin`, GPL-2.0-or-later) bleiben im Baum; andere native Bibliotheken (MPV/FFmpeg, …) baut oder lädt `./build.sh` beim ersten Mal.
- Keine Garantie für jede Codec-/Filter-Kombination auf jedem Gerät; Bildfilter brauchen eine GPU-Videoausgabe
- Dateien: kein NFS-Kerberos, kein NFSv4.1+, keine NetBIOS-Suche, kein FTP; WebDAV mit Basic- oder Digest-Anmeldung
- DLNA-Renderer: kein Google Cast, keine DRM-Inhalte, keine Bilder
- Spiele: Die Cores für PlayStation 2, Wii U und Ymir (Saturn) sind experimentell. Die Core- und Spielekompatibilität hängt von Hardware und Architektur ab. GameCube, Wii, Wii U, 3DS und PlayStation 2 brauchen ein 64-Bit-Gerät, 32-Bit-TVs (armeabi-v7a) können nur die für diese ABI verfügbaren Cores verwenden. Die Core-Auswahl und signierten Builds sind vom jeweiligen Core und dessen ABI-Unterstützung abhängig. ROMs, BIOS-Dateien und Spieledatenbanken sind nicht enthalten

## Dokumentation

| Dokument | Sprache |
| --- | --- |
| [docs/DOCUMENTATION.md](docs/DOCUMENTATION.md) | English (Standard, vollständig) |
| [docs/DOCUMENTATION.de.md](docs/DOCUMENTATION.de.md) | Deutsch (vollständig) |
| [README.md](README.md) | English – Kurzüberblick |
| [docs/README.md](docs/README.md) | Docs-Index (EN) |
| [docs/RETRO_GAME_LIBRARY.md](docs/RETRO_GAME_LIBRARY.md) · [docs/game-player-osd.md](docs/game-player-osd.md) · [docs/game-metadata.md](docs/game-metadata.md) | EN – Spiele: Bibliothek, Spiele-Player, Metadaten |
| [EXTERNAL_LIBRARIES.md](EXTERNAL_LIBRARIES.md) | EN – Engine-Pins |

## Danksagung

Ambient TV steht auf den Schultern vieler Open-Source-Projekte. Ein großes Dankeschön an alle Entwicklerinnen und Entwickler der Player, Engines, Bibliotheken, Shader und Emulator-Cores, die diese App möglich machen, und an alle, die ihre Arbeit frei teilen. Ihre Lizenzen stehen in der App unter **Über** und in `third_party_licenses/`.

## Lizenz

Dieses Projekt steht unter **[Creative Commons Zero v1.0 Universal (CC0-1.0)](LICENSE)** – Verzicht auf Urheberrechte soweit rechtlich möglich; ohne Garantie.

Drittanbieter-Engines und Marken (Plex, Jellyfin, Emby, YouTube/SmartTube, …) unterliegen eigenen Lizenzen und Kennzeichnungen – siehe „Über“ in der App und `third_party_licenses/`.

**Gebaute APKs:** Die App enthält GPL-lizenzierte Bestandteile (mpv: GPL-2.0-or-later; FFmpeg, von mpv-android mit `--enable-gpl --enable-version3` gebaut: GPL-3.0-or-later; NNEDI-Gewichte: GPL-2.0-or-later; TVHeadend-Logo: GPL-3.0-or-later) und LGPL-Bestandteile (VLC, SVP-Adapter); der Spiele-Player nutzt LibretroDroid (GPL-3.0). libretro-Cores sind nie enthalten: Jeder Core wird auf Wunsch geladen und behält seine eigene Lizenz (manche erlauben nur nicht-kommerzielle Nutzung). Die enthaltenen GLSL-Shader stehen unter LGPL-3.0-or-later, MIT, BSD-2-Clause oder CC0-1.0 (siehe `SHADER_SOURCES_027.json`). Aus diesem Repository gebaute APKs werden daher unter den Bedingungen der **GNU GPL v3.0** verteilt; der zugehörige Quelltext ist dieses Repository plus die gepinnten Upstream-Quellen in `gradle/external-versions.properties`.

---

<div align="center"><sub>Ambient TV · gemacht für den großen Bildschirm · <a href="#warum">warum es das gibt</a></sub></div>
