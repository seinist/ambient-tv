package com.ambient.tv.modules

import android.content.Context
import android.os.Build
import android.os.Process
import android.system.Os
import android.system.OsConstants
import com.ambient.tv.BuildConfig
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Single process owner. Initial registration does not touch disk or load code.
 * The first actual module operation runs on a worker and acquires a process
 * lifetime lease; only an exclusive lease may reclaim old executable trees.
 */
internal object SystemModuleHost {
    const val HOST_API = 1

    /**
     * Interface numbers per engine. Raise one by hand, and only, when the interface between the
     * app and that engine changes (JNI functions and their signatures, the native adapter's
     * exported symbols, expected asset layout). A package is loaded only when it was built for
     * the same number; an engine update that keeps the interface keeps the number.
     */
    const val SPOTIFY_INTERFACE = 1
    /** JNI between MoonBridge and libmoonlight-core.so (including the Ambient TV patches). */
    const val MOONLIGHT_INTERFACE = 1
    /** librashader's C API as the game renderer uses it (scripts/native_libretro_vulkan/librashader.h). */
    const val SHADERS_INTERFACE = 1
    /**
     * MpvNativeBridge <-> libambientmpv.so, and what libmpv expects of the libraries that stay in
     * the APK (FFmpeg, the SVP and audio-tap interfaces it opens by name).
     */
    const val MPV_INTERFACE = 1
    /** include/ambientsvp.h as SvpNative and the mpv/VLC adapters use it (SVP_NATIVE_ABI). */
    const val SVP_INTERFACE = 1
    /** ProjectMNativeBridge <-> libambientprojectm.so, and the audio tap the players look up (ambient_projectm_pcm_v1). */
    const val PROJECTM_INTERFACE = 1
    /** JNI between LibretroDroid.java (with the Ambient TV patches) and liblibretrodroid.so. */
    const val LIBRETRODROID_INTERFACE = 1
    /** The FFmpeg build (version and configuration) that MPV and local audio are compiled against. */
    const val FFMPEG_INTERFACE = 1
    /** JNI between libVLC's Java side (self-built VLC 4 with the Ambient TV patches) and libvlcjni.so. */
    const val VLC_INTERFACE = 1
    /** JNI between J2V8's Java side (com.eclipsesource.v8) and libj2v8.so. */
    const val SMARTTUBE_INTERFACE = 1
    /** Monogram's Kotlin binding (uniffi.monogram_mtproto, with the Ambient TV patches) and libmonogram_mtproto.so. */
    const val MONOGRAM_INTERFACE = 1

    /**
     * Packages that must be installed before [module]: they provide libraries it links against.
     * Only in a build that does not embed them (Modular). Empty in the Full build.
     */
    fun requirements(module: SystemModule): Set<SystemModule> =
        if (module == SystemModule.MPV && SystemModuleAvailability.external(SystemModule.FFMPEG)) setOf(SystemModule.FFMPEG)
        else emptySet()
    @Volatile private var app: Context? = null

