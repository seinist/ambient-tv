# Plan: „Meine Medien“: eigene Film-, Serien- und Musikbibliothek mit Kodi-Migration

Status: **Plan**, noch nichts umgesetzt. Kodi-Feldnamen und Schema-Details sind gegen
echte Datenbanken (MyVideos119/121/131) zu prüfen, bevor die Abfragen festgeschrieben werden.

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
| Kodi-Weg | **Kodi-Backup mit Datenbank** (Add-on „Backup“, *unkomprimiert*, oder kopierter `userdata/`-Ordner). Die `.db` wird zum Lesen in den Cache kopiert. |
| Nach dem Import | Das Kodi-Backup wird verzichtbar. Kein Verweis darf auf das Backup zeigen. |
| Ohne Kodi | Bibliotheksordner selbst wählen und einscannen. Das ist der Normalfall, der Kodi-Import ist eine Abkürzung darauf. |
| Bilder | **Hybrid**: Poster, Logos und Folgenbilder verkleinert importieren. Fanart und Darsteller nur verlinken (Bild neben dem Video oder Original-URL), optional „Fanart auch speichern“. |
| Scraper | **TMDB** für Filme und Serien (Schlüssel `BuiltInKeys.tmdbApiKey` ist vorhanden). Musik über Audio-Tags, optional MusicBrainz und Cover Art Archive. |
| Nicht erkannt | **Wird in der Bibliothek ausgeblendet** (wie Kodi), bleibt aber gespeichert und hat eine Liste zum Nachbearbeiten. Optional einblendbar. „Wartet“ (noch nicht gescrapt oder offline) wird **nicht** ausgeblendet. |
| Quelle offline | **Es wird nie etwas gelöscht.** Ein Scan überspringt nicht erreichbare Ordner. Einträge bleiben mit Kennzeichen „Quelle offline“ sichtbar. |
| Löschen | Nur über die manuelle **Bereinigung** mit Vorschau, nie automatisch |
| Gesehen nach Bereinigung | **Wird gemerkt** (Standard an): kleiner Eintrag mit externer ID und Gesehen-Status, der beim Wiederhinzufügen greift |
| Bearbeiten | Über die vorhandene Bearbeitungs-Schnittstelle in `MediaRepository`. Änderungen des Nutzers sind gesperrt und überstehen Re-Import und Metadaten-Check. |
| Retro-Spiele aus Kodi | Nur Kodis eingebauter Bereich „Spiele“ (RetroPlayer und `game.libretro.*`), keine Add-ons wie Rom Collection Browser oder Advanced Emulator Launcher. Übernommen werden **Spiele-Quellen, Bilder, Spielspeicher (SRAM) und Savestates** in die **vorhandene Spiele-Bibliothek** von Ambient, nicht in „Meine Medien“. Kodi hat für Spiele keine Metadaten, die holt der vorhandene Spiele-Scraper. |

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
    KodiBackupLocator.kt       userdata/Database/MyVideos*.db finden, auch Datumsordner, ZIP erkennen
    KodiBackupAnalyzer.kt      Version, Views, Mengen, Quellen, MySQL- und ZIP-Erkennung
    KodiPathMapper.kt          Kodi-Pfadwurzeln → FileSource + relativer Pfad, pathsubstitution, stack://
    KodiConfigReader.kt        sources.xml, passwords.xml, advancedsettings.xml
    KodiVideoImporter.kt       MyVideosNNN.db → my_media.db
    KodiMusicImporter.kt       MyMusicNNN.db → my_media.db (Stufe 6)
    KodiTextureResolver.kt     Textures13.db: art.url → Thumbnails/<cachedurl>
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
5. `ExtrasFilter` legt keine Einträge an für:
   - Ordner `Extras/`, `Featurettes/`, `Trailers/`, `Behind The Scenes/`, `Deleted Scenes/`, `Interviews/`, `Shorts/`, `Samples/`
   - Dateinamen mit `-trailer` oder `sample`
   - Videos unter der Mindestdauer, sofern bekannt
