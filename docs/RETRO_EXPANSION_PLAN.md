# Retro-Ausbau: neue Systeme und beste Cores

Stand 2026-12-17. Ziel (Vorgabe): die wichtigsten fehlenden Systeme mit ihren besten Cores,
dazu die optionalen; **jeder Core in allen drei öffentlichen Profilen** (baseline, optimized,
optimized-a57) und **Ambient-optimiert** wie die bestehenden Cores: pro Core Deep Audit der
Frontend-/Hotpaths, exakte Patches in `scripts/core_hotpath_remaining.py` (`PATCHES`) mit
bitgenauen Tests (`scripts/test_core_<core>_*.py`), Eintrag in `AUDITED` + `requirements()`
(`scripts/core_acceleration_audit.py`), keine visuellen Regressionen.

Die Katalog-Policy (`scripts/check_core_policy.sh`, `test_core_build_policy.py`) nimmt einen
Core erst an, wenn Rezept, App-Registrierung (`GameSystems`), Audit-Vertrag und mindestens ein
geprüfter Hotpath-Patch vorliegen. Deshalb erfolgt der Ausbau **in Etappen**; jede Etappe bringt
ihre Cores vollständig (Rezept, Optimierung, Tests, App-Integration, CI-Build in allen Profilen).

## Etappen und Stand

| Etappe | Cores | Stand |
|---|---|---|
| 1 Arcade, DOS, Amiga, Atari 2600 | `fbneo`, `mame2003_plus`, `dosbox_pure`, `puae`, `stella` | umgesetzt |
| 2 Heimcomputer | `hatari`, `atari800`, `fmsx`, `fuse`, `cap32` | umgesetzt |
| 3 Japanische Rechner, PC-FX | `np2kai`, `px68k`, `quasi88`, `mednafen_pcfx` | umgesetzt |
| 4 Neo Geo, 3DS | `geolith`, `neocd`, `citra` | umgesetzt; `supermodel` entfällt (s. u.) |
| 5a Fantasy-Konsolen | `tic80`, `retro8`, `wasm4` | umgesetzt |
| 5b Engines | `ecwolf`, `nxengine`, `vitaquake2_rogue`, `vitaquake2_xatrix`, `vitaquake2_zaero`, `scummvm` | umgesetzt; ScummVM mit dokumentierter `-O1`-Ausnahme (s. u.) |
| 6 Breitbild-Varianten | `bsnes_hd_beta`, `genesis_plus_gx_wide` | umgesetzt |
| 7 Spiele-Engines | `openlara`, `vitaquake3`, `cannonball`, `reminiscence`, `xrick`, `mrboom` | umgesetzt; `easyrpg`, `boom3`, `eduke32` offen (s. u.) |

Jeder umgesetzte Core hat: Katalogrezept, `AUDITED` + `requirements()`, mindestens einen
Ambient-Hotpath in `PATCHES` mit bitgenauem Host-Test (`scripts/test_core_*`), App-Registrierung
und Builds in baseline, optimized und optimized-a57 (Validierung über `cores.yml`-Läufe).

### Nicht aufgenommen

- **Exotische Rechner/Konsolen** (Entscheidung): bleiben außen vor; nur Spiele-Engines wurden
  nach Etappe 6 ergänzt.
- **EasyRPG (RPG Maker 2000/2003)**: CMake-Build braucht liblcf, libpng, fmt und pixman (pixman
  baut mit Meson) sowie für Musik libogg/libvorbis bzw. mpg123 – im NDK ist davon nur zlib
  vorhanden. Erfordert eine gepinnte Abhängigkeitskette wie bei ARMSX2; noch nicht umgesetzt.
- **boom3 (Doom 3)**: Upstream baut Android nur über `neo/Makefile` (`platform=android-*`), es gibt
  kein `jni/Android.mk` und kein CMake; die Pipeline kennt nur `ndk` und `cmake`. Erfordert eine
  neue Build-Art `make` mit Audit-Unterstützung; noch nicht umgesetzt.
- **eduke32 (Duke Nukem 3D)**: Der libretro-Port liegt nur auf voidpoint.io bzw. git.libretro.com
  (nicht auf GitHub, nicht in libretro-super); beide Hosts sind aus der Arbeitsumgebung nicht
  erreichbar, ohne Quelle gibt es weder Audit noch Ambient-Patch.

