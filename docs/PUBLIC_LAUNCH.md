# Ambient TV public launch

The message: **Simple by default. Powerful by choice.** Independent, free and open-source development, not a Play Store launch.

## Distribution and readiness

- [x] Bilingual landing page, actual screenshots, SEO, social preview, install QR and app-release-aware download selection.
- [x] Installation guides and Obtainium instructions.
- [x] Fastlane store descriptions (EN/DE), existing project graphics referenced in the press kit.
- [x] Independent F-Droid operator setup and license/distribution review checklist.
- [x] Outreach drafts and demo recording storyboard.
- [ ] Expand app UI language availability beyond German and English: [international localization workstream #767](https://github.com/seinist/ambient-tv/issues/767). Publish the actual supported language list with the final release; localize store/website materials for completed packs.
- [ ] Review exact combined APK licensing, dependencies and downloadable core/shader terms. Confirm FOSS-only candidate packaging before submitting to external repositories.
- [ ] Publish a current reviewed, signed app release with matching update manifest. Existing beta downloads are not evidence of the current source feature set.
- [ ] Record and publish a real demo video; capture recent game and phone screenshots and verify media artwork rights.
- [ ] Set up a real HTTPS F-Droid feed, generate and safeguard index signing key, test index and APK updates; publish verified fingerprint.
- [ ] Submit to official F-Droid / IzzyOnDroid only if eligible; add AlternativeTo listing; submit to relevant free-software directories after checking their requirements.
- [ ] Enable GitHub Discussions if desired, and establish issue triage. No automatic cross-posting.
- [ ] Verify site deployment, mobile/TV usability and indexing; optionally register Google Search Console or a privacy-friendly webmaster tool without adding tracking scripts.
- [ ] Publish community announcements individually after reviewing the venue's current self-promotion rules.

## Release-day runbook

1. Merge the reviewed website/launch change before the release. Check the deployed GitHub Pages site on phone, desktop and TV. Keep preview APKs clearly labelled.
2. Finish the app release's license and FOSS packaging review. Build the final release through [Build release](github-releases.md) with the existing key and an increased versionCode. Do not publish a draft automatically.
3. Review the APKs and matching update.json, release notes, checksums and install/update path. Confirm that the release's actual features match the public description.
4. In GitHub Releases publish the approved app release as a **regular, latest** release, with a v-prefixed numeric tag and a title starting with `Ambient TV [version]`. Do not mark separate cores or shaders as latest. The website will switch to the new app release automatically and Obtainium's prepared final-release filter will select it.
5. Check the website in a fresh browser session and verify all offered download links and the matching ABI on actual devices. Check the built-in updater and the Obtainium import on a device.
6. Finalize the store changelog with the real release versionCode and changes. Publish only verified current screenshots/video and reviewed press materials. Then post the announcements and submit eligible listings.
7. For an independent F-Droid feed, follow [FOSS distribution](FOSS_DISTRIBUTION.md) after the signed APK and signing/index host are ready; validate the endpoint and fingerprint before adding a public link.

The final APK remains a separate release decision; this preparation neither creates nor publishes one.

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
