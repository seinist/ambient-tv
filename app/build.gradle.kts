import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.net.URI
import java.util.Properties
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

fun loadProjectProperties(fileName: String): Properties = Properties().apply {
    val file = rootProject.file(fileName)
    if (file.isFile) file.reader(Charsets.UTF_8).use { load(it) }
}


val spotifyRedirectUriForBuild: String = run {
    val fromGradle = (project.findProperty("SPOTIFY_REDIRECT_URI") as? String).orEmpty().trim()
    val fromEnv = System.getenv("SPOTIFY_REDIRECT_URI").orEmpty().trim()
    val fromSpotifyFile = loadProjectProperties("spotify.properties")
        .getProperty("SPOTIFY_REDIRECT_URI", "")
        .trim()
    fromGradle.ifBlank { fromEnv }.ifBlank { fromSpotifyFile }.ifBlank { "ambienttv://spotify-auth" }
}
// HTTPS relay page for the TV QR sign-in (seinist/ambient-tv-spotify-callback, served by GitHub Pages).
// It must also be registered as a redirect URI in the Spotify app. "off" disables QR sign-in.
val spotifyQrRedirectUriForBuild: String = run {
    val fromGradle = (project.findProperty("SPOTIFY_QR_REDIRECT_URI") as? String).orEmpty().trim()
    val fromEnv = System.getenv("SPOTIFY_QR_REDIRECT_URI").orEmpty().trim()
    val fromSpotifyFile = loadProjectProperties("spotify.properties")
        .getProperty("SPOTIFY_QR_REDIRECT_URI", "")
        .trim()
    val configured = fromGradle.ifBlank { fromEnv }.ifBlank { fromSpotifyFile }
        .ifBlank { "https://seinist.github.io/ambient-tv-spotify-callback/spotify-callback.html" }
    if (configured.equals("off", ignoreCase = true)) "" else configured
}
require(spotifyQrRedirectUriForBuild.isEmpty() || URI(spotifyQrRedirectUriForBuild).scheme == "https") {
    "SPOTIFY_QR_REDIRECT_URI must be an https URL (or \"off\")"
}
val spotifyRedirectParsed = URI(spotifyRedirectUriForBuild)
require(!spotifyRedirectParsed.scheme.isNullOrBlank() && !spotifyRedirectParsed.host.isNullOrBlank()) {
    "SPOTIFY_REDIRECT_URI must contain a scheme and host"
}

/**
 * Private builds: account keys from a local KEY=VALUE file (see private-keys.env.example), set by
 * build.sh with PRIVATE_KEYS. The file is git-ignored; without it every key stays empty and the
 * app asks for them in Settings as before. Keys in an APK are readable: never publish such builds.
 */
val privateKeys: Map<String, String> = run {
    val path = (project.findProperty("privateKeysFile") as? String)?.trim().orEmpty()
    if (path.isEmpty()) return@run emptyMap()
    val file = rootProject.file(path)
    require(file.isFile) { "privateKeysFile not found: $path" }
    file.readLines().map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
        .associate { line ->
            line.substringBefore('=').trim() to line.substringAfter('=').trim().removeSurrounding("\"").removeSurrounding("'")
        }
}
val privateKeyNames = listOf(
    "SPOTIFY_CLIENT_ID", "MONOGRAM_API_ID", "MONOGRAM_API_HASH",
    "TMDB_API_KEY", "FANART_API_KEY", "OPENSUBTITLES_API_KEY",
    "SCREENSCRAPER_DEV_ID", "SCREENSCRAPER_DEV_PASSWORD", "THEGAMESDB_API_KEY",
    "SHADERTOY_API_KEY",
)
privateKeys.keys.filterNot { it in privateKeyNames }.let { unknown ->
    require(unknown.isEmpty()) { "Unknown keys in privateKeysFile: ${unknown.joinToString()}" }
}

// Shadertoy app keys are made to ship inside apps: besides privateKeysFile, the environment
// variable SHADERTOY_API_KEY (the release workflow passes the secret of that name) provides one.
// Without either, Settings asks for the user's own key.
val shadertoyEnvironmentKey: String = providers.environmentVariable("SHADERTOY_API_KEY").orNull?.trim().orEmpty()

fun quotedBuildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// Rewrites only the text between version markers in both READMEs (idempotent; no commit).
// versionName: -PversionName (release builds pass the tag without "v") or VERSION_NAME from version.properties.
// Explicit native performance experiments must never overwrite the production app.
val libretroNativeProfile = providers.gradleProperty("LIBRETRO_NATIVE_PROFILE")
    .orElse(providers.environmentVariable("LIBRETRO_NATIVE_PROFILE"))
    .orElse("baseline").get()
val libretroNativeExperiment = libretroNativeProfile != "baseline"
require(libretroNativeProfile in setOf("baseline", "o3", "thinlto", "o3-thinlto")) {
    "Unknown LIBRETRO_NATIVE_PROFILE: $libretroNativeProfile"
}
require(!libretroNativeExperiment || providers.gradleProperty("LIBRETRO_NATIVE_EXPERIMENT").orNull == "true") {
    "Native performance candidates require -PLIBRETRO_NATIVE_EXPERIMENT=true; production builds use baseline."
}

val appVersionName: String = (project.findProperty("versionName") as? String)?.trim()?.takeIf(String::isNotEmpty)
    ?: loadProjectProperties("version.properties").getProperty("VERSION_NAME", "").trim().takeIf(String::isNotEmpty)
    ?: error("version.properties must contain VERSION_NAME")
require(appVersionName.matches(Regex("[0-9A-Za-z._+-]{1,64}"))) { "versionName must be a simple version string" }

fun updateReadmeVersions(code: Int) {
    val name = appVersionName
    val badge = "https://img.shields.io/badge/Version-" +
        name.replace("-", "--").replace("_", "__").replace(" ", "%20") + "%20%28" + code + "%29-E5A00D"
    for (fileName in listOf("README.md", "README.de.md")) {
        val file = rootProject.file(fileName)
        if (!file.isFile) continue
        val before = file.readText(Charsets.UTF_8)
        val after = before
            .replace(Regex("<!-- version:start -->.*?<!-- version:end -->")) {
                "<!-- version:start -->`$name` ($code)<!-- version:end -->"
            }
            .replace(Regex("<!-- version-badge:start -->.*?<!-- version-badge:end -->", RegexOption.DOT_MATCHES_ALL)) {
                "<!-- version-badge:start -->\n\n[![Version]($badge)](#)\n\n<!-- version-badge:end -->"
            }
        if (after != before) file.writeText(after, Charsets.UTF_8)
    }
}

// versionCode comes from version.properties and goes up by one on every local build that produces
// an APK/AAB (assemble*/bundle*/install*/package* requested). Sync, tests-only, clean and CI (CI env
// set) leave it unchanged. The README version markers are updated alongside. -PversionCode=N overrides without touching the file. The file is not committed
// automatically. build.sh supplies a reserved -PversionCode and commits it after successful packaging.
val versionPropertiesFile = rootProject.file("version.properties")
val appVersionCode: Int = run {
    (project.findProperty("versionCode") as? String)?.trim()?.toIntOrNull()?.let { return@run it }
    val stored = loadProjectProperties("version.properties").getProperty("VERSION_CODE", "").trim().toIntOrNull()
        ?: error("version.properties must contain VERSION_CODE=<integer>")
    val producesArtifact = gradle.startParameter.taskNames.any { requested ->
        val name = requested.substringAfterLast(':')
        Regex("^(assemble|bundle|install|package)").containsMatchIn(name) &&
            !name.contains("UnitTest") && !name.contains("AndroidTest")
    }
    val isCi = !System.getenv("CI").isNullOrBlank()
    if (!producesArtifact || isCi) return@run stored
    val next = stored + 1
    val text = versionPropertiesFile.readText(Charsets.UTF_8)
    versionPropertiesFile.writeText(
        text.replace(Regex("(?m)^\\s*VERSION_CODE\\s*=.*$"), "VERSION_CODE=$next"),
        Charsets.UTF_8,
    )
    logger.lifecycle("versionCode $stored -> $next (version.properties)")
    updateReadmeVersions(next)
    next
}

val appDisplayName = loadProjectProperties("branding.properties")
    .getProperty("APP_DISPLAY_NAME", "Ambient TV").trim()
require(appDisplayName.isNotBlank() && appDisplayName.none { it == '\n' || it == '\r' || it == '"' || it == '\\' }) {
    "APP_DISPLAY_NAME must be a non-empty single-line name without quotes or backslashes"
}

val externalVersions = loadProjectProperties("gradle/external-versions.properties")
// Normal APKs use the extended AAR produced by build.sh. The explicit
// property still selects the isolated AAR for native CI and developer tests.
val isolatedVlc = providers.gradleProperty("VLC_AHB_EXPERIMENT").orElse("0").get() == "1"
val vulkanVlcAar = if (isolatedVlc)
    rootProject.file("native/vlc-aar/build/experimental/libvlc-vulkan-ahb-experimental.aar")
else file("libs/libvlc-vulkan.aar")
val extendedVlc = vulkanVlcAar.isFile && ZipFile(vulkanVlcAar).use {
    it.getEntry("assets/ambient-vlc-extended-v1") != null
}
require(!isolatedVlc || extendedVlc) { "Build the isolated extended AAR first with VLC_EXPERIMENTAL_AHB=1 bash scripts/build_vlc_vulkan.sh" }
val vlcAhbExperiment = extendedVlc
val vlcDoviAhbExperiment = extendedVlc
val vlcDoviFelExperiment = extendedVlc
val vlcHdrplusSpatialExperiment = extendedVlc
val vlcSvpHdrBridge = extendedVlc && ZipFile(vulkanVlcAar).use { zip ->
    zip.getEntry("assets/ambient-vlc-svp-hdr-v1")?.let { entry ->
        entry.size == 26L && zip.getInputStream(entry).bufferedReader().use { it.readText() } == "SVP HDR10PLUS FEL SCENE 1\n"
    } == true
}
// Full GameStream native core is opt-in until its authenticated Ambient TV adapter is complete.
// "1" and "true" both opt in, like MONOGRAM_NATIVE; ./build.sh passes the environment variable.
val moonlightNative = providers.gradleProperty("MOONLIGHT_NATIVE")
    .orElse(providers.environmentVariable("MOONLIGHT_NATIVE")).orElse("0").get()
    .let { it == "1" || it.equals("true", ignoreCase = true) }
// Experimental UI and discovery only until native transport and pairing are usable.
val moonlightExperimental = providers.gradleProperty("MOONLIGHT_EXPERIMENTAL")
    .orElse(providers.environmentVariable("MOONLIGHT_EXPERIMENTAL")).orElse("0").get()
    .let { it == "1" || it.equals("true", ignoreCase = true) }

// Signed as part of the APK. build.sh supplies one stamp for all ABI splits and
// paired APKs. A direct Gradle artifact build gets its own stamp; test/sync only
// use the unknown sentinel so no clock invalidates normal compilation caches.
val moduleBuildVersion = providers.environmentVariable("AMBIENT_TV_MODULE_BUILD_VERSION").orNull?.let {
    require((it.toLongOrNull() ?: 0L) in 8000946684800000L..8253402300799999L) { "Invalid module build version" }
    it
} ?: if (gradle.startParameter.taskNames.any { requested ->
    val name = requested.substringAfterLast(':')
    Regex("^(assemble|bundle|install|package)").containsMatchIn(name) &&
        !name.contains("UnitTest") && !name.contains("AndroidTest")
}) (8000000000000000L + System.currentTimeMillis()).toString() else "0"

