#!/usr/bin/env bash
# Build Ambient TV including the optional native MPV runtime.
#
# Usage:
#   ./build.sh debug          # MPV (if needed) + debug APK
#   ./build.sh release        # Full release APKs for all ABIs, including Monogram
#   ./build.sh release-full   # same Full release
#   ./build.sh release-arm    # Full release for arm64-v8a and armeabi-v7a only
#   ./build.sh release-modular-preview # separate development APKs (ProjectM/Slang external)
#   ./build.sh arm64          # arm64-v8a release APK only
#   ./build.sh armv7          # armeabi-v7a release APK only
#   ./build.sh x86            # x86 release APK only (emulator)
#   ./build.sh x86_64         # x86_64 release APK only (emulator)
#   ./build.sh arm64-adb [ip[:port]]      # build + optional ADB deploy
#   ./build.sh armv7-adb [ip[:port]]      # build + optional ADB deploy
#   ./build.sh x86-adb [ip[:port]]        # build + optional ADB deploy
#   ./build.sh x86_64-adb [ip[:port]]     # build + optional ADB deploy
#   ./build.sh all            # all Android artifacts
#   ./build.sh mpv            # only build/install native MPV libraries
#   ./build.sh svp            # only build/update the pinned Open-SVPFlow runtime
#   ./build.sh monogram       # build ONLY Monogram's native MTProto AAR, opt-in
#   ./build.sh monogram-check / monogram-update  # check/update only the Monogram pin
#   ./build.sh monogram-size [arm64|armv7|x86|x86_64|all]  # compare complete release APK sizes
#   ./build.sh cores [id[,id...]] [--profile ...] [--abis ...]  # build pinned Libretro cores on GitHub Actions
#   ./build.sh cores-key [--manual]  # configure signing or prepare the key for a browser upload
#   ./build.sh cores-release      # build and publish all signed Libretro cores
#   ./build.sh cores-status       # show recent Core workflow runs
#   ./build.sh cores-rename-releases [--apply] # normalize core/shader release titles, never tags/assets
#   ./build.sh nnedi3-shaders # pre-bundle additional NNEDI3 win8x4/win8x6 assets
#   ./build.sh clean-mpv      # rebuild native MPV libraries from scratch
#   ./build.sh gen-keystore   # create keystore/release.jks
#   ./build.sh lang-packs [tag,...|all]       # language packs signed with the release key into dist/lang-packs
#   ./build.sh lang-packs-push [tag,...|all]  # build + adb push to /sdcard/Download for "install from file"
#   ./build.sh lang-packs-publish <v-tag>     # GitHub workflow: publish packs for a released app version
#   ./build.sh deps-check [key]  # check Gradle Maven catalog pins (stable by default)
#   ./build.sh build-deps [key]  # update Maven pins, compile/test, rollback on failure
#   ./build.sh deps-update [key] # alias for validated Maven update
#   ./build.sh cores-check [id[,id...]]  # check emulator core pins only
#   ./build.sh cores-update [--full] [id[,id...]] # build arm64/optimized (--full: all variants) and update core pins
#   ./build.sh cores-audit [id[,id...]] # audit current pinned sources without changing pins
#   ./build.sh libs-check [svp|monogram|libretro|moonlight]  # check managed libraries, or only one
#   ./build.sh libs-update [svp|monogram|libretro|moonlight] # update pins/assets/lockfile (no native build)
#                               # includes Monogram, LibretroDroid and Moonlight; cores use their own updater
#                               # Moonlight remains pinned when a reviewed patch no longer applies.
#
# Environment overrides:
#   MONOGRAM_NATIVE=1         Include Monogram in debug or single-ABI APKs (GPL distribution).
#   MONOGRAM_NATIVE=0         Omit Monogram from ./build.sh release.
#   MOONLIGHT_NATIVE=1        Include the native Moonlight/Sunshine GameStream client (GPL-3.0).
#                             Default for release and release-arm. Set to 0 to omit it.
#                             Pinned sources are prepared automatically when enabled.
#   MONOGRAM_ABIS="arm64-v8a" Restrict standalone Monogram native build to ABI(s).
#   SKIP_MPV_NATIVE=1         Do not build/check MPV before Android artifacts.
#   RESET_GRADLE_CACHE=1     Explicitly discard project Gradle state (troubleshooting only).
#   GRADLE_CONFIGURATION_CACHE=1  Opt in to configuration cache (experimental).
#   REBUILD_MPV=1             Force rebuilding MPV even when .so files exist.
#   REBUILD_SVP=1             Run SVP tests/build even when the runtime is cached.
#   SVP_ABIS="arm64-v8a"      Restrict a standalone SVP build (default: all four).
#   SKIP_SVP_NATIVE=1         Skip SVP native preparation before Android artifacts.
#   MPV_ANDROID_REF=<ref>     Forwarded to scripts/build_mpv_android.sh.
#   MPV_BUILD_ROOT=<path>     Forwarded to scripts/build_mpv_android.sh.
#   ANDROID_API=<api>         NDK API used by the MPV JNI shim (default 29).
#   SKIP_MPV_DOWNLOAD=1       Reuse an already prepared mpv-android checkout.
#   SMARTTUBE_MEDIA_SERVICE_REF=<sha>  Override pinned MediaServiceCore (set with SharedModules ref).
#   SMARTTUBE_SHARED_MODULES_REF=<sha> Override pinned SharedModules (set with MediaServiceCore ref).
#   REFRESH_YOUTUBE_ENGINE=1  Developer-only: test independent upstream heads instead of pinned pair.
#   SKIP_NNEDI3_VENDOR=1     Do not pre-bundle additional NNEDI3 shader assets.
#   ADB_DEVICE=<ip[:port]>     Wireless ADB target for *-adb modes (default port 5555).
#   LANG_BUILTIN=all          Build every UI language into the APK instead of language packs.
#   PRIVATE_KEYS=1            Private release: build the account keys from private-keys.env
#                             (git-ignored; template: private-keys.env.example) into the APK.
#                             Settings then hide those inputs. PRIVATE_KEYS=<file> uses another
#                             file. Keys inside an APK can be extracted: never publish such builds.
#
# Output:
#   dist/ambient-tv-debug-<version>.apk
#   dist/ambient-tv-full-{arm64,armv7,x86,x86_64}-<version>.apk          (signed when configured)
#   dist/ambient-tv-full-{arm64,armv7,x86,x86_64}-unsigned-<version>.apk (without signing config)
#   All names include the build number; pre-release suffixes stay at the end:
#   dist/ambient-tv-full-arm64-1.0.<versionCode>.apk
#   dist/ambient-tv-full-arm64-1.0.<versionCode>-beta.apk
#
# Signing:
#   If keystore.properties exists (local only, git-ignored) or the AMBIENT_TV_KEYSTORE_FILE,
#   AMBIENT_TV_KEYSTORE_PASSWORD, AMBIENT_TV_KEY_ALIAS and AMBIENT_TV_KEY_PASSWORD environment
#   variables are set, release APK artifacts are signed.
#   Expected keys: storeFile, storePassword, keyAlias, keyPassword.

set -euo pipefail

# PyGObject's warning category cannot be resolved during Python startup.
if [[ "${PYTHONWARNINGS:-}" == *:PyGIDeprecationWarning* ]]; then
    IFS=, read -r -a python_warning_filters <<< "$PYTHONWARNINGS"
    PYTHONWARNINGS=
    for python_warning_filter in "${python_warning_filters[@]}"; do
        case "$python_warning_filter" in
            *:*:PyGIDeprecationWarning|*:*:PyGIDeprecationWarning:*) continue ;;
        esac
        PYTHONWARNINGS+="${PYTHONWARNINGS:+,}$python_warning_filter"
    done
    export PYTHONWARNINGS
fi

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT_DIR"

MODE="${1:-all}"
DIST_DIR="$ROOT_DIR/dist"
KEYSTORE_PROPS="$ROOT_DIR/keystore.properties"
APP_GRADLE="$ROOT_DIR/app/build.gradle.kts"
MPV_SCRIPT="$ROOT_DIR/scripts/build_mpv_android.sh"
PROJECTM_SCRIPT="$ROOT_DIR/scripts/build_projectm_android.sh"
YOUTUBE_ENGINE_SCRIPT="$ROOT_DIR/scripts/fetch_smarttube_engine.sh"
SPOTIFY_ENGINE_SCRIPT="$ROOT_DIR/scripts/build_spotify_engine.sh"
MONOGRAM_BUILD_SCRIPT="$ROOT_DIR/scripts/build_monogram_native.sh"
EXTERNAL_VERSIONS="$ROOT_DIR/gradle/external-versions.properties"
LIB_UPDATE_SCRIPT="$ROOT_DIR/scripts/update_external_libraries.py"
CORE_UPDATE_SCRIPT="$ROOT_DIR/scripts/update_cores.py"
MAVEN_UPDATE_SCRIPT="$ROOT_DIR/scripts/update_maven_dependencies.py"
NNEDI3_VENDOR_SCRIPT="$ROOT_DIR/scripts/vendor_nnedi3_quality_ladder.py"

# App-owned native engines are built for these Android ABIs (TV ARM + emulator x86).
SUPPORTED_ABIS=(arm64-v8a armeabi-v7a x86 x86_64)
BUILD_VERSION_ARGS=()
if [[ -n "${AMBIENT_TV_LOCAL_BUILD_CODE:-}" ]]; then
    BUILD_VERSION_ARGS+=("-PversionCode=$AMBIENT_TV_LOCAL_BUILD_CODE" "-PversionName=$AMBIENT_TV_LOCAL_BUILD_NAME")
fi

external_version() {
    local key="$1"
    [[ -f "$EXTERNAL_VERSIONS" ]] || fail "Missing external version pins: $EXTERNAL_VERSIONS"
    sed -n "s/^${key}=//p" "$EXTERNAL_VERSIONS" | head -n 1
}

log() { printf '\n==> %s\n' "$*"; }
fail() { printf '\nERROR: %s\n' "$*" >&2; exit 1; }
warn() { printf '\nWARNING: %s\n' "$*" >&2; }


# Disable stale Groovy Gradle entrypoints left behind by older RCs/checkouts.
# Gradle builds are now Kotlin-DSL only; shadow files can silently select the legacy SmartTube graph.
disable_legacy_gradle_shadow_files() {
    local file backup
    local files=(
        "$ROOT_DIR/settings.gradle"
        "$ROOT_DIR/build.gradle"
        "$ROOT_DIR/app/build.gradle"
        "$ROOT_DIR/smarttube_wrappers/youtubeapi/build.gradle"
        "$ROOT_DIR/smarttube_wrappers/sharedutils/build.gradle"
        "$ROOT_DIR/smarttube_wrappers/mediaserviceinterfaces/build.gradle"
        "$ROOT_DIR/smarttube_wrappers/j2v8/build.gradle"
    )
    for file in "${files[@]}"; do
        [[ -e "$file" ]] || continue
        backup="${file}.legacy-disabled"
        log "Disabling stale Gradle shadow file: ${file#$ROOT_DIR/}"
        rm -f "$backup"
        mv "$file" "$backup"
    done
}

write_canonical_settings_kts() {
    local out="$1"
    mkdir -p "$(dirname "$out")"
    cat > "$out" <<'GRADLE_SETTINGS_KTS'
// AMBIENT_TV_SETTINGS_KTS_V68
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(org.gradle.api.initialization.resolve.RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
        // Required when the optional pinned Monogram MTProto Rustls verifier is enabled.
        maven(url = "https://raw.githubusercontent.com/rustls/rustls-platform-verifier/maven-archive/android-release-support/maven/") {
            content { includeGroup("org.rustls") }
        }
    }
}

rootProject.name = "ambient-tv"
rootProject.buildFileName = "build.gradle.kts"
include(":app")
project(":app").buildFileName = "build.gradle.kts"

// Games: LibretroDroid (scripts/fetch_libretrodroid.sh). Required by :app.
if (file("third_party/libretrodroid/src/main/cpp/CMakeLists.txt").isFile) {
    include(":libretrodroid")
    project(":libretrodroid").projectDir = file("libretrodroid_wrapper")
    project(":libretrodroid").buildFileName = "build.gradle.kts"
}

val smartRoot = file("third_party/smarttube")
val msc = smartRoot.resolve("MediaServiceCore")
val shared = smartRoot.resolve("SharedModules")
val wrappers = file("smarttube_wrappers")
if (msc.resolve("youtubeapi/src/main").isDirectory && shared.resolve("sharedutils/src/main").isDirectory) {
    include(":sharedutils", ":j2v8", ":mediaserviceinterfaces", ":youtubeapi")

    project(":sharedutils").projectDir = wrappers.resolve("sharedutils")
    project(":sharedutils").buildFileName = "build.gradle.kts"

    project(":j2v8").projectDir = wrappers.resolve("j2v8")
    project(":j2v8").buildFileName = "build.gradle.kts"

    project(":mediaserviceinterfaces").projectDir = wrappers.resolve("mediaserviceinterfaces")
    project(":mediaserviceinterfaces").buildFileName = "build.gradle.kts"

    project(":youtubeapi").projectDir = wrappers.resolve("youtubeapi")
    project(":youtubeapi").buildFileName = "build.gradle.kts"
}
GRADLE_SETTINGS_KTS
}

ensure_settings_kts() {
    local target="$ROOT_DIR/settings.gradle.kts"

    if [[ ! -f "$target" ]] \
        || ! grep -F 'AMBIENT_TV_SETTINGS_KTS_V68' "$target" >/dev/null 2>&1 \
        || ! grep -F 'rootProject.buildFileName = "build.gradle.kts"' "$target" >/dev/null 2>&1 \
        || ! grep -F 'project(":youtubeapi").projectDir = wrappers.resolve("youtubeapi")' "$target" >/dev/null 2>&1 \
        || ! grep -F 'project(":youtubeapi").buildFileName = "build.gradle.kts"' "$target" >/dev/null 2>&1 \
        || ! grep -F 'project(":libretrodroid").projectDir = file("libretrodroid_wrapper")' "$target" >/dev/null 2>&1; then
        log "Repairing canonical Kotlin Gradle settings entrypoint"
        write_canonical_settings_kts "$target"
    fi
}

verify_kotlin_dsl_entrypoints() {
    grep -F 'AMBIENT_TV_SETTINGS_KTS_V68' "$ROOT_DIR/settings.gradle.kts" >/dev/null \
        || fail "settings.gradle.kts is missing or stale."
    grep -F 'rootProject.buildFileName = "build.gradle.kts"' "$ROOT_DIR/settings.gradle.kts" >/dev/null \
        || fail "settings.gradle.kts does not pin the root Kotlin build file."
    grep -F 'project(":youtubeapi").buildFileName = "build.gradle.kts"' "$ROOT_DIR/settings.gradle.kts" >/dev/null \
        || fail "settings.gradle.kts does not pin the YouTube wrapper build file."
    grep -F 'project(":youtubeapi").projectDir = wrappers.resolve("youtubeapi")' "$ROOT_DIR/settings.gradle.kts" >/dev/null \
        || fail "youtubeapi is not mapped to the host wrapper."
}

