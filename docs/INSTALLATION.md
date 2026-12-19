# Install Ambient TV

[Deutsch](INSTALLATION.de.md)

1. Open the [app downloads](https://seinist.github.io/ambient-tv/releases.html#app). Open the latest regular app release and choose **Full** or **Modular**.
2. Select the APK matching your Android device. The current app requires Android 10 (API 29) or later.

| Android ABI | Filename architecture |
| --- | --- |
| `arm64-v8a` | `arm64` |
| `armeabi-v7a` | `armv7` |
| `x86_64` | `x86_64` |
| `x86` | `x86` |

The installed Android system determines the ABI. If you have ADB, run `adb shell getprop ro.product.cpu.abilist`.

**Full** includes the libraries shipped with that release. With **Modular**, install the libraries you use under **Settings → Systems → System libraries**, then restart Ambient TV. Both variants have the app ID `com.ambient.tv`. Choose one variant per device. [Variant and update details](app-updates.md)

Open the downloaded APK on the device. On a TV, you can transfer it over your local network or copy it to a USB drive. Android may ask you to allow installation from the app that opens the file.

[![QR code for the app downloads](assets/install-qr.png)](https://seinist.github.io/ambient-tv/releases.html#app)

## Updates

Use **Settings → About → App updates**, or track the same variant in Obtainium.

On the [app downloads page](https://seinist.github.io/ambient-tv/releases.html#app), open **Obtainium** and choose **Full** or **Modular**. Review the import and choose that same variant for future updates. The configurations filter the release title and APK filename and ask Obtainium to select the ABI. Check the displayed APK before installing. [Obtainium import format](https://wiki.obtainium.imranr.dev/deep_links/)

For manual setup, add `https://github.com/seinist/ambient-tv` in Obtainium. Keep prereleases disabled, allow fallback to older matching releases, and use `^Ambient TV [0-9]` for release titles. Select one APK filter and enable automatic architecture filtering.

- Full: `^ambient-tv-full-(arm64|armv7|x86_64|x86)-[0-9]+[.][0-9]+[.][0-9]+[.]apk$`
- Modular: `^ambient-tv-modular-(arm64|armv7|x86_64|x86)-[0-9]+[.][0-9]+[.][0-9]+[.]apk$`

If automatic discovery fails, use the [latest app release on GitHub](https://github.com/seinist/ambient-tv/releases/latest) and select the APK manually.
