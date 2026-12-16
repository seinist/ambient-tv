# GitHub-Release-Builds

Der Workflow **Build release** ruft `bash build.sh release` auf und baut alle vier
Architekturen inklusive nativer Engines und Monogram. Er erstellt signierte APKs,
`update.json` und einen GitHub-Release-Entwurf. Die Dateinamen kommen unverändert
aus `build.sh`.

## Einmalige Einrichtung

Den Workflow nach `main` pushen. Unter **Settings → Secrets and variables → Actions**
folgende Repository-Secrets hinterlegen:

| Secret | Inhalt |
| --- | --- |
| `AMBIENT_TV_KEYSTORE_BASE64` | Base64-Inhalt des bestehenden Release-Keystores |
| `AMBIENT_TV_KEYSTORE_PASSWORD` | Keystore-Passwort |
| `AMBIENT_TV_KEY_ALIAS` | Alias des Release-Schlüssels |
| `AMBIENT_TV_KEY_PASSWORD` | Passwort des Schlüssels |

Für Updates bestehender Installationen denselben Keystore wie beim lokalen Build
verwenden. Base64 lokal mit `base64 -w0 keystore/release.jks` erzeugen und direkt
als Secret speichern. Ohne vollständige Signierung bricht der Workflow früh ab.

## Release im Browser bauen

1. **Actions → Build release → Run workflow** öffnen und den gewünschten Branch wählen.
2. `version_name` (z. B. `1.0-beta`) und `version_code` (z. B. `274`) eingeben.
   Leere Felder übernehmen die Werte aus `version.properties` des gewählten Commits.
   Für installierbare Updates muss der Code höher als bei der vorherigen Version sein.
3. Nach erfolgreichem Build unter **Releases** den Entwurf prüfen und veröffentlichen.
   Die Dateien stehen zusätzlich als Actions-Artefakt bereit.

Beispiel: `1.0-beta` und Code `274` ergeben den Tag `v1.0.274-beta` und:

- `ambient-tv-full-arm64-1.0.274-beta.apk`
- `ambient-tv-full-armv7-1.0.274-beta.apk`
- `ambient-tv-full-x86-1.0.274-beta.apk`
- `ambient-tv-full-x86_64-1.0.274-beta.apk`
- `update.json`

Auch stabile Versionen enthalten den Build-Code: `1.0` und Code `353` ergeben
`ambient-tv-full-arm64-1.0.353.apk` und beim manuellen Workflow den Tag `v1.0.353`.
Debug- und unsignierte APKs verwenden dieselbe Versionsbezeichnung, z. B.
`ambient-tv-debug-1.0.353.apk` und `ambient-tv-full-arm64-unsigned-1.0.353.apk`.
Ein bereits enthaltener Code wird nicht doppelt angehängt (`1.0.353` bleibt bei
Code `353` unverändert). Name und Code stammen direkt aus den AGP-Metadaten der
gebauten APK. Damit stimmen Dateiname, lokaler Build-Zähler und die tatsächlich
angewendeten Gradle-Overrides (z. B. `ORG_GRADLE_PROJECT_versionCode`) überein.
CI erhöht den Versionscode nicht automatisch und schreibt keine Versionsdateien zurück.
Bei erneutem Lauf für einen bereits bestehenden Release wird dieser nicht überschrieben;
die neu gebauten Dateien bleiben im Actions-Artefakt verfügbar.

### Full und Modular gemeinsam veröffentlichen

Nach Merge und Geräteprüfung **Build release** manuell auf `main` starten.
`paired_release=true` auswählen und `module_candidate` auf `none` lassen.
Vorher prüfen, dass die benötigten Systembibliotheken für die angebotenen ABIs
über den signierten Modulkanal verfügbar sind.

Der Workflow baut vier `ambient-tv-full-*.apk` und vier
`ambient-tv-modular-*.apk` mit derselben App-ID, Signatur und Version. Er prüft
die gemeinsamen nativen Dateien, lädt `update.json` für Full sowie
`update-modular.json` für Modular hoch und erstellt einen gemeinsamen Entwurf.
Die Moonlight-Quellen gehören bei diesem Lauf ebenfalls zu den Release-Dateien.
Nach erfolgreichem Lauf im Entwurf die APKs, beide Manifeste und die Quellen
prüfen, dann veröffentlichen.

Alternativ startet ein gepushter Tag wie `v1.0.274-beta` den Build. Dabei wird die
Version aus dem Tag und der Code aus der committed `version.properties` verwendet.
Vor dem Taggen den passenden, erhöhten Code committen. Der Entwurf verwendet den
gepushten Tag und enthält Full. Auch hier bestimmt `build.sh` die APK-Dateinamen.

Der vollständige native Build kann lange dauern und viel Speicherplatz benötigen.
Der Workflow hat ein Zeitlimit von sechs Stunden. Ein erfolgreicher lokaler
Workflow-/Skripttest ersetzt keinen erfolgreichen Build auf dem GitHub-Runner.

## Komplettes Release mit einem Befehl (lokal)

```bash
./build.sh full-release --reviewed
```

Baut auf einem sauberen, gepushten `main` (HEAD = `origin/main`) in `dist/full-release`:

1. vier Full- und vier Modular-APKs mit derselben Version und Signatur, geprüft mit
   `verify_paired_apk_release.py`, dazu `update.json`, `update-modular.json` und die
   Moonlight-Quellen;
