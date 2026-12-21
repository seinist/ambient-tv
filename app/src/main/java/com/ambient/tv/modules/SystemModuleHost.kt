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

    /** Changes even on reinstall of the same versionCode. No disk/network from UI getters. */
    val installationIdentity: String by lazy {
        val context = checkNotNull(app)
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val identity = "${context.applicationInfo.sourceDir}:${info.lastUpdateTime}:${BuildConfig.VERSION_CODE}:${processAbi()}"
        java.security.MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private val apkBuildVersion: Long by lazy {
        // Missing stamp (older/direct APK) is not evidence that an external build is newer.
        runCatching { checkNotNull(app).assets.open("system-module-build-version.txt").use {
            it.readBytes().decodeToString().trim().toLongOrNull() ?: 0L
        } }.getOrDefault(0L).takeIf { SystemModuleVersion.stampMillis(it) != null } ?: 0L
    }

    private fun bundledVersion(module: SystemModule): Long? =
        if (SystemModuleAvailability.bundled(module)) apkBuildVersion else null

    private fun effective(module: SystemModule) = session.store.effectiveSelection(module, bundledVersion(module))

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
            processAbi, HOST_API, Build.VERSION.SDK_INT, installationIdentity)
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
                    contracts, runtimeRoot, ::bundledVersion)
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

    fun storedSelection(module: SystemModule): SystemModuleBuild? {
        // Settings can still remove a dormant downloaded override. Availability
        // reports the actual selection of this APK, not the dormant package.
        return try {
            val (pkg, active) = session.store.storedForSettings(module, bundledVersion(module))
            // Only authenticated effective selections affect runtime availability.
            SystemModuleAvailability.observeSelection(module, pkg?.build?.version?.takeIf { active })
            pkg?.build
        } catch (e: Exception) {
            SystemModuleAvailability.reportSelectionFailure(module)
            throw e
        }
    }

    private fun selectedPackage(module: SystemModule): SystemModuleStore.Package? {
        return try {
            // Channel and local packages authenticate per tag; neither needs the other's key.
            val pkg = if (app == null) null else session.store.currentForSelection(module, bundledVersion(module))
            SystemModuleAvailability.observeSelection(module, pkg?.build?.version)
            pkg
        } catch (e: Exception) {
            SystemModuleAvailability.reportSelectionFailure(module)
            throw e
        }
    }

    val downloadsEnabled: Boolean get() = BuildConfig.CORES_PUBLIC_KEY.isNotBlank()

    private val moduleLocks = SystemModule.entries.associateWith { Any() }

    /** Explicit channel selection from System libraries (also the repair/switch action). */
    fun installLatest(module: SystemModule, transfer: SystemModuleDownload = SystemModuleDownload()): SystemModuleBuild? =
        installLatestInternal(module, transfer, null)

    /** Update-center actions never turn into an explicit channel switch or a downgrade. */
    fun installUpdate(module: SystemModule, offer: SystemModuleUpdateOffer,
                      transfer: SystemModuleDownload = SystemModuleDownload()): SystemModuleBuild? =
        installLatestInternal(module, transfer, offer)

    private fun installLatestInternal(module: SystemModule, transfer: SystemModuleDownload,
                                      update: SystemModuleUpdateOffer?): SystemModuleBuild? = synchronized(moduleLocks.getValue(module)) {
        require(module in supported && downloadsEnabled)
        if (update != null && !isCurrentOffer(module, update)) return@synchronized null
        val transport = SystemModuleTransport(transfer)
        val old = effective(module)?.build
        val result = transport.installLatest(session.store, module, validateCandidate = {
            session.runtime.validateCandidate(module, it)
        }, compatible = {
            transfer.check()
            session.runtime.matchesHost(module, it)
        }, update = update, bundledVersion = bundledVersion(module))?.build
        if (result != null && (result != old || SystemModuleAvailability.state(module).runtime == ModuleRuntimeState.FAILED)) {
            markChanged(module, old, result)
            announceInstalled(listOf(module))
        }
        result
    }

    private fun fits(module: SystemModule, build: SystemModuleBuild): Boolean =
        session.store.isHostCompatible(build) && session.runtime.matchesHost(module, build)

    /** Only an effective external selection can have a module-channel update. The APK's
     * own copy is updated by the APK updater; a dormant override is never discovered. */
    fun availableUpdates(transfer: SystemModuleDownload = SystemModuleDownload()): Map<SystemModule, SystemModuleUpdateOffer> {
        if (!downloadsEnabled) return emptyMap()
        val installed = supported.mapNotNull { module -> effective(module)?.let { module to it } }
        if (installed.isEmpty()) return emptyMap()
        val transport = SystemModuleTransport(transfer)
        val tags = transport.allReleaseTags()
        val found = linkedMapOf<SystemModule, SystemModuleUpdateOffer>()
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
            val offer = SystemModuleUpdateOffer(installationIdentity, current, latest)
            if (isCurrentOffer(module, offer)) found[module] = offer
        }
        return found
    }

    /** No network; cache entries must still refer to the current APK and exact package. */
    fun isCurrentOffer(module: SystemModule, offer: SystemModuleUpdateOffer): Boolean {
        if (module !in supported || !downloadsEnabled) return false
        return try {
            if (offer.hostIdentity != installationIdentity) return false
            val current = effective(module) ?: return false
            current == offer.selection && fits(module, offer.candidate) &&
                SystemModuleVersion.shouldOffer(current, offer.candidate, fits(module, current.build), bundledVersion(module))
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) {
            timber.log.Timber.w(error, "System library %s: cached offer invalid", module.id)
            false
        }
    }

    fun install(module: SystemModule, tag: String): SystemModuleBuild? =
        synchronized(moduleLocks.getValue(module)) { install(module, tag, SystemModuleTransport()) }

    private fun install(module: SystemModule, tag: String, transport: SystemModuleTransport): SystemModuleBuild? {
        require(module in supported && downloadsEnabled)
        val old = effective(module)?.build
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
        val old = effective(module)?.build
        session.store.remove(module)
        if (old != null) markChanged(module, old, null)
    }

    fun rollback(module: SystemModule): SystemModuleBuild? = synchronized(moduleLocks.getValue(module)) {
        require(module in supported)
        val old = effective(module)?.build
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
                        val old = effective(module)?.build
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
