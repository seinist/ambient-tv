# Independent FOSS distribution

Ambient TV is a free, open-source project. Google Play is not a distribution target. Our own code is dedicated under [CC0](../LICENSE); bundled engines, libraries, assets and downloadable cores retain their individual terms. A public source repository is not proof that every assembled binary meets FOSS-only inclusion criteria or that all combined distribution obligations have been satisfied.

The launch uses GitHub Releases and Obtainium for Full and Modular. There is no planned official F-Droid submission or dedicated build. The independent repository example is retained for later use if needed.

## Distribution channels

| Channel | How to use it |
| --- | --- |
| Website | [Installation page](https://seinist.github.io/ambient-tv/releases.html#app) |
| GitHub | [App releases](https://github.com/seinist/ambient-tv/releases); app APKs are separate from core and shader packages |
| Obtainium | [Installation instructions](INSTALLATION.md); choose the Full or Modular import for your installation |
| Independent F-Droid repository | Operator procedure below; no repository URL or fingerprint is advertised before it exists |
| Official F-Droid / IzzyOnDroid | Candidate channels; submission after license, dependency, build and acceptance review. No listing is claimed. |

## Publication checklist

- Review the exact release dependency graph and native payload; complete [third-party obligations](../EXTERNAL_LIBRARIES.md), [Moonlight combined license review](MOONLIGHT_COMBINED_LICENSE_AUDIT.md), Monogram and all assets. Do not equate root CC0 with licensing of the entire APK.
- A FOSS-only variant requires exclusion or replacement of incompatible/proprietary dependencies (including any non-free runtime SDKs and core artifacts), auditable source/build instructions and all corresponding source/license notices. Optional third-party services do not grant rights to redistribute their content.
- Build the authoritative release with the existing signing identity, monotonically increasing versionCode, and [update metadata](app-updates.md); verify on representative devices and publish the Full and Modular APKs with their respective `update.json` and `update-modular.json` manifests in the same regular app release. Review all downloadable native components separately.
- Verify that the download website resolves an actual app release and that the offered features correspond to that version.

## Own F-Droid repository (operator setup)

Use [fdroidserver](https://f-droid.org/en/docs/Setup_an_F-Droid_App_Repo/) on a trusted machine. Keep the **repository index signing key** separate from the existing **APK signing key**. Do not upload signing keys or passwords to GitHub. Start in an empty private work directory and follow the official setup:

```sh
fdroid init
# Configure repo_url, repo_name, repo_description and protected signing credentials.
# Put verified, upstream-signed APKs in repo/; never re-sign them.
# Populate metadata/com.ambient.tv.yml; see the example in distribution/fdroid.
fdroid update --create-metadata
fdroid update
```

Use one verified ARM64 APK per versionCode in the initial repository; ABI variants sharing the same package and versionCode must not be blindly ingested into one index. Publish additional architectures only after verifying client/index behavior or arranging distinct compatible version codes or separate architecture repositories. Preserve package identity `com.ambient.tv`. Inspect the generated signed index and compare APK signing certificate fingerprints with the existing app release. Publish the contents of repo/ over HTTPS with the repository's authenticated signing fingerprint. Test fresh installation and in-place updates with the official F-Droid client. Only then link the endpoint and fingerprint from the website.

The example metadata is not an official F-Droid build recipe or a claim of eligibility. Before submission, follow [F-Droid inclusion/build rules](https://f-droid.org/docs/Inclusion_Policy/) and [Fastlane metadata guidance](https://f-droid.org/docs/All_About_Descriptions_Graphics_and_Screenshots/), and review [IzzyOnDroid](https://izzyondroid.org/) requirements.

## Current release boundary

Website features describe the current project; downloadable APKs may lag behind the source. Never present an old beta as the latest stable feature set, or publish an unreviewed combined binary simply to meet a marketing date.