val modulePackaging = providers.gradleProperty("MODULE_PACKAGING")
    .orElse(providers.environmentVariable("MODULE_PACKAGING")).orElse("full").get()
require(modulePackaging in setOf("full", "modular-preview", "modular")) { "Unknown MODULE_PACKAGING: $modulePackaging" }
val modularPreview = modulePackaging != "full"
val stableModular = modulePackaging == "modular"
require(!stableModular || providers.environmentVariable("REVIEWED_MODULAR_RELEASE").orNull == "1") {
    "Stable Modular packaging requires REVIEWED_MODULAR_RELEASE=1"
}
// The pinned protocol wrapper is the module seam of the native Moonlight core.
val moonlightModuleBinding = if (moonlightNative) {
    check(rootProject.findProject(":moonlight_native") != null) { "Moonlight sources are not integrated" }
    // Validate every reviewed integration seam, not only the feature flag.
    // A native build must never bypass the selected module at any entry point.
    providers.exec {
        commandLine("python3", rootProject.file("scripts/reconcile_moonlight_module_host.py").absolutePath,
            "--root", rootProject.projectDir.absolutePath, "--check")
    }.result.get().assertNormalExitValue()
    providers.exec {
        commandLine("python3", rootProject.file("scripts/patch_moonlight_module_loader.py").absolutePath,
            rootProject.file("third_party/moonlight-android").absolutePath, "--fingerprint")
    }.standardOutput.asText.get().trim().also {
        check(it.matches(Regex("[0-9a-f]{64}"))) { "Invalid Moonlight binding fingerprint" }
    }
} else ""
val libretroModuleMarker = rootProject.file("third_party/libretrodroid/.ambient-libretrodroid")
val libretroModuleJava = rootProject.file("third_party/libretrodroid/src/main/java/com/swordfish/libretrodroid/LibretroDroid.java")
val libretroModuleBinding = if (libretroModuleMarker.isFile && libretroModuleJava.isFile &&
    libretroModuleJava.readText().contains("ambient.libretrodroid.native.directory")) {
    MessageDigest.getInstance("SHA-256").let { digest ->
        digest.update(libretroModuleMarker.readBytes())
        digest.update(0.toByte())
        digest.update(libretroModuleJava.readBytes())
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
} else ""
val libretroBundled = !modularPreview || libretroModuleBinding.isBlank()
val libretroDexEnabled = providers.gradleProperty("LIBRETRO_DEX_MODULE")
    .orElse(providers.environmentVariable("LIBRETRO_DEX_MODULE")).orElse("0").get() == "1"
require(!libretroDexEnabled || libretroModuleBinding.isNotBlank()) { "Libretro DEX requires the patched frontend" }
require(!libretroDexEnabled || !stableModular) { "Libretro DEX requires preview/device validation" }
val libretroDexInputs = fileTree("src/main/java/com/ambient/tv/ui/games") {
    include("Retro*Port.kt", "BundledRetro*.kt", "LibretroModuleAdapter.kt")
}.files + setOf(file("src/main/java/com/ambient/tv/games/GameDirectContent.kt"),
    file("src/main/java/com/ambient/tv/games/RetroShaderConfig.kt"),
    file("src/main/java/com/ambient/tv/modules/SystemModuleRuntime.kt"),
    file("src/main/java/com/ambient/tv/modules/OwnedModuleDexClassLoader.kt"),
    rootProject.file("gradle/libs.versions.toml"), rootProject.file("gradle/external-versions.properties"),
    rootProject.file("scripts/export_monogram_adapter.py"), rootProject.file("scripts/strip_smarttube_classes.py"))
val libretroDexBinding = if (libretroModuleBinding.isNotBlank()) MessageDigest.getInstance("SHA-256").let { digest ->
    digest.update("ambient-libretro-dex-v1".toByteArray(Charsets.UTF_8))
    digest.update(libretroModuleBinding.toByteArray(Charsets.UTF_8))
    libretroDexInputs.sortedBy { it.relativeTo(rootProject.projectDir).invariantSeparatorsPath }.forEach {
        digest.update(it.relativeTo(rootProject.projectDir).invariantSeparatorsPath.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(it.readBytes())
        digest.update(0.toByte())
    }
    digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
} else ""
// An older custom AAR or Maven fallback must remain bundled until its Java
// load sites support the same absolute path as the system module host.
val vlcModuleBinding = if (vulkanVlcAar.isFile) ZipFile(vulkanVlcAar).use { aar ->
    val classes = aar.getEntry("classes.jar")?.let { aar.getInputStream(it).use { input -> input.readBytes() } }
        ?: error("LibVLC AAR has no Java bindings")
    val patched = ZipInputStream(classes.inputStream()).use { jar ->
        generateSequence { jar.nextEntry }.any { it.name == "org/videolan/libvlc/AmbientNativeLibraryLoader.class" }
    }
    if (patched) MessageDigest.getInstance("SHA-256").digest(classes)
        .joinToString("") { "%02x".format(it.toInt() and 255) } else ""
} else ""
val vlcModuleSupported = vlcModuleBinding.isNotEmpty()
val vlcBundled = !modularPreview || !vlcModuleSupported
val smartTubeHostResources = rootProject.findProject(":youtubeapi") != null
val smartTubeBundled = smartTubeHostResources && !modularPreview
val smartTubeAdapterInputs = fileTree("src/main/java/com/ambient/tv/youtube") { include("**/*.kt") }.files +
    fileTree(rootProject.file("smarttube_wrappers")) { include("**/*.gradle.kts", "**/*.pro") }.files + setOf(
        rootProject.file("gradle/libs.versions.toml"), rootProject.file("gradle/external-versions.properties"),
        rootProject.file("scripts/patch_smarttube_compat.py"),
        rootProject.file("scripts/export_monogram_adapter.py"),
        rootProject.file("scripts/strip_smarttube_classes.py"),
        file("src/main/java/com/ambient/tv/modules/SystemModuleRuntime.kt"),
        file("src/main/java/com/ambient/tv/modules/OwnedModuleDexClassLoader.kt"),
    )
val smartTubeAdapterSha = MessageDigest.getInstance("SHA-256").let { digest ->
    smartTubeAdapterInputs.sortedBy { it.relativeTo(rootProject.projectDir).invariantSeparatorsPath }.forEach {
        digest.update(it.relativeTo(rootProject.projectDir).invariantSeparatorsPath.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(it.readBytes())
        digest.update(0.toByte())
    }
    digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}
val monogramEnabled = !modularPreview && (providers.gradleProperty("MONOGRAM_NATIVE").orElse(
    providers.environmentVariable("MONOGRAM_NATIVE")
).orElse("0").get()).let { it == "1" || it.equals("true", true) }
val monogramAar = file("libs/monogram-mtproto.aar")
// Exact host ABI source fingerprint shared by the DEX exporter and both APK variants.
// Include the boundary's DTOs, Kotlin internal method names and runtime dependency pins.
val monogramAdapterInputs = fileTree("src/main/java/com/ambient/tv/data/telegram") {
    include("**/*.kt")
}.files + setOf(
    file("src/main/java/com/ambient/tv/data/local/TokenStore.kt"),
    file("src/main/java/com/ambient/tv/modules/SystemModuleRuntime.kt"),
    file("src/main/java/com/ambient/tv/modules/OwnedModuleDexClassLoader.kt"),
    rootProject.file("gradle/libs.versions.toml"),
)
val monogramAdapterSha = MessageDigest.getInstance("SHA-256").let { digest ->
    monogramAdapterInputs.sortedBy { it.relativeTo(rootProject.projectDir).invariantSeparatorsPath }.forEach {
        digest.update(it.relativeTo(rootProject.projectDir).invariantSeparatorsPath.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(it.readBytes())
        digest.update(0.toByte())
    }
    digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}
// Spotify's in-app playback (librespot) is off: Spotify refuses its audio keys (librespot#1649).
// SPOTIFY_NATIVE=1 brings the whole Spotify system back (core build, menus, settings).
val spotifyEnabled = (providers.gradleProperty("SPOTIFY_NATIVE").orElse(
    providers.environmentVariable("SPOTIFY_NATIVE")
).orElse("0").get()).let { it == "1" || it.equals("true", true) }
if (monogramEnabled) {
    require(monogramAar.isFile) {
        "MONOGRAM_NATIVE requires a pinned native artifact. Run MONOGRAM_NATIVE=1 ./build.sh monogram first."
    }
}
fun externalVersion(key: String): String = externalVersions.getProperty(key, "").trim()

// APK_ABI controls which release artifact is produced by :app:packageRelease.
// all (default): arm64 + armv7 + x86 + x86_64 split APKs plus universal APK
// arm-only: arm64-v8a and armeabi-v7a split APKs, no universal or x86 APK
// universal: one universal APK containing all supported ABIs
// arm64-v8a / armeabi-v7a / x86 / x86_64: one ABI-only APK
val apkAbiMode = providers.gradleProperty("APK_ABI")
    .orElse(providers.environmentVariable("APK_ABI"))
    .orElse("all")
    .get()
    .trim()
    .lowercase()

val selectedAbis = when (apkAbiMode) {
    "arm-only" -> listOf("arm64-v8a", "armeabi-v7a")
    "arm64", "arm64-v8a" -> listOf("arm64-v8a")
    "arm", "armv7", "armeabi-v7a" -> listOf("armeabi-v7a")
    "x86" -> listOf("x86")
    "x86_64", "x86-64" -> listOf("x86_64")
    else -> listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
}
if (monogramEnabled) {
    val stamp = file("libs/.monogram-native-version")
    // Pinned to an upstream release tag plus the reviewed commit that tag pointed to.
    val stampLines = if (stamp.isFile) stamp.readLines() else emptyList()
    require(stampLines.contains("version=${externalVersion("MONOGRAM_VERSION")}") &&
        stampLines.contains("ref=${externalVersion("MONOGRAM_REF")}")) {
        "Monogram AAR pin mismatch (release ${externalVersion("MONOGRAM_VERSION")}); rebuild with ./build.sh monogram"
    }
    val patchBytes = file("../scripts/patch_monogram_leave.py").readBytes()
    val patchHash = MessageDigest.getInstance("SHA-256").digest(patchBytes)
        .joinToString("") { "%02x".format(it) }
    require(stamp.readLines().contains("patch=$patchHash")) {
        "Monogram Native patch changed; rebuild the MTProto AAR"
    }
    val builderHash = MessageDigest.getInstance("SHA-256")
        .digest(file("../scripts/build_monogram_native.sh").readBytes())
        .joinToString("") { "%02x".format(it) }
    require(stampLines.contains("builder=$builderHash") &&
        stampLines.any { it.startsWith("build_config=") } &&
        stampLines.contains("opt_level=" + (providers.environmentVariable("MONOGRAM_OPT_LEVEL").orNull ?: "2")) &&
        stampLines.contains("cpu_tune=" + (providers.environmentVariable("MONOGRAM_CPU_TUNE").orNull ?: "generic")) &&
        stampLines.contains("pgo_mode=" + (providers.environmentVariable("MONOGRAM_PGO_MODE").orNull ?: "off"))) {
        "Monogram native compiler configuration changed; rebuild with ./build.sh monogram"
    }
    require((providers.environmentVariable("MONOGRAM_CPU_TUNE").orNull ?: "generic") != "cortex-a57" ||
        selectedAbis == listOf("arm64-v8a")) { "Cortex-A57 Monogram is ARM64-only" }
    val pgoMode = providers.environmentVariable("MONOGRAM_PGO_MODE").orNull ?: "off"
    require(pgoMode in listOf("off", "generate", "use") && (pgoMode == "off" || selectedAbis.size == 1)) {
        "Monogram PGO requires an explicit single ABI"
    }
    if (pgoMode == "use") {
        val profile = file(requireNotNull(providers.environmentVariable("MONOGRAM_PGO_PROFILE").orNull))
        val digest = MessageDigest.getInstance("SHA-256").digest(profile.readBytes()).joinToString("") { "%02x".format(it) }
        require(stampLines.contains("pgo_profile=$digest")) { "Monogram PGO profile changed; rebuild the native AAR" }
    }
    ZipFile(monogramAar).use { aar ->
        val missing = selectedAbis.filter { aar.getEntry("jni/$it/libmonogram_mtproto.so") == null }
        require(missing.isEmpty()) {
            "Monogram AAR has no native runtime for $missing; use ./build.sh with matching ABI(s)"
        }
    }
}
if (vulkanVlcAar.isFile) {
    ZipFile(vulkanVlcAar).use { aar ->
        val missing = selectedAbis.filter { aar.getEntry("jni/$it/libvlcjni.so") == null || aar.getEntry("jni/$it/libvlc.so") == null }
        require(missing.isEmpty()) { "Vulkan LibVLC is missing $missing. Run scripts/build_vlc_vulkan.sh for these ABIs before packaging." }
    }
}


// The advanced native source tree remains in Git for pinned provenance and
// release-pack compilation, but is never copied into an Android variant.
val optionalShaderAssetRoot = layout.buildDirectory.dir("generated/filteredMainAssets")
val prepareFilteredMainAssets = tasks.register<Sync>("prepareFilteredMainAssets") {
    from(layout.projectDirectory.dir("src/main/assets")) {
        exclude("games/slang/upstream/**", "games/slang/hdr-derived/**")
    }
    into(optionalShaderAssetRoot)
}
val verifyOptionalShaderAssets = tasks.register<Exec>("verifyOptionalShaderAssets") {
    group = "verification"
    description = "Verify retained built-in shader assets and exclusion of optional upscalers."
    dependsOn(prepareFilteredMainAssets)
    val script = rootProject.file("scripts/check_optional_shader_assets.py")
    val sources = layout.projectDirectory.dir("src/main/assets/games/slang")
    val filtered = optionalShaderAssetRoot.map { it.dir("games/slang") }
    inputs.file(script)
    inputs.dir(sources)
    inputs.dir(filtered)
    executable = "python3"
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(script.path, "--source", sources.asFile.path, "--filtered", filtered.get().asFile.path)
    })
}
// UI languages other than German and English are downloadable language packs
// (localization/packs, scripts/lang_packs.py). The app ships the source index of its
// English texts so a pack translation is used only while it matches the current text.
val moduleBuildAssetRoot = layout.buildDirectory.dir("generated/moduleBuildAssets")
val generateModuleBuildVersion = tasks.register("generateModuleBuildVersion") {
    val file = moduleBuildAssetRoot.map { it.file("system-module-build-version.txt") }
    inputs.property("version", moduleBuildVersion)
    outputs.file(file)
    doLast {
        file.get().asFile.apply { parentFile.mkdirs(); writeText("$moduleBuildVersion\n", Charsets.UTF_8) }
    }
}
val languageIndexAssetRoot = layout.buildDirectory.dir("generated/languageIndexAssets")
val languageDecodedEnglish = layout.buildDirectory.file("generated/languageIndexTest/en-decoded.json")
val generateLanguageSourceIndex = tasks.register<Exec>("generateLanguageSourceIndex") {
    group = "build"
    description = "Write the English source index that binds downloaded language packs to these texts."
    val script = rootProject.file("scripts/lang_packs.py")
    inputs.files(script, rootProject.file("scripts/check_ui_localization.py"))
    inputs.dir(layout.projectDirectory.dir("src/main/res/values"))
    val index = languageIndexAssetRoot.map { it.file("l10n/source-index.txt") }
    outputs.file(index)
    outputs.file(languageDecodedEnglish)
    executable = "python3"
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(script.path, "--root", rootProject.projectDir.path, "index",
            "--out", index.get().asFile.path, "--decoded-en", languageDecodedEnglish.get().asFile.path)
    })
}
// LANG_BUILTIN=all: compare builds with every language compiled into the APK (no packs needed).
val languagesBuiltIn = providers.environmentVariable("LANG_BUILTIN").orNull == "all"
val builtinLanguageResRoot = layout.buildDirectory.dir("generated/builtinLanguageRes")
val prepareBuiltinLanguageRes = tasks.register<Sync>("prepareBuiltinLanguageRes") {
    // Same qualifier mapping as scripts/check_ui_localization.py (which also validates the folders).
    fun qualifier(tag: String): String {
        val parts = tag.split("-")
        return when {
            tag == "id" -> "values-in"
            parts.size == 1 -> "values-$tag"
            parts.size == 2 && parts[1].length == 2 -> "values-${parts[0]}-r${parts[1]}"
            else -> "values-b+" + parts.joinToString("+")
        }
    }
    rootProject.file("localization/packs").listFiles().orEmpty().filter(File::isDirectory).forEach { folder ->
        from(folder) { into(qualifier(folder.name)) }
    }
    into(builtinLanguageResRoot)
}
tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("Assets")) dependsOn(verifyOptionalShaderAssets, generateLanguageSourceIndex, generateModuleBuildVersion)
    if (languagesBuiltIn && ((name.startsWith("merge") && name.endsWith("Resources")) ||
            (name.startsWith("generate") && name.endsWith("ResValues")) || name.startsWith("package") ||
            (name.startsWith("generate") && "Lint" in name && name.endsWith("Model")))) {
        dependsOn(prepareBuiltinLanguageRes)
    }
    // Lint reads the asset directory registered in the main source set.
    val writesLintModel = name.startsWith("generate") && "Lint" in name && name.endsWith("Model")
    if (writesLintModel || name.startsWith("lintAnalyze") || name.startsWith("lintVitalAnalyze")) {
        dependsOn(prepareFilteredMainAssets, generateLanguageSourceIndex, generateModuleBuildVersion)
    }
}

