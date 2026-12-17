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
    @Volatile private var app: Context? = null

    // Only engines with a migrated first-load path are exposed. More contracts
    // are added as their actual adapter/build/release pipeline is migrated.
    private val contracts = mapOf(
        SystemModule.SVP to SystemModuleRuntime.Contract(
            nativeRoots = setOf("libambientsvp.so"),
            bundledOverrides = setOf("libambientsvp.so"),
            hostBindingSha256 = BuildConfig.SVP_MODULE_BINDING_SHA256,
            requireSoname = true,
        ),
        SystemModule.SHADERS to SystemModuleRuntime.Contract(
            nativeRoots = setOf("liblibrashader_capi.so"),
            hostLibraries = setOf("libc++_shared.so"),
            bundledOverrides = setOf("liblibrashader_capi.so"),
            hostBindingSha256 = BuildConfig.SHADER_MODULE_BINDING_SHA256,
            requireSoname = true,
            dexAlternative = if (BuildConfig.SHADER_RUNTIME_BUNDLED)
                SystemModuleRuntime.Contract(assetOnly = true) else null,
        ),
        SystemModule.SHADERTOY to SystemModuleRuntime.Contract(assetOnly = true),
        SystemModule.SPOTIFY to SystemModuleRuntime.Contract(
            nativeRoots = setOf("libspotify_receiver_core.so"),
            hostLibraries = setOf("libc++_shared.so"),
            bundledOverrides = setOf("libspotify_receiver_core.so"),
            hostBindingSha256 = BuildConfig.SPOTIFY_MODULE_BINDING_SHA256,
        ),
        SystemModule.MPV to SystemModuleRuntime.Contract(
            nativeRoots = setOf("libmpv.so", "libambientmpv.so"),
            hostLibraries = setOf(
                "libc++_shared.so", "libavcodec.so", "libavdevice.so", "libavfilter.so",
                "libavformat.so", "libavutil.so", "libswresample.so", "libswscale.so",
                "libpostproc.so", "libass.so", "libplacebo.so", "libfreetype.so",
                "libharfbuzz.so", "libfribidi.so", "libssl.so", "libcrypto.so",
            ),
            bundledOverrides = setOf("libmpv.so", "libambientmpv.so"),
            hostBindingSha256 = BuildConfig.MPV_MODULE_BINDING_SHA256,
        ),
        SystemModule.PROJECTM to SystemModuleRuntime.Contract(
            nativeRoots = setOf("libprojectM-4.so", "libambientprojectm.so"),
            hostLibraries = setOf("libc++_shared.so"),
            bundledOverrides = setOf("libprojectM-4.so", "libambientprojectm.so"),
            hostBindingSha256 = BuildConfig.PROJECTM_MODULE_BINDING_SHA256,
        ),
    ) + mapOf(SystemModule.MONOGRAM to monogramContract()) + smartTubeContracts() + vlcContracts() + libretroContracts() + moonlightContracts()

    // During this migration the host still supplies the pinned Android resource
    // and shared-library graph. A build without those wrappers cannot load this format.
    private fun smartTubeContracts(): Map<SystemModule, SystemModuleRuntime.Contract> =
        if (BuildConfig.SMARTTUBE_HOST_RESOURCES) mapOf(
            SystemModule.SMARTTUBE to SystemModuleRuntime.Contract(
                entryClass = "com.ambient.tv.youtube.SmartTubeModuleAdapter",
                hostBindingSha256 = BuildConfig.SMARTTUBE_ADAPTER_SHA256,
                dexOwnership = ModuleDexOwnership.SMARTTUBE,
                dexNativeRoots = setOf("libj2v8.so"),
            )
        ) else emptyMap()
    
    private fun vlcContracts(): Map<SystemModule, SystemModuleRuntime.Contract> {
        if (BuildConfig.VLC_MODULE_BINDING_SHA256.isBlank()) return emptyMap()
        // LibVLC's Java bindings stay in the host; only its native libraries are packaged.
        return mapOf(SystemModule.VLC to SystemModuleRuntime.Contract(
            nativeRoots = setOf("libvlc.so", "libvlcjni.so"),
            hostLibraries = setOf("libc++_shared.so"),
            bundledOverrides = setOf("libvlc.so", "libvlcjni.so"),
            hostBindingSha256 = BuildConfig.VLC_MODULE_BINDING_SHA256,
        ))
    }

    private fun libretroContracts(): Map<SystemModule, SystemModuleRuntime.Contract> {
        if (BuildConfig.LIBRETRODROID_MODULE_BINDING_SHA256.isBlank()) return emptyMap()
        val dex = SystemModuleRuntime.Contract(
            entryClass = "com.ambient.tv.ui.games.LibretroModuleAdapter",
            hostBindingSha256 = BuildConfig.LIBRETRODROID_DEX_BINDING_SHA256,
            dexOwnership = ModuleDexOwnership.LIBRETRODROID,
            dexNativeRoots = setOf("liblibretrodroid.so"),
            dexOptionalNativeRoots = setOf("libc++_shared.so", "libadrenotools.so", "liboboe.so"),
        )
        val native = SystemModuleRuntime.Contract(
            nativeRoots = setOf("liblibretrodroid.so"),
            bundledOverrides = setOf("liblibretrodroid.so"),
            hostLibraries = setOf("libc++_shared.so", "libadrenotools.so", "liboboe.so"),
            hostBindingSha256 = BuildConfig.LIBRETRODROID_MODULE_BINDING_SHA256,
        )
        return mapOf(SystemModule.LIBRETRODROID to if (BuildConfig.LIBRETRODROID_DEX_ENABLED) dex else native)
    }

    private fun moonlightContracts(): Map<SystemModule, SystemModuleRuntime.Contract> =
        if (BuildConfig.MOONLIGHT_MODULE_BINDING_SHA256.isNotBlank()) mapOf(
            SystemModule.MOONLIGHT to SystemModuleRuntime.Contract(
                nativeRoots = setOf("libmoonlight-core.so"),
                bundledOverrides = setOf("libmoonlight-core.so"),
                hostBindingSha256 = BuildConfig.MOONLIGHT_MODULE_BINDING_SHA256,
            )
        ) else emptyMap()

    private fun monogramContract(): SystemModuleRuntime.Contract {
        val dex = SystemModuleRuntime.Contract(
            entryClass = "com.ambient.tv.data.telegram.MonogramModuleAdapter",
            hostBindingSha256 = BuildConfig.MONOGRAM_ADAPTER_SHA256,
            dexOwnership = ModuleDexOwnership.MONOGRAM,
            dexNativeRoots = setOf("libmonogram_mtproto.so", "libjnidispatch.so"),
        )
        return if (BuildConfig.MONOGRAM_NATIVE && BuildConfig.MONOGRAM_BINDING_SHA256.isNotBlank())
            SystemModuleRuntime.Contract(
                nativeRoots = setOf("libmonogram_mtproto.so"),
                hostLibraries = setOf("libc++_shared.so"),
                bundledOverrides = setOf("libmonogram_mtproto.so"),
                hostBindingSha256 = BuildConfig.MONOGRAM_BINDING_SHA256,
                dexAlternative = dex,
            )
        else dex
    }
    val supported: Set<SystemModule> get() = contracts.keys

    fun initialize(context: Context) {
        synchronized(this) {
            if (app == null) app = context.applicationContext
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
        val store = SystemModuleStore(File(root, "packages"), trust(context),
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

    @Volatile private var trustInstance: SystemModuleTrust? = null
    private fun trust(context: Context): SystemModuleTrust =
        trustInstance ?: synchronized(this) {
            trustInstance ?: SystemModuleTrust.forApp(context, BuildConfig.CORES_PUBLIC_KEY).also { trustInstance = it }
        }

    private fun processAbi(): String? {
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        return abis.firstOrNull { it in setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") }
    }

    /** These functions are blocking; callers must dispatch to a worker. */
    fun selected(module: SystemModule): SystemModuleBuild? = selectedPackage(module)?.build

    private fun selectedPackage(module: SystemModule): SystemModuleStore.Package? {
        return try {
            // Channel and local packages authenticate per tag; neither needs the other's key.
            val pkg = if (app == null) null else session.store.currentForSelection(module)
            SystemModuleAvailability.observeSelection(module, pkg?.build?.version)
            pkg
        } catch (e: Exception) {
            SystemModuleAvailability.reportSelectionFailure(module)
            throw e
        }
    }

    val downloadsEnabled: Boolean get() = BuildConfig.CORES_PUBLIC_KEY.isNotBlank()

    private val moduleLocks = SystemModule.entries.associateWith { Any() }

    fun installLatest(module: SystemModule, transfer: SystemModuleDownload = SystemModuleDownload()): SystemModuleBuild? = synchronized(moduleLocks.getValue(module)) {
        require(module in supported && downloadsEnabled)
        val transport = SystemModuleTransport(transfer)
        val old = session.store.selectedMetadata(module)
        val result = transport.installLatest(session.store, module, validateCandidate = {
            session.runtime.validateCandidate(module, it)
        }, compatible = {
            transfer.check()
            session.runtime.matchesHost(module, it)
        })?.build
        if (result != null && (result != old || SystemModuleAvailability.state(module).runtime == ModuleRuntimeState.FAILED)) {
            markChanged(module, old, result)
            announceInstalled(listOf(module))
        }
        result
    }

    /**
     * Installed libraries (downloaded or from a file) for which the channel holds a newer
     * compatible build, or whose installed build no longer fits this APK. Reads one release
     * listing and the signed catalogs only; nothing is downloaded or changed. Libraries that are
     * not installed are never looked up (the APK's own copies update with the app).
     */
    fun availableUpdates(transfer: SystemModuleDownload = SystemModuleDownload()): Map<SystemModule, SystemModuleBuild> {
        if (!downloadsEnabled) return emptyMap()
        val installed = supported.mapNotNull { module -> session.store.selectedMetadata(module)?.let { module to it } }
        if (installed.isEmpty()) return emptyMap()
        val transport = SystemModuleTransport(transfer)
        val tags = transport.allReleaseTags()
        val found = linkedMapOf<SystemModule, SystemModuleBuild>()
        for ((module, current) in installed) {
            transfer.check()
            val latest = try {
                transport.latestBuild(session.store, module, tags, compatible = { session.runtime.matchesHost(module, it) })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                timber.log.Timber.w(e, "System library %s: update check failed", module.id)
                null
            } ?: continue
            val fits = runCatching { session.store.isHostCompatible(current) && session.runtime.matchesHost(module, current) }
                .getOrDefault(false)
            if (latest.version > current.version || (!fits && latest != current)) found[module] = latest
        }
        return found
    }

    fun install(module: SystemModule, tag: String): SystemModuleBuild? =
        synchronized(moduleLocks.getValue(module)) { install(module, tag, SystemModuleTransport()) }

    private fun install(module: SystemModule, tag: String, transport: SystemModuleTransport): SystemModuleBuild? {
        require(module in supported && downloadsEnabled)
        val old = session.store.selectedMetadata(module)
        val result = transport.install(session.store, module, tag, validateCandidate = {
            session.runtime.validateCandidate(module, it)
        }, compatible = { session.runtime.matchesHost(module, it) })?.build
        if (result != null && (result != old || SystemModuleAvailability.state(module).runtime == ModuleRuntimeState.FAILED)) {
            markChanged(module, old, result)
            announceInstalled(listOf(module))
        }
        return result
    }

    fun remove(module: SystemModule) = synchronized(moduleLocks.getValue(module)) {
        require(module in supported)
        val old = session.store.selectedMetadata(module)
        session.store.remove(module)
        if (old != null) markChanged(module, old, null)
    }

    fun rollback(module: SystemModule): SystemModuleBuild? = synchronized(moduleLocks.getValue(module)) {
        require(module in supported)
        val old = session.store.selectedMetadata(module)
        val result = session.store.rollback(module) { session.runtime.validateCandidate(module, it) }?.build
        if (result != null && result != old) markChanged(module, old, result)
        result
    }

    /**
     * Installs every module of a local bundle (./build.sh modular-local) that this app
     * uses. The catalog must be signed with this APK's own key. Each module is staged,
     * verified and validated exactly like a download; one failure leaves the others.
     */
    fun installLocalBundle(file: File, check: () -> Unit = {}): List<SystemModuleLocalResult> {
        val context = checkNotNull(app) { "System module host not initialized" }
        val changed = mutableListOf<SystemModule>()
        return SystemModuleLocalBundle.open(file, trust(context)).use { bundle ->
            val modules = bundle.modules(supported)
            if (modules.isEmpty()) throw SystemModuleTrustException("Bundle contains no module of this app")
            modules.map { module ->
                check()
                synchronized(moduleLocks.getValue(module)) {
                    runCatching {
                        val old = session.store.selectedMetadata(module)
                        val result = session.store.install(module, bundle.tag, bundle.manifestBytes, bundle.signature,
                            validateCandidate = { session.runtime.validateCandidate(module, it) },
                            compatible = { session.runtime.matchesHost(module, it) },
                        ) { build -> bundle.open(build) }?.build
                        if (result != null && (result != old || SystemModuleAvailability.state(module).runtime == ModuleRuntimeState.FAILED)) {
                            markChanged(module, old, result)
                            changed += module
                        }
                        SystemModuleLocalResult(module, result, failed = false)
                    }.getOrElse { error ->
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        timber.log.Timber.w(error, "Local module %s not installed", module.id)
                        SystemModuleLocalResult(module, null, failed = true)
                    }
                }
            }
        }.also { announceInstalled(changed) }
    }

    /**
     * One app message per install action, also when the dialog is already closed: which system
     * libraries were installed and that they take effect after a restart (never hot-enabled).
     */
    private fun announceInstalled(modules: List<SystemModule>) {
        val context = app ?: return
        if (modules.isEmpty()) return
        val shaders = runCatching { context.getString(com.ambient.tv.R.string.module_settings_shaders) }
            .getOrDefault(SystemModule.SHADERS.id)
        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
            key = "modules:installed",
            title = com.ambient.tv.R.string.module_settings_title,
            message = com.ambient.tv.R.string.notice_module_installed,
            args = listOf(modules.joinToString(", ") { it.displayName(shaders) }),
            phase = com.ambient.tv.notifications.NoticePhase.SUCCESS,
            kind = com.ambient.tv.notifications.NoticeKind.SETTINGS,
            interruptPlayback = false,
        ))
    }

    /** Whether the selected package of [module] came from a local bundle. */
    fun selectedIsLocal(module: SystemModule): Boolean =
        runCatching { session.store.selectedTag(module)?.let(SystemModuleChannel::isLocalTag) == true }.getOrDefault(false)

    private fun markChanged(module: SystemModule, old: SystemModuleBuild?, new: SystemModuleBuild?) {
        timber.log.Timber.i("System library %s: version %s -> %s (%s), active after restart", module.id,
            old?.version ?: "none", new?.version ?: "none", new?.let { "${it.abi}/${it.profile}" } ?: "removed")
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
                runCatching {
                    val pkg = selectedPackage(module)
                    if (pkg == null) null
                    else if (!session.store.isHostCompatible(pkg.build) || !session.runtime.matchesHost(module, pkg.build)) {
                        SystemModuleAvailability.reportIncompatibleSelection(module, pkg.build.version)
                        if (SystemModuleAvailability.bundled(module)) null
                        else throw SystemModuleTrustException("Downloaded module is incompatible with installed APK")
                    } else session.runtime.load(module, pkg)
                }.also { selection ->
                    // One line per engine and process: which library this process runs (or why none).
                    selection.onSuccess { loaded ->
                        timber.log.Timber.i("System library %s: %s", module.id,
                            loaded?.let { "loaded version ${it.build.version} (${it.build.abi}/${it.build.profile})" }
                                ?: if (SystemModuleAvailability.bundled(module)) "using the APK's own copy" else "not installed")
                    }.onFailure { timber.log.Timber.w(it, "System library %s not loaded", module.id) }
                }
            }.onFailure { SystemModuleAvailability.reportFailure(module) }.getOrThrow()
        }
    }
}
