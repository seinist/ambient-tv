# Install Ambient TV

**Simple by default. Powerful by choice.** Start with the sources you already use; advanced settings are optional.

1. Open the [installation page](https://seinist.github.io/ambient-tv/#install) or [GitHub releases](https://github.com/seinist/ambient-tv/releases). Select an app release with an APK named `ambient-tv-…apk`. Core and shader releases are not the app.
2. Select your Android ABI. Android 10 (API 29) or newer is required by the current source tree. Consult the release notes for that APK's actual requirements.

| APK prefix | Android ABI | Typical devices |
| --- | --- | --- |
| ambient-tv-arm64- | arm64-v8a | Most recent phones and 64-bit TV firmware |
| ambient-tv-armv7- | armeabi-v7a | 32-bit Android TV boxes, including some with 64-bit processors |
| ambient-tv-x86_64- | x86_64 | Compatible emulators and Intel-based Android devices |
| ambient-tv-x86- | x86 | Older 32-bit Intel Android devices |

The operating system ABI, not just the processor, determines compatibility. With ADB, run `adb shell getprop ro.product.cpu.abilist`.

3. On a phone, open the APK from a trusted file manager. On a TV, use a trusted file manager to open it from USB or transfer it over your local network. Android may require permission to install unknown apps **for that installer**. Grant it only for installation and revoke it afterwards. Keep Android security protections enabled.
4. Open Ambient TV. In Settings → Media sources & accounts, connect your preferred server or source. Enable only the systems you want. Browse and play with the default settings; later personalize your Home rows, appearance, controller mappings, and playback options.

## Updates

Current source includes an updater that verifies the APK signature and checks the published manifest under Settings → About → App updates. Automatic checking is optional. This requires a compatible published APK and its `update.json`; older releases may not contain the updater or manifest. Alternatively, download the matching APK from the next app release or use [Obtainium](https://github.com/ImranR98/Obtainium).

Once a final app release is published, use the preconfigured Obtainium button on the [installation page](https://seinist.github.io/ambient-tv/#install) (confirmation required), or configure it manually. In Obtainium, add `https://github.com/seinist/ambient-tv`, enable automatic ABI filtering where available, and set the APK filename filter to:

```regex
^ambient-tv-(arm64|armv7|x86_64|x86|universal)-[0-9][A-Za-z0-9._-]*\.apk$
```

If the installed Obtainium version provides a release-title filter, use `^Ambient TV [0-9]` for future regular app releases and inspect its preview; historical titles may differ. Choose app releases containing matching APK assets, not core/shader releases. If automatic discovery fails, use the website or manual release page instead. [Obtainium source options](https://wiki.obtainium.imranr.dev/sources/).

Android requires a matching signing identity for updates. Never uninstall an existing installation merely to bypass a signature mismatch. Back up your settings first. [Build and update verification details](app-updates.md).

## What is included?

Ambient TV is a client for your own media sources and supported services, not a provider of movies, subscriptions, ROMs, BIOS files or IPTV playlists. Some integrations require accounts, API credentials or a separate host. Features shown in the current source documentation may not be present in older public APKs. Check the release notes. The project is free and open source; component-specific licensing and build restrictions are documented in [FOSS distribution](FOSS_DISTRIBUTION.md).

[Documentation](README.md) · [Report a problem](https://github.com/seinist/ambient-tv/issues/new)