android {
    namespace = "com.ambient.tv"
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // Robolectric fetches android-all test SDK jars at runtime, independently of
            // Gradle dependency resolution. GitHub runners may be rate-limited by repo1.
            // Keep developer machines on Robolectric defaults; CI opts into a mirror.
            all {
                // A long-lived test worker retains Robolectric sandboxes and
                // shader transformations. Bound its lifetime and give the
                // actual test JVM (not just the Gradle daemon) sufficient heap.
                it.maxHeapSize = "1536m"
                it.forkEvery = 100L
                it.maxParallelForks = 1
                // Decoder reference: lang_packs.py must produce the texts aapt2 compiles.
                it.dependsOn(generateLanguageSourceIndex)
                it.systemProperty("ambient.l10n.decodedEnglish", languageDecodedEnglish.get().asFile.path)
                providers.environmentVariable("ROBOLECTRIC_MAVEN_MIRROR").orNull
                    ?.takeIf(String::isNotBlank)?.let { mirror ->
                        it.systemProperty("robolectric.dependency.repo.url", mirror)
                        it.systemProperty("robolectric.dependency.repo.id", "gcs-maven-central")
                    }
            }
        }
    }
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    ndkVersion = "30.0.16248370"
    if (moonlightNative) {
        // Only the Ambient TV adapter to the official GameStream protocol. No upstream UI.
        sourceSets.getByName("main").java.directories.add("src/moonlight/java")
        sourceSets.getByName("main").kotlin.directories.add("src/moonlight/java")
    } else {
        // Explicit no-op backend; never show pairing controls for normal APKs.
        sourceSets.getByName("main").java.directories.add("src/moonlightStub/java")
        sourceSets.getByName("main").kotlin.directories.add("src/moonlightStub/java")
    }
    if (monogramEnabled) {
        // This folder is not compiled or packaged in normal CC0 builds.
        sourceSets.getByName("main").java.directories.add("src/monogram/java")
        // AGP built-in Kotlin compiles the Kotlin source set; the java directory alone skipped the backend.
        sourceSets.getByName("main").kotlin.directories.add("src/monogram/java")
        // Monogram's GPL-3.0-only logo artwork ships only in the opt-in build.
        sourceSets.getByName("main").res.directories.add("src/monogram/res")
    } else {
        // Normal CC0 builds use Ambient TV's own neutral mark under the same names.
        sourceSets.getByName("main").res.directories.add("src/plain/res")
    }

    defaultConfig {
        applicationId = "com.ambient.tv"
        minSdk = 29
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "com.ambient.tv.ui.player.PlaybackAuditInstrumentation"

        // Native playback runtimes: ARM (TV devices) + x86/x86_64 (emulators / rare x86 TV).
        // ABI selection is handled exclusively by splits.abi below. Do not also set
        // ndk.abiFilters here: AGP 8.11+ rejects using both mechanisms together.

        buildConfigField("String", "APP_DISPLAY_NAME", quotedBuildConfigString(appDisplayName))
        buildConfigField("String", "MODULE_PACKAGING", quotedBuildConfigString(modulePackaging))
        manifestPlaceholders["modulePackaging"] = modulePackaging
        buildConfigField("String", "MOONLIGHT_MODULE_BINDING_SHA256", quotedBuildConfigString(moonlightModuleBinding))
        buildConfigField("boolean", "MOONLIGHT_MODULE_BUNDLED", (!modularPreview && moonlightModuleBinding.isNotEmpty()).toString())
        buildConfigField("boolean", "MONOGRAM_NATIVE", monogramEnabled.toString())
        // Pin the exact UniFFI/Kotlin bridge artifact, independent of CPU tuning.
        val monogramBindingSha = if (monogramEnabled) ZipFile(monogramAar).use { aar ->
            val entry = requireNotNull(aar.getEntry("classes.jar")) { "Monogram bindings missing" }
            val hash = MessageDigest.getInstance("SHA-256")
            aar.getInputStream(entry).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                }
            }
            hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        } else ""
        buildConfigField("String", "MONOGRAM_BINDING_SHA256", quotedBuildConfigString(monogramBindingSha))
        buildConfigField("String", "MONOGRAM_ADAPTER_SHA256", quotedBuildConfigString(monogramAdapterSha))
        buildConfigField("String", "SMARTTUBE_ADAPTER_SHA256", quotedBuildConfigString(smartTubeAdapterSha))
        buildConfigField("boolean", "SMARTTUBE_BUNDLED", smartTubeBundled.toString())
        buildConfigField("boolean", "SMARTTUBE_HOST_RESOURCES", smartTubeHostResources.toString())
        buildConfigField("boolean", "MONOGRAM_CDN_RANGES", (providers.environmentVariable("MONOGRAM_CDN_RANGES").orNull == "1").toString())
        // LOGCAT_DIAGNOSTICS=1: device diagnosis build whose Timber log also reaches logcat in release.
        buildConfigField("boolean", "LOGCAT_DIAGNOSTICS", (providers.environmentVariable("LOGCAT_DIAGNOSTICS").orNull == "1").toString())
        val monogramPgoGenerate = monogramEnabled && providers.environmentVariable("MONOGRAM_PGO_MODE").orNull == "generate"
        buildConfigField("boolean", "MONOGRAM_PGO_GENERATE", monogramPgoGenerate.toString())
        buildConfigField("String", "MONOGRAM_PGO_STAMP", quotedBuildConfigString(
            if (monogramPgoGenerate) file("libs/.monogram-native-version").readText() else ""))
        buildConfigField("boolean", "MONOGRAM_PERF_COUNTERS", (providers.environmentVariable("MONOGRAM_PERF_COUNTERS").orNull == "1").toString())
        buildConfigField("boolean", "MOONLIGHT_EXPERIMENTAL", (moonlightExperimental || moonlightNative).toString())
        buildConfigField("boolean", "MOONLIGHT_NATIVE", moonlightNative.toString())
        buildConfigField("String", "MOONLIGHT_UPSTREAM_REF", quotedBuildConfigString(externalVersion("MOONLIGHT_ANDROID_REF")))
        buildConfigField("boolean", "SPOTIFY_ENABLED", spotifyEnabled.toString())
        buildConfigField("boolean", "LIBRASHADER_NATIVE", (
            providers.gradleProperty("LIBRASHADER_NATIVE")
                .orElse(providers.environmentVariable("LIBRASHADER_NATIVE"))
                .orElse("0").get() == "1"
        ).toString())
        buildConfigField("String", "MONOGRAM_REF", quotedBuildConfigString(externalVersion("MONOGRAM_REF")))
        buildConfigField("String", "MONOGRAM_VERSION", quotedBuildConfigString(externalVersion("MONOGRAM_VERSION")))
        // Own core channel (.github/workflows/cores.yml): public key of its signed manifest, empty
        // until scripts/cores_signing_key.sh has created cores/signing-public.pem.
        val coresPublicKey = rootProject.file("cores/signing-public.pem").takeIf { it.isFile }
            ?.readLines()?.filterNot { it.startsWith("-----") }?.joinToString("")?.trim().orEmpty()
        buildConfigField("String", "CORES_PUBLIC_KEY", quotedBuildConfigString(coresPublicKey))
        buildConfigField("String", "CORES_REPO", quotedBuildConfigString("seinist/ambient-tv"))
        buildConfigField("boolean", "LANGUAGES_BUILT_IN", languagesBuiltIn.toString())
        resValue("string", "brand_app_name", quotedBuildConfigString(appDisplayName))
        buildConfigField("String", "SPOTIFY_REDIRECT_URI", quotedBuildConfigString(spotifyRedirectUriForBuild))
        buildConfigField("String", "SPOTIFY_QR_REDIRECT_URI", quotedBuildConfigString(spotifyQrRedirectUriForBuild))
        privateKeyNames.forEach { name ->
            // Only the Shadertoy key may also come from the environment (see shadertoyEnvironmentKey).
            buildConfigField("String", "BUILTIN_$name", quotedBuildConfigString(privateKeys[name].orEmpty()
                .ifBlank { if (name == "SHADERTOY_API_KEY") shadertoyEnvironmentKey else "" }))
        }
        manifestPlaceholders["spotifyRedirectScheme"] = spotifyRedirectParsed.scheme
        manifestPlaceholders["spotifyRedirectHost"] = spotifyRedirectParsed.host

        // Exact component versions shown by Settings > About. Native/upstream pins come from
        // gradle/external-versions.properties, while Maven/Gradle dependencies come from the
        // version catalog so the About page cannot drift from the actual build inputs.
        buildConfigField("String", "CORE_KTX_VERSION", quotedBuildConfigString(libs.versions.coreKtx.get()))
        buildConfigField("String", "LIFECYCLE_VERSION", quotedBuildConfigString(libs.versions.lifecycle.get()))
        buildConfigField("String", "ACTIVITY_COMPOSE_VERSION", quotedBuildConfigString(libs.versions.activityCompose.get()))
        // Only the app's own VLC 4 build (scripts/build_vlc_vulkan.sh) carries the ambientsvp
        // filter; the Maven libVLC fallback cannot interpolate, so SVP is hidden there.
        buildConfigField("boolean", "VLC_SVP", vulkanVlcAar.isFile.toString())
        buildConfigField("boolean", "VLC_BUNDLED", vlcBundled.toString())
        buildConfigField("String", "VLC_MODULE_BINDING_SHA256", quotedBuildConfigString(vlcModuleBinding))
        buildConfigField("boolean", "VLC_AHB_EXPERIMENT", vlcAhbExperiment.toString())
        buildConfigField("boolean", "VLC_DOVI_AHB_EXPERIMENT", vlcDoviAhbExperiment.toString())
        buildConfigField("boolean", "VLC_DOVI_FEL_EXPERIMENT", vlcDoviFelExperiment.toString())
        buildConfigField("boolean", "VLC_HDR10PLUS_SPATIAL_EXPERIMENT", vlcHdrplusSpatialExperiment.toString())
        buildConfigField("boolean", "VLC_SVP_HDR_BRIDGE", vlcSvpHdrBridge.toString())
        buildConfigField("String", "LIBVLC_VERSION", quotedBuildConfigString(if (vulkanVlcAar.isFile) "4.0.0-dev-vulkan+c84ef1e" else libs.versions.libvlc.get()))
        buildConfigField("String", "MEDIA3_VERSION", quotedBuildConfigString(libs.versions.media3.get()))
        buildConfigField("String", "COMPOSE_BOM_VERSION", quotedBuildConfigString(libs.versions.composeBom.get()))
        buildConfigField("String", "TV_FOUNDATION_VERSION", quotedBuildConfigString(libs.versions.tvFoundation.get()))
        buildConfigField("String", "TV_MATERIAL_VERSION", quotedBuildConfigString(libs.versions.tvMaterial.get()))
        buildConfigField("String", "COIL_VERSION", quotedBuildConfigString(libs.versions.coil.get()))
        buildConfigField("String", "OKHTTP_VERSION", quotedBuildConfigString(libs.versions.okhttp.get()))
        buildConfigField("String", "RETROFIT_VERSION", quotedBuildConfigString(libs.versions.retrofit.get()))
        buildConfigField("String", "RETROFIT_SERIALIZATION_CONVERTER_VERSION", quotedBuildConfigString(libs.versions.retrofit.get()))
        buildConfigField("String", "SERIALIZATION_VERSION", quotedBuildConfigString(libs.versions.kotlinxSerialization.get()))
        buildConfigField("String", "HILT_VERSION", quotedBuildConfigString(libs.versions.hilt.get()))
        buildConfigField("String", "HILT_NAVIGATION_VERSION", quotedBuildConfigString(libs.versions.hiltNavigationCompose.get()))
        buildConfigField("String", "NAVIGATION_VERSION", quotedBuildConfigString(libs.versions.navigationCompose.get()))
        buildConfigField("String", "COROUTINES_VERSION", quotedBuildConfigString(libs.versions.coroutines.get()))
        buildConfigField("String", "KOTLIN_VERSION", quotedBuildConfigString(libs.versions.kotlin.get()))
        buildConfigField("String", "SECURITY_CRYPTO_VERSION", quotedBuildConfigString(libs.versions.securityCrypto.get()))
        buildConfigField("String", "TIMBER_VERSION", quotedBuildConfigString(libs.versions.timber.get()))
        buildConfigField("String", "AGP_VERSION", quotedBuildConfigString(libs.versions.agp.get()))

        buildConfigField("String", "SMARTTUBE_VERSION", quotedBuildConfigString(externalVersion("SMARTTUBE_VERSION")))
        buildConfigField("String", "SMARTTUBE_REF", quotedBuildConfigString(externalVersion("SMARTTUBE_REF")))
        buildConfigField("String", "MEDIA_SERVICE_CORE_REF", quotedBuildConfigString(externalVersion("SMARTTUBE_MEDIA_SERVICE_REF")))
        buildConfigField("String", "SHARED_MODULES_REF", quotedBuildConfigString(externalVersion("SMARTTUBE_SHARED_MODULES_REF")))
        buildConfigField("String", "MPV_ANDROID_VERSION", quotedBuildConfigString(externalVersion("MPV_ANDROID_VERSION")))
        buildConfigField("String", "MPV_ANDROID_REF", quotedBuildConfigString(externalVersion("MPV_ANDROID_REF")))
        buildConfigField("String", "PROJECTM_VERSION", quotedBuildConfigString(externalVersion("PROJECTM_REF")))
        buildConfigField("String", "SPOTIFY_RUSTY_VERSION", quotedBuildConfigString(externalVersion("SPOTIFY_RUSTY_REF")))
        buildConfigField("String", "MPV_MODULE_BINDING_SHA256", quotedBuildConfigString(
            MessageDigest.getInstance("SHA-256").apply {
                update(rootProject.file("app/src/main/java/com/ambient/tv/ui/player/backend/MpvNativeBridge.kt").readBytes()); update(0.toByte())
                update(rootProject.file("native/ambientmpv/ambientmpv.c").readBytes()); update(0.toByte())
                update(rootProject.file("native/ambientaudiotap/ambient_audio_tap.h").readBytes()); update(0.toByte())
                update(rootProject.file("native/ambientsvp/include/ambientsvp.h").readBytes()); update(0.toByte())
            }.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        ))
        buildConfigField("String", "PROJECTM_MODULE_BINDING_SHA256", quotedBuildConfigString(
            MessageDigest.getInstance("SHA-256").apply {
                update(rootProject.file("app/src/main/java/com/ambient/tv/ui/common/projectm/ProjectMNativeBridge.kt").readBytes()); update(0.toByte())
                update(rootProject.file("native/ambientprojectm/ambientprojectm.cpp").readBytes()); update(0.toByte())
                update(rootProject.file("native/ambientaudiotap/ambient_audio_tap.h").readBytes()); update(0.toByte())
            }.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        ))
        buildConfigField("String", "SPOTIFY_MODULE_BINDING_SHA256", quotedBuildConfigString(
            MessageDigest.getInstance("SHA-256").apply {
                update(rootProject.file("app/src/main/java/dev/rusty/app/NativeBridge.kt").readBytes()); update(0.toByte())
                update(rootProject.file("app/src/main/java/dev/rusty/app/SpotifyService.kt").readBytes()); update(0.toByte())
                update(rootProject.file("app/src/main/java/dev/rusty/app/audio/PcmOutput.kt").readBytes()); update(0.toByte())
                update(rootProject.file("scripts/patches/rusty-token-login.patch").readBytes()); update(0.toByte())
            }.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        ))
        buildConfigField("String", "SVP_MODULE_BINDING_SHA256", quotedBuildConfigString(
            MessageDigest.getInstance("SHA-256").digest(rootProject.file("native/ambientsvp/include/ambientsvp.h").readBytes())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        ))
        buildConfigField("String", "SVPFLOW_VERSION", quotedBuildConfigString(externalVersion("SVPFLOW_VERSION")))
        buildConfigField("String", "SVPFLOW_REF", quotedBuildConfigString(externalVersion("SVPFLOW_REF")))
        buildConfigField("String", "FFMPEG_VERSION", quotedBuildConfigString(externalVersion("FFMPEG_REF")))
        buildConfigField("String", "FFMPEG_REF", quotedBuildConfigString(externalVersion("FFMPEG_COMMIT")))
        buildConfigField("boolean", "LIBRETRODROID_BUNDLED", libretroBundled.toString())
        // The Shadertoy presets are a module of their own; Full APKs carry them too.
        buildConfigField("boolean", "SHADERTOY_BUNDLED", (!modularPreview).toString())
        buildConfigField("String", "LIBRETRODROID_MODULE_BINDING_SHA256", quotedBuildConfigString(libretroModuleBinding))
        buildConfigField("String", "LIBRETRODROID_DEX_BINDING_SHA256", quotedBuildConfigString(libretroDexBinding))
        buildConfigField("boolean", "LIBRETRODROID_DEX_ENABLED", libretroDexEnabled.toString())
        buildConfigField("String", "LIBRETRODROID_REF", quotedBuildConfigString(externalVersion("LIBRETRODROID_COMMIT")))
        buildConfigField("String", "RCHEEVOS_VERSION", quotedBuildConfigString(externalVersion("LIBRETRODROID_RCHEEVOS_VERSION")))
        buildConfigField("String", "RCHEEVOS_REF", quotedBuildConfigString(externalVersion("LIBRETRODROID_RCHEEVOS_COMMIT")))
        buildConfigField("String", "SHADER_MODULE_BINDING_SHA256", quotedBuildConfigString(
            MessageDigest.getInstance("SHA-256").digest(rootProject.file("scripts/native_libretro_vulkan/librashader.h").readBytes())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        ))
        buildConfigField("boolean", "SHADER_RUNTIME_BUNDLED", (!modularPreview &&
            providers.gradleProperty("LIBRASHADER_NATIVE").orElse(providers.environmentVariable("LIBRASHADER_NATIVE"))
                .orElse("0").get() == "1").toString())
        buildConfigField("String", "LIBRASHADER_VERSION", quotedBuildConfigString(externalVersion("LIBRASHADER_VERSION")))
        buildConfigField("String", "LIBRASHADER_REF", quotedBuildConfigString(externalVersion("LIBRASHADER_COMMIT")))
    }

    splits {
        abi {
            val universalOnly = apkAbiMode == "universal"
            isEnable = !universalOnly
            reset()
            selectedAbis.forEach { include(it) }
            isUniversalApk = apkAbiMode == "all"
        }
    }

    sourceSets {
        named("main") {
            assets.directories.clear()
            assets.directories.add(optionalShaderAssetRoot.get().asFile.path)
            assets.directories.add(languageIndexAssetRoot.get().asFile.path)
            assets.directories.add(moduleBuildAssetRoot.get().asFile.path)
            if (languagesBuiltIn) res.directories.add(builtinLanguageResRoot.get().asFile.path)
            jniLibs.directories.add(layout.buildDirectory.dir("generated/vulkan/jniLibs").get().asFile.path)
            jniLibs.directories.add(layout.buildDirectory.dir("generated/audioTap/jniLibs").get().asFile.path)
            jniLibs.directories.add(layout.buildDirectory.dir("generated/localAudio/jniLibs").get().asFile.path)
        }
    }

    // Device audits run against debug; the baseline profile capture runs them against profileCapture.
    testBuildType = providers.gradleProperty("testBuildType").orNull ?: "debug"

    buildTypes {
        getByName("debug") {
            // Optional side-by-side device audit without replacing a differently signed release.
            applicationIdSuffix = providers.gradleProperty("AUDIT_APP_SUFFIX").orNull
        }
        release {
            if (libretroNativeExperiment) {
                applicationIdSuffix = ".nativeperf." + libretroNativeProfile.replace("-", "")
                versionNameSuffix = "-nativeperf-$libretroNativeProfile"
                signingConfig = signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            // Downloadable SmartTube references resources which are invisible to R8.
            // Preserve the host resource table in resource-only preview builds.
            isShrinkResources = !modularPreview
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Isolated, non-debuggable release-like fixture; only built explicitly.
        if (providers.gradleProperty("CORE_APP_AUDIT").orNull == "true") {
            create("coreAudit") {
                initWith(getByName("release"))
                applicationIdSuffix = ".coreaudit"
                signingConfig = signingConfigs.getByName("debug")
                isDebuggable = false
                isMinifyEnabled = false
                isShrinkResources = false
                matchingFallbacks += listOf("release")
            }
        }
        // Baseline profile capture (scripts/capture_baseline_profile.sh): release code, but not
        // obfuscated so recorded rules name the real classes (R8 maps them for release), and not
        // debuggable so ART profiles it like the release app. Installs beside the real app.
        create("profileCapture") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            isDebuggable = false
            applicationIdSuffix = if (libretroNativeExperiment) ".profilecapture.nativeperf." + libretroNativeProfile.replace("-", "") else ".profilecapture"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    if (providers.gradleProperty("CORE_APP_AUDIT").orNull == "true") {
        sourceSets.getByName("coreAudit").apply {
            java.directories.add("src/debug/java")
            kotlin.directories.add("src/debug/java")
            // Debug-only previews reference their own drawables.
            res.directories.add("src/debug/res")
            manifest.srcFile("src/debug/AndroidManifest.xml")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }



    bundle { language { enableSplit = false } }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    packaging {
        resources {
            // Signed JVM crypto jars contain metadata that Android does not load as code.
            excludes += setOf("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**")
            // dnsjava's multi-release desktop JDK resolver provider is absent on Android.
            // Do not exclude other service descriptors: SLF4J and other providers need them.
            excludes += "META-INF/services/java.net.spi.InetAddressResolverProvider"
            // dnsjava's NameService SPI references JDK-internal classes absent on Android.
            excludes += "META-INF/services/sun.net.spi.nameservice.NameServiceDescriptor"
            merges += setOf("META-INF/LICENSE", "META-INF/LICENSE.txt", "META-INF/LICENSE.md", "META-INF/NOTICE", "META-INF/NOTICE.txt", "META-INF/NOTICE.md")
        }
        jniLibs {
            // Universal APKs also collect dependency ABIs outside splits.abi.include.
            // Ship only ABIs for which app-owned native engines (mpv/projectM/Spotify) are built.
            // Multiple runtimes bundle libc++_shared.so (app/mpv + VLC). Choose explicitly
            // to avoid duplicate packaging; combined-engine compatibility still needs a device test.
            pickFirsts += selectedAbis.map { "**/$it/libc++_shared.so" }
            // JNA (Monogram) bundles libjnidispatch for ABIs Android no longer supports.
            excludes += setOf("**/mips/libjnidispatch.so", "**/mips64/libjnidispatch.so", "**/armeabi/libjnidispatch.so")
            // Preview only: omit native roots already routed through the module host.
            // Retain FFmpeg and other APK-owned dependencies for local audio and MPV modules.
            if (modularPreview) excludes += setOf(
                "**/libprojectM-4.so", "**/libprojectM-4-playlist.so", "**/libambientprojectm.so",
                "**/libmpv.so", "**/libambientmpv.so", "**/libj2v8.so", "**/libambientsvp.so",
            )
            // An earlier build may have left the Spotify core in jniLibs: never ship it when disabled.
            if (!libretroBundled) excludes += "**/liblibretrodroid.so"
            if (modularPreview && vlcModuleSupported) excludes += setOf("**/libvlc.so", "**/libvlcjni.so")
            if (modularPreview && moonlightModuleBinding.isNotEmpty()) excludes += "**/libmoonlight-core.so"
            if (!spotifyEnabled || modularPreview) excludes += "**/libspotify_receiver_core.so"
            if (modularPreview) excludes += "**/libmonogram_mtproto.so"
            // An earlier full Vulkan build may leave a 6+ MB native library in
            // jniLibs. A later GLES-only build must never accidentally ship it.
            val includeNativeSlang = providers.gradleProperty("LIBRASHADER_NATIVE")
                .orElse(providers.environmentVariable("LIBRASHADER_NATIVE"))
                .orElse("0").get() == "1"
            if (!includeNativeSlang || modularPreview) excludes += "**/liblibrashader_capi.so"

            // AGP's llvm-strip rejects these prebuilt ELFs and would keep their debug info.
            // The release strip below still runs llvm-strip --strip-unneeded on every .so.
            keepDebugSymbols += setOf(
                "**/libandroidx.graphics.path.so",
                "**/libcronet*.so",
            )
        }
    }
}

if (modularPreview) {
    // Use a generated filtered asset directory, never delete tracked assets.
    val filteredAssets = layout.buildDirectory.dir("generated/modularPreview/assets")
    val prepareModularAssets = tasks.register<Sync>("prepareModularPreviewAssets") {
        from("src/main/assets")
        // Both arrive with the shaders module in the modular APK.
        exclude("games/slang/**", "visualizer/shadertoy/**")
        into(filteredAssets)
    }
    android.sourceSets {
        named("main") {
            assets.directories.clear()
            assets.directories.add(filteredAssets.get().asFile.absolutePath)
        }
    }
    tasks.configureEach {
        if (name == "preBuild" || (name.startsWith("merge") && name.endsWith("Assets"))) {
            dependsOn(prepareModularAssets)
        }
    }
}


/** Read-only view of the variant's complete pre-R8 class graph. */
// Use the same D8 version as AGP so the adapters and APK accept the same Kotlin metadata.
val adapterD8Jar = File(com.android.tools.r8.D8::class.java.protectionDomain.codeSource.location.toURI())
val adapterJava = File(System.getProperty("java.home"), "bin").resolve(
    if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java",
)

abstract class ExportMonogramDex @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {
    @get:InputFiles abstract val allJars: ListProperty<RegularFile>
    @get:InputFiles abstract val allDirectories: ListProperty<Directory>
    @get:InputFiles abstract val androidLibraries: ListProperty<RegularFile>
    @get:InputFile abstract val exporter: org.gradle.api.file.RegularFileProperty
    @get:InputFile abstract val dexVerifier: org.gradle.api.file.RegularFileProperty
    @get:Classpath abstract val d8Jar: org.gradle.api.file.RegularFileProperty
    @get:InputFile abstract val javaExecutable: org.gradle.api.file.RegularFileProperty
    @get:Input abstract val binding: Property<String>
    @get:Input abstract val module: Property<String>
    @get:OutputDirectory abstract val destination: org.gradle.api.file.DirectoryProperty

    @TaskAction fun export() {
        val output = destination.get().asFile
        check(!output.exists() || output.deleteRecursively()) { "Cannot clean Monogram adapter output" }
        val command = mutableListOf("python3", exporter.get().asFile.absolutePath,
            "--java", javaExecutable.get().asFile.absolutePath, "--d8-jar", d8Jar.get().asFile.absolutePath,
            "--binding", binding.get(), "--module", module.get(),
            "--output", output.absolutePath)
        for (input in allJars.get().map { it.asFile } + allDirectories.get().map { it.asFile }) {
            command.addAll(listOf("--input", input.absolutePath))
        }
        for (library in androidLibraries.get()) command.addAll(listOf("--android-lib", library.asFile.absolutePath))
        execOperations.exec { commandLine(command) }.assertNormalExitValue()
    }
}

if (monogramEnabled) {
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        val task = tasks.register<ExportMonogramDex>("exportMonogramAdapterDex") {
            exporter.set(rootProject.layout.projectDirectory.file("scripts/export_monogram_adapter.py"))
            dexVerifier.set(rootProject.layout.projectDirectory.file("scripts/verify_module_dex.py"))
            binding.set(monogramAdapterSha)
            module.set("monogram")
            androidLibraries.set(androidComponents.sdkComponents.bootClasspath)
            d8Jar.set(adapterD8Jar)
            javaExecutable.set(adapterJava)
            destination.set(layout.buildDirectory.dir("outputs/system-modules/monogram-dex"))
        }
        variant.artifacts.forScope(ScopedArtifacts.Scope.ALL).use(task).toGet(
            ScopedArtifact.CLASSES, ExportMonogramDex::allJars, ExportMonogramDex::allDirectories,
        )
    }
}

if (smartTubeBundled) {
    // Capture sources of the actual resolved private Java libraries, not the
    // requested version-catalog pins (Gradle conflict resolution can differ).
    // Only the release candidate workflow invokes this network-enabled task.
    tasks.register("exportSmartTubeMavenSources") {
        notCompatibleWithConfigurationCache("Resolves reviewed Maven source artifacts at execution time")
        val destination = layout.buildDirectory.dir("outputs/system-modules/smarttube-maven-inputs")
        outputs.dir(destination)
        outputs.upToDateWhen { false }
        doLast {
            val runtime = configurations.getByName("releaseRuntimeClasspath")
            val required = setOf("com.jayway.jsonpath:json-path", "net.minidev:json-smart",
                "com.grack:nanojson", "com.github.florianingerl.util:regex", "com.jakewharton:disklrucache")
            val components = runtime.incoming.resolutionResult.allComponents.mapNotNull {
                it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier
            }.filter { "${it.group}:${it.module}" in required || it.group == "net.minidev" || it.group == "org.ow2.asm" }
            check(components.map { "${it.group}:${it.module}" }.containsAll(required)) {
                "Missing resolved SmartTube private Maven dependency"
            }
            val sources = dependencies.createArtifactResolutionQuery()
                .forComponents(components)
                .withArtifacts(org.gradle.jvm.JvmLibrary::class.java, org.gradle.language.base.artifact.SourcesArtifact::class.java)
                .execute()
            val binaries = runtime.incoming.artifacts.artifacts.groupBy { it.id.componentIdentifier }
            val output = destination.get().asFile
            check(!output.exists() || output.deleteRecursively())
            check(output.mkdirs())
            for (component in components.sortedBy { it.displayName }) {
                val coordinate = "${component.group}:${component.module}:${component.version}"
                check(coordinate.matches(Regex("[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[A-Za-z0-9_.+-]+")))
                val source = sources.resolvedComponents.singleOrNull { it.id == component }
                    ?.getArtifacts(org.gradle.language.base.artifact.SourcesArtifact::class.java)
                    ?.filterIsInstance<org.gradle.api.artifacts.result.ResolvedArtifactResult>()
                    ?.singleOrNull()?.file ?: error("Missing exact Maven sources: $coordinate")
                val binary = binaries[component]?.singleOrNull()?.file
                    ?: error("Missing exact Maven binary: $coordinate")
                check(source.isFile && binary.isFile && source.extension == "jar" && binary.extension == "jar")
                val directory = File(output, coordinate.replace(':', '/'))
                check(directory.mkdirs())
                source.copyTo(File(directory, "sources.jar"))
                binary.copyTo(File(directory, "binary.jar"))
            }
        }
    }

    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        val task = tasks.register<ExportMonogramDex>("exportSmartTubeAdapterDex") {
            exporter.set(rootProject.layout.projectDirectory.file("scripts/export_monogram_adapter.py"))
            dexVerifier.set(rootProject.layout.projectDirectory.file("scripts/verify_module_dex.py"))
            binding.set(smartTubeAdapterSha)
            module.set("smarttube")
            androidLibraries.set(androidComponents.sdkComponents.bootClasspath)
            d8Jar.set(adapterD8Jar)
            javaExecutable.set(adapterJava)
            destination.set(layout.buildDirectory.dir("outputs/system-modules/smarttube-dex"))
        }
        variant.artifacts.forScope(ScopedArtifacts.Scope.ALL).use(task).toGet(
            ScopedArtifact.CLASSES, ExportMonogramDex::allJars, ExportMonogramDex::allDirectories,
        )
    }
}

if (libretroDexEnabled && !modularPreview) {
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        val task = tasks.register<ExportMonogramDex>("exportLibretroAdapterDex") {
            exporter.set(rootProject.layout.projectDirectory.file("scripts/export_monogram_adapter.py"))
            dexVerifier.set(rootProject.layout.projectDirectory.file("scripts/verify_module_dex.py"))
            binding.set(libretroDexBinding)
            module.set("libretrodroid")
            androidLibraries.set(androidComponents.sdkComponents.bootClasspath)
            d8Jar.set(adapterD8Jar)
            javaExecutable.set(adapterJava)
            destination.set(layout.buildDirectory.dir("outputs/system-modules/libretrodroid-dex"))
        }
        variant.artifacts.forScope(ScopedArtifacts.Scope.ALL).use(task).toGet(
            ScopedArtifact.CLASSES, ExportMonogramDex::allJars, ExportMonogramDex::allDirectories,
        )
    }
}