- **Supermodel (Model 3)**: `jni/Android.mk` bindet ein im gepinnten Stand fehlendes
  `Makefile.common` ein; ein Android-Build ist ohne eigenes Rezept nicht möglich.

## Entscheidungen

- MSX: **fMSX** (`libretro/fmsx-libretro`) statt blueMSX. blueMSX braucht den kompletten
  `Machines`/`Databases`-Ordner (enthält urheberrechtlich geschützte ROMs, nicht verteilbar),
  den die Firmware-Verwaltung nicht abbilden kann; fMSX braucht einzelne BIOS-Dateien.
- Core-IDs bleiben `[a-z0-9_]`: die Quake-II-Missionspakete heißen `vitaquake2_rogue` usw.;
  der Buildbot-Name (`vitaquake2-rogue`) steht in `GameCore.buildbotId`. Welcher vitaQuake-II-Core
  startet, entscheidet das Spielverzeichnis (`GameCore.contentRoots`: baseq2, rogue, xatrix,
  zaero); Missionspakete brauchen `baseq2` daneben. Ein Ordner `rogue` gilt nur innerhalb eines
  Quake-II-Ordners als Quake II (sonst Quake-Missionspaket 2).
- Wolfenstein 3D (ECWolf): Spieleintrag ist `GAMEMAPS.*`, die übrigen Datendateien werden
  gruppiert; `ecwolf.pk3` ist im Core eingebaut. Cave Story (NXEngine): `Doukutsu.exe` wird am
  Namen erkannt (andere `.exe` nie), `data/` wird mitkopiert, Spielstände im Save-Verzeichnis.
- TIC-80 kommt aus `nesbox/TIC-80` am Stand des libretro-Submoduls (das libretro-Repo enthält
  nur den Submodul-Verweis); in ThinLTO-Profilen ersetzt ThinLTO das upstream erzwungene Voll-LTO.
- CMake-Rezepte dürfen ein Quellunterverzeichnis (`jni`) haben (WASM-4: `runtimes/native`).
- Firmware in Unterordnern des System-Verzeichnisses (NeoCD `neocd/`, FBNeo `fbneo/`,
  NP2kai `np2kai/`, PX68k `keropi/`, QUASI88 `quasi88/`) braucht Ordner-Unterstützung in `GameBios`.
- Arcade-ROMs (FBNeo, MAME 2003-Plus) und DOSBox-Pure-Zips sind der Inhalt selbst:
  nicht entpacken; Zuordnung über Ordner/Systemzuweisung (`zip` ist sonst ein Archiv).
- Empfohlen werden non-merged Arcade-Sets; Eltern-/BIOS-Zips (z. B. `neogeo.zip`) als Firmware.
- Spiele-Engines (Etappe 7), Einträge und Bereitstellung:
  - **Tomb Raider (OpenLara, GLES 3)**: Eintrag ist der Titellevel (`TITLE.PHD`, `title.tr2`,
    `TITLE.PSX`, `title.sat`) im Ordner `DATA/` (`data/`); bereitgestellt wird der Spielordner
    darüber mit `DATA`, `audio`, `FMV`, `cuts`, `pix`, `music` und Soundtrack-Dateien. Titel aus
    dem Spielordner für Tomb Raider II/III (gleicher Dateiname), sonst aus der DAT-Prüfsumme.
  - **Quake III (vitaQuake 3, GLES)**: `pk3` ist geteilt (Doom-Mod außerhalb von `baseq3`/
    `missionpack`); `pak0.pk3` ist ein Eintrag je Ordner, `pak1`–`pak8` werden gruppiert. Team Arena
    (`missionpack`) stellt `baseq3` daneben bereit (wie die Quake-Missionspakete).
  - **OutRun (Cannonball)**: Eintrag `epr-10187.88` (wie in der libretro-Datenbank) oder eine
    `.game`-Datei im entpackten ROM-Ordner; bereitgestellt werden nur Sega-ROM-Chips
    (`epr-`/`mpr-`/`opr-`), Cannonball erkennt sie per Prüfsumme. Lizenz nicht-kommerziell.
  - **Flashback (REminiscence)**: DOS-Fassung, Eintrag `LEVEL1.MAP` (Demo `DEMO_UK.ABA`), der
    Datenordner wird vollständig bereitgestellt.
  - **Rick Dangerous (XRick)**: Grafik ist im Core, `data.zip` (Klänge) öffnet der Core selbst:
    eine ZIP in einem Ordner „Rick Dangerous“/„xrick“ ist das Spiel (wie Arcade-Sets).
  - **Mr. Boom**: vollständiges Spiel im Core; Eintrag `mrboom.desktop` (libretro-Datenbank) oder
    eine nicht leere `.mrboom`-Datei (leere Dateien lehnt der Spiel-Cache ab).

