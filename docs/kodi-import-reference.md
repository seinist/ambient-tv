# Kodi-Import: geprüfte Referenz (Kodi-Quellcode und Backup-Add-on)

Diese Referenz gehört zu [`my-media-library-plan.md`](my-media-library-plan.md), Abschnitt 11.
Sie wurde am 2026-12-16 erstellt, aus dem Kodi-Quellcode (`xbmc/xbmc` master 2e4c1572 sowie die Tags
18.9, 19.5-Matrix, 20.5-Nexus, 21.3-Omega und 22.0rc2-Piers), den Add-ons `script.xbmcbackup` 1.7.3 und
`game.libretro.*` (kodi-game) sowie dem AOSP-Quellcode. Belege stehen jeweils als `Datei:Zeile` bzw. URL dabei.
Das Kodi-Wiki war für die automatische Recherche größtenteils gesperrt (HTTP 403), deshalb stammt alles aus
dem Code. Was nicht geprüft werden konnte, steht jeweils unter „Not verified“ bzw. „Unverified“.

Die drei Teile sind auf Englisch, so wie sie recherchiert wurden. Die Abschnitte
„Corrections to the plan“ beziehen sich auf den Planstand **vor** dieser Überarbeitung und sind im Plan
bereits eingearbeitet.

- Teil A: Video-, Textur- und Bild-Cache (MyVideos, Textures, Thumbnails)
- Teil B: Konfiguration, Profile, Pfade, Backup-Add-on, Regeln für Dateinamen
- Teil C: Retro-Spiele (RetroPlayer, game.libretro) und Musikdatenbank

---

# Teil A

## Kodi video library (MyVideos / Textures / Thumbnails): verified reference for the Ambient Kodi import

Status: researched 2026-12-16. Sources:

- **master**: local sparse checkout `kodi-src/xbmc` @ `2e4c1572` (2026-12-16). In master the video DB code is split across `xbmc/video/VideoDatabase.cpp`, `VideoDatabaseDDL.cpp` (tables/views), `VideoDatabaseMigration.cpp` (UpdateTables) and `VideoDatabaseColumns.h` (cNN enums).
- **Release tags**, downloaded raw from GitHub into `(Recherche-Arbeitsordner)/kodi-tags/<tag>/`: `19.5-Matrix`, `20.5-Nexus`, `21.3-Omega`, `22.0rc2-Piers` and the `Piers` branch. There is **no final 22.0 tag yet**. 22.0rc2 is the newest v22 tag, and the `Piers` branch is byte-identical to it for the DB files.
- **kodi.wiki**: WebFetch got HTTP 403 for every wiki page. The only wiki facts here come from search-result snippets and are marked as such. Everything else is taken from source code.

Citations use the form `file:line` for master and `<tag>/file:line` for tags.

---

### 1. DB file names, schema versions, detection, min upgrade version

| Kodi | MyVideos schema → file | Textures | Source |
|---|---|---|---|
| 18 Leia | 116 (not verified here; plan excludes it anyway) | 13 | search snippet |
| 19 Matrix (19.5) | **119** → `MyVideos119.db` | **13** → `Textures13.db` | `19.5-Matrix/VideoDatabase.cpp:5818-5820` (`return 119`); `19.5-Matrix/TextureDatabase.h:123` |
| 20 Nexus (20.5) | **121** → `MyVideos121.db` | **13** | `20.5-Nexus/VideoDatabase.cpp:5907-5909`; `20.5-Nexus/TextureDatabase.h:123` |
| 21 Omega (21.3) | **131** → `MyVideos131.db` | **13** | `21.3-Omega/VideoDatabase.cpp:6403-6405`; `21.3-Omega/TextureDatabase.h:123` |
| 22 Piers (rc2 / Piers branch; not final) | **150** → `MyVideos150.db` | **14** → `Textures14.db` | `22.0rc2-Piers/VideoDatabaseMigration.cpp:1505-1507`; `Piers/TextureDatabase.h:133` |
| master (v23 dev) | **158** | **14** | `xbmc/video/VideoDatabaseMigration.cpp:1620-1623`; `xbmc/TextureDatabase.h:134` |

Wiki snippet (kodi.wiki/view/Databases, via search): "v19 – Matrix … MyVideos 119, Textures 13", "v20 – Nexus … MyVideos 121, Textures 13". This matches the code.

**Pre-release numbers exist.** Alpha, beta and RC builds use intermediate numbers: 122–130 (Omega pre-releases) and 132–149 (Piers pre-releases). A forum user reported "MyVideos133" on a Kodi 22 alpha. **The same number can mean different schemas on different branches.** Master's v150 adds `sets.strSortSet`. Kodi 22's v150 instead runs `RepairVideoAssetTypesV150`, so a Kodi 22 `MyVideos150.db` has **no** `strSortSet`. Master's v154 detects this and patches it (`VideoDatabaseMigration.cpp` UpdateTables `iVersion < 154`, around lines 1566-1581, with the comment "Kodi 22 runs the repair below as its v150, so its v150 databases skipped the v150 step above"). → **Never infer the column set from the version number. Use `PRAGMA table_info(<table>)`.**

**File name**:
- `CDatabase::Open` builds `dbName = <BaseName> + std::to_string(GetSchemaVersion())` (`xbmc/dbwrappers/Database.cpp:572-573`), and SQLite adds `.db`.
- The base name is `"MyVideos"` (`VideoDatabase.h:1784`). It can be overridden with `<videodatabase><name>` in advancedsettings.xml (`Database.cpp:605-606` uses `GetBaseDBName()` only if `dbSettings.name` is empty).
- The file lives in `userdata/Database/`. Each Kodi **profile** has its own copy under `userdata/profiles/<profile>/Database/`.

**Old files are left behind.** `CDatabaseManager::UpdateDatabase` searches downward from the current version to `GetMinSchemaVersion()`. It **copies** the newest old DB to the new name, then migrates the copy (`DatabaseManager.cpp` master: lines 143-206 for the copy, 223-285 for the update). So a backup usually contains several `MyVideosNNN.db` files (e.g. 116, 119, 121, 131). → **Pick the highest number, then confirm with the `version` table.**

**Version table**: `CREATE TABLE version (idVersion integer, iCompressCount integer)` (`Database.cpp:858-861`). The version is read with `SELECT idVersion FROM version` (`Database.cpp:714-716`) and updated by `UPDATE version SET idVersion=%i` (`Database.cpp:905`). The wiki snippet for Textures confirms the same two columns.

**Minimum version Kodi can upgrade from**: `GetMinSchemaVersion()` returns **75** in every version checked (`VideoDatabase.h:1781` master; `19.5-Matrix/VideoDatabase.h:1008`; `20.5-Nexus/…h:1131`; `21.3-Omega/…h:1247`; `22.0rc2/…h:1337`). If the version is below that, the log says "Can't update database … it's too old" (`DatabaseManager.cpp:226-228`). If it is newer than expected, Kodi refuses to open it (`:281-285`).

**SQLite journal mode (correction to the plan)**: Kodi does **not** enable WAL. After connecting it runs only `PRAGMA cache_size=4096; PRAGMA synchronous='NORMAL'; PRAGMA count_changes='OFF';` (`xbmc/dbwrappers/sqlitedataset.cpp:419-421`). At creation it adds `PRAGMA page_size`/`default_cache_size` (`Database.cpp:691-694`). No `journal_mode` appears anywhere in the tree. So the default rollback journal is used. A transient `MyVideosNNN.db-journal` (a hot journal) can exist; a `-wal` file never does.

---

### 2. Tables, columns, views

#### 2.1 Base tables (master DDL `xbmc/video/VideoDatabaseDDL.cpp:53-210`; differences noted)

| Table | Columns (master) | Version differences |
|---|---|---|
| `bookmark` | idBookmark int PK, idFile int, timeInSeconds double, totalTimeInSeconds double, thumbNailImage text, player text, playerState text, type int (`DDL:56-59`) | same since 19 |
| `files` | idFile PK, idPath int, strFilename text, playCount int, lastPlayed text, dateAdded text (`DDL:113-115`) | same |
| `path` | idPath PK, strPath, strContent, strScraper, strHash, scanRecursive int, useFolderNames bool, strSettings, noUpdate bool, exclude bool, allAudio bool, dateAdded text, idParentPath int (`DDL:107-110`) | allAudio was added at v119 with `ALTER TABLE` (`Migration` `iVersion<119`). In upgraded DBs the **physical column order differs** from fresh ones, so always select by name. |
| `movie` | idMovie PK, idFile, c00..c23 text, idSet int, userrating int, premiered text, originalLanguage text (`DDL:88-95`) | `originalLanguage` since v139 (Kodi 22). `AUTOINCREMENT` since v151 (master only). |
| `tvshow` | idShow PK, c00..c23 text, userrating int, duration int, originalLanguage text, tagLine text (`DDL:118-124`) | originalLanguage v139, tagLine v140 (Kodi 22+). 19–21 end at `duration`. |
| `episode` | idEpisode PK, idFile, c00..c23 (c12, c13, c17 are `varchar(24)`, the rest text), idShow int, userrating int, idSeason int (`DDL:127-140`) | same since 19 |
| `seasons` | idSeason PK, idShow int, season int, name text, userrating int, plot TEXT (`DDL:176-178`) | `plot` since v138 (Kodi 22). 19–21: no plot (`21.3-Omega/VideoDatabase.cpp:188`). |
| `sets` | idSet PK, strSet, strOverview, strOriginalSet, strSortSet (`DDL:171-173`) | 19–21: only (idSet, strSet, strOverview) (`21.3-Omega/…cpp:185`). strOriginalSet v136 (Kodi 22). strSortSet master v150/v154 only. |
| `art` | art_id PK, media_id int, media_type text, type text, url text (`DDL:181-182`) | same |
| `rating` | rating_id PK, media_id, media_type, rating_type text, rating FLOAT, votes int (`DDL:189-191`) | same |
| `uniqueid` | uniqueid_id PK, media_id, media_type, value text, type text (`DDL:194-195`) | same |
| `actor` | actor_id PK, name TEXT, art_urls TEXT (`DDL:98`) | same |
| `actor_link` | actor_id, media_id, media_type TEXT, role TEXT, cast_order INTEGER (`DDL:99-101`) | same |
| `director_link`, `writer_link` | actor_id, media_id, media_type (`DDL:102-104`). **`actor_id` points to the `actor` table** (people are shared). | same |
| `genre` / `genre_link` | genre_id PK, name / genre_id, media_id, media_type (`DDL:79-80`) | same |
| `country` / `country_link` | likewise (`DDL:83-85`) | same |
| `studio` / `studio_link` | likewise (`DDL:149-151`) | same |
| `tag` / `tag_link` | likewise (`DDL:185-186`) | same |
| `tvshowlinkpath` | idShow, idPath (`DDL:143`) | same |
| `movielinktvshow` | idMovie, IdShow | same |
| `streamdetails` | idFile, iStreamType, strVideoCodec, fVideoAspect, iVideoWidth, iVideoHeight, strAudioCodec, iAudioChannels, strAudioLanguage, strSubtitleLanguage, iVideoDuration, strStereoMode, strVideoLanguage, strHdrType, strHdrDetail, iSource, iVersion, iFlags (`DDL:162-168`) | 19: up to strVideoLanguage. strHdrType v120 (Kodi 20). strHdrDetail v144, iSource/iVersion v148, iFlags v149 (Kodi 22). From v157 (master) language codes are stored as BCP-47 (2-letter where possible). |
| `stacktimes` | idFile, times text | same |
| `settings` | per-file player settings | not needed |
| `videoversiontype` | id PK, name, owner int, itemType int (`DDL:198-200`) | **only Kodi 21+** (v123+) |
| `videoversion` | idFile INTEGER **PK**, idMedia int, media_type TEXT, itemType int, idType int (`DDL:205-207`) | **only Kodi 21+**. Column was named `mediaType` in v123–127 (Omega betas), renamed at v128 (`Migration` `iVersion<128`). |
| `contentgeometry` | idFile PK, aspects, algorithmVersion, fileSize, fileMTime | master only (v155) |

`iStreamType`: 0 = video, 1 = audio, 2 = subtitle (`xbmc/utils/StreamDetails.h:38-42`). `iVideoDuration` is in seconds.

#### 2.2 cNN maps: identical for v119 … v158

I diffed the `VIDEODB_IDS`, `VIDEODB_TV_IDS` and `VIDEODB_EPISODE_IDS` enums and the offset/type arrays for Matrix, Nexus, Omega, Piers and master (`19.5-Matrix/VideoDatabase.h`, `21.3-Omega/VideoDatabase.h`, master `VideoDatabaseColumns.h:146-382`). For movie, tvshow and episode they are **identical**. The only differences are in unrelated enums (season view ids, music video ident id, set ids). `VIDEODB_MAX_COLUMNS = 24` everywhere.

**movie** (`VideoDatabaseColumns.h:146-202`)

| col | meaning | type / format |
|---|---|---|
| c00 | title | string |
| c01 | plot | string |
| c02 | plot outline | string |
| c03 | tagline | string |
| c04 | *unused* (old votes) | – |
| c05 | **rating_id** → `rating.rating_id` (the default rating) | int |
| c06 | writers | string array joined with " / " |
| c07 | *unused* (old year) | – (year now lives in `movie.premiered`) |
| c08 | **thumb URL alternatives** (ScraperUrl XML, see §5) | string |
| c09 | **uniqueid_id** → `uniqueid.uniqueid_id` (the default id) | int |
| c10 | sort title | string |
| c11 | runtime in **seconds** (`m_duration`) | int |
| c12 | MPAA / content rating | string |
| c13 | top250 | int |
| c14 | genres | string array " / " |
| c15 | directors | string array " / " |
| c16 | original title | string |
| c17 | *unused* (old thumb spoof) | – |
| c18 | studios | string array " / " |
| c19 | trailer URL | string |
| c20 | **fanart XML** (`<fanart>…`) | string |
| c21 | countries | string array " / " |
| c22 | base path (movie file path, or the folder when "use folder names"/disc) | string |
| c23 | parent path id → `path.idPath` | int |
| idSet, userrating, premiered, originalLanguage(22+) | named columns | premiered is `'YYYY-MM-DD'` **or `'YYYY'`** when only the year is known (`VideoDatabase.cpp:2994-2997`, read back at `:5968-5972`) |

**tvshow** (`VideoDatabaseColumns.h:249-289`)

| col | meaning |
|---|---|
| c00 | title |
| c01 | plot |
| c02 | status |
| c03 | *unused* (votes) |
| c04 | rating_id |
| c05 | premiered (DATE `YYYY-MM-DD`) |
| c06 | thumb URL alternatives (ScraperUrl XML, includes `type="season"` entries) |
| c07 | *unused* |
| c08 | genres " / " |
| c09 | original title |
| c10 | episode guide (XML/JSON) |
| c11 | fanart XML |
| c12 | uniqueid_id |
| c13 | MPAA |
| c14 | studios " / " |
| c15 | sort title |
| c16 | trailer |
| c17..c23 | unused |
| named columns | userrating, duration, originalLanguage (22+), tagLine (22+) |

No tvshow cNN holds a path. The show folder lives in `tvshowlinkpath` (see §3).

**episode** (`VideoDatabaseColumns.h:316-366`)

| col | meaning |
|---|---|
| c00 | title |
| c01 | plot |
| c02 | *unused* (votes) |
| c03 | rating_id |
| c04 | writers " / " |
| c05 | first aired (DATE) |
| c06 | thumb URL alternatives (ScraperUrl XML) |
| c07 | *unused* |
| c08 | *unused* (old playcount) |
| c09 | runtime **seconds** |
| c10 | directors " / " |
| c11 | production code |
| c12 | **season** (`varchar(24)`, i.e. a string) |
| c13 | **episode** (`varchar(24)`) |
| c14 | original title |
| c15 | special sort season (airsbefore) |
| c16 | special sort episode |
| c17 | bookmark id (DVD multi-episode, `varchar(24)`) |
| c18 | base path |
| c19 | parent path id |
| c20 | uniqueid_id |
| named columns | idShow, userrating, idSeason |

c12 and c13 are text, so cast them before sorting or comparing: `CAST(c12 AS INTEGER)`.

#### 2.3 What actually changes across 119/121/131/150/158

- **Year → premiered**: already done before v119. `movie.premiered` holds `YYYY-MM-DD` or `YYYY`, and c07 is unused in every supported version.
- **Ratings**: in the `rating` table for every supported version (c05/c04/c03 point to the default rating row). The cNN does not hold the value.
- **Video versions/extras (Kodi 21+, v123+)**: `videoversion` and `videoversiontype` tables. **The `itemType` numbering changed.**
  - **v123–v133 (Kodi 21 Omega = 131): `0 = VERSION`, `1 = EXTRA`.** Source: `21.3-Omega/xbmc/video/VideoManagerTypes.h` `enum class VideoAssetType { UNKNOWN=-1, VERSION=0, EXTRA=1 }`.
  - **v134+ (Kodi 22 = 150, master): `1 = VERSION`, `2 = EXTRA`** (0 is reserved for navigation). Source: master `VideoManagerTypes.h:23-32`; migration "renumber itemType … former value 0 for versions becomes 1, former value 1 for extras becomes 2" (`VideoDatabaseMigration.cpp` `iVersion<134`).
  - Built-in type ids: versions 40400..40800 (40400 = default "Standard edition"). Built-in extras types 40500..40699 since v152 (master) (`VideoManagerTypes.h:49-59`).
  - **Every movie has a `videoversion` row for its own `movie.idFile`** (inserted at v123 with `INSERT INTO videoversion SELECT idFile, idMovie, 'movie', <VERSION>, 40400 FROM movie`). Additional versions and extras are extra rows: `idFile` = the other file, `idMedia` = idMovie, `media_type='movie'`. **They have no `movie` row of their own.**
- **`movie_view` row multiplicity**:
  - 19/20 (`19.5-Matrix/VideoDatabase.cpp:515ff`): one row per movie.
  - 21 Omega (`21.3-Omega/VideoDatabase.cpp:557-606`): `LEFT JOIN videoversion vv ON … AND vv.itemType = VERSION`, then **INNER** `JOIN videoversiontype` and `JOIN files ON files.idFile = vv.idFile`. That gives **one row per version**, where strFileName/strPath/playCount/resume belong to *that version's* file. A movie with no videoversion row drops out of the view.
  - Kodi 22 and master (`Piers/VideoDatabaseDDL.cpp:566ff`, master `VideoDatabaseDDL.cpp:600-662`): the itemType filter in the join is gone, so you get **one row per version *and* per extra**.
  - Kodi itself reads a single movie with `WHERE isDefaultVersion = 1` (`VideoDatabase.cpp:2452`; Omega `:2213`). → **For 131+ always add `WHERE isDefaultVersion = 1` when reading `movie_view`**, or read the base tables.
  - Extra view columns in 131+: `hasVideoVersions`, `hasVideoExtras`, `isDefaultVersion`, `videoVersionIdFile`, `videoVersionTypeId`, `videoVersionTypeName`, `videoVersionTypeItemType`. Kodi 22+ also has `strOriginalSet`; master also has `strSetSortTitle`.
