# Moonlight combined APK license audit – open

## Scope and distribution decision

PR #494 compiles Moonlight's GPLv3 Java and JNI code into Ambient TV and links
its native libraries. Ambient's own CC0 dedication does not eliminate the
obligations attached to third-party code. The dedicated CI build is a private
verification artifact, not a publication clearance. Do not publish a combined
Moonlight APK until the exact final dependency graph, native payload, assets and
corresponding sources have been reviewed. Do not change the root CC0 dedication
or remove unrelated user-facing functionality silently.

## Reviewed inputs and open risks

| Component | Source-level evidence | Remaining obligation |
| --- | --- | --- |
| Moonlight Android v12.2, common-c | GPLv3 upstream licenses; pinned sources, patches, wrapper and notices | Confirm complete corresponding source of combined work and distribution terms |
| Opus, ENet, NanoRS, OpenSSL, mobile-deps | Pinned source archives, original notices or reviewed notice inputs | Verify static archive build provenance, all transitive native inputs and notices |
| JCodec, OkHttp, BouncyCastle | Wrapper runtime declarations | Exact resolved artifact licenses, source and notices |
| JunRAR 8.1.2 | UnRAR license at exact upstream tag; additional restriction on reproducing compression algorithm | Blocking compatibility review; replace with compatible implementation, obtain permission, or establish lawful separation |
| Google Play Services Cronet | Direct runtime dependency plus transitives | Blocking review of exact binary redistribution terms and any applicable GPL exceptions |
| Chromium Cronet | Separate direct runtime coordinate | Verify actual source and third-party notice set, including bundled native binary |
| mpv / FFmpeg / libplacebo / VLC / SVP | Source pins, local AAR/JNI and build options | Actual configure flags, GPL/LGPL/version compatibility, source, relinking and notice obligations |
| SmartTube / MediaServiceCore / SharedModules | Pinned source integration | Actual selected files, licenses, modifications, transitive sources |
| LibretroDroid / rcheevos / libadrenotools / librashader | Pinned native and Java integrations | Verify component-specific licenses and exact native build graph; cores and shaders need separate review |
| projectM / presets / textures / Spotify receiver | Pins and/or artifact hashes | Source, asset-specific licenses, distribution rights, native dependency closure |
| Monogram | GPL-3.0-only project pin | Excluded from the current verification build; separate combined build review required |
| Other runtime Maven artifacts and bundled images/fonts | Gradle graph and APK inventory | Reconcile every artifact; POM metadata is a candidate, not a license grant |

The upstream JunRAR license was checked at tag v8.1.2. Its redistribution
permission has an additional restriction that requires specific GPLv3 compatibility
analysis. This is not a legal determination for every possible architecture.

References:
- https://github.com/moonlight-stream/moonlight-android/tree/v12.2
- https://github.com/moonlight-stream/moonlight-common-c/blob/master/LICENSE.txt
- https://github.com/junrar/junrar/blob/v8.1.2/LICENSE
- https://www.gnu.org/licenses/gpl-3.0.en.html (sections 1, 5, 6, 7, 10)
- https://www.gnu.org/licenses/gpl-faq.html

## Evidence produced by CI

The distribution workflow emits the resolved graph, external artifact hashes,
raw POM candidates, missing POM list, native APK and notice inventory, source
manifest and a license-review.json containing actual dependency findings.
binding.json hashes the review report along with the other evidence.
No automated green build means legal clearance. Unknown components must not
be silently assigned a permissive license. The scope of release acceptance includes source acquisition and verification
for all non-Moonlight parts and practical hardware checks; this report does not establish their completion.