## ScummVM

- **Optimierung mit Ausnahme**: Upstream kompiliert unter Android (und Apple-Clang) bewusst mit
  `-O1`, weil einige Engines ab `-O2` abstürzen. Diese Stufe bleibt in allen Profilen
  (`UPSTREAM_STABILITY_LEVELS` in `scripts/core_build_policy.py`); optimized/optimized-a57 bringen
  ThinLTO mit derselben Stufe für die Link-Codegenerierung (die Policy prüft Compile- und
  Link-Stufe), Cortex-A57-Tuning und den Ambient-Hotpath: 8-Bit-Spielbild per Farbtabelle je Frame
  statt der generischen Pixelkonvertierung von `ManagedSurface::blitFrom` (bitgenau,
  `scripts/test_core_scummvm_blit.py`).
- **Spiele**: Eine `.scummvm`-Datei im Spielordner nennt das Spiel (`monkey`, wie RetroArch;
  Titel per `dat/ScummVM`). Eine leere `.scummvm`-Datei lässt ScummVM das Spiel im Ordner selbst
  erkennen. Der ganze Spielordner wird bereitgestellt (bis 4 GiB, 4096 Einträge, 8 Ebenen).
- **Darstellung/Eingabe**: Software-Rendering (die GL-Variante braucht einen Kontextwechsel
  zwischen Threads); Steuerkreuz bewegt den Cursor, A/B klicken, L/R Leertaste/Enter,
  Start ScummVM-Menü, Select Bildschirmtastatur; Touch als Pointer.
- **Systemdateien** (Themes, Engine-Daten wie `kyra.dat`, `sky.cpt`): optional; den Ordner
  `scummvm` (mit `theme/`, `extra/`, z. B. aus dem ScummVM-Systempaket derselben Version) über
  „Ordner importieren“ übernehmen – er landet unter `scummvm/` im Systemordner. Ohne sie laufen
  die meisten Engines (SCUMM, AGI, SCI …); Spiele, die eine Datendatei brauchen, melden das.

## Gepinnte Rezepte (Katalog `cores/cores.json`)