6. Mehrteilige Filme (`cd1`/`part1`, Kodis `stack://`) werden als ein Eintrag mit Teilen gespeichert und als Warteschlange abgespielt.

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

### 11.1 Voraussetzungen und Hinweise für den Nutzer

- In Kodi: Add-on **„Backup“** (`script.xbmcbackup`, offizielles Repository) → Ziel USB oder NAS-Ordner → **Komprimierung aus** → sichern. Alternativ `.kodi/userdata` von Hand kopieren.
- Warum nicht direkt aus Kodi auf demselben Gerät: Ab Android 11 dürfen andere Apps `Android/data/org.xbmc.kodi` nicht lesen, auch nicht mit `MANAGE_EXTERNAL_STORAGE` oder über SAF.
- Wird ein Backup kopiert, während Kodi läuft, muss die `-wal`-Datei mit. Der Analyzer warnt, wenn sie fehlt.

### 11.2 Assistent (Einstellungen → Quellen → Meine Medien → „Aus Kodi übernehmen …“)

0. **Infoseite** mit Anleitung und QR-Code
1. **Ordner wählen** (vorhandene oder neue Quelle). `KodiBackupLocator` sucht bis zu drei Ebenen tief nach `userdata/Database/MyVideos*.db`, erkennt Datumsordner des Backup-Add-ons und schlägt das neueste Backup vor. Bei einer ZIP-Datei: Hinweis „unkomprimiert sichern“.
2. **Analyse** (nur lesen):
   - `.db` in den Cache kopieren
   - Tabelle `version` lesen, Views prüfen (`movie_view`, `tvshow_view`, `season_view`, `episode_view`)
   - `sources.xml`, `passwords.xml` und `advancedsettings.xml` lesen (`pathsubstitution`, `<videodatabase>` für MySQL)
   - Zusammenfassung: Kodi-Version, Mengen, Gesehen-Status, Quellen
   - Unterstützt: Kodi 19+ (MyVideos ≥ 119). Bei unbekannter neuerer Version mit Warnung trotzdem versuchen.
3. **Quellen zuordnen** (`KodiPathMapper`), eine Zeile pro Kodi-Pfadwurzel:
   - `smb://host/share/…` → SMB-Quelle mit gleichem Host (Hostname und IP gelten als gleich, wenn beide zur selben Adresse auflösen) und gleicher Freigabe
   - `nfs://host/export/…` → NFS-Quelle
   - `/storage/XXXX-XXXX/…` → SAF-Quelle, deren Tree-URI dieselbe Laufwerks-ID enthält
   - keine passende Quelle → **„Anlegen“**, vorausgefüllt aus `sources.xml`. Zugangsdaten aus `passwords.xml` oder der URL nur **nach ausdrücklicher Rückfrage**, gespeichert im vorhandenen Passwortspeicher.
   - Stichprobe: 5 Dateien pro Wurzel abfragen, Anzeige „5 von 5 gefunden“
   - Quelle gerade offline → trotzdem importieren, Einträge erscheinen als „Quelle offline“
   - `plugin://`, `upnp://`, `rar://`, `zip://`, `multipath://` (sofern nicht auflösbar) → übersprungen und gezählt
4. **Auswahl:** Filme, Serien, Musik, **Spiele** (Abschnitt 11.5), Gesehen-Status und Fortschritt, Sets und Tags, Bilder (Poster, Folgenbilder, Fanart) mit geschätzter Größe. Hat Meine Medien schon Inhalte: **Zusammenführen** (Standard) oder **Ersetzen**. Bibliotheken werden aus `path.strContent` (`movies`, `tvshows`) angelegt, passend zu den Quellen.
5. **Import:**
   - Phase 1 Metadaten: **eine Transaktion**, bei Abbruch keine Änderung. Danach ist die Bibliothek benutzbar.
   - Phase 2 Bilder: im Hintergrunddienst mit Fortschritt, kann nach einer Unterbrechung fortsetzen.
