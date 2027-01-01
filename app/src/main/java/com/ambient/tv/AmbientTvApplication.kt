package com.ambient.tv

import kotlinx.coroutines.launch

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import okio.Path.Companion.toOkioPath
import coil3.memory.MemoryCache
import com.ambient.tv.ui.performance.ForegroundTrimMemoryCache
import com.ambient.tv.ui.performance.ArtworkCacheOwners
import com.ambient.tv.ui.performance.ProcessMemoryReclaim
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Provider
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.di.SharedOkHttp
import com.ambient.tv.diagnostics.StartupTrace
import com.ambient.tv.network.MediaImageAuthInterceptor
import com.ambient.tv.network.MediaArtworkDiskCacheInterceptor
import com.ambient.tv.spotify.SpotifyRepository
import com.ambient.tv.ui.UiLocaleContext
import com.ambient.tv.connectivity.ResumeConnectivityMonitor
import com.ambient.tv.ui.performance.PerformanceProfileResolver
import com.ambient.tv.util.runBestEffort
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher

/** Loader for full-screen backdrops and hero art (own small memory cache, shared disk cache). */
fun backdropImageLoader(context: Context): coil3.ImageLoader =
    (context.applicationContext as? AmbientTvApplication)?.backdropImageLoader
        ?: coil3.SingletonImageLoader.get(context)