/** Remove engine classes before D8/R8 while retaining normal AAR resource merging. */
abstract class StripSmartTubeClasses @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {
    @get:InputFiles abstract val allJars: ListProperty<RegularFile>
    @get:InputFiles abstract val allDirectories: ListProperty<Directory>
    @get:InputFile abstract val stripper: org.gradle.api.file.RegularFileProperty
    @get:InputFile abstract val ownershipScript: org.gradle.api.file.RegularFileProperty
    @get:Input abstract val modules: ListProperty<String>
    @get:org.gradle.api.tasks.OutputFile abstract val output: org.gradle.api.file.RegularFileProperty

    @TaskAction fun strip() {
        val command = mutableListOf("python3", stripper.get().asFile.absolutePath,
            "--output", output.get().asFile.absolutePath)
        for (module in modules.get()) command.addAll(listOf("--module", module))
        for (input in allJars.get().map { it.asFile } + allDirectories.get().map { it.asFile }) {
            command.addAll(listOf("--input", input.absolutePath))
        }
        execOperations.exec { commandLine(command) }.assertNormalExitValue()
    }
}

if (modularPreview && (smartTubeHostResources || libretroDexEnabled)) {
    androidComponents.onVariants(androidComponents.selector().all()) { variant ->
        val task = tasks.register<StripSmartTubeClasses>(
            "strip" + variant.name.replaceFirstChar { it.uppercase() } + "SmartTubeClasses",
        ) {
            stripper.set(rootProject.layout.projectDirectory.file("scripts/strip_smarttube_classes.py"))
            ownershipScript.set(rootProject.layout.projectDirectory.file("scripts/export_monogram_adapter.py"))
            modules.set(listOfNotNull("smarttube".takeIf { smartTubeHostResources },
                "libretrodroid".takeIf { libretroDexEnabled }))
        }
        variant.artifacts.forScope(ScopedArtifacts.Scope.ALL).use(task).toTransform(
            ScopedArtifact.CLASSES, StripSmartTubeClasses::allJars,
            StripSmartTubeClasses::allDirectories, StripSmartTubeClasses::output,
        )
    }
}