6. **Ergebnis:** Mengen, übersprungene Einträge mit Details, Option „Automatische Aktualisierung einschalten“. Nach Phase 2 der Hinweis „Das Kodi-Backup wird nicht mehr benötigt.“

Den Import kann man **wiederholen**, zum Beispiel mit einem neueren Backup, solange Kodi parallel
läuft. Er führt über `(source_id, path)` und externe IDs zusammen, ohne Duplikate.

### 11.3 Was übernommen wird (Video)

| Kodi | → Meine Medien |
|---|---|
| `movie_view`/`movie`: Titel, Sortiertitel, Originaltitel, Inhalt, Tagline, Premiere/Jahr, Altersfreigabe, Studio, Laufzeit | `movie` |
| `tvshow_view`, `season_view`, `episode_view` | `show`, `season`, `episode` (Staffel, Folge, Ausstrahlung) |
| `files`/`path`: `strPath` + `strFileName`, `dateAdded` | `media_file` über `KodiPathMapper`, `added_at` |
| `uniqueid` | `external_id` |
| `rating` (Standardbewertung), `userrating` | `rating`, `votes`, `user_rating` |
| `files.playCount`, `lastPlayed`, `bookmark` (Fortsetzen) | `play_state` |
| `actor`, `actor_link` (Rolle, Reihenfolge) | `person`, `credit` |
| `genre_link`, `tag_link`, `sets` | `genre`, `tag`, `movie_set` |
| `streamdetails` | `media_file.stream_json` |
| `art` (gewählte Bilder) + `Textures13.db` → `Thumbnails/<cachedurl>` | `ArtworkStore` (importiert) bzw. `remote` |
| Bild-Alternativen in `movie.c08`/`c20`, `tvshow.c06`/`c11` (`<thumb aspect=…>`) | `artwork_choice` |
| `stack://` | ein Eintrag mit mehreren Teilen |

Die Spaltennummern (`cNN`) unterscheiden sich je nach Version. Bevorzugt werden die benannten Spalten der Views gelesen. Die `cNN`-Zuordnung kommt in eine Tabelle pro Schemaversion und wird gegen echte Datenbanken getestet.

### 11.4 Musik (Stufe 6)

`MyMusicNNN.db`: Interpreten, Alben, Titel, Wiedergaben, Bewertungen, Bilder. Die Pfadzuordnung funktioniert wie bei Video.

### 11.5 Retro-Spiele (Kodi RetroPlayer → Spiele-Bibliothek von Ambient)

Ziel ist die vorhandene Spiele-Bibliothek (`games/library/GameLibraryRepository`) mit ihren
Scrapern, Bildern und Spielständen. „Meine Medien“ wird dafür nicht erweitert. Der Kodi-Assistent
übernimmt nur, was Kodi hat, und übergibt es an die vorhandenen Bausteine.

**Was Kodi hat.** Pfade und Formate sind am echten Backup und am Kodi-Quelltext
(`xbmc/cores/RetroPlayer/savestates`) zu prüfen, bevor implementiert wird:

| Kodi | Inhalt | → Ambient |
|---|---|---|
| `sources.xml`, Abschnitt `<games>` | Spiele-Ordner | `GameLibraryRepository.addFolder(source, path, systemId = "auto")` über `KodiPathMapper`. Danach normaler Scan mit Systemerkennung. |
| Bilder neben den ROMs (`<rom>.png/.jpg/.tbn`, `folder.jpg`) und in Kodi gesetzte Bilder (`Textures13.db` → `Thumbnails/`, über den ROM-Pfad) | Cover | als **lokales Cover** in die Spiele-Bilder übernommen (vor Scraper-Bildern). Den Rest ergänzt der Scraper. |
| `userdata/Savestates/*.sav` + `*.jpg` (Kodi 19+) | Savestates: Metadaten (ROM-Pfad, Game-Client-ID wie `game.libretro.snes9x`, Client-Version, Zeitpunkt, Bezeichnung) und libretro-Speicherabbild (`retro_serialize`), voraussichtlich als FlatBuffers | `GameStateStore` als **manuelle Slots** mit Bezeichnung „Kodi: <Label/Datum>“ und Vorschaubild |
| SRAM der Spiele (`.srm` bzw. das Format des Cores), vermutlich unter `userdata/addon_data/game.libretro.<core>/` | Spielspeicher | `GameStorage.sramFile(game)` |
| Metadaten | **gibt es in Kodi nicht** | vorhandener Spiele-Scraper (ScreenScraper, Libretro-Bildpakete) und `gamelist.xml`, falls vorhanden |

