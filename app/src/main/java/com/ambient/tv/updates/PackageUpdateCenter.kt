package com.ambient.tv.updates

import android.content.Context
import com.ambient.tv.R
import com.ambient.tv.data.browse.BrowseWorkBudget
import com.ambient.tv.data.l10n.LanguagePackChannel
import com.ambient.tv.data.l10n.LanguagePackStore
import com.ambient.tv.games.GameCoreManager
import com.ambient.tv.games.GamePackageUpdates
import com.ambient.tv.games.GameShaderPackChannel
import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleHost
import com.ambient.tv.modules.SystemModuleUpdateOffer
import com.ambient.tv.modules.SystemModuleVersion
import com.ambient.tv.notifications.AppNotice
import com.ambient.tv.notifications.AppNotifications
import com.ambient.tv.notifications.NoticeKind
import com.ambient.tv.notifications.NoticePhase
import com.ambient.tv.update.AppUpdater
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Everything the app can update after installing it once. */
enum class PackageUpdateKind { APP, MODULE, CORES, SHADERS, LANGUAGE }

/** One pending update. [id] is stable: a module id, a language tag, "cores", "shaders" or "app". */
data class PackageUpdate(
    val kind: PackageUpdateKind,
    val id: String,
    /** Version text of what is installed and of what is offered, where known. */
    val from: String? = null,
    val to: String? = null,
    /** Cores: how many loaded cores have a newer build. */
    val count: Int = 1,
    /** Exact cached module offer, preventing old UI actions from applying a different selection. */
    internal val moduleIdentity: String? = null,
) {
    val key: String get() = kind.name + ":" + id
}

data class PackageUpdatesState(
    val items: List<PackageUpdate> = emptyList(),
    val checking: Boolean = false,
    /** Keys of the updates being applied right now. */
    val applying: Set<String> = emptySet(),
    /** Keys of the updates whose last attempt failed (the item stays listed). */
    val failed: Set<String> = emptySet(),
    /** Off: only a notice. On: updates are installed in idle time (never during a game). */
    val automatic: Boolean = false,
)

/** What the Updates page can ask for; every action keeps running when the panel closes. */
interface PackageUpdateControls {
    fun refresh()
    fun checkNow()
    /** Opening the panel: repeats a check that is older than half an hour. */
    fun checkIfStale() {}
    fun apply(update: PackageUpdate)
    fun applyAll()
    fun setAutomatic(enabled: Boolean)
}

/** UI-safe snapshot of the update state: no disk or network from getters. */
object PackageUpdateStatus {
    internal val mutable = MutableStateFlow(PackageUpdatesState())
    val state: StateFlow<PackageUpdatesState> = mutable.asStateFlow()
}

/**
 * One update check and one update rule for all downloadable parts: system libraries, retro
 * cores, the shader pack, language packs and (Full build) the app. It reuses each part's own
 * signed channel; this class only gathers the findings and applies them alike.
 *
 * Automatic updates are off by default: then a new finding is announced once. Turned on, updates
 * are installed in idle time; a system library still only becomes active after a restart, games'
 * packages are never replaced while a game runs, and the app itself always needs the system's
 * confirmation, so it is only announced.
 */