    // Only engines with a migrated first-load path are exposed. More contracts
    // are added as their actual adapter/build/release pipeline is migrated.
    // docs/system-modules.md lists each engine with the places it becomes visible.
    private val contracts: Map<SystemModule, SystemModuleRuntime.Contract> = buildMap {
        // Only a build that contains an engine's Kotlin/Java side can use a package of it.
        if (BuildConfig.SPOTIFY_ENABLED) put(SystemModule.SPOTIFY, SystemModuleRuntime.Contract(
            nativeRoots = setOf("libspotify_receiver_core.so"),
            hostLibraries = setOf("libc++_shared.so"),
            bundledOverrides = setOf("libspotify_receiver_core.so"),
            hostInterface = SPOTIFY_INTERFACE,
        ))
        // One self-contained library (Opus, OpenSSL, ENet are linked in); nothing links against it.
        if (BuildConfig.MOONLIGHT_NATIVE) put(SystemModule.MOONLIGHT, SystemModuleRuntime.Contract(
            nativeRoots = setOf("libmoonlight-core.so"),
            hostLibraries = emptySet(),
            bundledOverrides = setOf("libmoonlight-core.so"),
            hostInterface = MOONLIGHT_INTERFACE,
        ))
        // The Vulkan Slang runtime: one library the game renderer opens by name. Presets stay in the APK.
        // Its C++ parts (SPIRV-Cross, glslang) use the APK's libc++_shared, pinned by hash.
        if (BuildConfig.LIBRASHADER_NATIVE) put(SystemModule.SHADERS, SystemModuleRuntime.Contract(
            nativeRoots = setOf("liblibrashader_capi.so"),
            hostLibraries = setOf("libc++_shared.so"),
            bundledOverrides = setOf("liblibrashader_capi.so"),
            hostInterface = SHADERS_INTERFACE,
        ))
        // libmpv and its JNI shim. FFmpeg and the other shared libraries stay in the APK; the
        // package pins the ones it links against by hash, so it belongs to one APK build.
        // FFmpeg comes from a package only in a build that does not embed it: local audio and MPV
        // link against it, and two copies in one process must never happen. Which of the
        // optional libraries exist depends on the FFmpeg build.
        if (SystemModuleAvailability.external(SystemModule.FFMPEG)) put(SystemModule.FFMPEG, SystemModuleRuntime.Contract(
            nativeRoots = setOf("libavcodec.so", "libavformat.so", "libavfilter.so", "libavutil.so",
                "libswresample.so", "libswscale.so"),
            optionalNativeRoots = setOf("libavdevice.so", "libpostproc.so", "libplacebo.so"),
            hostLibraries = setOf("libc++_shared.so", "libass.so", "libfreetype.so", "libharfbuzz.so",
                "libfribidi.so", "libssl.so", "libcrypto.so"),
            hostInterface = FFMPEG_INTERFACE,
        ))
        put(SystemModule.MPV, SystemModuleRuntime.Contract(
            nativeRoots = setOf("libmpv.so", "libambientmpv.so"),
            // Allowed, not required: whichever of these the build produced as shared libraries.
            hostLibraries = setOf(
                "libc++_shared.so", "libavcodec.so", "libavdevice.so", "libavfilter.so", "libavformat.so",
                "libavutil.so", "libswresample.so", "libswscale.so", "libpostproc.so", "libass.so",
                "libplacebo.so", "libfreetype.so", "libharfbuzz.so", "libfribidi.so", "libssl.so", "libcrypto.so",
            ),
            bundledOverrides = setOf("libmpv.so", "libambientmpv.so"),
            hostInterface = MPV_INTERFACE,
            // The FFmpeg libraries MPV pins by hash may come from the FFmpeg package instead of the APK.
            allowedModuleDependencies = requirements(SystemModule.MPV),
        ))
        // projectM and its bridge. The players look the audio tap up only in an already loaded
        // library (RTLD_NOLOAD), so a package and the embedded copy can never both be active.
        put(SystemModule.PROJECTM, SystemModuleRuntime.Contract(
            nativeRoots = setOf("libprojectM-4.so", "libambientprojectm.so"),
            hostLibraries = setOf("libc++_shared.so"),
            bundledOverrides = setOf("libprojectM-4.so", "libambientprojectm.so"),
            hostInterface = PROJECTM_INTERFACE,
        ))
        // The game engine. Oboe, libadrenotools and the C++ runtime stay in the APK and are pinned
        // by hash; the Slang runtime and the cores are opened by name and are separate packages.
        put(SystemModule.LIBRETRODROID, SystemModuleRuntime.Contract(
            nativeRoots = setOf("liblibretrodroid.so"),
            hostLibraries = setOf("libc++_shared.so", "libadrenotools.so", "liboboe.so"),
            bundledOverrides = setOf("liblibretrodroid.so"),
            hostInterface = LIBRETRODROID_INTERFACE,
        ))
        // VLC, only with the self-built AAR that carries the loader hook. FFmpeg is linked into
        // libvlc.so; SVP and projectM are looked up by name in already loaded libraries.
        if (BuildConfig.VLC_HOST_LOADER) put(SystemModule.VLC, SystemModuleRuntime.Contract(
            nativeRoots = setOf("libvlc.so", "libvlcjni.so"),
            hostLibraries = setOf("libc++_shared.so"),
            bundledOverrides = setOf("libvlc.so", "libvlcjni.so"),
            hostInterface = VLC_INTERFACE,
        ))
        // The YouTube engine's JavaScript runtime; SmartTube's own code stays in the APK. Only
        // with sources that carry the loader hook.
        if (BuildConfig.J2V8_HOST_LOADER) put(SystemModule.SMARTTUBE, SystemModuleRuntime.Contract(
            nativeRoots = setOf("libj2v8.so"),
            hostLibraries = emptySet(),
            bundledOverrides = setOf("libj2v8.so"),
            // Upstream J2V8 names itself per ABI; nothing links against it.
            sonameAliases = mapOf("libj2v8.so" to "libj2v8-android-{abi}.so"),
            hostInterface = SMARTTUBE_INTERFACE,
        ))
        // Telegram's MTProto core. The binding code and JNA's own library stay in the APK.
        if (BuildConfig.MONOGRAM_NATIVE) put(SystemModule.MONOGRAM, SystemModuleRuntime.Contract(
            nativeRoots = setOf("libmonogram_mtproto.so"),
            hostLibraries = setOf("libc++_shared.so"),
            bundledOverrides = setOf("libmonogram_mtproto.so"),
            hostInterface = MONOGRAM_INTERFACE,
        ))
        // SVP is used from a package only by a build that does not embed it: the mpv/VLC adapters
        // open it by name, and two copies in one process must never happen. No override entry.
        if (SystemModuleAvailability.external(SystemModule.SVP)) put(SystemModule.SVP, SystemModuleRuntime.Contract(
            nativeRoots = setOf("libambientsvp.so"),
            hostLibraries = emptySet(),
            hostInterface = SVP_INTERFACE,
        ))
    }
    val supported: Set<SystemModule> get() = contracts.keys