| Core | Repo | Commit | Build | Quelle | Extras |
|---|---|---|---|---|---|
| `stella` | stella-emu/stella | `6c074b814c5f` | ndk | `src/os/libretro` |  |
| `fbneo` | libretro/FBNeo | `7db9116deaf3` | ndk | `src/burner/libretro` |  |
| `mame2003_plus` | libretro/mame2003-plus-libretro | `a5b964d727f9` | ndk | `.` |  |
| `dosbox_pure` | libretro/dosbox-pure | `e39497e7c2a3` | ndk | `.` |  |
| `puae` | libretro/libretro-uae | `cf9ae8b26fdb` | ndk | `.` |  |
| `hatari` | libretro/hatari | `97182f749090` | cmake | `.` | args |
| `atari800` | libretro/libretro-atari800 | `05debffb99f6` | ndk | `.` |  |
| `fmsx` | libretro/fmsx-libretro | `4de11755ce4f` | ndk | `.` |  |
| `fuse` | libretro/fuse-libretro | `17dc5532aa29` | ndk | `build` |  |
| `cap32` | libretro/libretro-cap32 | `53ad3c3757fb` | ndk | `.` |  |
| `np2kai` | AZO234/NP2kai | `5939e0c6d598` | ndk | `.` | update_ref refs/heads/wx_alpha |
| `px68k` | libretro/px68k-libretro | `d61c37ba7d74` | ndk | `libretro` |  |
| `quasi88` | libretro/quasi88-libretro | `f1a4c794db12` | ndk | `src/LIBRETRO` |  |
| `mednafen_pcfx` | libretro/beetle-pcfx-libretro | `c1650bad5fbd` | ndk | `.` |  |
| `geolith` | libretro/geolith-libretro | `b165a0dfbfcb` | ndk | `libretro` |  |
| `neocd` | libretro/neocd_libretro | `b1e04c738cb4` | ndk | `.` |  |
| `citra` | libretro/citra | `ffd1281b76c0` | cmake | `.` | args; arm64-v8a |
| `tic80` | nesbox/TIC-80 | `ae1195a9d0fb` | cmake | `.` | args |
| `retro8` | libretro/retro8 | `ddc06a142398` | ndk | `.` |  |
| `wasm4` | aduros/wasm4 | `a79314df03c7` | cmake | `runtimes/native` | args |
| `ecwolf` | libretro/ecwolf | `0cccd9a85d7f` | ndk | `src/libretro` |  |
| `nxengine` | libretro/nxengine-libretro | `fd1c0686f8b4` | ndk | `.` |  |
| `vitaquake2_rogue` | libretro/vitaquake2 | `058bbf257d0e` | ndk | `.` | basegame=rogue |
| `vitaquake2_xatrix` | libretro/vitaquake2 | `058bbf257d0e` | ndk | `.` | basegame=xatrix |
| `vitaquake2_zaero` | libretro/vitaquake2 | `058bbf257d0e` | ndk | `.` | basegame=zaero |
| `scummvm` | libretro/scummvm | `9ca99835452e` | ndk | `backends/platform/libretro` | -O1 (Stabilität) |
| `bsnes_hd_beta` | DerKoun/bsnes-hd | `fc26b25ea236` | ndk | `bsnes/target-libretro` |  |
| `genesis_plus_gx_wide` | libretro/Genesis-Plus-GX-Wide | `b7ad005431f5` | ndk | `libretro` |  |
| `openlara` | libretro/OpenLara | `e4ce52edec5a` | ndk | `src/platform/libretro` |  |
| `vitaquake3` | libretro/vitaquake3 | `bc496cf9aa5c` | ndk | `.` |  |
| `cannonball` | libretro/cannonball | `bd35caef6e4d` | ndk | `.` |  |
| `reminiscence` | libretro/REminiscence | `e6c0b0039258` | ndk | `.` |  |
| `xrick` | libretro/xrick-libretro | `fcfde3623a04` | ndk | `.` |  |
| `mrboom` | libretro/mrboom-libretro | `92d4edc59cfb` | ndk | `libretro` |  |

## Firmware (libretro core-info / System.dat)

- FBNeo: optional `fbneo/neogeo.zip`, `pgm.zip`, `neocdz.zip`, … (auch neben dem Spiel)
- NeoCD: `neocd/neocd_f.rom` … (mind. eine BIOS-Variante nötig)
- Geolith: `aes.zip` oder `neogeo.zip` (Pflicht)
- PC-FX: `pcfx.rom` (Pflicht)
- PUAE: `kick34005.A500`, `kick40068.A1200`, `kick40060.CD32(.ext)` (AROS-Ersatz vorhanden)
- Hatari: `tos.img` (md5 c1c57ce48e8ee4135885cee9e63a68a2)
- Atari800: optional `ATARIXL.ROM`, `ATARIBAS.ROM`, `ATARIOSA/B.ROM`, `5200.rom` (Altirra-Ersatz)
- fMSX: `MSX.ROM`, `MSX2.ROM`, `MSX2EXT.ROM`, `MSX2P.ROM`, `MSX2PEXT.ROM`
- NP2kai: `np2kai/bios.rom`, `FONT.ROM`, `itf.rom`, `sound.rom`
- PX68k: `keropi/iplrom.dat`, `keropi/cgrom.dat` (Pflicht)
- QUASI88: `quasi88/n88.rom`, `n88_0.rom` … (Pflicht)
- ECWolf: keine (`ecwolf.pk3` eingebaut)
- OpenLara, vitaQuake 3, Cannonball, REminiscence, XRick, Mr. Boom: keine (Spieldaten sind Inhalt)

## Bekannte Grenzen

- Arcade: empfohlen sind non-merged Sets; Klone mit getrenntem Eltern-Zip werden nicht
  zusammengeführt.
- Firmware in Unterordnern (NeoCD, NP2kai, PX68k, QUASI88, FBNeo) wird nicht mit RomM
  synchronisiert, nur lokal importiert.
- Geolith/MAME `neogeo.zip`: geprüft wird die md5 des FBNeo-Sets aus System.dat.
- Laufzeitverhalten auf Geräten (Bild, Ton, Eingabe) ist nicht automatisiert geprüft; geprüft
  sind Builds, Linkbelege, Audit-Verträge und die bitgenaue Gleichheit jedes Ambient-Patches.
