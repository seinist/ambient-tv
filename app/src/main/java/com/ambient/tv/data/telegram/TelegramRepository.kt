package com.ambient.tv.data.telegram

import android.content.Context
import com.ambient.tv.BuildConfig
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.data.files.MediaFileServer
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Current native sign-in stage. Phone codes/passwords are NEVER persisted or logged. */
enum class MonogramLoginStep { UNAVAILABLE, READY, QR, CODE, PASSWORD, AUTHORIZED, ERROR }
data class MonogramLoginState(
    val step: MonogramLoginStep = MonogramLoginStep.UNAVAILABLE,
    val qrUrl: String? = null,
    val account: String? = null,
    val error: String? = null,
    val busy: Boolean = false,
)
/** Implemented by the optional upstream Monogram source module, not a synthetic login. */
interface MonogramAuthClientPort {
    suspend fun restoreSession(): MonogramLoginState
    suspend fun beginQrLogin(): MonogramLoginState
    suspend fun pollQrLogin(): MonogramLoginState
    suspend fun sendPhoneCode(phone: String): MonogramLoginState
    suspend fun resendPhoneCode(): MonogramLoginState
    suspend fun submitPhoneCode(code: String): MonogramLoginState
    suspend fun submitTwoFactorPassword(password: String): MonogramLoginState
    suspend fun logout()
    /** Destroys the unauthenticated native client after a credentials change. */
    suspend fun resetForCredentials() = Unit
    /** Forgets this device's session and caches even when the server logout failed. */
    suspend fun forgetLocalSession() = Unit
    /** Signs in another device by its QR login link with this device's session (Telegram's "link desktop device"). */
    suspend fun acceptLoginLink(link: String): Boolean = false
}

/** Results are cursor-based; tokens never escape the authenticated account. */
data class TelegramMediaPage(val items: List<TelegramMedia>, val nextCursor: String? = null)
data class TelegramChannelPage(val items: List<TelegramChannel>, val nextCursor: String? = null)

/** A narrow bridge boundary: Monogram/mono-rs and its GPL sources are not bundled into core APKs.
 * An optional, separately licensed native module may install its authorized client here. */
class TelegramTransferPriority(foreground: Boolean) {
    private val lock = Any()
    private val foregroundState = MutableStateFlow(foreground)
    val foreground: Boolean get() = foregroundState.value
    internal val foregroundChanges: kotlinx.coroutines.flow.StateFlow<Boolean> get() = foregroundState
    private var promoteNative: (() -> Unit)? = null
    private var promoteAdmission: (() -> Unit)? = null

    fun promote(): Unit = synchronized(lock) {
        if (!foreground) {
            foregroundState.value = true
            promoteAdmission?.invoke()
            promoteNative?.invoke()
        }
    }

    fun bind(callback: () -> Unit): Unit = synchronized(lock) {
        promoteNative = callback
        if (foreground) callback()
    }

    fun unbind(): Unit = synchronized(lock) { promoteNative = null }
    internal fun bindAdmission(callback: (() -> Unit)?) = synchronized(lock) { promoteAdmission = callback }
}

/** Demand-first bounded admission. Promotion wakes a queued speculative request.
 * No monitor is held across suspension or native calls. */
internal class MonogramThumbnailAdmission(private val capacity: Int = 6, private val speculativeCapacity: Int = 2) {
    private val lock = Any()
    private val changed = MutableStateFlow(0L)
    private val queued = ArrayList<TelegramTransferPriority>()
    private val running = ArrayList<TelegramTransferPriority>()

    private fun signal() = synchronized(lock) { changed.value++ }

    suspend fun <T> withPermit(priority: TelegramTransferPriority, block: suspend () -> T): T {
        synchronized(lock) { queued.add(priority); changed.value++ }
        priority.bindAdmission { signal() }
        try {
            while (true) {
                val revision = synchronized(lock) {
                    val next = queued.firstOrNull { it.foreground }
                        ?: queued.firstOrNull()?.takeIf { running.count { !it.foreground } < speculativeCapacity }
                    if (next === priority && running.size < capacity) {
                        queued.remove(priority)
                        running.add(priority)
                        changed.value++
                        null
                    } else changed.value
                }
                if (revision == null) break
                changed.first { it != revision }
            }
            return block()
        } finally {
            priority.bindAdmission(null)
            synchronized(lock) {
                queued.remove(priority)
                running.remove(priority)
                changed.value++
            }
        }
    }
}

interface TelegramClientPort {
    val accountName: String
    /** Stable native account identity; no cache is shared across different logins. */
    val cacheIdentity: String? get() = null
    /** Invalidates native catalog memory, not encrypted disk fallback. */
    suspend fun refreshCatalog() = Unit
    suspend fun channels(cursor: String? = null, limit: Int = 60): TelegramChannelPage
    /** Read the channel for a selected post without materializing the whole subscription feed. */
    suspend fun channel(chatId: Long): TelegramChannel? = null
    /** Joining is a real MTProto action; unsupported leave must not be simulated locally. */
    suspend fun joinChannel(chatId: Long): Boolean = false
    /** Available in the pinned native opt-in build with the leave-channel RPC extension. */
    suspend fun leaveChannel(chatId: Long): Boolean = false
    suspend fun browse(section: String, cursor: String? = null, limit: Int = 60): TelegramMediaPage
    suspend fun media(chatId: Long, messageId: Int): TelegramMedia?
    /** The original photo is fetched only when the viewer opens, never while listing. */
    suspend fun photoFile(chatId: Long, messageId: Int): String? = null
    suspend fun cachedPhotoFile(chatId: Long, messageId: Int): String? = null
    /** Called once when Telegram reports the session as revoked or unknown ([TelegramSessionLostException]). */
    fun setSessionLostListener(listener: ((String) -> Unit)?) = Unit
    fun setArtworkChangedListener(listener: (() -> Unit)?) = Unit
    fun setContentChangedListener(listener: (suspend (String, Set<Pair<Long, Int>>, Boolean) -> Boolean)?) = Unit
    fun catalogContentRevision(): Long = 0L
    fun contentUpdatePending(): Boolean = false
    /** Revision of the media at this post, changed by native edit/delete updates. */
    fun mediaRevision(chatId: Long, messageId: Int): Long = 0L
    /** Local authenticated sharp thumbnail, without native RPC or download admission. */
    suspend fun cachedThumbnail(chatId: Long, messageId: Int): String? = null
    suspend fun cachedThumbnail(chatId: Long, messageId: Int, target: Int): String? = cachedThumbnail(chatId, messageId)
    /** Telegram's real (non-inline) thumbnail of a post as a local file URI, or null. */
    suspend fun thumbnail(chatId: Long, messageId: Int): String? = null
    suspend fun thumbnail(chatId: Long, messageId: Int, priority: TelegramTransferPriority): String? =
        thumbnail(chatId, messageId)
    suspend fun thumbnail(chatId: Long, messageId: Int, priority: TelegramTransferPriority, target: Int): String? =
        thumbnail(chatId, messageId, priority)
    /** A byte range from a Telegram file; Monogram downloadMessageMediaChunk does the MTProto I/O. */
    suspend fun mediaPart(chatId: Long, messageId: Int, offset: Long): ByteArray
    suspend fun mediaPart(chatId: Long, messageId: Int, offset: Long, expectedBytes: Int): ByteArray =
        mediaPart(chatId, messageId, offset).also {
            check(it.size == expectedBytes) { "Incomplete Telegram media part" }
        }
    suspend fun mediaPart(chatId: Long, messageId: Int, offset: Long, expectedBytes: Int, nativeMediaKey: String?): ByteArray =
        mediaPart(chatId, messageId, offset, expectedBytes)
    suspend fun mediaPart(chatId: Long, messageId: Int, offset: Long, expectedBytes: Int, nativeMediaKey: String?,
        priority: TelegramTransferPriority): ByteArray = mediaPart(chatId, messageId, offset, expectedBytes, nativeMediaKey)
    suspend fun mediaWindow(chatId: Long, messageId: Int, offset: Long, lengths: List<Int>,
        nativeMediaKey: String?, priority: TelegramTransferPriority): List<ByteArray> =
        lengths.mapIndexed { index, count ->
            mediaPart(chatId, messageId, offset + index.toLong() * TELEGRAM_MEDIA_PART_BYTES, count, nativeMediaKey, priority)
        }
    /**
     * Playable video/audio posts from subscribed channels matching [query]. One request per
     * submitted search; throws [TelegramFloodWaitException] when Telegram asks to wait.
     */
    suspend fun search(query: String, limit: Int = TELEGRAM_SEARCH_LIMIT): List<TelegramMedia> = emptyList()

