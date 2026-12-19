# Ambient TV public launch

**Simple by default. Powerful by choice.** Ambient TV is distributed independently of Google Play.

## Distribution and readiness

- [x] Bilingual website with an [app downloads section](https://seinist.github.io/ambient-tv/releases.html#app) and separate releases for cores, shaders and languages.
- [x] [Regular app releases](https://github.com/seinist/ambient-tv/releases/latest) distribute Full and Modular APKs with their matching update manifests.
- [x] App localization ships German and English in the APK and delivers more locales as language packs. Use the actual release language catalog for promotion.
- [x] [Bilingual installation guides](INSTALLATION.md), release QR and separate Obtainium imports for Full and Modular.
- [x] English and German Fastlane descriptions, [press kit and storyboard](PRESS_KIT.md), [community drafts](COMMUNITY_LAUNCH.md) and [repository operator example](FOSS_DISTRIBUTION.md).
- [ ] Verify installation and upgrades on representative TV and phone devices, including both Obtainium imports.
- [ ] Capture release-current screenshots and demo video with media and artwork cleared for public use.
- [ ] Review the combined APK and native module licensing for any planned external distribution channel.
- [ ] Review the venue rules before publishing community announcements. Set up an independent F-Droid feed or submit to a directory if pursued.

## Release-day runbook

1. Use the [paired release workflow](github-releases.md) for a new app version. Review the APKs and both update manifests, the signing identity, version code and the release notes before publication.
2. Mark the reviewed regular app release as latest. Use the app title convention `Ambient TV <version>` and the standard Full and Modular filenames. Keep core, shader, system-module and language releases in their own channels.
3. Check GitHub Pages on a TV, a phone and a desktop. Verify the APK match for each variant and ABI, the release QR, the in-app updater and the Obtainium imports.
4. Align the public copy and screenshots with the actual release. Review artwork permissions, finalize the Fastlane changelog for the version code and prepare the chosen announcement drafts.
5. For third-party distribution, follow the [review checklist](FOSS_DISTRIBUTION.md) for the actual APK and components before submitting or advertising a feed.

## Community approach

See [venue-specific drafts and directory listing](COMMUNITY_LAUNCH.md).

Start with FOSS and self-hosting audiences; tailor each message and disclose maintainer affiliation. Post one useful demonstration and invite feedback rather than repeatedly posting links. Use official links only. Review each community's rules.

- r/fossdroid, Lemmy open-source communities, Mastodon: free software, independent distribution, user choice.
- r/selfhosted, Plex/Jellyfin communities: NAS, server integration, WOL, one interface.
- Android TV and Shield communities: easy TV use, selectable engines and image tuning.
- Emulation and Moonlight communities: gaming, controllers and supported rendering paths.
- AlternativeTo, XDA, Hacker News Show HN and German tech forums: clear feature description and practical install instructions.

## Announcement draft (EN)

Title: Ambient TV — a free, open-source media center for Android TV, simple by default and deeply customizable

I'm developing Ambient TV, an independent entertainment project that brings media libraries, live TV, music and gaming together. My goal is to make it easy to connect your sources and watch something, while giving enthusiasts extensive control over playback, picture, sound, controllers and the interface.

The source is public, downloads are distributed outside Google Play, and I'd love feedback from people using Android TV and self-hosted media servers. Check the current APK release notes for available features.

Website: https://seinist.github.io/ambient-tv/
Source and feedback: https://github.com/seinist/ambient-tv

## Ankündigungsentwurf (DE)

Titel: Ambient TV – freies Media Center für Android TV, einfach im Einstieg und umfangreich anpassbar

Ich entwickle Ambient TV, eine unabhängige App für Mediatheken, Live-TV, Musik und Spiele. Mein Ziel: Quellen verbinden und direkt loslegen können, ohne auf umfangreiche Anpassungsmöglichkeiten für Bild, Ton, Player, Steuerung und Oberfläche verzichten zu müssen.

Der Quellcode ist öffentlich, die APKs werden unabhängig von Google Play verteilt. Ich freue mich besonders über Rückmeldungen von Android-TV- und NAS-Nutzern. Welche Funktionen die jeweilige APK bereits enthält, steht in den Release-Hinweisen.

Website: https://seinist.github.io/ambient-tv/?lang=de
Quellcode und Feedback: https://github.com/seinist/ambient-tv

## Press outreach email (EN)

Subject: Ambient TV — open-source Android TV media and gaming project

Hello,

I'm the maintainer of Ambient TV, an independent entertainment project for Android TV and Android phones. Its focus is simple everyday use with extensive optional customization: selectable media players, media-server and NAS integration, live TV, picture/audio controls and gaming features.

If it fits your coverage, I'd welcome a hands-on review or feedback. The project website, source and real screenshots are available below. Please refer to the current APK release notes when reviewing functionality.

Website: https://seinist.github.io/ambient-tv/
Press kit: https://github.com/seinist/ambient-tv/blob/main/docs/PRESS_KIT.md

Thanks for taking a look.

## Measure progress

Use aggregate public GitHub release downloads and issue feedback, not undisclosed user tracking. Downloads are not unique active users. Track release adoption, repeat issue themes, installation friction and documentation improvements; avoid inventing active-user counts.
