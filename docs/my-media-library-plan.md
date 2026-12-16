# Plan: „Meine Medien“: eigene Film-, Serien- und Musikbibliothek mit Kodi-Migration

Status: **Plan**, noch nichts umgesetzt. Die Angaben zum Kodi-Import sind am Kodi-Quellcode geprüft.
Belege stehen in [`kodi-import-reference.md`](kodi-import-reference.md). Offene Punkte sind dort und in Abschnitt 17 markiert.

## 1. Ziel

Ambient bekommt eine eigene Medienbibliothek für Filme, Serien und Musik aus den
Dateiquellen, die es schon gibt: USB über SAF, SMB, NFS, WebDAV und SFTP. Sie hat Poster,
Metadaten, Gesehen-Status und Fortsetzen und fühlt sich in der Oberfläche wie Plex oder
Jellyfin an, braucht aber keinen Server.

Eine vorhandene **Kodi-Installation lässt sich einmalig übernehmen**, mit Bibliothek,
Gesehen-Status, Bildern und Quellen. Danach verwaltet Ambient die Bibliothek selbst, mit
eigenem Scanner, TMDB-Scraper, Aktualisierung, Bereinigung und Bearbeitungsmodus. Kodi
wird damit verzichtbar.

Nicht-Ziele (vorerst):

- Live-Zugriff auf eine laufende Kodi-Installation. JSON-RPC ist nur eine optionale spätere Stufe.
- Zurückschreiben in Kodis Datenbank
- Gemeinsame Kodi-MySQL/MariaDB-Bibliotheken: werden erkannt und gemeldet, aber nicht importiert.
- Add-ons, Skins, PVR, `plugin://`- und `upnp://`-Inhalte

## 2. Getroffene Entscheidungen

| Thema | Entscheidung |
|---|---|
| Name | **„Meine Medien“ / „My Media“**. Nicht „Mediathek“ (belegt durch `settings_library_title`), nicht „Sammlung“ (Plex-Collections), nicht „Dateien“ (Datei-Browser). Interner Schlüssel `mymedia`. |
| Platz in den Einstellungen | **Quellen → Meine Medien**, direkt neben „Dateien“ |
| Datenhaltung | **Eigene SQLite-Datenbank** (`my_media.db`). Kodis Datenbank ist nur Importquelle und wird nie live abgefragt. |
| Kodi-Weg | **Kodi-Backup mit Datenbank**: Add-on „Backup“ (Ordner oder ZIP, Aufbau mit `database/`/`config/`/`thumbnails/` und Manifest `xbmcbackup.val`) oder kopierter `.kodi`-/`userdata`-Ordner. Die `.db` wird in den Cache kopiert und nur von dort gelesen. |
| Nach dem Import | Das Kodi-Backup wird verzichtbar. Kein Verweis darf auf das Backup zeigen. |
| Ohne Kodi | Bibliotheksordner selbst wählen und einscannen. Das ist der Normalfall, der Kodi-Import ist eine Abkürzung darauf. |
| Bilder | **Hybrid**: Poster, Logos und Folgenbilder verkleinert importieren. Fanart und Darsteller nur verlinken (Bild neben dem Video oder Original-URL), optional „Fanart auch speichern“. |
| Scraper | **TMDB** für Filme und Serien (Schlüssel `BuiltInKeys.tmdbApiKey` ist vorhanden). Musik über Audio-Tags, optional MusicBrainz und Cover Art Archive. |
| Nicht erkannt | **Wird in der Bibliothek ausgeblendet** (wie Kodi), bleibt aber gespeichert und hat eine Liste zum Nachbearbeiten. Optional einblendbar. „Wartet“ (noch nicht gescrapt oder offline) wird **nicht** ausgeblendet. |
| Quelle offline | **Es wird nie etwas gelöscht.** Ein Scan überspringt nicht erreichbare Ordner. Einträge bleiben mit Kennzeichen „Quelle offline“ sichtbar. |
| Löschen | Nur über die manuelle **Bereinigung** mit Vorschau, nie automatisch |
| Gesehen nach Bereinigung | **Wird gemerkt** (Standard an): kleiner Eintrag mit externer ID und Gesehen-Status, der beim Wiederhinzufügen greift |
| Bearbeiten | Über die vorhandene Bearbeitungs-Schnittstelle in `MediaRepository`. Änderungen des Nutzers sind gesperrt und überstehen Re-Import und Metadaten-Check. |
| Auslieferung | **Fest in der Basis-APK, kein System-Modul**, wie Plex, Jellyfin und Emby (siehe `docs/system-modules.md`). Reines Kotlin, keine neuen Bibliotheken, kein nativer Code. Geschätzt ca. 0,7–1,1 MB DEX (14.000–19.000 Zeilen), unter 1 % der APK. Nach Stufe 1 messen. Wer es nicht nutzt, blendet das System aus. |
| Retro-Spiele aus Kodi | Nur Kodis eingebauter Bereich „Spiele“ (RetroPlayer und `game.libretro.*`). Übernommen werden **Spiele-Quellen, Spielspeicher (SRAM) und Savestates** in die **vorhandene Spiele-Bibliothek**. Metadaten und Cover gibt es für Spiele in Kodi nicht, die holt der vorhandene Spiele-Scraper. |

## 3. Architektur und Anknüpfungspunkte im Code

### 3.1 Wiederverwendung