- **`episode_view`**:
  - 19/20/21: `JOIN seasons ON seasons.idSeason=episode.idSeason` (`19.5-Matrix/…cpp:379`, `20.5-Nexus/…cpp:383`, `21.3-Omega/…cpp:401`). Episodes with an invalid idSeason are **hidden from the view but still in the table**.
  - v133 deletes them (`Migration` `iVersion<133`), and Kodi 22/master no longer join seasons.
  - Kodi 22+ adds `tvshow.originalLanguage`.
  - Columns in all versions: `episode.*`, strFileName, strPath, playCount, lastPlayed, dateAdded, strTitle (show title), genre, studio, premiered (show), mpaa (show), resumeTimeInSeconds, totalTimeInSeconds, playerState, rating, votes, rating_type, uniqueid_value, uniqueid_type (master `DDL:419-455`).
- **`tvshow_view`**: `tvshow.*`, idParentPath, strPath (= **min(idPath)** of tvshowlinkpath, i.e. a *semi-random* single folder, per the code comment at `DDL:479-484`), dateAdded, lastPlayed, totalCount, watchedcount, totalSeasons, rating, votes, rating_type, uniqueid_value, uniqueid_type. **`inProgressCount` since Omega.** It `INNER JOIN`s `tvshowcounts`, which covers every show.
- **`season_view`**:
  - Columns: idSeason, idShow, season, name, userrating, strPath, showTitle, plot (**show** plot), premiered, genre, studio, mpaa, episodes, playCount (= number of watched episodes), aired (min episode aired). `inProgressCount` since 21. `seasonPlot` since 22.
  - It **INNER JOINs `episode`** (`DDL:549-550`), so **seasons without episodes, including the `season = -1` "all seasons" row, are not in season_view**. Read `seasons` directly if you need season art or names for those.
  - Master builds it directly on `tvshow`; 19–22 build it on `tvshow_view`.

---

### 3. Paths

