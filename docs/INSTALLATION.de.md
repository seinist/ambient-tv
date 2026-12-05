# Ambient TV installieren

**Einfach im Einstieg. Frei in der Anpassung.** Verbinde die Medienquellen, die du ohnehin nutzt. Alle erweiterten Einstellungen sind optional.

1. Öffne die [Installationsseite](https://seinist.github.io/ambient-tv/?lang=de#install) oder die [GitHub-Releases](https://github.com/seinist/ambient-tv/releases). Wähle ein App-Release mit einer APK namens `ambient-tv-…apk`. Core- und Shader-Releases sind nicht die App.
2. Wähle die Android-Architektur deines Geräts. Der aktuelle Quellcode setzt Android 10 (API 29) oder neuer voraus. Die konkreten Anforderungen einer APK stehen in deren Release-Hinweisen.

| APK-Präfix | Android-ABI | Typische Geräte |
| --- | --- | --- |
| ambient-tv-arm64- | arm64-v8a | Die meisten neueren Handys und 64-Bit-TV-Firmware |
| ambient-tv-armv7- | armeabi-v7a | 32-Bit-Android-TV-Boxen, auch mit 64-Bit-Prozessor |
| ambient-tv-x86_64- | x86_64 | Geeignete Emulatoren und Intel-basierte Android-Geräte |
| ambient-tv-x86- | x86 | Ältere 32-Bit-Intel-Android-Geräte |

Entscheidend ist die ABI des Betriebssystems, nicht allein der Prozessor. Per ADB: `adb shell getprop ro.product.cpu.abilist`.

3. Öffne die APK am Handy mit einem vertrauenswürdigen Dateimanager. Am Fernseher kannst du sie per USB-Stick oder über das lokale Netzwerk übertragen. Erlaube die Installation unbekannter Apps nur für den verwendeten Installer und entziehe die Berechtigung danach wieder. Android-Schutzfunktionen bleiben eingeschaltet.
4. Öffne Ambient TV und verbinde unter Einstellungen → Medienquellen & Konten die gewünschten Quellen. Aktiviere nur die Systeme, die du nutzt. Einfach mit den Standardeinstellungen loslegen und später Startseite, Aussehen, Steuerung und Wiedergabe individuell anpassen.

## Aktualisierungen

Der aktuelle Quellcode enthält einen Updater mit signaturgeprüften APKs unter Einstellungen → Über → App-Updates. Automatische Prüfung ist optional. Er setzt ein kompatibles veröffentlichtes APK und dessen `update.json` voraus; ältere Releases enthalten diese Funktion möglicherweise noch nicht. Alternativ die passende APK des nächsten App-Releases installieren oder [Obtainium](https://github.com/ImranR98/Obtainium) nutzen.

Sobald ein finales App-Release veröffentlicht ist, kannst du den vorkonfigurierten Obtainium-Link auf der [Installationsseite](https://seinist.github.io/ambient-tv/?lang=de#install) nutzen (Bestätigung erforderlich) oder die Einstellungen manuell setzen. In Obtainium `https://github.com/seinist/ambient-tv` hinzufügen, automatische ABI-Filterung aktivieren, sofern verfügbar, und folgenden APK-Dateinamensfilter setzen:

```regex
^ambient-tv-(arm64|armv7|x86_64|x86|universal)-[0-9][A-Za-z0-9._-]*\.apk$
```

Falls ein Release-Titelfilter angeboten wird, für künftige reguläre Releases `^Ambient TV [0-9]` verwenden und die Vorschau kontrollieren; ältere Titel können abweichen. Nur App-Releases mit passenden APKs wählen. Wenn die automatische Erkennung scheitert, Installationsseite oder manuelle Release-Auswahl nutzen. [Obtainium-Quellenoptionen](https://wiki.obtainium.imranr.dev/sources/).

Android verlangt dieselbe kompatible Signatur für ein Update. Eine bestehende Installation nicht deinstallieren, nur um einen Signaturkonflikt zu umgehen. Einstellungen vorher sichern. [Technische Update-Dokumentation](app-updates.md).

## Was ist enthalten?

Ambient TV ist ein Client für eigene Medienquellen und unterstützte Dienste, kein Anbieter von Filmen, Abonnements, ROMs, BIOS-Dateien oder IPTV-Listen. Manche Integrationen benötigen Konten, API-Zugangsdaten oder einen separaten Host. In älteren APKs können Funktionen fehlen, die im aktuellen Quellcode dokumentiert sind. Maßgeblich sind die Release-Hinweise. Das Projekt ist frei und quelloffen; Komponentenlizenzen und Build-Beschränkungen siehe [FOSS-Distribution](FOSS_DISTRIBUTION.md).

[Dokumentation](README.de.md) · [Problem melden](https://github.com/seinist/ambient-tv/issues/new)