| Vorhanden | Verwendung |
|---|---|
| `data/files/FileAccess`, `FileStore`, `FileSource` | Zugriff auf alle Quellen, Zugangsdaten, WireGuard, Wake-on-LAN |
| `GameScanFileSession` (`FileAccess.gameScanSession`) | Vorbild bzw. Basis für eine scanfeste Sitzung bei großen NAS-Scans |
| `data/files/MediaFileServer` | Videos und Bilder von der Quelle als lokale URL ausliefern |
| `data/files/SidecarSubtitles` | externe Untertitel neben dem Video |
| `data/files/AudioTags*`, `MusicFolder.cover` | Musik-Metadaten und Cover |
| `connectivity/HostConnectivity`, `data/browse/SourceAvailability` | Erreichbarkeit von Quellen |
| `domain/repository/MediaRepository` | Bereiche, Einträge, Untereinträge, Suche, Fortschritt, **Bearbeitungs-Schnittstelle** (`metadataFields`, `updateMetadataFields`, `artworkChoices`, `setArtwork`, `searchMatches`, `applyMatch`) |
| `data/repository/RoutingMediaRepository` | Weiterleitung anhand des ID-Präfixes |
| `ui/common/SystemIdentity.MediaSystem` | neues System `MY_MEDIA` |
| `games/metadata/*` | **Muster** für Anbieter, Drosselung, Warteschlange, Bild-Download, Verkleinern, Speicherverwaltung und Feldpriorität |
| `games/library/GameLibraryRepository` | **Muster** für SQLite-Index, Scan-Checkpoints, Abbruch und Speicheranzeige (`MediaStorage`) |
| `ui/games/GameLibraryScanService` | Muster für einen Scan-Dienst im Vordergrund (`dataSync`) |
| `data/local/AppStorage.database(...)` | Ort der Datenbank |
| `data/local/SettingsBackupManager` | Bibliotheksdatenbank in die App-Sicherung, ohne Bilder |
| X-System (#875) | Referenz, welche UI-Stellen ein neues System berührt: Sidebar, Startseite, Suche, Einstellungen, Ersteinrichtung, Menüreihenfolge, mobile Navigation |

Gemeinsame Abstraktionen mit dem Spiele-Code werden **nicht** gebaut. Übernommen wird nur das Muster.

### 3.2 Neue Pakete

```
data/mymedia/
  MyMediaDatabase.kt           Schema, Migrationen, DAO-Funktionen
  MyMediaKeys.kt               ID-Präfix "mymedia:" (owns/parse/key)
  MyMediaRepository.kt         MediaRepository-Implementierung
  MyMediaLibraries.kt          Bibliotheksordner (Quelle + Pfad + Typ) verwalten
  MyMediaPlayback.kt           Stream- und Untertitel-URLs über MediaFileServer, Fortschritt
  scan/
    MyMediaScanner.kt          Auflisten, Vergleich mit dem Bestand, Verschieben erkennen, „fehlt“ markieren
    SourcePresence.kt          Prüfung, ob eine Quelle wirklich da ist (Abschnitt 8)
    FileNameParser.kt          Titel/Jahr, SxxEyy, 1x02, Staffelordner, {tmdb-…}/[imdbid-…]
    NfoReader.kt               movie/tvshow/episodedetails per XmlPullParser, mit Größenlimit
    ExtrasFilter.kt            Extras/, Trailers/, -trailer, sample, Mindestlänge
  scrape/
    TmdbClient.kt              search/movie, search/tv, movie/{id}, tv/{id}, tv/{id}/season/{n}, find/{external}
    ScrapeQueue.kt             Hintergrund-Warteschlange, Drosselung, Wiederholversuche mit Wartezeit
    MatchScoring.kt            Trefferquote aus Titelähnlichkeit, Jahr und Typ
    MusicBrainzClient.kt       (Stufe 6, optional)
  artwork/
    ArtworkStore.kt            importierte Bilder (WebP, Kachelgröße), Speicheranzeige, Leeren
    ArtworkResolver.kt         importiert → neben dem Video → Original-URL
  kodi/
    KodiBackupLocator.kt       Add-on-Backup (xbmcbackup.val, Ordner/ZIP) oder Rohkopie erkennen
    KodiProfiles.kt            profiles.xml: Datenbanken und Konfiguration pro Profil
    KodiBackupAnalyzer.kt      Version, Views, Mengen, Quellen, MySQL- und ZIP-Erkennung
    KodiPathMapper.kt          Kodi-Pfadwurzeln → FileSource + relativer Pfad, pathsubstitution, stack://
    KodiConfigReader.kt        sources.xml, passwords.xml, advancedsettings.xml
    KodiVideoImporter.kt       MyVideosNNN.db → my_media.db
    KodiMusicImporter.kt       MyMusicNNN.db → my_media.db (Stufe 6)
    KodiTextureResolver.kt     Textures*.db: art.url → Thumbnails/<cachedurl>, CRC-32/MPEG-2 als Ausweichlösung
    KodiSavestateReader.kt     FlatBuffers-Savestates (SAV_, Schema v1/v3/v6) ohne Codegenerierung
    KodiGameClientMap.kt       game.libretro.<x> → libretro-Core bzw. Core-Gruppe von Ambient
    KodiGameSavesImporter.kt   SRAM (InGameSaves / userdata/games) und Savestates → GameStorage/GameStateStore
  maintenance/
    LibraryUpdater.kt          Auslöser und Ablauf der automatischen Aktualisierung
    MetadataChecker.kt         laufende Serien, fehlende Daten nachladen
    LibraryCleaner.kt          Bereinigung mit Vorschau
ui/mymedia/
  …                            Bereiche, Raster und Detailseiten über die vorhandenen Section- und Detail-Screens
ui/settings/mymedia/
  MyMediaSettingsPage.kt       Seite „Meine Medien“
  KodiImportWizard.kt          Import-Assistent
  UnmatchedListPage.kt         Liste „Nicht erkannt“
  CleanPreviewDialog.kt        Vorschau der Bereinigung
```

### 3.3 IDs und Weiterleitung

- Präfix `mymedia:` für alle Einträge, Bereiche und Untereinträge, zum Beispiel `mymedia:movie:<id>`,
  `mymedia:show:<id>`, `mymedia:season:<id>`, `mymedia:episode:<id>`,
  `mymedia:section:<libraryId>`, `mymedia:album:<id>`, `mymedia:track:<id>`.
- `RoutingMediaRepository.forId` bekommt einen Zweig `MyMediaKeys.owns(id) -> myMedia`.
- **Feste Identität eines Eintrags**: `(sourceId, relativer Pfad)`. Die interne Zeilen-ID ist nur
  technisch. Kodis `idMovie` und `idEpisode` werden **nicht** als Schlüssel verwendet, weil sie
  sich bei einem Neuaufbau ändern.

## 4. Datenmodell (`my_media.db`)

Schemaskizze, die Feldnamen sind vorläufig:

```
library        (id, name, type[movie|show|music], language, prefer_local_meta, created_at)
library_root   (id, library_id, source_id, path, last_scan_at, last_scan_result)

media_file     (id, library_root_id, source_id, path, size, mtime, state[present|missing],
                missing_since, first_seen_at, stream_json, stack_group)
                UNIQUE(source_id, path)

movie          (id, file_id, set_id, title, sort_title, original_title, year, premiered, summary,
                tagline, content_rating, studio, runtime_s, rating, votes, user_rating,
                match_state[matched|pending|uncertain|unmatched|ignored], match_source[kodi|nfo|tmdb|manual|filename],
                added_at, updated_at)
show           (id, library_id, folder_source_id, folder_path, title, sort_title, original_title, year,
                summary, content_rating, studio, status[returning|ended|…], match_state, match_source, …)
season         (id, show_id, number, title, summary)
episode        (id, show_id, season_id, file_id, season_no, episode_no, episode_end, title, summary,
                aired, runtime_s, rating, match_state, …)
artist / album / track                (Stufe 6)

external_id    (owner_type, owner_id, provider[tmdb|imdb|tvdb|musicbrainz], value)
person         (id, name, tmdb_id, image_ref)
credit         (owner_type, owner_id, person_id, role[actor|director|writer], character, sort)
genre / genre_link, tag / tag_link, movie_set (id, title, summary)

artwork        (owner_type, owner_id, kind[poster|backdrop|logo|thumb|banner|clearart],
                ref_type[stored|sidecar|remote], ref, width, height, selected, provider, language)
artwork_choice (owner_type, owner_id, kind, url, provider, language, width, height, rating)
                 – Alternativen aus Kodi (c08/c20/c06/c11) und TMDB-images für den Bearbeitungsmodus

field_lock     (owner_type, owner_id, field, user_value)   – Bearbeitungen des Nutzers haben Vorrang
play_state     (owner_type, owner_id, position_ms, duration_ms, play_count, last_played, completed)
watched_memory (provider, value, play_count, last_played)  – Gesehen-Status nach einer Bereinigung
scan_queue / scrape_queue (owner_type, owner_id, attempts, next_attempt_at, last_error)
import_run     (id, kind[kodi_video|kodi_music|scan], started_at, finished_at, source_fingerprint, summary_json)
search_fts     (FTS4/5 über Titel, Originaltitel, Darsteller)
```

Regeln:

- Angezeigt wird ein Feld so: `field_lock.user_value`, falls vorhanden, sonst der importierte bzw. gescrapte Wert.
- Ein Re-Import oder Scraper-Lauf schreibt nur Felder ohne Sperre.
- `play_state` wird von Imports nur ersetzt, wenn deren `last_played` neuer ist.
- `episode.file_id` ist **nicht eindeutig**, weil mehrere Folgen in einer Datei liegen können. Eine Serie kann mehrere Ordner haben (`show_folder`-Tabelle). Ein Film kann mehrere Versionen und Extras haben (`movie_file` mit Rolle `default|version|extra`).
- Für SQL-Zugriffe gibt es einen `Mutex` bzw. Abfrage-Lock wie in `GameLibraryRepository`. Große Schreibvorgänge laufen in Transaktionen.

## 5. Scanner (Bibliothek ohne Kodi)

### 5.1 Bibliothek anlegen

1. Quelle und Ordner wählen: eine vorhandene `FileSource` oder eine neue anlegen.
2. Typ **Filme**, **Serien** oder **Musik**. Pro Typ eine Bibliothek, mehrere Ordner pro Bibliothek sind möglich.
3. Name, Metadatensprache (Standard: Sprache der App) und „NFO und lokale Bilder bevorzugen“ (Standard: an)
4. Hinweis zur Benennung mit Beispielen nach den Konventionen von Kodi, Plex und Jellyfin
5. Danach startet sofort der erste Scan.

### 5.2 Ablauf eines Scans

1. Prüfen, ob die Quelle wirklich da ist (`SourcePresence`, Abschnitt 8). Ist sie es nicht, wird der Ordner übersprungen und **nichts geändert**.
2. Rekursiv auflisten, mit Checkpoints, abbrechbar, in einem Dienst im Vordergrund.
3. Mit dem Bestand über `(source_id, path)` vergleichen:
   - **neu** → `media_file` und Eintrag mit Titel aus dem Dateinamen, `match_state = pending`
   - **geändert** (Größe oder Änderungsdatum) → Streamdetails neu einlesen, Metadaten unverändert
   - **verschoben oder umbenannt** (gleiche Größe und gleicher Dateiname oder gleiche externe ID aus der NFO, alter Pfad fehlt) → Pfad umhängen, alles andere bleibt
   - **nicht gefunden** → `state = missing`, `missing_since` setzen, **nicht löschen**
   - **wieder da** → `state = present`
4. Erkennen, in dieser Reihenfolge:
   1. Bekannter Ordner: eine neue Folge im Ordner einer bekannten Serie übernimmt Serie und externe ID.
   2. NFO und Bilder neben dem Video, wenn „bevorzugen“ an ist
   3. ID im Datei- oder Ordnernamen (`{tmdb-603}`, `[imdbid-tt0133093]`, `{imdb-…}`)
   4. `FileNameParser`: Titel/Jahr bzw. Serie/Staffel/Folge
   5. Scraper-Warteschlange (Abschnitt 6)
5. `ExtrasFilter` übernimmt Kodis Standardregeln (Regex-Liste in der Referenz, Config §7) und ergänzt sie um Konventionen von Plex und Jellyfin. Keine Einträge entstehen für:
   - Ordner mit dem genauen Namen `extras` oder `bonus disc(s)/content(s)/feature(s)` (Kodi), dazu `Featurettes/`, `Trailers/`, `Behind The Scenes/`, `Deleted Scenes/`, `Interviews/`, `Shorts/`, `Samples/`
   - `sample` **nur mit Trenner auf beiden Seiten** (`[-._ \/]sample[-._ \/]`), sonst würde auch „Sampler“ getroffen. `-trailer` irgendwo im Pfad, nur bei Filmen.
   - `/proof/`, `/subs/`, `@eaDir`, `.DS_Store`, `._*`, `.AppleDouble`
   - Videos unter der Mindestdauer, sofern bekannt
6. Mehrteilige Filme nach Kodis Regeln zum Zusammenfassen: `cd|dvd|part|pt|disc|disk` (master zusätzlich `file`) mit Nummer, oder Buchstaben a–d (Kodi 21) bzw. a–h (master), immer innerhalb eines Ordners. Sie werden als ein Eintrag mit Teilen gespeichert und als Warteschlange abgespielt.
7. Serien und Folgen erkennt der `FileNameParser` mit Kodis Standard-Regexen für Folgen (`tvshowmatching`) und Bereinigung (`cleanstrings`, `cleandatetime`). Die Liste steht in der Referenz.

### 5.3 Musik

- Audio-Tags (`AudioTags`, `AudioTagCache`): Albuminterpret, Album, Titel, Nummer, CD, Jahr
- Cover: Ordner-Cover (`MusicFolder.cover`), eingebettetes Cover, optional Cover Art Archive
- Gruppierung über Albuminterpret und Album. Sampler über „Various Artists“ bzw. `compilation`.

## 6. Scraper

### 6.1 TMDB

- Schlüssel: `BuiltInKeys.tmdbApiKey`. Optional ein eigener Schlüssel in den Einstellungen.
- **Hinweis auf TMDB nach deren Nutzungsbedingungen** in den Einstellungen und auf Detailseiten mit gescrapten Daten
- Endpunkte:
  - `search/movie`, `search/tv` (mit Jahr)
  - `find/{id}?external_source=imdb_id|tvdb_id`
  - `movie/{id}?append_to_response=credits,images,release_dates,external_ids`
  - `tv/{id}?append_to_response=credits,images,content_ratings,external_ids`
  - `tv/{id}/season/{n}`
- Sprache: Sprache der App, Ausweichlösung Englisch. Bei Bildern `include_image_language=<lang>,en,null`.
- Altersfreigabe: aus `release_dates` bzw. `content_ratings` für die Region der App
- Drosselung, Budget und Wiederholung mit Wartezeit nach dem Muster von `GameProviderThrottle` und `GameMetadataProviderBudget`. Fehlerarten wie in `GameMetadataFailure`: Zugangsdaten, Anfragelimit, Netzwerk, ungültige Antwort.

### 6.2 Treffer bewerten

- Trefferquote aus normalisierter Titelähnlichkeit (auch Originaltitel und alternative Titel), Abweichung beim Jahr (±1 erlaubt) und Popularität bei Gleichstand
- Ab der Schwelle (zum Beispiel ≥ 85) wird der Treffer übernommen (`matched`). Darunter `uncertain`, ohne Treffer `unmatched`.
- Eine externe ID (Kodi, NFO, Dateiname) bedeutet direkt `matched`, ohne Suche.

### 6.3 Zustände und Sichtbarkeit

| Zustand | Bedeutung | In Bibliothek, Startseite, Suche |
|---|---|---|
| `matched` | erkannt (TMDB, Kodi, NFO, Musik-Tags) | ja |
| `pending` | noch nicht gescrapt oder TMDB/Internet nicht erreichbar | **ja** (Titel aus dem Dateinamen, Platzhalter) |
| `uncertain` | Treffer unter der Schwelle | nein, nur in der Liste „Nicht erkannt“ |
| `unmatched` | kein Treffer | nein, nur in der Liste „Nicht erkannt“ |
| `ignored` | vom Nutzer aussortiert | nein |

Die Option „Nicht erkannte Inhalte in der Bibliothek anzeigen“ (Standard aus) blendet `uncertain` und `unmatched` mit Dateinamen ein.

### 6.4 Liste „Nicht erkannt“

- Zähler pro Bibliothek in den Einstellungen („3 nicht erkannt“)
- Pro Eintrag: Trefferliste mit Poster, Jahr und Trefferquote, Suche von Hand, „Erneut suchen“, „Ignorieren“
- Eine Zuordnung von Hand setzt `match_source = manual` und wird von späteren Scans nicht neu geprüft.

## 7. Bilder

| Bildart | Standard | Umsetzung |
|---|---|---|
| Poster (Film, Serie, Staffel) | importieren | WebP, etwa 342×513, in `ArtworkStore` |
| Logos (Clearlogo) | importieren | PNG/WebP mit Transparenz, Breite ca. 400 |
| Folgenbilder | importieren (schaltbar) | WebP, ca. 400×225 |
| Fanart/Backdrop | verlinken (optional importieren, ca. 1280 px) | `ref_type = sidecar` oder `remote` |
| Darstellerbilder | verlinken | `remote` |
| Vom Nutzer gewählte Bilder | immer importieren | |

- `ArtworkResolver`-Reihenfolge: importiert → Bild neben dem Video (über `MediaFileServer`) → Original-URL
- **Kein Verweis zeigt auf ein Kodi-Backup.** Thumbnails aus dem Backup werden nur beim Import gelesen und dabei importiert.
- Bilder werden in zwei Phasen geladen: erst die Metadaten, dann die Bilder im Hintergrund. Platzhalter füllen sich nach und nach.
- Die Speicheranzeige unter Einstellungen → Speicher hat einen Schalter zum Leeren. Danach lädt die App die Bilder bei Bedarf oder beim nächsten Check neu.

## 8. Quelle offline: Schutz vor Datenverlust

`SourcePresence` gilt für einen Bibliotheksordner nur, wenn **alle drei** Punkte stimmen:

1. Der Host bzw. das SAF-Laufwerk antwortet (Wake-on-LAN nur bei manuellem Scan, nicht bei automatischen Auslösern).
2. Der Stammordner der Bibliothek lässt sich auflisten.
3. Plausibilität: Der Ordner ist nicht leer, und eine Stichprobe bekannter Dateien ist vorhanden. Fehlen mehr als ein Grenzwert (Vorschlag: 25 %) der bekannten Einträge eines Ordners, wird **nichts** als `missing` markiert. Stattdessen erscheint ein Hinweis, etwa bei leerer Freigabe, geänderten Rechten, anderem Stick mit gleichem Namen oder falsch eingehängtem Laufwerk.

Oberfläche: Einträge nicht erreichbarer Quellen bleiben mit allen Bildern und Metadaten
sichtbar, mit dem Kennzeichen „Quelle offline“. Beim Abspielen gilt das vorhandene
Verhalten (Wake-on-LAN, „Server nicht erreichbar“).

## 9. Aktualisierung und Metadaten-Check

Auslöser, einzeln schaltbar:

| Auslöser | Standard |
|---|---|
| Beim App-Start | an |
| Wenn eine Quelle verbunden bzw. erreichbar wird | an |
| Regelmäßig (6/12/24 h, nicht während der Wiedergabe) | aus |
| Per Knopf „Jetzt aktualisieren“ (alle oder eine Bibliothek) | – |

Metadaten-Check (`MetadataChecker`):

- Laufende Serien (TMDB-Status `Returning Series`/`In Production`) regelmäßig auf neue Folgen und Daten prüfen
- Fehlende Poster oder Inhaltsangaben erneut anfragen, mit wachsender Wartezeit
- „Wartende“ Einträge abarbeiten, sobald das Internet wieder da ist
- **Gesperrte Felder bleiben unangetastet.**

## 10. Bereinigung (nur manuell)

1. Nur Bibliotheksordner, die `SourcePresence` bestehen. Übersprungene werden in der Vorschau genannt.
2. Jede `missing`-Datei wird **noch einmal direkt abgefragt** (`stat`).
3. Vorschau: Mengen pro Typ, frei werdender Bildspeicher, Liste zum Aufklappen, übersprungene Quellen
4. Nach Bestätigung wird vollständig gelöscht:
   - die Einträge
   - leere Staffeln, Serien, Alben und Sets
   - die importierten Bilder
   - Sperren und Bearbeitungen
   - `play_state`
   - verwaiste Personen, Genres und Tags
   - Einträge im Bild-Cache
5. **Gesehen merken** (Standard an): Vor dem Löschen werden externe IDs und Gesehen-Status nach `watched_memory` geschrieben. Wird ein Titel später neu erkannt (gleiche externe ID), übernimmt er den Gesehen-Status.
6. Zum Schluss `VACUUM`.

Es gibt keine automatische Bereinigung.

## 11. Kodi-Import

Geprüft gegen den Kodi-Quellcode (`master` 2e4c1572 sowie die Tags 18.9, 19.5, 20.5, 21.3, 22.0rc2)
und den Code des Backup-Add-ons `script.xbmcbackup` 1.7.3. Belege mit Datei- und Zeilenangaben stehen in
[`kodi-import-reference.md`](kodi-import-reference.md). Das Kodi-Wiki war für die
Recherche nur teilweise erreichbar. Alles hier stammt aus dem Code.

### 11.1 Voraussetzungen und Hinweise für den Nutzer

- **Direkt aus Kodi auf demselben Gerät geht es nicht:** Ab Android 11 darf keine andere App
  `Android/data/org.xbmc.kodi/files/.kodi` lesen, auch nicht mit `MANAGE_EXTERNAL_STORAGE` oder über SAF.
  Ausnahmen, die der Assistent nennt:
  - Kodi wurde mit `xbmc_env.properties` (`xbmc.data=`) in den gemeinsamen Speicher verlegt. Dann ist der Ordner auswählbar. Ob das unter Android TV 11–14 noch funktioniert, ist ungeprüft.
  - Auf der SHIELD ist der Ordner über deren SMB-Freigabe erreichbar (`internal/Android/data/org.xbmc.kodi/files/.kodi`).
- **Empfohlener Weg:** Add-on „Backup“ (`script.xbmcbackup`, offizielles Repository) → Ziel USB oder NAS.
  - Komprimierung ist standardmäßig **aus**. ZIP-Backups werden trotzdem unterstützt (siehe 11.2).
  - In der Standardauswahl („einfach“) sind nur `addons`, `config`, `database`, `playlists` und `thumbnails` enthalten.
  - Für weitere **Profile** muss „Profiles“ an sein, für **Spielspeicher** „Game Saves“.
  - Savestates von Kodi 20/21 (`.kodi/saves/`) und Kodi 22 (`.kodi/userdata/games/`) erfasst das Add-on **nicht**. Dafür ist der erweiterte Modus mit eigenem Ordner nötig, oder man kopiert den ganzen `.kodi`-Ordner.
- **Alternative:** den ganzen `.kodi`-Ordner bzw. `userdata/` von Hand kopieren, am besten während Kodi beendet ist.
- **Laufendes Kodi beim Kopieren:** Kodi nutzt **kein WAL**, sondern das Standard-Rollback-Journal von SQLite. Liegt neben der Datenbank eine `MyVideosNNN.db-journal`, war die Kopie mitten in einem Schreibvorgang.
  - Der Analyzer kopiert sie mit, öffnet die Cache-Kopie zum Schreiben, damit SQLite zurückrollen kann, und führt `PRAGMA integrity_check` aus.
  - Ist die Prüfung nicht in Ordnung, erscheint der Hinweis „Backup bei beendetem Kodi wiederholen“.
- **Gemeinsame MySQL/MariaDB-Bibliothek:** wird nicht unterstützt (siehe 11.2, Schritt 2).

### 11.2 Assistent (Einstellungen → Quellen → Meine Medien → „Aus Kodi übernehmen …“)

0. **Infoseite** mit Anleitung (Add-on-Optionen „Profiles“ und „Game Saves“) und QR-Code.

1. **Ordner oder Datei wählen.** Der `KodiBackupLocator` erkennt drei Formen, Ordnernamen jeweils ohne Rücksicht auf Groß- und Kleinschreibung:

   | Form | Erkennung | Aufbau |
   |---|---|---|
   | **Backup-Add-on, Ordner** | Ordner mit `xbmcbackup.val` | `<Ziel>/<JJJJMMTTHHmm[Suffix]>/` mit `database/`, `config/` (`sources.xml`, `passwords.xml`, `advancedsettings.xml`, `profiles.xml`), `thumbnails/`, `profiles/`, `game_saves/`, `addon_data/`. **Ohne `userdata/`-Ebene.** Das JSON-Manifest `xbmcbackup.val` listet jeden gesicherten Ordner mit seinem Originalpfad (`special://…`) und den Kodi-Build. Im erweiterten Modus ist es die einzige verlässliche Zuordnung. |
   | **Backup-Add-on, ZIP** | `^\d{12}.*\.zip` | DEFLATE/ZIP64, gleicher Aufbau unter `<Stempel>/`. Lesbar mit `java.util.zip`: Die `.db`-Dateien werden in den Cache entpackt, die Thumbnails direkt aus dem Archiv gelesen. |
   | **Rohkopie** | `userdata/Database/` bzw. `.kodi/userdata/…` | Kodi-Originalaufbau |

   Bei mehreren Backups wird das neueste nach dem 12-stelligen Namen vorgeschlagen, wählbar sind alle.

2. **Analyse** (`KodiBackupAnalyzer`, ändert nichts):
   - **`advancedsettings.xml` zuerst:**
     - MySQL ist nur aktiv, wenn `<videodatabase>` bzw. `<musicdatabase>` `type=mysql` **und** Host, Benutzer und Passwort hat. Sonst nutzt Kodi still SQLite.
     - Bei aktivem MySQL ist eine lokale `MyVideos*.db` **veraltet**: Abbruch mit Erklärung. Musik wird getrennt geprüft.
     - Außerdem werden `<pathsubstitution>`, `<imageres>` und `<fanartres>` gelesen, sowie `<videodatabase><name>`, falls der Datenbankname geändert wurde.
   - **Profile:**
     - `profiles.xml` lesen. Gibt es mehrere Profile, wählt der Nutzer eines.
     - Profile mit `hasdatabases=true` haben ihre Datenbanken unter `profiles/<dir>/Database/` (Rohkopie: `userdata/profiles/<dir>/Database/`).
     - Bei `hassources=true` hat das Profil eine eigene `sources.xml`.
     - `passwords.xml` und `advancedsettings.xml` des Profils gelten, falls vorhanden, sonst die des Hauptprofils.
   - **Datenbank wählen:**
     - Kodi behält beim Upgrade die alten Dateien. Genommen wird die `MyVideosNNN.db` mit der höchsten Nummer, geprüft mit `SELECT idVersion FROM version`.
     - Bei den Texturen **`Textures*.db` mit der höchsten Nummer** (13 bis Kodi 21, 14 ab Kodi 22).

   | Kodi | MyVideos | Textures | MyMusic |
   |---|---|---|---|
   | 19 Matrix | 119 | 13 | 82 |
   | 20 Nexus | 121 | 13 | 82 |
   | 21 Omega | 131 | 13 | 83 |
   | 22 Piers (rc2) | 150 | 14 | 84 |
   | master (23-dev) | 158 | 14 | 85 |

   - **Unterstützt** werden MyVideos 119 und neuer. Bei einer unbekannten neueren Version wird es mit Warnung versucht, das kommt bei Nightlies häufig vor.
   - **Spalten nie aus der Versionsnummer ableiten:** Kodi 22 v150 ≠ master v150. Eine aktualisierte Datenbank hat eine andere Spaltenreihenfolge als eine neu angelegte. Der Analyzer liest deshalb die Spalten mit `PRAGMA table_info` und nutzt im Import nur benannte Spalten.
   - **Integritätsprüfung** und Journal-Behandlung wie in 11.1
   - **Zusammenfassung:** Kodi-Version, Profil, Mengen (Filme mit Standardversion, Serien, Folgen, Alben), Gesehen-Status, Quellen, fehlende Teile (zum Beispiel „Thumbnails nicht im Backup“ oder „Savestates nicht enthalten“)

3. **Quellen zuordnen** (`KodiPathMapper`), eine Zeile pro Pfadwurzel aus `sources.xml` bzw. `path`:
   - **Pfadersetzung zuerst** wie in Kodi: Regeln in Reihenfolge, die erste passende gewinnt, Präfixvergleich **mit** Beachtung von Groß- und Kleinschreibung, `special://` in `<from>` auflösen. In der Datenbank stehen die Pfade **vor** der Ersetzung.
   - **URL-Kodierung:**
     - Pfadteile von `smb://`, `nfs://` und lokalen Pfaden **nicht** dekodieren, Kodi speichert sie roh.
     - Dekodiert werden nur Benutzer, Passwort und Domäne, die Mitglieder von `multipath://` und der kodierte Archiv-Host bei `zip://`, `rar://`, `archive://`, `udf://`, `iso9660://` und `bluray://`.
     - `strPath` kann am Ende Optionen nach `|` und eingebettete Zugangsdaten enthalten. Beides wird vor dem Speichern und Loggen entfernt.
   - **`smb://[domain;]user:pass@host/share/…`** → SMB-Quelle mit gleichem Host (Hostname und IP gelten als gleich, wenn beide zur selben Adresse auflösen) und gleicher Freigabe.
   - **`nfs://host/export/…`** → NFS-Quelle per **Präfixvergleich** mit deren Exportpfad. Ein Export kann mehrere Pfadteile umfassen.
   - **`/storage/<fsUuid>/…`** → SAF-Quelle, deren Tree-Root-ID **genau dieser String** ist. Das ist dieselbe vold-`fsUuid`.
     - Die ID wird als Ganzes verglichen. `XXXX-XXXX` gilt nur für FAT/exFAT, NTFS hat 16 Hex-Stellen, ext4 eine UUID.
     - `/storage/emulated/0/…` und `/sdcard/…` → `primary:`.
     - Nach Neuformatieren ändert sich die ID, deshalb ist auch eine Zuordnung von Hand möglich.
   - **`multipath://`** steht nur in `sources.xml`, nie in der Datenbank. Es wird in seine Mitglieder aufgelöst: an `/` trennen und jedes Mitglied dekodieren. Jedes Mitglied wird zu einer eigenen Wurzel.
   - **Keine passende Quelle** → „Anlegen“, vorausgefüllt aus `sources.xml`.
     - Zugangsdaten stehen in `passwords.xml`: `<path><from>protokoll://host-klein/freigabe</from><to>vollständige URL mit [domain;]user:pass@</to></path>`. Das Passwort ist **Klartext, nur URL-kodiert**.
     - Kodi sucht pro Freigabe und fällt auf den ganzen Server zurück (`protokoll://host/`). Bei SFTP gilt es pro Server.
     - Zugangsdaten werden nur **nach ausdrücklicher Rückfrage** übernommen und im Passwortspeicher von Ambient abgelegt.
   - **Stichprobe:** 5 Dateien pro Wurzel abfragen. Ist eine Quelle offline, wird trotzdem importiert, und die Einträge erscheinen als „Quelle offline“.
   - **Nicht unterstützt** und gezählt: `plugin://`, `upnp://`, Videos in Archiven (`rar://`, `zip://`, `archive://`), außerdem zunächst `bluray://`, `udf://` und `iso9660://` (Disc-Inhalte, siehe Risiken).

4. **Auswahl:**
   - Filme, Serien, Musik, Spiele (11.5)
   - Gesehen-Status und Fortschritt, Sets, Tags
   - Bilder mit geschätzter Größe
   - Hat Meine Medien schon Inhalte: **Zusammenführen** (Standard) oder **Ersetzen**.
   - **Bibliotheken anlegen:**
     - Den Inhaltstyp setzt Kodi auf dem eingerichteten Ordner (`path.strContent` = `movies`, `tvshows`, `musicvideos`), und er **gilt nach unten** weiter. Unterordner haben ein leeres `strContent`.
     - `exclude=1` sind ausgeschlossene Teilbäume.
     - `noUpdate=1` heißt „keine automatische Aktualisierung“ und wird als Bibliothekseinstellung übernommen.
     - Bei Serien heißt `useFolderNames=1`: Der Ordner ist *eine* Serie, keine Sammlung von Serien.
     - `musicvideos` wird gezählt und übersprungen, eine eigene Bibliotheksart dafür ist offen.

5. **Import:**
   - Phase 1, Metadaten: eine Transaktion, bei Abbruch keine Änderung.
   - Phase 2, Bilder: im Hintergrund, kann nach einer Unterbrechung fortsetzen.

6. **Ergebnis:**
   - Mengen und Übersprungenes mit Grund
   - Option „Automatische Aktualisierung einschalten“
   - Nach Phase 2 der Hinweis „Das Kodi-Backup wird nicht mehr benötigt.“

Der Import ist **wiederholbar** und führt über `(source_id, path)` und externe IDs zusammen.

### 11.3 Was übernommen wird (Video)

Gelesen werden die **Basistabellen mit expliziten Joins**, nicht die Views. Die Views dienen nur als Vorlage für die Joins. Gründe:
- Die Views liefern die `cNN`-Spalten ohnehin unbenannt.
- `movie_view` liefert ab Kodi 21 eine Zeile pro Version (ab 22 auch pro Extra).
- `episode_view` blendet in 19–21 Folgen mit ungültiger Staffel aus.
- `season_view` lässt Staffeln ohne Folgen und die Zeile „alle Staffeln“ (`season = -1`) weg.
- `tvshow_view.strPath` zeigt nur einen von mehreren Serienordnern.

**Die `cNN`-Zuordnung ist für 119 bis 158 identisch.** Eine einzige Tabelle reicht, dazu wird geprüft, welche benannten Spalten es gibt.

| Kodi | → Meine Medien |
|---|---|
| `movie`: c00 Titel, c01 Inhalt, c02 Kurzinhalt, c03 Tagline, c04 Stimmen (alt), c05 → `rating_id`, c06 Autoren, c08 Poster-Alternativen, c09 → `uniqueid_id`, c10 Sortiertitel, c11 **Laufzeit in Sekunden**, c12 Altersfreigabe, c14 Genres, c15 Regie, c16 Originaltitel, c18 Studio, c19 Trailer, c20 Fanart-Alternativen, c21 Land, `premiered` (**`JJJJ-MM-TT` oder nur `JJJJ`**, daraus das Jahr), `userrating`, `idSet`, ab v131 zusätzlich `originalLanguage`/`tagLine` | `movie` (Details siehe Referenz §2.2) |
| `tvshow`: c00 Titel, c01 Inhalt, c02 Status, c04 → `rating_id`, c05 Erstausstrahlung, c06 Poster-, Banner- und **Staffel**-Alternativen, c08 Genres, c09 Originaltitel, c11 Fanart-Alternativen, c12 → `uniqueid_id`, c13 Altersfreigabe, c14 Studio, c15 Sortiertitel | `show` (Status für den Metadaten-Check) |
| `seasons` (`season`, `name`, `userrating`, ab v131 `plot`). `season = -1` ist die Zeile „alle Staffeln“ und dient nur als Bildquelle. | `season` |
| `episode`: c00 Titel, c01 Inhalt, c03 → `rating_id`, c05 Ausstrahlung, c06 Bild-Alternativen, c09 **Laufzeit in Sekunden**, c12 Staffel, c13 Folge, c15/c16 Sortierung für Specials, c20 → `uniqueid_id`, `idShow`, `idSeason`, `idFile` | `episode`. **Mehrere Folgen können eine Datei teilen.** |
| `tvshowlinkpath` | **mehrere Ordner pro Serie** |
| `files` + `path`: normalerweise `strPath + strFilename`. **Ausnahmen**, bei denen `strFilename` allein der volle Pfad ist: `stack://…`, `plugin://`-Pfade und (≤ v142, also Kodi 19–21) `rar://`/`zip://`. Disc-Rips erscheinen als `VIDEO_TS.IFO`/`index.bdmv` (ab 22 auch `bluray://`). | `media_file`. **Nur Dateien, auf die ein Film, eine Folge oder eine Version verweist**, alle anderen sind nur Wiedergabeverlauf. |
| `stack://<voller Pfad 1> , <voller Pfad 2>` (Trenner `" , "`, Komma im Namen als `,,`) | ein Eintrag mit Teilen. Schlüssel ist der **erste Teil**. Wie sich der Fortsetzungspunkt auf die Teile verteilt, ist zu prüfen. |
| `videoversion` (ab Kodi 21): `itemType` **v131: 0 = Version, 1 = Extra; ab v134: 1 = Version, 2 = Extra**. Extras haben keine eigene Filmzeile. | Standardversion als Film (`isDefaultVersion = 1`), weitere Versionen als zusätzliche `media_file` des Films, Extras als Extras des Films (nicht als Filme) |
| `uniqueid` (mehrere pro Eintrag, Standard über `uniqueid_id`) | `external_id` |
| `rating` (mehrere Quellen, Skala 0–10, Standard über `rating_id`), `userrating` (Ganzzahl 0–10) | `rating`, `votes`, Quelle, `user_rating` |
| `files.playCount` (**NULL = ungesehen**), `lastPlayed`, `dateAdded` (**`JJJJ-MM-TT HH:MM:SS` Ortszeit ohne Zone**, wird mit der Zeitzone des Geräts umgerechnet), `bookmark` mit **`type = 1` = Fortsetzen**, `timeInSeconds`/`totalTimeInSeconds` (Sekunden, double) | `play_state`, `added_at` |
| `actor` + `actor_link` (`role`, `cast_order`), **`director_link`/`writer_link` (ebenfalls in `actor`)**. Die Besetzung hängt an der Serie, bei Folgen stehen die Gaststars. | `person`, `credit` |
| `genre_link`, `tag_link`, **`studio_link`, `country_link`**. Die Textspalten (`c14` usw.) haben einen änderbaren Trenner (Standard `" / "`) und werden nicht genutzt. | `genre`, `tag`, Studio, Land |
| `sets` (`strSet`, `strOverview`; ab 22 `strOriginalSet`, in master `strSortSet`) | `movie_set` |
| `streamdetails` (Codec, Auflösung, Seitenverhältnis, Sprachen, Untertitel; neuere Versionen auch HDR) | `media_file.stream_json` |
| `art` (`media_type` = movie, tvshow, season, episode, set, actor, videoversion; `type` = poster, fanart, thumb, banner, clearlogo, clearart, landscape, discart, keyart …) | `artwork`, siehe Bilder unten |
| Bild-Alternativen: movie c08, tvshow c06, episode c06 = aneinandergereihte `<thumb aspect preview spoof>`-Elemente **ohne Wurzelelement** (oder eine einzelne URL). tvshow c06 enthält auch `type="season" season="N"`. movie c20 und tvshow c11 sind **`<fanart>`-XML**, eventuell mit `url="BASIS"` und relativen `<thumb>`. Darsteller-Alternativen stehen in `actor.art_urls`. | `artwork_choice` (`preview` als Vorschau, Text als volles Bild) |

**Bilder aus dem Kodi-Cache** (`KodiTextureResolver`):
1. Der Schlüssel ist `art.url`. Nur eine `image://`-URL ohne Typ und Optionen wird ausgepackt.
2. Mit diesem Schlüssel `texture.url` in `Textures*.db` suchen. Das liefert `cachedurl` = `<h>/<8 Hex>.jpg|png`, die Datei liegt in `Thumbnails/` (im Backup `thumbnails/`).
3. Gibt es keine Zeile, wird **CRC-32/MPEG-2** (nicht zlib-CRC-32) über den kleingeschriebenen Schlüssel berechnet, als Hex mit dem ersten Zeichen als Unterordner, dann `.jpg` bzw. `.png` probieren.
4. Die Bilder im Cache sind **verkleinert**: höchstens 720 px hoch (`imageres`), 16:9-Bilder höchstens 1080 px (`fanartres`), als JPEG neu kodiert, PNG nur bei Transparenz. Das reicht für die Zielgrößen aus Abschnitt 7.
5. Der Cache kann unvollständig sein, und Kodi 22 räumt ihn auf. Darum gibt es immer die Ausweichlösung über die Original-URL.
6. `image://video@…` und `image://video_<typ>@…` (Standbilder aus dem Video, eingebettete Bilder) gibt es **nur** im Cache.

### 11.4 Musik (Stufe 6)

- `MyMusicNNN.db`: 82 (Kodi 19/20), 83 (21, neu `song.strVideoURL`), 84 (22), 85 (master).
- Pfad eines Titels: `path.strPath + song.strFileName`. Die Pfadzuordnung funktioniert wie bei Video.
- Übernommen werden Interpreten, Alben, Titel, `album_artist`/`song_artist` mit Rollen, Genres, Wiedergaben (`iTimesPlayed`, `lastplayed`), `rating`/`userrating` und MusicBrainz-IDs.
- Bilder (`thumb`, `fanart`, `clearlogo` …) laufen über `art` und den Textur-Cache. Eingebettete Cover haben URLs der Form `image://music@…` und sind nur im Cache vorhanden.
- Der MySQL-Check für `<musicdatabase>` läuft getrennt vom Video-Check.

### 11.5 Retro-Spiele (Kodi RetroPlayer → Spiele-Bibliothek von Ambient)

Ziel ist die vorhandene Spiele-Bibliothek (`games/library/GameLibraryRepository`). **Kodi hat für Spiele
keine Metadaten und keine Cover.** In Kodi lässt sich kein Spiele-Thumbnail setzen, und das Spiele-Fenster
lädt keine lokalen Bilder. Metadaten und Cover kommen daher vom vorhandenen Spiele-Scraper von Ambient.
Bilder neben den ROMs (`<rom>.png/.jpg`, `folder.jpg`) nutzt Ambient als eigene Erkennung, sie stammen nicht aus Kodi.

**Was Kodi hat:**

| Was | Kodi 18–22rc1 | Kodi 22rc2 / master | → Ambient |
|---|---|---|---|
| Spiele-Ordner | `sources.xml` `<games>` | gleich | `GameLibraryRepository.addFolder(source, path, "auto")` über `KodiPathMapper`, danach Scan |
| **Spielspeicher (SRAM)**, von **Kodi selbst** geschrieben, nicht vom Core | `userdata/Savestates/InGameSaves/<ROM-Datei inkl. Endung>.sav` (+ `.rtc` für die Uhr) | `userdata/games/<Name>_<crc32>/savedata.srm` | Rohe Bytes, inhaltlich gleich wie eine RetroArch-`.srm`: **1:1** nach `GameStorage.sramFile(game)` |
| **Savestates** (FlatBuffers, Kennung `SAV_`) | 18/19: **neben dem ROM** `<ROM-Name>.sav` (nur ein Autosave, kein Bild). 20/21/22rc1: **`special://home/saves/<ROM-Datei>/<JJJJMMTT_hhmmss>.sav`** + `.jpg`, **außerhalb von userdata** | `userdata/games/<Datei>_<crc32>/<Zeitstempel>.sav` + `.jpg` | `GameStateStore`-Slots |
| Core-eigene Dateien (Memory Cards, VMU, PSP SAVEDATA) | `userdata/addon_data/game.libretro.<core>/save/` | gleich | pro Core als undurchsichtige Daten, optional (Dateinamen je Core ungeprüft) |
| Standard-Emulator pro Datei bzw. Ordner | – | `Games1.db` `gameclient(path, gameClient)` | hilft bei der Wahl des Cores und bei der Zuordnung |

`<crc32>` in Kodi 22 ist **CRC-32/MPEG-2 über die letzten drei Pfadteile**, geprüft am Unit-Test von Kodi.
Kodi verschiebt alte Spielstände beim Upgrade **nicht**. Ältere Orte können also neben neuen vorkommen.

**Inhalt eines Savestates** (Schema v1 = 18/19, v3 = 20/21, v6 = 22):
- `game_file_name`: **nur der Dateiname**, kein Pfad, keine CRC
- `emulator_addon_id` (`game.libretro.<x>`) und `emulator_version`: das ist die **Version des Add-ons** (zum Beispiel `1.63.0.66`), nicht die Version des libretro-Cores
- `type` (auto/manual), `created` (ISO-8601, Zeitzone möglicherweise doppelt umgerechnet; besser den Dateinamen nutzen), `label`: v1 enthält ein lokalisiertes Datum, ab v3 meist leer
- `memory_data`: **rohe `retro_serialize`-Ausgabe**. Kompression gibt es im Schema, sie wird aber nie genutzt. Dateien mit `memory_data_compression != 0` werden übersprungen.
- ab v3: `video_data` mit Pixelformat und Größe, daraus lässt sich ein Vorschaubild erzeugen, falls die `.jpg` fehlt
- Kodi verlangt, dass die Größe **exakt** `retro_serialize_size` des Cores entspricht.

Gelesen wird mit einem kleinen `KodiSavestateReader` ohne Codegenerierung. Der Aufbau steht in der Referenz §1.5.

**Zuordnung zum Spiel:**
- SRAM über `<ROM-Datei inkl. Endung>`, bei Kodi 22 über Name und CRC der letzten drei Pfadteile, gegen die Spiele im Index von Ambient
- Savestates über `game_file_name`, nach Möglichkeit eingegrenzt durch den Ordner (18/19 liegen neben dem ROM) bzw. die CRC (22)
- Bei mehrdeutigen Dateinamen (gleicher ROM-Name in mehreren Systemen) wird der Eintrag übersprungen und gemeldet, ohne zu raten.

**Zuordnung der Cores** (`KodiGameClientMap`):
- Eine statische Tabelle aus dem `<libretro_core>`-Tag der addon.xml **aller 174 `game.libretro.*`-Add-ons**. Die installierten Add-ons sind nicht in `userdata`.
- Dazu kommen **Gruppen gleichwertiger Cores**, weil Ambient teils andere Varianten mitbringt:
  - `beetle-psx` → `mednafen_psx` ≈ Ambient `mednafen_psx_hw`
  - `mupen64plus-nx` → `mupen64plus_next` ≈ Ambient `mupen64plus_next_gles3`
- Fallen, die die Tabelle abdecken muss:
  - `melonds` ist ≠ `melondsds`.
  - `lrps2` ist der Core `pcsx2`.
  - `mame2003_plus` schreibt sich mit Unterstrich.
  - `reicast` und `flycast` teilen sich eine Bibliothek, ebenso `beetle-wswan` und `beetle-cygne`.
  - `mame2014` liefert die Bibliothek von mame2015.

**Regeln für den Spielspeicher:**
- Hat Ambient für das Spiel noch keinen, wird er übernommen.
- Gibt es schon einen, bleibt dieser. Der Kodi-Stand kommt als Sicherung daneben und ist in der Ergebnisliste wählbar. Nie wird automatisch überschrieben.

**Regeln für Savestates:**
- Import nur, wenn die Core-Gruppe passt.
- `GameStateEntry.coreId` wird aus der Tabelle gesetzt, `coreStamp` mit der Markierung „Kodi <Add-on-Version>“, weil die Version des Cores unbekannt ist.
- Kodi-Autosaves werden als **manuelle** Slots mit der Bezeichnung „Kodi Auto“ übernommen und überschreiben so nie den Autosave von Ambient. Manuelle Savestates werden zu manuellen Slots mit Datum.
- Das Laden muss sicher scheitern dürfen: Lehnt der Core das Abbild ab (Größe stimmt nicht oder `retro_unserialize` = false), kommt eine Meldung statt eines Absturzes.
- Die Grenzen von `GameStateStore` gelten auch beim Import.

**Was in welchem Backup fehlt** (zeigt der Analyzer an):
- Ein Backup im Standardmodus des Add-ons enthält **keine** Spielstände.
- „Game Saves“ erfasst nur `userdata/Savestates/`, also den SRAM bis Kodi 22rc1.
- Savestates von 18/19 liegen in den ROM-Ordnern. Die findet der Scan der Spiele-Bibliothek, wenn sie als `<ROM-Name>.sav` mit Kennung `SAV_` neben dem ROM liegen.
- Savestates von 20/21 brauchen `.kodi/saves/`, die von Kodi 22 `.kodi/userdata/games/`. Beide gehen nur über eine Kopie von `.kodi` oder den erweiterten Modus des Add-ons.

Wiederholter Import: Spielspeicher und Savestates werden über ihren Inhalt (Hash) erkannt und nicht doppelt angelegt.

## 12. Bearbeitungsmodus

Umsetzung der vorhandenen `MediaRepository`-Schnittstelle in `MyMediaRepository`:

- `metadataEditSupport`: lokal immer erlaubt
- `metadataFields` / `updateMetadataFields`: Titel, Sortiertitel, Originaltitel, Jahr, Inhalt. Jede Änderung erzeugt eine Sperre (`field_lock`). Wird die Sperre aufgehoben, gilt wieder der importierte bzw. gescrapte Wert.
- `artworkChoices` / `setArtwork`: Alternativen aus `artwork_choice` (Kodi, TMDB-`images`), Bilder neben dem Video, eigene Datei von einer Quelle. Die Auswahl wird importiert.
- `searchMatches` / `applyMatch`: TMDB-Suche, „Neu zuordnen“ (`match_source = manual`). Danach Metadaten neu laden, wobei Sperren bleiben.
- „Ignorieren“ und „Metadaten aktualisieren“ als zusätzliche Aktionen auf der Detailseite

## 13. Oberfläche

### 13.1 System

- `MediaSystem.MY_MEDIA("mymedia", R.string.my_media_title, …)` mit eigenem Symbol
- Sidebar, Menüreihenfolge, mobile Navigation, Startseite (Reihen „Weiterschauen“, „Zuletzt hinzugefügt“ pro Bibliothek, „Nächste Folge“), Suche (eigene Gruppe), Ersteinrichtung. Die Stellen orientieren sich an #875 (X).
- Bereiche: eine pro Bibliothek, Raster mit Sortierung (Titel, Jahr, hinzugefügt, Bewertung) und Filtern (ungesehen, Genre)
- Detailseite: die vorhandene `DetailScreen` mit Darstellern, Sets, Staffeln und Folgen, Kennzeichen „Quelle offline“

### 13.2 Einstellungen: Quellen → Meine Medien

```
Meine Medien
├─ (leer: große Einstiege „Aus Kodi übernehmen“ · „Ordner hinzufügen“)
├─ Bibliotheken
│   ├─ Filme · NAS / Filme                    842 · 3 nicht erkannt · vor 2 Std.
│   ├─ Serien · USB-Stick / Serien            63 Serien · Quelle offline
│   ├─ Musik · NAS / Musik                    312 Alben
│   └─ + Bibliothek hinzufügen
├─ Aus Kodi übernehmen …
├─ Aktualisierung
│   ├─ Jetzt aktualisieren
│   ├─ Beim Start · Wenn Quelle verbunden wird · Regelmäßig (aus/6/12/24 h)
├─ Metadaten
│   ├─ Automatisch laden · Laufende Serien prüfen · Fehlendes nachladen
│   ├─ Sprache · Anbieter (TMDB; Musik: Tags/MusicBrainz) · eigener TMDB-Schlüssel (optional)
│   └─ Nicht erkannte Inhalte in der Bibliothek anzeigen (aus)
├─ Bilder
│   ├─ Für Offline-Nutzung speichern · Folgenbilder · Fanart
│   └─ Belegt: 184 MB  [Leeren]
└─ Wartung
    ├─ Bibliothek bereinigen …
    ├─ Gesehen-Status nach Bereinigen merken (an)
    └─ Alle Metadaten neu laden …
```

Außerdem:
- Einstellungen → Speicher: Bildspeicher von Meine Medien
- Einstellungen → Sicherung: `my_media.db` mitsichern, ohne Bilder
- Hinweis auf TMDB unter „Metadaten“ und auf der Infoseite
- Alle Texte in `values` und `values-de`, die übrigen Sprachen über die Sprachpakete

## 14. Wiedergabe und Fortschritt

- `MyMediaRepository.getMetadata` baut ein `MediaItem` mit allen Metadaten. Die Stream-URL kommt über `MediaFileServer.register` und `FileAccess.open` wie in `FilesRepository`, externe Untertitel über `SidecarSubtitles`.
- Der Fortschritt kommt in `play_state` (`reportProgress`/`updateProgress`), nicht in die Dateiverlaufsliste von `FileStore`.
- Gilt als gesehen ab 94 % (wie bei Dateien) bzw. beim Abspann laut vorhandener `CreditsPlaybackPolicy`.
- „Nächste Folge“ und „Nächste ungesehene Folge“ aus `episode` und `play_state`
- Mehrteilige Filme werden als Warteschlange der Teile abgespielt, mit Fortschritt über alle Teile.
- Keine Server-Transcodierung: `getAudioCompatibleStreamUrl`/`getVideoCompatibleStreamUrl` wie bei Dateien → `UnsupportedOperationException`.

## 15. Stufen und PRs

Jede Stufe ist ein eigener PR, der für sich lauffähig ist.

### Stufe 1: Kern
- `my_media.db` (Schema v1), `MyMediaKeys`, Routing, `MediaSystem.MY_MEDIA`
- Bibliotheken anlegen und entfernen (Einstellungsseite, Grundgerüst)
- Scanner mit Vergleich, Verschieben erkennen, `missing`, `SourcePresence`, `ExtrasFilter`
- Erkennung über `FileNameParser` und `NfoReader` (inklusive Bilder neben dem Video)
- Repository: Bereiche, Raster, Detailseite, Staffeln und Folgen, Suche (FTS), Wiedergabe, Fortschritt, Startseitenreihen
- **Abnahme:** Ein Ordner mit sauber benannten Filmen und Serien (mit und ohne NFO) erscheint vollständig. Stick abziehen und neu scannen: nichts verschwindet.

### Stufe 2: TMDB und Bilder
- `TmdbClient`, `ScrapeQueue`, `MatchScoring`, Zustände `pending`/`uncertain`/`unmatched`/`ignored`
- `ArtworkStore` und `ArtworkResolver`, Bilder in zwei Phasen, Speicheranzeige
- Liste „Nicht erkannt“ mit Zuordnen, Ignorieren und erneuter Suche
- Hinweis auf TMDB
- **Abnahme:** Ein Ordner ohne NFO wird bis auf die echten Problemfälle automatisch erkannt. Ohne Internet bleibt alles als `pending` sichtbar.

### Stufe 3: Kodi-Import
- `KodiBackupLocator`, `KodiBackupAnalyzer`, `KodiConfigReader`, `KodiPathMapper`, `KodiTextureResolver`, `KodiVideoImporter`
- Assistent mit allen Schritten aus 11.2, Zusammenführen bzw. Ersetzen, wiederholbar
- Außerdem: `xbmcbackup.val`-Manifest, ZIP-Backups, Profile, Prüfung auf MySQL, Journal und Integrität, `videoversion`, `tvshowlinkpath`
- **Abnahme:**
  - Backups von Kodi 19, 20, 21 und 22 werden vollständig übernommen: Add-on-Ordner, Add-on-ZIP und Rohkopie, mit USB-, SMB- und NFS-Pfaden, mit mehreren Profilen.
  - Übernommen werden Gesehen-Status, Fortsetzen, Poster, Sets, Versionen und Extras.
  - Danach Backup löschen: alle Poster bleiben.
  - Eine MySQL-Konfiguration wird erkannt und mit Erklärung abgelehnt.

### Stufe 3b: Kodi-Import für Retro-Spiele
- `<games>`-Quellen → Spiele-Bibliothek, Spielspeicher (SRAM), Savestates (Abschnitt 11.5)
- `KodiSavestateReader`, `KodiGameClientMap` (Tabelle aus allen 174 `game.libretro.*`-Add-ons plus Core-Gruppen), `KodiGameSavesImporter`, Zuordnung nach dem Scan der Spiele-Bibliothek
- **Abnahme:**
  - Ein Kodi-Backup mit SNES-, GBA- und Mega-Drive-Spielen ergibt Spiele in der Spiele-Bibliothek, mit Covern vom Scraper.
  - Der SRAM aus `InGameSaves` (Kodi 21) bzw. `userdata/games` (Kodi 22) ist beim ersten Start da.
  - Ein Kodi-Savestate lädt beim passenden Core.
  - Ein inkompatibler Savestate führt zu einer Meldung, nicht zu einem Absturz.
  - Fehlende Savestate-Ordner werden im Analyzer als „nicht enthalten“ gemeldet.

### Stufe 4: Aktualisierung, Metadaten-Check, Bereinigung
- `LibraryUpdater` (Auslöser), `MetadataChecker`, `LibraryCleaner` mit Vorschau, `watched_memory`
- **Abnahme:** Neue Folge auf dem NAS → erscheint nach dem Auslöser mit Daten. NAS aus → keine Änderung. Bereinigung entfernt nur, was wirklich fehlt, und ein wieder hinzugefügter Film ist als gesehen markiert.

### Stufe 5: Bearbeitungsmodus
- Felder mit Sperren, Bilder wählen, Neu zuordnen, Ignorieren, Metadaten aktualisieren
- **Abnahme:** Bearbeitungen überstehen Re-Scan, Metadaten-Check und erneuten Kodi-Import.

### Stufe 6: Musik
- Musikbibliothek aus Audio-Tags, `KodiMusicImporter`, optional MusicBrainz und Cover Art Archive

### Später, optional
- NFO schreiben (Export für Kodi und Jellyfin)
- fanart.tv (Logos, Clearart)
- JSON-RPC-Abgleich mit einem laufenden Kodi (Gesehen-Status in beide Richtungen)
- Vorschaubilder aus dem Video für nicht erkannte Einträge
- TheTVDB bzw. TMDB-„Episode Groups“ für alternative Folgenreihenfolgen

## 16. Tests

- **Unit:**
  - `FileNameParser` (Release-Namen, Sonderzeichen, Umlaute, Mehrfachfolgen `S01E01E02`, Datumsfolgen)
  - `NfoReader` (gültig, nur URL, kaputt, zu groß)
  - `MatchScoring`
  - `KodiPathMapper` (Host/IP, `pathsubstitution`, `stack://`, SAF-Laufwerks-ID)
  - `SourcePresence`-Grenzwerte
  - Feldpriorität mit Sperren
  - Zusammenführung des Gesehen-Status
- **Kodi-Fixtures:**
  - kleine, anonymisierte `MyVideos119/121/131/150.db` (jeweils neu angelegt **und** aus einer älteren Version aktualisiert) und `Textures13/14.db` als Test-Ressourcen, Import-Snapshot-Tests
  - Backup-Add-on-Ordner und -ZIP mit `xbmcbackup.val`, Rohkopie, mehrere Profile
  - `MyVideos*.db-journal`, eine MySQL-`advancedsettings.xml`
- **Kodi-Pfade:** `stack://` mit `,,`, Optionen nach `|`, eingebettete Zugangsdaten, NFS-Export über mehrere Pfadteile, `fsUuid` von NTFS und ext4, CRC-32/MPEG-2 gegen Kodis Testvektoren
- **Kodi-Spiele:** echte Kodi-Savestates (`.sav`) und SRAM-Dateien als Fixtures, `KodiGameClientMap`, Zusammenspiel mit vorhandenem SRAM, ungültige oder fremde Abbilder
- **Scanner:** Fake-`FileAccess` mit Szenarien neu, geändert, verschoben, fehlt, leere Freigabe, falscher Stick
- **Gerät:** Philips (armv7, Release) und SHIELD (arm64, Debug): USB-Stick ein/aus, NAS-Ruhezustand, große Bibliothek (> 2000 Filme, > 10.000 Folgen), Speicherverbrauch und Scrollen
- **Bereinigung:** Vorschau stimmt mit dem tatsächlich Gelöschten überein. Offline-Quellen bleiben unangetastet.

## 17. Risiken und offene Punkte

| Risiko | Umgang |
|---|---|
| Kodi-Schemaunterschiede zwischen Versionen | `cNN` ist für 119–158 gleich. Spalten werden mit `PRAGMA table_info` erkannt, Basistabellen statt Views gelesen, `videoversion.itemType` je Version unterschieden, Fixtures pro Version (auch aktualisierte Datenbanken) |
| Kodi 22 final weicht vom Stand rc2 ab (Schema 150, `userdata/games`) | vor Stufe 3 bzw. 3b gegen das finale Release prüfen |
| Disc-Rips (`VIDEO_TS`, `index.bdmv`, ISO, `bluray://`) | Speicherform je Version ungeprüft. Zunächst als nicht unterstützt zählen, später nachziehen. |
| Kopie während Kodi schreibt | Journal und `integrity_check` (11.1) |
| SAF-Listing auf großen USB-Bäumen langsam | Index, inkrementelle Scans, Checkpoints. Änderungsdatum von Ordnern auf SAF ist unzuverlässig, daher nur als Hinweis nutzen. |
| TMDB-Limits und Nutzungsbedingungen | Drosselung, Budget, Hinweis auf TMDB, optional eigener Schlüssel |
| Wenig Speicher auf TVs | Bildgrößen begrenzt, Folgenbilder und Fanart schaltbar, Speicheranzeige |
| Zugangsdaten aus `passwords.xml` | nur nach Rückfrage, nie im Klartext gespeichert, nicht in Logs |
| Fehlerhafte Erkennung bei schlechter Benennung | Liste „Nicht erkannt“, Hinweis zur Benennung, Zuordnung von Hand |
| Kodi-MySQL-Bibliotheken | erkennen und Hinweis zeigen, kein Import |
| Backup-Add-on wechselt das Ordnerformat | Manifest `xbmcbackup.val` maßgeblich, Rohkopie als Ausweichlösung |
| Spielstände fehlen im Backup (Standardmodus, `.kodi/saves`, `userdata/games`) | Der Analyzer meldet, was fehlt, und die Anleitung nennt die nötigen Optionen bzw. eine Kopie von `.kodi` |
| Savestate passt nicht zur Core-Variante bzw. -Version (zum Beispiel `mednafen_psx` gegenüber `_hw`) | Gruppen gleichwertiger Cores, Kennzeichnung, sicheres Scheitern beim Laden, SRAM als verlässlicher Weg. Ob die Varianten untereinander kompatibel sind, ist ungeprüft. |

Offen:
- Symbol bzw. Logo für „Meine Medien“
- Genaue Trefferschwelle und Grenzwert in `SourcePresence`: mit echten Bibliotheken festlegen
- Ob „Dateien“ für Ordner, die zu einer Bibliothek gehören, einen Sprung „In Meine Medien öffnen“ anbietet