# Use the output selected by AGP and its effective version, including every Gradle
# property override and the increment from this build. Source files/environment can
# differ from the packaged version and must not determine the artifact's name.
apk_output_metadata() {
    python3 - "$1/output-metadata.json" "${2:-}" <<'PY_METADATA'
import json
from pathlib import Path
import sys

metadata = Path(sys.argv[1])
abi = {"ARM64": "arm64-v8a", "ARMV7": "armeabi-v7a", "X86": "x86", "X86_64": "x86_64"}[sys.argv[2]] if sys.argv[2] else None
elements = json.loads(metadata.read_text())["elements"]
matches = []
for element in elements:
    abis = [item.get("value", item.get("identifier")) for item in element.get("filters", []) if item.get("filterType") == "ABI"]
    if (abi is not None and abi in abis) or (abi is None and not abis):
        matches.append(element)
if len(matches) != 1:
    raise SystemExit(f"Expected exactly one {abi or 'universal debug'} output in {metadata}")
output = matches[0]
name, code = output.get("versionName"), output.get("versionCode")
if not isinstance(name, str) or not name or type(code) is not int or code <= 0:
    raise SystemExit(f"Missing or invalid APK version in {metadata}")
print(metadata.parent / output["outputFile"])
print(name)
print(code)
PY_METADATA
}

# Dist APK label. Include the build number for stable and pre-release versions.
# Keep a numeric version's pre-release/build-metadata suffix at the end:
# 1.0 -> 1.0.353, 1.0-beta -> 1.0.353-beta. Tags that already end in the
# current build number (before the suffix) must not receive it a second time.
apk_version_label() {
    local name="$1" code="$2" base suffix
    [[ "$code" =~ ^[1-9][0-9]*$ ]] || fail "Cannot name APK: invalid or missing versionCode."
    base="$name"
    suffix=""
    if [[ "$name" =~ ^([0-9]+(\.[0-9]+)*)([-+].*)$ ]]; then
        base="${BASH_REMATCH[1]}"
        suffix="${BASH_REMATCH[3]}"
    fi
    [[ "$base" == *".${code}" ]] || base+=".${code}"
    printf '%s%s\n' "$base" "$suffix"
}

ensure_android_sdk() {
    local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [[ -n "$sdk" ]]; then
        [[ -d "$sdk" ]] || fail "ANDROID_HOME/ANDROID_SDK_ROOT does not exist: $sdk"
        if ! cmp -s <(printf 'sdk.dir=%s\n' "$sdk") "$ROOT_DIR/local.properties"; then
            printf 'sdk.dir=%s\n' "$sdk" > "$ROOT_DIR/local.properties"
        fi
        return 0
    fi

    if [[ -f "$ROOT_DIR/local.properties" ]]; then
        local configured
        configured="$(sed -nE 's/^[[:space:]]*sdk.dir[[:space:]]*=[[:space:]]*(.*)$/\1/p' "$ROOT_DIR/local.properties" | tail -n 1)"
        if [[ -n "$configured" && -d "$configured" ]]; then
            return 0
        fi
    fi

    fail "Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT before building."
}

write_canonical_root_build_kts() {
    local target="$1"
    cat > "$target" <<'EOF_ROOT_BUILD'
// AMBIENT_TV_ROOT_BUILD_V039
buildscript {
    // The catalog is the single source of truth, including this early classpath.
    val kotlinPin = file("gradle/libs.versions.toml").readLines()
        .single { it.substringBefore('=').trim() == "kotlin" }
        .substringAfter('=').substringBefore('#').trim().removeSurrounding("\"")
    require(kotlinPin.isNotBlank())
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinPin") }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

val ambientChromiumCronetVersion = libs.versions.chromiumCronet.get()
subprojects {
    configurations.configureEach {
        resolutionStrategy.force("org.chromium.net:cronet:$ambientChromiumCronetVersion")
        // Cronet 500 replaces the old API artifact. Redirect legacy transitive
        // requests from Media3 / Play Services without shipping duplicate classes.
        resolutionStrategy.dependencySubstitution {
            for (legacy in listOf("cronet-api", "cronet-common", "cronet-fallback", "cronet-shared", "httpengine-native-provider")) {
                substitute(module("org.chromium.net:$legacy"))
                    .using(module("org.chromium.net:cronet:$ambientChromiumCronetVersion"))
                    // Explicit @aar selectors retain the old artifact name even
                    // after module substitution. Resolve the new module's default AAR.
                    .withoutArtifactSelectors()
                    .because("Cronet 500+ replaces the deprecated transitional artifact")
            }
        }
    }
}

// Build-graph preflight used by build.sh. It validates the actual project descriptors and
// concrete compile-task targets before any Android compilation starts.
// The other projects are inspected once all are configured; the task action only checks the
// collected values, so it stays configuration-cache compatible.
run {
    val findings = mutableListOf<String>()
    val problems = mutableListOf<String>()
    val wrappers = mapOf(
        "youtubeapi" to "youtubeapi",
        "sharedutils" to "sharedutils",
        "mediaserviceinterfaces" to "mediaserviceinterfaces",
        "j2v8" to "j2v8",
    )
    val rootDirectory = rootProject.projectDir
    // Only inspect (and realize the compile tasks) when this preflight was requested.
    val requested = gradle.startParameter.taskNames.any { it.substringAfterLast(':') == "verifySmartTubeBuildGraph" }
    if (requested) gradle.projectsEvaluated {
        wrappers.forEach { (projectName, wrapperDir) ->
            val child = rootProject.findProject(":$projectName")
            if (child == null) {
                problems += "Project with path ':$projectName' could not be found in root project."
                return@forEach
            }
            val expectedDir = File(rootDirectory, "smarttube_wrappers/$wrapperDir").canonicalFile
            if (child.projectDir.canonicalFile != expectedDir) {
                problems += "$projectName is using ${child.projectDir}, expected host wrapper $expectedDir"
            }
            if (child.buildFile.name != "build.gradle.kts") {
                problems += "$projectName is using unexpected build file ${child.buildFile}"
            }

            child.tasks.withType(org.gradle.api.tasks.compile.JavaCompile::class.java).forEach { javaTask ->
                val target = javaTask.targetCompatibility
                findings += "Ambient TV preflight: ${javaTask.path} Java target = $target"
                if (target != "17") problems += "${javaTask.path} Java target is $target, expected 17"
            }

            child.tasks.withType(org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile::class.java).forEach { kotlinTask ->
                val target = kotlinTask.compilerOptions.jvmTarget.get()
                findings += "Ambient TV preflight: ${kotlinTask.path} Kotlin target = $target"
                if (target != org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) {
                    problems += "${kotlinTask.path} Kotlin target is $target, expected JVM_17"
                }
            }
        }
    }
    tasks.register("verifySmartTubeBuildGraph") {
        group = "verification"
        description = "Verifies SmartTube host wrappers and Java/Kotlin JVM target alignment."
        doLast {
            findings.forEach(::println)
            check(problems.isEmpty()) { problems.joinToString("\n") }
            println("Ambient TV preflight: SmartTube wrappers and JVM targets are correct.")
        }
    }
}
EOF_ROOT_BUILD
}

ensure_root_build_kts() {
    local template="$ROOT_DIR/gradle/root.build.compat.gradle.kts"
    local target="$ROOT_DIR/build.gradle.kts"

    if [[ ! -f "$template" ]]         || ! grep -F 'AMBIENT_TV_ROOT_BUILD_V039' "$template" >/dev/null 2>&1         || ! grep -F 'expected host wrapper' "$template" >/dev/null 2>&1; then
        log "Repairing canonical root Gradle build preflight"
        write_canonical_root_build_kts "$template"
    fi

    if [[ ! -f "$target" ]]         || ! grep -F 'AMBIENT_TV_ROOT_BUILD_V039' "$target" >/dev/null 2>&1         || grep -F 'expected direct SmartTube module' "$target" >/dev/null 2>&1         || ! grep -F 'expected host wrapper' "$target" >/dev/null 2>&1; then
        log "Restoring canonical root Gradle build preflight"
        cp "$template" "$target"
    fi
}

verify_build_toolchain_matrix() {
    local catalog="$ROOT_DIR/gradle/libs.versions.toml"
    local wrapper="$ROOT_DIR/gradle/wrapper/gradle-wrapper.properties"
    local gradle_version
    [[ -f "$catalog" ]] || fail "Missing Gradle version catalog: $catalog"
    [[ -f "$wrapper" ]] || fail "Missing Gradle wrapper properties: $wrapper"
    # AGP and KSP are checked by Gradle plugin resolution/compilation; do not pin
    # their versions a second time here and block Maven catalog updates.
    grep -Eq '^agp[[:space:]]*=[[:space:]]*"[0-9]+\.[0-9]+\.[0-9]+([.-][A-Za-z0-9.-]+)?"' "$catalog" || fail "Invalid AGP catalog pin."
    grep -Eq '^kotlin[[:space:]]*=[[:space:]]*"[0-9]+\.[0-9]+\.[0-9]+([.-][A-Za-z0-9.-]+)?"' "$catalog" || fail "Invalid Kotlin catalog pin."
    grep -Eq '^ksp[[:space:]]*=[[:space:]]*"[0-9]+\.[0-9]+\.[0-9]+([.-][A-Za-z0-9.-]+)?"' "$catalog" || fail "Invalid KSP catalog pin."
    grep -Eq '^hilt[[:space:]]*=[[:space:]]*"[0-9]+\.[0-9]+(\.[0-9]+)?([.-][A-Za-z0-9.-]+)?"' "$catalog" || fail "Invalid Hilt catalog pin."
    gradle_version=$(sed -nE 's#^distributionUrl=.*/gradle-([0-9]+\.[0-9]+(\.[0-9]+)?(-[A-Za-z0-9.-]+)?)-(bin|all)\.zip[[:space:]]*$#\1#p' "$wrapper")
    [[ -n "$gradle_version" && "$gradle_version" != *$'\n'* ]] || fail "Invalid Gradle distributionUrl in $wrapper."
    grep -F 'alias(libs.plugins.android.library) apply false' "$ROOT_DIR/build.gradle.kts" >/dev/null || fail "Android library plugin is not aligned to the AGP catalog pin."
    printf '%s\n' "$gradle_version"
}

require_project() {
    ensure_settings_kts
    disable_legacy_gradle_shadow_files
    verify_kotlin_dsl_entrypoints
    ensure_root_build_kts
    if [[ "${RESET_GRADLE_CACHE:-0}" == 1 ]]; then
        log "Explicit Gradle project cache reset"
        rm -rf "$ROOT_DIR/.gradle"
    fi
    local gradle_version
    gradle_version=$(verify_build_toolchain_matrix)
    log "Build toolchain: $(grep -E '^(agp|kotlin|ksp|hilt) = ' "$ROOT_DIR/gradle/libs.versions.toml" | paste -sd ' ' -) / Gradle $gradle_version / JVM bytecode 17"
    [[ -f "$APP_GRADLE" ]] || fail "Run this script from the Ambient TV project root. Missing app/build.gradle.kts."
    [[ -x "$ROOT_DIR/gradlew" ]] || chmod +x "$ROOT_DIR/gradlew"
    [[ -x "$ROOT_DIR/gradlew" ]] || fail "gradlew is not executable."
    command -v java >/dev/null 2>&1 || fail "Java is required (JDK 17 recommended)."
    ensure_android_sdk
}

mpv_libs_ready() {
    bash "$ROOT_DIR/scripts/prepare_local_audio.sh" --check "${SUPPORTED_ABIS[@]}" || return 1
    . "$ROOT_DIR/scripts/mpv_runtime_stamp.sh" || return 1
    local abi marker expected_ref ffmpeg_ref ffmpeg_commit pipeline=0 svp_hash shim_hash patch_hash
    marker="$ROOT_DIR/app/src/main/jniLibs/.mpv-version"
    expected_ref="${MPV_ANDROID_REF:-$(external_version MPV_ANDROID_REF)}"
    ffmpeg_ref="${FFMPEG_REF:-$(external_version FFMPEG_REF)}"
    [[ -f "$marker" ]] || return 1
    grep -Fx "mpv_android_ref=${expected_ref}" "$marker" >/dev/null || return 1
    ffmpeg_commit="$(sed -n 's/^ffmpeg_commit=//p' "$marker")"
    [[ "$ffmpeg_commit" =~ ^[0-9a-f]{40}$ ]] || return 1
    if [[ "${MPV_ENABLE_VULKAN:-1}" == 1 ]]; then
        pipeline=1
        grep -Fx 'vulkan_pipeline=1' "$marker" >/dev/null || return 1
    fi
    svp_hash="$(svp_adapter_hash mpv)" || return 1
    shim_hash="$(mpv_shim_hash)" || return 1
    patch_hash="$(bash "$ROOT_DIR/scripts/mpv_patch_hash.sh")" || return 1
    for abi in "${SUPPORTED_ABIS[@]}"; do
        mpv_runtime_ready "$ROOT_DIR/app/src/main/jniLibs/$abi" "$pipeline" "$expected_ref" \
            "$ffmpeg_ref" "$ffmpeg_commit" "$svp_hash" "$shim_hash" "$patch_hash" || return 1
    done
    return 0
}

mpv_shim_hash() {
    sha256sum "$ROOT_DIR/native/ambientmpv/ambientmpv.c" | cut -d ' ' -f1
}

verify_mpv_libs() {
    local abi
    for abi in "${SUPPORTED_ABIS[@]}"; do
        local dir="$ROOT_DIR/app/src/main/jniLibs/$abi"
        [[ -s "$dir/libmpv.so" ]] || fail "Missing $dir/libmpv.so"
        [[ -s "$dir/libambientmpv.so" ]] || fail "Missing $dir/libambientmpv.so"
        log "MPV runtime ready for $abi"
        ls -lh "$dir/libmpv.so" "$dir/libambientmpv.so"
    done
}

build_mpv() {
    local clean="${1:-0}"
    [[ -f "$MPV_SCRIPT" ]] || fail "Missing scripts/build_mpv_android.sh"
    chmod +x "$MPV_SCRIPT"

    if [[ "$clean" != "1" && "${REBUILD_MPV:-0}" != "1" ]] && mpv_libs_ready; then
        log "Existing MPV native libraries found; reusing them"
        verify_mpv_libs
        return 0
    fi

    log "Building native MPV runtimes for ${SUPPORTED_ABIS[*]}"
    if [[ "$clean" == "1" ]]; then
        "$MPV_SCRIPT" --clean
    else
        "$MPV_SCRIPT"
    fi
    mpv_libs_ready || fail "MPV build finished without matching per-ABI runtime markers"
    verify_mpv_libs
}

projectm_libs_ready() {
    local abi marker expected_ref
    marker="$ROOT_DIR/app/src/main/jniLibs/.projectm-version"
    expected_ref="${PROJECTM_REF:-$(external_version PROJECTM_REF)}"
    [[ -f "$marker" ]] || return 1
    grep -Fx "projectm_ref=${expected_ref}" "$marker" >/dev/null || return 1
    grep -Fx "pcm_tap_api=1" "$marker" >/dev/null || return 1
    local fingerprint
    fingerprint="$(bash "$PROJECTM_SCRIPT" --fingerprint)" || return 1
    grep -Fx "fingerprint=${fingerprint}" "$marker" >/dev/null || return 1
    for abi in "${SUPPORTED_ABIS[@]}"; do
        local dir="$ROOT_DIR/app/src/main/jniLibs/$abi"
        [[ -s "$dir/libprojectM-4.so" && -s "$dir/libambientprojectm.so" ]] || return 1
    done
    [[ -s "$ROOT_DIR/app/src/main/assets/projectm/index.txt" ]] || return 1
    return 0
}

build_projectm() {
    local clean="${1:-0}"
    [[ -f "$PROJECTM_SCRIPT" ]] || fail "Missing scripts/build_projectm_android.sh"
    chmod +x "$PROJECTM_SCRIPT"
    if [[ "$clean" != "1" && "${REBUILD_PROJECTM:-0}" != "1" ]] && projectm_libs_ready; then
        log "Existing projectM runtime + presets found; reusing them"
        return 0
    fi
    log "Building projectM visualizer and preset assets"
    if [[ "$clean" == "1" ]]; then "$PROJECTM_SCRIPT" --clean; else "$PROJECTM_SCRIPT"; fi
    projectm_libs_ready || fail "projectM build finished without required runtime/assets"
}

ensure_projectm() {
    if [[ "${SKIP_PROJECTM_NATIVE:-0}" == "1" ]]; then
        warn "SKIP_PROJECTM_NATIVE=1: build continues without projectM native visualizer."
        return 0
    fi
    build_projectm 0
}



smarttube_live_patch_ready() {
    [[ -f "$ROOT_DIR/scripts/patch_smarttube_compat.py" ]] || return 1
    python3 "$ROOT_DIR/scripts/patch_smarttube_compat.py" \
        --check --root "$ROOT_DIR/third_party/smarttube" >/dev/null 2>&1
}

youtube_engine_ready() {
    local engine_version="$ROOT_DIR/third_party/smarttube/.engine-version"
    local msc="$ROOT_DIR/third_party/smarttube/MediaServiceCore"
    local shared="$ROOT_DIR/third_party/smarttube/SharedModules"
    [[ -f "$engine_version" ]] || return 1
    [[ -d "$msc/.git" && -d "$shared/.git" ]] || return 1
    grep -Fx 'COMPAT_PATCHSET=live-v120' "$engine_version" >/dev/null || return 1
    grep -Fx 'BUILD_INTEGRATION=host-wrappers-live-patch' "$engine_version" >/dev/null || return 1
    grep -Fx 'JVM_TARGET=17' "$engine_version" >/dev/null || return 1
    grep -Fx 'CRONET=143.7445.0' "$engine_version" >/dev/null || return 1
    grep -E '^SmartTubeBaseline=.+' "$engine_version" >/dev/null || return 1

    # Normal builds must use the compatible SmartTube release/submodule pair recorded in
    # gradle/external-versions.properties. Explicit paired overrides and REFRESH_YOUTUBE_ENGINE=1
    # remain developer escape hatches and validate by their recorded actual commits below.
    if [[ -z "${SMARTTUBE_MEDIA_SERVICE_REF:-}" && -z "${SMARTTUBE_SHARED_MODULES_REF:-}" && "${REFRESH_YOUTUBE_ENGINE:-0}" != "1" ]]; then
        local expected_st expected_ref expected_msc expected_shared
        expected_st="$(external_version SMARTTUBE_VERSION)"
        expected_ref="$(external_version SMARTTUBE_REF)"
        expected_msc="$(external_version SMARTTUBE_MEDIA_SERVICE_REF)"
        expected_shared="$(external_version SMARTTUBE_SHARED_MODULES_REF)"
        grep -Fx "SmartTubeBaseline=${expected_st}@${expected_ref}" "$engine_version" >/dev/null || return 1
        grep -Fx "MediaServiceCore=${expected_msc}" "$engine_version" >/dev/null || return 1
        grep -Fx "SharedModules=${expected_shared}" "$engine_version" >/dev/null || return 1
    fi

    local msc_commit shared_commit
    msc_commit="$(git -C "$msc" rev-parse HEAD 2>/dev/null)" || return 1
    shared_commit="$(git -C "$shared" rev-parse HEAD 2>/dev/null)" || return 1
    grep -Fx "MediaServiceCore=$msc_commit" "$engine_version" >/dev/null || return 1
    grep -Fx "SharedModules=$shared_commit" "$engine_version" >/dev/null || return 1
    smarttube_live_patch_ready || return 1

    local wrapper
    for wrapper in youtubeapi sharedutils mediaserviceinterfaces j2v8; do
        local gradle_file="$ROOT_DIR/smarttube_wrappers/$wrapper/build.gradle.kts"
        [[ -f "$gradle_file" ]] || return 1
        grep -F 'JavaVersion.VERSION_17' "$gradle_file" >/dev/null || return 1
    done
    grep -F 'JvmTarget.JVM_17' "$ROOT_DIR/smarttube_wrappers/youtubeapi/build.gradle.kts" >/dev/null || return 1
    grep -F 'JvmTarget.JVM_17' "$ROOT_DIR/smarttube_wrappers/sharedutils/build.gradle.kts" >/dev/null || return 1
    return 0
}

ensure_monogram_native() {
    [[ "${MONOGRAM_NATIVE:-0}" == "1" ]] || return 0
    [[ -f "$MONOGRAM_BUILD_SCRIPT" ]] || fail "Missing $MONOGRAM_BUILD_SCRIPT"
    local selected="${1:-${MONOGRAM_ABIS:-arm64-v8a armeabi-v7a x86 x86_64}}"
    log "Building only the pinned Monogram MTProto runtime for $selected"
    MONOGRAM_ABIS="$selected" bash "$MONOGRAM_BUILD_SCRIPT"
}

moonlight_native_enabled() {
    case "${MOONLIGHT_NATIVE:-0}" in 1|true|TRUE|True) return 0 ;; *) return 1 ;; esac
}