val buildVulkanProbe = tasks.register<Exec>("buildVulkanProbe") {
    val sdk = loadProjectProperties("local.properties").getProperty("sdk.dir")
        ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        ?: error("Android SDK not configured")
    val ndk = File(sdk).resolve("ndk/30.0.16248370")
    inputs.file(rootProject.file("native/vulkan/probe.cpp"))
    inputs.file(rootProject.file("native/vulkan/image_compression_probe.h"))
    inputs.file(rootProject.file("scripts/build_vulkan_probe.sh"))
    inputs.property("abis", selectedAbis)
    outputs.dir(layout.buildDirectory.dir("generated/vulkan/jniLibs"))
    commandLine(listOf("bash", rootProject.file("scripts/build_vulkan_probe.sh").path,
        ndk.path, layout.buildDirectory.dir("generated/vulkan/jniLibs").get().asFile.path) + selectedAbis)
}
tasks.named("preBuild").configure { dependsOn(buildVulkanProbe) }

// The native players' PCM tap (native/ambientaudiotap): an APK library of its own, so the
// VLC/MPV modules and the projectM and Shadertoy visualizers never depend on one another.
val buildAudioTap = tasks.register<Exec>("buildAudioTap") {
    val sdk = loadProjectProperties("local.properties").getProperty("sdk.dir")
        ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        ?: error("Android SDK not configured")
    val ndk = File(sdk).resolve("ndk/30.0.16248370")
    inputs.files(fileTree(rootProject.file("native/ambientaudiotap")) { include("*.cpp", "*.h") })
    inputs.file(rootProject.file("scripts/build_audio_tap.sh"))
    inputs.property("abis", selectedAbis)
    outputs.dir(layout.buildDirectory.dir("generated/audioTap/jniLibs"))
    commandLine(listOf("bash", rootProject.file("scripts/build_audio_tap.sh").path,
        ndk.path, layout.buildDirectory.dir("generated/audioTap/jniLibs").get().asFile.path) + selectedAbis)
}
tasks.named("preBuild").configure { dependsOn(buildAudioTap) }