2. die Engine-Module aus genau diesen Full-APKs. Nur Module, die sich gegenüber dem letzten
   veröffentlichten Stand geändert haben, werden veröffentlicht. SmartTube bleibt gesperrt
   (J2V8-Herkunft); Spotify nur mit `SPOTIFY_NATIVE=1`;
3. alle Sprachpakete, signiert mit dem Release-Schlüssel.

Auf GitHub sieht das Ergebnis genauso aus wie beim Build im Browser (**Build release** +
**System modules** + **Language packs**): App-Release `v<version>` („Ambient TV <version>“,
Latest), **ein** Release mit allen geänderten Engines wie bei den Retro Cores
(`modules-<JJJJMMTT>-<lauf-id>`, „Ambient TV Engines – <datum>“, ein signierter Katalog,
pro Engine ihre Pakete, `<engine>--provenance.json` und `<engine>--corresponding-source.tar.gz`)
und die Sprachpakete `lang-packs-<katalog>` („Language packs – <datum>“). Die Versionsnummer
der Engines ist wie dort die ID eines GitHub-Laufs dieses Commits (Workflow **Release build
ID**); lokale und auf GitHub gebaute Engines zählen also in derselben Reihenfolge.

Danach lädt der Befehl alles als **Entwürfe** hoch und startet den Workflow
**Finalize full release**. Dieser prüft jeden Entwurf, signiert den Engine-Katalog mit
`CORES_SIGNING_KEY` (bleibt ein GitHub-Secret) und veröffentlicht erst dann Module,
Sprachpakete und zuletzt die App. Schlägt ein Teil fehl, bleibt nichts Neues öffentlich.

`--reviewed` bestätigt die Geräteprüfung dieses Stands. Die Version reserviert der lokale
Build-Zähler; `version.properties` und README werden erst nach erfolgreichem Build
aktualisiert.

Netzwerkfehler (Downloads, Maven, GitHub) sind keine Build-Fehler: `git fetch`, die
mpv-Quellarchive (`pin_mpv_deps.sh retain`, sha256-geprüft), Gradle-Abhängigkeiten und jeder
`gh`-Aufruf werden mit wachsender Pause wiederholt. Bricht trotzdem das Hochladen oder
Veröffentlichen ab, setzt

```bash
./build.sh full-release-publish
```

genau dort fort, ohne neu zu bauen: vorhandene Entwürfe werden ergänzt, bereits aus
demselben Commit veröffentlichte Teile übersprungen.

## Sprachpakete

Deutsch und Englisch stecken in der APK, alle anderen Sprachen sind Sprachpakete.
Wird ein App-Release (`v…`) veröffentlicht, baut `.github/workflows/lang-packs.yml`
die Pakete aus den Texten dieses Tags, signiert sie mit denselben
Keystore-Secrets wie die APK und veröffentlicht sie als eigenes Release
`lang-packs-<catalog>` (nicht „latest“). Ein Push baut keine Pakete. Haben
zwei App-Versionen dieselben englischen Texte, ersetzt der Workflow die Dateien
im vorhandenen Release. Nachträglich für ein bereits veröffentlichtes Release:
`./build.sh lang-packs-publish v1.0.123`. Lokal ohne GitHub:
`./build.sh lang-packs` bzw. `lang-packs-push` (siehe `localization/README.md`).

## Modular-APK lokal mit Modulen

`./build.sh modular-local` (bzw. `modular-local arm`) baut ohne GitHub die Full-APKs,
daraus die Modulpakete und die Modular-APKs desselben Stands nach
`dist/modular-local`. Wie bei den GitHub-Releases (ein Release je Modul) liegt jedes
Modul einzeln je ABI als `modules/ambient-tv-modules-<modul>-<abi>-<version>.zip` vor,
mit eigenem Katalog (`modules-local-<modul>-v…`), signiert mit dem APK-Schlüssel; die App akzeptiert nur Pakete mit ihrem eigenen Signaturzertifikat.
`./build.sh modules-push [adb-ip]` kopiert sie nach `/sdcard/Download`; installiert
werden sie unter Einstellungen → Systeme → Systembibliotheken → Aus Datei installieren
(Gerätespeicher, Dateiquelle oder Systemauswahl). Details: `docs/system-modules.md`.

## Release-Historie und Änderungen

Die öffentliche Übersicht unter [Releases](releases.html) zeigt App, Libretro-Cores
(Standard, Optimized, Optimized Cortex-A57), Shader-Pakete und Sprachpakete getrennt an.
Sie liest veröffentlichte Releases direkt aus der GitHub-API, ignoriert Entwürfe
und bietet bei API-Fehlern einen Link zur nativen Release-Seite. App-Releases
zeigen Full- und Modular-Downloads mit dem jeweils passenden Manifest.

Neue Release-Notes werden aus dem letzten veröffentlichten Vorgänger desselben
Kanals erzeugt, dessen Tag ein Vorfahr des tatsächlich gebauten Commits ist.
Core-, Shader- und Sprachpaket-Notizen filtern die Commit-Historie nach relevanten Pfaden.
Ältere Releases behalten ihre Originalnotizen; die Übersicht ergänzt Links zum
vorherigen veröffentlichten Release. Der vollständige GitHub-Vergleich bleibt
verfügbar. Signaturen, Artefakte und Update-Kanäle ändern sich dadurch nicht.