@HiltAndroidApp
class AmbientTvApplication : Application(), coil3.SingletonImageLoader.Factory,
    com.ambient.tv.data.l10n.LanguagePackHost {
    override val languagePackOverlay = com.ambient.tv.data.l10n.LanguagePackOverlay()
    override val baseResources: android.content.res.Resources get() = super.getResources()
    // Not a wrapped base context: ActivityThread casts the Application's base to ContextImpl.
    override fun getResources(): android.content.res.Resources = languagePackOverlay.resources(super.getResources())

    override fun attachBaseContext(base: Context) = StartupTrace.section("startup: application attach") {
        val (configured, pack) = UiLocaleContext.configure(base)
        languagePackOverlay.setPack(pack)
        super.attachBaseContext(configured)
        // Providers and Hilt can construct storage clients before Application.onCreate.
        StartupTrace.section("startup: app storage") { com.ambient.tv.data.local.AppStorage.init(base) }
    }

    @Inject lateinit var onlineServiceAvailability: com.ambient.tv.data.browse.OnlineServiceAvailability
    @Inject lateinit var hostConnectivity: com.ambient.tv.connectivity.HostConnectivity
    @Inject lateinit var preferences: AppPreferences
    @Inject lateinit var moonlightPreloader: Provider<com.ambient.tv.moonlight.MoonlightBrowsePreloader>
    @Inject lateinit var tvheadendGuideRepository: Provider<com.ambient.tv.tvheadend.data.TvheadendRepository>
    @Inject lateinit var spotifyRepository: Provider<SpotifyRepository>
    @Inject lateinit var filesPhotoSource: Provider<com.ambient.tv.data.photos.FilesPhotoSource>
    @Inject lateinit var telegramRepository: Provider<com.ambient.tv.data.telegram.TelegramRepository>
    @Inject lateinit var resumeConnectivityMonitor: ResumeConnectivityMonitor
    @Inject lateinit var dlnaRenderer: com.ambient.tv.renderer.DlnaRenderer
    @Inject lateinit var youTubeTvLink: com.ambient.tv.youtube.YouTubeTvLink
    @Inject lateinit var mediaImageAuthInterceptor: Provider<MediaImageAuthInterceptor>
    @Inject lateinit var mediaArtworkDiskCacheInterceptor: Provider<MediaArtworkDiskCacheInterceptor>
    @Inject lateinit var mediaArtworkRefreshProvider: Provider<com.ambient.tv.network.MediaArtworkRefresh>
    val mediaArtworkRefresh get() = mediaArtworkRefreshProvider.get()
    @Inject lateinit var mediaArtworkNetworkAccessProvider: Provider<com.ambient.tv.network.MediaArtworkNetworkAccess>
    val mediaArtworkNetworkAccess get() = mediaArtworkNetworkAccessProvider.get()
    @Inject lateinit var mediaArtworkNetworkInterceptor: Provider<com.ambient.tv.network.MediaArtworkNetworkInterceptor>
    @Inject lateinit var performanceProfileResolver: PerformanceProfileResolver
    @Inject lateinit var gameLibraryWork: Provider<com.ambient.tv.ui.games.GameLibraryWork>
    @Inject lateinit var myMediaWork: Provider<com.ambient.tv.data.mymedia.MyMediaWork>
    @Inject lateinit var packageUpdates: Provider<com.ambient.tv.updates.PackageUpdateCenter>
    @Inject @SharedOkHttp lateinit var sharedConnectionPool: ConnectionPool
    @Inject @SharedOkHttp lateinit var sharedDispatcher: Dispatcher

    /**
     * Artwork decoding is CPU work, but it must yield to Compose/RenderThread while the user is
     * moving through a browse view. Keep Coil's two decoder slots on Android background-priority
     * threads instead of the normal-priority Dispatchers.IO pool.
     */
    /**
     * Artwork loaded ahead of the cards (ArtworkAhead) decodes on one background-priority thread of
     * its own, on TV and phones: visible cards keep their decoder threads, and Compose and the
     * RenderThread keep the CPU while browsing.
     */
    internal val artworkAheadDispatcher by lazy {
        Executors.newSingleThreadExecutor { work ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                work.run()
            }, "artwork-ahead").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }

    private val artworkDecoderDispatcher by lazy {
        Executors.newFixedThreadPool(2) { work ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                work.run()
            }, "artwork-decode")
        }.asCoroutineDispatcher()
    }

    /** One OkHttp client for both image loaders; shared with the API pool and dispatcher. */
    private val imageClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .addInterceptor(mediaImageAuthInterceptor.get())
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            // Artwork tokens stay on their server even when it redirects elsewhere.
            .let(com.ambient.tv.network.CredentialRedirectGuard::install)
            .build()
    }

    /** One disk cache for both loaders: a backdrop fetched once is a card thumbnail's neighbour on disk. */
    private val imageDiskCache: DiskCache by lazy {
        DiskCache.Builder()
            .directory(com.ambient.tv.data.local.AppStorage.cacheDir(this, "image_cache").toOkioPath())
            .maxSizePercent(if (systemLowRamDevice()) 0.02 else 0.04)
            .build()
    }

    /**
     * Default Coil loader plus Files images (local/SMB/NFS) for the photo viewer.
     * Shares the API [ConnectionPool]/[Dispatcher] so artwork cannot unbounded-parallel
     * with Retrofit. Keeps [MediaImageAuthInterceptor] for JF/Emby/Plex header auth.
     *
     * Its memory cache holds browse cards only. Full-screen backdrops load through
     * [backdropImageLoader]: a few focus moves on Home used to push every visible card out of
     * the shared cache, and the cards then reloaded visibly on the way back.
     */
    override fun newImageLoader(context: coil3.PlatformContext): coil3.ImageLoader =
        buildImageLoader(backdrop = false)

    val backdropImageLoader: coil3.ImageLoader by lazy {
        buildImageLoader(backdrop = true)
    }

    // Only constructed caches are reachable here. Memory callbacks and settings must
    // not initialize Coil, disk storage, providers or the other lazy loader.
    private val artworkCaches = ArtworkCacheOwners<ForegroundTrimMemoryCache>()

    private fun newArtworkMemoryCache(backdrop: Boolean): ForegroundTrimMemoryCache =
        artworkCaches.create(backdrop, { preferences.imageCacheMb }) { chosen ->
            val lowRam = systemLowRamDevice()
            val total = totalMemoryBytes()
            val bytes = if (backdrop) com.ambient.tv.ui.performance.backdropMemoryCacheBudgetBytes(lowRam, total, chosen)
                else com.ambient.tv.ui.performance.imageMemoryCacheBudgetBytes(lowRam, total, chosen)
            ForegroundTrimMemoryCache(MemoryCache.Builder().maxSizeBytes(bytes).build()) { lastTrimLevel }
        }

    private fun buildImageLoader(backdrop: Boolean): coil3.ImageLoader {
        val lowRam = isLowRamDevice()
        return coil3.ImageLoader.Builder(this)
            .apply {
                if (com.ambient.tv.ui.mobile.isTelevision(this@AmbientTvApplication)) {
                    // Visible cards and the ahead window share this budget. A burst of entering
                    // artwork must leave CPU cores available for Compose and RenderThread.
                    decoderCoroutineContext(artworkDecoderDispatcher)
                }
            }
            .memoryCache { newArtworkMemoryCache(backdrop) }
            .diskCache { imageDiskCache }
            .allowRgb565(lowRam || performanceProfileResolver.current().constrainImageDecodeSize)
            .components {
                // Coil 3 has no built-in network loading; the shared client keeps auth headers.
                add(mediaArtworkNetworkInterceptor.get())
                add(mediaArtworkDiskCacheInterceptor.get())
                add(OkHttpNetworkFetcherFactory(callFactory = { imageClient }))
                add(com.ambient.tv.data.photos.FileImageKeyer())
                add(com.ambient.tv.data.photos.FileImageFetcher.Factory { filesPhotoSource.get() })
                // Monogram cards: the post's real thumbnail, loaded only for visible cards.
                add(com.ambient.tv.data.telegram.MonogramSharpCacheInterceptor { telegramRepository.get() })
                add(com.ambient.tv.data.telegram.MonogramThumbFetcher.Factory { telegramRepository.get() })
                // Game covers on cards: a small disk-cached copy instead of the stored original.
                add(com.ambient.tv.games.metadata.GameArtworkThumbInterceptor(java.io.File(filesDir, "game_artwork")))
                add(com.ambient.tv.games.metadata.GameArtworkThumbKeyer())
                add(com.ambient.tv.games.metadata.GameArtworkThumbFetcher.Factory())
            }
            .build()
    }

    /** Read by [com.ambient.tv.ui.performance.ForegroundTrimMemoryCache] during Coil's trim callback. */
    @Volatile private var lastTrimLevel: Int = 0

    override fun onTrimMemory(level: Int) {
        // Set before super: Application.onTrimMemory dispatches to Coil's registered callback.
        lastTrimLevel = level
        dispatchMemoryPressure(level)
        // Android may kill a background TV process before another trim callback.
        // On 32-bit/low-RAM devices discard only cached references on UI_HIDDEN;
        // the disk cache, selected cache size, and active image/decoder owners stay intact.
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
            (!android.os.Process.is64Bit() || systemLowRamDevice())) {
            val (cards, backdrops) = artworkCaches.snapshot()
            cards?.reclaimForPlayback()
            backdrops?.reclaimForPlayback()
        }
        if (level < android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
            com.ambient.tv.diagnostics.DiagnosticLog.enabled) {
            val (cards, backdrops) = artworkCaches.snapshot()
            Timber.i("Memory warning: level=%d, card cache %d/%d KiB, backdrop cache %d/%d KiB", level,
                (cards?.size ?: 0L) / 1024L, (cards?.maxSize ?: 0L) / 1024L,
                (backdrops?.size ?: 0L) / 1024L, (backdrops?.maxSize ?: 0L) / 1024L)
        }
        super.onTrimMemory(level)
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        // Older devices may deliver only this callback. Release cache references,
        // never the active painters or any native resource leases.
        val level = android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        lastTrimLevel = level
        dispatchMemoryPressure(level)
        val (cards, backdrops) = artworkCaches.snapshot()
        cards?.trimToSize(0)
        backdrops?.trimToSize(0)
        super.onLowMemory()
    }

    private val playbackHeapPressure = com.ambient.tv.ui.player.PlaybackHeapPressure()

    /** Called on the playback/main looper. Drop only disposable cache references and cancel
     * speculative work; never force GC or touch active decoder/native/bitmap owners. */
    internal fun reclaimPlaybackHeap(force: Boolean = false) {
        val runtime = Runtime.getRuntime()
        val used = runtime.totalMemory() - runtime.freeMemory()
        val constrained = !android.os.Process.is64Bit() || performanceProfileResolver.isLowEndDevice()
        val native = if (constrained) android.os.Debug.getNativeHeapAllocatedSize() else 0L
        if (!playbackHeapPressure.shouldReclaim(android.os.SystemClock.elapsedRealtime(),
                used, runtime.maxMemory(), force, nativeHeap = native, constrainedProcess = constrained)) return
        val (cards, backdrops) = artworkCaches.snapshot()
        cards?.reclaimForPlayback()
        backdrops?.reclaimForPlayback()
        dispatchMemoryPressure(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        Timber.w("Playback heap pressure: Java %d/%d MiB, native %d MiB (sampled=%b); reclaimed disposable caches",
            used / (1024 * 1024), runtime.maxMemory() / (1024 * 1024), native / (1024 * 1024), constrained)
    }

    private fun dispatchMemoryPressure(level: Int) {
        com.ambient.tv.data.browse.BrowseWorkBudget.onMemoryTrim(level)
        ProcessMemoryReclaim.registry.onTrim(level)
        com.ambient.tv.diagnostics.SystemConditionLog.trimMemory(level)
    }

    /** Applies the card memory chosen in Settings (0 = automatic) to both running loaders. */
    fun applyImageCacheMb(chosenMb: Int) {
        val lowRam = systemLowRamDevice()
        val total = totalMemoryBytes()
        artworkCaches.resizeExisting(chosenMb) { cache, backdrop ->
            val bytes = if (backdrop) com.ambient.tv.ui.performance.backdropMemoryCacheBudgetBytes(lowRam, total, chosenMb)
                else com.ambient.tv.ui.performance.imageMemoryCacheBudgetBytes(lowRam, total, chosenMb)
            cache.resize(bytes)
        }
    }

    /** Automatic card budget of this device, shown next to the choices in Settings. */
    fun automaticImageCacheMb(): Int =
        (com.ambient.tv.ui.performance.imageMemoryCacheBudgetBytes(systemLowRamDevice(), totalMemoryBytes()) / (1024L * 1024L)).toInt()

    private fun systemLowRamDevice(): Boolean =
        (getSystemService(ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true

    private fun totalMemoryBytes(): Long {
        val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
        return runCatching { ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem }.getOrDefault(0L)
    }

    /** Decode format and effects only; the cache budgets above do not follow this classification. */
    private fun isLowRamDevice(): Boolean = systemLowRamDevice() || performanceProfileResolver.isLowEndDevice()

    override fun onCreate(): Unit = StartupTrace.section("startup: application create") {
        StartupTrace.section("startup: application injection") { super.onCreate() }
        com.ambient.tv.modules.SystemModuleHost.initialize(this)
        com.ambient.tv.updates.PackageUpdateCenter.loadSwitch(this)
        // Profile-gated SVP preparation starts off the UI thread before first playback.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { performanceProfileResolver.current() }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            // The players' PCM tap first: VLC, MPV and projectM only find an already loaded one.
            com.ambient.tv.ui.player.backend.NativePcmTap.ensureLoaded()
            com.ambient.tv.ui.common.projectm.ProjectMAvailability.probe()
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.ambient.tv.ui.player.backend.MpvBackendAvailability.probe()
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.ambient.tv.youtube.SmartTubeModuleRuntime.probe()
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.ambient.tv.ui.games.LibretroFrontendAvailability.probe()
        }
        com.ambient.tv.data.local.StorageVolumeWatcher.register(this)
        com.ambient.tv.ui.player.PlayerOutputRecovery.install()
        // Clean private abandoned two-pass media after process death. The
        // directory lock prevents another live process losing its source.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            // A device that has never used two-pass HDR has no abandoned snapshots.
            // First actual use initializes and locks the same directory on demand.
            val directory = java.io.File(noBackupFilesDir, "hdr-scene")
            if (directory.isDirectory) runBestEffort {
                com.ambient.tv.ui.player.backend.HdrSceneStorage.initialize(directory)
            }
        }
        if (BuildConfig.DEBUG || BuildConfig.LOGCAT_DIAGNOSTICS) {
            Timber.plant(Timber.DebugTree())
        }
        // Optional file log for release builds; plants its own Timber tree (Settings → Diagnostics).
        com.ambient.tv.diagnostics.DiagnosticLog.init(this, preferences.diagnosticLogEnabled)
        // Storage resolves in attachBaseContext, before any tree exists; report its outcome now.
        com.ambient.tv.data.local.AppStorage.drainStartupNotes().forEach { (priority, message) ->
            Timber.tag("storage").log(priority, "%s", message)
        }
        // Heavy picture processing that stalled the previous process is reset before anything plays.
        com.ambient.tv.ui.player.PlaybackProcessingGuard.recoverAfterCrash(this)
        // One thermal listener feeds optional-work admission even with logging disabled.
        com.ambient.tv.diagnostics.SystemConditionLog.start(
            this, com.ambient.tv.data.browse.BrowseWorkBudget::onThermalStatus,
        )
        // Device benchmarking from adb; registered only in LOGCAT_DIAGNOSTICS builds.
        com.ambient.tv.diagnostics.DiagnosticImageReceiver.register(this)
        // Written into a crash report; engine and source only, never URLs or titles.
        com.ambient.tv.diagnostics.CrashReports.playbackDescription = {
            val snapshot = com.ambient.tv.ui.player.BackgroundPlaybackSession.snapshot.value
            val handle = com.ambient.tv.ui.player.BackgroundPlaybackSession.activeHandle()
            "active=${snapshot.active} backend=${snapshot.backend.ifBlank { "none" }} handle=${handle?.javaClass?.simpleName} " +
                "source=${snapshot.metadata?.source} live=${snapshot.metadata?.isLive} video=${snapshot.metadata?.hasVideo} " +
                "playing=${snapshot.playing} positionMs=${snapshot.status.positionMs} replacing=${snapshot.replacingSource} " +
                "error=${snapshot.status.error != null}"
        }
        com.ambient.tv.companion.CompanionShareTargets.syncShareEntry(this)
        hostConnectivity.start()
        com.ambient.tv.notifications.PlaybackNoticeScope.playingSystems = {
            com.ambient.tv.ui.player.BackgroundPlaybackSession.snapshot.value.metadata?.let { metadata ->
                val system = when (metadata.source) {
                    "files" -> runCatching { "files:" + com.ambient.tv.data.files.FileKeys.parse(metadata.mediaId).first }.getOrNull()
                    "dlna" -> runCatching { "dlna:" + com.ambient.tv.data.dlna.DlnaKeys.parse(metadata.mediaId).first }.getOrNull()
                    "mymedia" -> com.ambient.tv.data.mymedia.MyMediaPlaybackIndex.sourceOf(metadata.mediaId)?.let { "files:$it" }
                    else -> null
                } ?: metadata.source
                hostConnectivity.siblingSystems(system) + system.substringBefore(':')
            }.orEmpty()
        }
        onlineServiceAvailability.start()
        resumeConnectivityMonitor.start()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            if (com.ambient.tv.modules.MoonlightModuleAvailability.probe()) {
                // Do not construct the trust/catalog/artwork provider graph for an unused
                // feature. Late enable, pairing and settings restore use the same gate.
                startConfiguredProvider(
                    configurationChanges = preferences.moonlightConfigurationChanges(),
                    configured = { preferences.hasMoonlightHosts },
                    start = { moonlightPreloader.get().start() },
                )
            }
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            awaitStartupGuideAdmission(
                configurationChanges = preferences.tvheadendConfigurationChanges(),
                configured = { preferences.isTvheadendConfigured },
                idle = com.ambient.tv.data.browse.BrowseWorkBudget::idle,
                awaitIdle = { com.ambient.tv.data.browse.BrowseWorkBudget.awaitIdleOr() },
            )
            tvheadendGuideRepository.get().startGuideSync()
        }
        // Video pauses and then stops, live TV stops when the app leaves the screen.
        com.ambient.tv.ui.player.BackgroundPlaybackGuard.install(this)
        val processStartWallMs = System.currentTimeMillis()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.ambient.tv.livetv.LiveTimeshift.deleteLeftovers(this@AmbientTvApplication, processStartWallMs)
        }
        // "My Media" updates (start, source online, interval); nothing is built while no library exists.
        if (getDatabasePath(com.ambient.tv.data.mymedia.MyMediaDatabase.NAME).exists()) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { myMediaWork.get().start() }
        }
        // Off unless enabled in Settings; follows the app's foreground state.
        dlnaRenderer.attach()
        youTubeTvLink.attach()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.ambient.tv.ui.player.backend.VideoAccelerationRuntime.refresh(this@AmbientTvApplication)
        }
        // Only a previously requested, unfinished ROM scan may resume at cold start.
        // Do not block the first Activity on loading the durable scan queue.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.ambient.tv.ui.games.GameLibraryWork.resumePersistedAtEntry(
                this@AmbientTvApplication, { gameLibraryWork.get() })
        }
        // Well after the first screen, at most once a day: channel metadata of the system libraries,
        // retro cores and shader packs that are installed, and the language packs' text version.
        // Then installs them when automatic updates are on, otherwise announces them once.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            kotlinx.coroutines.delay(45_000)
            // A TV app stays alive for days: look again every few hours (each part still checks
            // at most once a day), so a release is not missed until the next cold start.
            while (true) {
                try {
                    packageUpdates.get().checkWhenIdle()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Timber.w(error, "Package update check failed")
                }
                kotlinx.coroutines.delay(6 * 60 * 60_000L)
            }
        }
        // Monogram's repository probes its selected backend on IO before exposing account UI.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            runCatching {
                val module = com.ambient.tv.modules.SystemModule.MONOGRAM
                if (com.ambient.tv.modules.SystemModuleAvailability.bundled(module) ||
                    com.ambient.tv.modules.SystemModuleHost.selected(module) != null)
                    telegramRepository.get()
            }.onFailure { Timber.w("Monogram startup failed: %s", it.javaClass.simpleName) }
        }
        // A downloaded Spotify receiver must be probed before its UI becomes available.
        // Merely probing the native library does not log in or start the receiver.
        // The opt-in bundled receiver is also probed, without creating a repository.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            runCatching {
                val selected = com.ambient.tv.modules.SystemModuleHost.selected(com.ambient.tv.modules.SystemModule.SPOTIFY)
                if (selected != null || com.ambient.tv.modules.SystemModuleAvailability.bundled(
                        com.ambient.tv.modules.SystemModule.SPOTIFY)) {
                    val ready = com.ambient.tv.spotify.playback.probeSpotifyNativeReceiver()
                    if (ready && preferences.spotifyEnabled &&
                        com.ambient.tv.ui.mobile.isTelevision(this@AmbientTvApplication) &&
                        com.ambient.tv.util.LocalNetworkAccess.isGranted(this@AmbientTvApplication)) {
                        spotifyRepository.get().start()
                    }
                }
            }.onFailure { Timber.w(it, "Spotify startup failed") }
        }
    }
}
