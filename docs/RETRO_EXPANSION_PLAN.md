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

## Etappen

1. Arcade + DOS + Amiga + Atari 2600: `fbneo`, `mame2003_plus`, `dosbox_pure`, `puae`, `stella`
2. Heimcomputer: `hatari`, `atari800`, `fmsx`, `fuse`, `cap32`
3. Japanische Rechner + PC-FX: `np2kai`, `px68k`, `quasi88`, `mednafen_pcfx`
4. Neo Geo + Model 3 + 3DS: `geolith`, `neocd`, `supermodel`, `citra`
5. Adventures/Engines/Fantasy: `scummvm`, `ecwolf`, `nxengine`, `vitaquake2_rogue|xatrix|zaero`,
   `tic80`, `retro8`, `wasm4`
6. Breitbild-Varianten: `bsnes_hd_beta`, `genesis_plus_gx_wide`

## Entscheidungen

- MSX: **fMSX** (`libretro/fmsx-libretro`) statt blueMSX. blueMSX braucht den kompletten
  `Machines`/`Databases`-Ordner (enthält urheberrechtlich geschützte ROMs, nicht verteilbar),
  den die Firmware-Verwaltung nicht abbilden kann; fMSX braucht einzelne BIOS-Dateien.
- Core-IDs bleiben `[a-z0-9_]`: die Quake-II-Missionspakete heißen `vitaquake2_rogue` usw.;
  der Buildbot-Name (`vitaquake2-rogue`) wird in der App separat geführt.
- CMake-Rezepte dürfen ein Quellunterverzeichnis (`jni`) haben (WASM-4: `runtimes/native`).
- Firmware in Unterordnern des System-Verzeichnisses (NeoCD `neocd/`, FBNeo `fbneo/`,
  NP2kai `np2kai/`, PX68k `keropi/`, QUASI88 `quasi88/`) braucht Ordner-Unterstützung in `GameBios`.
- Arcade-ROMs (FBNeo, MAME 2003-Plus, Supermodel) und DOSBox-Pure-Zips sind der Inhalt selbst:
  nicht entpacken; Zuordnung über Ordner/Systemzuweisung (`zip` ist sonst ein Archiv).
- Empfohlen werden non-merged Arcade-Sets; Eltern-/BIOS-Zips (z. B. `neogeo.zip`) als Firmware.

## Recherchierte Rezepte (Upstream-HEAD am 2026-12-17)

| Core | Repo | Commit | Build | jni/Quelle | Extras |
|---|---|---|---|---|---|
| `stella` | stella-emu/stella | `6c074b814c5f` | ndk | `src/os/libretro` |    |
| `citra` | libretro/citra | `ffd1281b76c0` | cmake | `` | args  arm64-v8a |
| `bsnes_hd_beta` | DerKoun/bsnes-hd | `fc26b25ea236` | ndk | `bsnes/target-libretro` |    |
| `genesis_plus_gx_wide` | libretro/Genesis-Plus-GX-Wide | `b7ad005431f5` | ndk | `libretro` |    |
| `fbneo` | libretro/FBNeo | `7db9116deaf3` | ndk | `src/burner/libretro` |    |
| `mame2003_plus` | libretro/mame2003-plus-libretro | `a5b964d727f9` | ndk | `.` |    |
| `geolith` | libretro/geolith-libretro | `b165a0dfbfcb` | ndk | `libretro` |    |
| `neocd` | libretro/neocd_libretro | `b1e04c738cb4` | ndk | `.` |    |
| `supermodel` | libretro/supermodel | `5227eaf498ab` | ndk | `.` |    |
| `mednafen_pcfx` | libretro/beetle-pcfx-libretro | `c1650bad5fbd` | ndk | `.` |    |
| `dosbox_pure` | libretro/dosbox-pure | `e39497e7c2a3` | ndk | `.` |    |
| `puae` | libretro/libretro-uae | `cf9ae8b26fdb` | ndk | `.` |    |
| `hatari` | libretro/hatari | `97182f749090` | cmake | `` | args   |
| `atari800` | libretro/libretro-atari800 | `05debffb99f6` | ndk | `.` |    |
| `bluemsx` | libretro/blueMSX-libretro | `75de53a3c851` | ndk | `.` |    |
| `fuse` | libretro/fuse-libretro | `17dc5532aa29` | ndk | `build` |    |
| `cap32` | libretro/libretro-cap32 | `53ad3c3757fb` | ndk | `.` |    |
| `np2kai` | AZO234/NP2kai | `5939e0c6d598` | ndk | `.` |    |
| `px68k` | libretro/px68k-libretro | `d61c37ba7d74` | ndk | `libretro` |    |
| `quasi88` | libretro/quasi88-libretro | `f1a4c794db12` | ndk | `src/LIBRETRO` |    |
| `scummvm` | libretro/scummvm | `9ca99835452e` | ndk | `backends/platform/libretro` |    |
| `tic80` | libretro/TIC-80 | `14fd99edc299` | cmake | `` | args   |
| `retro8` | libretro/retro8 | `ddc06a142398` | ndk | `.` |    |
| `wasm4` | aduros/wasm4 | `a79314df03c7` | cmake | `runtimes/native` | args   |
| `ecwolf` | libretro/ecwolf | `0cccd9a85d7f` | ndk | `src/libretro` |    |
| `nxengine` | libretro/nxengine-libretro | `fd1c0686f8b4` | ndk | `.` |    |
| `vitaquake2_rogue` | libretro/vitaquake2 | `058bbf257d0e` | ndk | `.` |  basegame=rogue  |
| `vitaquake2_xatrix` | libretro/vitaquake2 | `058bbf257d0e` | ndk | `.` |  basegame=xatrix  |
| `vitaquake2_zaero` | libretro/vitaquake2 | `058bbf257d0e` | ndk | `.` |  basegame=zaero  |
`fmsx`: `libretro/fmsx-libretro` (Commit bei Etappe 2 pinnen), ndk.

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
- ScummVM: Systemdaten `scummvm/theme`, `scummvm/extra` (optional)
- ECWolf: `ecwolf.pk3`