**Ablauf im Assistenten**

1. Schritt 3 (Quellen zuordnen) zeigt auch die `<games>`-Quellen.
2. Schritt 4 (Auswahl):
   - [x] Spiele-Ordner in die Spiele-Bibliothek übernehmen
   - [x] Cover übernehmen
   - [x] Spielspeicher übernehmen
   - [x] Savestates übernehmen (mit Hinweis zur Kompatibilität)
3. Der Import legt die Ordner an und startet den **Scan der Spiele-Bibliothek**. Spielspeicher und Savestates lassen sich erst zuordnen, wenn die Spiele im Index stehen.
4. Danach werden Spielspeicher und Savestates zugeordnet:
   - Kodi-ROM-Pfad → `KodiPathMapper` → `(sourceId, path)` → Spiel in der Spiele-Bibliothek → `saveKey`
   - Gibt es keine Zuordnung, wird der Eintrag mit Begründung unter „übersprungen“ aufgeführt.
5. Ergebnis: Ordner, Spiele, Cover, Spielspeicher und Savestates mit Anzahl, Übersprungenes mit Grund.

**Zuordnung der Cores** (`KodiGameClientMap`): `game.libretro.<name>` → Ambient-Core-ID, zum Beispiel
`snes9x`, `mgba`, `fceumm`, `genplus` → `genesis_plus_gx`, `mupen64plus-nx`, `beetle-psx` → `mednafen_psx`.
Eine Tabelle mit Tests. Unbekannte Clients werden übersprungen und gemeldet.

**Spielspeicher (SRAM)**

- Hat Ambient für das Spiel noch keinen Spielspeicher, wird er übernommen.
- Gibt es schon einen, bleibt dieser erhalten, und der Kodi-Stand kommt als Sicherungskopie daneben. Gewählt wird in der Ergebnisliste („Kodi-Stand verwenden“), nie automatisch überschrieben.
- Der Spielspeicher ist zwischen libretro-Versionen desselben Cores in der Regel austauschbar. Bei Core-Wechsel, etwa von `snes9x2010` zu `snes9x`, gibt es nur einen Hinweis.

**Savestates**

- Übernommen werden sie nur, wenn Ambient einen Core mit **derselben libretro-Core-ID** hat. `GameStateEntry.coreId` und `coreStamp` werden aus den Kodi-Metadaten gesetzt, mit einer Markierung „aus Kodi“.
- Weicht die Core-Version ab, wird trotzdem importiert, aber gekennzeichnet („erstellt mit <Version>, Laden kann fehlschlagen“).
- Laden muss sicher scheitern dürfen: Lehnt der Core das Speicherabbild ab (`retro_unserialize` = false), kommt eine Meldung statt eines Absturzes, und das Spiel läuft weiter. Das wird in Tests mit falschen bzw. fremden Abbildern geprüft.
- Das Vorschaubild aus Kodi (`.jpg`) wird zum Vorschaubild des Slots.
- Grenzen wie in `GameStateStore` (Größe der Metadaten und des Abbilds, Slot-Anzahl) gelten auch beim Import.

