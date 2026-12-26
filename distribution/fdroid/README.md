# Independent repository setup example

This directory contains metadata for a future operator-managed F-Droid repository, not a live feed. Copy the example to the private repository workspace after confirming distribution rights for the exact APK, and set the repository URL and index-signing credentials there. Follow [FOSS distribution](../../docs/FOSS_DISTRIBUTION.md). Do not commit keys, passwords, APKs or generated indexes here.

For initial publication, select one verified upstream-signed ARM64 app variant and keep using that variant for updates. Confirm the APK certificate and package, versionCode and minimum SDK before generating a signed index. Do not merge multiple ABI APKs with the same versionCode into a single index without testing the index and client selection.