# Moonlight/Sunshine: the pinned, patched upstream release (third_party/moonlight-android), only
# when MOONLIGHT_NATIVE=1. Gradle reads the same variable and then builds :moonlight_native.
ensure_moonlight_sources() {
    moonlight_native_enabled || return 0
    log "Preparing pinned Moonlight GameStream sources (MOONLIGHT_NATIVE=1, GPL-3.0)"
    bash "$ROOT_DIR/scripts/fetch_moonlight_sources.sh" || fail "Moonlight sources could not be prepared."
}

# Games: the pinned, patched LibretroDroid module (third_party/libretrodroid).
ensure_libretrodroid() {
    "$ROOT_DIR/scripts/fetch_libretrodroid.sh" || fail "LibretroDroid could not be prepared."
}

# Build a single Vulkan-only librashader runtime per APK ABI; no D3D/Metal/OpenGL parts.
ensure_librashader_native() {
    if [[ "${SKIP_LIBRASHADER_NATIVE:-0}" == "1" ]]; then
        export LIBRASHADER_NATIVE=0
        warn "SKIP_LIBRASHADER_NATIVE=1: native Slang uses safe GLES fallback."
        return 0
    fi
    local selected="$1"
    export LIBRASHADER_NATIVE=1
    log "Building pinned Vulkan Slang runtime for $selected"
    LIBRASHADER_ABIS="$selected" bash "$ROOT_DIR/scripts/build_librashader_android.sh" || fail "librashader Vulkan runtime build failed"
}

ensure_youtube_engine() {
    if [[ "${SKIP_YOUTUBE_ENGINE:-0}" == "1" ]]; then
        warn "SKIP_YOUTUBE_ENGINE=1: YouTube UI stays available but engine calls will be unavailable."
        return 0
    fi

    if youtube_engine_ready && [[ "${REFRESH_YOUTUBE_ENGINE:-0}" != "1" ]]; then
        log "SmartTube upstream checkout already live-patched (host wrappers, JVM 17)"
        return 0
    fi
    [[ -x "$YOUTUBE_ENGINE_SCRIPT" ]] || chmod +x "$YOUTUBE_ENGINE_SCRIPT"
    # Gradle tracks the patched sources and wrapper build files. Preserve its
    # execution history and unrelated app outputs when refreshing the engine.
    "$YOUTUBE_ENGINE_SCRIPT"
    youtube_engine_ready || fail "SmartTube live-patch integration did not validate after preparation."
    log "SmartTube live-patch integration ready (catalog AGP/Kotlin/JVM 17)"
}


# JNI exports the Kotlin side (dev.rusty.app.NativeBridge) relies on. startDevice with the
# startup-volume argument and the AudioTrack/PcmOutput sink both require Rusty >= 2.7; the
# marker's rusty_ref pins the exact release.
SPOTIFY_REQUIRED_SYMBOLS=(
    Java_dev_rusty_app_NativeBridge_initAndroidContext
    Java_dev_rusty_app_NativeBridge_startDevice
    Java_dev_rusty_app_NativeBridge_setStartupVolume
    Java_dev_rusty_app_NativeBridge_setSpotifyAttenuation
    Java_dev_rusty_app_NativeBridge_requestAccessToken
)

spotify_symbol_present() {
    local so="$1"
    local symbol="$2"
    local output=""
    # Do not use `producer | grep -q` here: build.sh runs with pipefail and
    # grep -q may exit as soon as it finds the symbol, causing readelf/nm to
    # receive SIGPIPE. That makes a successful lookup look like a failure.
    if command -v readelf >/dev/null 2>&1; then
        output="$(readelf -Ws "$so" 2>/dev/null || true)"
        grep -F "$symbol" <<<"$output" >/dev/null && return 0
    fi
    if command -v nm >/dev/null 2>&1; then
        output="$(nm -D "$so" 2>/dev/null || true)"
        grep -F "$symbol" <<<"$output" >/dev/null && return 0
        output="$(nm "$so" 2>/dev/null || true)"
        grep -F "$symbol" <<<"$output" >/dev/null && return 0
    fi
    if command -v strings >/dev/null 2>&1; then
        output="$(strings "$so" 2>/dev/null || true)"
        grep -F "$symbol" <<<"$output" >/dev/null && return 0
    fi
    return 1
}

spotify_missing_symbol() {
    local so="$1" symbol
    for symbol in "${SPOTIFY_REQUIRED_SYMBOLS[@]}"; do
        spotify_symbol_present "$so" "$symbol" || { echo "$symbol"; return 0; }
    done
    return 1
}

spotify_libs_ready() {
    local abi marker expected_ref
    marker="$ROOT_DIR/app/src/main/jniLibs/.spotify-rusty"
    expected_ref="${RUSTY_REF:-$(external_version SPOTIFY_RUSTY_REF)}"
    [[ -f "$marker" ]] || return 1
    grep -Fx "rusty_ref=${expected_ref}" "$marker" >/dev/null || return 1
    grep -Fx "page_size=16384" "$marker" >/dev/null || return 1
    local built_abis
    built_abis="$(sed -n 's/^abis=//p' "$marker")"
    for abi in "${SUPPORTED_ABIS[@]}"; do
        [[ " $built_abis " == *" $abi "* ]] || return 1
    done
    # A core built before the token sign-in patch is rebuilt where a source build is possible.
    if ! grep -Fx "token_login=4" "$marker" >/dev/null && command -v cargo-ndk >/dev/null 2>&1; then
        return 1
    fi
    for abi in "${SUPPORTED_ABIS[@]}"; do
        local dir="$ROOT_DIR/app/src/main/jniLibs/$abi"
        [[ -s "$dir/libspotify_receiver_core.so" && -s "$dir/libc++_shared.so" ]] || return 1
        spotify_missing_symbol "$dir/libspotify_receiver_core.so" >/dev/null && return 1
    done
    return 0
}

verify_spotify_libs() {
    local marker="$ROOT_DIR/app/src/main/jniLibs/.spotify-rusty"
    [[ -f "$marker" ]] || fail "Spotify core marker missing: $marker"
    local abi missing
    for abi in "${SUPPORTED_ABIS[@]}"; do
        local dir="$ROOT_DIR/app/src/main/jniLibs/$abi"
        [[ -s "$dir/libspotify_receiver_core.so" ]] || fail "Missing or empty Spotify core: $dir/libspotify_receiver_core.so"
        [[ -s "$dir/libc++_shared.so" ]] || fail "Missing or empty C++ runtime: $dir/libc++_shared.so"
        if missing="$(spotify_missing_symbol "$dir/libspotify_receiver_core.so")"; then
            fail "Spotify core for $abi does not export $missing (expected Rusty $(external_version SPOTIFY_RUSTY_REF))"
        fi
        log "Spotify librespot runtime + JNI exports verified for $abi"
        ls -lh "$dir/libspotify_receiver_core.so" "$dir/libc++_shared.so"
    done
}

build_spotify() {
    local clean="${1:-0}"
    [[ -f "$SPOTIFY_ENGINE_SCRIPT" ]] || fail "Missing scripts/build_spotify_engine.sh"
    chmod +x "$SPOTIFY_ENGINE_SCRIPT"
    if [[ "$clean" == "1" ]]; then
        rm -rf "$ROOT_DIR/third_party/spotify/rusty-src" "$ROOT_DIR/third_party/spotify/rusty-"*.tar.gz
        rm -f "$ROOT_DIR/app/src/main/jniLibs/.spotify-rusty" "$ROOT_DIR/app/src/main/jniLibs/.spotify-pcm-v39"
        for abi in "${SUPPORTED_ABIS[@]}"; do
            rm -f "$ROOT_DIR/app/src/main/jniLibs/$abi/libspotify_receiver_core.so"
        done
    fi
    if [[ "$clean" != "1" && "${REBUILD_SPOTIFY:-0}" != "1" ]] && spotify_libs_ready; then
        log "Existing Spotify runtime (Rusty $(external_version SPOTIFY_RUSTY_REF)) found; reusing it"
        verify_spotify_libs
        return 0
    fi
    log "Building REQUIRED Spotify/librespot core for ${SUPPORTED_ABIS[*]}"
    "$SPOTIFY_ENGINE_SCRIPT"
    verify_spotify_libs
}

ensure_spotify() {
    # Spotify is off by default: Spotify refuses audio keys to librespot (librespot#1649), so the
    # in-app playback cannot work. SPOTIFY_NATIVE=1 builds the core and enables Spotify in the app.
    if [[ "${SPOTIFY_NATIVE:-0}" != "1" ]]; then
        log "Spotify disabled (set SPOTIFY_NATIVE=1 to build it); skipping the Spotify core"
        return 0
    fi
    if [[ "${SKIP_SPOTIFY_ENGINE:-0}" == "1" ]]; then
        warn "SKIP_SPOTIFY_ENGINE=1: Spotify Native/PCM visualizers will be unavailable."
        return 0
    fi
    build_spotify 0
}

ensure_svp() {
    if [[ "${SKIP_SVP_NATIVE:-0}" != 1 ]]; then
        bash "$ROOT_DIR/scripts/build_svp_android.sh"
    fi
}

ensure_mpv() {
    ensure_svp
    if [[ "${SKIP_MPV_NATIVE:-0}" == "1" ]]; then
        warn "SKIP_MPV_NATIVE=1: Android build will continue without building MPV."
        return 0
    fi
    build_mpv 0
}

ensure_vlc_vulkan() {
    [[ "${SKIP_VLC_VULKAN:-0}" == 1 ]] && return 0
    local artifact="$ROOT_DIR/app/libs/libvlc-vulkan.aar"
    if [[ "${REBUILD_VLC_VULKAN:-0}" != 1 && -s "$artifact" ]]; then
        local vlc_source_hash vlc_toolchain_hash vlc_svp_hash
        if vlc_source_hash="$(VLC_EXPERIMENTAL_AHB=1 bash "$ROOT_DIR/scripts/build_vlc_vulkan.sh" --hash)" &&
           vlc_toolchain_hash="$(VLC_EXPERIMENTAL_AHB=1 VLC_VULKAN_ABIS="${SUPPORTED_ABIS[*]}" bash "$ROOT_DIR/scripts/build_vlc_vulkan.sh" --toolchain-hash)" &&
           vlc_svp_hash="$(svp_adapter_hash vlc)" &&
           python3 "$ROOT_DIR/scripts/vlc_runtime_receipt.py" check "$ROOT_DIR/app/libs" \
               "$vlc_source_hash" "$vlc_toolchain_hash" "$vlc_svp_hash" 1 "${SUPPORTED_ABIS[@]}"; then
            return 0
        fi
    fi
    log "Building Vulkan-enabled LibVLC for ${SUPPORTED_ABIS[*]}"
    VLC_EXPERIMENTAL_AHB=1 VLC_INSTALL_APP=1 VLC_VULKAN_ABIS="${SUPPORTED_ABIS[*]}" bash "$ROOT_DIR/scripts/build_vlc_vulkan.sh"
}