// Run before Gradle snapshots the decoder inputs, including on a fresh checkout.
val prepareLocalAudio = tasks.register<Exec>("prepareLocalAudio") {
    onlyIf { System.getenv("SKIP_MPV_NATIVE").isNullOrBlank() }
    commandLine(listOf("bash", rootProject.file("scripts/prepare_local_audio.sh").path) + selectedAbis)
}

val buildLocalAudio = tasks.register<Exec>("buildLocalAudio") {
    dependsOn(prepareLocalAudio)
    val sdk = loadProjectProperties("local.properties").getProperty("sdk.dir")
        ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        ?: error("Android SDK not configured")
    inputs.file(rootProject.file("native/ambientaudio/local_audio.c"))
    inputs.file(rootProject.file("scripts/build_local_audio.sh"))
    inputs.property("abis", selectedAbis)
    selectedAbis.forEach { abi ->
        inputs.files(listOf("avcodec", "avutil", "swresample").map { rootProject.file("app/src/main/jniLibs/$abi/lib$it.so") })
    }
    val mpvBuildRoot = System.getenv("MPV_BUILD_ROOT")
        ?: rootProject.file(".native/mpv-android").path
    inputs.files(selectedAbis.map { abi ->
        val arch = when (abi) {
            "arm64-v8a" -> "arm64"
            "armeabi-v7a" -> "armv7l"
            else -> abi
        }
        fileTree("$mpvBuildRoot/buildscripts/prefix/$arch/include") {
            include("libavcodec/**", "libavutil/**", "libswresample/**")
        }
    })
    outputs.dir(layout.buildDirectory.dir("generated/localAudio/jniLibs"))
    val localAudioNdk = File(sdk).resolve("ndk/30.0.16248370")
    // Like the other native builds: SKIP_MPV_NATIVE or a missing NDK skips the local
    // decoder build instead of failing the whole compile.
    onlyIf { System.getenv("SKIP_MPV_NATIVE").isNullOrBlank() && localAudioNdk.isDirectory }
    commandLine(listOf("bash", rootProject.file("scripts/build_local_audio.sh").path,
        File(sdk).resolve("ndk/30.0.16248370").path,
        layout.buildDirectory.dir("generated/localAudio/jniLibs").get().asFile.path) + selectedAbis)
}
tasks.named("preBuild").configure { dependsOn(buildLocalAudio) }

// FFmpeg is configured with --disable-stripping, J2V8 ships with NDK r18 debug
// info, and SVP keeps its symtab. AGP strips what it can; this pass strips every
// remaining release .so with the NDK llvm-strip. --strip-unneeded keeps dynsym,
// so JNI exports stay. Only AGP output is modified; source jniLibs stay intact.
fun releaseNativeStripTool(): String? {
    val fromProperty = providers.gradleProperty("RELEASE_STRIP_TOOL").orNull?.trim().orEmpty()
    if (fromProperty.isNotEmpty() && File(fromProperty).canExecute()) return fromProperty
    val sdk = loadProjectProperties("local.properties").getProperty("sdk.dir")
        ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        ?: return null
    val prebuilt = File(sdk).resolve("ndk/${android.ndkVersion}/toolchains/llvm/prebuilt")
    if (!prebuilt.isDirectory) return null
    return prebuilt.walkTopDown()
        .firstOrNull { it.isFile && it.name == "llvm-strip" && it.canExecute() }
        ?.absolutePath
}