**Full path**: `CVideoDatabase::ConstructPath` (master `VideoDatabase.cpp:13577-13585`):
```
if IsStack(strFileName) || IsPlugin(strPath): full = strFileName
else: full = URIUtils::AddFileToFolder(strPath, strFileName)
```
In 19–21 (and Kodi 22 rc2's older form), `|| URIUtils::IsInArchive(strFileName)` is also checked (`19.5-Matrix/…cpp:10517-10524`, `21.3-Omega/…cpp:11354-11361`).

**Archives**:
- Up to v142 (Kodi 19–21), files inside archives have the **full `rar://`/`zip://` URL in `strFilename`**, with `strPath` = the archive's parent.
- v143 (Kodi 22) moves them to a `path` row like `zip://<encoded archive>/` plus a plain filename (`Migration` `iVersion<143`).

**Path format**:
- `path.strPath` always **ends with a separator** (`AddPath` → `URIUtils::AddSlashAtEnd`, `VideoDatabase.cpp:663-666`).
- DOS paths use `\`.
- `SplitPath` keeps protocol options on the folder: `strPath += "|" + protocolOptions` (`:13605-13611`). Strip `|…` before mapping.
- strPath can contain **credentials** (`smb://user:pass@host/share/`) when the source was added that way. Strip them before matching and showing.

**stack://**:
- `files.strFilename` = `stack://<full path 1> , <full path 2> , …`. Real commas are escaped as `,,`, and the separator is the 3-char `" , "` (`xbmc/filesystem/StackDirectory.cpp:181-199`, `:226-249`).
- `path` = the parent of the first part (`SplitPath`, `VideoDatabase.cpp:13591-13595`). Each part is a full URL.

**multipath://**:
- Format: `multipath://<URL-encoded path1>/<URL-encoded path2>/` (`MultiPathDirectory.cpp:112-129`, `:163-169`).
- When a content type is set on a multipath source, Kodi stores the scraper **on every member path, not on the multipath** (`SetScraperForPath`, `VideoDatabase.cpp:7366-7378`; the same in 19.5 at `:5146-5150`).
- Files are stored under their real paths. **`multipath://` is not expected in `path`/`files`.** It appears in `sources.xml`, and it should be *expanded* (decode each segment), not skipped.

**TV show folder**: `tvshowlinkpath(idShow, idPath)`. **A show can have several folders** (e.g. split across disks). `tvshow_view.strPath` shows only `min(idPath)`. Episodes reference their own file paths, and c18/c19 hold the episode base path and parent path id. There is no tvshow c16/c17 path (c16 = trailer).

**path flags** (`SetScraperForPath`, `VideoDatabase.cpp:7391-7415`; `GetScraperForPath` `:9955-10080`):
- `strContent`: `movies` | `tvshows` | `musicvideos` | `''`. Defined by the `ContentMapping` table, `xbmc/addons/Scraper.cpp:63-70`. Music content does not occur here.
- `strScraper`: scraper add-on id (e.g. `metadata.themoviedb.org.python`, `metadata.tvshows.themoviedb.org.python`, `metadata.local`).
- `strSettings`: the scraper's settings XML.
- `scanRecursive`, `useFolderNames`.
- `noUpdate`: "exclude from library updates".
- `exclude = 1`: "exclude path from library". Content and scraper are then emptied.

**Inheritance**: content is inherited. If a folder has no content row, Kodi walks **up the parent chain until the first path row with content** (`:10017-10063`). That row decides.

**Finding source roots**:
- Rows with `strContent <> ''` (and `exclude = 0`) are the folders where the user set content, normally the source roots.
- Sub-folders created by the scanner have empty strContent and point up through `idParentPath`. `idParentPath` is NULL when the parent folder is not in the DB (`AddPath`, `:668-683`).
- For TV, `useFolderNames=1` on a row means "a single show in this folder"; otherwise the row is the root of a TV-show collection (`:10068-10080`).
- Rows with `exclude=1` mark subtrees to skip.
- Matching against `sources.xml` `<video><source><path>` is still useful for names. Content can also be set on sub-folders that are not sources.

**Rows that are not library items**: the `path`/`files` tables also contain files that were only *played* (history, playcount/resume) and never scanned. The code comment at `VideoDatabase.cpp:11544` says "A file outside the library only holds history". Only files referenced by `movie.idFile`, `episode.idFile` or `videoversion.idFile` are library items.

**Disc structures**:
- 19–21: `…/VIDEO_TS/VIDEO_TS.IFO` or `…/BDMV/index.bdmv` as the file.
- Kodi 22+/master also uses `bluray://` playlist rows (comment at `VideoDatabase.cpp:13620-13625`, `:1208-1216`).
- Map these to the disc folder or the ISO.

---

### 4. Watched, resume, dates

**`files.playCount`**: **NULL means unwatched.** Kodi writes NULL, not 0 (`AddOrUpdateFile` `VideoDatabase.cpp:836-838`; `SetPlayCount` `:7807-7820`, which does `playCount=NULL,lastPlayed=NULL` or `playCount=NULL,lastPlayed='…'` when count=0). Values above 0 are watch counts.

**Date formats**:
- `files.lastPlayed`, `files.dateAdded` and `path.dateAdded` use `CDateTime::GetAsDBDateTime()`: `YYYY-MM-DD HH:MM:SS`, **local time, no zone** (`XBDateTime.cpp:914-921` master).
- Dates (premiered/aired) use `GetAsDBDate()`: `YYYY-MM-DD`.
- `dateAdded` comes from the file's mtime by default: advancedsettings `<videolibrary><dateadded>`, default `1` = "prefer mtime over ctime and current time" (`AdvancedSettings.cpp:489`, `:1018`).

**`bookmark.type`**: `STANDARD = 0` (user bookmarks), **`RESUME = 1`**, `EPISODE = 2` (DVD multi-episode) (`xbmc/video/Bookmark.h:21-25`). All views join `bookmark.type=1` (`DDL:449`, `474`, `554`, `593`, `659`).
- `timeInSeconds` (double) = resume position.
- `totalTimeInSeconds` (double) = duration.
- `playerState` = player XML.

**Show and season counts** (`tvshowcounts` view, `DDL:459-476`):
- `totalCount = NULLIF(COUNT(episode.c12),0)`
- `watchedcount = COUNT(files.playCount)`, i.e. episodes with non-NULL playCount
- `totalSeasons = COUNT(DISTINCT c12)`
- `lastPlayed`/`dateAdded` = MAX over the episode files
- `inProgressCount = COUNT(bookmark.type=1)` (21+)

A show is watched when `watchedcount = totalCount`. Seasons use the same logic in `season_view` (`playCount` = number of watched episodes).

**Multi-episode files**: several `episode` rows can share **one `idFile`** (S01E01E02). Play count and resume are per file, so the episodes share them.

**Movies with versions (21+)**: play state is per file. The movie's state is the state of `movie.idFile` (the default version).

---

### 5. Artwork

**`art` table**:

| media_type | media_id points to |
|---|---|
| `movie` | idMovie |
| `tvshow` | idShow |
| `season` | idSeason |
| `episode` | idEpisode |
| `set` | idSet |
| `musicvideo` | idMVideo |
| `actor` | actor_id; directors and writers also use `actor`, and the delete trigger covers `('actor','artist','writer','director')` |
| `videoversion` (21+) | **idFile** |

Media type names come from `xbmc/media/MediaType.cpp:42-53`. Triggers are in `DDL:326-410`. Actor thumbs are written as `SetArtForItem(idActor, "actor", "thumb", thumb)` (`VideoDatabase.cpp:1949-1950`).

**`type`** is a free string, often filtered by the user's art whitelist.
- Common values: `poster`, `fanart`, `thumb`, `banner`, `clearlogo`, `clearart`, `landscape`, `discart`, `keyart`, `characterart`, plus numbered extras such as `fanart1`.
- Episodes normally have only `thumb`. Actors have `thumb`.
- The wiki Artwork page was not reachable (403), so the list of types is **not verified against the wiki**. The code treats `type` as opaque.

**Seasons**: `seasons.season = -1` is the "All seasons" pseudo-season. Kodi always creates it (`AddSeason(idTvShow, -1)`, `VideoDatabase.cpp:3617`) and it only carries art. Season `0` = specials. Export names them `season-all`, `season-specials`, `seasonNN` (`:12941-12945`).

**`art.url` values**:
- A local or remote path: `smb://…/poster.jpg`, `nfs://…`, `/storage/…`, `C:\…`.
- An http(s) scraper URL, e.g. `https://image.tmdb.org/t/p/original/xyz.jpg`.
- **Generated or embedded images**: `image://video@<URL-encoded media path>/`, a frame grab (`19.5-Matrix VideoThumbLoader.cpp:677-685`; master `VideoThumbLoader.cpp:846`), or `image://video_<arttype>@<encoded path>/`, art embedded in an MKV/MP4 (`VideoInfoScannerArt.cpp:391`, `VideoThumbLoader.cpp:518`, `:781`). These have **no original file**. Only the cached thumbnail exists, or the video would have to be decoded.
- A thumbnail-folder path, or a non-full path. `IsCachedImage` treats these as "already cached" (`TextureCache.cpp:90-104`).

### Scraped alternatives

**Thumbs (movie c08, tvshow c06, episode c06; musicvideo c01)**:
- Content = `CScraperUrl::m_data`: **sibling `<thumb>` elements concatenated without a root element**. `ParseFromData` iterates `NextSiblingElement` from the document root (`xbmc/utils/ScraperUrl.cpp:123-148`).
- If the text is not XML at all, it is a single plain URL (`:134-138`).
- Element as written by Kodi (`ScraperUrl.cpp:219-235`): `<thumb spoof="REFERER" aspect="poster|landscape|banner|clearlogo|clearart|discart|keyart|…" preview="PREVIEW_URL">FULL_URL</thumb>`.
- Season entries add `type="season" season="N"` (`:229-233`, parsed `:165-174`).
- Older or NFO-sourced data may add `cache=""` and other attributes. When `spoof` is set, Kodi fetches with `|Referer=<encoded>` (`:257-263`).
- → Wrap the text in a dummy root (e.g. `<r>…</r>`) before XML parsing.

**Fanart (movie c20, tvshow c11)**:
- Kodi writes `<fanart><thumb colors="" preview="PREVIEW_URL">FULL_URL</thumb>…</fanart>` (`Fanart.cpp` Pack; identical in 19.5 at lines 27-42).
- **NFO-imported fanart is stored verbatim** (`VideoInfoTag.cpp:1752-1766`). That form is `<fanart url="BASE"><thumb preview="REL">REL</thumb></fanart>`, where full = `BASE`+`REL`. The unpack code handles the `url` attribute (master `Fanart.cpp:72-100`).
- Several `<fanart>` roots may be concatenated (the "prioritise" path prepends one).

Not verified: whether current python scrapers also put fanart into c08 as `<thumb aspect="fanart">`. The C++ treats c08 and c20 separately. → Accept both.

**Actors**: `actor.art_urls` holds the actor's ScraperUrl `m_data`, the same `<thumb …>URL</thumb>` concatenation (`AddActor` stores `thumbUrl.GetData()`, `VideoDatabase.cpp:1912-1950`; `AddCast` `:2151-2163`). The chosen image is in `art` (`media_type='actor'`, `type='thumb'`).

**Cast links**:
- `actor_link`: `role` = character, `cast_order` = order. If none is given, Kodi uses max+1 (`:2157-2163`).
- `media_type` values: `movie`, `tvshow`, `episode`, `musicvideo`. TV show cast is linked to the show; episodes carry guest cast.

---

### 6. Textures DB and Thumbnails

**File**: `Textures13.db` (Kodi 19/20/21), `Textures14.db` (Kodi 22, master). See the table in §1.

**Tables** (master `TextureDatabase.cpp:112-120`):
- `texture(id PK, url, cachedurl, imagehash, lasthashcheck, lastlibrarycheck)`. `lastlibrarycheck` is new in v14 (`:188-191`).
- `sizes(idtexture, size, width, height, usecount, lastusetime)`
- `path(id, url, type, texture)`
- Index on `texture(url)`. Trigger deletes `sizes` rows when a texture is deleted.

**Lookup**: `SELECT id, cachedurl, … FROM texture JOIN sizes ON (texture.id=sizes.idtexture AND sizes.size=1) WHERE url='%s'` (`TextureDatabase.cpp:212`). This is an exact, case-sensitive match on the **cache key**.

**Cache key from `art.url`**:
- master: `IMAGE_FILES::ToCacheKey` (`xbmc/imagefiles/ImageFileURL.cpp:88-93`, `102-105`). If the URL is `image://` with **no special type, no options and no `flipped`**, the key is the decoded inner path (`CURL(url).GetHostName()`). Otherwise it is the full `image://…` string. Plain URLs are their own key.
- 19–21: `CTextureUtils::UnwrapImageURL`, with the same rule (`19.5-Matrix/TextureDatabase.cpp:133-142`; used in `TextureCache.cpp:79`, `21.3-Omega/TextureCache.cpp:81`).
- Consequences: normal art (`smb://…/poster.jpg`, `https://image.tmdb.org/…`) → `texture.url` is identical to `art.url`. `image://video@…/` → `texture.url` is the full `image://` string.

**`cachedurl`** = `"<h>/<crc8>.<ext>"`:
- `GetCacheFile`: `crc = Crc32::ComputeFromLowerCase(key)`, `hex = format("{:08x}")`, `hash = hex[0] + "/" + hex` (`TextureCache.cpp:342-348`; 19.5 `:263-268`).
- The extension comes from `TextureCacheJob`: `.png` if the decoded image has alpha, else `.jpg` (`TextureCacheJob.cpp:131-134`; same in 19.5/21.3).
- The CRC is **not zlib CRC-32**. It is **CRC-32/MPEG-2**: polynomial 0x04C11DB7 MSB-first, init 0xFFFFFFFF, **no reflection and no final XOR** (`xbmc/utils/Crc32.cpp:13-15`, `Reset`, `Compute`; `Crc32.h:23-25` returns `m_crc` raw).
- The input is the key **lower-cased** with `StringUtils::ToLower`, then hashed as UTF-8 bytes.

**File location**: `GetCachedPath(file)` = `<profile Thumbnails folder>/<cachedurl>` (`TextureCache.cpp:350-354`), i.e. `userdata/Thumbnails/<h>/<crc>.jpg|png`, or `userdata/profiles/<p>/Thumbnails/…`.

**Recommended algorithm**:
1. Compute the key from art.url with the rule above.
2. `SELECT cachedurl FROM texture WHERE url = key`.
3. If no row is found, compute the CRC and try both `.jpg` and `.png`.
4. Check the file exists.
5. If it is missing, fall back to the original URL. `image://video@` has no fallback.

The cache is **not guaranteed complete**:
- Images are cached in the background during scan or on first display (`VideoInfoScannerArt.cpp:66-88`, `:240`; `VideoThumbLoader.cpp:493`).
- Kodi 22 adds an automatic image cache cleaner based on `lastlibrarycheck` (`xbmc/imagefiles/ImageCacheCleaner.cpp`, not present in 20.5/21.3).

**Resizing**: yes, cached images are downscaled.
- Defaults: `imageres = 720`, `fanartres = 1080` (`AdvancedSettings.cpp:453-454` master; 19.5 `:258-259`; `<imageres>`/`<fanartres>` read at `:1289-1290`).
- `CPicture::CacheTexture`: max height = imageres, but 16:9 images (±1%) use fanartres. Max width = height × 16/9. Images are only shrunk, never enlarged (`19.5-Matrix pictures/Picture.cpp:206-244`; master decodes at most `max(imageres,fanartres)` × 16/9, `TextureCacheJob.cpp:122-129`).
- Result: a poster is at most ~480×720, fanart at most 1920×1080, a clearlogo (no aspect match) at most 1280×720.
- Cached JPEGs are re-encoded. Transparency survives only in `.png` files.

---

### 7. Other things that break a naive import

1. **Multi-value strings**:
   - c06, c14, c15, c18, c21 (movie), c08 and c14 (tvshow), c04 and c10 (episode) are joined with **`<videolibrary><itemseparator>`, default `" / "`** (`AdvancedSettings.cpp:478`, `:1015`).
   - The separator is user-configurable, and titles can contain " / ".
   - → Prefer the link tables (`genre_link`, `studio_link`, `country_link`, `director_link`, `writer_link`). Use the cNN strings only as a fallback, with the separator read from the backup's advancedsettings.xml.
2. **Column order differs** between fresh and upgraded DBs, because `ALTER TABLE ADD` appends. Never use `SELECT *` positionally. Use explicit names and check them with `PRAGMA table_info`.
3. **Default rating and unique id**: `rating` and `uniqueid` can hold several rows per item. The default is the one referenced by c05/c09 (movie), c04/c12 (tvshow), c03/c20 (episode).
   - `uniqueid.type`: free string, e.g. `imdb`, `tmdb`, `tvdb`, depending on the scraper or NFO.
   - `rating.rating_type`: free string, e.g. `themoviedb`, `imdb`. **Not verified** which strings each scraper uses.
4. **Versions and extras (21+)**: see §2.3. Extras (trailers, featurettes) are files in `videoversion` with itemType EXTRA, **not movies**. The itemType values differ between 131 (0/1) and 134+ (1/2). An extra's `files` row can look like an orphan file if `videoversion` is ignored.
5. **Seasons**: there is a `-1` row (art only), and seasons without episodes are absent from `season_view`. A **TV show can have no episodes**: `totalCount` is NULL (NULLIF). Multiple folders per show come through `tvshowlinkpath`.
6. **Missing or deleted files**: there is **no "missing" flag**. Entries stay until the user runs "Clean library". Every file must be checked against the mapped source.
7. **Paths**: credentials can appear inside `strPath`, plus the `|options` suffix. Also expect `plugin://` (add-on items, where `ConstructPath` uses the filename as-is), `.strm` files (the real URL is in the file), `upnp://`, `dav(s)://`, `ftp://`, `pvr://recordings/…` (PVR recordings in the video DB; fixed encoding at v135), `bluray://`/`udf://` (22+), and `special://` URLs in art.
   - `videodb://` is a virtual navigation URL. It was **not found stored in these tables** (not exhaustively verified).
8. **Profiles**: each profile has its own `Database/` and possibly its own `Thumbnails/`, under `userdata/profiles/<name>/`.
9. **MySQL/MariaDB**: if advancedsettings has `<videodatabase><type>mysql</type>`, the library lives on the server (DB name `<name><version>`, default `MyVideos<ver>`). Any local `MyVideos*.db` is stale or absent. Textures/Thumbnails stay local to each device.
10. **episode_view in 19–21** hides episodes whose idSeason is invalid. Reading the base table would surface them.
11. **Text encoding and case**: actor names are unique case-insensitively (`COLLATE NOCASE`, `:1926`). The texture lookup is case-sensitive, while the CRC is case-insensitive.
12. **Premiered**: `YYYY` vs `YYYY-MM-DD` (see §2.2). MPAA strings depend on scraper settings (e.g. `Rated PG-13`, `de:12`, `FSK 12`).

---

### 8. Kodi's built-in export (brief)

From `CVideoDatabase::ExportToXML` (master `VideoDatabase.cpp:12293ff`; 21.3 `:10530ff`; 19.5 `:9752`).

**Single file**:
- Writes `<chosen folder>/kodi_videodb_<YYYY-MM-DD>/videodb.xml` with subfolders `actors/`, `movies/`, `moviesets/`, `musicvideos/`, `tvshows/` (`:12321-12341`).
- In single-file mode Kodi **forces** `images = true` and `actorThumbs = true`, and sets `overwrite = false` (`:12328-12332`; the same in 21.3 `:10562-10566` and 19.5 `:9752-9754`).
- The XML also contains a `<paths>` section with the scraper settings (`:13089-13097`).

**Separate files**:
- Writes `.nfo` files next to the media (`movie.nfo`/`<file>.nfo`, `tvshow.nfo`, `set.nfo`, episode nfos).
- Optionally writes artwork (`<name>-poster.jpg` etc.) and `.actors/` thumbs, and can overwrite existing files.
- Only on writable sources (`CUtil::SupportsWriteFileOperations`).

**Content of NFO/XML items**: `<playcount>`, `<lastplayed>`, `<resume>` (position/total), `<dateadded>`, `<fileinfo>`/streamdetails, uniqueids, ratings and art (`VideoInfoTag.cpp:280-281`, `349`, `421`, `435`). So watched and resume state are exported.

Not verified (wiki 403): the wiki's exact wording on export option names in the GUI.

---

### Corrections to the plan (sections 4, 7, 11.1–11.3)

1. **§11.1 "-wal-Datei muss mit"**: **wrong.** Kodi never enables WAL (`sqlitedataset.cpp:419-421`; no `journal_mode` in the tree). The relevant companion file is **`MyVideosNNN.db-journal`** (hot rollback journal), present only when copied mid-transaction.
   - Analyzer: if a `-journal` file exists, copy it together with the `.db` into the cache and open the *copy* read-write, so SQLite can roll back. Otherwise warn that the backup may be inconsistent.
   - Opening a DB that has a hot journal read-only fails with `SQLITE_READONLY_ROLLBACK`. This is SQLite behaviour, not Kodi code.
2. **§11.1 Backup add-on, "Komprimierung aus"**: not verifiable from Kodi sources. script.xbmcbackup is a third-party add-on. **Not verified.**
3. **§11.2.1 Locator `userdata/Database/MyVideos*.db`**:
   - Also search `userdata/profiles/*/Database/`.
   - Expect **several** `MyVideosNNN.db` files, because Kodi copies on upgrade and keeps the old ones. Choose the highest NNN and verify `SELECT idVersion FROM version`.
   - The base name may be changed with `<videodatabase><name>`.
   - Thumbnails can also be per profile.
4. **§11.2.2 Version support / mapping**: correct mapping:

   | Schema | Kodi |
   |---|---|
   | 119 | 19 |
   | 121 | 20 |
   | 131 | 21 |
   | 150 | 22 (only RC so far) |
   | 158 | master / 23-dev |

   - Intermediate numbers are pre-release builds.
   - "MyVideos ≥ 119" is fine as a floor (Kodi itself can upgrade from ≥ 75).
   - Columns must be detected with `PRAGMA table_info`, not from the number, because Kodi 22's v150 ≠ master's v150.
5. **§11.2.2 "Views prüfen" / §11.3 "Bevorzugt werden die benannten Spalten der Views gelesen"**:
   - The views expose `movie.*`, `tvshow.*` and `episode.*`, so the cNN columns are still named cNN. Only the joined fields (path, playcount, resume, default rating/uniqueid, set name) get names.
   - **For schema ≥ 131, `movie_view` returns one row per version (21) or per version + extra (22+). Filter `isDefaultVersion = 1`.**
   - In 19–21, `episode_view` hides episodes with a bad idSeason.
   - `season_view` omits seasons without episodes and the `-1` row.
   - Recommendation: read the base tables with explicit joins, using the view SQL in §2.3 as the template.
6. **§11.3 "Die Spaltennummern (cNN) unterscheiden sich je nach Version"**: **wrong for 119–158.** The movie, tvshow and episode cNN maps are identical in 19, 20, 21, 22 and master (diffed).
   - What varies: added named columns (`originalLanguage`, `tagLine`, `seasons.plot`, `sets.strOriginalSet`/`strSortSet`, streamdetails HDR/iSource/iFlags), the `videoversion` tables (21+), the **videoversion.itemType numbering (131: 0/1 → 134+: 1/2)**, the archive path storage (v143), and the view definitions.
   - A single cNN table plus feature detection is enough.
7. **§11.3 "Premiere/Jahr"**: the year is not a cNN. It comes from `movie.premiered`, which is `YYYY-MM-DD` **or `YYYY`**. TV show premiered = c05, episode aired = c05. Runtime c11/c09 is in **seconds**.
8. **§11.3 "`files`/`path`: `strPath` + `strFileName`"**: imprecise.
   - If `strFilename` starts with `stack://`, or (≤ v142, i.e. Kodi 19–21) with `rar://`/`zip://`, or `strPath` is `plugin://`, then the **filename alone is the full path** (`ConstructPath`).
   - `strPath` may carry `|protocol-options` and embedded credentials.
   - Disc rips appear as `VIDEO_TS.IFO`/`index.bdmv` (or `bluray://` in 22+).
   - Only files referenced by movie, episode or videoversion are library items. Others are play history only.
9. **§11.3 "`files.playCount`, `lastPlayed`, `bookmark` (Fortsetzen)"**: correct, with two details. Resume = `bookmark.type = 1`, `timeInSeconds`/`totalTimeInSeconds` in seconds (double). playCount **NULL** = unwatched. Also note:
   - Dates are local time without zone, so the merge rule "import only if `last_played` is newer" compares local-time strings. Convert with the device's timezone (assumption).
   - Multi-episode files share one play state.
10. **§11.3 "`art` (gewählte Bilder) + `Textures13.db` → `Thumbnails/<cachedurl>`"**: incomplete.
    - **Kodi 22+ uses `Textures14.db`.** Use `Textures*.db` with the highest number.
    - The lookup key is art.url, unwrapped only for `image://` URLs without type or options.
    - The fallback CRC is **CRC-32/MPEG-2** (not zlib) of the lower-cased key, giving `<first hex>/<8hex>.jpg|png`.
    - Cached images are **downscaled** (≤720 px high, 16:9 ≤1080 px), JPEG re-encoded, PNG only with alpha.
    - The cache may be incomplete or pruned (Kodi 22 cleaner), so keep the original-URL fallback.
    - `image://video@…` and `image://video_<type>@…` (frame grabs and embedded art) can **only** come from the cache.
11. **§11.3 / §4 `artwork_choice` "Alternativen aus Kodi (c08/c20/c06/c11) (`<thumb aspect=…>`)"**: imprecise.
    - c08 (movie), c06 (tvshow) and **c06 (episode)** are concatenated `<thumb aspect preview spoof>` elements **without a root**, or a single plain URL.
    - tvshow c06 also contains **season** alternatives (`type="season" season="N"`).
    - c20 and c11 are **`<fanart>` XML**, not `<thumb aspect>`. It may carry a `url="BASE"` prefix with relative `<thumb>` values (NFO import), and may contain several `<fanart>` roots.
    - Use `preview` for thumbnails in the picker and the text content for the full image.
12. **§11.3 `rating` "(Standardbewertung)"**: correct. The default is `rating_id` = movie c05, tvshow c04, episode c03, and the scale is 0–10. Other rating rows are additional sources. `userrating` is an int on movie, tvshow, episode and seasons (0–10).
13. **§11.3 `uniqueid`**: several rows per item are possible. The default is the row referenced by movie c09, tvshow c12, episode c20.
14. **§11.3 `actor`, `actor_link`**:
    - Directors and writers are also rows in `actor`, linked via `director_link`/`writer_link`.
    - Actor images: `art` (`media_type='actor'`, `type='thumb'`) for the chosen one, and `actor.art_urls` for alternatives.
    - TV show cast hangs on the show; episode rows hold guest stars.
15. **§11.3 `genre_link`, `tag_link`, `sets`**: also import `studio_link` and `country_link`.
    - Set art is `art.media_type='set'`.
    - `sets` has only (strSet, strOverview) before Kodi 22. strOriginalSet comes in 22, strSortSet in master only.
16. **§11.3 `stack://` "ein Eintrag mit mehreren Teilen"**: correct.
    - Parse with the `" , "` separator and un-escape `,,` → `,`.
    - Each part is an absolute URL, and the stack can span files in one folder.
    - The `(source_id, path)` key for `media_file` must use the stack's first part or a canonical stack key.
17. **§11.2.3 `multipath://` "übersprungen, sofern nicht auflösbar"**:
    - DB rows never contain `multipath://`. Kodi stores content on each member path.
    - It only appears in `sources.xml`. **Expand it** (URL-decode each `/`-separated segment) rather than skip it.
    - `rar://`/`zip://`: Kodi 19–21 store the full archive URL in `strFilename`. Kodi 22+ uses an `zip://<encoded archive>/` path row.
18. **§11.2.4 "Bibliotheken werden aus `path.strContent` (`movies`, `tvshows`) angelegt"**: mostly right.
    - Content is set on the configured folder(s), normally the source roots, and **inherited downward** (sub-folders have empty strContent).
    - Rows with `exclude=1` are excluded subtrees. `noUpdate=1` means "no automatic updates".
    - For TV, `useFolderNames=1` on a row means a single-show folder, not a collection root.
    - `musicvideos` exists and is not covered by the plan.
19. **§11.2.2 MySQL**: correct to read `<videodatabase>`. With MySQL, the local MyVideos `.db` is stale or absent, and the import should stop with an explanation. Thumbnails/Textures are still local.
20. **§4 data model**: missing pieces.
    - Video versions and extras (21+): extra files per movie, and the `videoversion` art media_type.
    - Season `-1` art.
    - Multiple show folders (`tvshowlinkpath`).
    - Multiple episodes per file: `episode.file_id` must not be unique.
    - Several uniqueids and ratings per item. `external_id` already covers the uniqueids. The rating source type may be worth keeping.
21. **§7 image sizes**: the plan targets (poster ≈342×513, fanart ≈1280 px) are below Kodi's cache caps (720 px / 1080 px), so images from `Thumbnails/` are good enough. Clearlogos are cached as PNG ≤1280×720.

### Not verified
- Every kodi.wiki page (HTTP 403 for WebFetch). Only the search snippet for the Databases table (19 → 119/13, 20 → 121/13) was seen.
- Whether a final Kodi 22.0 will keep schema 150. RC2 and the Piers branch say 150, and no final tag exists as of 2026-12-16.
- The exact rating_type and uniqueid type strings per scraper.
- Whether python scrapers also store fanart in c08.
- script.xbmcbackup behaviour (compression option, which folders it includes).

---

# Teil B

## Kodi configuration and backup reference for the Ambient Kodi importer

Sources used:
- Kodi source, master `2e4c157` (2026-12-16), sparse checkout at `(Recherche-Arbeitsordner)/kodi-src/xbmc`. Paths below are relative to that tree, given as `file:line`.
- Files that are not in the sparse checkout were downloaded from `raw.githubusercontent.com/xbmc/xbmc/master` into `(Recherche-Arbeitsordner)/dl-pm/`: `xbmc/PasswordManager.cpp/.h`, `xbmc/dialogs/GUIDialogMediaSource.cpp`, `tools/android/packaging/xbmc/src/Splash.java.in`, `XBMCProperties.java.in`, and `Application.cpp`. They are cited as `[gh] file:line`.
- I also downloaded Kodi 21 "Omega" `AdvancedSettings.cpp` (`[omega]`) and three AOSP files: `ExternalStorageProvider.java` (`[aosp-esp]`), `VolumeInfo.java`, and vold `PublicVolume.cpp` (`[aosp-vold]`).
- Backup add-on: `(Recherche-Arbeitsordner)/kodi-src/xbmcbackup` (`script.xbmcbackup` 1.7.3, `addon.xml:3`).
- Kodi wiki pages were fetched raw with `index.php?title=…&action=raw` into `(Recherche-Arbeitsordner)/wiki/`, because WebFetch gets a 403 from kodi.wiki. They are cited by URL.

---

### 0. Backup add-on (script.xbmcbackup 1.7.3): what a backup looks like

This section comes first because it changes the plan the most.

### 0.1 Folder naming
- Each backup goes into a new subfolder of the configured destination (`remote_path`, any Kodi VFS path such as a local folder, `smb://` or `nfs://`, or Dropbox): `time.strftime("%Y%m%d%H%M") + backup_suffix.strip() + "/"` (`backup.py:379`). The name is 12 digits of **local time**, `YYYYMMDDHHmm`, plus an optional user suffix (setting `backup_suffix`, default empty, `settings.xml:54-56`). Example: `202612161530/` or `202612161530_livingroom/`.
- To recognise a backup, the add-on requires the file **`xbmcbackup.val`** in the folder (`backup.py:84-85`). For a ZIP it requires `*.zip` whose first 12 characters are digits (`backup.py:92-101`). Sorting is by name (`folderSort`, `backup.py:16-22`).
- Rotation (`backup_rotation`, default 0 = keep all) deletes the oldest backups (`backup.py:482-504`).

### 0.2 Layout inside a backup: it does NOT mirror `userdata/`
Each "set" is copied into a subfolder named after the set. The path is relative to the set's root (`backup.py:165-172`, `_addBackupDir` `backup.py:454-468`, `_copyFiles` `backup.py:410-440`). In simple mode the sets are fixed (`simple_directory_list`, `backup.py:33`; roots in `resources/data/default_files.json`):

| Folder in backup | Source in Kodi | Default (settings.xml) |
|---|---|---|
| `addons/` | `special://home/addons/` recursive, excluding `packages/` and `temp/` | on (`:253-255`) |
| `addon_data/` | `special://home/userdata/addon_data/` | **off** (`:197-199`) |
| `database/` | `special://home/userdata/Database/` (`MyVideos*.db`, `MyMusic*.db`, `Textures*.db`, `Addons*.db`, `Epg*.db`, `TV*.db`, …) | on (`:213-215`) |
| `game_saves/` | `special://home/userdata/Savestates/` | **off** (`:221-223`) |
| `playlists/` | `special://home/userdata/playlists/` | on (`:229-231`) |
| `profiles/` | `special://home/userdata/profiles/` (whole profile directories, including their `Database/`, `Thumbnails/`, `sources.xml`, …) | **off** (`:237-239`) |
| `thumbnails/` | `special://home/userdata/Thumbnails/` | on (`:245-247`) |
| `config/` | files directly in `special://home/userdata/` (non-recursive): `sources.xml`, `passwords.xml`, `advancedsettings.xml`, `guisettings.xml`, `profiles.xml`, `mediasources.xml`, `favourites.xml`, …; plus `keymaps/`, `peripheral_data/` and `library/` recursively | on (`:205-207`) |

So a default uncompressed backup looks like this:
```
<dest>/202612161530/
  xbmcbackup.val          (JSON manifest)
  .nomedia
  config/sources.xml, config/passwords.xml, config/advancedsettings.xml, config/profiles.xml, …
  database/MyVideos131.db, database/Textures13.db, database/MyMusic83.db, …
  thumbnails/0/…/<hash>.jpg …
  playlists/…  addons/…
  [profiles/<ProfileDir>/Database/MyVideosNNN.db …]   (only if "Profiles" is enabled)
```
The folder names are **lowercase** (`database`, `thumbnails`, `config`), and there is **no `userdata/` level**.

**Advanced mode** (`backup_selection_type=1`) uses user-defined sets from `addon_data/script.xbmcbackup/custom_paths.json` (`backup.py:140-153`). The set name becomes the folder name. A new set defaults to the name "Backup Set" and the root `special://home` (`advanced_editor.py:92-115`). With root `special://home`, the layout becomes `<backup>/<SetName>/userdata/Database/…`. The layout is therefore arbitrary, and **the manifest is the only reliable map** (see 0.3).

### 0.3 Manifest `xbmcbackup.val`
This is JSON written by `_createValidationFile` (`backup.py:506-540`):
```json
{"name":"XBMC Backup Validation File","xbmc_version":"<System.BuildVersion>","type":0,
 "system_settings":[...], "addons":[...],
 "directories":[{"name":"database","path":"special://home/userdata/Database/"}, ...]}
```
- `directories[i].name` is the folder in the backup, and `directories[i].path` is the original Kodi location (a special:// root). Restore uses exactly this mapping (`backup.py:310-323`).
- `xbmc_version` is the Kodi build string. Restore compares it to the running version (`backup.py:557`).
- A `.nomedia` file is also written (`backup.py:533-538`).

### 0.4 ZIP option
- The setting `compress_backups` defaults to **false** (`settings.xml:6-9`).
- When it is on, files go into `special://temp/xbmc_backup_temp.zip` (temp path setting `zip_temp_path`, `backup.py:366-377`) using `zipfile.ZIP_DEFLATED, allowZip64=True` (`vfs.py:99`). The archive is then renamed to `<YYYYMMDDHHmm><suffix>.zip` and copied to the destination (`backup.py:182-205`).
- Entry names inside the ZIP start with the same folder name, for example `202612161530/database/MyVideos131.db` and `202612161530/xbmcbackup.val`. The zip VFS root is `""` and the dated folder is appended, `backup.py:379`.
- ZIP64 and DEFLATE are standard, so `java.util.zip.ZipFile` can read them. Supporting ZIPs is therefore feasible: open the file, find `*/xbmcbackup.val` and `*/database/MyVideos*.db`, and extract only those entries to the cache.

### 0.5 Copying while Kodi is running
- The add-on runs inside Kodi and copies the `.db` files with `xbmcvfs.copy` (`vfs.py:72-73`), or reads them whole into the ZIP (`vfs.py:108-114`). It does not close, lock or checkpoint the databases.
- **Kodi does not use WAL.** The only pragmas Kodi sets are `cache_size`, `synchronous='NORMAL'` and `count_changes` (`xbmc/dbwrappers/sqlitedataset.cpp:416-425`), plus `page_size` and `default_cache_size` on create (`xbmc/dbwrappers/Database.cpp:691-694`). No `journal_mode` is set anywhere in `xbmc/dbwrappers/`, so SQLite's default **rollback journal (DELETE mode)** applies.
- There is no `-wal` or `-shm` file. During a write transaction a `MyVideosNNN.db-journal` can exist. If one is copied along (a "hot journal"), SQLite needs write access to roll it back.
- The real risk is a torn copy if Kodi writes during the copy, for example from a library scan or from saving resume points.
- Recommendation: copy `*.db` together with any `*.db-journal` into the app cache, open that copy read-write (never the original), and run `PRAGMA integrity_check` (or `quick_check`).

---

### 1. sources.xml

**Location.** `<masterprofile userdata>/sources.xml`. A non-master profile uses its own profile folder only if it has `hassources=true` (`xbmc/settings/MediaSourceSettings.cpp:57-67`).

**Root and sections.** The root element is `<sources>` (`MediaSourceSettings.cpp:33-35`, `:103-105`; the name is compared case-insensitively).
- Section tags are `video`, `music`, `pictures`, `files`, `programs`, `games`. The aliases `videos` and `myprograms` are also accepted (`xbmc/media/MediaSection.cpp:26-35`).
- Write order is programs, video, music, pictures, files, games (`MediaSourceSettings.cpp:38-40`).
- `<default>` is honoured in every section **except `video` and `games`** (`HasDefaultSource`, `:160-163`; parsing at `:455-466`). Its content is a source *name*.
- Inside a section, both `<source>` and the legacy `<bookmark>` are accepted (`:452-453`).

**`<source>` children** (`GetSource`, `:306-423`):
- `<name>`: required (`:309-315`).
- `<path pathversion="1">`: one or more (`:318-345`). The `pathversion` attribute is written (`XMLUtils.h:145` sets `path_version = 1`; `XMLUtils.cpp:566-575`) but **ignored on read**: the text is taken raw from `FirstChild()->Value()`. `GetSource` does not decode a `urlencoded="yes"` attribute.
  - `stack://` paths are rejected (`:325`).
  - Paths that start with `$` are translated with `CUtil::TranslateSpecialSource` (`:328-329`).
  - A trailing slash is added (`:334`).
- Several `<path>` elements produce a multipath. For the `files` section only the first path is used, and in `programs` only local and `plugin` paths are allowed (`:355-392`).
  - `CMediaSource::FromNameAndPaths` sets `strPath = CMultiPathDirectory::ConstructMultiPath(vecPaths)` (`xbmc/MediaSource.cpp:27-43`).
  - The XML itself keeps the separate `<path>` elements; `multipath://` only appears in memory and in the DB.
- Optional elements: `<lockmode>`, `<lockcode>`, `<badpwdcount>`, `<thumbnail pathversion="1">`, `<allowsharing>` (default true) (`:350-420`, written at `:474-512`).

**Credentials in paths.**
- When a source is added through the GUI, user, password and domain are **stripped from the path and moved to passwords.xml** for every protocol the PasswordManager supports (`[gh] xbmc/dialogs/GUIDialogMediaSource.cpp:598-618`: `SaveAuthenticatedURL(url)` and then `SetPassword("")`, `SetUserName("")`, `SetDomain("")`). Supported protocols are `smb, nfs, ftp, ftps, sftp, http, https, dav, davs` (`[gh] PasswordManager.cpp:121-132`).
- Credentials can still appear in the path if the file was edited by hand (the wiki examples use `smb://username:password@server/share/`, https://kodi.wiki/view/Sources.xml) or if the protocol is not in that list.
- The importer must therefore parse `user:pass@` out of sources.xml, the DB paths and passwords.xml.

---

### 2. passwords.xml

**Location.** `CProfileManager::GetUserDataItem("passwords.xml")` returns `special://profile/passwords.xml` if that file exists, otherwise `special://masterprofile/passwords.xml` (`[gh] PasswordManager.cpp:147`, `:212`; `xbmc/profiles/ProfileManager.cpp:730-742`). In a backup it is `config/passwords.xml`, or `profiles/<dir>/passwords.xml` for a profile.

**Structure** (written by `Save()`, `[gh] PasswordManager.cpp:182-213`; read by `Load()`, `:141-180`):
```xml
<passwords>
  <path>
    <from pathversion="1">smb://nas/movies</from>
    <to pathversion="1">smb://WORKGROUP;user:p%40ss@nas/movies</to>
  </path>
</passwords>
```
- `<from>` is the lookup key `protocol://lowercase-host/sharename` (`GetLookupPath`, `:215-223`). For `sftp` it is only `sftp://host/` (`GetServerLookup`, `:225-229`).
  - Older files may contain the host as it was typed. `Load` normalises it by re-parsing (`:166-168`).
  - Each entry is also registered under the server-wide key `protocol://host/` (`:169-170`).
- `<to>` is the full authenticated URL from `CURL::Get()`. Domain, user and password are **URL-encoded but otherwise plaintext**:
  - the form is `[domain;]user[:pass]@`; the domain only exists for smb (`xbmc/URL.cpp:702-716`, `:371-396`);
  - encoding uses `URIUtils::URLEncode` with the safe set `RFC1738 = "-._!()"` plus alphanumerics, and lowercase hex (`xbmc/utils/URIUtils.h:39,42`, `URIUtils.cpp:155-168`).
- `XMLUtils::GetPath` honours `urlencoded="yes"` on `<from>` and `<to>` (`xbmc/utils/XMLUtils.cpp:381-399`). Kodi does not write that attribute.

**How Kodi applies it** (`AuthenticateURL`, `[gh] PasswordManager.cpp:36-60`):
1. Look up `protocol://lowercase(host)/share` exactly.
2. If that fails, look up `protocol://lowercase(host)/`.
3. On a hit, Kodi copies **only domain, user and password** from the `<to>` URL into the requested URL. Host and path are not changed.

So credentials apply per share root, and a server-level entry acts as fallback. The importer should do the same: key on (protocol, lowercased host, first path segment), then fall back to (protocol, host).

---

### 3. advancedsettings.xml

**Location.** `special://xbmc/system/advancedsettings.xml` (shipped with Kodi) is read first, then `GetUserDataItem("advancedsettings.xml")`, i.e. the profile file if present, otherwise the master file (`xbmc/settings/AdvancedSettings.cpp:641-645`). In a backup it is `config/advancedsettings.xml`.

**`<pathsubstitution>`** (`AdvancedSettings.cpp:1249-1285`):
```xml
<pathsubstitution><substitute><from>…</from><to>…</to></substitute>…</pathsubstitution>
```
- `<from>` goes through `CSpecialProtocol::TranslatePath`; `<to>` is kept raw.
- Pairs are stored in order. `URIUtils::SubstitutePath` uses the **first** pair whose `from` is a **case-sensitive prefix** (`strncmp`, ignoring a trailing slash) and replaces it with `to` (`URIUtils.cpp:1029-1056`).
- The substitution runs in the file and directory layer (`File.cpp`, `Directory.cpp`, `DirectoryFactory.cpp`, …). So **DB and sources.xml paths contain the `<from>` (unsubstituted) form**, and the importer must apply the substitution before mapping.
- The wiki notes that substitution for sources and profiles only works from v18.3 (https://kodi.wiki/view/Path_substitution).

**`<videodatabase>` / `<musicdatabase>`** (also `<tvdatabase>` and `<epgdatabase>`, `AdvancedSettings.cpp:1381-1398`):
- Fields: `type`, `host`, `port`, `user`, `pass`, `name`, `key`, `cert`, `ca`, `capath`, `ciphers`, `connecttimeout` (1–300), `compression` (`ParseDatabaseSettings`, `:111-126`).
- MySQL is only used if `type=mysql` **and** `host`, `user` and `pass` are all non-empty (and MySQL support is compiled in). Otherwise Kodi silently falls back to SQLite (`xbmc/dbwrappers/Database.cpp:577-603`).
- Database name is `<name or BaseDBName><schemaVersion>` (`Database.cpp:556-574`), for example `MyVideos131`. With MySQL `<name>kodi_video</name>` it becomes the MySQL database `kodi_video131`.
- With SQLite the file is `<Database folder>/<dbName>.db` (`sqlitedataset.cpp:277-279`).
- Consequence: with active MySQL no *current* local `MyVideosNNN.db` is written. A **stale local `MyVideos*.db` from before the switch can still be present**, so the importer must check advancedsettings.xml first and must not trust a local DB when valid MySQL settings exist.

**Other settings that matter for the import:**
- `<imageres>`: default 720. `<fanartres>`: default 1080. Range 0–9999 (`:453-454`, `:1289-1290`). These are the cache resolutions of the files in `Thumbnails/`.
- `<videoextensions>` and `<musicextensions>`: `<add>` and `<remove>` children (`GetCustomExtensions`, about `:1570-1580`). The video defaults are at `:606`, plus `.pvr` and `.disc` (`:615`, `:648-649`).
- `<discstubextensions>`: default `.disc`.
- `<video><excludefromscan>`, `<excludetvshowsfromscan>`, `<excludefromlisting>`, `<cleanstrings>`, `<cleandatetime>` (`:808-825`).
- `<moviestacking>`, `<folderstacking>`, `<tvshowmatching>`, `<tvmultipartmatching>`, `<trailermatching>` (`:1214-1246`).
- Regex lists take `action="append|prepend"` (or legacy `append="yes"`). With neither attribute the list is **replaced** (`:1460-1482`). TV regexps also accept `bydate`, `bytitle` and `defaultseason` attributes.
- A user's custom regexps here should be reused by the parser if present.

---

### 4. Profiles

- **File:** `special://masterprofile/profiles.xml`, i.e. `userdata/profiles.xml`. In a backup it is `config/profiles.xml` (`ProfileManager.cpp:69`). It is written only once there is more than one profile. If it is missing, only the master profile exists (`:192-197`).
- **Format** (`ProfileManager.cpp:71-76`, `:149-165`; `Profile.cpp:59-117`):
```xml
<profiles>
  <lastloaded>0</lastloaded><useloginscreen>false</useloginscreen>
  <autologin>-1</autologin><nextIdProfile>2</nextIdProfile>
  <profile>
    <id>0</id><name>Master user</name>
    <directory pathversion="1">special://masterprofile/</directory>
    <thumbnail pathversion="1"/>
    <hasdatabases>true</hasdatabases><canwritedatabases>true</canwritedatabases>
    <hassources>true</hassources><canwritesources>true</canwritesources>
    <lockaddonmanager/>…<locksettings/>…<lockmode>0</lockmode><lockcode>-</lockcode><lastdate/>
  </profile>
  <profile><id>1</id><name>Kids</name><directory pathversion="1">profiles/Kids/</directory>…</profile>
</profiles>
```
- **The master profile** is `MASTER_PROFILE_ID = 0` (`xbmc/profiles/Profile.h:19`). Its directory is `special://masterprofile/`, which is `<home>/userdata/`.
- **Other profiles:** the directory is relative to master userdata. The default is `profiles/<MakeLegalFileName(name)>` (`xbmc/profiles/dialogs/GUIDialogProfileSettings.cpp:105`), and it resolves to `userdata/profiles/<dir>/` (`GetProfileUserDataFolder`, `ProfileManager.cpp:675-681`).
- **Where the databases are:** if `hasdatabases=true`, they are in `userdata/profiles/<dir>/Database/` and thumbnails in `…/<dir>/Thumbnails/`. Otherwise the profile **shares the master's** `userdata/Database/` and `Thumbnails/` (`ProfileManager.cpp:683-702`).
- **Where sources are:** if `hassources=true`, `userdata/profiles/<dir>/sources.xml`, otherwise master (`MediaSourceSettings.cpp:57-67`).
- passwords.xml and advancedsettings.xml: profile file if present, otherwise master (`GetUserDataItem`).
- **Importer:**
  1. Parse profiles.xml.
  2. Offer one entry per profile that has `hasdatabases=true`, plus master.
  3. For each, read the DB, sources and passwords at the profile path, falling back to master.
  4. In a backup add-on backup, profile DBs exist only under `profiles/<dir>/Database/`, and only when the "Profiles" set was enabled, which is off by default.

---

### 5. Path formats in DB and sources

The general CURL rules for legacy `scheme://` URLs are in `xbmc/URL.cpp:236-470`.
- The scheme is lowercased.
- Options are split off after `?` for rar, zip, apk, xbt, addons, image, videodb, musicdb, pvr, bluray, …; after `?;#|` for http, https, plugin, rtsp; and after `?|` for ftp, ftps, nfs (`:318-347`).
- `[domain;]user[:pass]@` is parsed before the first `/`. The domain only exists for smb.
- **User, password and domain are URL-decoded** (`:466-469`).
- **The filename/path part is not decoded** for smb, nfs, local paths and similar. It is stored raw, with spaces and non-ASCII characters as-is. Only http(s) uses encoded filenames (`HasEncodedFilename`, `:1042-1047`).
- **Do not URL-decode the path of `smb://`, `nfs://` or local paths.** A literal `%20` in a real file name would be corrupted.

| Form | Format and rules | Source |
|---|---|---|
| Android internal | `/storage/emulated/0/...`. Older installs may have `/sdcard/...`; normalise `/sdcard`, `/mnt/sdcard` and `/storage/self/primary` to `/storage/emulated/0` (aliases are not verified in source) | n/a |
| Android USB or SD card | `/storage/<fsUuid>/...`. Kodi lists removable mounted volumes with `vol.getDirectory()` (SDK ≥ 30) or `vol.getPath()` (`xbmc/platform/android/storage/AndroidStorageProvider.cpp:107-114`). vold mounts public volumes at `/storage/<stableName>`, where `stableName = fsUuid`, or the volume id if there is no UUID (`[aosp-vold] PublicVolume.cpp:119-133`). SAF's `ExternalStorageProvider` uses `rootId = volume.getFsUuid()` for public volumes and `"primary"` for the emulated primary volume (`[aosp-esp] :197, :222`). So `/storage/XXXX-XXXX/a/b` corresponds to tree URI `content://com.android.externalstorage.documents/tree/XXXX-XXXX%3Aa%2Fb`, and `/storage/emulated/0/a` corresponds to `…/tree/primary%3Aa`. **The IDs are the same string** (same `mFsUuid`). It is only `XXXX-XXXX` for FAT32/exFAT; NTFS gives 16 hex digits and ext4 a full UUID. Reformatting the stick changes the ID. | see left |
| `special://` | `special://home/`, `special://profile/`, `special://masterprofile/`, `special://userdata/` (= master), `special://database/`, `special://thumbnails/`, `special://videoplaylists/`, … (`xbmc/filesystem/SpecialProtocol.cpp:118-195`). Resolve against the backup layout or skip. | |
| `smb://` | `smb://[domain;][user[:pass]@]host[:port]/share/path/`. Share = first path segment (`GetShareName`). The host is not encoded. | URL.cpp |
| `nfs://` | `nfs://host[:port]/export/path/`. The export can have **several levels**. Kodi resolves it by longest matching export from the server's export list (`xbmc/filesystem/NFSFile.cpp:258-300`). Do not assume "first segment = export"; match by prefix against Ambient's NFS source root. | |
| `dav(s)://`, `ftp(s)://`, `sftp://`, `http(s)://` | same `user:pass@host:port/path` form. sftp credentials are keyed per server in passwords.xml. | PasswordManager |
| `upnp://` | `upnp://<device-UUID>/<object-id>/…`. Not a file system path; skip. | |
| `plugin://` | add-on URL; skip | |
| `zip://`, `apk://`, `rar://`, `archive://`, `xbt://` | `zip://<URL-encoded full archive URL>/<path in archive>`. The host part is the encoded archive path (`CreateArchivePath`, `URIUtils.cpp:2080-2101`; `HasParentInHostname`/`HasEncodedHostname`, `URL.cpp:1028-1040`). `rar://` comes from the vfs.rar add-on and `archive://` from vfs.libarchive. Add-on protocols register "encoded host" through `FileExtensionProvider::EncodedHostName`. Local `/x/y.zip/inner` paths are rewritten to `zip://` (`URL.cpp:254-280`). | |
| `udf://`, `iso9660://`, `bluray://` | Same encoded-host scheme (`URL.cpp:296-308`, `:1028-1033`). `bluray://<enc>/…` is navigation inside a BD (`URIUtils.cpp:814-897`). In the files table a disc usually appears as `…/BDMV/index.bdmv`, `…/VIDEO_TS/VIDEO_TS.IFO`, `*.iso` or a `.disc` stub (not fully verified). | |
| `stack://` | `stack://<path1> , <path2> , …`. The separator is **space comma space**, and commas inside paths are doubled (`,` → `,,`). Every member is a full path (`xbmc/filesystem/StackDirectory.cpp:184-250`). Parse by splitting on `" , "` and then replacing `,,` with `,`. It is stored in `files.strFilename`, with `path.strPath` = folder. | |
| `multipath://` | `multipath://<enc(p1)>/<enc(p2)>/…/`. Each member is `URLEncode`d (RFC1738 safe set `-._!()`, lowercase hex) and followed by `/` (`xbmc/filesystem/MultiPathDirectory.cpp:162-195`). Parse: strip the 12-character prefix and trailing `/`, split on `/`, URL-decode each part (`:112-129`). **Always resolvable.** The video DB stores scraper/content per member path, not on the multipath (`xbmc/video/VideoDatabase.cpp:7366-7377`), so movie file paths are never multipaths. | |
| `videodb://`, `musicdb://`, `library://`, `sources://`, `pvr://` | Virtual library nodes, not files; skip | |

New in master: `xbmc/utils/URIPolicy.cpp` adds RFC-3986 URI handling. Every `scheme://` form in the table above still takes the legacy path (`UsesLegacyURL`, `URIPolicy.cpp:86-94`), so stored paths are unchanged.

---

### 6. Android data location and access

- **Kodi data folder** is `HOME/.kodi`, where:
  - `HOME = System property xbmc.data`, if set and the path exists;
  - otherwise `HOME = getExternalFilesDir("")`, i.e. `/storage/emulated/0/Android/data/org.xbmc.kodi/files`, with `getDir(...)` as fallback (`xbmc/platform/android/activity/XBMCApp.cpp:1579-1593`).
  - The `.kodi` part is added in `InitDirectoriesLinux`: `HOME + "/." + lower(appName)`, and `masterprofile = home + "/userdata"` (`xbmc/settings/SettingsComponent.cpp:85-149`).
  - Result: `/storage/emulated/0/Android/data/org.xbmc.kodi/files/.kodi/userdata/` (wiki: https://kodi.wiki/view/Kodi_data_folder, "Android/data/org.xbmc.kodi/files/.kodi").
- **`xbmc_env.properties`:**
  - Read from `Storage.getPrimaryStorageVolumePath() + "/xbmc_env.properties"`, i.e. `/storage/emulated/0/xbmc_env.properties`, using Java `Properties` syntax (`[gh] XBMCProperties.java.in:32-46`).
  - `xbmc.data=<dir>` is honoured if the directory exists within about 20 seconds; otherwise it is cleared (`[gh] Splash.java.in:491-513`).
  - It still exists on master. The data then lives at `<xbmc.data>/.kodi/userdata` (wiki: https://kodi.wiki/view/HOW-TO:Change_data_location_for_Android). That is in **shared storage**, so another app can read it with SAF or All-files access.
  - Whether it works on Android 11+ depends on Kodi itself being allowed to read the storage root. Kodi requests All-files access on SDK ≥ 33, or on SDK ≥ 30 if the device is not Android TV (`Splash.java.in:546-560`); the wiki tells Android TV 11+ users to grant "Files and media" by hand (https://kodi.wiki/view/Android). **Not tested on a device.**
- **Other apps reading `Android/data/org.xbmc.kodi` on Android 11+:**
  - With `MANAGE_EXTERNAL_STORAGE`: blocked. The official docs say such apps "still can't access the app-specific directories that belong to other apps, because these directories appear as subdirectories of `Android/data/`". The same docs say SAF access through that permission is limited to what SAF allows anyway (https://developer.android.com/training/data-storage/manage-all-files).
  - With SAF: `ExternalStorageProvider` hides `Android/data`, `Android/obb` and `Android/sandbox` on shared storage and blocks them from tree selection (`[aosp-esp] :76-79, :299-316, :385-417`). The exception is that nothing is hidden on removable USB storage (`:305-307`), which does not apply to Kodi's default location.
  - Android ≤ 10 (API 29 with legacy storage) still allowed reading with `READ_EXTERNAL_STORAGE`.
  - Workaround seen on the wiki: NVIDIA SHIELD exposes it over its own SMB server as `smb://<shield>/internal/Android/data/org.xbmc.kodi/files/.kodi` (Kodi_data_folder page).

---

### 7. Naming conventions and default regexps (master, all compiled case-insensitively)

Every list below is compiled with `CRegExp(true /*caseless*/, autoUtf8)` (`xbmc/utils/RegExp.cpp:627-640`, `xbmc/Util.cpp` ExcludeFileOrFolder, `xbmc/utils/EpisodeUtils.cpp:201-212`).

**Movie stacking (`moviestacking`), master** (`AdvancedSettings.cpp:387-395`; a custom regexp must have exactly 4 capture groups, `:100-109`):
```
(.*?)([ _.-]*(?:cd|dvd|p(?:(?:ar)?t)|dis[ck]|file)[ _.-]*[0-9]+)(.*?)(\.[^.]+)$
(.*?)([ _.-]*(?:cd|dvd|p(?:(?:ar)?t)|dis[ck])[ _.-]*[a-h])(.*?)(\.[^.]+)$
^(.+)((?:[ ._-]|(?<=\)))[a-h])()(\.[^.]+)$
```
**Kodi 21 Omega** (`[omega] :248-251`):
```
(.*?)([ _.-]*(?:cd|dvd|p(?:(?:ar)?t)|dis[ck])[ _.-]*[0-9]+)(.*?)(\.[^.]+)$
(.*?)([ _.-]*(?:cd|dvd|p(?:(?:ar)?t)|dis[ck])[ _.-]*[a-d])(.*?)(\.[^.]+)$
(.*?)([ ._-]*[a-d])(.*?)(\.[^.]+)$
```
Keywords: `cd`, `dvd`, `part`, `pt`, `disc`, `disk` (and `file` in master), followed by a number. Letter suffixes are a–d (Omega) or a–h (master). Parts must be in the same folder. Wiki table: cd#, dvd#, disc#, disk#, part#, pt#, A–D (https://kodi.wiki/view/Naming_video_files/Movies). The wiki says stacking ISO, BD and DVD folders is broken (issue 16109).

**Folder stacking (`folderstacking`)**, for DVD or BD structures split over subfolders:
- master: `^(.+?)[ _.-]*((?:cd|dvd|p(?:(?:ar)?t)|dis[ck])[ _.-]*[0-9])$`, `()((?:p(?:(?:ar)?t)[ _.-]*[0-9]))$` (`:381-385`)
- Omega: `((cd|dvd|dis[ck])[0-9]+)$`

**Exclude from scan** (`:353-379`):
- All media types: `[\/].+\.ite[\/]`, `[\/]\._`, `\.DS_Store`, `\.AppleDouble`, `\@eaDir`.
- Movies, in addition: `-trailer`, `[!-._ \\/]sample[-._ \\/]`, `[\/](proof|subs)[\/]`. Anything matching `<trailermatching>` is also excluded (`:1218-1221`); it has no default.
- TV shows, in addition: `[!-._ \\/]sample[-._ \\/]`.
- The patterns match the **full path**. "sample" must be delimited on both sides, so `Sampler.mkv` is not excluded, but `/Sample/` and `.sample.` are.

**Extras:**
- With `videolibrary.ignorevideoextras` (default **true**, `system/settings/settings.xml:1113-1116`), movie scans skip folders whose *name* matches `^(extras|bonus[ ._-]*(dis[ck]|content|feature)s?)$` (case-insensitive; `xbmc/video/VideoFileItemClassify.cpp:28-29`, `:162-174`; `VideoInfoScanner.cpp:446-455`, `:627-640`). This includes Extras, Bonus Disc, Bonus Discs, Bonus Content and Bonus Features.
- The wiki (v21 "Video extras") says only `Extras` is recognised, either next to the movie or under `VIDEO_TS/` or `BDMV/` (https://kodi.wiki/view/Video_extras).
- From v21, imported extras are in the DB table `videoversion`. In master, `itemType` is `VideoAssetType::EXTRA = 2` and `VERSION = 1` (`xbmc/video/VideoManagerTypes.h`). The columns are `idFile, idMedia, media_type|mediaType, itemType, idType` (the column name differs by schema, `VideoDatabaseDDL.cpp:206`, `Migration.cpp:987`). Their `files` rows must not be imported as movies.
- Movie trailers next to the movie: `<name>-trailer.<ext>` or `movie-trailer.<ext>` (`xbmc/video/VideoUtils.cpp:120-140`).

**TV episode matching (`tvshowmatching`)**, master (`:397-427`), in order:
1. `s([0-9]+)[ ._x-]*e([0-9]+(?:(?:[a-i]|\.[1-9])(?![0-9]))?)([^\\/]*)$`
2. `[\._ -]?()e(?:p[ ._-]?)?([0-9]+(?:(?:[a-i]|\.[1-9])(?![0-9]))?)([^\\/]*)$`
3. bydate: `([0-9]{4})[\.-]([0-9]{2})[\.-]([0-9]{2})(?=[^\\/]*$)`
4. bydate: `([0-9]{2})[\.-]([0-9]{2})[\.-]([0-9]{4})(?=[^\\/]*$)`
5. `[\\/\._ \[\(-]([0-9]+)x([0-9]+(?:(?:[a-i]|\.[1-9])(?![0-9]))?)([^\\/]*)$`
6. `[\\/._ -]p(?:ar)?t[_. -]()([ivx]+|[0-9]+)([._ -][^\\/]*)$`
7. bytitle (special): `[\\/]([^\\/]+)\.special\.[a-z0-9]+$`
8. bydate on folder names: `([0-9]{4})[\.-]([0-9]{2})[\.-]([0-9]{2})`
9. bydate on folder names: `([0-9]{2})[\.-]([0-9]{2})[\.-]([0-9]{4})`
10. greedy, always last: `[\\/\._ -]([0-9]+)([0-9][0-9](?:(?:[a-i]|\.[1-9])(?![0-9]))?)([\._ -][^\\/]*)$`

Multi-episode follow-on (`tvmultipartmatching`): master `^([-_]?e|x|-)([0-9]{1,3})(?![0-9])(.*)`; Omega `^[-_ex]+([0-9]+(?:(?:[a-i]|\.[1-9])(?![0-9]))?)`.

Omega's list is the same as master's, minus the `(?=[^\\/]*$)` lookaheads and minus entries 8–9 (`[omega] :256-280`). An empty capture group (`()`) means "season = default season, 1".

**Clean strings and year detection** (`:335-348`):
- `cleandatetime`: `(.*[^ _\,\.\(\)\[\]\-])[ _\.\(\)\[\]\-]+(19[0-9][0-9]|20[0-9][0-9])([ _\,\.\(\)\[\]\-]|[^0-9]$)?`
- `cleanstrings`: the long token list (`10bit|480p|…|2160p|…|web-dl|webrip|…`) plus `(\[.*\])`. Copy it verbatim from the cited lines.
- Filename attributes: `[\[{]\s*(?<key>\w+)\s*[=\-](?<value>[^\]}]+)[\]}]`, which matches `{tmdb=603}`, `[imdbid-tt…]` and similar (`:334`).

**Video extensions** (default, `:606` plus `.pvr` and `.disc`): `.m4v .3g2 .3gp .nsv .tp .ts .ty .strm .pls .rm .rmvb .mpd .m3u .m3u8 .ifo .mov .qt .divx .xvid .bivx .vob .nrg .img .iso .udf .pva .wmv .asf .asx .ogm .m2v .avi .bin .dat .mpg .mpeg .mp4 .mkv .mk3d .avc .vp3 .svq3 .nuv .viv .dv .fli .flv .001 .wpl .xspf .zip .vdr .dvr-ms .xsp .mts .m2t .m2ts .evo .ogv .sdp .avs .rec .url .pxml .vc1 .h264 .rcv .rss .mpls .mpl .webm .bdmv .bdm .wtv .trp .f4v`.

**Database file names and versions:**
- `MyVideos<N>.db`: master is **158** (`VideoDatabaseMigration.cpp:1620-1623`).
- `MyMusic<N>.db`: master **85** (`MusicDatabase.cpp:9462-9465`).
- `Textures<N>.db`: master **14** (`TextureDatabase.h:134-135`; v14 adds `texture.lastlibrarycheck`, `TextureDatabase.cpp:188-191`).
- `Games<N>.db`: 1.
- After upgrades, older DBs (for example `MyVideos121.db` next to `MyVideos131.db`) are left in place. Pick the highest number.

---

### Corrections to the plan (plan.md)

1. **§11.2 step 1 and §17, "Locator searches `userdata/Database/MyVideos*.db`": this misses every backup add-on backup.**
   - The add-on writes `<dest>/<YYYYMMDDHHmm[suffix]>/database/MyVideos*.db` and `…/config/sources.xml` (lowercase, no `userdata/` level), plus `xbmcbackup.val` (§0).
   - The locator should recognise three layouts:
     - (a) a folder containing `xbmcbackup.val`: map the folders using its `directories[]` list (name → special:// path);
     - (b) a raw `.kodi/` or `userdata/` copy (`userdata/Database/`, `userdata/sources.xml`);
     - (c) a `^\d{12}.*\.zip` file.
   - In all layouts, match folder names case-insensitively. Pick the newest backup by the 12-digit name, and the highest `MyVideosNNN.db` inside it.
2. **§11.1 "`-wal` file must be copied along" is wrong.** Kodi uses SQLite's default rollback journal and never enables WAL (§0.5). The file to look for is `MyVideosNNN.db-journal`, a hot journal after an interrupted write. Copy it together with the `.db` and open the cached copy read-write. Warn about a possibly torn copy: run an integrity check, and recommend backing up while Kodi is idle.
3. **§11.1 "Komprimierung aus" (compression off)** is good advice for simplicity, but compression is already **off by default**. A ZIP is standard DEFLATE/ZIP64 with the same inner layout under `<stamp>/`, so supporting it directly is cheap. If ZIPs are not supported, the hint should stay.
4. **§11.1:** the Backup add-on does **not** include `addon_data`, `profiles` or `game_saves` by default. The default sets are addons, config, database, playlists and thumbnails.
   - Multi-profile users must enable "Profiles", and §11.5 (retro games) needs "Game Saves".
   - The assistant's guide text should say this.
5. **§11.2 step 2, missing profiles handling.** Add: parse `profiles.xml`. For profiles with `hasdatabases=true` the DBs are in `userdata/profiles/<dir>/Database/` (backup: `profiles/<dir>/Database/`). With `hassources=true` sources.xml is per profile. passwords.xml and advancedsettings.xml use the profile file if present, otherwise master. Let the user choose the profile (§4).
6. **§11.2 step 2, MySQL detection.**
   - MySQL is active only if `<videodatabase>` (or `<musicdatabase>`) has `type=mysql` **and** non-empty host, user and pass. Otherwise Kodi silently uses SQLite.
   - A local `MyVideos*.db` can still exist as a **stale** copy when MySQL is active, so check advancedsettings.xml **before** analysing the DB.
   - `<musicdatabase>` needs a separate check from `<videodatabase>`.
7. **§11.2 step 2, path substitution.** It must be applied with Kodi's semantics: ordered, first match wins, **case-sensitive prefix**, `<from>` special:// paths translated. DB paths hold the *unsubstituted* form.
8. **§11.2 step 3, `multipath://` "if not resolvable".** It is always resolvable: split on `/` and URL-decode each member. Movie and episode file paths in the DB are never multipaths, because Kodi stores content and scraper per member path. Multipaths only matter for sources.xml-derived source roots, and sources.xml itself lists the members as separate `<path>` elements.
9. **§11.2 step 3, `/storage/XXXX-XXXX` ↔ SAF tree URI.** The match is correct: both come from vold's `fsUuid`. Rules for the mapper:
   - Compare the whole volume ID string, not a `XXXX-XXXX` pattern. NTFS gives 16 hex digits, ext4 a full UUID, and a volume without a UUID gets a non-UUID ID.
   - Map `/storage/emulated/0/…` (and aliases such as `/sdcard`) to the `primary:` root.
   - Reformatting the stick changes the ID, so allow manual mapping.
10. **§11.2 step 3, credentials.**
    - passwords.xml stores the password as **plaintext, only URL-encoded** in `<to>`, as a full URL with `[domain;]user:pass@`.
    - Lookup is by `protocol://lowercase-host/share`, falling back to `protocol://host/` (sftp: per server).
    - Credentials may also be embedded in sources.xml or DB paths (`user:pass@`, smb `domain;`). Always strip them before storing a path or logging it.
11. **§11.2 step 3, NFS.** Kodi's export is not "first segment". Kodi resolves the export by longest prefix from the server's export list. Map `nfs://` by prefix against the root of the existing Ambient NFS source.
12. **§11.2 step 3, URL encoding.** Do **not** URL-decode the paths of `smb://`, `nfs://` or local paths; Kodi stores them raw. Decode only user, password and domain, multipath members, and the encoded host of `zip://`, `rar://`, `archive://`, `udf://`, `iso9660://` and `bluray://`. `stack://` uses `" , "` and `,,` escaping, not URL encoding.
13. **§11.3 "`Textures13.db`" is version-specific.** Kodi 21 uses `Textures13.db`; master is already at `Textures14.db`. Glob for `Textures*.db` and take the highest number. The file is in `database/` in the backup, and the images are in `thumbnails/`. The cached images are at most `imageres` (720) or `fanartres` (1080) unless advancedsettings changes that.
14. **§11.3, extras and versions (v21+).** Rows in `videoversion` with `itemType = EXTRA` (master: 2) are extras that point at a movie. Skip them as movies, or import them as extras, and do not create duplicate movies. Check the enum values per schema version.
15. **§5.2 step 5, ExtrasFilter list vs. Kodi.**
    - Kodi only recognises the folder names `extras` and `bonus disc(s)/content(s)/feature(s)` (any separator, case-insensitive, whole name). Add "Bonus …" to the list. The other names come from Plex/Jellyfin and are fine to keep.
    - Kodi's sample rule needs separators on both sides (`[!-._ \\/]sample[-._ \\/]`), so a bare substring "sample" would wrongly hit names like "Sampler".
    - `-trailer` is a substring anywhere in the path, for movies only.
    - Also exclude `/proof/`, `/subs/`, `@eaDir`, `.DS_Store`, `._*` and `.AppleDouble`.
16. **§5.2 step 6, stacking keywords.** Kodi uses `cd|dvd|part|pt|disc|disk` (+ `file` in master) with a number, or letters a–d (Omega) / a–h (master), always within one folder. A plain trailing ` a`/` b` (after a separator or `)`) also stacks. The full regexes are in §7. Kodi's DB stores a stack as `stack://<full path1> , <full path2>` in `files.strFilename`.
17. **§11.1 "Android 11+ cannot read Android/data even with MANAGE_EXTERNAL_STORAGE or SAF": correct**, with sources in §6. Add two exceptions:
    - Kodi with `xbmc_env.properties` (`xbmc.data=`) keeps its data in shared storage, where Ambient can read it.
    - On SHIELD the data is reachable over the built-in SMB share `internal/Android/data/org.xbmc.kodi/files/.kodi`.
18. **§11.2 step 2, "Kodi 19+ (MyVideos ≥ 119)".** OK as a floor. Note that master is already at MyVideos158, MyMusic85 and Textures14, so "unknown newer version" will be common with nightlies.

### Unverified

- Release-to-schema mapping (19 = 119, 20 = 121, 21 = 131, 22 = ?). Only the master values (158/85/14) and Omega's regex defaults were checked in source.
- Whether `xbmc_env.properties` is actually honoured on Android TV 11–14 without All-files access for Kodi. The code path exists; behaviour on a device was not tested.
- That old Kodi-on-Android installs stored `/sdcard/...` or `/mnt/sdcard/...` paths in the DB. This is plausible from older wiki text but was not found in current source.
- How BD and DVD folders and ISOs appear in `files`/`path` (`index.bdmv`, `VIDEO_TS.IFO`, `.iso`, `bluray://`) for every Kodi version.
- `videoversion.itemType` numbering in Kodi 21 vs master. Master has VERSION=1 and EXTRA=2; check against an Omega DB.
- How the bookmark/resume offset of `stack://` entries is stored (total across parts or per part). Not checked.
- The wiki pages `Passwords.xml` and `Archive_and_ISO_files` don't exist or returned nothing. passwords.xml facts come from source only.

---

# Teil C

## Kodi games (RetroPlayer / game.libretro) and music DB: verified facts for the Ambient Kodi importer

Sources checked (all read-only):
- Kodi master `2e4c1572` (2026-12-16), sparse clone at `(Recherche-Arbeitsordner)/kodi-src/xbmc` (cited as `master:<file>:<line>`).
- Kodi release tags fetched from `raw.githubusercontent.com/xbmc/xbmc/<tag>/…`, cached in `(Recherche-Arbeitsordner)/kodi-tags/<tag>/`. Tags used: `18.9-Leia`, `19.5-Matrix`, `20.5-Nexus`, `21.2-Omega`, `21.3-Omega`, `22.0b1-Piers`, `22.0rc1-Piers`, `22.0rc2-Piers`. There is no `22.0-Piers` final tag yet; the newest tag is rc2.
- game.libretro master `5710dc2` (2026-12-09), shallow clone at `(Recherche-Arbeitsordner)/kodi-src/game.libretro`. Branches `Leia`, `Matrix`, `Nexus`, `Omega` and `Piers` fetched raw.
- All 174 `kodi-game/game.libretro.*` repos: `CMakeLists.txt` and `<id>/addon.xml.in` from HEAD, cached in `(Recherche-Arbeitsordner)/cores/raw/`. The extracted table is dem Anhang am Ende dieser Datei.
- Ambient: `app/src/main/java/com/ambient/tv/games/GameStateStore.kt`, `GameStorage.kt` and `GameSystems.kt`.
- kodi.wiki returned HTTP 403 to WebFetch, so none of the wiki pages could be read. Everything below comes from source code.

---

### 1. Savestates

### 1.1 Storage layout by Kodi version (the key finding)

The plan assumes `userdata/Savestates/*.sav`. That is wrong for every version. Where savestates are stored changed three times:

| Kodi | Savestate location | Thumbnail | Number per game | Citation |
|---|---|---|---|---|
| 18 Leia, 19 Matrix | **Next to the ROM**: `URIUtils::ReplaceExtension(gamePath, ".sav")`, so `/roms/snes/Mario.sfc` becomes `/roms/snes/Mario.sav`. This is in the ROM folder, **not in userdata**. | none | one (auto only) | `18.9-Leia/SavestateUtils.cpp` (`MakePath`), `19.5-Matrix/SavestateUtils.cpp` (same), `SavestateDatabase.cpp:34,63` (Leia) |
| 20 Nexus, 21 Omega, 22.0 b1/rc1 | `special://home/saves/<ROM file name incl. extension>/<yyyyMMdd_hhmmss>.sav`. `special://home` is the Kodi **home** folder (the parent of `userdata`), so the path is `.kodi/saves/…`, **outside userdata**. | `<same>.jpg` | many (auto + manual) | `20.5-Nexus/SavestateDatabase.cpp:25-26,237-252`; `21.2-Omega/SavestateDatabase.cpp:27-28,238-253`; `22.0rc1-Piers` line 32 |
| 22 Piers rc2 and master | `special://profile/games/<name>_<crc32 8 hex>/<yyyyMMdd_hhmmss>.sav`. `special://profile` is `userdata/` for the master profile. | `<same>.jpg` | many | `master:xbmc/cores/RetroPlayer/savestates/SavestateDatabase.cpp:266-286`, `master:xbmc/games/GameUtils.cpp:57-60,497-527` |

Notes:
- The file name is `CDateTime::GetAsSaveString()`, formatted as `{:04}{:02}{:02}_{:02}{:02}{:02}` (`master XBDateTime.cpp:923-930`), using the savestate's `Created()` time (UTC). See `SavestateDatabase.cpp:266-271`.
- The thumbnail is `ReplaceExtension(savestatePath, ".jpg")` (`SavestateDatabase.cpp:273-276`). RetroPlayer writes it after a successful save (`master playback/ReversiblePlayback.cpp:389-390`; Nexus `ReversiblePlayback.cpp:266`).
- **Kodi 22 game-folder key** (`GameUtils::GetGameFolder`, master:497-527):
  - `name` = `CUtil::MakeLegalFileName(file name incl. extension)`, cut to at most 200 bytes on a UTF-8 boundary.
  - `key` = the last 3 path components (two parent folders + file name). Protocol, server/share, DOS drive letter and `user:pass@` are dropped. For `zip://` and other archive URLs the archive's own path comes first, followed by the inner path.
  - The components are joined with `/`. The suffix is `Crc32::Compute(key)` printed as `%08x`.
  - Kodi's `Crc32` is **CRC-32/MPEG-2**: polynomial 0x04C11DB7, MSB-first, init 0xFFFFFFFF, no reflection, no final XOR (`master:xbmc/utils/Crc32.cpp:15,88-95`). I checked this against Kodi's unit test: `"games/gb/Frogger (USA).gb"` gives `b28ca3f0`, so `/games/gb/Frogger (USA).gb` maps to `special://profile/games/Frogger (USA).gb_b28ca3f0` (`master:xbmc/games/test/TestGameUtils.cpp:21-24`). The same file found through smb/nfs/a drive letter gets the same folder, as long as the last three components match (`TestGameUtils.cpp:43-58`).
  - The importer can therefore compute the folder from a Kodi ROM path. The simpler route is to list `userdata/games/*/` and read `game_file_name` from each `.sav`.
- **No migration**: master contains no code that moves `special://home/saves/` or `userdata/Savestates/InGameSaves/` into `special://profile/games/`. I grepped `xbmc/games`, `cores/RetroPlayer`, `profiles`, `settings`, `utils` and `filesystem` for `home/saves`, `InGameSaves` and `Savestates`, with no hits. `CProfileManager::GetSavestatesFolder()` no longer exists in master.
- **Consequence for a `userdata/` backup:**
  - Kodi 18/19 savestates are in the ROM folders and are only found by scanning the ROM sources for `<basename>.sav`. Watch out: this collides with some cores' SRAM naming, for example mGBA/melonDS `.sav`. Telling them apart is easy: a Kodi savestate carries the FlatBuffers identifier `SAV_` at bytes 4..7.
  - Kodi 20/21 savestates are **not in userdata at all**. The user has to copy `.kodi/saves/` as well, or select the Kodi home folder.
  - Only Kodi 22 keeps them in `userdata/games/`.

### 1.2 Database or files?

There are only files. `CSavestateDatabase` is a thin file wrapper with no SQL. It lists `*.sav` in the game's folder (`SavestateDatabase.cpp:121-162`, mask `.sav`, line 137), and `ClearSavestatesOfGame` is a TODO (`:259-264`).

Separately, Kodi 22/master has a **Games DB** (`userdata/Database/Games1.db`, `GAME_DATABASE_NAME="Games"`, schema version 1; `master:xbmc/games/database/GameDatabase.h`). It has a single table: `gameclient(idPath integer primary key, path text, gameClient text)` with a unique index on `path` (`GameClientTable.cpp`). This is the "Default emulator" the user chose per game file **or folder**. A game uses its own entry first, then the nearest parent folder's (`GetGameClientForGame`, up to 64 levels). The importer can use it for core selection on Kodi 22. Kodi 18–21 have no games DB.

### 1.3 FlatBuffers schema (`xbmc/cores/RetroPlayer/messages/savestate.fbs`)

- file_identifier is `"SAV_"` and the root type is `Savestate`.
- Schema version history (`SCHEMA_VERSION` in `SavestateFlatBuffer.cpp`):

  | Kodi | Version |
  |---|---|
  | 18 / 19 | 1 |
  | 20 / 21 / 22 b1 | 3 |
  | 22 rc1 / rc2 / master | 6 |

  `SCHEMA_MIN_VERSION = 1` (master:27-28).
- v1 declares fields without explicit ids. Their order gives ids 0–10, which match the explicit ids of later versions, so every version is wire-compatible and one reader handles all of them. The namespace changed from `KODI.RETRO` to `KODI.RETRO.SAVESTATE`, which has no effect on the wire format.

Master/v6 fields (`master savestate.fbs:46-98`):

| id | field | type | meaning |
|---|---|---|---|
| 0 | version | uint8 | schema version |
| 1 | type | uint8 enum SaveType {0 Unknown, 1 Auto, 2 Manual} | |
| 2 | slot | uint8 | **never set by current RetroPlayer**; written as 0 (`m_slot` default) |
| 3 | label | string | user label. In v1 (18/19) this was set to the localized date string (Matrix `ReversiblePlayback.cpp:126,138`). From Nexus on it is empty unless the user renamed the save. |
| 4 | created | string | v1: RFC 1123 in GMT (`"Sat, 05 Mar 2022 14:00:00 GMT"`, Matrix `SavestateFlatBuffer.cpp:143,150`). v3+: W3C/ISO-8601 UTC with `Z` (`GetAsW3CDateTime(true)`, master:402-405). |
| 5 | game_file_name | string | **file name only** (`URIUtils::GetFileName(gamePath)`, master `ReversiblePlayback.cpp:378`), **not the full path** |
| 6 | timestamp_frames | uint64 | frames played |
| 7 | timestamp_wall_clock_ns | uint64 | play time in ns (derived from frames / fps) |
| 8 | emulator_addon_id | string | e.g. `game.libretro.snes9x` |
| 9 | emulator_version | string | **add-on version** (`gameClient->Version().asString()`, master `ReversiblePlayback.cpp:78`), e.g. `1.63.0.66`. This is not the libretro `library_version`. |
| 10 | memory_data | [uint8] | the serialized state (see below) |
| 11 | caption | string | v3+: RetroAchievements rich-presence text in master (`ReversiblePlayback.cpp:376`) |
| 12 | pixel_format | uint8 enum {Unknown, RGBA_8888, XRGB_8888, BGRX_8888, RGB_565_BE, RGB_565_LE, RGB_555_BE, RGB_555_LE} (`video.fbs`) | v3+ |
| 13/14 | nominal_width/height | uint16 | v3+ |
| 15/16 | max_width/height | uint16 | v3+ |
| 17 | pixel_aspect_ratio | float | unused |
| 18 | video_data | [uint8] | raw last frame, v3+ |
| 19/20 | video_width/height | uint16 | v3+ |
| 21 | rotation_ccw | uint8 enum {CCW_0, CCW_90, CCW_180, CCW_270} | v3+ |
| 22 | nominal_display_aspect_ratio | float | v6 |
| 23 | display_aspect_ratio | float | v6 |
| 24 | memory_data_compressed | [uint8] | v6, currently never written |
| 25 | memory_data_compression | uint8 enum {None} | v6 |
| 26 | memory_data_uncompressed_size | uint64 | v6 |
| 27/28/29 | video_data_compressed / _compression / _uncompressed_size | | v6, same as above |
| 30 | achievement_data | [uint8] | v6: rcheevos progress blob |
| 31 | disc_state | table DiscState { slots:[DiscSlot{type:uint8 {Unknown, Disc, Removed}, file_name:string, label:string}], selected_slot:int32=-1, tray_ejected:bool } | v6: multi-disc state |

Fields that do **not** exist: game path, CRC, ROM hash, libretro core name, and libretro core version.

### 1.4 memory_data vs retro_serialize

- `memory_data` holds the **raw, unmodified `retro_serialize()` output** with no header and no wrapper.
  - game.libretro `CGameLibRetro::Serialize` calls `m_client.retro_serialize(data,size)` directly (`game.libretro src/client.cpp:627-640`).
  - RetroPlayer copies that buffer, or the identical rewind-buffer frame, into `memory_data` (`master ReversiblePlayback.cpp:270-271,366-367`).
- **Compression:** the schema has a `CompressionType` enum, but its only value is `None`. The writer always stores raw data (`SavestateBlob.cpp:125-135`: "@todo Compress rawData with zstd"). The reader rejects anything other than None (`SavestateFlatBuffer.cpp:687-704`). A defensive importer should still honour `memory_data_compression != 0` by skipping the file with a message.
- On load, Kodi requires `memory_data.size() == retro_serialize_size()` of the running core, exactly (`SavestateBlob.cpp:227-235`). The maximum is 512 MiB (`SavestateBlob.cpp:20`). Ambient's limit is 64 MiB (`GameStateStore.kt:354`).

### 1.5 Reading without codegen

Either use `com.google.flatbuffers:flatbuffers-java` with `flatc --java savestate.fbs video.fbs`, or use the hand reader below. The format is the standard FlatBuffers binary encoding, little-endian throughout:

1. `u32 @0` = rootOffset. Bytes `4..7` must be `"SAV_"`. `table = rootOffset`.
2. `vtable = table - i32@table` (the soffset is signed, so subtract).
3. The vtable is `u16 vtableLen`, `u16 tableLen`, then one `u16 fieldOffset[i]` per field id.
4. A field is present if `4 + 2*id < vtableLen` and `fieldOffset[id] != 0`. Otherwise it takes its default (0, empty, `selected_slot = -1`).
5. Field position: `p = table + fieldOffset[id]`.
   - **Scalar fields** are stored inline at `p` (uint8/uint16/uint64/float).
   - **String / vector fields**: `target = p + u32@p`, then `u32 length` at `target`, then the bytes at `target+4`. Strings are UTF-8 and NUL-terminated after `length`.
   - **Sub-table** (`disc_state`): `sub = p + u32@p`, then repeat from step 2.
6. Run sanity checks, as `VerifySavestateBuffer` does: every offset must stay inside the file, and lengths must be ≤ file size.

About 80 lines of Kotlin over a `ByteBuffer.order(LITTLE_ENDIAN)` is enough. Recommendation: use the hand reader so no generated code or dependency is needed, and test it against the v1 and v6 layouts (a fixture can be built with `flatc` from the .fbs).

---

### 2. Auto vs manual and how Kodi finds a game's savestates

- **Kodi 18/19.** One autosave per game. The file is created by the periodic autosave and on stop (`19.5-Matrix RetroPlayer.cpp:181-218`, `ReversiblePlayback.cpp:137` `SetType(AUTO)`). On start it is loaded by path, `GetSavestate(gamePath)`, which opens `ReplaceExtension(gamePath, ".sav")` (`Matrix RetroPlayer.cpp:151-154`).
- **Kodi 20+.**
  - The autosave thread fires every 10 s after a 10 s initial delay (`master RetroPlayerAutoSave.cpp:20,48-60`), and saves once more when the game stops (`RetroPlayer.cpp:237-258`).
  - Within one session the autosave keeps overwriting the same file (`m_autosavePath`). A new session writes a new timestamped file, or reuses the file it resumed from if that was an auto save (`ReversiblePlayback.cpp:228-243,515-518`).
  - Manual saves are created from the in-game OSD "Saves" dialog. Each one is a new timestamped file, and `type` is `Manual` (`ReversiblePlayback.cpp:374`).
- **Lookup.** Games are matched only by game **path**, through the folder derivation:
  - Kodi 20/21: the ROM file name only, so two ROMs with the same name in different folders share a folder.
  - Kodi 22: file name plus CRC of the last 3 path parts.
  - There is no content CRC or hash.
  - The list can also be filtered by `emulator_addon_id` (`SavestateDatabase.cpp:142-151`).
  - On launch `CGameUtils::FillInGameClient` shows the savestate picker (`master RetroPlayer.cpp:101-107`).
- **Mapping for the importer.** `game_file_name` (or the folder name) gives the file name, which is matched against Ambient's library (file name, plus parent folders where available). The Kodi 22 folder CRC can confirm a candidate path.

---

### 3. SRAM / battery saves (the key uncertainty, now resolved)

There are **two mechanisms**.

### 3a. Kodi core stores SRAM itself (main path)

`CGameClientInGameSaves` loads at game start and saves at game stop (`21.2-Omega/GameClient.cpp:316-317,471-472`; same in 18/19/20). It uses the Game API `GetMemory(GAME_MEMORY_SAVE_RAM / GAME_MEMORY_RTC)`. game.libretro maps this 1:1 to `retro_get_memory_data/size(type)` (`game.libretro src/client.cpp:712-716`, `src/memory/LibretroMemory.cpp:59-69`). The enum values are identical: `GAME_MEMORY_SAVE_RAM=0`, `GAME_MEMORY_RTC=1` (`kodi-dev-kit/include/kodi/c-api/addon-instance/game.h:673-678`). The file is the **raw SAVE_RAM bytes**, which is the same content as a RetroArch `.srm`.

| Kodi | SRAM path | RTC path | Citation |
|---|---|---|---|
| 18 Leia – 22.0 rc1 | `userdata/Savestates/InGameSaves/<ROM file name incl. extension>.sav`, e.g. `Pokemon Gold.gbc.sav` | `…/<ROM file name>.rtc` | `21.2-Omega/GameClientInGameSaves.cpp:25-27,49-71`. `GetSavestatesFolder()` = `<profile userdata>/Savestates` (`21.2-Omega profiles/ProfileManager.cpp:695-701`, Matrix:683-689). Leia/Matrix/Nexus are identical. |
| 22 rc2 / master | `userdata/games/<name>_<crc>/savedata.srm` (the **same folder as the savestates**) | `…/savedata.rtc` | `master:xbmc/games/addons/GameClientInGameSaves.cpp:24-26,49-72` ("The names RetroArch uses, so saves can be copied") |

- Standalone games with no file use the add-on id as the name.
- The name is only the ROM **file name**, so on Kodi 18–22rc1 different folders with the same ROM name collide.
- **So the `userdata/Savestates/*.sav` files in the plan are SRAM, not savestates.** They are not FlatBuffers. They are raw bytes, the same thing as `.srm` with a different extension.

### 3b. game.libretro save directory (secondary, core-managed files)

`RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY` returns `<add-on profile>/save`. The add-on profile is the **core add-on's** profile, `special://profile/addon_data/game.libretro.<core>/`, which Kodi passes as `profile_directory` (`master GameClientProperties.cpp:78,183-191`, using `m_parent.Profile()`). The full path is therefore `userdata/addon_data/game.libretro.<core>/save/` (`game.libretro src/libretro/LibretroResources.cpp:78`, `FilesystemDefines.h:25` `"save"`, `LibretroEnvironment.cpp:544-551`). This is identical on the Leia/Matrix/Nexus/Omega/Piers branches.

- Only cores that write their own files use it: memory cards, extra media and similar. Per the comment in `FilesystemDefines.h`: "if the libretro core cannot use the regular memory interface".
- File names are whatever the core picks. This is core-specific and not checked per core, but typical examples are additional PSX memory cards in beetle-psx/pcsx, Dreamcast VMUs in flycast, `PSP/SAVEDATA/` in ppsspp, and DOS saves in dosbox-pure.
- The importer should copy this folder per core as "other saves" and not try to interpret it.

### System/BIOS directory (for completeness)

- **Kodi 19–21** (game.libretro Matrix/Nexus/Omega `LibretroResources.cpp:41`): `<first resource dir>/system`. Resource dirs, in order (`21.2-Omega GameClientProperties.cpp:107-158`):
  1. dependent `resource.games.*` add-ons
  2. `userdata/addon_data/game.libretro.<core>/resources` (only if non-empty)
  3. the install dir `special://home/addons/game.libretro.<core>/resources`
- **Piers/master**: an optional shared folder, the setting `sharesystemdirectory`, default `special://profile/addon_data/game.libretro/resources/system` (`game.libretro src/settings/Settings.cpp:19-23`). Otherwise `userdata/addon_data/game.libretro.<core>/resources/system` (`LibretroResources.cpp:43-76`).

---

### 4. Game sources, images, metadata

- **Sources:** `sources.xml` has a `<games>` section (`MediaSourceSettings.cpp:103,128,157`, the same in Matrix, Omega and master).
- **No game library or scraper** in Kodi 18–22. The Games window is a plain file browser (`CGUIWindowGames : CGUIMediaWindow`). It sets `content="games"` and fills a `CGameInfoTag` from the **file name only** (`SetInfoFromFileName`; title/region parsing in master via `games/library/GameNameParser`, which is new in master and not in the 22.0rc2 tag) (`master games/windows/GUIWindowGames.cpp:269-372`). Nothing is persisted. The only game DB is Kodi 22's `Games1.db` `gameclient` table (§1.2).
- **Thumbnails:** the Games window has **no thumb loader**.
  - `GUIWindowGames` in Omega and master has no `ThumbLoader`, `FindLocalArt` or `SetArt` for files, and `CGUIMediaWindow` only calls `FillInDefaultIcons()` (`21.2-Omega windows/GUIMediaWindow.cpp:936`).
  - The game context menu has only Play / Default emulator / Info / Delete / Rename (`master GUIWindowGames.cpp:204-219`). There is no "Choose thumbnail", so Kodi stores **no user-set game cover** anywhere: not in Textures13.db and not in any DB keyed by ROM path.
  - The only local art lookup in games code is the RetroPlayer **bezel**: item art `bezel` or a local `bezel.png` (`master GameUtils.cpp:488-494`).
  - Textures13.db can contain cached savestate screenshots (URL `image://…<.jpg>?created=…`, `SavestateDatabase.cpp:196-199`) and game add-on icons. Those are not covers.
  - **Result:** the "Kodi-set images via Textures13.db" step in the plan has nothing to import. Same-name `.png/.jpg/.tbn` and `folder.jpg` next to ROMs are not used by Kodi for games, but Ambient may still pick them up from the folder as local covers (this is Ambient's own convention, not Kodi data).
- **GameInfoTag** fields (title, platform, genres, developer, overview, year, ID, region, publisher, format, cartridge type, game client, original title, rating, players, age rating, trailer, tags; `master games/tags/GameInfoTag.h:40-122`) come only from plugins / the JSON-RPC / Python `ListItem`. They are not persisted.

---

### 5. Core mapping (`game.libretro.<x>` → libretro library)

- **Source of the mapping:** each add-on's `addon.xml` has `<extension point="kodi.gameclient">…<libretro_core>NAME_libretro</libretro_core>`, read by Kodi as the `libretro_core` property (`master GameClient.cpp:70`, `GameClientProperties.cpp:82`). The `find_library(NAMES …_libretro)` in each repo's CMakeLists gives the same value.
- **Ambient core id** = the library name without `_libretro`, which matches the ids in `GameSystems.kt`, e.g. `genesis_plus_gx` and `mednafen_psx_hw`.
- **Not available from the backup:** installed add-ons live in `special://home/addons`, not in userdata, so `libretro_core` cannot be read from a userdata backup. A static table is required.
- **Version string:** add-on versions have the form `<upstream core version>.<add-on build>` (4 parts, e.g. `1.63.0.66`). Many cores use `0.0.1.x` placeholders, so the version only shows that a savestate came from a different build. It is not a compatibility guarantee.

| add-on (`game.libretro.`) | libretro lib → Ambient id | add-on version (HEAD) | Ambient has it? |
|---|---|---|---|
| snes9x | snes9x | 1.63.0.66 | yes |
| snes9x2010 | snes9x2010 | 1.52.4.60 | yes |
| snes9x2002 | snes9x2002 | 7.2.0.55 | no |
| bsnes | bsnes | 115.0.0.32 | yes |
| bsnes-hd | bsnes_hd_beta | 10.6.0.20 | no |
| bsnes2014-accuracy / -balanced / -performance | bsnes2014_accuracy / _balanced / _performance | 0.94.0.x | no |
| bsnes-mercury-accuracy / -balanced / -performance | bsnes_mercury_accuracy / _balanced / _performance | 0.94.0.x | no |
| beetle-bsnes | mednafen_snes | | no |
| mgba | mgba | 0.11.0.63 | yes |
| vba-next | vba_next | 1.0.2.54 | no |
| vbam | vbam | 2.2.3.84 | no |
| gpsp | gpsp | | yes |
| gambatte | gambatte | 0.5.0.75 | yes |
| gearboy | gearboy | 3.8.23.50 | no |
| sameboy | sameboy | | yes |
| genplus | **genesis_plus_gx** | 1.7.4.88 | yes |
| genplus-wide | genesis_plus_gx_wide | | no |
| picodrive | picodrive | 2.05.0.65 | yes |
| blastem | blastem | | no |
| fceumm | fceumm | 0.0.1.70 | yes |
| nestopia | nestopia | 2.0.0.71 | yes |
| quicknes | quicknes | 1.0.0.55 | no |
| mesen | mesen | | yes |
| mupen64plus-nx | **mupen64plus_next** | 3.0.0.70 | Ambient uses `mupen64plus_next_gles3`: same core, different build. Savestate compatibility is unverified. |
| mupen64plus (legacy repo) | mupen64plus_next | 2.8.0.24 | as above |
| parallel_n64 / parallext | parallel_n64 | 1.0.0.54 / 0.2.0.22 | yes |
| beetle-psx | **mednafen_psx** | 0.9.44.96 | Ambient has only `mednafen_psx_hw`. Software and HW states are believed to be the same format, but this is unverified. |
| beetle-psx-hw | mednafen_psx_hw | 0.9.44.37 | yes |
| pcsx-rearmed | pcsx_rearmed | 26.0.0.86 | yes |
| swanstation | swanstation | 1.0.0.44 | yes |
| beetle-pce-fast | mednafen_pce_fast | 1.31.0.72 | yes |
| beetle-pce | mednafen_pce | | no |
| beetle-supergrafx | mednafen_supergrafx | | yes |
| beetle-saturn | mednafen_saturn | 1.32.1.67 | yes |
| yabause | yabause | 0.9.15.81 | yes |
| yabasanshiro | yabasanshiro | 3.4.2.22 | yes |
| flycast (and legacy `reicast`) | flycast | 0.1.0.71 | yes |
| desmume / desmume2015 | desmume / desmume2015 | 0.0.1.44 | no |
| melonds | melonds | 0.9.3.53 | No. Ambient has `melondsds`, a different core, so states are not portable. Raw DS SRAM normally is portable (unverified). |
| ppsspp | ppsspp | 2.0.0.40 | yes |
| mame2003_plus (repo name uses an underscore) | mame2003_plus | 0.0.1.113 | no |
| mame2003 / mame2000 / mame2010 / mame2015 / mame2016 / mame | same names (note: the `mame2014` repo ships `mame2015_libretro`) | | no |
| fbneo | fbneo | 1.0.0.114 | no |
| fbalpha2012(-cps1/-cps2/-cps3/-neogeo) | fbalpha2012(_cps1/…) | | no |
| stella | stella | 8.0.0.93 | no (Ambient: stella2014) |
| stella2014 / stella2023 | stella2014 / stella2023 | | stella2014 yes |
| prosystem | prosystem | 1.3.0.52 | yes |
| handy | handy | 0.97.0.51 | yes |
| beetle-lynx | mednafen_lynx | | yes |
| beetle-ngp / race | mednafen_ngp / race | | yes |
| beetle-wswan **and** beetle-cygne | mednafen_wswan (both) | | yes |
| beetle-vb | mednafen_vb | | yes |
| dosbox / dosbox-core / dosbox-pure | dosbox / dosbox_core / dosbox_pure | 4494.0.0.37 / … / 1.0.0.47 | no |
| scummvm | scummvm | 2026.4.1.55 | no |
| vice / vice_x64 | vice_x64 | | yes |
| vice_x64sc, vice_x128, vice_xvic, vice_xplus4, vice_xpet, vice_xcbm2, vice_xcbm5x0, vice_xscpu64 | same | | yes |
| others: a5200, virtualjaguar, opera, o2em, vecx, freeintv, gearcoleco, pokemini, prboom, tyrquake, dolphin, cemu | same name | | yes |
| lrps2 | **pcsx2** (Ambient: armsx2, a different core) | | no |
| meowpc98 → nekop2, xmil → x1, galaxy → galaksija, nx → nxengine, uae → puae, uae2021 → puae2021, smsplus-gx → smsplus, supafaust → mednafen_supafaust, ep128emu → ep128emu_core, vram-test → testsw_vram | | | no |

The full list of 174 rows is in dem Anhang am Ende dieser Datei (`addon|lib|libretro_core tag|version|savestate_features`).

---

### 6. Music DB (`MyMusicNN.db`), compact

**Schema version:** `CMusicDatabase::GetSchemaVersion()`; minimum upgradable version is 32.

| Kodi | File |
|---|---|
| 18 | MyMusic72 |
| 19 Matrix | MyMusic82 |
| 20 Nexus | MyMusic82 (unchanged) |
| 21 Omega | MyMusic83 (adds `song.strVideoURL`, `UpdateTables` `version < 83`) |
| 22 Piers rc2 | MyMusic84 (no table DDL change found in `UpdateTables`, so probably views only) |
| master | MyMusic85 (`AUTOINCREMENT` on artist/album/song/genre/role/source PKs, `master MusicDatabase.cpp:9438-9442,9462-9465`) |

**Tables** (Omega `CreateTables`):
- `artist(idArtist, strArtist, strMusicBrainzArtistID, strSortName, strType, strGender, strDisambiguation, strBorn, strFormed, strGenres, strMoods, strStyles, strInstruments, strBiography, strDied, strDisbanded, strYearsActive, strImage, lastScraped, bScrapedMBID, idInfoSetting, dateAdded, dateNew, dateModified)`. Row `idArtist=1` is the placeholder "[Missing Tag]" artist (`BLANKARTIST_ID`).
- `album(idAlbum, strAlbum, strMusicBrainzAlbumID, strReleaseGroupMBID, strArtistDisp, strArtistSort, strGenres, strReleaseDate, strOrigReleaseDate, bBoxedSet, bCompilation, strMoods, strStyles, strThemes, strReview, strImage, strLabel, strType, strReleaseStatus, fRating, iVotes, iUserrating, lastScraped, bScrapedMBID, strReleaseType, iDiscTotal, iAlbumDuration, idInfoSetting, dateAdded, dateNew, dateModified)`
- `song(idSong, idAlbum, idPath, strArtistDisp, strArtistSort, strGenres, strTitle, iTrack, iDuration, strReleaseDate, strOrigReleaseDate, strDiscSubtitle, strFileName, strMusicBrainzTrackID, iTimesPlayed, iStartOffset, iEndOffset, lastplayed, rating, votes, userrating, comment, mood, iBPM, iBitRate, iSampleRate, iChannels, [strVideoURL 83+], strReplayGain, dateAdded, dateNew, dateModified)`
- `album_artist(idArtist, idAlbum, iOrder, strArtist)`
- `song_artist(idArtist, idSong, idRole, iOrder, strArtist)`
- `role(idRole, strRole)`, where 1 = 'Artist'. Other roles (Composer, Conductor, …) are added from tags.
- `genre(idGenre, strGenre)`, `song_genre(idGenre, idSong, iOrder)`
- `path(idPath, strPath, strHash)`
- `source(idSource, strName, strMultipath)`, `source_path`, `album_source`
- `discography(idArtist, strAlbum, strYear, strReleaseGroupMBID)`
- `art(art_id, media_id, media_type, type, url)`
- `infosetting`, `versiontagscan`, `removed_link`, `audiobook`

**File path** = `path.strPath || song.strFileName`. `strPath` ends with a separator, and `songview` joins song→path (Omega `MusicDatabase.cpp:423-466`). Cue-sheet tracks share one file and are distinguished by `iStartOffset` / `iEndOffset`.

**Play data:**
- `song.iTimesPlayed`; `song.lastplayed` as `YYYY-MM-DD HH:MM:SS`
- `song.rating` (float 0–10, from tags or scraper), `song.userrating` (int 0–10), `album.iUserrating` / `fRating`

**Art:** `art.media_type` ∈ {artist, album, song}, and `type` is a free string.
- Common types: `thumb` and `fanart` (artist and album), plus local or scraped extra types such as clearlogo, banner, clearart, landscape, discart, back, spine. These are governed by the `musiclibrary.artistartwhitelist` / `albumartwhitelist` settings, whose defaults are empty.
- Embedded art is stored as `image://music@<url-encoded file path>/` (`IMAGE_FILES::URLFromFile(path, "music")`, `master music/MusicThumbLoader.cpp:129`). To resolve these, Ambient must read the tags itself or look up the URL in Textures13.db.

**MBIDs:**
- `artist.strMusicBrainzArtistID`
- `album.strMusicBrainzAlbumID` (release) and `strReleaseGroupMBID`
- `song.strMusicBrainzTrackID` (the MUSICBRAINZ_TRACKID tag, i.e. the recording id; unverified)
- `discography.strReleaseGroupMBID`

---

### Corrections to the plan (11.4 / 11.5)

1. **"`userdata/Savestates/*.sav` + `*.jpg` (Kodi 19+)" is wrong.**
   - `userdata/Savestates/InGameSaves/<rom file>.sav` / `.rtc` is **SRAM** (raw bytes) on Kodi 18–22rc1.
   - Real savestates (FlatBuffers) live in three places:
     - 18/19: next to the ROM as `<rom basename>.sav`, with no jpg and one autosave only.
     - 20/21/22rc1: in `special://home/saves/<rom file>/<yyyyMMdd_hhmmss>.sav|.jpg`, **outside userdata**.
     - 22rc2/master: in `userdata/games/<rom file>_<crc32>/<ts>.sav|.jpg`.
   - Savestates exist since **Kodi 18**. The jpg and multiple slots exist since **Kodi 20**.
2. **"Metadata (ROM-Pfad …)" is wrong.** The savestate stores only `game_file_name`, the file name without folders. Matching must use the file name, plus the folder name or CRC (Kodi 22) or the ROM folder (18/19).
3. **"Client-Version" holds the add-on version** (`1.63.0.66`), not the libretro core version. There is no libretro core id in the file either: it must be derived from `emulator_addon_id` through the static table in §5.
4. **The FlatBuffers assumption is confirmed** (identifier `SAV_`, schema v1/v3/v6). The memory blob is raw `retro_serialize` output with no compression in practice.
   - Kodi requires the exact `retro_serialize_size`, so Ambient's "load may fail safely" rule is right.
   - Also skip files with `memory_data_compression != 0`.
5. **The label for "Kodi: <Label/Datum>"** needs care:
   - v1 `label` is already a localized date.
   - From v3 on, `label` is usually empty, and `type` (Auto/Manual) plus `created` (ISO-8601 UTC) should be used instead.
   - Import Auto saves as well, but mark them. Ambient has an AUTO kind; consider mapping Kodi's newest autosave to it, or import every Kodi state as MANUAL.
6. **The preview image** exists only from Kodi 20. On v3+ a fallback can be decoded from `video_data` + `pixel_format` / `video_width` / `video_height` / `rotation_ccw`.
7. **SRAM is not "presumably under `userdata/addon_data/game.libretro.<core>/`".**
   - The primary SRAM is written by Kodi core: `userdata/Savestates/InGameSaves/<rom file incl. ext>.sav`, or `userdata/games/<name>_<crc>/savedata.srm` on Kodi 22rc2+. Its content is the same raw bytes as a RetroArch `.srm`, so it can be copied 1:1 to `GameStorage.sramFile` (`saves/<saveKey>.srm`).
   - It is not per-core, so there is no core in the path.
   - `addon_data/game.libretro.<core>/save/` exists only for core-managed extra files (memory cards, VMUs, PSP SAVEDATA). Copy it as opaque data per core, or skip it.
8. **"Bilder … in Kodi gesetzte Bilder (`Textures13.db` → `Thumbnails/`, über den ROM-Pfad)" is wrong.** Kodi has no way to set a game thumbnail, and the Games window does not load local art either. Nothing comes from Kodi. Local `<rom>.png/.jpg` / `folder.jpg` remain an Ambient-side heuristic.
9. **"Metadaten gibt es in Kodi nicht" is correct for 18–21.** Kodi 22 adds `Games1.db` `gameclient(path, gameClient)`, the per-file or per-folder default emulator, which is useful for picking the core and for SRAM attribution.
10. **Core map examples:**
    - `genplus` → `genesis_plus_gx` and `beetle-psx` → `mednafen_psx` are correct, but Ambient only ships `mednafen_psx_hw`.
    - `mupen64plus-nx` → `mupen64plus_next`, but Ambient's id is `mupen64plus_next_gles3`. "Same libretro core id" will not match literally, so equivalence groups are needed.
    - Watch out: `mame2003_plus` uses an underscore; `beetle-cygne` and `beetle-wswan` share one lib; `reicast` and `flycast` share one lib; `mame2014` ships the mame2015 lib.
11. **11.4: "Pfadzuordnung wie bei Video" is OK.** The song path is `path.strPath + song.strFileName`. Schema versions: 82 (19/20), 83 (21), 84 (22), 85 (master). Embedded art URLs use `image://music@…`.
12. **Backup scope.** A pure `userdata/` copy misses the Kodi 20/21 savestates (`.kodi/saves/`), the Kodi 18/19 savestates (in ROM folders), and the installed add-on manifests. The wizard should ask for the Kodi home folder, or explain what is missing.

### Unverified

- kodi.wiki pages (Games, Game_add-ons, Savestates, Databases/MyMusic, Music_library): HTTP 403, not read.
- Whether the `created` value is exactly UTC in v3+. `SetCreated(createdUTC)` calls `GetAsW3CDateTime(true)`, which converts to UTC again, so there may be a timezone-offset double conversion. Prefer the file name timestamp, or treat it as approximate.
- Per-core contents of `addon_data/game.libretro.<core>/save/` (file names for beetle-psx memory cards, flycast VMUs, ppsspp, dosbox-pure).
- Savestate compatibility between `mednafen_psx` and `mednafen_psx_hw`, and between `mupen64plus_next` and `mupen64plus_next_gles3`.
- Whether `userdata/Database/Addons33.db` stores enough add-on metadata (version, or `libretro_core`) to replace the static table.
- What music schema v84 changed (no DDL found). Whether `strMusicBrainzTrackID` holds the recording MBID or the release-track MBID.
- Kodi 22 final release: the rc2 layout was assumed to ship.

---

# Anhang: game.libretro.* → libretro-Core (alle 174 Add-ons)

Spalten: `addon|lib|libretro_core tag|version|savestate_features`, aus `CMakeLists.txt` und `addon.xml.in` der kodi-game-Repos (HEAD, 2026-12).

```
game.libretro.2048|2048_libretro|2048_libretro|"1.0.0.157"|serialized
game.libretro.3dengine|3dengine_libretro|3dengine_libretro|"1.0.0.33"|null
DIFF game.libretro.4do lib=4do_libretro xml=
game.libretro.4do|4do_libretro||"1.3.2.13"|
game.libretro.81|81_libretro|81_libretro|"1.0.0.37"|serialized
game.libretro.a5200|a5200_libretro|a5200_libretro|"2.0.2.28"|deterministic
game.libretro.atari800|atari800_libretro|atari800_libretro|"7.0.0.51"|null
game.libretro.azahar|azahar_libretro|azahar_libretro|"2127.0.1.1"|basic
game.libretro.beetle-bsnes|mednafen_snes_libretro|mednafen_snes_libretro|"0.9.26.41"|serialized
DIFF game.libretro.beetle-cygne lib=mednafen_wswan_libretro xml=
game.libretro.beetle-cygne|mednafen_wswan_libretro||"0.9.35.5"|
game.libretro.beetle-gba|mednafen_gba_libretro|mednafen_gba_libretro|"0.9.36.40"|
game.libretro.beetle-lynx|mednafen_lynx_libretro|mednafen_lynx_libretro|"1.24.0.63"|
game.libretro.beetle-ngp|mednafen_ngp_libretro|mednafen_ngp_libretro|"1.29.0.49"|deterministic
game.libretro.beetle-pce|mednafen_pce_libretro|mednafen_pce_libretro|"1.29.0.41"|deterministic
game.libretro.beetle-pce-fast|mednafen_pce_fast_libretro|mednafen_pce_fast_libretro|"1.31.0.72"|deterministic
game.libretro.beetle-pcfx|mednafen_pcfx_libretro|mednafen_pcfx_libretro|"0.9.36.50"|
game.libretro.beetle-psx|mednafen_psx_libretro|mednafen_psx_libretro|"0.9.44.96"|deterministic
game.libretro.beetle-psx-hw|mednafen_psx_hw_libretro|mednafen_psx_hw_libretro|"0.9.44.37"|deterministic
game.libretro.beetle-saturn|mednafen_saturn_libretro|mednafen_saturn_libretro|"1.32.1.67"|deterministic
game.libretro.beetle-supergrafx|mednafen_supergrafx_libretro|mednafen_supergrafx_libretro|"1.29.0.54"|deterministic
game.libretro.beetle-vb|mednafen_vb_libretro|mednafen_vb_libretro|"1.31.0.50"|
game.libretro.beetle-wswan|mednafen_wswan_libretro|mednafen_wswan_libretro|"0.9.35.57"|deterministic
game.libretro.bk|bk_libretro|bk_libretro|"1.0.0.39"|
game.libretro.blastem|blastem_libretro|blastem_libretro|"1.0.1.45"|serialized
game.libretro.bluemsx|bluemsx_libretro|bluemsx_libretro|"0.0.1.60"|serialized
game.libretro.bnes|bnes_libretro|bnes_libretro|"0.83.0.38"|serialized
game.libretro.boom3|boom3_libretro|boom3_libretro|"1.5.0.41"|basic
game.libretro.bsnes2014-accuracy|bsnes2014_accuracy_libretro|bsnes2014_accuracy_libretro|"0.94.0.30"|serialized
game.libretro.bsnes2014-balanced|bsnes2014_balanced_libretro|bsnes2014_balanced_libretro|"0.94.0.29"|serialized
game.libretro.bsnes2014-performance|bsnes2014_performance_libretro|bsnes2014_performance_libretro|"0.94.0.30"|serialized
game.libretro.bsnes|bsnes_libretro|bsnes_libretro|"115.0.0.32"|serialized
game.libretro.bsnes-hd|bsnes_hd_beta_libretro|bsnes_hd_beta_libretro|"10.6.0.20"|serialized
game.libretro.bsnes-mercury-accuracy|bsnes_mercury_accuracy_libretro|bsnes_mercury_accuracy_libretro|"0.94.0.43"|serialized
game.libretro.bsnes-mercury-balanced|bsnes_mercury_balanced_libretro|bsnes_mercury_balanced_libretro|"0.94.0.45"|serialized
game.libretro.bsnes-mercury-performance|bsnes_mercury_performance_libretro|bsnes_mercury_performance_libretro|"0.94.0.45"|serialized
game.libretro.cannonball|cannonball_libretro|cannonball_libretro|"0.191.0.45"|null
game.libretro.cap32|cap32_libretro|cap32_libretro|"4.5.4.56"|serialized
game.libretro.cemu|cemu_libretro|cemu_libretro|"2.6.0.4"|null
game.libretro.chailove|chailove_libretro|chailove_libretro|"1.3.0.33"|serialized
game.libretro.craft|craft_libretro|craft_libretro|"1.0.0.32"|null
game.libretro.crocods|crocods_libretro|crocods_libretro|"0.1.0.37"|serialized
game.libretro.daphne|daphne_libretro|daphne_libretro|"0.0.1.29"|null
game.libretro.desmume2015|desmume2015_libretro|desmume2015_libretro|"0.0.1.36"|serialized
game.libretro.desmume|desmume_libretro|desmume_libretro|"0.0.1.44"|serialized
game.libretro.dinothawr|dinothawr_libretro|dinothawr_libretro|"1.0.0.51"|null
game.libretro.dolphin|dolphin_libretro|dolphin_libretro|"2609.0.0.42"|basic
game.libretro.dosbox|dosbox_libretro|dosbox_libretro|"4494.0.0.37"|basic
DIFF game.libretro.dosbox-core lib=dosbox_core_libretro xml=
game.libretro.dosbox-core|dosbox_core_libretro||"4482.0.0.20"|
game.libretro.dosbox-pure|dosbox_pure_libretro|dosbox_pure_libretro|"1.0.0.47"|serialized
game.libretro.easyrpg|easyrpg_libretro|easyrpg_libretro|"0.8.1.3"|null
game.libretro.ecwolf|ecwolf_libretro|ecwolf_libretro|"0.01.0.45"|basic
game.libretro.ep128emu|ep128emu_core_libretro|ep128emu_core_libretro|"1.2.13.32"|serialized
game.libretro.fbalpha2012|fbalpha2012_libretro|fbalpha2012_libretro|"0.2.97.43"|serialized
game.libretro.fbalpha2012-cps1|fbalpha2012_cps1_libretro|fbalpha2012_cps1_libretro|"0.2.97.34"|serialized
game.libretro.fbalpha2012-cps2|fbalpha2012_cps2_libretro|fbalpha2012_cps2_libretro|"0.2.97.34"|serialized
game.libretro.fbalpha2012-cps3|fbalpha2012_cps3_libretro|fbalpha2012_cps3_libretro|"0.2.97.29"|serialized
game.libretro.fbalpha2012-neogeo|fbalpha2012_neogeo_libretro|fbalpha2012_neogeo_libretro|"0.2.97.29"|serialized
DIFF game.libretro.fbalpha lib=fbalpha_libretro xml=
game.libretro.fbalpha|fbalpha_libretro||"0.2.97.18"|
game.libretro.fbneo|fbneo_libretro|fbneo_libretro|"1.0.0.114"|deterministic
game.libretro.fceumm|fceumm_libretro|fceumm_libretro|"0.0.1.70"|deterministic
game.libretro.flycast|flycast_libretro|flycast_libretro|"0.1.0.71"|serialized
game.libretro.fmsx|fmsx_libretro|fmsx_libretro|"6.0.0.52"|
game.libretro.freechaf|freechaf_libretro|freechaf_libretro|"1.0.0.38"|
game.libretro.freeintv|freeintv_libretro|freeintv_libretro|"1.2.0.43"|
game.libretro.frodo|frodo_libretro|frodo_libretro|"0.0.1.39"|
DIFF game.libretro.fsuae lib=fsuae_libretro xml=
game.libretro.fsuae|fsuae_libretro||"0.0.1.7"|
game.libretro.fuse|fuse_libretro|fuse_libretro|"1.6.0.50"|
game.libretro.galaxy|galaksija_libretro|galaksija_libretro|"0.1.0.21"|
game.libretro.gambatte|gambatte_libretro|gambatte_libretro|"0.5.0.75"|deterministic
game.libretro.gearboy|gearboy_libretro|gearboy_libretro|"3.8.23.50"|deterministic
game.libretro.gearcoleco|gearcoleco_libretro|gearcoleco_libretro|"1.8.2.49"|deterministic
game.libretro.gearsystem|gearsystem_libretro|gearsystem_libretro|"3.9.27.42"|deterministic
game.libretro.genplus|genesis_plus_gx_libretro|genesis_plus_gx_libretro|"1.7.4.88"|deterministic
game.libretro.genplus-wide|genesis_plus_gx_wide_libretro|genesis_plus_gx_wide_libretro|"1.7.4.39"|deterministic
game.libretro.gme|gme_libretro|gme_libretro|"0.6.1.12"|
game.libretro.gong|gong_libretro|gong_libretro|"1.0.0.29"|serialized
game.libretro.gpsp|gpsp_libretro|gpsp_libretro|"1.1.0.60"|deterministic
game.libretro.gw|gw_libretro|gw_libretro|"1.6.3.40"|
game.libretro.handy|handy_libretro|handy_libretro|"0.97.0.51"|serialized
game.libretro.hatari|hatari_libretro|hatari_libretro|"2.6.1.52"|
DIFF game.libretro.hbmame lib=hbmame_libretro xml=
game.libretro.hbmame|hbmame_libretro||"0.220.0.22"|
game.libretro.jumpnbump|jumpnbump_libretro|jumpnbump_libretro|"0.1.0.18"|
game.libretro.lrps2|pcsx2_libretro|pcsx2_libretro|"2.0.0.24"|basic
game.libretro.lutro|lutro_libretro|lutro_libretro|"0.0.1.49"|serialized
game.libretro.mame2000|mame2000_libretro|mame2000_libretro|"0.37.0.49"|basic
game.libretro.mame2003|mame2003_libretro|mame2003_libretro|"0.78.0.74"|basic
game.libretro.mame2003_midway|mame2003_midway_libretro|mame2003_midway_libretro|"0.78.0.33"|basic
game.libretro.mame2003_plus|mame2003_plus_libretro|mame2003_plus_libretro|"0.0.1.113"|basic
game.libretro.mame2010|mame2010_libretro|mame2010_libretro|"0.139.0.40"|null
DIFF game.libretro.mame2014 lib=mame2015_libretro xml=
game.libretro.mame2014|mame2015_libretro||"0.160.0.2"|
DIFF game.libretro.mame2015 lib=mame2015_libretro xml=
game.libretro.mame2015|mame2015_libretro||"0.160.0.32"|
DIFF game.libretro.mame2016 lib=mame2016_libretro xml=
game.libretro.mame2016|mame2016_libretro||"0.174.0.31"|
DIFF game.libretro.mame lib=mame_libretro xml=
game.libretro.mame|mame_libretro||"0.272.0.26"|
game.libretro.melonds|melonds_libretro|melonds_libretro|"0.9.3.53"|
game.libretro.meowpc98|nekop2_libretro|nekop2_libretro|"0.86.0.33"|serialized
game.libretro.mesen|mesen_libretro|mesen_libretro|"0.9.9.48"|deterministic
game.libretro.mesen-s|mesen-s_libretro|mesen-s_libretro|"0.4.0.28"|
game.libretro.meteor|meteor_libretro|meteor_libretro|"1.4.0.35"|
game.libretro.mgba|mgba_libretro|mgba_libretro|"0.11.0.63"|deterministic
game.libretro.minivmac|minivmac_libretro|minivmac_libretro|"0.0.1.20"|
DIFF game.libretro.moonlight lib=moonlight_libretro xml=
game.libretro.moonlight|moonlight_libretro||"1.0.3.9"|
game.libretro.mrboom|mrboom_libretro|mrboom_libretro|"5.5.0.170"|deterministic
game.libretro.mu|mu_libretro|mu_libretro|"1.3.3.43"|
DIFF game.libretro.mupen64plus lib=mupen64plus_next_libretro xml=
game.libretro.mupen64plus|mupen64plus_next_libretro||"2.8.0.24"|
game.libretro.mupen64plus-nx|mupen64plus_next_libretro|mupen64plus_next_libretro|"3.0.0.70"|serialized
game.libretro.neocd|neocd_libretro|neocd_libretro|"2022.0.0.35"|
game.libretro.nestopia|nestopia_libretro|nestopia_libretro|"2.0.0.71"|deterministic
game.libretro.nx|nxengine_libretro|nxengine_libretro|"1.0.0.50"|
game.libretro.o2em|o2em_libretro|o2em_libretro|"1.18.0.59"|basic
game.libretro.oberon|oberon_libretro|oberon_libretro|"2016.1.0.30"|
game.libretro.onscripter|onscripter_libretro|onscripter_libretro|"0.3.0.8"|
game.libretro.openlara|openlara_libretro|openlara_libretro|"1.0.0.29"|
game.libretro.opera|opera_libretro|opera_libretro|"1.0.0.65"|basic
game.libretro.parallel_n64|parallel_n64_libretro|parallel_n64_libretro|"1.0.0.54"|serialized
game.libretro.parallext|parallel_n64_libretro|parallel_n64_libretro|"0.2.0.22"|serialized
game.libretro.pcem|pcem_libretro|pcem_libretro|"12.0.0.28"|
game.libretro.pcsx-rearmed|pcsx_rearmed_libretro|pcsx_rearmed_libretro|"26.0.0.86"|deterministic
game.libretro.picodrive|picodrive_libretro|picodrive_libretro|"2.05.0.65"|deterministic
game.libretro.pocketcdg|pocketcdg_libretro|pocketcdg_libretro|"0.0.1.40"|
game.libretro.pokemini|pokemini_libretro|pokemini_libretro|"0.60.0.51"|deterministic
game.libretro.potator|potator_libretro|potator_libretro|"1.0.5.31"|deterministic
game.libretro.ppsspp|ppsspp_libretro|ppsspp_libretro|"2.0.0.40"|serialized
game.libretro.prboom|prboom_libretro|prboom_libretro|"2.5.0.66"|basic
game.libretro.prosystem|prosystem_libretro|prosystem_libretro|"1.3.0.52"|serialized
game.libretro.px68k|px68k_libretro|px68k_libretro|"0.15.0.45"|
game.libretro.quasi88|quasi88_libretro|quasi88_libretro|"0.6.4.46"|deterministic
game.libretro.quicknes|quicknes_libretro|quicknes_libretro|"1.0.0.55"|deterministic
game.libretro.race|race_libretro|race_libretro|"2.16.0.41"|serialized
game.libretro.redbook|redbook_libretro|redbook_libretro|"1.0.0.16"|
DIFF game.libretro.reicast lib=flycast_libretro xml=
game.libretro.reicast|flycast_libretro||"0.1.0.22"|
game.libretro.reminiscence|reminiscence_libretro|reminiscence_libretro|"0.3.6.34"|serialized
game.libretro.remotejoy|remotejoy_libretro|remotejoy_libretro|"1.0.0.33"|
game.libretro.retro8|retro8_libretro|retro8_libretro|"0.1.0.34"|
game.libretro.rpcs3|rpcs3_libretro|rpcs3_libretro|"0.0.43.1"|null
game.libretro.sameboy|sameboy_libretro|sameboy_libretro|"0.15.4.54"|
game.libretro.same_cdi|same_cdi_libretro|same_cdi_libretro|"0.287.0.22"|deterministic
game.libretro.scummvm|scummvm_libretro|scummvm_libretro|"2026.4.1.55"|null
game.libretro.smsplus-gx|smsplus_libretro|smsplus_libretro|"1.8.0.44"|
game.libretro.snes9x2002|snes9x2002_libretro|snes9x2002_libretro|"7.2.0.55"|deterministic
game.libretro.snes9x2010|snes9x2010_libretro|snes9x2010_libretro|"1.52.4.60"|deterministic
game.libretro.snes9x|snes9x_libretro|snes9x_libretro|"1.63.0.66"|deterministic
game.libretro.stella2014|stella2014_libretro|stella2014_libretro|"3.9.3.6"|deterministic
game.libretro.stella2023|stella2023_libretro|stella2023_libretro|"7.0.0.6"|deterministic
game.libretro.stella|stella_libretro|stella_libretro|"8.0.0.93"|deterministic
game.libretro.supafaust|mednafen_supafaust_libretro|mednafen_supafaust_libretro|"1.29.0.47"|deterministic
game.libretro.swanstation|swanstation_libretro|swanstation_libretro|"1.0.0.44"|basic
game.libretro.tgbdual|tgbdual_libretro|tgbdual_libretro|"0.8.3.48"|deterministic
game.libretro.theodore|theodore_libretro|theodore_libretro|"0.0.1.49"|serialized
game.libretro.thepowdertoy|thepowdertoy_libretro|thepowdertoy_libretro|"92.5.336.40"|serialized
game.libretro.tyrquake|tyrquake_libretro|tyrquake_libretro|"0.62.0.63"|
game.libretro.uae2021|puae2021_libretro|puae2021_libretro|"2.6.1.15"|serialized
game.libretro.uae4arm|uae4arm_libretro|uae4arm_libretro|"0.5.0.13"|serialized
game.libretro.uae|puae_libretro|puae_libretro|"5.3.1.107"|serialized
game.libretro.uzem|uzem_libretro|uzem_libretro|"2.0.0.41"|basic
game.libretro.vbam|vbam_libretro|vbam_libretro|"2.2.3.84"|deterministic
game.libretro.vba-next|vba_next_libretro|vba_next_libretro|"1.0.2.54"|deterministic
game.libretro.vecx|vecx_libretro|vecx_libretro|"1.2.0.55"|serialized
game.libretro.vemulator|vemulator_libretro|vemulator_libretro|"0.1.0.30"|
DIFF game.libretro.vice lib=vice_x64_libretro xml=
game.libretro.vice|vice_x64_libretro||"3.8.0.8"|
game.libretro.vice_x128|vice_x128_libretro|vice_x128_libretro|"3.10.0.44"|serialized
game.libretro.vice_x64|vice_x64_libretro|vice_x64_libretro|"3.10.0.82"|serialized
game.libretro.vice_x64dtv|vice_x64dtv_libretro|vice_x64dtv_libretro|"3.10.0.45"|serialized
game.libretro.vice_x64sc|vice_x64sc_libretro|vice_x64sc_libretro|"3.10.0.44"|serialized
game.libretro.vice_xcbm2|vice_xcbm2_libretro|vice_xcbm2_libretro|"3.10.0.48"|serialized
game.libretro.vice_xcbm5x0|vice_xcbm5x0_libretro|vice_xcbm5x0_libretro|"3.10.0.48"|serialized
game.libretro.vice_xpet|vice_xpet_libretro|vice_xpet_libretro|"3.10.0.48"|serialized
game.libretro.vice_xplus4|vice_xplus4_libretro|vice_xplus4_libretro|"3.10.0.49"|serialized
game.libretro.vice_xscpu64|vice_xscpu64_libretro|vice_xscpu64_libretro|"3.10.0.45"|serialized
game.libretro.vice_xvic|vice_xvic_libretro|vice_xvic_libretro|"3.10.0.48"|serialized
game.libretro.virtualjaguar|virtualjaguar_libretro|virtualjaguar_libretro|"3.15.0.63"|deterministic
DIFF game.libretro.vram-test lib=testsw_vram_libretro xml=
game.libretro.vram-test|testsw_vram_libretro||"1.0.0.1"|
game.libretro.xmil|x1_libretro|x1_libretro|"0.60.0.48"|
game.libretro.xrick|xrick_libretro|xrick_libretro|"0.21212.0.56"|
game.libretro.yabasanshiro|yabasanshiro_libretro|yabasanshiro_libretro|"3.4.2.22"|basic
game.libretro.yabause|yabause_libretro|yabause_libretro|"0.9.15.81"|basic
```
