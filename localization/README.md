# International localization

Target: 24 UI locale variants for the Android TV launch, as tracked in #767. The language priorities are a product decision, not a country-level Android TV market share measurement.

Only English and German are enabled until the full resource catalogue, source strings and device presentation for additional locales are ready. Work in `pending/<tag>/` is genuine translated content, **not shipped Android resources**. Do not copy English fallback text merely to increase coverage.

## Current work

All 22 proposed new locales contain 1,053 covered entries each across 86 resource files (23,166 entries total, including preserved technical identifiers and numeric formats). In addition to navigation, playback, startup, settings, feedback and games, coverage includes browsing, menu sounds, connection notices, Moonlight profiles, SVP, artwork, companion roles, HbbTV, input labels, startup animation, frame-drop diagnostics, image memory, home effects, interface resolution, Android Auto audio, live TV timeshift, YouTube livestream waiting, audio conversion and route profiles, companion transfers and remote playback, DLNA, programme guide, game audio diagnostics and upscale filters, Spotify diagnostics, Moonlight display settings, shader graph selection, Moonlight performance metrics, game display modes, GPU frame transport, deinterlacing method guidance, Media3 picture-filter feedback, companion gamepad, mobile touch-control profiles, playback/gaming fallback notifications, programme reminders, scheduled playback remote key assignments, playback accent styles, companion pairing and secure transfer, network and Wake-on-LAN settings, and device capabilities. The initial CI inventory measured 5,512 translatable resource keys per locale; 4,459 remain per new locale at that baseline. These are drafts awaiting full resource coverage and linguistic review, not completed translations. The coverage report is recalculated from the current source, not a fixed count.

The programme guide currently indexes only Latin A–Z; other initials are grouped under #. Keep the label accurate until the international alphabet navigation is implemented and tested. This remains an international UI integration task.

## Workflow

1. Run `python3 scripts/check_ui_localization.py --report` for current coverage, and `python3 scripts/check_ui_localization.py --missing es` for untranslated keys and source text. The tool inventories every default values XML (not only strings.xml), including plurals and string arrays, and excludes explicit non-translatable entries.
2. Add translations to the locale's pending XML files, preserving Android formatting, argument order/indices, markup, plurals and escaped apostrophes. Translate technical descriptions, not brand names, URLs or codec identifiers.
3. Run the checker and Android resource build; review translations in context on TV, phones and Android Auto. Verify long labels, fonts and navigation, plus RTL layout and focus before enabling Arabic.
4. Once all required entries exist and are reviewed, move the pending XMLs into the specified Android values qualifier, set enabled in locales.json and add the tag to LanguagePreferences.UI_LANGUAGE_TAGS in the same commit. The gate rejects incomplete new enabled locales and premature packaging of draft locales. If a reviewed translation intentionally matches the English source (e.g. a codec or brand name), add its exact `type/name` to `reviewed_unchanged` in that locale's catalogue record. This is not a blanket exemption.
5. Check app language selection, system Auto, Activity recreation, settings backups and companion synchronization. Metadata, audio and subtitle languages stay independent. No runtime network translation or new mandatory service.

For community translators, the pending files are standard Android resource XML and can be maintained using a Git-based Android translation component (e.g. self-hosted Weblate). Do not advertise a language before it is actually enabled in the released APK. Translation drafts need native-speaker review and AAPT/device testing.