    /** The module storage root is created by the first settings visit or download, never by a load. */
    private fun storageExists(): Boolean =
        app?.let { File(it.noBackupFilesDir, "system-modules").isDirectory } == true

    /** A package was downloaded on this device at some point (the store folder exists). */
    val hasPackageStorage: Boolean get() = storageExists()

    fun initialize(context: Context) {
        val first = synchronized(this) {
            if (app == null) { app = context.applicationContext; true } else false
        }
        if (first) {
            observeExternalSelections()
            // Local audio links against FFmpeg; a build without FFmpeg in the APK loads the package first.
            if (SystemModuleAvailability.external(SystemModule.FFMPEG))
                com.ambient.tv.ui.player.audio.LocalAudioBridge.Preload.hook = Runnable { loadFfmpegForApkLibrary() }
        }
    }

    /**
     * Modular build only: an engine the APK does not contain is shown from the first frame when
     * a package for it is installed. Reads the stored selection (metadata, no archive check; the
     * package is verified when it is loaded). The Full build has no external engine and skips this.
     */
    private fun observeExternalSelections() {
        val external = supported.filter(SystemModuleAvailability::external)
        if (external.isEmpty() || !downloadsEnabled || !storageExists()) return
        external.forEach { module ->
            runCatching { SystemModuleAvailability.observeSelection(module, session.store.selectedMetadata(module)?.version) }
                .onFailure { SystemModuleAvailability.reportSelectionFailure(module) }
        }
    }

