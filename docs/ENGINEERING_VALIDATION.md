# Engineering validation and compatibility evidence

This developer reference separates acceptance procedures and historical engineering evidence from the user-facing feature guides. Compatibility descriptions are not claims of successful tests, device certification or published release assets. Evaluate the exact build, firmware, architecture, stream/game and renderer. Existing release gates, allowlists, fallback policies and licensing obligations are unchanged.

## Acceptance coverage

| Area | Acceptance criteria and evidence |
| --- | --- |
| Cores and input | [Core qualification](LIBRETRO_DEVICE_QUALIFICATION.md), [native performance](CORE_NATIVE_PERFORMANCE_VALIDATION.md), [core follow-ups](LIBRETRO_FOLLOWUPS.md): signed build availability by ABI, ARM32/ARM64, page sizes, controller hotplug and mappings, MotionPlus sensor/core support, save states, representative gameplay and fallbacks. Catalog registration is not binary qualification. |
| Gaming HDR and shaders | [HDR acceptance](LIBRETRO_HDR_DEVICE_ACCEPTANCE.md), [shader packs](LIBRETRO_GAME_SHADERS.md): actual GPU/display transfer, HDR colour, multipass, GPU timing and fallback. |
| Video | [MPV transport](mpv-frame-transport.md), [VLC experiments](../native/vlc-aar/experimental/README.md), [SVP](../native/ambientsvp/README.txt): decoder layout, transfer provenance, metadata correctness, seek, GPU output and sustained playback. Experimental routes remain subject to their own admission conditions. |
| Monogram | [Integration](monogram-integration.md): Media3, VLC and MPV playback on representative devices, ABI coverage, joining/leaving, reconnect and cache invalidation. |
| Companion | Run `:app:testDebugUnitTest --tests 'com.ambient.tv.companion.*'`; the isolated `-PAUDIT_APP_SUFFIX=.companionaudit` instrumentation exercises pairing/security on one Android device. Separately exercise actual phone-to-TV playback, consent, remote inputs and core/sensor support with two devices. |
| Settings and UI | [UI programme](UI_PERFORMANCE_PROGRAMME.md): remote navigation, real NAS/AVR/login paths, and end-to-end backup/restore and Companion coverage for each new preference. |
| Moonlight and audio | [Moonlight](MOONLIGHT_INTEGRATION.md), [audio audit](VIDEO_AUDIO_DEEP_AUDIT_PLAN.md): host interoperability, decoder recovery, display/audio timing and distribution obligations. |
| Modules and weather | [Modules](system-modules.md), [weather](WEATHER_MEDIA3_FEASIBILITY.md): stage-specific installation/runtime checks and Android TV/phone compatibility. |

## Evidence history

The [pre-cleanup documentation snapshot](https://github.com/seinist/ambient-tv/tree/c217675b120fbca2b90ec2893c85de602f9ed0c6) and [dated audits](audits/) retain the original findings and test-status statements. The editorial cleanup adds no new test evidence and does not change the acceptance or publication policy. Review the current artifacts and recorded results before treating any candidate as qualified.