Wiederholter Import: Spielspeicher und Savestates werden über Inhalt (Hash) erkannt und nicht doppelt angelegt.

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
- **Abnahme:** Backups von Kodi 19, 20 und 21 (USB-Pfade und SMB-Pfade) werden vollständig übernommen, mit Gesehen-Status, Fortsetzen, Postern und Sets. Danach Backup löschen: alle Poster bleiben.

### Stufe 3b: Kodi-Import für Retro-Spiele
- `<games>`-Quellen → Spiele-Bibliothek, Cover, Spielspeicher, Savestates (Abschnitt 11.5)
- `KodiSavestateReader` (Format aus dem Kodi-Quelltext), `KodiGameClientMap`, Zuordnung nach dem Scan der Spiele-Bibliothek
- **Abnahme:** Ein Kodi-Backup mit SNES-, GBA- und Mega-Drive-Spielen ergibt Spiele mit Cover in der Spiele-Bibliothek. Der Spielfortschritt aus Kodi (SRAM) ist beim ersten Start da, und ein Kodi-Savestate lädt beim gleichen Core. Ein inkompatibler Savestate führt zu einer Meldung, nicht zu einem Absturz.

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
- **Kodi-Fixtures:** kleine, anonymisierte `MyVideos119/121/131.db` und `Textures13.db` als Test-Ressourcen, Import-Snapshot-Tests
- **Kodi-Spiele:** echte Kodi-Savestates (`.sav`) und SRAM-Dateien als Fixtures, `KodiGameClientMap`, Zusammenspiel mit vorhandenem SRAM, ungültige oder fremde Abbilder
- **Scanner:** Fake-`FileAccess` mit Szenarien neu, geändert, verschoben, fehlt, leere Freigabe, falscher Stick
- **Gerät:** Philips (armv7, Release) und SHIELD (arm64, Debug): USB-Stick ein/aus, NAS-Ruhezustand, große Bibliothek (> 2000 Filme, > 10.000 Folgen), Speicherverbrauch und Scrollen
- **Bereinigung:** Vorschau stimmt mit dem tatsächlich Gelöschten überein. Offline-Quellen bleiben unangetastet.

## 17. Risiken und offene Punkte

| Risiko | Umgang |
|---|---|
| Kodi-Schemaunterschiede zwischen Versionen | Views bevorzugen, Zuordnungstabelle pro Version, Fixtures pro Version |
| SAF-Listing auf großen USB-Bäumen langsam | Index, inkrementelle Scans, Checkpoints. Änderungsdatum von Ordnern auf SAF ist unzuverlässig, daher nur als Hinweis nutzen. |
| TMDB-Limits und Nutzungsbedingungen | Drosselung, Budget, Hinweis auf TMDB, optional eigener Schlüssel |
| Wenig Speicher auf TVs | Bildgrößen begrenzt, Folgenbilder und Fanart schaltbar, Speicheranzeige |
| Zugangsdaten aus `passwords.xml` | nur nach Rückfrage, nie im Klartext gespeichert, nicht in Logs |
| Fehlerhafte Erkennung bei schlechter Benennung | Liste „Nicht erkannt“, Hinweis zur Benennung, Zuordnung von Hand |
| Kodi-MySQL-Bibliotheken | erkennen und Hinweis zeigen, kein Import |
| Backup-Add-on wechselt das Ordnerformat | Locator sucht allgemein nach `userdata/Database/MyVideos*.db` |
| Format der Kodi-Savestates bzw. Ablageort des SRAM anders als angenommen | vor Stufe 3b am echten Backup und im Kodi-Quelltext prüfen. Der Reader ist versioniert, unbekannte Formate werden übersprungen. |
| Savestate passt nicht zur Core-Version | Kennzeichnung, sicheres Scheitern beim Laden, SRAM als verlässlicher Weg |

Offen:
- Symbol bzw. Logo für „Meine Medien“
- Genaue Trefferschwelle und Grenzwert in `SourcePresence`: mit echten Bibliotheken festlegen
- Ob „Dateien“ für Ordner, die zu einer Bibliothek gehören, einen Sprung „In Meine Medien öffnen“ anbietet
