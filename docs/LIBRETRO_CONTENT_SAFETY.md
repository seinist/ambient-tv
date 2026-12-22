# melonDS renderer and native content lifetime

The reported melonDS app crash had no device log or reproducible ROM/session
attached. The changes below remove concrete failure paths found in the frontend;
they do not establish which path caused that particular crash.

## Android renderer compatibility

melonDS DS 1.4.0, verified at official upstream revision
[`f394adbacb5722ee97c1b37c8064da9a25818310`](https://github.com/JesseTG/melonds-ds/tree/f394adbacb5722ee97c1b37c8064da9a25818310),
requests `RETRO_HW_CONTEXT_OPENGL_CORE` with desktop OpenGL 3.2 for its classic
renderer or OpenGL 4.3 for its compute renderer. This is not an OpenGL ES context.
The source of this requirement is
[`src/libretro/render/opengl.cpp`](https://github.com/JesseTG/melonds-ds/blob/f394adbacb5722ee97c1b37c8064da9a25818310/src/libretro/render/opengl.cpp).
Its default renderer is software, defined in
[`src/libretro/config/definitions/video.hpp`](https://github.com/JesseTG/melonds-ds/blob/f394adbacb5722ee97c1b37c8064da9a25818310/src/libretro/config/definitions/video.hpp).

Upstream therefore switches OpenGL off on Android. Ambient's recipe
(`prepare_melonds` in `scripts/core_vulkan_frame_contract.py`) ports the wrapper and
the engine to OpenGL ES 3.2 with `scripts/core_melonds_gles.py` and starts the core with
`melonds_render_mode=opengl`; software stays selectable in the core options. Two rules
follow from a frontend that creates its hardware context once per game:

- The renderer of a running game does not change. Another choice applies at the next start.
- A device whose `ro.opengles.version` is below 3.2 gets the software renderer before the
  frontend is asked for a context, because software frames cannot replace a hardware
  picture later. A build without the port keeps drawing in software as before.

`GameCoreCompatibilityTest` covers the defaults and stored choices. A host comparison with
Mesa (OpenGL ES 3.2 against upstream's desktop OpenGL 3.2, own test program: text, affine
and bitmap backgrounds, sprites, windows, mosaic, blending, all seven texture formats, toon,
highlight, fog, edges, shadows, display capture on both screens) was identical in ten of
eleven scenes; in the affine/bitmap scene the port is closer to the software renderer than
upstream. Wireframe polygons are missing in both OpenGL versions. No physical device is
covered by that comparison.

## Native content ownership

Patch `0037-game-content-ownership.patch` fixes the following inspected problems
in the pinned LibretroDroid fork:

| Path | Previous failure | Current ownership/error handling |
| --- | --- | --- |
| Path/FD ROM loading | `new[]` buffers and cloned paths were never released | `GameContent` owns bytes, stable path and game info through core unload/deinit |
| JNI byte-array loading | Allocated native copy had no owner, including errors | One native buffer moves from JNI into `GameContent`; Java-copy exceptions release it |
| Rejected or cancelled startup | Source resources had no explicit cleanup lifetime | File-read failures unwind locally; submitted content survives core teardown, then releases |
| Disk replacement | Old and failed candidates leaked; a refused add could loop forever | Replacement commits ownership only after core acceptance; rejected additions stop |
| `Utils::readFileAsBytes` | Failed open/stat/seek could produce invalid sizes; short reads were accepted | Checked size, binary positional reads, EINTR retry, checked EOF/error; RAII on every exit |
| Borrowed VFS FD | Reader closed a descriptor still owned by `VFSFile` | Reads preserve descriptor lifetime and seek position |
| VFS open/close | `new` handle reached upstream `free`; `fclose` and `close` shared an FD | Matching C allocation and a single buffered-stream descriptor owner |
| VFS failure | `dup`/`fdopen` errors could reach a null `FILE*` | Checked open, stat and seek; exceptions stay inside the C callback boundary |

Full-path cores keep their exact original path and receive no unnecessary memory
buffer. Virtual relative/include files retain their descriptor registrations
until teardown. This patch does not change the core's `need_fullpath` declaration.

## Verification

After preparing the patched native tree:

```sh
python3 scripts/test_game_content.py --sanitize
```

The test compiles the actual `Utils`, `GameContent`, `VFSFile`, VFS adapter and
libretro-common VFS implementation. Only Android logging is stubbed. Linker
wrappers inject short reads, interruptions, truncated reads, read errors, an
invalid size and descriptor reuse during close. It checks binary contents,
borrowed descriptor offsets, missing/empty/invalid inputs, stable paths,
cancelled candidates, 96 repeated content-owner cycles, 64 VFS lifecycles and
relative virtual files. ASan also checks the real allocator pair on VFS close.

Leak detection is enabled by default with `--sanitize`. Environments that trace
child processes may reject LeakSanitizer itself; for those environments only,
`ASAN_OPTIONS=detect_leaks=0:halt_on_error=1` retains address and undefined-behavior
checks. CI should use the default leak-enabled invocation. These host tests do
not execute the melonDS emulator or replace a real Android session/crash log.