tasks.configureEach {
    if (name == "stripReleaseDebugSymbols") {
        // The extra strip step is part of the task output; changing the tool must invalidate it.
        // AGP already tracks the native input files and output directory.
        val stripTool = releaseNativeStripTool()
        inputs.property("ambientReleaseStripTool", stripTool ?: "unavailable")
        if (stripTool != null) inputs.file(File(stripTool)).withPropertyName("ambientReleaseStripExecutable")
        val nativeRoot = layout.buildDirectory.dir(
            "intermediates/stripped_native_libs/release/stripReleaseDebugSymbols/out"
        ).get().asFile
        doLast {
            if (stripTool == null) {
                logger.warn("NDK llvm-strip not found; release native libraries stay unstripped.")
                return@doLast
            }
            if (!nativeRoot.isDirectory) return@doLast
            nativeRoot.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".so") }
                .forEach { library ->
                    val before = library.length()
                    val process = ProcessBuilder(stripTool, "--strip-unneeded", library.absolutePath)
                        .redirectErrorStream(true)
                        .start()
                    val output = process.inputStream.bufferedReader().readText().trim()
                    val exit = process.waitFor()
                    if (exit != 0) {
                        logger.warn("Could not strip ${library.name}: $output")
                    } else if (library.length() < before) {
                        logger.lifecycle(
                            "Stripped ${library.parentFile.name}/${library.name}: $before -> ${library.length()}"
                        )
                    }
                }
        }
    }
}

// Opt-in Compose compiler reports for UI performance work: which composables are skippable and
// which parameters are unstable. Off by default, so normal and CI builds are unchanged.
//   ./gradlew :app:compileReleaseKotlin -PCOMPOSE_REPORTS=true
// writes *-composables.txt, *-classes.txt and *-module.json to app/build/compose_compiler/.
if (providers.gradleProperty("COMPOSE_REPORTS").orNull == "true") {
    composeCompiler {
        reportsDestination.set(layout.buildDirectory.dir("compose_compiler"))
        metricsDestination.set(layout.buildDirectory.dir("compose_compiler"))
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        suppressWarnings.set(false)
    }
}

dependencies {
    if (moonlightNative) {
        check(rootProject.findProject(":moonlight_native") != null) {
            "Pinned native Moonlight core missing. Run bash scripts/fetch_moonlight_sources.sh"
        }
        implementation(project(":moonlight_native"))
    }
    // Only :native:mtproto from Monogram. No Monogram :app, feature/*, chat
    // UI, database, networking bridge or HTTP downloader is compiled.
    if (monogramEnabled) {
        implementation(files(monogramAar))
        implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
        implementation("org.rustls:rustls-platform-verifier:${externalVersion("MONOGRAM_RUSTLS_PLATFORM_VERIFIER_VERSION")}")
    }
    // Packed games: ZIP/7z (with LZMA via xz) and RAR4.
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.junrar)
    // libretro frontend for games (Argosy's LibretroDroid fork, GPL-3.0 like the APK), fetched and
    // patched by scripts/fetch_libretrodroid.sh. Cores are loaded on demand, never bundled.
    check(rootProject.findProject(":libretrodroid") != null) {
        "LibretroDroid is missing: run scripts/fetch_libretrodroid.sh (./build.sh does it)."
    }
    implementation(project(":libretrodroid"))
    implementation(libs.smbj)
    implementation(libs.jcifs.ng)
    // QR decoding for the phone's pairing scanner (pure Java, no transitive dependencies).
    implementation(libs.zxing.core)
    // WireGuard X25519 (the platform JCA has it only from API 33); also required by smbj/jcifs-ng.
    implementation(libs.bouncycastle.prov)
    // SFTP file sources. Bouncy Castle provider, PKIX and utility modules share one release.
    implementation(libs.sshj)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.bouncycastle.util)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.tv.foundation)
    implementation(libs.androidx.tv.material)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.exoplayer.dash)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.datasource.okhttp)
    // SmartTube network engine "Cronet": the Play Services provider, no bundled native library.
    implementation(libs.androidx.media3.datasource.cronet)
    implementation(libs.play.services.cronet)
    // Use the canonical API AAR explicitly; retain the Play Services provider.
    implementation(libs.chromium.cronet)
    implementation(libs.androidx.media3.session)

    implementation(libs.retrofit.core)
    implementation(libs.retrofit.kotlinx.serialization.converter)
    implementation(libs.okhttp.core)
    implementation(libs.okhttp.logging.interceptor)
    implementation(libs.kotlinx.serialization.json)


    implementation(libs.androidx.security.crypto)

    implementation(libs.androidx.tvprovider)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.android.svg)

    if (vulkanVlcAar.isFile) {
        implementation(files(vulkanVlcAar))
        implementation(libs.androidx.legacy.support)
    } else {
        implementation(libs.libvlc.all)
    }

    implementation(libs.timber)

    // SmartTube MediaServiceCore is fetched/pinned by scripts/fetch_smarttube_engine.sh.
    // The UI talks to it through SmartTubeEngine so upstream API changes stay isolated.
    if (rootProject.findProject(":youtubeapi") != null) {
        implementation(project(":youtubeapi"))
    }

    testImplementation(libs.junit4)
    // Compose UI focus tests for the TV sidebar (run on the JVM through Robolectric).
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    // SmartTube types used by ReactiveContentTest are compileOnly/transitive at runtime only.
    testImplementation(libs.rxjava2)
}

// Optional post-build ADB deployment for Android TV devices on the LAN.
// Examples:
//   ./gradlew :app:packageRelease -PADB_DEPLOY=true -PADB_DEVICE=192.168.1.50 -PADB_APK=auto
//   ./gradlew :app:deployReleaseAdb -PADB_DEVICE=192.168.1.50:5555 -PADB_APK=universal
// ADB_APK: auto | universal | arm64-v8a | armeabi-v7a | x86 | x86_64
val adbDeployEnabled = providers.gradleProperty("ADB_DEPLOY")
    .orElse(providers.environmentVariable("ADB_DEPLOY"))
    .map { it.equals("true", ignoreCase = true) || it == "1" }
    .orElse(false)

val adbDevice = providers.gradleProperty("ADB_DEVICE")
    .orElse(providers.environmentVariable("ADB_DEVICE"))

val adbApkMode = providers.gradleProperty("ADB_APK")
    .orElse(providers.environmentVariable("ADB_APK"))
    .orElse("auto")

// Plain object (no build-script references) so task actions stay configuration-cache compatible.
object AdbReleaseDeploy {
    fun normalizeAdbTarget(raw: String): String {
        val value = raw.trim()
        if (value.isBlank()) return value
        // Plain IPv4/hostname defaults to the standard wireless-debugging port.
        // Explicit host:port and bracketed IPv6 are left unchanged.
        return if (!value.contains(':')) "$value:5555" else value
    }

    fun runAdb(vararg args: String): Pair<Int, String> = try {
        val process = ProcessBuilder(listOf("adb") + args)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        process.waitFor() to output
    } catch (t: Throwable) {
        -1 to (t.message ?: t::class.java.simpleName)
    }