@Singleton
class PackageUpdateCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gamePackages: GamePackageUpdates,
    private val cores: GameCoreManager,
    private val shaderChannel: GameShaderPackChannel,
    private val languages: LanguagePackChannel,
    private val appUpdater: AppUpdater,
) : PackageUpdateControls {
    /** App-owned, so an update started from the panel finishes after the panel closes. */
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val prefs get() = preferences(context)
    private val mutex = Mutex()
    private val moduleCacheLock = Any()
    /** Exact signed candidate and installed selection, scoped to this APK installation. */
    @Volatile private var modules: Map<String, SystemModuleUpdateOffer> = readModules()

    val state: StateFlow<PackageUpdatesState> get() = PackageUpdateStatus.state

    init {
        // Only the switch: the list is computed on a worker (check, panel), never on injection.
        PackageUpdateStatus.mutable.update { it.copy(automatic = automaticEnabled(context)) }
    }

    override fun setAutomatic(enabled: Boolean) {
        setAutomatic(context, enabled)
        // Turned on with updates waiting: install them now (idle rules as for the daily check).
        if (enabled) scope.launch { applyAllNow(automatic = true) }
    }

    override fun refresh() { scope.launch { publish() } }
    override fun checkNow() {
        lastInteractiveCheck = System.currentTimeMillis()
        scope.launch { runCheck(force = true, automatic = false) }
    }

    /** Wall time of the last check the panel started; the daily check alone missed new releases. */
    @Volatile private var lastInteractiveCheck = 0L

    override fun checkIfStale() {
        val now = System.currentTimeMillis()
        if (state.value.checking || now - lastInteractiveCheck in 0L until STALE_MS) return
        checkNow()
    }
    override fun apply(update: PackageUpdate) { scope.launch { applyNow(update) } }
    override fun applyAll() { scope.launch { applyAllNow(automatic = false) } }

    /** Start of the app, in idle time: the daily checks, then install or announce. */
    suspend fun checkWhenIdle() {
        BrowseWorkBudget.awaitIdleOr()
        runCheck(force = false, automatic = true)
    }

    private suspend fun runCheck(force: Boolean, automatic: Boolean) {
        mutex.withLock {
            PackageUpdateStatus.mutable.update { it.copy(checking = true) }
            try {
                attempt("game packages") {
                    if (automatic) gamePackages.checkWhenIdle() else gamePackages.check(force = true)
                }
                val now = System.currentTimeMillis()
                if (force || prefs.getString(KEY_MODULES_HOST, null) != SystemModuleHost.installationIdentity ||
                    now - prefs.getLong(KEY_MODULES_CHECKED, 0L) !in 0L until INTERVAL_MS) {
                    attempt("system libraries") {
                        val found = withContext(Dispatchers.IO) { SystemModuleHost.availableUpdates() }
                        synchronized(moduleCacheLock) {
                            modules = found.entries.associate { (module, offer) -> module.id to offer }
                            prefs.edit().putLong(KEY_MODULES_CHECKED, now)
                                .putString(KEY_MODULES_HOST, SystemModuleHost.installationIdentity)
                                .putString(KEY_MODULES, Json.encodeToString(modules)).apply()
                        }
                    }
                }
                if (!automatic && appUpdater.installedVariant != null) appUpdater.check()
            } finally {
                PackageUpdateStatus.mutable.update { it.copy(checking = false) }
                publish()
            }
        }
        if (automatic) {
            if (automaticEnabled(context)) applyAllNow(automatic = true) else announce()
        }
    }

    /** Recomputes the list from what each part currently knows: no network, a few small files. Call on a worker. */
    fun publish() {
        val items = buildList {
            appUpdater.state.value.let { app ->
                val offer = app.offer
                if (offer != null && app.skipped != offer.manifest.versionCode)
                    add(PackageUpdate(PackageUpdateKind.APP, "app", com.ambient.tv.BuildConfig.VERSION_NAME, offer.displayVersion))
            }
            modules.forEach { (id, offer) ->
                val module = SystemModule.fromId(id) ?: return@forEach
                if (SystemModuleHost.isCurrentOffer(module, offer))
                    add(PackageUpdate(PackageUpdateKind.MODULE, id,
                        SystemModuleVersion.display(offer.selection.build.version),
                        SystemModuleVersion.display(offer.candidate.version),
                        moduleIdentity = offer.identity()))
            }
            gamePackages.state.value.let { games ->
                if (games.cores > 0) add(PackageUpdate(PackageUpdateKind.CORES, "cores", count = games.cores))
                if (games.shaders) add(PackageUpdate(PackageUpdateKind.SHADERS, "shaders"))
            }
            runCatching { LanguagePackStore.installed(context) }.getOrDefault(emptyList())
                .filter { !it.current }
                .forEach { add(PackageUpdate(PackageUpdateKind.LANGUAGE, it.tag, it.appVersion.ifBlank { null }, com.ambient.tv.BuildConfig.VERSION_NAME)) }
        }
        PackageUpdateStatus.mutable.update { current ->
            current.copy(items = items, failed = current.failed.filterTo(mutableSetOf()) { key -> items.any { it.key == key } })
        }
    }

    /** Applies every listed update one after another; a failure of one leaves the others. */
    suspend fun applyAllNow(automatic: Boolean = false) {
        for (update in state.value.items) {
            if (automatic && update.kind == PackageUpdateKind.APP) continue
            if (automatic && update.kind in GAME_KINDS && com.ambient.tv.ui.gamepad.GameInputRouting.active) continue
            applyNow(update)
        }
    }

    /** Applies one update. Returns false when it could not be applied (the item stays listed). */
    suspend fun applyNow(update: PackageUpdate): Boolean {
        if (update.key in state.value.applying) return false
        PackageUpdateStatus.mutable.update { it.copy(applying = it.applying + update.key, failed = it.failed - update.key) }
        val ok = try {
            when (update.kind) {
                PackageUpdateKind.APP -> {
                    // Download first; installing needs the system's confirmation and is offered once ready.
                    if (appUpdater.state.value.ready) appUpdater.install() else { appUpdater.download(); true }
                }
                PackageUpdateKind.MODULE -> {
                    val module = SystemModule.fromId(update.id)
                    val offer = modules[update.id]
                    if (module == null || offer == null || update.moduleIdentity != offer.identity()) false
                    else {
                        val result = withContext(Dispatchers.IO) { SystemModuleHost.installUpdate(module, offer) }
                        // Null means the exact offer is no longer installable, not
                        // permission to substitute a different release. Force the next check.
                        synchronized(moduleCacheLock) {
                            if (modules[update.id] == offer) {
                                modules = modules - update.id
                                val edit = prefs.edit().putString(KEY_MODULES, Json.encodeToString(modules))
                                if (result == null) edit.remove(KEY_MODULES_CHECKED)
                                edit.apply()
                            }
                        }
                        result != null
                    }
                }
                PackageUpdateKind.CORES -> {
                    val summary = cores.updateInstalled(onCore = { _, _, _ -> }, onProgress = { _, _ -> })
                    attempt("game packages") { gamePackages.check(force = true, includeShaders = false) }
                    summary.failed.isEmpty()
                }
                PackageUpdateKind.SHADERS -> {
                    shaderChannel.installLatest()
                    attempt("game packages") { gamePackages.check(force = true, includeCores = false) }
                    true
                }
                PackageUpdateKind.LANGUAGE -> languages.updateToCurrent(update.id)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            timber.log.Timber.w(error, "Update %s failed", update.key)
            false
        } finally {
            PackageUpdateStatus.mutable.update { it.copy(applying = it.applying - update.key) }
        }
        timber.log.Timber.i("Update %s: %s", update.key, if (ok) "applied" else "failed")
        if (!ok) PackageUpdateStatus.mutable.update { it.copy(failed = it.failed + update.key) }
        publish()
        return ok
    }

    /** One app message per new finding, so the same pending updates are not repeated. */
    private fun announce() {
        val items = state.value.items
        val fingerprint = items.joinToString("|") { it.key + "=" + (it.to ?: it.count.toString()) }
        if (items.isEmpty()) {
            prefs.edit().remove(KEY_ANNOUNCED).apply()
            return
        }
        if (prefs.getString(KEY_ANNOUNCED, null) == fingerprint) return
        prefs.edit().putString(KEY_ANNOUNCED, fingerprint).apply()
        AppNotifications.post(AppNotice(
            key = "updates:available",
            title = R.string.updates_title,
            message = R.string.updates_available_notice,
            args = listOf(items.size.toString()),
            phase = NoticePhase.INFO,
            kind = NoticeKind.SETTINGS,
            interruptPlayback = false,
        ))
    }

    private suspend fun <T> attempt(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        timber.log.Timber.i(error, "Update check of %s failed", what)
        null
    }

    private fun readModules(): Map<String, SystemModuleUpdateOffer> = runCatching {
        Json.decodeFromString<Map<String, SystemModuleUpdateOffer>>(prefs.getString(KEY_MODULES, "{}").orEmpty())
    }.getOrDefault(emptyMap())

    companion object {
        private const val INTERVAL_MS = 24L * 60 * 60 * 1000
        private const val KEY_AUTOMATIC = "automatic"
        private const val KEY_MODULES = "module_offers_v2"
        private const val KEY_MODULES_HOST = "module_offers_host_v2"
        private const val KEY_MODULES_CHECKED = "module_offers_checked_v2"
        private const val KEY_ANNOUNCED = "announced"
        /** A panel check this recent is shown as is. */
        private const val STALE_MS = 30 * 60_000L
        private val GAME_KINDS = setOf(PackageUpdateKind.CORES, PackageUpdateKind.SHADERS)

        private fun preferences(context: Context) =
            context.getSharedPreferences("package_updates", Context.MODE_PRIVATE)

        /** Readable without the graph, e.g. by the language pack start-up step. */
        fun automaticEnabled(context: Context): Boolean = preferences(context).getBoolean(KEY_AUTOMATIC, false)

        /** The switch (Settings and the Updates page); the first check and install follow the center. */
        fun setAutomatic(context: Context, enabled: Boolean) {
            preferences(context).edit().putBoolean(KEY_AUTOMATIC, enabled).apply()
            PackageUpdateStatus.mutable.update { it.copy(automatic = enabled) }
        }

        /** Application start: the switch's state for the UI before the center exists. */
        fun loadSwitch(context: Context) {
            PackageUpdateStatus.mutable.update { it.copy(automatic = automaticEnabled(context)) }
        }
    }
}