    /** A public channel by its @username (contacts.resolveUsername), or null for users, bots and unknown names. */
    suspend fun resolveChannel(username: String): TelegramChannel? = null
}

@Singleton
class TelegramRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val diskCache: TelegramDiskCache,
    private val preferences: AppPreferences,
    private val mediaFileServer: MediaFileServer,
    private val tokenStore: TokenStore,
) {
    // Loading Rust/UniFFI is expensive; never initialize it on the UI thread
    // or on an ordinary no-Monogram build. Only enabled systems restore sessions.
    private val appContext = context.applicationContext
    private val backend: MonogramAuthClientPort? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        var external = false
        val result = runCatching {
            val module = com.ambient.tv.modules.SystemModuleHost.loadSelected(com.ambient.tv.modules.SystemModule.MONOGRAM)
            external = module != null
            val factory = module?.entrypoint
            if (factory != null) {
                val adapter = factory as? MonogramModuleFactory ?: error("Invalid Monogram adapter factory")
                adapter.create(appContext, tokenStore)
            } else {
                if (module != null) {
                    val library = java.io.File(checkNotNull(module.nativeDirectory), "libmonogram_mtproto.so")
                    check(library.isFile)
                    System.setProperty("uniffi.component.monogram_mtproto.libraryOverride", library.absolutePath)
                } else {
                    if (!com.ambient.tv.modules.SystemModuleAvailability.bundled(com.ambient.tv.modules.SystemModule.MONOGRAM))
                        return@runCatching null
                    System.clearProperty("uniffi.component.monogram_mtproto.libraryOverride")
                }
                check(BuildConfig.MONOGRAM_NATIVE)
                val bundledFactory = Class.forName("com.ambient.tv.data.telegram.MonogramNativeBackend")
                bundledFactory.getConstructor(Context::class.java, TokenStore::class.java)
                    .newInstance(appContext, tokenStore) as MonogramAuthClientPort
            }
        }.onFailure { timber.log.Timber.w("Monogram runtime initialization failed: %s", it.javaClass.simpleName) }.getOrNull()
        if (result != null && mutableLogin.value.step == MonogramLoginStep.UNAVAILABLE)
            mutableLogin.value = MonogramLoginState(MonogramLoginStep.READY)
        com.ambient.tv.modules.SystemModuleAvailability.reportProbe(
            com.ambient.tv.modules.SystemModule.MONOGRAM, external, result != null,
        )
        result
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableLogin = MutableStateFlow(MonogramLoginState(
        if (com.ambient.tv.modules.SystemModuleAvailability.monogramOffered) MonogramLoginStep.READY else MonogramLoginStep.UNAVAILABLE))
    val login: StateFlow<MonogramLoginState> = mutableLogin.asStateFlow()
    val nativeAvailable: Boolean get() = com.ambient.tv.modules.SystemModuleAvailability.monogramOffered
    val configuredApiId: String get() = tokenStore.monogramApiId
    val configuredApiHash: String get() = tokenStore.monogramApiHash
    val apiCredentialsReady: Boolean get() = tokenStore.monogramCredentials() != null

    /** Settings save, never an implicit edit while QR/OTP/2FA or playback is active. */
    suspend fun configureApiCredentials(idText: String, hashText: String) =
        sessionRestoreMutex.withLock {
            val id = idText.trim().toIntOrNull()?.takeIf { it > 0 }
                ?: throw IllegalArgumentException(appContext.getString(R.string.monogram_error_api_id))
            val hash = hashText.trim().lowercase(java.util.Locale.ROOT)
            require(hash.matches(Regex("[a-f0-9]{32}"))) { appContext.getString(R.string.monogram_error_api_hash) }
            check(!available && !mutableLogin.value.busy &&
                mutableLogin.value.step in setOf(MonogramLoginStep.READY, MonogramLoginStep.UNAVAILABLE)) {
                appContext.getString(R.string.monogram_error_signout_first)
            }
            if (id.toString() == tokenStore.monogramApiId && hash == tokenStore.monogramApiHash) {
                return@withLock
            }
            if (nativeAvailable) obtainBackend()?.resetForCredentials()
            disconnect()
            tokenStore.setMonogramCredentials(id, hash)
            restoredSessionOnce = false
            mutableLogin.value = MonogramLoginState(
                if (nativeAvailable) MonogramLoginStep.READY else MonogramLoginStep.UNAVAILABLE)
        }

    private suspend fun obtainBackend(): MonogramAuthClientPort? =
        withContext(Dispatchers.IO) { backend }

    private val sessionRestoreMutex = Mutex()
    private var restoredSessionOnce = false

    /** One asynchronous local session probe; never reset a pending QR/2FA login. */
    suspend fun restoreIfNeeded() = sessionRestoreMutex.withLock {
        if (!nativeAvailable || !apiCredentialsReady || available || restoredSessionOnce ||
            mutableLogin.value.step != MonogramLoginStep.READY ||
            mutableLogin.value.busy) return@withLock
        restoredSessionOnce = true
        val target = obtainBackend()
        if (target == null) {
            mutableLogin.value = MonogramLoginState(MonogramLoginStep.UNAVAILABLE)
            return@withLock
        }
        try {
            applyLogin(target.restoreSession())
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            restoredSessionOnce = false
            throw cancelled
        } catch (error: Exception) {
            // Keep the sign-in controls reachable if the session is invalid.
            mutableLogin.value = MonogramLoginState(MonogramLoginStep.READY,
                error = error.message ?: appContext.getString(R.string.monogram_error_session_restore))
        }
    }
    @Volatile private var client: TelegramClientPort? = null
    private val playbackUrls = LinkedHashMap<String, String>()
    private val playbackWarmupLock = Any()
    private var playbackWarmup: kotlinx.coroutines.Job? = null

    private fun warmLoopback(media: TelegramMedia, generation: Long, revision: Long) {
        synchronized(playbackWarmupLock) {
            playbackWarmup?.cancel()
            playbackWarmup = scope.launch {
                // Warm the actual header block. A resumed seek still needs container
                // metadata; demand joins this exact key instead of opening another lane.
                try {
                    kotlinx.coroutines.withTimeout(2_000L) {
                        mediaPart(media.chatId, media.messageId, 0,
                            telegramExpectedPartSize(media.fileSize, 0), generation, speculative = true,
                            nativeMediaKey = media.nativeMediaKey, expectedMediaRevision = revision)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { /* Demand retries independently. */ }
            }
        }
    }
    private val streamEpoch = java.util.concurrent.atomic.AtomicLong()

    private fun applyLogin(state: MonogramLoginState) {
        mutableLogin.value = state.copy(busy = false)
        val currentBackend = backend
        if (state.step == MonogramLoginStep.AUTHORIZED && currentBackend is TelegramClientPort) {
            installAuthorized(currentBackend)
        } else if (state.step != MonogramLoginStep.AUTHORIZED) {
            disconnect()
        }
    }

    /** One sign-in/sign-out step at a time; a second tap while busy is ignored atomically. */
    private val loginMutex = Mutex()

    private suspend fun transition(block: suspend MonogramAuthClientPort.() -> MonogramLoginState) {
        if (!apiCredentialsReady) {
            mutableLogin.value = mutableLogin.value.copy(error = appContext.getString(R.string.monogram_api_required))
            return
        }
        val target = obtainBackend() ?: run {
            mutableLogin.value = MonogramLoginState(MonogramLoginStep.UNAVAILABLE)
            return
        }
        if (!loginMutex.tryLock()) return
        try {
            runTransition(target, block)
        } finally {
            loginMutex.unlock()
        }
    }

    private suspend fun runTransition(
        target: MonogramAuthClientPort,
        block: suspend MonogramAuthClientPort.() -> MonogramLoginState,
    ) {
        val previous = mutableLogin.value
        mutableLogin.value = previous.copy(busy = true, error = null)
        try {
            applyLogin(target.block())
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            mutableLogin.value = previous.copy(busy = false)
            throw cancelled
        } catch (error: Exception) {
            // The step's reason was shown, but never logged: a failing sign-in left no trace.
            timber.log.Timber.tag("monogram").w("Sign-in step %s failed: %s: %s%s", previous.step,
                error.javaClass.simpleName, error.message,
                error.cause?.let { " (cause ${it.javaClass.simpleName}: ${it.message})" } ?: "")
            // Wrong OTP / two-factor password MUST keep the same input step.
            // Disconnecting on an auth error could also invalidate an existing session.
            mutableLogin.value = previous.copy(
                busy = false, error = error.message ?: appContext.getString(R.string.monogram_error_request))
        }
    }
    /**
     * Companion login on the TV: a QR login runs for a few minutes without the settings page, and
     * [companionLoginLink] carries its link to the phone that sent the settings, which confirms it.
     */
    private val mutableCompanionLink = MutableStateFlow<String?>(null)
    val companionLoginLink: String? get() = mutableCompanionLink.value
    private var companionLoginJob: kotlinx.coroutines.Job? = null

    fun startCompanionLogin() {
        if (!nativeAvailable || !preferences.telegramEnabled || companionLoginJob?.isActive == true) return
        companionLoginJob = scope.launch {
            try {
                restoreIfNeeded()
                if (!apiCredentialsReady || available || mutableLogin.value.step == MonogramLoginStep.AUTHORIZED) return@launch
                kotlinx.coroutines.withTimeoutOrNull(COMPANION_LOGIN_WINDOW_MS) {
                    if (mutableLogin.value.step != MonogramLoginStep.QR) requestQr()
                    while (true) {
                        val state = mutableLogin.value
                        if (state.step != MonogramLoginStep.QR) break
                        mutableCompanionLink.value = state.qrUrl
                        kotlinx.coroutines.delay(2_000)
                        pollQr()
                    }
                }
            } finally { mutableCompanionLink.value = null }
        }
    }

    /** Phone side: confirm a TV's QR login link with this signed-in account. */
    suspend fun approveLoginLink(link: String): Boolean {
        if (!link.startsWith("tg://login?token=") || link.length > 512) return false
        if (mutableLogin.value.step != MonogramLoginStep.AUTHORIZED) return false
        val target = obtainBackend() ?: return false
        return runCatching { target.acceptLoginLink(link) }.getOrDefault(false)
    }

    suspend fun requestQr() = transition { beginQrLogin() }
    suspend fun pollQr() = transition { pollQrLogin() }
    suspend fun requestPhone(phone: String) = transition { sendPhoneCode(phone) }
    suspend fun resendCode() = transition { resendPhoneCode() }
    suspend fun confirmCode(code: String) = transition { submitPhoneCode(code) }
    suspend fun confirmPassword(password: String) = transition { submitTwoFactorPassword(password) }
    suspend fun signOut() {
        val target = obtainBackend() ?: return
        if (!loginMutex.tryLock()) return
        try {
            val before = mutableLogin.value
            mutableLogin.value = before.copy(busy = true, error = null)
            val identity = client?.cacheIdentity
            try {
                target.logout()
                // Disconnect FIRST: in-flight browse calls must not repopulate cache
                // after the explicit logout cleanup finishes.
                applyLogin(MonogramLoginState(MonogramLoginStep.READY))
                identity?.let { diskCache.clearAccount(it) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                mutableLogin.value = before.copy(busy = false)
                throw cancelled
            } catch (_: Exception) {
                // Telegram could not confirm the logout (often offline). This device still
                // forgets the account: no client, no session file and no private caches remain.
                disconnect()
                runBestEffort { target.forgetLocalSession() }
                identity?.let { runBestEffort { diskCache.clearAccount(it) } }
                restoredSessionOnce = false
                mutableLogin.value = MonogramLoginState(MonogramLoginStep.READY,
                    error = appContext.getString(R.string.monogram_logout_local_only))
            }
        } finally {
            loginMutex.unlock()
        }
    }
    private val contentRevision = java.util.concurrent.atomic.AtomicLong()
    private val contentInvalidations = java.util.concurrent.atomic.AtomicInteger()
    private val mutableCatalogRevision = MutableStateFlow(0L)
    val catalogRevision: StateFlow<Long> = mutableCatalogRevision.asStateFlow()
    private val mutableArtworkRevision = MutableStateFlow(0L)
    val artworkRevision: StateFlow<Long> = mutableArtworkRevision.asStateFlow()

    private fun notifyArtworkChanged() {
        synchronized(mutableArtworkRevision) { mutableArtworkRevision.value++ }
    }

    /** In-memory Coil identity; the fallback URL is not the sharp image's identity. */
    internal fun artworkCacheKey(model: String): String? {
        val selected = client ?: return null
        val generation = streamEpoch.get()
        val identity = selected.cacheIdentity
        val ref = parseMonogramThumbModel(model) ?: return null
        if (ref.chatId in blockedChannels) return null
        val revision = selected.mediaRevision(ref.chatId, ref.messageId)
        val key = monogramArtworkCacheKey(model, generation, revision)
        return key.takeIf { sameAccount(selected, identity, generation) && ref.chatId !in blockedChannels &&
            selected.mediaRevision(ref.chatId, ref.messageId) == revision }
    }
    /** A channel exit revokes local content immediately, before disk cleanup completes. */
    private val blockedChannels = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /** Reject results of requests that finished after logout, account switch or channel exit. */
    private fun sameAccount(source: TelegramClientPort, identity: String?, generation: Long): Boolean =
        client === source && source.cacheIdentity == identity &&
            streamEpoch.get() == generation

    private val mutableAuthorized = MutableStateFlow(false)
    val authorized: StateFlow<Boolean> = mutableAuthorized.asStateFlow()
    val available: Boolean get() = client != null
    val accountName: String? get() = client?.accountName
    /** Frozen browse returns are invalid after logout, account replacement or channel exit. */
    internal fun playbackRevision(): Long = streamEpoch.get()

    internal fun playbackMediaRevision(media: TelegramMedia): Long =
        client?.mediaRevision(media.chatId, media.messageId) ?: -1L

    internal suspend fun validatePlaybackMedia(media: TelegramMedia, accountRevision: Long, mediaRevision: Long) {
        val selected = checkNotNull(client)
        check(isPlaybackMediaCurrent(media, accountRevision, mediaRevision)) { "Monogram account or media changed" }
        val fresh = selected.media(media.chatId, media.messageId)
        check(fresh != null && fresh.playableOnTelegram && fresh.fileSize == media.fileSize &&
            (media.nativeMediaKey == null || fresh.nativeMediaKey == media.nativeMediaKey) &&
            isPlaybackMediaCurrent(media, accountRevision, mediaRevision)) { "Monogram media identity changed" }
    }

    internal fun isPlaybackMediaCurrent(media: TelegramMedia, accountRevision: Long, mediaRevision: Long): Boolean {
        val selected = client ?: return false
        return streamEpoch.get() == accountRevision && selected.mediaRevision(media.chatId, media.messageId) == mediaRevision &&
            client === selected && streamEpoch.get() == accountRevision && media.chatId !in blockedChannels
    }

    /** Install only an already authenticated Monogram client, never a partially signed-in one. */
    fun installAuthorized(port: TelegramClientPort) {
        port.setSessionLostListener { type -> scope.launch { sessionLost(port, type) } }
        port.setArtworkChangedListener {
            if (client === port) {
                notifyArtworkChanged()
                // The native update fence has now been released; refreshing earlier
                // would race the durable invalidation and reject the new browse.
                synchronized(mutableCatalogRevision) { mutableCatalogRevision.value++ }
            }
        }
        port.setContentChangedListener { identity, messages, all ->
            if (client === port && port.cacheIdentity == identity) {
                contentInvalidations.incrementAndGet()
                contentRevision.incrementAndGet()
                try {
                    // Finish persistent invalidation even if the update pump is stopped.
                    withContext(kotlinx.coroutines.NonCancellable) {
                        diskCache.invalidateMedia(identity, messages, all)
                    }
                } finally {
                    contentInvalidations.decrementAndGet()
                }
                true
            } else false
        }
        if (client !== port) {
            // Close admission for the previous port before publishing a new epoch.
            client = null
            streamEpoch.incrementAndGet()
            cancelObsoleteTransfers()
            revokePlaybackUrls()
            blockedChannels.clear()
        }
        client = port
        mutableAuthorized.value = true
        notifyArtworkChanged()
    }

    /**
     * Telegram ended the session (revoked in another app, account deactivated, unknown key).
     * Every request would fail from now on: disconnect and show the sign-in state with the reason,
     * like the Monogram app, instead of failing each screen with a generic error.
     */
    private suspend fun sessionLost(port: TelegramClientPort, type: String) {
        if (client !== port) return
        timber.log.Timber.w("Monogram session ended: %s", type)
        loginMutex.withLock {
            if (client !== port) return@withLock
            disconnect()
            restoredSessionOnce = false
            mutableLogin.value = MonogramLoginState(MonogramLoginStep.READY,
                error = appContext.getString(R.string.monogram_error_session_lost, type))
        }
    }

    fun disconnect() {
        client = null
        streamEpoch.incrementAndGet()
        cancelObsoleteTransfers()
        revokePlaybackUrls()
        blockedChannels.clear()
        clearResumePositions()
        mutableAuthorized.value = false
        notifyArtworkChanged()
    }

    /**
     * Last playback position per post for renderer switches and reopening after the 30 s
     * background stop. Kept in memory only (never on disk or in backups) and dropped on
     * logout, account switch and channel exit, because post ids are account-private.
     */
    private val resumePositions = LinkedHashMap<String, Long>()

    fun resumePositionMs(mediaKey: String, durationMs: Long): Long =
        synchronized(resumePositions) {
            resumePositions[mediaKey]?.takeIf { monogramResumeWorthKeeping(it, durationMs) } ?: 0L
        }

    fun rememberResumePosition(mediaKey: String, positionMs: Long, durationMs: Long) {
        synchronized(resumePositions) {
            resumePositions.remove(mediaKey)
            // Finished (or nearly finished) items start from the beginning next time.
            if (!monogramResumeWorthKeeping(positionMs, durationMs)) return
            resumePositions[mediaKey] = positionMs
            while (resumePositions.size > RESUME_MAX_ENTRIES) resumePositions.remove(resumePositions.keys.first())
        }
    }

    /** Start used by the player session that is (or was last) acquired for a post. */
    private var sessionStart: Pair<String, Long>? = null

    fun noteSessionStart(mediaKey: String, positionMs: Long) {
        synchronized(resumePositions) { sessionStart = mediaKey to positionMs }
    }

    fun sessionStartMs(mediaKey: String): Long = synchronized(resumePositions) {
        sessionStart?.takeIf { it.first == mediaKey }?.second ?: 0L
    }

    private fun clearResumePositions() {
        synchronized(resumePositions) {
            resumePositions.clear()
            sessionStart = null
        }
    }

    /**
     * Native VLC/MPV cannot read a Media3 DataSource. Use the same bounded, capability-token
     * loopback transport as SMB/NAS. The URL contains no account identifier or credentials,
     * while every byte is fetched through the currently authorized Monogram session.
     */
    suspend fun playerHttpUrl(media: TelegramMedia): String = withContext(Dispatchers.IO) {
        require(media.playableOnTelegram && media.kind != TelegramMediaKind.PHOTO &&
            media.fileSize > 0L) { appContext.getString(R.string.monogram_error_not_streamable) }
        val authenticated = checkNotNull(client) { appContext.getString(R.string.monogram_error_not_authorized) }
        val generation = streamEpoch.get()
        val mediaRevision = authenticated.mediaRevision(media.chatId, media.messageId)
        validatePlaybackMedia(media, generation, mediaRevision)
        val key = "${authenticated.cacheIdentity}:${media.mediaKey}:${media.nativeMediaKey.orEmpty()}:$mediaRevision"
        synchronized(playbackUrls) { playbackUrls[key] }?.let {
            warmLoopback(media, generation, mediaRevision)
            return@withContext it
        }
        val url = mediaFileServer.register(
            sourceId = MONOGRAM_LOCAL_MEDIA_SOURCE,
            mime = "application/octet-stream",
            fileName = "monogram-media.bin",
        ) { TelegramSeekableMedia(
            media = media,
            partLoader = { offset -> kotlinx.coroutines.runBlocking {
                check(client === authenticated && isPlaybackMediaCurrent(media, generation, mediaRevision)) {
                    appContext.getString(R.string.monogram_error_account_changed)
                }
                mediaPart(media.chatId, media.messageId, offset, telegramExpectedPartSize(media.fileSize, offset), generation, nativeMediaKey = media.nativeMediaKey, expectedMediaRevision = mediaRevision)
            } },
            prefetchLoader = { offset -> kotlinx.coroutines.runBlocking {
                mediaPart(media.chatId, media.messageId, offset, telegramExpectedPartSize(media.fileSize, offset), generation, speculative = true, nativeMediaKey = media.nativeMediaKey, expectedMediaRevision = mediaRevision)
            } },
            prefetchWindow = { offset -> kotlinx.coroutines.runBlocking {
                prefetchAdjacent(media, offset, generation, mediaRevision)
            } },
            authorized = { client === authenticated && isPlaybackMediaCurrent(media, generation, mediaRevision) },
        ) }
        // An account may be logged out while the URL is being registered on a worker.
        if (client !== authenticated || !isPlaybackMediaCurrent(media, generation, mediaRevision)) {
            mediaFileServer.revoke(MONOGRAM_LOCAL_MEDIA_SOURCE)
            error(appContext.getString(R.string.monogram_error_account_changed))
        }
        synchronized(playbackUrls) {
            playbackUrls[key] = url
            // MediaFileServer itself bounds its capability registry. Keep our URL
            // references smaller, so no evicted token is reused by a future renderer.
            while (playbackUrls.size > 24) playbackUrls.remove(playbackUrls.keys.first())
        }
        warmLoopback(media, generation, mediaRevision)
        url
    }

    private fun revokePlaybackUrls() {
        synchronized(playbackWarmupLock) { playbackWarmup?.cancel(); playbackWarmup = null }
        synchronized(playbackUrls) { playbackUrls.clear() }
        mediaFileServer.revoke(MONOGRAM_LOCAL_MEDIA_SOURCE)
    }

    private companion object {
        const val MONOGRAM_LOCAL_MEDIA_SOURCE = "monogram-mtproto"
        const val RESUME_MAX_ENTRIES = 200
        /** Background work never starves: it starts at the latest after this. */
        const val BACKGROUND_MAX_WAIT_MS = 15_000L
    }

    /** Cache is only read after native account authorization confirms the same identity. */
    suspend fun refreshCatalog() { client?.refreshCatalog() }
    suspend fun cachedChannels(): List<TelegramChannel> {
        val source = client ?: return emptyList()
        val generation = streamEpoch.get()
        val identity = source.cacheIdentity ?: return emptyList()
        val cached = diskCache.channels(identity)
        return if (sameAccount(source, identity, generation))
            cached.filterNot { it.chatId in blockedChannels } else emptyList()
    }

    suspend fun channel(chatId: Long): TelegramChannel? {
        val account = client ?: return null
        if (chatId in blockedChannels) return null
        val generation = streamEpoch.get()
        val identity = account.cacheIdentity
        val cached = identity?.let { diskCache.channels(it) }
            ?.firstOrNull { it.chatId == chatId }
        val found = try {
            account.channel(chatId) ?: cached
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { cached }
        return found.takeIf { sameAccount(account, identity, generation) &&
            chatId !in blockedChannels }
    }

    /** Opens t.me/<name> links: the public channel behind [username], if Telegram knows one. */
    suspend fun resolveChannel(username: String): TelegramChannel? {
        val account = client ?: return null
        val name = telegramUsernameOrNull(username) ?: return null
        val found = try {
            account.resolveChannel(name)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        return found?.takeIf { it.chatId !in blockedChannels }
    }

    suspend fun joinChannel(chatId: Long): Boolean {
        val account = client ?: return false
        val joined = account.joinChannel(chatId)
        if (joined) {
            blockedChannels.remove(chatId)
            account.refreshCatalog()
            mutableCatalogRevision.value++
        }
        return joined
    }

    suspend fun leaveChannel(chatId: Long): Boolean {
        val account = client ?: return false
        val left = account.leaveChannel(chatId)
        if (left) {
            blockedChannels.add(chatId)
            streamEpoch.incrementAndGet()
            cancelObsoleteTransfers()
            revokePlaybackUrls()
            clearResumePositions()
            account.cacheIdentity?.let { diskCache.clearAccount(it) }
            mutableCatalogRevision.value++
            notifyArtworkChanged()
        }
        return left
    }
    suspend fun cachedBrowse(section: String): List<TelegramMedia> {
        val source = client ?: return emptyList()
        val generation = streamEpoch.get()
        val identity = source.cacheIdentity ?: return emptyList()
        val revision = contentRevision.get()
        val nativeRevision = source.catalogContentRevision()
        if (contentInvalidations.get() != 0 || source.contentUpdatePending()) return emptyList()
        val cached = diskCache.media(identity, section)
        return if (sameAccount(source, identity, generation) &&
            source.catalogContentRevision() == nativeRevision && !source.contentUpdatePending() &&
            contentRevision.get() == revision && contentInvalidations.get() == 0)
            cached.filterNot { it.chatId in blockedChannels } else emptyList()
    }

    /**
     * Like the Monogram app's dispatch classes: what the user is opening (a page, a post, the
     * player) is interactive; Home's Monogram rows are background work. Background work starts
     * only while no interactive request runs, so a Home refresh never delays opening a page.
     */
    private val interactiveRequests = TelegramInteractiveDemand()

    private suspend fun <T> interactive(block: suspend () -> T): T =
        interactiveRequests.track(block)

    /** Home keeps its bounded wait; thumbnail promotion can wake it immediately. */
    private suspend fun awaitInteractiveIdle(priority: TelegramTransferPriority? = null) =
        interactiveRequests.awaitIdle(BACKGROUND_MAX_WAIT_MS, priority?.foregroundChanges)

    suspend fun channelsPage(cursor: String? = null, limit: Int = 60): TelegramChannelPage =
        interactive { loadChannelsPage(cursor, limit) }

    private suspend fun loadChannelsPage(cursor: String?, limit: Int): TelegramChannelPage {
        val selected = client ?: return TelegramChannelPage(emptyList())
        val generation = streamEpoch.get()
        val identity = selected.cacheIdentity
        val page = selected.channels(cursor, limit)
            .let { result -> result.copy(items = result.items.filterNot { it.chatId in blockedChannels }) }
        if (!sameAccount(selected, identity, generation)) return TelegramChannelPage(emptyList())
        selected.cacheIdentity?.let { id ->
            if (page.items.isNotEmpty()) diskCache.saveChannels(id, page.items, cursor == null) { sameAccount(selected, identity, generation) }
        }
        return page.takeIf { sameAccount(selected, identity, generation) } ?: TelegramChannelPage(emptyList())
    }
    suspend fun browsePage(section: String, cursor: String? = null, limit: Int = 60): TelegramMediaPage =
        interactive { loadBrowsePage(section, cursor, limit) }

    private suspend fun loadBrowsePage(section: String, cursor: String?, limit: Int): TelegramMediaPage {
        val selected = client ?: return TelegramMediaPage(emptyList())
        val generation = streamEpoch.get()
        val identity = selected.cacheIdentity
        repeat(2) {
            val revision = contentRevision.get()
            val nativeRevision = selected.catalogContentRevision()
            fun current() = sameAccount(selected, identity, generation) &&
                selected.catalogContentRevision() == nativeRevision && !selected.contentUpdatePending() &&
                contentRevision.get() == revision && contentInvalidations.get() == 0
            val page = selected.browse(section, cursor, limit)
                .let { result -> result.copy(items = result.items.filterNot { it.chatId in blockedChannels }) }
            if (!sameAccount(selected, identity, generation)) return TelegramMediaPage(emptyList())
            if (current()) {
                identity?.let { id ->
                    if (page.items.isNotEmpty() || cursor == null)
                        diskCache.saveMedia(id, section, page.items, cursor == null) { current() }
                }
                if (current()) return page
            }
        }
        throw java.io.IOException("Monogram catalog changed during browse")
    }
    /** Home rows: background priority (see [interactive]). */
    suspend fun channels(): List<TelegramChannel> = try {
        awaitInteractiveIdle()
        loadChannelsPage(null, 60).items.ifEmpty { cachedChannels() }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) { cachedChannels() }

    /** Home rows: background priority (see [interactive]). */
    suspend fun browse(
        section: String,
        limit: Int = 60,
        /** Told the seconds of a FLOOD_WAIT; the cached rows are still returned. */
        onFloodWait: ((Int) -> Unit)? = null,
    ): List<TelegramMedia> = try {
        awaitInteractiveIdle()
        loadBrowsePage(section, null, limit).items.ifEmpty { cachedBrowse(section).take(limit) }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (flood: TelegramFloodWaitException) {
        onFloodWait?.invoke(flood.seconds)
        cachedBrowse(section).take(limit)
    } catch (_: Exception) { cachedBrowse(section).take(limit) }

    /** Hydrate the full post text on a disconnected launch only for the verified active account. */
    suspend fun media(chatId: Long, messageId: Int): TelegramMedia? = interactive { loadMedia(chatId, messageId) }

    private suspend fun loadMedia(chatId: Long, messageId: Int): TelegramMedia? {
        val selected = client ?: return null
        if (chatId in blockedChannels) return null
        val generation = streamEpoch.get()
        val identity = selected.cacheIdentity
        val revision = contentRevision.get()
        val postRevision = selected.mediaRevision(chatId, messageId)
        val nativeRevision = selected.catalogContentRevision()
        fun current() = sameAccount(selected, identity, generation) && chatId !in blockedChannels &&
            selected.catalogContentRevision() == nativeRevision && !selected.contentUpdatePending() &&
            selected.mediaRevision(chatId, messageId) == postRevision &&
            contentRevision.get() == revision && contentInvalidations.get() == 0
        var flood: TelegramFloodWaitException? = null
        val live = try {
            selected.media(chatId, messageId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (wait: TelegramFloodWaitException) {
            flood = wait
            null
        } catch (lost: TelegramSessionLostException) {
            throw lost
        } catch (_: Exception) { null }
        if (!current()) return null
        if (live != null) return live
        // Telegram asked for a pause: say so (after the cache), not "media unavailable".
        if (identity == null) flood?.let { throw it } ?: return null
        val sections = listOf("recent", "videos", "youtube", "audio", "channel:$chatId")
        for (section in sections) {
            val cached = diskCache.media(identity, section)
                .firstOrNull { it.chatId == chatId && it.messageId == messageId }
            if (cached != null) return cached.takeIf { current() }
        }
        flood?.let { throw it }
        return null
    }
    private val photoPermits = kotlinx.coroutines.sync.Semaphore(2)

    suspend fun photoFile(chatId: Long, messageId: Int): String? {
        val selected = client ?: return null
        check(chatId !in blockedChannels) { appContext.getString(R.string.monogram_error_channel_left) }
        val generation = streamEpoch.get()
        val identity = selected.cacheIdentity
        val revision = selected.mediaRevision(chatId, messageId)
        fun valid() = sameAccount(selected, identity, generation) && chatId !in blockedChannels &&
            selected.mediaRevision(chatId, messageId) == revision
        if (!valid()) return null
        val key = "$generation:photo:$chatId:$messageId:$revision"
        // The same lifetime/refcount machinery as sharp cards; independent photo admission.
        val load = synchronized(thumbnailLoads) {
            thumbnailLoads[key]?.takeUnless { it.deferred.isCancelled }?.also { it.waiters++ }
                ?: ThumbnailLoad(scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    if (!valid()) null else {
                        selected.cachedPhotoFile(chatId, messageId)?.takeIf { valid() }
                            ?: photoPermits.withPermit {
                                if (!valid()) null else selected.photoFile(chatId, messageId).takeIf { valid() }
                            }
                    }
                }, 1, TelegramTransferPriority(true)).also { thumbnailLoads[key] = it }
        }
        try {
            return load.deferred.await().takeIf { valid() }
        } finally {
            val cancel = synchronized(thumbnailLoads) {
                if (--load.waiters == 0) {
                    if (thumbnailLoads[key] === load) thumbnailLoads.remove(key)
                    !load.deferred.isCompleted
                } else false
            }
            if (cancel) load.deferred.cancel()
        }
    }
    /** Monotonic end of a FLOOD_WAIT: until then, search answers without contacting Telegram. */
    @Volatile private var searchBlockedUntilMs = 0L

    private fun noteSearchFloodWait(seconds: Int) {
        val until = System.nanoTime() / 1_000_000L + seconds.coerceAtLeast(1) * 1_000L
        if (until > searchBlockedUntilMs) searchBlockedUntilMs = until
    }

    /**
     * Global search for the app's search screen. Empty without the native build or a signed-in
     * account. The native call keeps running in the background after [TELEGRAM_SEARCH_TIMEOUT_MS],
     * but the screen no longer waits for it.
     */
    suspend fun search(query: String, limit: Int = TELEGRAM_SEARCH_LIMIT): List<TelegramMedia> {
        if (!com.ambient.tv.modules.SystemModuleAvailability.monogramOffered) return emptyList()
        val selected = client ?: return emptyList()
        val trimmed = query.trim()
        if (trimmed.length < 2) return emptyList()
        val waitMs = searchBlockedUntilMs - System.nanoTime() / 1_000_000L
        if (waitMs > 0) throw TelegramFloodWaitException(((waitMs + 999L) / 1_000L).toInt())
        val generation = streamEpoch.get()
        val identity = selected.cacheIdentity
        val request = scope.async { selected.search(trimmed, limit) }
        request.invokeOnCompletion { failure ->
            (failure as? TelegramFloodWaitException)?.let { noteSearchFloodWait(it.seconds) }
        }
        val found = try {
            kotlinx.coroutines.withTimeoutOrNull(TELEGRAM_SEARCH_TIMEOUT_MS) { request.await() }
        } catch (flood: TelegramFloodWaitException) {
            noteSearchFloodWait(flood.seconds)
            throw flood
        } ?: throw IllegalStateException(appContext.getString(R.string.monogram_error_search_timeout))
        if (!sameAccount(selected, identity, generation)) return emptyList()
        return telegramSearchResults(found, subscribed = null, excluded = blockedChannels, limit = limit)
    }

    /**
     * Card images load a few at a time: two made a scrolled grid fill very slowly; the native
     * media lanes spread six, and getFile of preview sizes rarely hits FLOOD_WAIT.
     */
    private val thumbnailPermits = MonogramThumbnailAdmission()

    /** Of those six, the page prefetch may hold two: the cards being drawn always get the rest. */
    private val prefetchPermits = kotlinx.coroutines.sync.Semaphore(
        if (appContext.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true) 1 else 2)
    private val constrainedPrefetchPermit = kotlinx.coroutines.sync.Semaphore(1)
    private val thumbnailConnectivity by lazy {
        appContext.getSystemService(android.net.ConnectivityManager::class.java)
    }
    private data class PrefetchNetwork(val at: Long, val lanes: Int)
    @Volatile private var prefetchNetwork: PrefetchNetwork? = null

    /** Avoid repeated connectivity IPC during a scroll burst. Never constrain demand reads. */
    private fun prefetchNetworkLanes(): Int {
        val now = android.os.SystemClock.elapsedRealtime()
        prefetchNetwork?.takeIf { now - it.at < 1_000L }?.let { return it.lanes }
        val lanes = runCatching {
            val manager = thumbnailConnectivity ?: return@runCatching 1
            val network = manager.activeNetwork ?: return@runCatching 0
            val capabilities = manager.getNetworkCapabilities(network)
            monogramPrefetchNetworkLanes(
                online = true, metered = manager.isActiveNetworkMetered,
                downstreamKbps = capabilities?.linkDownstreamBandwidthKbps ?: 0)
        }.getOrDefault(1)
        prefetchNetwork = PrefetchNetwork(now, lanes)
        return lanes
    }

    private val thumbnailStats = MonogramThumbnailStats()

    /** One download per card, shared by the prefetch and the card's own image request. */
    private class ThumbnailLoad(val deferred: kotlinx.coroutines.Deferred<String?>, var waiters: Int,
        val priority: TelegramTransferPriority)
    private val thumbnailLoads = HashMap<String, ThumbnailLoad>()
    private val thumbnailMisses = ThumbnailMissCache()

    internal suspend fun cachedPhotoArtworkFile(chatId: Long, messageId: Int): String? = withContext(Dispatchers.IO) {
        val selected = client ?: return@withContext null
        val generation = streamEpoch.get()
        val identity = selected.cacheIdentity
        val revision = selected.mediaRevision(chatId, messageId)
        if (chatId in blockedChannels) return@withContext null
        selected.cachedPhotoFile(chatId, messageId).takeIf {
            sameAccount(selected, identity, generation) && chatId !in blockedChannels &&
                selected.mediaRevision(chatId, messageId) == revision
        }
    }

    /** Cache-only requests must not start native media RPCs. */
    internal suspend fun cachedArtworkFile(chatId: Long, messageId: Int, target: Int = 320): String? = withContext(Dispatchers.IO) {
        val selected = client ?: return@withContext null
        val generation = streamEpoch.get()
        val identity = selected.cacheIdentity
        val revision = selected.mediaRevision(chatId, messageId)
        if (chatId in blockedChannels) return@withContext null
        selected.cachedThumbnail(chatId, messageId, target).takeIf {
            sameAccount(selected, identity, generation) && chatId !in blockedChannels &&
                selected.mediaRevision(chatId, messageId) == revision
        }
    }

    /** Real thumbnail for a visible card (see [TelegramMedia.cardImageUrl]); null when unavailable. */
    suspend fun thumbnailFile(chatId: Long, messageId: Int, speculative: Boolean = false,
        expectedGeneration: Long? = null, target: Int = 320): String? {
        val selected = client ?: return null
        val identity = selected.cacheIdentity
        val generation = streamEpoch.get()
        if (expectedGeneration != null && generation != expectedGeneration) return null
        if (!sameAccount(selected, identity, generation)) return null
        val revision = selected.mediaRevision(chatId, messageId)
        val key = "$generation:$chatId:$messageId:$revision:$target"
        val load = synchronized(thumbnailLoads) {
            thumbnailLoads[key]?.takeUnless { it.deferred.isCancelled }?.also { it.waiters++ }
                ?: run {
                    val priority = TelegramTransferPriority(!speculative)
                    ThumbnailLoad(scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        loadThumbnailFile(selected, identity, generation, chatId, messageId, revision, priority, target)
                    }, 1, priority).also { thumbnailLoads[key] = it }
                }
        }
        if (!speculative) load.priority.promote()
        try {
            return load.deferred.await().takeIf {
                sameAccount(selected, identity, generation) && chatId !in blockedChannels &&
                    selected.mediaRevision(chatId, messageId) == revision
            }
        } finally {
            val cancel = synchronized(thumbnailLoads) {
                if (--load.waiters == 0) {
                    if (thumbnailLoads[key] === load) thumbnailLoads.remove(key)
                    !load.deferred.isCompleted
                } else false
            }
            if (cancel) load.deferred.cancel()
        }
    }

    /**
     * Loads the card images of a freshly shown page in the background, newest first, so they
     * are on disk by the time the cards are drawn (the inline preview showed for long).
     */
    suspend fun prefetchThumbnails(refs: List<MonogramThumbRef>, limit: Int = 24, target: Int = 320) {
        val selected = client ?: return
        val identity = selected.cacheIdentity
        val generation = streamEpoch.get()
        val targets = refs.asSequence().distinctBy { it.chatId to it.messageId }
            .take(limit.coerceAtLeast(0)).toList()
        // A constrained or metered network has one speculative lane globally; offline
        // does not start any native download. Visible artwork still has its own demand path.
        val lanes = prefetchNetworkLanes()
        if (lanes == 0 || targets.isEmpty()) return
        suspend fun runWorkers() = kotlinx.coroutines.coroutineScope {
            repeat(minOf(lanes, targets.size)) { lane ->
                launch {
                    for (index in lane until targets.size step lanes) {
                        val item = targets[index]
                        if (!sameAccount(selected, identity, generation)) return@launch
                        com.ambient.tv.data.browse.BrowseWorkBudget.awaitIdleThenRun {
                            prefetchPermits.withPermit {
                                if (sameAccount(selected, identity, generation)) {
                                    // Revocation drops only this optional waiter. A visible
                                    // card sharing the native request keeps its ownership.
                                    thumbnailFile(item.chatId, item.messageId, speculative = true, expectedGeneration = generation,
                                        target = if (item.messageId == 0) 320 else target)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (lanes == 1) constrainedPrefetchPermit.withPermit { runWorkers() } else runWorkers()
    }

    private suspend fun loadThumbnailFile(
        selected: TelegramClientPort, identity: String?, generation: Long, chatId: Long, messageId: Int,
        revision: Long, priority: TelegramTransferPriority, target: Int,
    ): String? {
        fun valid() = sameAccount(selected, identity, generation) && chatId !in blockedChannels &&
            selected.mediaRevision(chatId, messageId) == revision
        if (!valid()) return null
        val file = try {
            // Disk hits do not consume network permits or wait for interactive catalog RPCs.
            selected.cachedThumbnail(chatId, messageId, target)?.let { return it.takeIf { valid() } }
            val key = "$generation:$chatId:$messageId:$revision:$target"
            if (thumbnailMisses.isRecent(key)) return null
            val queuedAt = android.os.SystemClock.elapsedRealtime()
            if (!priority.foreground) awaitInteractiveIdle(priority)
            // Speculative viewport images do not take native slots while playback, gaming
            // or input owns the budget. A real card joining the flight bypasses this wait.
            var result: String?
            do {
                if (!priority.foreground) {
                    com.ambient.tv.data.browse.BrowseWorkBudget.awaitIdleOr(priority.foregroundChanges)
                }
                var retry = false
                result = thumbnailPermits.withPermit(priority) {
                    if (!valid() || thumbnailMisses.isRecent(key)) null
                    else if (!priority.foreground && !com.ambient.tv.data.browse.BrowseWorkBudget.idle()) {
                        retry = true
                        null
                    } else {
                        val started = android.os.SystemClock.elapsedRealtime()
                        val image = try {
                            selected.thumbnail(chatId, messageId, priority, target)
                        } catch (failure: Exception) {
                            if (failure !is kotlinx.coroutines.CancellationException)
                                thumbnailStats.failed(target, priority.foreground, queuedAt, started, failure)
                            throw failure
                        }
                        thumbnailStats.loaded(target, priority.foreground, queuedAt, started, image != null)
                        // Only ordinary misses, never deferred/cancelled work, are cached.
                        if (image == null && valid()) thumbnailMisses.record(key)
                        image
                    }
                }
            } while (retry)
            result
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        return file.takeIf { valid() }
    }

    // Bound all players and cancelled seek windows to the native media lane budget.
    private val mediaPartPermits = kotlinx.coroutines.sync.Semaphore(4)
    // At most two speculative RPCs globally; two lanes remain for actual reads.
    private val speculativePartPermits = kotlinx.coroutines.sync.Semaphore(2)
    private data class PartKey(val epoch: Long, val chatId: Long, val messageId: Int, val offset: Long, val expectedBytes: Int?, val nativeMediaKey: String?, val mediaRevision: Long)
    private class PartGroup(val job: kotlinx.coroutines.Job, var activeKeys: Int)
    private class PartLoad(val deferred: kotlinx.coroutines.Deferred<ByteArray>, var waiters: Int,
        val priority: TelegramTransferPriority, val group: PartGroup? = null)
    private val partLoads = HashMap<PartKey, PartLoad>()

    private fun cancelObsoleteTransfers() {
        val epoch = streamEpoch.get()
        val obsoleteParts = synchronized(partLoads) {
            val old = partLoads.filterKeys { it.epoch != epoch }
            old.keys.forEach { partLoads.remove(it) }
            old.values.toList()
        }
        obsoleteParts.forEach { load -> load.group?.job?.cancel() ?: load.deferred.cancel() }
        val obsoleteThumbnails = synchronized(thumbnailLoads) {
            val old = thumbnailLoads.filterKeys { !it.startsWith("$epoch:") }
            old.keys.forEach { thumbnailLoads.remove(it) }
            old.values.map { it.deferred }
        }
        obsoleteThumbnails.forEach { it.cancel() }
        thumbnailMisses.clear()
    }

    suspend fun mediaPart(
        chatId: Long, messageId: Int, offset: Long, expectedBytes: Int? = null,
        expectedRevision: Long? = null, speculative: Boolean = false, nativeMediaKey: String? = null,
        expectedMediaRevision: Long? = null,
    ): ByteArray {
        // Acquire speculative admission before creating the shared deferred, so a
        // foreground waiter never joins a deferred queued on the speculative gate.
        if (speculative) return speculativePartPermits.withPermit {
            loadMediaPart(chatId, messageId, offset, expectedBytes, expectedRevision, nativeMediaKey, expectedMediaRevision, true)
        }
        return interactive { loadMediaPart(chatId, messageId, offset, expectedBytes, expectedRevision, nativeMediaKey, expectedMediaRevision, false) }
    }

    private suspend fun loadMediaPart(chatId: Long, messageId: Int, offset: Long,
        expectedBytes: Int?, expectedRevision: Long?, nativeMediaKey: String?, expectedMediaRevision: Long?, speculative: Boolean): ByteArray {
        val selected = checkNotNull(client) { appContext.getString(R.string.monogram_error_not_authorized) }
        check(chatId !in blockedChannels) { appContext.getString(R.string.monogram_error_channel_left) }
        val generation = streamEpoch.get()
        val identity = selected.cacheIdentity
        val mediaRevision = expectedMediaRevision ?: selected.mediaRevision(chatId, messageId)
        fun verify() {
            check((expectedRevision == null || expectedRevision == generation) &&
                sameAccount(selected, identity, generation) && chatId !in blockedChannels &&
                selected.mediaRevision(chatId, messageId) == mediaRevision) {
                appContext.getString(R.string.monogram_error_account_changed)
            }
        }
        verify()
        val key = PartKey(generation, chatId, messageId, offset, expectedBytes, nativeMediaKey, mediaRevision)
        val load = synchronized(partLoads) {
            val existing = partLoads[key]?.takeUnless { it.deferred.isCancelled }
            if (existing != null) {
                existing.waiters++
                existing
            } else {
                // A VLC/MPV range reader and a prefetcher can ask for the same part.
                // Keep one native RPC, but cancel it when its final waiter goes away.
                val priority = TelegramTransferPriority(!speculative)
                val deferred = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    mediaPartPermits.withPermit {
                        verify()
                        (if (expectedBytes == null) selected.mediaPart(chatId, messageId, offset)
                        else selected.mediaPart(chatId, messageId, offset, expectedBytes, nativeMediaKey, priority)).also { verify() }
                    }
                }
                PartLoad(deferred, 1, priority).also { partLoads[key] = it }
            }
        }
        if (!speculative) load.priority.promote()
        try {
            return load.deferred.await().also { verify() }
        } finally { releasePart(key, load) }
    }

    private fun releasePart(key: PartKey, load: PartLoad) {
        val cancel = synchronized(partLoads) {
            if (--load.waiters != 0) null
            else {
                if (partLoads[key] === load) partLoads.remove(key)
                val group = load.group
                if (group == null) load.deferred.takeUnless { it.isCompleted }
                else if (--group.activeKeys == 0) group.job.takeUnless { it.isCompleted }
                else null
            }
        }
        cancel?.cancel()
    }

    /** Reserve both adjacent keys before starting one bounded native window.
     * A foreground read joins either key and promotes the shared transfer. */
    internal suspend fun prefetchAdjacent(media: TelegramMedia, offset: Long,
        accountRevision: Long, mediaRevision: Long): List<ByteArray> {
        val offsets = listOf(offset, offset + TELEGRAM_MEDIA_PART_BYTES)
        val lengths = offsets.map { telegramExpectedPartSize(media.fileSize, it) }
        require(lengths[0] == TELEGRAM_MEDIA_PART_BYTES && lengths[1] > 0)
        val batched = speculativePartPermits.withPermit {
            val selected = checkNotNull(client)
            val identity = selected.cacheIdentity
            fun verify() {
                check(sameAccount(selected, identity, accountRevision) &&
                    isPlaybackMediaCurrent(media, accountRevision, mediaRevision))
            }
            verify()
            val keys = offsets.mapIndexed { index, at ->
                PartKey(accountRevision, media.chatId, media.messageId, at, lengths[index], media.nativeMediaKey, mediaRevision)
            }
            val loads = synchronized(partLoads) {
                if (keys.any { partLoads.containsKey(it) }) null
                else {
                    val priority = TelegramTransferPriority(false)
                    val results = keys.map { kotlinx.coroutines.CompletableDeferred<ByteArray>() }
                    val job = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        mediaPartPermits.withPermit {
                            verify()
                            val data = selected.mediaWindow(media.chatId, media.messageId, offset,
                                lengths, media.nativeMediaKey, priority)
                            verify()
                            check(data.size == 2 && data.indices.all { data[it].size == lengths[it] })
                            results.indices.forEach { results[it].complete(data[it]) }
                        }
                    }
                    job.invokeOnCompletion { failure ->
                        if (failure != null) results.forEach { it.completeExceptionally(failure) }
                    }
                    val group = PartGroup(job, 2)
                    keys.mapIndexed { index, key ->
                        PartLoad(results[index], 1, priority, group).also { partLoads[key] = it }
                    }
                }
            } ?: return@withPermit null
            try {
                loads.first().group!!.job.start()
                loads.map { it.deferred.await() }.also { verify() }
            } finally { keys.indices.forEach { releasePart(keys[it], loads[it]) } }
        }
        // Never hold the speculative gate while falling back to individual keys.
        return batched ?: offsets.mapIndexed { index, at ->
            mediaPart(media.chatId, media.messageId, at, lengths[index], accountRevision,
                speculative = true, nativeMediaKey = media.nativeMediaKey, expectedMediaRevision = mediaRevision)
        }
    }

    // Last in the class: the IO coroutine may reach disconnect()/installAuthorized() at once,
    // and those use properties that must already be initialized by the constructor.
    init {
        scope.launch {
            val module = com.ambient.tv.modules.SystemModule.MONOGRAM
            if (com.ambient.tv.modules.SystemModuleAvailability.bundled(module) ||
                runCatching { com.ambient.tv.modules.SystemModuleHost.selected(module) != null }.getOrDefault(false)) {
                if (obtainBackend() != null && preferences.telegramEnabled) restoreIfNeeded()
            }
        }
    }
}

/** How long a TV waits for the phone to confirm its companion QR login. */
private const val COMPANION_LOGIN_WINDOW_MS = 3 * 60_000L

/** Positions under 10 s or within the last 15 s are not worth resuming. */
internal fun monogramResumeWorthKeeping(positionMs: Long, durationMs: Long): Boolean =
    positionMs >= 10_000L && (durationMs <= 0L || positionMs < durationMs - 15_000L)

/** The search screen stops waiting for Telegram after this long. */
internal const val TELEGRAM_SEARCH_TIMEOUT_MS = 15_000L

/** Telegram usernames: 4–32 letters, digits and underscores, starting with a letter; an @ is dropped. */
internal fun telegramUsernameOrNull(value: String): String? =
    value.trim().removePrefix("@").takeIf { Regex("[A-Za-z][A-Za-z0-9_]{3,31}").matches(it) }