    fun findReleaseApk(releaseDir: File, mode: String, detectedAbi: String? = null): File? {
        if (!releaseDir.isDirectory) return null

        val requested = when (mode.lowercase()) {
            "auto" -> when {
                detectedAbi?.contains("arm64-v8a", ignoreCase = true) == true -> "arm64-v8a"
                detectedAbi?.contains("armeabi-v7a", ignoreCase = true) == true -> "armeabi-v7a"
                detectedAbi?.contains("x86_64", ignoreCase = true) == true -> "x86_64"
                detectedAbi?.equals("x86", ignoreCase = true) == true ||
                    detectedAbi?.contains(",x86", ignoreCase = true) == true -> "x86"
                else -> "universal"
            }
            "arm64", "arm64-v8a" -> "arm64-v8a"
            "arm", "armv7", "armeabi-v7a" -> "armeabi-v7a"
            "x86_64", "x86-64" -> "x86_64"
            "x86" -> "x86"
            else -> "universal"
        }

        val apks = releaseDir.walkTopDown()
            .filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
            .toList()

        fun score(file: File): Int {
            val name = file.name.lowercase()
            return when (requested) {
                "arm64-v8a" -> when {
                    "arm64-v8a" in name || "arm64" in name -> 100
                    else -> 0
                }
                "armeabi-v7a" -> when {
                    "armeabi-v7a" in name || "armeabi" in name -> 100
                    else -> 0
                }
                "x86_64" -> when {
                    "x86_64" in name || "x86-64" in name -> 100
                    else -> 0
                }
                "x86" -> when {
                    "x86_64" in name || "x86-64" in name -> 0
                    "x86" in name -> 100
                    else -> 0
                }
                else -> when {
                    "universal" in name -> 100
                    "arm64" !in name && "armeabi" !in name && "x86" !in name -> 50
                    else -> 0
                }
            }
        }

        return apks.map { it to score(it) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
    }

    fun deploy(logger: Logger, configuredDevice: String?, apkMode: String, releaseDir: File) {
        val configuredTarget = configuredDevice?.trim().orEmpty()
        if (configuredTarget.isBlank()) {
            logger.lifecycle("ADB deploy skipped: no ADB_DEVICE configured.")
            return
        }

        val target = normalizeAdbTarget(configuredTarget)
        val (connectCode, connectOutput) = runAdb("connect", target)
        if (connectCode != 0 || (!connectOutput.contains("connected", true) && !connectOutput.contains("already", true))) {
            logger.lifecycle("ADB deploy skipped: device $target is not reachable (${connectOutput.ifBlank { "adb connect failed" }}).")
            return
        }

        val (stateCode, stateOutput) = runAdb("-s", target, "get-state")
        if (stateCode != 0 || !stateOutput.contains("device", true)) {
            logger.lifecycle("ADB deploy skipped: $target is not in device state (${stateOutput.ifBlank { "unknown state" }}).")
            return
        }

        val mode = apkMode.trim().ifBlank { "auto" }
        val detectedAbi = if (mode.equals("auto", true)) {
            val (abiCode, abiOutput) = runAdb("-s", target, "shell", "getprop", "ro.product.cpu.abi")
            if (abiCode == 0) abiOutput.trim() else ""
        } else null

        val apk = findReleaseApk(releaseDir, mode, detectedAbi)
        if (apk == null) {
            logger.lifecycle("ADB deploy skipped: no release APK found for mode '$mode' (device ABI: ${detectedAbi ?: "not queried"}).")
            return
        }

        logger.lifecycle("ADB deploy: installing ${apk.name} to $target${detectedAbi?.takeIf { it.isNotBlank() }?.let { " (ABI $it)" } ?: ""} ...")
        val (installCode, installOutput) = runAdb("-s", target, "install", "-r", apk.absolutePath)
        if (installCode == 0 && installOutput.contains("Success", true)) {
            logger.lifecycle("ADB deploy: installed ${apk.name} successfully.")
            // adb install ignores the APK's baseline profile until the device's idle dexopt (days on a
            // TV box), so menus stutter meanwhile. Write the profile and compile with it right away.
            val pkg = "com.ambient.tv"
            runAdb("-s", target, "shell", "am", "broadcast", "-a", "androidx.profileinstaller.action.INSTALL_PROFILE",
                "-n", "$pkg/androidx.profileinstaller.ProfileInstallReceiver")
            val (compileCode, compileOutput) = runAdb("-s", target, "shell", "cmd", "package", "compile", "-f", "-m", "speed-profile", pkg)
            if (compileCode == 0 && compileOutput.contains("Success", true)) logger.lifecycle("ADB deploy: compiled with the baseline profile.")
            else logger.lifecycle("ADB deploy warning: profile compilation failed (${compileOutput.ifBlank { "no output" }}); the app works, it may stutter until the device compiles it.")
        } else {
            // Deployment is deliberately non-fatal so a missing/offline TV never breaks the build.
            logger.lifecycle("ADB deploy warning: install failed but build remains successful. ${installOutput.ifBlank { "adb install failed" }}")
        }
    }
}

val deployReleaseAdb = tasks.register("deployReleaseAdb") {
    group = "deployment"
    description = "Builds release APKs and optionally installs universal/ABI-matching APK to ADB_DEVICE without failing the build."
    dependsOn("packageRelease")
    val device = adbDevice
    val apkMode = adbApkMode
    val releaseDir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
    doLast { AdbReleaseDeploy.deploy(logger, device.orNull, apkMode.get(), releaseDir) }
}

// Opt-in automatic deployment after a normal release build.
// Disabled by default; enable with -PADB_DEPLOY=true or ADB_DEPLOY=true.
// AGP registers variant tasks lazily. Do not require packageRelease to exist
// during build-script configuration (AGP 8.11+ may register it later).
tasks.configureEach {
    if (name == "packageRelease") {
        val deployEnabled = adbDeployEnabled
        val device = adbDevice
        val apkMode = adbApkMode
        val releaseDir = layout.buildDirectory.dir("outputs/apk/release").get().asFile
        doLast {
            if (deployEnabled.get()) AdbReleaseDeploy.deploy(logger, device.orNull, apkMode.get(), releaseDir)
        }
    }
}


// Convenience entry points for building exactly one ABI-specific APK.
// These launch an isolated Gradle invocation with APK_ABI set, so they do not
// interfere with the normal packageRelease task or with each other.
fun registerAbiBuildTask(taskName: String, abiMode: String, descriptionText: String) {
    tasks.register<org.gradle.api.tasks.GradleBuild>(taskName) {
        group = "build"
        description = descriptionText
        tasks = listOf(":app:packageRelease")
        // Pin the already-incremented code so the nested build does not count again.
        startParameter.projectProperties = gradle.startParameter.projectProperties +
            ("APK_ABI" to abiMode) + ("versionCode" to appVersionCode.toString())
    }
}

fun registerAbiDeployTask(taskName: String, abiMode: String, adbMode: String, descriptionText: String) {
    tasks.register<org.gradle.api.tasks.GradleBuild>(taskName) {
        group = "deployment"
        description = descriptionText
        tasks = listOf(":app:packageRelease")
        startParameter.projectProperties = gradle.startParameter.projectProperties + mapOf(
            "APK_ABI" to abiMode,
            "ADB_DEPLOY" to "true",
            "ADB_APK" to adbMode,
        )
    }
}

registerAbiBuildTask("assembleUniversalRelease", "universal", "Builds only the universal (all ABI) release APK.")
registerAbiBuildTask("assembleArm64Release", "arm64-v8a", "Builds only the arm64-v8a release APK.")
registerAbiBuildTask("assembleArmv7Release", "armeabi-v7a", "Builds only the armeabi-v7a release APK.")
registerAbiBuildTask("assembleX86Release", "x86", "Builds only the x86 release APK.")
registerAbiBuildTask("assembleX86_64Release", "x86_64", "Builds only the x86_64 release APK.")

registerAbiDeployTask("deployUniversalReleaseAdb", "universal", "universal", "Builds the universal APK and non-fatally deploys it to ADB_DEVICE.")
registerAbiDeployTask("deployArm64ReleaseAdb", "arm64-v8a", "arm64-v8a", "Builds the arm64-v8a APK and non-fatally deploys it to ADB_DEVICE.")
registerAbiDeployTask("deployArmv7ReleaseAdb", "armeabi-v7a", "armeabi-v7a", "Builds the armeabi-v7a APK and non-fatally deploys it to ADB_DEVICE.")
registerAbiDeployTask("deployX86ReleaseAdb", "x86", "x86", "Builds the x86 APK and non-fatally deploys it to ADB_DEVICE.")
registerAbiDeployTask("deployX86_64ReleaseAdb", "x86_64", "x86_64", "Builds the x86_64 APK and non-fatally deploys it to ADB_DEVICE.")

// Native Vulkan Slang output is required for build.sh artifacts, but optional for unit-only
// Gradle builds. Never silently publish a release advertised as Vulkan Slang without its ABI.
val librashaderEnabled = providers.gradleProperty("LIBRASHADER_NATIVE")
    .orElse(providers.environmentVariable("LIBRASHADER_NATIVE")).orElse("0").get() == "1"

val verifyAppNativeMediaInputs = tasks.register("verifyAppNativeMediaInputs") {
    group = "verification"
    description = "Verify all packaged native runtimes, including the optional Vulkan-only Slang ABI."
    val rootDir = rootProject.projectDir
    val required = selectedAbis.flatMap { abi ->
        listOfNotNull(
            rootProject.file("app/src/main/jniLibs/$abi/libspotify_receiver_core.so").takeIf { spotifyEnabled },
            rootProject.file("app/src/main/jniLibs/$abi/libprojectM-4.so"),
            rootProject.file("app/src/main/jniLibs/$abi/libambientprojectm.so"),
            rootProject.file("app/src/main/jniLibs/$abi/libambientsvp.so"),
            rootProject.file("app/src/main/jniLibs/$abi/liblibrashader_capi.so").takeIf { librashaderEnabled },
        )
    }
    doLast {
        val missing = required.filterNot { it.isFile }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Missing app native media libraries:\n" + missing.joinToString("\n") { " - ${it.relativeTo(rootDir)}" } +
                    "\nRun ./build.sh (or the Spotify/projectM/SVP native build scripts) before invoking Android packaging directly."
            )
        }
        // Direct Gradle packaging can bypass the native publisher. Reject an
        // invalid ELF header or the wrong ABI without requiring a private build receipt.
        fun slangElfMatchesAbi(file: File, abi: String): Boolean {
            val (elfClass, machine) = when (abi) {
                "arm64-v8a" -> 2 to 183
                "armeabi-v7a" -> 1 to 40
                "x86" -> 1 to 3
                "x86_64" -> 2 to 62
                else -> return false
            }
            val headerSize = if (elfClass == 2) 64 else 52
            val header = file.inputStream().use { it.readNBytes(headerSize) }
            if (header.size != headerSize || file.length() <= headerSize) return false
            val data = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            return data.getInt(0) == 0x464c457f && header[4].toInt() == elfClass &&
                header[5].toInt() == 1 && header[6].toInt() == 1 &&
                data.getShort(16).toInt() == 3 && data.getShort(18).toInt() == machine &&
                data.getInt(20) == 1 && data.getShort(if (elfClass == 2) 52 else 40).toInt() == headerSize
        }
        val invalidSlang = required.filter { file ->
            file.name == "liblibrashader_capi.so" && !slangElfMatchesAbi(file, file.parentFile.name)
        }
        if (invalidSlang.isNotEmpty()) {
            throw GradleException(
                "Invalid ELF header or wrong ABI in librashader native libraries:\n" +
                    invalidSlang.joinToString("\n") { " - ${it.relativeTo(rootDir)}" } +
                    "\nRebuild the affected ABI with scripts/build_librashader_android.sh."
            )
        }
    }
}

tasks.configureEach {
    val packagingTask = name.startsWith("assemble", ignoreCase = true) ||
        name.startsWith("package", ignoreCase = true) ||
        name.startsWith("install", ignoreCase = true)
    // Unit-test and resource packaging ("packageDebugUnitTestForUnitTest", "packageDebugResources")
    // never ship native libraries; only APK/bundle assembly needs them.
    val testOrResources = "UnitTest" in name || "AndroidTest" in name || name.endsWith("Resources") || name.endsWith("Assets")
    if (packagingTask && !testOrResources && name != verifyAppNativeMediaInputs.name) dependsOn(verifyAppNativeMediaInputs)
}

// Raw Gradle builds can already be signed by a local signing setup. build.sh signs/renames
// unsigned outputs afterwards and regenerates dist/update.json from those final bytes.
val generateUpdateManifest = tasks.register<Exec>("generateUpdateManifest") {
    group = "distribution"
    description = "Generates update.json from this release's signed APKs (deferred when unsigned)."
    dependsOn("packageRelease")
    onlyIf { modulePackaging != "modular-preview" }
    val output = layout.buildDirectory.file("outputs/update/update.json")
    val script = rootProject.file("scripts/generate_update_manifest.py")
    val gradleMetadata = layout.buildDirectory.file("outputs/apk/release/output-metadata.json")
    // Build tools are resolved lazily (AGP finalizes buildToolsVersion after this block) and the
    // result is stored as a plain value, so the task stays configuration-cache compatible.
    val tools = androidComponents.sdkComponents.sdkDirectory.zip(providers.provider { android.buildToolsVersion }) { sdk, version ->
        File(sdk.asFile, "build-tools/$version")
    }
    val expected = (if (apkAbiMode == "universal") listOf("universal")
        else selectedAbis + if (apkAbiMode == "all") listOf("universal") else emptyList()).joinToString(",")
    executable = "python3"
    argumentProviders.add(CommandLineArgumentProvider {
        val toolsDir = tools.get()
        listOf(script.path,
            "--output", output.get().asFile.path, "--aapt2", File(toolsDir, "aapt2").path,
            "--apksigner", File(toolsDir, "apksigner").path, "--expected-abis", expected,
            "--gradle-metadata", gradleMetadata.get().asFile.path,
            "--packaging", if (stableModular) "modular" else "full", "--skip-unsigned")
    })
}
tasks.matching { it.name == "packageRelease" }.configureEach {
    val staleManifest = layout.buildDirectory.file("outputs/update/update.json").get().asFile
    doFirst { staleManifest.delete() }
    if (modulePackaging != "modular-preview") finalizedBy(generateUpdateManifest)
}
// generateUpdateManifest depends on packageRelease, so Gradle never runs it after a failed packageRelease.


// Hilt's Java aggregation processor must read metadata emitted by the Kotlin compiler.
configurations.matching { it.name.startsWith("hiltAnnotationProcessor") }.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin" && requested.name == "kotlin-metadata-jvm") {
            useVersion(libs.versions.kotlin.get())
        }
    }
}

// Guard the resolved runtime graph, not merely the direct dependency declarations.
configurations.configureEach {
    if (name.endsWith("RuntimeClasspath") && isCanBeResolved) {
        incoming.afterResolve {
            val forbidden = resolutionResult.allComponents.mapNotNull { it.moduleVersion }
                .filter {
                    (it.group == "org.chromium.net" && it.name in setOf("cronet-embedded", "cronet-bundled", "cronet-common", "cronet-shared",
                        "cronet-api", "cronet-fallback", "httpengine-native-provider")) ||
                        (it.group == "com.google.net.cronet" && it.name == "cronet-okhttp")
                }
            check(forbidden.isEmpty()) {
                "Unexpected embedded SmartTube Cronet dependencies: " + forbidden.joinToString()
            }
        }
    }
}