svp_adapter_hash() {
    bash "$ROOT_DIR/scripts/prepare_svp_sources.sh" --hash "$1"
}

# Release symbol stripping runs on AGP output, never on source jniLibs.
find_native_strip_tool() {
    local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    local ndk_root="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
    local candidate=""
    local local_props="$ROOT_DIR/local.properties"
    local prop_sdk="" prop_ndk=""

    # Android Studio commonly stores SDK/NDK paths only in local.properties.
    if [[ -f "$local_props" ]]; then
        prop_sdk="$(sed -n 's/^sdk\.dir=//p' "$local_props" | tail -n 1 | sed 's/\\:/:/g; s/\\ / /g; s/\\\\/\\/g')"
        prop_ndk="$(sed -n 's/^ndk\.dir=//p' "$local_props" | tail -n 1 | sed 's/\\:/:/g; s/\\ / /g; s/\\\\/\\/g')"
        [[ -n "$sdk" ]] || sdk="$prop_sdk"
        [[ -n "$ndk_root" ]] || ndk_root="$prop_ndk"
    fi

    if [[ -n "$ndk_root" && -d "$ndk_root/toolchains/llvm/prebuilt" ]]; then
        candidate="$(find "$ndk_root/toolchains/llvm/prebuilt" -type f -name llvm-strip 2>/dev/null | head -n 1)"
        [[ -n "$candidate" ]] && { printf '%s\n' "$candidate"; return 0; }
    fi

    if [[ -n "$sdk" && -d "$sdk/ndk" ]]; then
        candidate="$(find "$sdk/ndk" -type f -path '*/toolchains/llvm/prebuilt/*/bin/llvm-strip' 2>/dev/null | sort -V | tail -n 1)"
        [[ -n "$candidate" ]] && { printf '%s\n' "$candidate"; return 0; }
    fi

    # Common Android Studio SDK locations, especially useful on Linux/Fedora/Flatpak-style homes.
    local common_sdk=""
    for common_sdk in         "$HOME/Android/Sdk"         "$HOME/Android/sdk"         "$HOME/Library/Android/sdk"         "/opt/android-sdk"         "/usr/lib/android-sdk"; do
        [[ -d "$common_sdk/ndk" ]] || continue
        candidate="$(find "$common_sdk/ndk" -type f -path '*/toolchains/llvm/prebuilt/*/bin/llvm-strip' 2>/dev/null | sort -V | tail -n 1)"
        [[ -n "$candidate" ]] && { printf '%s\n' "$candidate"; return 0; }
    done

    # Older SDK layouts may expose a single ndk-bundle directory.
    if [[ -n "$sdk" && -d "$sdk/ndk-bundle/toolchains/llvm/prebuilt" ]]; then
        candidate="$(find "$sdk/ndk-bundle/toolchains/llvm/prebuilt" -type f -name llvm-strip 2>/dev/null | head -n 1)"
        [[ -n "$candidate" ]] && { printf '%s\n' "$candidate"; return 0; }
    fi

    if command -v llvm-strip >/dev/null 2>&1; then
        command -v llvm-strip
        return 0
    fi
    return 1
}
# PRIVATE_KEYS=1 -> private-keys.env in the repository; any other non-empty value is a path.
private_keys_file() {
    local choice="${PRIVATE_KEYS:-}"
    [[ -z "$choice" || "$choice" == "0" ]] && return 0
    local file="$choice"
    [[ "$choice" == "1" ]] && file="$ROOT_DIR/private-keys.env"
    [[ "$file" = /* ]] || file="$ROOT_DIR/$file"
    [[ -f "$file" ]] || fail "PRIVATE_KEYS set, but $file does not exist (copy private-keys.env.example)."
    printf '%s' "$file"
}

run_gradle() {
    local -a options=()
    # CI is intentionally isolated; local builds reuse the warm Gradle daemon.
    if [[ -n "${CI:-}" ]]; then options+=(--no-daemon); fi
    if [[ "${GRADLE_CONFIGURATION_CACHE:-0}" == 1 ]]; then
        options+=(--configuration-cache)
    else
        options+=(--no-configuration-cache)
    fi
    local -a j2v8=()
    if j2v8_source_active; then j2v8=("-PJ2V8_SOURCE_DIR=$J2V8_SOURCE_DIR_PATH"); fi
    "$ROOT_DIR/gradlew" "${options[@]}" "${BUILD_VERSION_ARGS[@]}" "${j2v8[@]}" "$@"
}

# J2V8 from source (CI workflow j2v8-source-build.yml), staged by ./build.sh j2v8-source.
# Once staged, every build links it instead of the legacy 4 KiB prebuilt; J2V8_SOURCE=0 opts out.
J2V8_SOURCE_DIR_PATH="$ROOT_DIR/third_party/j2v8-source"
j2v8_source_active() {
    [[ "${J2V8_SOURCE:-1}" != 0 && -f "$J2V8_SOURCE_DIR_PATH/source-run.txt" ]]
}

fetch_j2v8_source() {
    local run="${1:-}"
    command -v gh >/dev/null 2>&1 || fail "gh (GitHub CLI) is required"
    [[ -d "$ROOT_DIR/third_party/smarttube/SharedModules/j2v8" ]] || fail "SmartTube sources missing; run ./build.sh youtube-engine first."
    if [[ -z "$run" ]]; then
        # Newest run whose four source builds AND the Android JNI/JavaScript test passed.
        run="$(gh run list --repo seinist/ambient-tv --workflow j2v8-source-build.yml --status success \
            --limit 1 --json databaseId --jq '.[0].databaseId')"
        [[ -n "$run" && "$run" != null ]] || fail "No successful J2V8 source build run found"
    fi
    [[ "$run" =~ ^[0-9]+$ ]] || fail "Usage: $0 j2v8-source [workflow-run-id]"
    gh run view "$run" --repo seinist/ambient-tv --json jobs \
        --jq '.jobs[] | select(.name == "android-runtime") | .conclusion' | grep -qx success ||
        fail "Run $run has no passed android-runtime (JNI/JavaScript) test"
    local work
    work="$(mktemp -d)"
    gh run download "$run" --repo seinist/ambient-tv --pattern 'experimental-j2v8-source-*' --dir "$work/artifacts" ||
        { rm -rf "$work"; fail "Downloading J2V8 artifacts of run $run failed"; }
    # Re-verifies identity, evidence hashes, JNI exports and ELF of every ABI before use.
    python3 "$ROOT_DIR/scripts/build_j2v8_from_source.py" --stage "$work/artifacts" \
        --shared "$ROOT_DIR/third_party/smarttube/SharedModules" --output "$work/staged" ||
        { rm -rf "$work"; fail "J2V8 source artifacts of run $run failed verification"; }
    python3 "$ROOT_DIR/scripts/check_elf_pages.py" "$work"/staged/*/libj2v8.so ||
        { rm -rf "$work"; fail "J2V8 source libraries are not 16 KiB aligned"; }
    local abi
    for abi in arm64-v8a armeabi-v7a x86 x86_64; do
        cp "$work/artifacts/experimental-j2v8-source-$abi/source-build.json" "$work/staged/$abi/"
    done
    printf '%s\n' "$run" > "$work/staged/source-run.txt"
    rm -rf "$J2V8_SOURCE_DIR_PATH"
    mv "$work/staged" "$J2V8_SOURCE_DIR_PATH"
    rm -rf "$work"
    log "J2V8 source build of run $run staged in ${J2V8_SOURCE_DIR_PATH#$ROOT_DIR/}; builds use it from now on (J2V8_SOURCE=0 opts out)."
}

run_release_gradle() {
    local keys_file strip_tool
    keys_file="$(private_keys_file)" || return 1
    strip_tool="$(find_native_strip_tool || true)"
    local -a strip_args=()
    [[ -n "$strip_tool" ]] && strip_args+=("-PRELEASE_STRIP_TOOL=$strip_tool")
    if [[ -n "$keys_file" ]]; then
        strip_args+=("-PprivateKeysFile=$keys_file")
        log "Private build: account keys from $keys_file are built in (do not publish this APK)"
    fi
    run_gradle "${strip_args[@]}" "$@"
}

trap 'exit 130' INT
trap 'exit 143' TERM

find_build_tool() {
    local tool="$1"
    if command -v "$tool" >/dev/null 2>&1; then
        command -v "$tool"
        return 0
    fi

    local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [[ -n "$sdk" && -d "$sdk/build-tools" ]]; then
        find "$sdk/build-tools" -type f -name "$tool" 2>/dev/null | sort -V | tail -n 1
        return 0
    fi
    return 1
}

prop_value() {
    local key="$1" env_name=""
    # Environment variables take precedence over keystore.properties so CI and
    # release machines can sign without a properties file on disk.
    case "$key" in
        storeFile) env_name="AMBIENT_TV_KEYSTORE_FILE" ;;
        storePassword) env_name="AMBIENT_TV_KEYSTORE_PASSWORD" ;;
        keyAlias) env_name="AMBIENT_TV_KEY_ALIAS" ;;
        keyPassword) env_name="AMBIENT_TV_KEY_PASSWORD" ;;
    esac
    if [[ -n "$env_name" && -n "${!env_name:-}" ]]; then
        printf '%s\n' "${!env_name}"
        return 0
    fi
    [[ -f "$KEYSTORE_PROPS" ]] || return 1
    sed -nE "s/^[[:space:]]*${key}[[:space:]]*=[[:space:]]*(.*)[[:space:]]*$/\\1/p" "$KEYSTORE_PROPS" | tail -n 1
}