    private data class Session(
        val file: RandomAccessFile,
        val lease: FileLock,
        val store: SystemModuleStore,
        val runtime: SystemModuleRuntime,
    )
    private val session: Session by lazy {
        val context = checkNotNull(app) { "System module host not initialized" }
        val root = File(context.noBackupFilesDir, "system-modules")
        if (!root.mkdirs() && !Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS))
            throw IOException("Cannot open module host storage")
        val processAbi = processAbi() ?: throw IOException("Unsupported process ABI")
        val store = SystemModuleStore(File(root, "packages"), BuildConfig.MODULES_PUBLIC_KEY,
            processAbi, HOST_API, Build.VERSION.SDK_INT)
        val runtimeRoot = File(root, "runtime")
        val file = RandomAccessFile(File(root, "process.lease"), "rw")
        try {
            // No other process is allowed to be using a package during GC.
            // If another process already holds a shared lease, skip GC safely.
            file.channel.tryLock()?.use {
                runCatching {
                    if (runtimeRoot.exists() && !Files.isSymbolicLink(runtimeRoot.toPath()))
                        runtimeRoot.deleteRecursively()
                    SystemModule.entries.forEach(store::collectUnused)
                }.onFailure { timber.log.Timber.w(it, "Module reclamation deferred") }
            }
            val lease = file.channel.lock(0L, Long.MAX_VALUE, true)
            try {
                val runtime = SystemModuleRuntime(context, store,
                    Os.sysconf(OsConstants._SC_PAGESIZE).takeIf { it > 0 } ?: 16384L,
                    contracts, runtimeRoot)
                Session(file, lease, store, runtime)
            } catch (e: Throwable) {
                lease.release()
                throw e
            }
        } catch (e: Throwable) {
            file.close()
            throw e
        }
    }

    private fun processAbi(): String? {
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        return abis.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") }
    }

    /** These functions are blocking; callers must dispatch to a worker. */
    fun selected(module: SystemModule): SystemModuleBuild? = selectedPackage(module)?.build

    private fun selectedPackage(module: SystemModule): SystemModuleStore.Package? {
        return try {
            val pkg = if (app == null || BuildConfig.MODULES_PUBLIC_KEY.isBlank()) null
                else session.store.currentForSelection(module)
            SystemModuleAvailability.observeSelection(module, pkg?.build?.version)
            pkg
        } catch (e: Exception) {
            SystemModuleAvailability.reportSelectionFailure(module)
            throw e
        }
    }

    val downloadsEnabled: Boolean get() = BuildConfig.MODULES_PUBLIC_KEY.isNotBlank()

    private val moduleLocks = SystemModule.entries.associateWith { Any() }

    fun installLatest(module: SystemModule, transfer: SystemModuleDownload = SystemModuleDownload()): SystemModuleBuild? = synchronized(moduleLocks.getValue(module)) {
        require(module in supported && downloadsEnabled)
        // What this engine links against comes first; without it no candidate is compatible.
        requirements(module).forEach { needed ->
            if (session.store.selectedMetadata(needed) == null && installLatest(needed, transfer) == null)
                throw IOException("Required package unavailable: ${needed.id}")
        }
        val transport = SystemModuleTransport(transfer)
        val old = session.store.selectedMetadata(module)
        val result = transport.installLatest(session.store, module, validateCandidate = {
            session.runtime.validateCandidate(module, it)
        }, compatible = {
            transfer.check()
            session.runtime.matchesHost(module, it)
        })?.build
        if (result != null && (result != old || SystemModuleAvailability.state(module).runtime == ModuleRuntimeState.FAILED))
            markChanged(module, old, result)
        result
    }

    fun install(module: SystemModule, tag: String): SystemModuleBuild? =
        synchronized(moduleLocks.getValue(module)) { install(module, tag, SystemModuleTransport()) }

    private fun install(module: SystemModule, tag: String, transport: SystemModuleTransport): SystemModuleBuild? {
        require(module in supported && downloadsEnabled)
        val old = session.store.selectedMetadata(module)
        val result = transport.install(session.store, module, tag, validateCandidate = {
            session.runtime.validateCandidate(module, it)
        }, compatible = { session.runtime.matchesHost(module, it) })?.build
        if (result != null && (result != old || SystemModuleAvailability.state(module).runtime == ModuleRuntimeState.FAILED))
            markChanged(module, old, result)
        return result
    }

    /**
     * This build can install [module] and does not embed it (Modular). "Add system" offers the
     * system of such an engine even while the engine is absent. Never true in the Full build.
     */
    fun offered(module: SystemModule): Boolean =
        module in supported && downloadsEnabled && SystemModuleAvailability.external(module)

    /**
     * Before an APK-owned library that links against FFmpeg is loaded (local audio): in a build
     * that does not embed FFmpeg, load it from the verified package first. Does nothing in a
     * build that embeds FFmpeg. Throws when the package is missing or fails.
     */
    fun loadFfmpegForApkLibrary() {
        if (!SystemModuleAvailability.external(SystemModule.FFMPEG)) return
        checkNotNull(loadSelected(SystemModule.FFMPEG)) { "FFmpeg package not installed" }
    }

    /** Local test build: packages are installed from a folder on the device instead of GitHub. */
    val localInstall: Boolean get() = BuildConfig.MODULES_LOCAL_KEY

    /** Folder a local test build reads [module]'s package from (adb push target). */
    fun localDirectory(module: SystemModule): File? =
        app?.getExternalFilesDir(null)?.let { File(File(it, "engines"), module.id) }

    /**
     * Local test build only. Same checks as a download: signature of the catalog (with the key
     * of the build machine), hash, size, version floor, interface number and candidate validation.
     */
    fun installLocal(module: SystemModule): SystemModuleBuild? = synchronized(moduleLocks.getValue(module)) {
        require(module in supported && downloadsEnabled && localInstall)
        requirements(module).forEach { needed ->
            if (session.store.selectedMetadata(needed) == null && installLocal(needed) == null)
                throw IOException("Required package unavailable: ${needed.id}")
        }
        val source = SystemModuleLocalSource(localDirectory(module) ?: return@synchronized null)
        val catalog = source.catalog() ?: return@synchronized null
        val old = session.store.selectedMetadata(module)
        val result = session.store.install(module, catalog.tag, catalog.manifest, catalog.signature,
            validateCandidate = { session.runtime.validateCandidate(module, it) },
            compatible = { session.runtime.matchesHost(module, it) },
        ) { source.open(it) }?.build
        if (result != null && (result != old || SystemModuleAvailability.state(module).runtime == ModuleRuntimeState.FAILED))
            markChanged(module, old, result)
        result
    }

    fun remove(module: SystemModule) {
        require(module in supported && downloadsEnabled)
        // Checked before this engine's lock is taken: a package others still link against stays.
        val dependents = supported.filter { module in requirements(it) && session.store.selectedMetadata(it) != null }
        if (dependents.isNotEmpty())
            throw IOException("Still required by: ${dependents.joinToString { it.id }}")
        removeLocked(module)
    }

    private fun removeLocked(module: SystemModule) = synchronized(moduleLocks.getValue(module)) {
        val old = session.store.selectedMetadata(module)
        session.store.remove(module)
        if (old != null) markChanged(module, old, null)
    }

    fun rollback(module: SystemModule): SystemModuleBuild? = synchronized(moduleLocks.getValue(module)) {
        require(module in supported && downloadsEnabled)
        val old = session.store.selectedMetadata(module)
        val result = session.store.rollback(module) { session.runtime.validateCandidate(module, it) }?.build
        if (result != null && result != old) markChanged(module, old, result)
        result
    }

    private fun markChanged(module: SystemModule, old: SystemModuleBuild?, new: SystemModuleBuild?) {
        // If the previous selection has not been loaded, never activate the
        // new version mid-process. Bundled/no-payload selection remains safe.
        if (!processSelections.containsKey(module)) {
            processSelections[module] = if (old == null) Result.success(null)
                else Result.failure(SystemModuleTrustException("Module selection changed; restart required"))
        }
        SystemModuleAvailability.selectionChanged(module, new?.version)
    }

    // A missing or authenticated-but-incompatible selection may fall back
    // before native execution. Corrupt packages, failed activation and linkage
    // never fall back: native constructors may already have executed.
    private val processSelections = java.util.concurrent.ConcurrentHashMap<SystemModule, Result<SystemModuleRuntime.Loaded?>>()
    fun loadSelected(module: SystemModule): SystemModuleRuntime.Loaded? {
        // Already selected engines never wait for a package update. The immutable
        // process selection is safe until restart, even if the store changes.
        processSelections[module]?.let { return it.getOrThrow() }
        return synchronized(moduleLocks.getValue(module)) {
            processSelections.getOrPut(module) {
                val started = android.os.SystemClock.elapsedRealtime()
                runCatching {
                    // Nothing was ever downloaded on this device: use the embedded engine without
                    // opening the store, taking the process lease or touching any other file.
                    val pkg = if (module !in supported || !storageExists()) null else selectedPackage(module)
                    if (pkg == null) null
                    else if (!session.store.isHostCompatible(pkg.build) || !session.runtime.matchesHost(module, pkg.build)) {
                        SystemModuleAvailability.reportIncompatibleSelection(module, pkg.build.version)
                        if (SystemModuleAvailability.bundled(module)) null
                        else throw SystemModuleTrustException("Downloaded module is incompatible with installed APK")
                    } else session.runtime.load(module, pkg)
                }.also { result -> logLoad(module, result, android.os.SystemClock.elapsedRealtime() - started) }
            }.onFailure { SystemModuleAvailability.reportFailure(module) }.getOrThrow()
        }
    }

    // Diagnostics (Settings > Diagnostics log). Names and versions only.
    private const val LOG = "modules"

    /** One line per engine and process, and only where a package is or should be involved. */
    private fun logLoad(module: SystemModule, result: Result<SystemModuleRuntime.Loaded?>, elapsedMs: Long) {
        val loaded = result.getOrNull()
        val error = result.exceptionOrNull()
        // Verification and extraction run on the caller's thread; the time and thread show
        // whether a large engine is first opened where it would stall the UI.
        val where = "${elapsedMs} ms on ${if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) "main" else "worker"}"
        when {
            error != null -> com.ambient.tv.diagnostics.DiagnosticLog.warn(LOG, "load ${module.id}: package failed after $where: ${error.javaClass.simpleName}: ${error.message}")
            loaded != null -> com.ambient.tv.diagnostics.DiagnosticLog.info(LOG, "load ${module.id}: package v${loaded.build.version} (${loaded.build.abi}), $where")
            SystemModuleAvailability.external(module) -> com.ambient.tv.diagnostics.DiagnosticLog.warn(LOG, "load ${module.id}: no package installed and not in this APK")
        }
    }

    /** Call once after the diagnostic log is ready: what this build expects and what is installed. */
    fun logState() {
        val external = SystemModule.entries.filter(SystemModuleAvailability::external)
        // The Full build with nothing downloaded has nothing to say.
        if (external.isEmpty() && !storageExists()) return
        val key = when {
            BuildConfig.MODULES_LOCAL_KEY -> "local-test"
            downloadsEnabled -> "release"
            else -> "none"
        }
        com.ambient.tv.diagnostics.DiagnosticLog.info(LOG, "packaging=${BuildConfig.MODULE_PACKAGING} key=$key abi=${processAbi()} " +
            "external=${external.joinToString(",") { it.id }.ifEmpty { "-" }} " +
            "installable=${supported.sortedBy { it.id }.joinToString(",") { it.id }.ifEmpty { "-" }}")
        supported.sortedBy { it.id }.forEach { module ->
            val state = SystemModuleAvailability.state(module)
            com.ambient.tv.diagnostics.DiagnosticLog.info(LOG, "${module.id}: in-apk=${SystemModuleAvailability.bundled(module)} " +
                "installed=${state.installedVersion?.let { "v$it" } ?: "-"} present=${SystemModuleAvailability.present(module)}" +
                (if (state.selectionError) " selection-error" else ""))
        }
    }

    /** Result of an install, removal or rollback started in Settings. */
    fun logAction(module: SystemModule, action: String, error: Throwable? = null, changed: Boolean = false) {
        if (error != null) com.ambient.tv.diagnostics.DiagnosticLog.warn(LOG, "$action ${module.id} failed: ${error.javaClass.simpleName}: ${error.message}")
        else com.ambient.tv.diagnostics.DiagnosticLog.info(LOG, "$action ${module.id}: " + (if (changed) "done" else "nothing to do") +
            ", installed=${SystemModuleAvailability.state(module).installedVersion?.let { "v$it" } ?: "-"}" +
            (if (SystemModuleAvailability.state(module).restartRequired) ", restart required" else ""))
    }
}
