# Ambient TV installieren

[English](INSTALLATION.md)

1. Öffne die [App-Downloads](https://seinist.github.io/ambient-tv/releases.html#app). Wähle im neuesten regulären App-Release **Full** oder **Modular**.
2. Lade die APK für dein Android-Gerät. Die aktuelle App benötigt Android 10 (API 29) oder neuer.

| Android-ABI | Architektur im APK-Dateinamen |
| --- | --- |
| `arm64-v8a` | `arm64` |
| `armeabi-v7a` | `armv7` |
| `x86_64` | `x86_64` |
| `x86` | `x86` |

Maßgeblich ist das installierte Android-System. Mit ADB kannst du die ABI über `adb shell getprop ro.product.cpu.abilist` abfragen.

**Full** enthält die mit dem Release ausgelieferten Bibliotheken. Bei **Modular** installierst du die benötigten Bibliotheken über **Einstellungen → Systeme → Systembibliotheken** und startest Ambient TV anschließend neu. Beide Varianten haben die App-ID `com.ambient.tv`. Installiere pro Gerät eine Variante. [Varianten und Updates](app-updates.md)

Öffne die heruntergeladene APK auf dem Gerät. Auf dem TV kannst du sie über das Heimnetz oder per USB übertragen. Android fragt gegebenenfalls nach der Installationsberechtigung für die App, mit der du die Datei öffnest.

[![QR-Code zu den App-Downloads](assets/install-qr.png)](https://seinist.github.io/ambient-tv/releases.html#app)

## Updates

Nutze **Einstellungen → Über → App-Updates** oder verfolge dieselbe Variante mit Obtainium.

Öffne auf der [Downloadseite](https://seinist.github.io/ambient-tv/releases.html#app) den Abschnitt **Obtainium** und wähle **Full** oder **Modular**. Prüfe den Import und bleibe für Updates bei derselben Variante. Die Konfigurationen filtern nach Releasetitel und APK-Dateiname. Die ABI wählt Obtainium automatisch aus. Kontrolliere vor der Installation die angebotene APK. [Obtainium-Importformat](https://wiki.obtainium.imranr.dev/deep_links/)

Für die manuelle Einrichtung füge `https://github.com/seinist/ambient-tv` in Obtainium hinzu. Lass Vorabversionen deaktiviert, erlaube die Suche nach älteren passenden Releases und verwende `^Ambient TV [0-9]` als Releasetitel-Filter. Wähle einen APK-Filter und aktiviere die automatische Architekturauswahl.

- Full: `^ambient-tv-full-(arm64|armv7|x86_64|x86)-[0-9]+[.][0-9]+[.][0-9]+[.]apk$`
- Modular: `^ambient-tv-modular-(arm64|armv7|x86_64|x86)-[0-9]+[.][0-9]+[.][0-9]+[.]apk$`

Falls die automatische Suche fehlschlägt, wähle die APK im [aktuellen App-Release auf GitHub](https://github.com/seinist/ambient-tv/releases/latest) von Hand.