signing_available() {
    local store_file store_password key_alias key_password
    store_file="$(prop_value storeFile || true)"
    store_password="$(prop_value storePassword || true)"
    key_alias="$(prop_value keyAlias || true)"
    key_password="$(prop_value keyPassword || true)"
    [[ -n "$store_file" && -n "$store_password" && -n "$key_alias" && -n "$key_password" ]] || return 1
    [[ "$store_file" = /* ]] || store_file="$ROOT_DIR/$store_file"
    [[ -f "$store_file" ]]
}

sign_release_apk() {
    local unsigned_apk="$1"
    local signed_apk="$2"
    local zipalign apksigner
    zipalign="$(find_build_tool zipalign || true)"
    apksigner="$(find_build_tool apksigner || true)"
    [[ -n "$zipalign" ]] || fail "zipalign not found; install Android SDK Build Tools."
    [[ -n "$apksigner" ]] || fail "apksigner not found; install Android SDK Build Tools."

    local store_file store_password key_alias key_password aligned
    store_file="$(prop_value storeFile)"
    store_password="$(prop_value storePassword)"
    key_alias="$(prop_value keyAlias)"
    key_password="$(prop_value keyPassword)"
    [[ "$store_file" = /* ]] || store_file="$ROOT_DIR/$store_file"
    aligned="${signed_apk%.apk}-aligned.apk"

    "$zipalign" -f -p 4 "$unsigned_apk" "$aligned"
    "$apksigner" sign \
        --v4-signing-enabled false \
        --ks "$store_file" \
        --ks-key-alias "$key_alias" \
        --ks-pass "pass:$store_password" \
        --key-pass "pass:$key_password" \
        --out "$signed_apk" \
        "$aligned"
    rm -f "$aligned"
    "$apksigner" verify --verbose --print-certs "$signed_apk"
}

verify_gradle_build_graph() {
    log "Verifying active Gradle build graph and SmartTube JVM targets"
    run_gradle "$@" verifySmartTubeBuildGraph
}

prepare_nnedi3_quality_ladder() {
    local required="${1:-0}"
    [[ "${SKIP_NNEDI3_VENDOR:-0}" == "1" ]] && { [[ "$required" == "1" ]] && fail "NNEDI3 vendoring was explicitly skipped." || return 0; }
    [[ -f "$NNEDI3_VENDOR_SCRIPT" ]] || { [[ "$required" == "1" ]] && fail "NNEDI3 vendor helper missing: $NNEDI3_VENDOR_SCRIPT" || { warn "NNEDI3 vendor helper missing; additional NNEDI3 presets remain unavailable."; return 0; }; }
    command -v python3 >/dev/null 2>&1 || { [[ "$required" == "1" ]] && fail "python3 is required to vendor NNEDI3 shaders." || { warn "python3 unavailable; additional NNEDI3 presets remain unavailable."; return 0; }; }
    log "Preparing complete NNEDI3 quality ladder (win8x4 plus nns256/win8x6 Expert)"
    if ! python3 "$NNEDI3_VENDOR_SCRIPT"; then
        [[ "$required" == "1" ]] && fail "Could not pre-bundle the additional NNEDI3 assets from the pinned mpv-prescalers revision."
        warn "Could not pre-bundle every additional NNEDI3 shader; unavailable presets stay out of the APK."
    fi
}

verify_frame_transport_apk() {
    local strip_tool
    strip_tool="$(find_native_strip_tool || true)"
    python3 "$ROOT_DIR/scripts/verify_frame_transport_apk.py" "$1" "$ROOT_DIR/app/src/main/jniLibs" "${@:2}" --strip-tool "$strip_tool"
}

build_debug() {
    ensure_monogram_native "${SUPPORTED_ABIS[*]}"
    prepare_nnedi3_quality_ladder
    ensure_spotify
    ensure_libretrodroid
    ensure_moonlight_sources
    ensure_librashader_native "${SUPPORTED_ABIS[*]}"
    ensure_youtube_engine
    ensure_mpv
    ensure_vlc_vulkan
    ensure_projectm
    verify_gradle_build_graph
    log "Building Ambient TV DEBUG APK"
    run_gradle assembleDebug
    mkdir -p "$DIST_DIR"
    local debug_dir="$ROOT_DIR/app/build/outputs/apk/debug"
    local src name code metadata label dest
    metadata="$(apk_output_metadata "$debug_dir")"
    { IFS= read -r src; IFS= read -r name; IFS= read -r code; } <<< "$metadata"
    if [[ -n "${AMBIENT_TV_LOCAL_BUILD_CODE:-}" ]]; then
        [[ "$code" == "$AMBIENT_TV_LOCAL_BUILD_CODE" && "$name" == "$AMBIENT_TV_LOCAL_BUILD_NAME" ]] ||
            fail "APK metadata does not match the reserved build version."
    fi
    label="$(apk_version_label "$name" "$code")"
    dest="$DIST_DIR/ambient-tv-debug-${label}.apk"
    [[ -n "$src" && -f "$src" ]] || fail "Debug APK was not created under $debug_dir"
    verify_frame_transport_apk "$src"
    cp "$src" "$dest"
    log "Debug APK: ${dest#$ROOT_DIR/}"
}

package_release_variant_output() {
    local variant="$1"
    local release_dir="$2"
    local src name code metadata
    # Select only the output AGP reports for this invocation, never an old matching filename.
    metadata="$(apk_output_metadata "$release_dir" "$variant")"
    { IFS= read -r src; IFS= read -r name; IFS= read -r code; } <<< "$metadata"
    if [[ -n "${AMBIENT_TV_LOCAL_BUILD_CODE:-}" ]]; then
        [[ "$code" == "$AMBIENT_TV_LOCAL_BUILD_CODE" && "$name" == "$AMBIENT_TV_LOCAL_BUILD_NAME" ]] ||
            fail "APK metadata does not match the reserved build version."
    fi
    [[ -n "$src" && -f "$src" ]] || fail "${variant} release APK was not created under app/build/outputs/apk/release/."
    if [[ "${MODULE_PACKAGING:-full}" == full ]]; then
        python3 "$ROOT_DIR/scripts/check_optional_shader_assets.py" \
            --source "$ROOT_DIR/app/src/main/assets/games/slang" --apk "$src"

        local expected_native_abis
        case "$(printf '%s' "$variant" | tr '[:upper:]' '[:lower:]')" in
            arm64|arm64-v8a) expected_native_abis=arm64-v8a ;;
            armv7|armeabi-v7a) expected_native_abis=armeabi-v7a ;;
            x86) expected_native_abis=x86 ;;
            x86_64) expected_native_abis=x86_64 ;;
            universal) expected_native_abis=arm64-v8a,armeabi-v7a,x86,x86_64 ;;
            *) fail "Unknown native APK variant: $variant" ;;
        esac
        verify_frame_transport_apk "$src" "$expected_native_abis"
    fi
    local suffix label
    suffix="$(printf '%s' "$variant" | tr '[:upper:]' '[:lower:]')"
    label="$(apk_version_label "$name" "$code")"
    local prefix="${APK_NAME_PREFIX:-}"
    if [[ -z "$prefix" ]]; then
        case "${MODULE_PACKAGING:-full}" in
            full) prefix=ambient-tv-full ;;
            modular) prefix=ambient-tv-modular ;;
            *) prefix=ambient-tv ;;
        esac
    fi
    local signed_dest="$DIST_DIR/${prefix}-${suffix}-${label}.apk"
    local unsigned_dest="$DIST_DIR/${prefix}-${suffix}-unsigned-${label}.apk"

    if [[ "$(basename "$src")" != *unsigned* ]]; then
        cp "$src" "$signed_dest"
        LAST_BUILT_APK="$signed_dest"
        LAST_BUILT_APK_SIGNED=1
        log "${variant} APK: ${signed_dest#$ROOT_DIR/}"
    elif signing_available; then
        log "Signing ${variant} release APK (env or keystore.properties)"
        sign_release_apk "$src" "$signed_dest"
        LAST_BUILT_APK="$signed_dest"
        LAST_BUILT_APK_SIGNED=1
        log "Signed ${variant} APK: ${signed_dest#$ROOT_DIR/}"
    else
        cp "$src" "$unsigned_dest"
        LAST_BUILT_APK="$unsigned_dest"
        LAST_BUILT_APK_SIGNED=0
        warn "No complete signing config (env or keystore.properties) found; ${variant} APK remains unsigned."
        log "Unsigned ${variant} APK: ${unsigned_dest#$ROOT_DIR/}"
    fi
    keep_r8_mapping "$suffix" "$label"
}

# Crash and ANR reports from release builds name only obfuscated classes
# ("r8-map-id-<hash>"); retrace needs exactly this build's mapping. R8 overwrites
# its mapping on every build, so keep one copy per packaged APK. AGP 9 publishes
# only a partitioned mapping.prt in outputs/; the plain text mapping stays in the
# R8 task's intermediates, so look there too.
keep_r8_mapping() {
    local suffix="$1" label="$2"
    local mapping="" candidate
    for candidate in \
        "$ROOT_DIR/app/build/outputs/mapping/release/mapping.txt" \
        "$ROOT_DIR/app/build/intermediates/mapping/release/minifyReleaseWithR8/mapping.txt"; do
        # A leftover outputs/ copy from an older AGP must not shadow this build's mapping.
        if [[ -s "$candidate" && ( -z "$mapping" || "$candidate" -nt "$mapping" ) ]]; then mapping="$candidate"; fi
    done
    if [[ -z "$mapping" ]]; then
        warn "No R8 mapping found; crash stacks of this build cannot be resolved."
        return 0
    fi
    local id dest
    id="$(sed -nE 's/^# pg_map_id: ([0-9a-f]+).*/\1/p' "$mapping" | head -n 1)"
    mkdir -p "$DIST_DIR/mappings"
    dest="$DIST_DIR/mappings/ambient-tv-${suffix}-${label}${id:+-${id:0:12}}.txt"
    cp "$mapping" "$dest"
    log "R8 mapping: ${dest#$ROOT_DIR/}"
}

prune_r8_mappings() {
    local mapping filename suffix label id prefix
    for mapping in "$DIST_DIR"/mappings/ambient-tv-*.txt; do
        [[ -f "$mapping" && ! -L "$mapping" ]] || continue
        filename="${mapping##*/}"
        if [[ ! "$filename" =~ ^ambient-tv-(arm64|arm64-v8a|armv7|armeabi-v7a|x86|x86_64|universal)-(.+)\.txt$ ]]; then
            continue
        fi
        suffix="${BASH_REMATCH[1]}"
        label="${BASH_REMATCH[2]}"
        id="$(sed -nE '/^# pg_map_id: [0-9a-f]+/ { s/^# pg_map_id: ([0-9a-f]+).*/\1/p; q; }; /^#/!q' "$mapping")"
        [[ -z "$id" ]] || label="${label%-${id:0:12}}"
        for prefix in ambient-tv ambient-tv-full ambient-tv-modular; do
            if [[ -f "$DIST_DIR/$prefix-$suffix-$label.apk" ||
                  -f "$DIST_DIR/$prefix-$suffix-unsigned-$label.apk" ]]; then
                continue 2
            fi
        done
        rm -- "$mapping"
        log "Removed R8 mapping without a local APK: ${mapping#$ROOT_DIR/}"
    done
}

# Only APKs produced by this invocation are eligible; stale dist artifacts must not leak in.
UPDATE_APKS=()
UPDATE_ABIS=()
generate_release_update_manifest() {
    local output="$DIST_DIR/update.json"
    [[ "${MODULE_PACKAGING:-full}" != modular ]] || output="$DIST_DIR/update-modular.json"
    rm -f "$output"
    if [[ "${MODULE_PACKAGING:-full}" == modular-preview ]]; then
        log "Preview build: do not generate a stable self-update manifest"
        return 0
    fi
    local apk
    for apk in "${UPDATE_APKS[@]}"; do
        if [[ "$apk" == *-unsigned-* ]]; then
            warn "Update manifest not generated: configure release signing first."
            return 0
        fi
    done
    local aapt2 apksigner expected
    aapt2="$(find_build_tool aapt2)"
    apksigner="$(find_build_tool apksigner)"
    [[ -n "$aapt2" && -n "$apksigner" ]] || fail "aapt2 and apksigner are required for the update manifest."
    expected="$(IFS=,; printf '%s' "${UPDATE_ABIS[*]}")"
    python3 "$ROOT_DIR/scripts/generate_update_manifest.py" --output "$output" \
        --aapt2 "$aapt2" --apksigner "$apksigner" --expected-abis "$expected" --packaging "${MODULE_PACKAGING:-full}" "${UPDATE_APKS[@]}"
}

build_release_variant() {
    prepare_nnedi3_quality_ladder
    local variant="$1"
    local abi_mode="$2"
    UPDATE_APKS=()
    UPDATE_ABIS=("$abi_mode")
    rm -f "$DIST_DIR/update.json"

    ensure_monogram_native "$abi_mode"
    ensure_spotify
    ensure_libretrodroid
    ensure_moonlight_sources
    ensure_librashader_native "$abi_mode"
    ensure_youtube_engine
    ensure_mpv
    ensure_vlc_vulkan
    ensure_projectm
    verify_gradle_build_graph -PAPK_ABI="$abi_mode"
    log "Building Ambient TV ${variant} RELEASE APK"
    run_release_gradle :app:packageRelease -PAPK_ABI="$abi_mode"
    mkdir -p "$DIST_DIR"

    package_release_variant_output "$variant" "$ROOT_DIR/app/build/outputs/apk/release"
    UPDATE_APKS+=("$LAST_BUILT_APK")
    generate_release_update_manifest
    prune_r8_mappings
}

find_adb_binary() {
    if command -v adb >/dev/null 2>&1; then
        command -v adb
        return 0
    fi
    local candidate
    for candidate in \
        "${ANDROID_HOME:-}/platform-tools/adb" \
        "${ANDROID_SDK_ROOT:-}/platform-tools/adb" \
        "$HOME/Android/Sdk/platform-tools/adb"; do
        [[ -n "$candidate" && -x "$candidate" ]] && { printf '%s\n' "$candidate"; return 0; }
    done
    return 1
}

normalize_adb_target() {
    local target="$1"
    [[ "$target" == *:* ]] && printf '%s\n' "$target" || printf '%s:5555\n' "$target"
}

deploy_apk_nonfatal() {
    local apk="$1"
    local raw_target="${2:-${ADB_DEVICE:-}}"

    if [[ -z "$raw_target" ]]; then
        warn "ADB deploy skipped: no ADB_DEVICE configured."
        return 0
    fi
    if [[ "${LAST_BUILT_APK_SIGNED:-0}" != "1" ]]; then
        warn "ADB deploy skipped: release APK is unsigned. Configure keystore.properties first."
        return 0
    fi

    local adb
    adb="$(find_adb_binary || true)"
    if [[ -z "$adb" ]]; then
        warn "ADB deploy skipped: adb was not found in PATH or Android SDK platform-tools."
        return 0
    fi

    local target
    target="$(normalize_adb_target "$raw_target")"
    log "ADB target: $target"

    local output rc
    set +e
    output="$($adb connect "$target" 2>&1)"; rc=$?
    set -e
    if (( rc != 0 )) || { [[ "$output" != *connected* ]] && [[ "$output" != *already* ]]; }; then
        warn "ADB deploy skipped: $target is not reachable (${output:-adb connect failed})."
        return 0
    fi

    set +e
    output="$($adb -s "$target" get-state 2>&1)"; rc=$?
    set -e
    if (( rc != 0 )) || [[ "$output" != *device* ]]; then
        warn "ADB deploy skipped: $target is not in device state (${output:-unknown state})."
        return 0
    fi

    log "Installing $(basename "$apk") to $target"
    set +e
    output="$($adb -s "$target" install -r "$apk" 2>&1)"; rc=$?
    set -e
    if (( rc == 0 )) && [[ "$output" == *Success* ]]; then
        log "ADB install successful."
        # adb install ignores the APK's baseline profile until the device's idle dexopt (days on a
        # TV box), so menus stutter meanwhile. Write the profile and compile with it right away.
        local pkg="com.ambient.tv"
        $adb -s "$target" shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE \
            -n "$pkg/androidx.profileinstaller.ProfileInstallReceiver" >/dev/null 2>&1 || true
        set +e
        output="$($adb -s "$target" shell cmd package compile -f -m speed-profile "$pkg" 2>&1)"; rc=$?
        set -e
        if (( rc == 0 )) && [[ "$output" == *Success* ]]; then
            log "Compiled with the baseline profile."
        else
            warn "Profile compilation failed (${output:-no output}); the app works, it may stutter until the device compiles it."
        fi
    else
        warn "ADB install failed, but build remains successful: ${output:-adb install failed}"
    fi
}

build_release_variant_adb() {
    local variant="$1"
    local build_task="$2"
    local cli_target="${3:-}"

    build_release_variant "$variant" "$build_task"
    deploy_apk_nonfatal "$LAST_BUILT_APK" "${cli_target:-${ADB_DEVICE:-}}"
}

build_release() {
    local abi_mode="${1:-all}"
    local -x MOONLIGHT_NATIVE="${MOONLIGHT_NATIVE-1}"
    local -a variants=(ARM64 ARMV7 X86 X86_64)
    local -a release_abis=("${SUPPORTED_ABIS[@]}")
    if [[ "$abi_mode" == arm-only ]]; then
        variants=(ARM64 ARMV7)
        release_abis=(arm64-v8a armeabi-v7a)
        # Bash locals are dynamically scoped: every preparation and cache check
        # in this release sees the same ABI set. Environment overrides are also
        # local to the function, so subsequent full builds remain unchanged.
        # Native runtimes (MPV/FFmpeg, SVP, LibVLC) read SUPPORTED_ABIS; build only what ships.
        local -a SUPPORTED_ABIS=("${release_abis[@]}")
        local -x MPV_ANDROID_ABIS="arm64 armv7l"
        local -x MPV_VULKAN_ABIS="arm64 armv7l"
        local -x PROJECTM_ABIS="arm64-v8a,armeabi-v7a"
        local -x PROJECTM_CACHE_PARTIAL=1
        local -x SPOTIFY_ABIS="${release_abis[*]}"
        local -x SVP_ABIS="${release_abis[*]}"
        local -x VLC_VULKAN_ABIS="${release_abis[*]}"
    fi
    # Full release APKs ship Monogram. Debug and single-ABI release stay opt-in.
    if [[ -z "${MONOGRAM_NATIVE+x}" ]]; then
        export MONOGRAM_NATIVE=1
        log "Including pinned Monogram MTProto in this release (GPL-3.0-only). Set MONOGRAM_NATIVE=0 to leave it out."
    fi
    ensure_monogram_native "${release_abis[*]}"
    UPDATE_APKS=()
    UPDATE_ABIS=("${release_abis[@]}")
    rm -f "$DIST_DIR/update.json" "$DIST_DIR/update-modular.json"
    prepare_nnedi3_quality_ladder
    ensure_spotify
    ensure_libretrodroid
    ensure_moonlight_sources
    ensure_librashader_native "${release_abis[*]}"
    ensure_youtube_engine
    ensure_mpv
    ensure_vlc_vulkan
    ensure_projectm
    verify_gradle_build_graph -PAPK_ABI="$abi_mode"
    log "Building Ambient TV RELEASE APKs (${release_abis[*]})"
    run_release_gradle :app:packageRelease -PAPK_ABI="$abi_mode" -PMONOGRAM_NATIVE="$MONOGRAM_NATIVE"
    mkdir -p "$DIST_DIR"

    local release_dir="$ROOT_DIR/app/build/outputs/apk/release"
    local variant
    for variant in "${variants[@]}"; do
        package_release_variant_output "$variant" "$release_dir"
        UPDATE_APKS+=("$LAST_BUILT_APK")
    done
    if [[ "${MODULE_PACKAGING:-full}" != full ]]; then
        local audit_abis
        audit_abis="$(IFS=,; printf '%s' "${release_abis[*]}")"
        local -a module_audit_args=(--expected-abis "$audit_abis")
        if [[ "${SKIP_VLC_VULKAN:-0}" != 1 ]]; then
            module_audit_args+=(--expect-vlc-external)
        fi
        if [[ "${LIBRETRO_DEX_MODULE:-0}" == 1 ]]; then
            module_audit_args+=(--expect-libretro-dex)
        fi
        python3 "$ROOT_DIR/scripts/check_modular_preview_apk.py" "${module_audit_args[@]}" "${UPDATE_APKS[@]}"
    fi
    generate_release_update_manifest
    prune_r8_mappings
}

# Full and Modular APKs of one source state plus the module bundles made from the Full
# APKs (the engines the Modular APK leaves out). The bundles are signed with the APK key;
# the app installs them from a file (Settings → About → System libraries → Install from file).
MODULAR_LOCAL_DIR="$DIST_DIR/modular-local"
MODULE_BUNDLE_DIR="$MODULAR_LOCAL_DIR/modules"
build_modular_local() {
    local abi_mode="all"
    case "${1:-}" in
        ""|all) ;;
        arm|arm-only) abi_mode=arm-only ;;
        *) fail "Usage: $0 modular-local [arm]" ;;
    esac
    command -v python3 >/dev/null 2>&1 || fail "python3 is required"
    command -v openssl >/dev/null 2>&1 || fail "openssl is required to sign the module bundles"
    command -v keytool >/dev/null 2>&1 || fail "keytool (JDK) is required to read the signing key"
    command -v readelf >/dev/null 2>&1 || fail "readelf (binutils) is required to check module libraries"
    # The app trusts a local module catalog only when it carries the APK's own signature.
    signing_available || fail "Module bundles need the release signing key (keystore.properties or AMBIENT_TV_KEYSTORE_*)."
    local keystore alias store_password key_password
    keystore="$(prop_value storeFile)"
    [[ "$keystore" = /* ]] || keystore="$ROOT_DIR/$keystore"
    alias="$(prop_value keyAlias)" store_password="$(prop_value storePassword)" key_password="$(prop_value keyPassword)"
    rm -rf "$MODULAR_LOCAL_DIR"
    if j2v8_source_active; then
        log "SmartTube J2V8: source build of CI run $(cat "$J2V8_SOURCE_DIR_PATH/source-run.txt") (16 KiB)"
    else
        warn "SmartTube J2V8: legacy prebuilt (4 KiB); its armv7/x86 module bundles are left out. ./build.sh j2v8-source stages the source build."
    fi

    # 1) Full: every engine bundled; the module packages are taken from exactly these APKs.
    # Plain subshells (never "( … ) || fail"): errexit must stay active inside the builds.
    local -a full_apks full_abis
    (
        export MODULE_PACKAGING=full APK_NAME_PREFIX=ambient-tv-full
        DIST_DIR="$MODULAR_LOCAL_DIR/full"
        build_release "$abi_mode"
        # Isolated adapter DEX of the same class graph (Monogram, SmartTube, LibretroDroid).
        local -a exports=()
        local smarttube=0
        # Same condition as settings.gradle.kts for the :youtubeapi project (SmartTube bundled).
        [[ -d "$ROOT_DIR/third_party/smarttube/MediaServiceCore/youtubeapi/src/main" &&
            -d "$ROOT_DIR/third_party/smarttube/SharedModules/sharedutils/src/main" ]] && smarttube=1
        rm -rf "$ROOT_DIR/app/build/outputs/system-modules/"{monogram,smarttube,libretrodroid}-dex
        [[ "${MONOGRAM_NATIVE:-0}" == 1 ]] && exports+=(:app:exportMonogramAdapterDex)
        [[ "$smarttube" == 1 ]] && exports+=(:app:exportSmartTubeAdapterDex)
        [[ "${LIBRETRO_DEX_MODULE:-0}" == 1 ]] && exports+=(:app:exportLibretroAdapterDex)
        if (( ${#exports[@]} )); then
            log "Exporting isolated adapter DEX (${exports[*]})"
            run_release_gradle "${exports[@]}" -PAPK_ABI="$abi_mode" -PMONOGRAM_NATIVE="${MONOGRAM_NATIVE:-0}"
        fi
        printf '%s\n' "${UPDATE_APKS[@]}" > "$MODULAR_LOCAL_DIR/.full-apks"
        printf '%s\n' "${UPDATE_ABIS[@]}" > "$MODULAR_LOCAL_DIR/.full-abis"
    )
    mapfile -t full_apks < "$MODULAR_LOCAL_DIR/.full-apks"
    mapfile -t full_abis < "$MODULAR_LOCAL_DIR/.full-abis"
    rm -f "$MODULAR_LOCAL_DIR/.full-apks" "$MODULAR_LOCAL_DIR/.full-abis"
    local apk
    for apk in "${full_apks[@]}"; do
        [[ "$apk" != *-unsigned-* ]] || fail "Full APKs are unsigned; module bundles would not match them."
    done

    # 2) Module bundles: use the same signed build stamp as the Full APKs, not the packaging time.
    local label
    label="$(basename "${full_apks[0]}" .apk)"
    label="${label#ambient-tv-full-}"
    label="${label#*-}"  # the ABI (arm64, armv7, x86, x86_64)
    label="${label//[^A-Za-z0-9._-]/_}"
    label="${label:0:40}"
    local -a bundle_args=()
    for apk in "${full_apks[@]}"; do bundle_args+=(--apk "$apk"); done
    [[ -f "$ROOT_DIR/app/libs/libvlc-vulkan.aar" ]] && bundle_args+=(--vlc-aar "$ROOT_DIR/app/libs/libvlc-vulkan.aar")
    [[ -f "$ROOT_DIR/app/build/outputs/system-modules/monogram-dex/classes.dex" ]] &&
        bundle_args+=(--monogram-dex-dir "$ROOT_DIR/app/build/outputs/system-modules/monogram-dex")
    [[ -f "$ROOT_DIR/app/build/outputs/system-modules/smarttube-dex/classes.dex" ]] &&
        bundle_args+=(--smarttube-dex-dir "$ROOT_DIR/app/build/outputs/system-modules/smarttube-dex")
    if [[ "${LIBRETRO_DEX_MODULE:-0}" == 1 ]]; then
        bundle_args+=(--libretrodroid-dex-dir "$ROOT_DIR/app/build/outputs/system-modules/libretrodroid-dex")
    fi
    [[ -n "${MODULE_BUNDLE_ONLY:-}" ]] && bundle_args+=(--only "$MODULE_BUNDLE_ONLY")
    log "Packaging module bundles (${full_abis[*]}) signed with $(basename "$keystore")"
    AMBIENT_TV_KEYSTORE_PASSWORD="$store_password" AMBIENT_TV_KEY_PASSWORD="$key_password" \
        python3 "$ROOT_DIR/scripts/build_local_modules.py" "${bundle_args[@]}" --abis "${full_abis[*]}" \
        --output "$MODULE_BUNDLE_DIR" --version "$AMBIENT_TV_MODULE_BUILD_VERSION" --label "$label" \
        --keystore "$keystore" --alias "$alias" || fail "Module bundles could not be built."

    # 3) Modular: the same app without the packaged engines.
    (
        # Preview packaging: a local build has no reviewed stable Modular update channel.
        export MODULE_PACKAGING=modular-preview MONOGRAM_NATIVE=0 APK_NAME_PREFIX=ambient-tv-modular
        DIST_DIR="$MODULAR_LOCAL_DIR/modular"
        build_release "$abi_mode"
    )
    log "Modular build with modules: ${MODULAR_LOCAL_DIR#$ROOT_DIR/}"
    log "Install a Modular APK, then the bundle for its ABI: ./build.sh modules-push [adb-ip[:port]] copies them to Download; in the app: Settings → About → System libraries → Install from file."
}

# Copies module bundles (from modular-local) to the device's Download folder.
push_module_bundles() {
    local -a bundles=("$MODULE_BUNDLE_DIR"/ambient-tv-modules-*.zip)
    [[ -e "${bundles[0]}" ]] || fail "No module bundles in ${MODULE_BUNDLE_DIR#$ROOT_DIR/}; run ./build.sh modular-local first."
    push_to_device_downloads "${1:-}" "${bundles[@]}"
    log "Install in the app: Settings → About → System libraries → Install from file → Device storage → Download."
}

# One-command release (docs/github-releases.md): Full + Modular APKs, the engine modules made
# from exactly these Full APKs, and the language packs, built here; then published as drafts
# and made public together by the "Finalize full release" workflow only when all succeeded.
FULL_RELEASE_DIR="$DIST_DIR/full-release"
retry_network() {
    local attempts="$1" n=1 delay=5
    shift
    until "$@"; do
        (( n < attempts )) || return 1
        warn "Network step failed ($1 …), retry $n/$((attempts - 1)) in ${delay}s"
        sleep "$delay"
        n=$((n + 1)) delay=$((delay * 2))
    done
}

full_release() {
    [[ "${1:-}" == --reviewed && $# -eq 1 ]] ||
        fail "Usage: $0 full-release --reviewed (confirms the device check of this main state; it publishes Full, Modular, the engine modules and the language packs)"
    [[ -n "${AMBIENT_TV_LOCAL_BUILD_CODE:-}" ]] || fail "full-release reserves its version through the local build counter; run it as ./build.sh full-release --reviewed"
    local tool
    for tool in gh git python3 openssl keytool readelf; do
        command -v "$tool" >/dev/null 2>&1 || fail "$tool is required for full-release"
    done
    gh auth status >/dev/null 2>&1 || fail "gh is not signed in (gh auth login)."
    signing_available || fail "full-release needs the release signing key (keystore.properties or AMBIENT_TV_KEYSTORE_*)."
    [[ -s "$ROOT_DIR/cores/signing-public.pem" ]] || fail "cores/signing-public.pem is missing (module catalogs are verified with it)."
    # Modules record the commit as their provenance: build only a clean, pushed main.
    [[ -z "$(git -C "$ROOT_DIR" status --porcelain --untracked-files=no)" ]] ||
        fail "Commit or stash local changes first: the release records the commit it was built from."
    local sha
    sha="$(git -C "$ROOT_DIR" rev-parse HEAD)"
    log "Stage 1/6: sources and downloads"
    retry_network 5 git -C "$ROOT_DIR" fetch --quiet origin main || fail "origin/main could not be fetched (network)."
    [[ "$(git -C "$ROOT_DIR" rev-parse FETCH_HEAD)" == "$sha" ]] ||
        fail "HEAD ${sha:0:9} is not origin/main; check out and pull main first."
    local buildscripts="$ROOT_DIR/.native/mpv-android/buildscripts"
    if [[ -f "$buildscripts/include/depinfo.sh" ]]; then
        # Built mpv dependencies keep their original archives for the module's corresponding source.
        retry_network 4 bash "$ROOT_DIR/scripts/pin_mpv_deps.sh" retain "$buildscripts" ||
            fail "The original mpv source archives could not be downloaded (network); run again."
    fi
    python3 "$ROOT_DIR/scripts/reconcile_moonlight_module_host.py" --check || fail "Moonlight module host check failed."
    local aapt2 apksigner
    aapt2="$(find_build_tool aapt2)" apksigner="$(find_build_tool apksigner)"
    [[ -n "$aapt2" && -n "$apksigner" ]] || fail "aapt2 and apksigner (Android build-tools) are required."
    local keystore alias store_password key_password
    keystore="$(prop_value storeFile)"
    [[ "$keystore" = /* ]] || keystore="$ROOT_DIR/$keystore"
    alias="$(prop_value keyAlias)" store_password="$(prop_value storePassword)" key_password="$(prop_value keyPassword)"

    rm -rf "$FULL_RELEASE_DIR"
    mkdir -p "$FULL_RELEASE_DIR"
    # Every engine of a published Full APK: Moonlight, mpv with its kept source archives and
    # Monogram (build_release's default for Full, so an exported MONOGRAM_NATIVE=0 is cleared).
    export MOONLIGHT_NATIVE=1 MPV_RETAIN_SOURCE_ARCHIVES=1
    log "Stage 2/6: Full APKs"
    (
        unset MONOGRAM_NATIVE
        export MODULE_PACKAGING=full APK_NAME_PREFIX=ambient-tv-full
        DIST_DIR="$FULL_RELEASE_DIR/full"
        build_release
        if [[ "${SKIP_VLC_VULKAN:-0}" != 1 ]]; then
            # Keep the AAR and receipt from the Full APK build for module packaging.
            mkdir -p "$DIST_DIR/.vlc"
            cp "$ROOT_DIR/app/libs/"{libvlc-vulkan.aar,.vlc-runtime.json} "$DIST_DIR/.vlc/"
        fi
        local -a exports=(:app:exportMonogramAdapterDex)
        [[ -d "$ROOT_DIR/third_party/smarttube/MediaServiceCore/youtubeapi/src/main" &&
            -d "$ROOT_DIR/third_party/smarttube/SharedModules/sharedutils/src/main" ]] && exports+=(:app:exportSmartTubeAdapterDex)
        rm -rf "$ROOT_DIR/app/build/outputs/system-modules/"{monogram,smarttube}-dex
        run_release_gradle "${exports[@]}" -PAPK_ABI=all -PMONOGRAM_NATIVE="${MONOGRAM_NATIVE:-1}"
    )
    log "Stage 3/6: Modular APKs"
    (
        export REVIEWED_MODULAR_RELEASE=1
        export MODULE_PACKAGING=modular MONOGRAM_NATIVE=0 APK_NAME_PREFIX=ambient-tv-modular
        DIST_DIR="$FULL_RELEASE_DIR/modular"
        build_release
    )
    python3 "$ROOT_DIR/scripts/verify_paired_apk_release.py" --full "$FULL_RELEASE_DIR/full" \
        --modular "$FULL_RELEASE_DIR/modular" --aapt2 "$aapt2" --apksigner "$apksigner" ||
        fail "Full and Modular APKs do not match (version, signature or shared native files)."
    local -a full_apks=("$FULL_RELEASE_DIR"/full/ambient-tv-full-arm64-*.apk)
    [[ ${#full_apks[@]} == 1 && -f "${full_apks[0]}" ]] || fail "Expected one signed arm64 Full APK."
    local label
    label="$(basename "${full_apks[0]}" .apk)"
    label="${label#ambient-tv-full-arm64-}"

    log "Stage 4/6: engine modules from the Full APKs"
    # Versioned like the GitHub build's modules: by a GitHub run of this commit (release-id.yml).
    local run_id
    run_id="$(python3 "$ROOT_DIR/scripts/full_release.py" reserve --repo seinist/ambient-tv --sha "$sha")" ||
        fail "No release ID from GitHub (network, or main moved during the build)."
    [[ "$run_id" =~ ^[1-9][0-9]{0,17}$ ]] || fail "Unexpected release ID: $run_id"
    # Same order as the GitHub release build: the Moonlight sources sit in the Full dist while
    # the module candidates are made, then go to the app release as one archive.
    python3 "$ROOT_DIR/scripts/package_moonlight_sources.py" --dist "$FULL_RELEASE_DIR/full" ||
        fail "Moonlight corresponding sources could not be packaged."
    tar -C "$FULL_RELEASE_DIR/full" -czf "$FULL_RELEASE_DIR/moonlight-sources.tar.gz" moonlight-sources
    python3 "$ROOT_DIR/scripts/full_release.py" candidates --full "$FULL_RELEASE_DIR/full" \
        --out "$FULL_RELEASE_DIR/modules" --sha "$sha" --run-id "$run_id" --aapt2 "$aapt2" --apksigner "$apksigner" ||
        fail "Module candidates could not be built."
    rm -rf "$FULL_RELEASE_DIR/full/moonlight-sources"

    log "Stage 5/6: language packs"
    AMBIENT_TV_KEYSTORE_PASSWORD="$store_password" AMBIENT_TV_KEY_PASSWORD="$key_password" \
        python3 "$ROOT_DIR/scripts/lang_packs.py" build all --out "$FULL_RELEASE_DIR/lang-packs" \
        --keystore "$keystore" --alias "$alias" --app-version "$label" || fail "Language packs could not be built."
    python3 -c 'import json, sys; json.dump({"commit": sys.argv[1], "label": sys.argv[2], "runId": sys.argv[3]}, open(sys.argv[4], "w"))' \
        "$sha" "$label" "$run_id" "$FULL_RELEASE_DIR/release.json"

    log "Stage 6/6: publish (drafts first, public only when everything succeeded)"
    full_release_publish
}

# Upload and finalize only (repeats after a network or GitHub failure; nothing is built again).
full_release_publish() {
    [[ -s "$FULL_RELEASE_DIR/release.json" ]] || fail "No finished release build in ${FULL_RELEASE_DIR#$ROOT_DIR/}; run ./build.sh full-release --reviewed."
    command -v gh >/dev/null 2>&1 || fail "gh (GitHub CLI) is required"
    python3 "$ROOT_DIR/scripts/full_release.py" publish --dir "$FULL_RELEASE_DIR" --repo seinist/ambient-tv ||
        fail "Publishing did not finish; nothing new is public. After fixing the cause: ./build.sh full-release-publish"
}

gen_keystore() {
    command -v keytool >/dev/null 2>&1 || fail "keytool not found; install/use a full JDK 17."
    local out="${2:-keystore/release.jks}"
    [[ "$out" = /* ]] || out="$ROOT_DIR/$out"
    [[ ! -e "$out" ]] || fail "Keystore already exists: $out"
    mkdir -p "$(dirname "$out")"

    log "Generating Ambient TV release keystore"
    keytool -genkeypair -v \
        -keystore "$out" \
        -alias ambienttv \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000

    local rel="$out"
    [[ "$out" == "$ROOT_DIR/"* ]] && rel="${out#$ROOT_DIR/}"
    cat <<EOT

Keystore created: $out

Create keystore.properties in the project root:
storeFile=$rel
storePassword=YOUR_STORE_PASSWORD
keyAlias=ambienttv
keyPassword=YOUR_KEY_PASSWORD

Keep the keystore and passwords backed up securely.
EOT
}

clean_android() {
    log "Cleaning Android build outputs"
    "$ROOT_DIR/gradlew" --no-daemon clean
    rm -rf "$DIST_DIR"
}

list_public_core_runs() {
    local repo="$1"
    command -v python3 >/dev/null 2>&1 || fail "Install Python 3 or open https://github.com/$repo/actions/workflows/cores-all.yml."
    python3 - "$repo" <<'PY_CORE_RUNS'
import json
import sys
from urllib.request import Request, urlopen

repo = sys.argv[1]
workflow = "actions/workflows/cores-all.yml"
url = f"https://api.github.com/repos/{repo}/{workflow}/runs?branch=main&per_page=20"
request = Request(url, headers={"Accept": "application/vnd.github+json", "User-Agent": "ambient-tv-build"})
try:
    with urlopen(request, timeout=15) as response:
        runs = json.load(response)["workflow_runs"]
except (OSError, ValueError, KeyError) as error:
    raise SystemExit(f"Could not retrieve Cores workflow runs ({error}). See https://github.com/{repo}/{workflow}.") from None

if not runs:
    print("No Cores workflow runs found on main.")
else:
    print(f"{'CREATED (UTC)':20}  {'RESULT':16}  {'EVENT':18}  {'COMMIT':8}  RUN")
    for run in runs:
        result = run["conclusion"] or run["status"]
        print(f"{run['created_at']:20}  {result:16}  {run['event']:18}  {run['head_sha'][:8]:8}  {run['html_url']}")
PY_CORE_RUNS
}

run_cores_command() {
    local repo="seinist/ambient-tv"
    local secret_query='.[] | select(.name == "CORES_SIGNING_KEY") | .name'
    local signing_secret
    local -a workflow=(workflow run cores-all.yml --repo "$repo" --ref main)
    local has_gh=0
    if command -v gh >/dev/null 2>&1; then has_gh=1; fi
    if [[ "$has_gh" == 0 && ( "$1" == cores || "$1" == cores-release || "$1" == cores-rename-releases ) ]]; then
        fail "For terminal access install GitHub CLI (gh), or use https://github.com/$repo/actions/workflows/cores.yml in your browser."
    fi

    case "$1" in
        cores)
            shift
            local -a inputs=(-f publish=false)
            local selected="" profile="baseline" abis="" comparison="none" core_ref="main" publish_experimental=false force_rebuild=false pgo_run_id="" pgo_sha256=""
            while [[ $# -gt 0 ]]; do
                case "$1" in
                    --profile)
                        [[ $# -ge 2 ]] || fail "--profile requires baseline, optimized, optimized-a57 or an internal diagnostic profile"
                        profile="$2"; shift 2 ;;
                    --abis)
                        [[ $# -ge 2 ]] || fail "--abis requires a comma-separated ABI list"
                        abis="$2"; shift 2 ;;
                    --pgo-run-id)
                        [[ $# -ge 2 && "$2" =~ ^[0-9]+$ ]] || fail "--pgo-run-id requires a numeric training workflow run ID"
                        pgo_run_id="$2"; shift 2 ;;
                    --pgo-sha256)
                        [[ $# -ge 2 && "$2" =~ ^[0-9a-f]{64}$ ]] || fail "--pgo-sha256 requires the exact lowercase profile SHA-256"
                        pgo_sha256="$2"; shift 2 ;;
                    --publish-experimental)
                        publish_experimental=true; shift ;;
                    --force)
                        force_rebuild=true; shift ;;
                    --comparison)
                        [[ $# -ge 2 ]] || fail "--comparison requires baseline-thinlto or o3-o3-thinlto"
                        comparison="$2"; shift 2 ;;
                    --ref)
                        [[ $# -ge 2 && -n "$2" ]] || fail "--ref requires a branch or tag"
                        core_ref="$2"; shift 2 ;;
                    -*)
                        fail "Unknown cores option: $1" ;;
                    *)
                        [[ -z "$selected" ]] || fail "Specify core ids as one comma-separated argument"
                        selected="$1"; shift ;;
                esac
            done
            case "$profile" in baseline|optimized|optimized-a57|o3|thinlto|o3-thinlto|tune-a57|picodrive-sh2|snes9x2010-threaded|core-hotpaths|citra-arm64-jit|yabause-arm64-jit|pgo-generate|pgo-use) ;; *) fail "Unknown core profile: $profile" ;; esac
            if [[ "$profile" == pgo-generate || "$profile" == pgo-use ]]; then
                [[ "$selected" =~ ^[a-z0-9_]+$ && "$abis" =~ ^(arm64-v8a|armeabi-v7a|x86_64|x86)$ &&
                   "$publish_experimental" == false && "$comparison" == none ]] ||
                    fail "PGO requires one explicit core and ABI; artifact-only, no comparison"
                if [[ "$profile" == pgo-use ]]; then
                    [[ -n "$pgo_run_id" && -n "$pgo_sha256" ]] || fail "pgo-use requires --pgo-run-id and --pgo-sha256"
                    inputs+=(-f "pgo_run_id=$pgo_run_id" -f "pgo_sha256=$pgo_sha256")
                else
                    [[ -z "$pgo_run_id$pgo_sha256" ]] || fail "pgo-generate does not accept a training artifact"
                fi
            else
                [[ -z "$pgo_run_id$pgo_sha256" ]] || fail "PGO artifact options require --profile pgo-use"
            fi
            if [[ -n "$selected" ]]; then inputs+=(-f "cores=$selected"); fi
            if [[ -n "$abis" ]]; then inputs+=(-f "abis=$abis"); fi
            if [[ "$profile" != baseline ]]; then inputs+=(-f "profile=$profile"); fi
            case "$comparison" in none|baseline-thinlto|o3-o3-thinlto) ;; *) fail "Unknown comparison: $comparison" ;; esac
            if [[ "$comparison" != none ]]; then
                [[ "$profile" == baseline ]] || fail "Paired comparisons require the baseline profile"
                inputs+=(-f "comparison=$comparison")
            fi
            if [[ "$publish_experimental" == true ]]; then
                [[ "$core_ref" == main && ( "$profile" == optimized || "$profile" == optimized-a57 || "$profile" == citra-arm64-jit || "$profile" == yabause-arm64-jit ) && "$comparison" == none ]] || fail "Experimental release requires main, a supported signed profile, and no comparison"
                inputs+=(-f publish_experimental=true)
                if [[ "$force_rebuild" == true ]]; then inputs+=(-f force_rebuild=true); fi
            elif [[ "$force_rebuild" == true ]]; then
                fail "--force is for publishing; artifact-only runs always rebuild their selection"
            fi
            gh workflow run cores.yml --repo "$repo" --ref "$core_ref" "${inputs[@]}"
            ;;
        cores-key)
            [[ $# -eq 1 || ( $# -eq 2 && "${2:-}" == --manual ) ]] || fail "Usage: $0 cores-key [--manual]"
            if [[ "$has_gh" == 1 && "${2:-}" != --manual && "${FORCE:-0}" != 1 ]]; then
                signing_secret="$(gh secret list --repo "$repo" --json name --jq "$secret_query")"
                [[ -z "$signing_secret" ]] || fail "CORES_SIGNING_KEY already exists. Use its matching public key."
            fi
            bash "$ROOT_DIR/scripts/cores_signing_key.sh" "$repo" "${@:2}"
            ;;
        cores-release)
            [[ $# -eq 1 || ( $# -eq 2 && "${2:-}" == --force ) ]] || fail "Usage: $0 cores-release [--force]"
            gh api --silent "repos/$repo/contents/cores/signing-public.pem?ref=main" ||
                fail "The public signing key must be on GitHub main. Run $0 cores-key for initial setup, then commit and push cores/signing-public.pem."
            # Workflow dispatch can be allowed even when listing repository secrets is forbidden.
            if signing_secret="$(gh secret list --repo "$repo" --json name --jq "$secret_query" 2>/dev/null)"; then
                [[ -n "$signing_secret" ]] || fail "CORES_SIGNING_KEY is missing on GitHub. Set up core signing before publishing."
            fi
            local -a release_inputs=()
            if [[ "${2:-}" == --force ]]; then release_inputs+=(-f force_rebuild=true); fi
            gh "${workflow[@]}" "${release_inputs[@]}"
            ;;
        cores-rename-releases)
            [[ $# -eq 1 || ( $# -eq 2 && "${2:-}" == --apply ) ]] || fail "Usage: $0 cores-rename-releases [--apply]"
            local rows tag old title published status
            rows="$(gh api --paginate "repos/$repo/releases?per_page=100" --jq '.[] | select(.draft == false) | [.tag_name, (.name // ""), (.published_at // "")] | join("\u001f")')"
            while IFS=$'\x1f' read -r tag old published; do
                if title="$(bash scripts/release_titles.sh "$tag" "$published")"; then
                    :
                else
                    status=$?
                    [[ "$status" == 1 ]] || return "$status"
                    continue
                fi
                [[ "$old" != "$title" ]] || continue
                printf '%s: %s\n' "$tag" "$title"
                if [[ "${2:-}" == --apply ]]; then
                    gh release edit "$tag" --repo "$repo" --title "$title" || return 1
                fi
            done <<< "$rows"
            ;;
        cores-status)
            [[ $# -eq 1 ]] || fail "Usage: $0 cores-status"
            if [[ "$has_gh" == 1 ]]; then
                gh run list --repo "$repo" --workflow cores-all.yml --branch main
            else
                list_public_core_runs "$repo"
            fi
            ;;
    esac
}

# UI language packs (every language except German and English; scripts/lang_packs.py).
# Built from the working tree and always signed with the release key, like the published packs:
# release APKs accept them, debug APKs do not (use LANG_BUILTIN=all for a debug build).
LANG_PACK_DIR="$DIST_DIR/lang-packs"

lang_pack_tags() {
    local -a tags=()
    local arg
    for arg in "$@"; do
        IFS=',' read -r -a parts <<< "$arg"
        tags+=("${parts[@]}")
    done
    [[ ${#tags[@]} -gt 0 ]] || tags=(all)
    printf '%s\n' "${tags[@]}"
}

build_lang_packs() {
    command -v python3 >/dev/null 2>&1 || fail "python3 is required"
    command -v openssl >/dev/null 2>&1 || fail "openssl is required to sign language packs"
    command -v keytool >/dev/null 2>&1 || fail "keytool (JDK) is required to read the signing key"
    local -a tags
    mapfile -t tags < <(lang_pack_tags "$@")
    # Only the release key signs packs, locally as on GitHub: a pack must never be trusted by
    # an APK signed with another (e.g. the shared, public debug) key.
    [[ "${DEBUG:-0}" != 1 ]] || fail "Language packs are signed with the release key only; DEBUG=1 is no longer supported. Debug APKs: LANG_BUILTIN=all ./build.sh debug."
    signing_available || fail "Language packs need the release signing key (keystore.properties or AMBIENT_TV_KEYSTORE_*)."
    local keystore alias store_password key_password
    keystore="$(prop_value storeFile)"
    [[ "$keystore" = /* ]] || keystore="$ROOT_DIR/$keystore"
    alias="$(prop_value keyAlias)" store_password="$(prop_value storePassword)" key_password="$(prop_value keyPassword)"
    rm -rf "$LANG_PACK_DIR"
    log "Building language packs (${tags[*]}) signed with $(basename "$keystore")"
    AMBIENT_TV_KEYSTORE_PASSWORD="$store_password" AMBIENT_TV_KEY_PASSWORD="$key_password" \
        python3 "$ROOT_DIR/scripts/lang_packs.py" build "${tags[@]}" --out "$LANG_PACK_DIR" \
        --keystore "$keystore" --alias "$alias" --app-version "local" || fail "Language packs could not be built"
}

# Copies files to /sdcard/Download of the device (argument or ADB_DEVICE, else the only one).
push_to_device_downloads() {
    local requested="$1"
    shift
    local adb target
    adb="$(find_adb_binary || true)"
    [[ -n "$adb" ]] || fail "adb was not found in PATH or Android SDK platform-tools"
    local -a device=()
    requested="${requested:-${ADB_DEVICE:-}}"
    if [[ -n "$requested" ]]; then
        target="$(normalize_adb_target "$requested")"
        "$adb" connect "$target" >/dev/null 2>&1 || true
        device=(-s "$target")
    fi
    local file
    for file in "$@"; do
        "$adb" "${device[@]}" push "$file" /sdcard/Download/ >/dev/null || fail "adb push failed for $(basename "$file")"
    done
    log "Copied to /sdcard/Download: $(for file in "$@"; do basename "$file"; done | paste -sd ' ' -)"
}

push_lang_packs() {
    push_to_device_downloads "" "$LANG_PACK_DIR"/*.zip
    log "Install in the app: Settings → Language → Install language pack from file → Device storage → Download."
}

publish_lang_packs() {
    local app_tag="${1:-}"
    [[ "$app_tag" =~ ^v[0-9][0-9A-Za-z._+-]*$ ]] || fail "Usage: $0 lang-packs-publish <app-release-tag, e.g. v1.0.123>"
    command -v gh >/dev/null 2>&1 || fail "gh (GitHub CLI) is required"
    # Signed on GitHub with the release keystore secrets, from the tag's texts.
    gh workflow run lang-packs.yml --repo seinist/ambient-tv --ref main -f tag="$app_tag"
    log "Started. Watch: gh run list --repo seinist/ambient-tv --workflow lang-packs.yml"
}

print_usage() {
    cat <<EOT
Usage: $0 <command> [args]

Android: debug, release, release-full, release-arm, release-modular, release-modular-preview, arm64, armv7, x86, x86_64, all, clean, gen-keystore
Modular with modules (local, no GitHub):
  modular-local [arm]              Full + Modular APKs and signed module bundles in dist/modular-local
                                   (MODULE_BUNDLE_ONLY=mpv,svp limits the bundles)
  modules-push [adb-ip[:port]]     Copy the module bundles to /sdcard/Download; install them in the app:
                                   Settings → About → System libraries → Install from file
  j2v8-source [run-id]             Stage the verified J2V8 source build (16 KiB, CI j2v8-source-build.yml)
                                   in third_party/j2v8-source; later builds use it (J2V8_SOURCE=0 opts out)
Release (local build, published together on GitHub):
  full-release --reviewed          Full + Modular APKs, every engine module and the language packs;
                                   uploaded as drafts, public only when all parts are verified and signed
  full-release-publish             Repeat only the upload/publish step (e.g. after a network error)
Deploy: arm64-adb, armv7-adb, x86-adb, x86_64-adb [adb-ip[:port]]
Native: youtube-engine, spotify, clean-spotify, mpv, clean-mpv, svp,
        nnedi3-shaders, projectm, clean-projectm, monogram
Cache: cache-status, clean-native [--dry-run] [--all] (managed VLC and Monogram caches)
Language packs (all UI languages except German/English; published by GitHub only for a released app):
  lang-packs [tag[,tag...]|all]       Build packs signed with the release key into dist/lang-packs
  lang-packs-push [tag[,tag...]|all]  Build and copy them to /sdcard/Download via adb (ADB_DEVICE)
  lang-packs-publish <v-tag>          Run the GitHub workflow for an already published app release
  LANG_BUILTIN=all ./build.sh ...     APK with every language built in (no packs needed)
Maven: deps-check [key], deps-update [key], build-deps [key]
       check-deps / update-deps remain legacy aliases
       build-deps validates changes and restores the previous catalog on failure.
       MAVEN_CHANNEL=prerelease, MEDIA3_CHANNEL=prerelease, MAVEN_ALLOW_MAJOR=1
Libraries: libs-check [svp|monogram|libretro|moonlight], libs-update [svp|monogram|libretro|moonlight],
           monogram-check, monogram-update, monogram-size [abi|all]
Core pins: cores-check [id[,id...]], cores-update [--full] [id[,id...]], cores-audit [id[,id...]]
cores-update requires the CI Android NDK. It builds arm64-v8a/optimized; --full builds every public ABI and profile.
           (all by default; audit checks existing pins; no native build)

Libretro cores on GitHub Actions (main):
  cores [id[,id...]] [--profile baseline|optimized|optimized-a57|o3|thinlto|o3-thinlto|tune-a57|picodrive-sh2|snes9x2010-threaded|core-hotpaths|citra-arm64-jit|yabause-arm64-jit|pgo-generate|pgo-use] [--abis ABI[,ABI...]]
        PGO: --pgo-run-id ID --pgo-sha256 SHA256 (pgo-use only; one core and ABI)
        [--comparison baseline-thinlto|o3-o3-thinlto] [--ref branch] [--publish-experimental [--force]]
                      Build artifacts by default. --publish-experimental signs optimized, optimized-a57 or validated ARM64 JIT profiles on main.
  cores-key [--manual] Generate signing keys. Upload the secret in the browser if gh is unavailable.
                       Commit and push cores/signing-public.pem and rebuild the app to embed it.
  cores-release [--force]  Publish baseline and promote exact device-tested optimized/optimized-a57 candidates; --force rebuilds baseline and requires fresh optimized evidence.
  cores-status        Show recent Core workflow runs using gh or the public API (Python 3).
  cores-rename-releases [--apply]  Preview or update only core/shader release titles (gh).
  Release workflow    https://github.com/seinist/ambient-tv/actions/workflows/cores-all.yml
  Single profile      https://github.com/seinist/ambient-tv/actions/workflows/cores.yml
EOT
}

# Allow packaging helpers to be exercised in isolation without starting a build.
if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then
    return 0
fi

case "$MODE" in
    -h|--help|help)
        print_usage
        exit 0
        ;;
    cache-status|clean-native)
        command -v python3 >/dev/null 2>&1 || fail "python3 is required"
        shift
        if [[ "$MODE" == cache-status ]]; then
            [[ $# -eq 0 ]] || fail "Usage: $0 cache-status"
            cache_command=status
        else
            cache_command=prune
            for arg in "$@"; do
                [[ "$arg" == --dry-run || "$arg" == --all ]] ||
                    fail "Usage: $0 clean-native [--dry-run] [--all]"
            done
        fi
        cache_result=0
        for scope in vlc monogram; do
            python3 "$ROOT_DIR/scripts/native_cache.py" "$cache_command" --root "$ROOT_DIR/.native" \
                --scope "$scope" "$@" || cache_result=$?
        done
        exit "$cache_result"
        ;;
    cores|cores-key|cores-release|cores-status|cores-rename-releases)
        run_cores_command "$@"
        exit 0
        ;;
    lang-packs)
        build_lang_packs "${@:2}"
        exit 0
        ;;
    lang-packs-push)
        build_lang_packs "${@:2}"
        push_lang_packs
        exit 0
        ;;
    lang-packs-publish)
        [[ $# -eq 2 ]] || fail "Usage: $0 lang-packs-publish <app-release-tag>"
        publish_lang_packs "$2"
        exit 0
        ;;
    j2v8-source)
        [[ $# -le 2 ]] || fail "Usage: $0 j2v8-source [workflow-run-id]"
        fetch_j2v8_source "${2:-}"
        exit 0
        ;;
    modules-push)
        [[ $# -le 2 ]] || fail "Usage: $0 modules-push [adb-ip[:port]]"
        push_module_bundles "${2:-}"
        exit 0
        ;;
    full-release-publish)
        [[ $# -eq 1 ]] || fail "Usage: $0 full-release-publish"
        full_release_publish
        exit 0
        ;;
esac

if [[ "$MODE" == "deps-check" || "$MODE" == "deps-update" || "$MODE" == "check-deps" || "$MODE" == "update-deps" || "$MODE" == "build-deps" ]]; then
    command -v python3 >/dev/null 2>&1 || fail "python3 is required"
    [[ -f "$MAVEN_UPDATE_SCRIPT" ]] || fail "Missing Maven updater: $MAVEN_UPDATE_SCRIPT"
    [[ $# -le 2 ]] || fail "Usage: $0 $MODE [key]"
    dep_args=()
    [[ $# -eq 1 ]] || dep_args=("$2")
    if [[ "$MODE" == "deps-check" || "$MODE" == "check-deps" ]]; then
        python3 "$MAVEN_UPDATE_SCRIPT" --check "${dep_args[@]}"
    else
        python3 "$MAVEN_UPDATE_SCRIPT" --apply --validate "${dep_args[@]}"
    fi
    exit 0
fi
# Explicit previous core-only spelling remains a compatibility alias.
if [[ "$MODE" == "cores-check" || "$MODE" == "cores-update" || "$MODE" == "cores-audit" ||
      ( ( "$MODE" == "libs-check" || "$MODE" == "libs-update" ) && "${2:-}" == cores ) ]]; then
    command -v python3 >/dev/null 2>&1 || fail "python3 is required"
    [[ -f "$CORE_UPDATE_SCRIPT" ]] || fail "Missing core updater: $CORE_UPDATE_SCRIPT"
    core_args=()
    if [[ "$MODE" == cores-update && "${2:-}" == --full ]]; then
        [[ $# -le 3 ]] || fail "Usage: $0 $MODE [--full] [id[,id...]]"
        core_args=(--full "${@:3}")
    elif [[ "$MODE" == cores-* ]]; then
        [[ $# -le 2 ]] || fail "Usage: $0 $MODE [id[,id...]]"
        [[ $# -eq 1 ]] || core_args=("$2")
    else
        [[ $# -eq 2 ]] || fail "Usage: $0 $MODE cores"
    fi
    if [[ "$MODE" == "cores-audit" ]]; then
        python3 "$CORE_UPDATE_SCRIPT" --audit-pins "${core_args[@]}"
    elif [[ "$MODE" == *-check ]]; then
        python3 "$CORE_UPDATE_SCRIPT" --check "${core_args[@]}"
    else
        python3 "$CORE_UPDATE_SCRIPT" --apply "${core_args[@]}"
    fi
    exit 0
fi
if [[ "$MODE" == "libs-check" || "$MODE" == "lib-check" || "$MODE" == "libraries-check" ]]; then
    command -v python3 >/dev/null 2>&1 || fail "python3 is required"
    [[ -f "$LIB_UPDATE_SCRIPT" ]] || fail "Missing library updater: $LIB_UPDATE_SCRIPT"
    [[ $# -le 2 ]] || fail "Usage: $0 $MODE [svp|monogram|libretro|moonlight]"
    library_args=()
    [[ $# -eq 1 ]] || library_args=(--only "$2")
    python3 -E "$LIB_UPDATE_SCRIPT" --check "${library_args[@]}"
    exit 0
fi
if [[ "$MODE" == "libs-update" || "$MODE" == "lib-update" || "$MODE" == "libraries-update" ]]; then
    command -v python3 >/dev/null 2>&1 || fail "python3 is required"
    [[ -f "$LIB_UPDATE_SCRIPT" ]] || fail "Missing library updater: $LIB_UPDATE_SCRIPT"
    [[ $# -le 2 ]] || fail "Usage: $0 $MODE [svp|monogram|libretro|moonlight]"
    library_args=()
    [[ $# -eq 1 ]] || library_args=(--only "$2")
    python3 -E "$LIB_UPDATE_SCRIPT" --apply "${library_args[@]}"
    log "External pins updated. Review the diff and rebuild/test before committing."
    exit 0
fi

if [[ "$MODE" == "monogram-check" || "$MODE" == "monogram-update" ]]; then
    command -v python3 >/dev/null 2>&1 || fail "python3 is required"
    [[ -f "$LIB_UPDATE_SCRIPT" ]] || fail "Missing library updater: $LIB_UPDATE_SCRIPT"
    python3 -E "$LIB_UPDATE_SCRIPT" "$([[ "$MODE" == "monogram-update" ]] && echo --apply || echo --check)" --only monogram
    if [[ "$MODE" == "monogram-update" ]]; then
        log "External pins updated. Review the diff and rebuild/test before committing."
    fi
    exit 0
fi

if [[ "$MODE" == "monogram-size" ]]; then
    bash "$ROOT_DIR/scripts/measure_monogram_apk.sh" "${2:-arm64}"
    exit 0
fi

if [[ "$MODE" == "monogram" ]]; then
    [[ -f "$MONOGRAM_BUILD_SCRIPT" ]] || fail "Missing $MONOGRAM_BUILD_SCRIPT"
    bash "$MONOGRAM_BUILD_SCRIPT"
    exit 0
fi

if [[ "$MODE" == "svp" ]]; then
    # Native-only work does not need to rewrite/clean the Android Gradle graph.
    bash "$ROOT_DIR/scripts/build_svp_android.sh"
    exit 0
fi

# Reserve one version for the entire local invocation, including all APKs in "all".
# The wrapper holds an inter-process lock and commits only after this script exits successfully.
case "$MODE" in
    debug|release|release-full|release-arm|release-modular-preview|modular-local|full-release|arm64|arm64-v8a|armv7|armeabi-v7a|x86|x86_64|x86-64|arm64-adb|arm64-v8a-adb|armv7-adb|armeabi-v7a-adb|x86-adb|x86_64-adb|x86-64-adb|all)
        if [[ -z "${AMBIENT_TV_LOCAL_BUILD_CODE:-}" && -z "${CI:-}" && -z "${ORG_GRADLE_PROJECT_versionCode:-}" ]]; then
            exec python3 "$ROOT_DIR/scripts/local_build_version.py" "$ROOT_DIR" "$@"
        fi
        ;;
esac

require_project

# One chronology shared by all APKs and their extracted modules. A release
# workflow can reserve it before invoking the Full and Modular builds.
case "$MODE" in
    debug|release|release-full|release-arm|release-modular|release-modular-preview|modular-local|full-release|arm64|arm64-v8a|armv7|armeabi-v7a|x86|x86_64|x86-64|arm64-adb|arm64-v8a-adb|armv7-adb|armeabi-v7a-adb|x86-adb|x86_64-adb|x86-64-adb|all)
        if [[ -z "${AMBIENT_TV_MODULE_BUILD_VERSION:-}" ]]; then
            AMBIENT_TV_MODULE_BUILD_VERSION="$(python3 "$ROOT_DIR/scripts/system_module_version.py")" || fail "Cannot reserve module build version."
        fi
        export AMBIENT_TV_MODULE_BUILD_VERSION
        ;;
esac

case "$MODE" in
    youtube-engine|smarttube)
        ensure_libretrodroid
        ensure_youtube_engine
        ;;
    projectm)
        build_projectm 0
        ;;
    clean-projectm)
        build_projectm 1
        ;;
    debug)
        build_debug
        ;;
    release|release-full)
        export MODULE_PACKAGING=full
        build_release
        ;;
    release-arm)
        export MODULE_PACKAGING=full
        build_release arm-only
        ;;
    release-modular)
        [[ "${REVIEWED_MODULAR_RELEASE:-0}" == 1 ]] || fail "Stable Modular requires reviewed release approval."
        [[ -n "${ORG_GRADLE_PROJECT_versionCode:-}" && -n "${ORG_GRADLE_PROJECT_versionName:-}" ]] || fail "Use explicit release versionCode and versionName."
        export MODULE_PACKAGING=modular MONOGRAM_NATIVE=0
        DIST_DIR="$ROOT_DIR/dist/modular"
        build_release
        ;;
    modular-local)
        build_modular_local "${2:-}"
        ;;
    full-release)
        full_release "${@:2}"
        ;;
    release-modular-preview)
        export MODULE_PACKAGING=modular-preview
        export MONOGRAM_NATIVE=0
        DIST_DIR="$ROOT_DIR/dist/modular-preview"
        build_release
        ;;
    arm64|arm64-v8a)
        build_release_variant "ARM64" "arm64-v8a"
        ;;
    armv7|armeabi-v7a)
        build_release_variant "ARMV7" "armeabi-v7a"
        ;;
    x86)
        build_release_variant "X86" "x86"
        ;;
    x86_64|x86-64)
        build_release_variant "X86_64" "x86_64"
        ;;
    arm64-adb|arm64-v8a-adb)
        build_release_variant_adb "ARM64" "arm64-v8a" "${2:-}"
        ;;
    armv7-adb|armeabi-v7a-adb)
        build_release_variant_adb "ARMV7" "armeabi-v7a" "${2:-}"
        ;;
    x86-adb)
        build_release_variant_adb "X86" "x86" "${2:-}"
        ;;
    x86_64-adb|x86-64-adb)
        build_release_variant_adb "X86_64" "x86_64" "${2:-}"
        ;;
    all)
        build_debug
        build_release
        ;;
    spotify)
        build_spotify 0
        ;;
    clean-spotify)
        build_spotify 1
        ;;
    mpv)
        build_mpv 0
        ;;
    nnedi3|nnedi3-shaders)
        prepare_nnedi3_quality_ladder 1
        ;;
    clean-mpv)
        build_mpv 1
        ;;
    clean)
        clean_android
        ;;
    gen-keystore)
        gen_keystore "$@"
        ;;
    *)
        print_usage >&2
        exit 2
        ;;
esac
