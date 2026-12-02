# Downloadable system libraries

This document records the staged migration from the existing Full APK to a
verified downloadable-module architecture. Production publication remains gated
by the final integration checklist below. Earlier sections describe historical
milestones; they are not claims of current production readiness.

## Scope

Optional: Monogram, SmartTube, Spotify native receiver, MPV, VLC, Moonlight,
LibretroDroid, ProjectM, SVP and shader runtimes/assets.
Keep Media3, Radio Browser, weather, Plex, Jellyfin and Emby in the base.
Retro cores remain separate downloads in both distributions.

Both APK variants must use the existing applicationId and signing identity,
with a coordinated versionCode and explicit update-channel preference.
The Full APK ships compatible embedded engines; Modular omits them.
Do not reset accounts, library databases or preferences when changing variants.
Full prefers a compatible, verified downloaded update at a cold start and
falls back to embedded code when no such update is active. User removal of an
override does not delete the embedded engine. No hot replacement of JNI/JNA.


## Status on main

Stages 1 to 3: the signed catalog, package store, archive checks and download
transport; the materializer, binary validation, dependency resolution, owned DEX
class loader and runtime; and the availability registry with its build constants
are present in `com.ambient.tv.modules` together with their unit tests, and so
is the module host (stage 4a) with a single contract, ProjectM.
**Nothing in the app calls them yet.** No engine is loaded from a module and the
APK still contains every engine. `MODULE_PACKAGING` accepts only `full`; the
Modular build, the host bindings, the engine migrations and the packaging
pipeline are in PR #532. Each later stage needs its own device validation.

## Interface numbers instead of source fingerprints

A package is bound to the app by a small number per engine, not by a hash of
source files. The app keeps one number per engine (`SystemModuleHost`, e.g.
`PROJECTM_INTERFACE`), every signed package entry states the number it was built
for (`hostInterface`), and a package is loaded only when both are equal. The
number is raised by hand, and only when the interface between the app and the
engine changes: JNI functions or signatures, exported symbols of the native
adapter, the expected asset layout. An engine update that keeps the interface
keeps the number and works with every app of that interface; an app or a
package from the other side of an interface change is rejected in both
directions. This replaces the draft's `hostBindingSha256`, which changed with
any edit to the bridge sources.

## Signed catalog v1 (initial implementation)

Release tags: modules-*. Each release includes manifest.json and manifest.json.sig
(ECDSA P-256/SHA-256 DER over the exact manifest bytes). Only the pinned host
trust key may authenticate a release. Asset names are
module--abi--profile.zip. Each signed entry binds the module, ABI, profile,
monotonic module version, exact host API, minimum Android SDK, asset byte count
and lowercase SHA-256, with optional exact module dependency versions. Supported profiles: baseline, optimized, optimized-a57.
Cortex-A57 applies only to ARM64 and is explicitly selected; architecture-neutral
packages use baseline only. Resolve the actual process ABI, not hardware ABI.
An authenticated missing candidate permits fallback; invalid signatures do not.
A persistent high-water version prevents unsolicited downgrade; rollback requires
explicit user selection of a previously verified compatible version.

SystemModuleChannel implements the signed catalog and selection contract;
the trust key is passed by the caller, which must pin it. SystemModuleTransport fetches a named release from fixed GitHub HTTPS origins;
SystemModuleStore stages the verified ZIP and its signed catalog, checks bounded
archive entries, persists a monotonic version floor and atomically replaces the
selection pointer. Rollback re-authenticates the previous archive. Removal clears
the selection but preserves the version floor. SystemModuleMaterializer extracts
verified packages into new private trees and validates each binary before the
SystemModuleRuntime activates a host-approved entrypoint. The caller must supply
the pinned key, process ABI, host API, and module contracts. The first production paths now consult the loader; release discovery and
process-lease garbage collection are implemented for the migrated modules.

