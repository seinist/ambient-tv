# Dokumentation · Ambient TV

**Sprachen:** [English](README.md) · **Deutsch**

Vollständige Nutzer- und Entwicklerdokumentation:

- **[DOCUMENTATION.md](DOCUMENTATION.md)** – English (Standard): Funktionskompendium: alle Einstellungen, Player Video/Audio, Quellen, Leistungsmodi, Backup, Build
- **[DOCUMENTATION.de.md](DOCUMENTATION.de.md)** – Deutsch (vollständig)

Aktuelle Funktionen im Kompendium:

- [IPTV mit M3U/XMLTV](DOCUMENTATION.de.md#410-iptv-m3uxmltv)
- [Radio Browser: Internetradio, Favoriten, Kategorien und Suche](DOCUMENTATION.de.md#45-radio-radio-browser)
- [Android Auto (Audiobrowser)](DOCUMENTATION.de.md#54-android-auto-audio)
- [Separate TV-Oberflächenauflösung](DOCUMENTATION.de.md#35-aussehen)
- [Timeshift, Direktaufnahme und Erinnerungen](DOCUMENTATION.de.md#69-live-tv-timeshift-direktaufnahme-und-erinnerungen)
- [Dateien/NAS mit WebDAV, SFTP und Musik-Tags](DOCUMENTATION.de.md#48-dateien)
- [Externe und Online-Untertitel](DOCUMENTATION.de.md#62-untertitel)
- [Wake-on-LAN-Gruppen](DOCUMENTATION.de.md#53-server--wake-on-lan)
- [Uhr](DOCUMENTATION.de.md#39-uhr)
- [Wetter: Orte, Anzeigeschalter und manuelle Kartenanbieter](DOCUMENTATION.de.md#310-wetter)
- [Aufnahmen und Timer: bearbeiten, löschen, Bilder](DOCUMENTATION.de.md#43-tvheadend)
- [Media3-GPU-Filter (MPV-Kernel, RAVU, NIS, Korn, Entrauschen)](DOCUMENTATION.de.md#74-bildoptionen-vlc-und-media3)
- [Untertitel-Aussehen und automatische Synchronisierung](DOCUMENTATION.de.md#62-untertitel)
- [Nachtmodus nach Uhrzeit](DOCUMENTATION.de.md#66-audioprofile)
- [Player-Werkzeuge: A-B, Einzelbild, Lesezeichen, Bildschirmfotos, Songtexte, lückenlos](DOCUMENTATION.de.md#71-menü-wiedergabeeinstellungen)
- [Startseiten-Ansicht und Offline-Server](DOCUMENTATION.de.md#31-startseiten-reihen)
- [Monogram (Telegram-Medien): Funktionen, sechs Home-Reihen und Anmeldung](DOCUMENTATION.de.md#411-monogram-telegram-medien)
- [Monogram-API-ID/-Hash, QR-Anmeldung und technische Integration](monogram-integration.md)
- [Spiele (libretro): 41 Systeme, Spiele-Menü und Bibliothek, Touch-Steuerung, Shader-Pakete, Core wiederherstellen](DOCUMENTATION.de.md#9-app--daten)
- [Menü-, Wiedergabe- und Spielsteuerung: Tastenaktionen, Controller, Belegungen je Konsole, Emulator und Spiel](DOCUMENTATION.de.md#9-app--daten)
- [RomM-Spieleserver: Bibliothek, Firmware, Speicher-, Spielstände, Memory Cards und Favoriten auf dem Server](DOCUMENTATION.de.md#412-romm-spieleserver)
- [Schwellen für gesehen und Fortsetzen, Spulen mit dem Steuerkreuz](DOCUMENTATION.de.md#64-spulen--fortsetzen)
- [Minimalistischer NextUp-Dialog](DOCUMENTATION.de.md#63-intros-abspann-und-nächste-folge)
- [Retro-Spielebibliothek: Ordner, Katalog, Home-Reihen (EN)](RETRO_GAME_LIBRARY.md)
- [Spiele-Metadaten, Cover, Build-Schlüssel und einzelne ROM-Ordner](game-metadata.md)
- [Spiele-OSD, Controller, Handy-Menüsteuerung und Rewind](game-player-osd.md)
- [Moonlight: PC-Spiele streamen, Suche, Kopplung, Touch als Maus](DOCUMENTATION.de.md#413-moonlight-pc-spiele-streamen)
- [Server je Rechner, Weckregeln, Netzwerk-Symbol und -Panel](DOCUMENTATION.de.md#53-server--wake-on-lan)
- [Speicherort auf einem externen Laufwerk](DOCUMENTATION.de.md#91-speicherort)
- [Menütöne: Klangpakete, Testfolge, Sound-Editor](DOCUMENTATION.de.md#38-menütöne)
- [Ton-Ausweichkette](DOCUMENTATION.de.md#66-audioprofile)
- [System- und Sprachsuche](DOCUMENTATION.de.md#111-android-tv)

## Aktuelle Wiedergabe- und Spielefunktionen

- [Statistik-OSD, Planen, SmartTube-Qualität, Cores, GPU-Transport, HDR und Backups](DOCUMENTATION.de.md#16-aktuelle-wiedergabe--und-spielefunktionen)
- [RetroArch-Upscaler und signierte Shader-Releases (EN)](OPTIONAL_RETROARCH_UPSCALERS.md)
- [Spiele-Bildfilter und Shader-Pakete (EN)](LIBRETRO_GAME_SHADERS.md)
- [Libretro-Bildtransport-Audit (EN)](audits/2026-11-29-libretro-zero-copy.md)
- [Statistik-OSD-Audit (EN)](audits/2026-11-29-stats-osd-audit.md)
- [Video-GPU-Bildtransport (EN)](mpv-frame-transport.md)

## Installation und Veröffentlichung

- [Ambient TV installieren](INSTALLATION.de.md) — APKs, TV-Installation und Updates.
- [FOSS-Distribution (EN)](FOSS_DISTRIBUTION.md) — unabhängige Vertriebswege und Lizenzen.
- [Pressepaket (EN/DE)](PRESS_KIT.md) und [Veröffentlichungsplan (EN)](PUBLIC_LAUNCH.md).

## Technische Referenz

- [Entwicklerdokumentation zur Validierung (EN)](ENGINEERING_VALIDATION.md): Abnahmeverfahren, Freigabekriterien und historische Auditnachweise.

## Weitere Projektnotizen (Repo-Root)

Technische Notizen im Repository:

| Datei | Thema |
| --- | --- |
| [`EXTERNAL_LIBRARIES.md`](../EXTERNAL_LIBRARIES.md) | Gepinnte Engines und Update-Workflow |
| [`MPV_NATIVE_INTEGRATION.md`](../MPV_NATIVE_INTEGRATION.md) | Nativer MPV-Build und JNI-Anbindung |
| [`BRANDING.md`](../BRANDING.md) | Anzeigename und Grafiken |

**Spotify:** in regulären Builds deaktiviert, weil Spotify dem verwendeten Wiedergabekern keine funktionierenden Audioschlüssel mehr bereitstellt. Siehe den [Überblick](DOCUMENTATION.de.md#1-überblick).

Maßgeblich für Nutzerfunktionen sind die App-Strings und [`DOCUMENTATION.md`](DOCUMENTATION.md) / [`DOCUMENTATION.de.md`](DOCUMENTATION.de.md).
