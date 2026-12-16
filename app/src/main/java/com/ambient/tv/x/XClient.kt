package com.ambient.tv.x

import com.ambient.tv.util.boundedString
import com.ambient.tv.util.runBestEffort
import com.ambient.tv.util.suspendResult
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber

/** The account's session is no longer valid (signed out on x.com, cookie expired, locked). */
class XSignedOut(message: String = "X session expired") : IOException(message)

/** X asks to slow down; the next try should wait. */
class XRateLimited : IOException("X rate limit reached")

/**
 * Talks to the same GraphQL endpoints as x.com's web client, with the signed-in account's
 * session cookies. Read-only: no write operation exists here.
 *
 * x.com rotates operation ids and signs requests with a header computed from its own page and
 * sign module ([XTransactionId]); both are read from x.com itself, refreshed when they age or
 * when X rejects a request, and kept in memory only.
 */
@Singleton
class XClient @Inject constructor(
    private val accounts: XAccountStore,
    private val json: Json,
) {
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
    private val sourceLock = Mutex()
    @Volatile private var sources: Sources? = null
    private val extraFeatures = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private class Sources(
        val signer: XTransactionId?,
        /** Ids read from x.com's own page and modules (newest). */
        val operations: Map<String, String>,
        val atMs: Long,
        /** The community mapping, read only when x.com's own modules did not name an operation. */
        val community: Map<String, XOperation> = emptyMap(),
    )

    /** Operations found on x.com, by name; known ids from current web builds when discovery finds none. */
    suspend fun hasOperation(name: String): Boolean = resolve(name) != null

    suspend fun graphql(
        operation: String,
        variables: JsonObject,
        fieldToggles: JsonObject? = null,
        retried: Boolean = false,
        /** A session being verified before it is stored; the stored one otherwise. */
        candidate: XSession? = null,
        /** An id X just rejected (404): the next source's id is tried instead, if there is another. */
        avoidId: String? = null,
    ): JsonElement = withContext(Dispatchers.IO) {
        val session = candidate ?: accounts.current() ?: throw XSignedOut("Not signed in to X")
        val resolved = resolve(operation, avoidId) ?: throw XClientChanged("X operation $operation not found")
        val path = "/i/api/graphql/${resolved.id}/$operation"
        val features = buildJsonObject {
            DEFAULT_FEATURES.forEach { (key, value) -> put(key, value) }
            // The flags the web client currently sends with this call, when the mapping names them.
            resolved.features.forEach { (key, value) -> put(key, value) }
            extraFeatures.forEach { (key, value) -> put(key, value) }
        }
        val request = if (resolved.post) {
            // Some timelines (Following) are POST calls on x.com: the same fields as a JSON body.
            val body = buildJsonObject {
                put("variables", variables)
                put("features", features)
                fieldToggles?.let { put("fieldToggles", it) }
                put("queryId", resolved.id)
            }.toString()
            apiRequest("https://x.com$path".toHttpUrl(), path, session, method = "POST", body = body)
        } else apiRequest("https://x.com$path".toHttpUrl().newBuilder()
            .addQueryParameter("variables", variables.toString())
            .addQueryParameter("features", features.toString())
            .apply { fieldToggles?.let { addQueryParameter("fieldToggles", it.toString()) } }
            .build(), path, session)
        val response = execute(request)
        response.use { reply ->
            val body = reply.body.boundedString(16L * 1024 * 1024, "X response")
            val parsed = runCatching { json.parseToJsonElement(body) }.getOrNull()
            when {
                reply.code == 429 -> throw XRateLimited()
                reply.code == 401 -> throw XSignedOut()
                reply.code == 400 && !retried && parsed != null &&
                    XParser.missingFeatures(XParser.error(parsed)).isNotEmpty() -> {
                    XParser.missingFeatures(XParser.error(parsed)).forEach { extraFeatures[it] = false }
                    return@withContext graphql(operation, variables, fieldToggles, retried = true, candidate = candidate, avoidId = avoidId)
                }
                // 403 is both "session invalid" and "request not accepted" (signing, client changes).
                reply.code == 403 && parsed != null && XParser.errorCodes(parsed).any { it in AUTH_ERROR_CODES } ->
                    throw XSignedOut("X refused the session (403)")
                (reply.code == 404 || reply.code == 403) && !retried -> {
                    // A stale operation id or sign key: read x.com again once, then retry.
                    Timber.tag(TAG).i("X %s answered %d; refreshing web sources", operation, reply.code)
                    refreshSources(force = true)
                    // A stale id from one source (x.com, community list, built in) must not block another's.
                    return@withContext graphql(operation, variables, fieldToggles, retried = true, candidate = candidate,
                        avoidId = resolved.id.takeIf { reply.code == 404 })
                }
                reply.code == 403 -> throw IOException("X refused the request (403)")
                !reply.isSuccessful -> throw IOException("X answered HTTP ${reply.code}")
                parsed == null -> throw IOException("X sent an unreadable answer")
            }
            val data = (parsed as? JsonObject)?.get("data")
            if (data == null || data is kotlinx.serialization.json.JsonNull) {
                throw IOException(XParser.error(parsed) ?: "X sent no data")
            }
            parsed
        }
    }

    /**
     * Follows or unfollows the account [userId], the web client's REST call. The only call that
     * changes the X account; it runs only on the viewer's own button press.
     */
    suspend fun setFollowing(userId: String, follow: Boolean) = withContext(Dispatchers.IO) {
        val session = accounts.current() ?: throw XSignedOut()
        refreshSources(force = false)
        val path = "/i/api/1.1/friendships/${if (follow) "create" else "destroy"}.json"
        val form = "include_profile_interstitial_type=1&skip_status=true&user_id=" +
            java.net.URLEncoder.encode(userId, "UTF-8")
        execute(apiRequest("https://x.com$path".toHttpUrl(), path, session, "POST", form, FORM_MEDIA)).use { reply ->
            val parsed = runCatching { json.parseToJsonElement(reply.body?.string().orEmpty()) }.getOrNull()
            when {
                reply.code == 401 -> throw XSignedOut()
                reply.code == 403 && parsed != null && XParser.errorCodes(parsed).any { it in AUTH_ERROR_CODES } -> throw XSignedOut()
                reply.code == 429 -> throw XRateLimited()
                !reply.isSuccessful -> throw IOException("X refused the follow change (${reply.code})")
            }
        }
    }

    /**
     * Completes a session from the `auth_token` cookie alone: x.com answers a signed-in request
     * with the CSRF cookie (`ct0`) and the account id (`twid`). Used after the WebView sign-in
     * when only some cookies were readable, and for a token pasted in Settings.
     */
    suspend fun sessionFromAuthToken(authToken: String, csrfToken: String?, userId: String?): Result<XSession> = suspendResult {
        withContext(Dispatchers.IO) {
            var csrf = csrfToken
            var id = userId
            if (csrf.isNullOrBlank() || id.isNullOrBlank()) {
                val request = Request.Builder().url("https://x.com/home")
                    .header("User-Agent", USER_AGENT)
                    .header("Cookie", "auth_token=$authToken" + (csrf?.let { "; ct0=$it" } ?: ""))
                    .build()
                execute(request).use { reply ->
                    reply.headers("Set-Cookie").forEach { cookie ->
                        val (name, value) = cookie.substringBefore(';').split('=', limit = 2).let { it[0].trim() to it.getOrElse(1) { "" } }
                        if (name == "ct0" && csrf.isNullOrBlank() && value.isNotBlank()) csrf = value
                        if (name == "twid" && id.isNullOrBlank()) id = java.net.URLDecoder.decode(value, "UTF-8").trim('"').removePrefix("u=")
                    }
                }
            }
            // ct0 is a double-submit token: any value works when cookie and header agree.
            val token = csrf?.takeIf { it.isNotBlank() } ?: randomHex(32)
            val base = XSession(authToken, token, id?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }, null, null, null)
            // Verified before it is stored: a token X rejects never replaces a working session.
            val uid = base.userId
            val profile = when {
                uid != null -> XParser.singleUser(graphql("UserByRestId", buildJsonObject {
                    put("userId", uid); put("withSafetyModeUserFields", true)
                }, candidate = base))
                else -> accountScreenName(base)?.let { name ->
                    XParser.singleUser(graphql("UserByScreenName", buildJsonObject {
                        put("screen_name", name); put("withSafetyModeUserFields", true)
                    }, candidate = base))
                }
            } ?: throw XSignedOut("X did not confirm the account")
            base.copy(userId = profile.id, screenName = profile.screenName, name = profile.name, avatarUrl = profile.avatarUrl)
                .also(accounts::save)
        }
    }

    /** The signed-in account's handle from the web client's settings call (when no twid cookie came). */
    private suspend fun accountScreenName(session: XSession): String? =
        accountSettings(session)?.get("screen_name")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }

    /**
     * The account's own "Display media that may contain sensitive content" setting on X; null
     * when it cannot be read (the caller then hides such media, as x.com does by default).
     */
    suspend fun displaysSensitiveMedia(): Boolean? {
        val session = accounts.current() ?: return null
        val settings = try { accountSettings(session) } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { null } ?: return null
        return (settings["display_sensitive_media"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
    }

    private suspend fun accountSettings(session: XSession): JsonObject? = withContext(Dispatchers.IO) {
        val path = "/1.1/account/settings.json"
        execute(apiRequest("https://x.com/i/api$path".toHttpUrl(), "/i/api$path", session)).use { reply ->
            if (reply.code == 401 || reply.code == 403) throw XSignedOut()
            if (!reply.isSuccessful) return@withContext null
            runCatching { json.parseToJsonElement(reply.body.boundedString(16L * 1024 * 1024, "X response")) }.getOrNull() as? JsonObject
        }
    }

    private fun apiRequest(
        url: HttpUrl, path: String, session: XSession, method: String = "GET", body: String? = null,
        bodyType: okhttp3.MediaType? = JSON_MEDIA,
    ): Request {
        val transaction = sources?.signer?.let { signer -> runCatching { signer.generate(method, path) }.getOrNull() }
        return Request.Builder().url(url)
            .apply { if (body != null) post(body.toRequestBody(bodyType)) }
            .header("Authorization", WEB_BEARER)
            .header("Cookie", session.cookieHeader)
            .header("x-csrf-token", session.csrfToken)
            .header("x-twitter-auth-type", "OAuth2Session")
            .header("x-twitter-active-user", "yes")
            .header("x-twitter-client-language", java.util.Locale.getDefault().language.ifBlank { "en" })
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://x.com/")
            .header("Accept", "*/*")
            .header("Content-Type", bodyType?.toString() ?: "application/json")
            .apply { transaction?.let { header("x-client-transaction-id", it) } }
            .build()
    }

    private fun execute(request: Request): Response = http.newCall(request).execute()

    /**
     * The id (and method) of [operation]: x.com's own modules first, then the community mapping,
     * then the ids built into this app. Method and flags come from the mapping when it knows the call.
     */
    private suspend fun resolve(operation: String, avoidId: String? = null): XOperation? {
        val current = refreshSources(force = false)
        val mapped = current?.community?.get(operation)
        val candidates = listOfNotNull(current?.operations?.get(operation), mapped?.id, KNOWN_OPERATIONS[operation]).distinct()
        val id = candidates.firstOrNull { it != avoidId } ?: candidates.firstOrNull() ?: return null
        return XOperation(id, post = mapped?.post ?: (operation in KNOWN_POST_OPERATIONS),
            features = mapped?.features.orEmpty())
    }

    /** Reads x.com's page and modules (at most every [SOURCES_MAX_AGE_MS], or when forced). */
    private suspend fun refreshSources(force: Boolean): Sources? = sourceLock.withLock {
        val now = System.currentTimeMillis()
        sources?.takeIf { now - it.atMs < if (force) SOURCES_FORCE_MIN_AGE_MS else SOURCES_MAX_AGE_MS }?.let { return it }
        // A failed read is remembered briefly too, so a broken page does not cost a fetch per call.
        val fresh = withContext(Dispatchers.IO) { runCatching { readSources() }.onFailure {
            Timber.tag(TAG).w("Reading x.com web sources failed: %s", it.message)
        }.getOrNull() } ?: Sources(sources?.signer, sources?.operations.orEmpty(), now - SOURCES_MAX_AGE_MS + SOURCES_RETRY_MS,
            sources?.community.orEmpty())
        sources = fresh
        fresh
    }

    private suspend fun readSources(): Sources {
        val home = fetchText("https://x.com/home")
        val operations = HashMap<String, String>()
        fun collect(text: String) = collectOperations(text, operations)
        collect(home)
        var signText: String? = null
        var modules = 0
        val entryScript = ENTRY_SCRIPT_REGEX.find(home)?.groupValues?.get(1)
        // Current web builds: one entry module; the sign module is imported lazily by one of its imports.
        entryScript?.let { entry ->
            val entryText = fetchText(entry)
            collect(entryText)
            // Static imports first, then the lazily loaded chunks: the home timelines live in those.
            val imports = (STATIC_IMPORT_REGEX.findAll(entryText).map { resolveUrl(entry, it.groupValues[1]) }.distinct().take(MAX_MODULES) +
                DYNAMIC_IMPORT_REGEX.findAll(entryText).map { resolveUrl(entry, it.groupValues[1]) }.distinct().take(MAX_LAZY_MODULES))
                .distinct().toList()
            modules = imports.size
            // Modules in small parallel batches; stop once the sign module and the wanted operations are known.
            for (batch in imports.chunked(moduleBatch)) {
                if (signText != null && WANTED_OPERATIONS.all { it in operations }) break
                val texts = coroutineScope {
                    batch.map { module -> async(Dispatchers.IO) { module to runCatching { fetchText(module) }.getOrNull() } }
                        .map { it.await() }
                }
                for ((module, text) in texts) {
                    if (text == null) continue
                    collect(text)
                    if (signText == null) SIGN_IMPORT_REGEX.find(text)?.groupValues?.get(1)?.let { sign ->
                        signText = runCatching { fetchText(resolveUrl(module, sign)) }.getOrNull()
                    }
                }
            }
        }
        // Older builds: an "ondemand.s" chunk and a main bundle referenced from the page.
        if (signText == null) ONDEMAND_INDEX_REGEX.find(home)?.groupValues?.get(1)?.let { index ->
            Regex(""",$index:"([0-9a-f]+)"""").find(home)?.groupValues?.get(1)?.let { hash ->
                signText = runCatching { fetchText("https://abs.twimg.com/responsive-web/client-web/ondemand.s.${hash}a.js") }.getOrNull()
            }
        }
        MAIN_BUNDLE_REGEX.findAll(home).map { it.groupValues[1] }.distinct().forEach { bundle ->
            runBestEffort { collect(fetchText(bundle)) }
        }
        val signer = signText?.let { text -> runCatching { XTransactionId.fromSources(home, text) }
            .onFailure { Timber.tag(TAG).w("X sign module unreadable: %s", it.message) }.getOrNull() }
        // x.com's own modules did not name every timeline (they moved to lazily loaded chunks
        // before): the community mapping fills the gaps, before the ids built into the app.
        val community = if (WANTED_OPERATIONS.all { it in operations }) emptyMap()
            else runCatching { readCommunityOperations() }.onFailure {
                Timber.tag(TAG).w("X community operation list unreadable: %s", it.message)
            }.getOrDefault(emptyMap())
        val missing = WANTED_OPERATIONS.filter { it !in operations && it !in community && it !in KNOWN_OPERATIONS }
        Timber.tag(TAG).i("X web sources: %d operations (page %d KB, entry=%s, modules=%d), community=%d, signer=%s, missing=%s",
            operations.size, home.length / 1024, entryScript != null, modules, community.size, signer != null,
            missing.ifEmpty { listOf("none") }.joinToString(","))
        return Sources(signer, operations, System.currentTimeMillis(), community)
    }

    /** The public, community-maintained list of x.com's GraphQL calls (ids, method, flags); no account data is sent. */
    private fun readCommunityOperations(): Map<String, XOperation> {
        val request = Request.Builder().url(COMMUNITY_OPERATIONS_URL).header("User-Agent", USER_AGENT).build()
        val text = execute(request).use { reply ->
            if (!reply.isSuccessful) throw IOException("HTTP ${reply.code} for the community operation list")
            reply.body.boundedString(8L * 1024 * 1024, "X operation list")
        }
        return parseCommunityOperations(json.parseToJsonElement(text))
    }

    private fun fetchText(url: String): String {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Referer", "https://x.com/")
            .build()
        return execute(request).use { reply ->
            if (!reply.isSuccessful) throw IOException("HTTP ${reply.code} for ${reply.request.url.encodedPath}")
            reply.body.boundedString(16L * 1024 * 1024, "X response")
        }
    }

    private fun resolveUrl(base: String, relative: String): String = URI(base).resolve(relative).toString()

    private fun randomHex(length: Int): String {
        val random = java.security.SecureRandom()
        return buildString { repeat(length) { append("0123456789abcdef"[random.nextInt(16)]) } }
    }

    companion object {
        private const val TAG = "X"
        private const val SOURCES_MAX_AGE_MS = 6 * 60 * 60 * 1000L
        private const val SOURCES_RETRY_MS = 5 * 60 * 1000L
        /** A rejected request reads x.com again, but not more than once a minute. */
        private const val SOURCES_FORCE_MIN_AGE_MS = 60 * 1000L
        private val WANTED_OPERATIONS = listOf("HomeLatestTimeline", "HomeTimeline")
        private const val MAX_MODULES = 60
        private const val MAX_LAZY_MODULES = 40
        private val JSON_MEDIA = "application/json".toMediaTypeOrNull()
        private val FORM_MEDIA = "application/x-www-form-urlencoded".toMediaTypeOrNull()
        private const val COMMUNITY_OPERATIONS_URL =
            "https://raw.githubusercontent.com/fa0311/twitter-openapi/refs/heads/main/src/config/placeholder.json"
        /** Calls x.com's web client sends as POST (used when the community mapping is unavailable). */
        private val KNOWN_POST_OPERATIONS = setOf("HomeLatestTimeline")
        /** Modules are up to a few MB of text each; small heaps (32-bit TVs) read fewer at once. */
        private val moduleBatch = if (Runtime.getRuntime().maxMemory() <= 256L * 1024 * 1024) 2 else 6
        /** X error codes that mean the session itself is not accepted (bad token, CSRF, locked, suspended). */
        private val AUTH_ERROR_CODES = setOf(32, 64, 89, 215, 326, 353)
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"
        /** The public token x.com's own web client sends; not an account credential. */
        private const val WEB_BEARER =
            "Bearer AAAAAAAAAAAAAAAAAAAAANRILgAAAAAAnNwIzUejRCOuH5E6I8xnZz4puTs%3D1Zv7ttfk8LF81IUq16cHjhLTvJu4FA33AGWWjCpTnA"

        private val ENTRY_SCRIPT_REGEX = Regex("""["'](https://abs\.twimg\.com/[^"']+/entry-client[\w-]*\.js)["']""")
        private val STATIC_IMPORT_REGEX = Regex("""from\s*["'`]([./\w-]+\.js)["'`]""")
        private val DYNAMIC_IMPORT_REGEX = Regex("""import\(\s*["'`]([./\w-]+\.js)["'`]\s*\)""")
        private val SIGN_IMPORT_REGEX =
            Regex("""import\(\s*["'`]([./\w-]+\.js)["'`]\s*\)\.then\(\s*\(?(\w+)\)?\s*=>\s*\2\.default\(\)\s*\)""")
        private val ONDEMAND_INDEX_REGEX = Regex(""",(\d+):["']ondemand\.s["']""")
        private val MAIN_BUNDLE_REGEX = Regex("""["'](https://abs\.twimg\.com/responsive-web/client-web[\w-]*/main\.[\w]+\.js)["']""")

        /** Operation ids of current web builds (Nov 2026), used until x.com's own are read. */
        val KNOWN_OPERATIONS = mapOf(
            "UserByScreenName" to "oUZZZ8Oddwxs8Cd3iW3UEA",
            "UserByRestId" to "Lxg1V9AiIzzXEiP2c8dRnw",
            "UserMedia" to "36oKqyQ7E_9CmtONGjJRsA",
            "UserTweets" to "rIIwMe1ObkGh_ByBtTCtRQ",
            "Following" to "XRzHZz4sLnhSgz55WGMCbg",
            "SearchTimeline" to "nK1dw4oV3k4w5TdtcAdSww",
            "TweetResultByRestId" to "pq4JqttrkAz73WE6s2yUqg",
            // Dec 2026 (community mapping): the home timelines are no longer in the modules read first.
            "HomeTimeline" to "KmJCeZ__ef1fNos7tKN_fg",
            "HomeLatestTimeline" to "IVA5BUbeYPTrpYekQH7jiA",
        )

        /** Feature flags the web client sends; X names any newly required one and the call is retried with it. */
        val DEFAULT_FEATURES: Map<String, Boolean> = mapOf(
            "rweb_video_screen_enabled" to false,
            "profile_label_improvements_pcf_label_in_post_enabled" to true,
            "rweb_tipjar_consumption_enabled" to false,
            "verified_phone_label_enabled" to false,
            "creator_subscriptions_tweet_preview_api_enabled" to true,
            "responsive_web_graphql_timeline_navigation_enabled" to true,
            "responsive_web_graphql_skip_user_profile_image_extensions_enabled" to false,
            "premium_content_api_read_enabled" to false,
            "communities_web_enable_tweet_community_results_fetch" to true,
            "c9s_tweet_anatomy_moderator_badge_enabled" to true,
            "responsive_web_grok_analyze_button_fetch_trends_enabled" to false,
            "responsive_web_grok_analyze_post_followups_enabled" to true,
            "responsive_web_jetfuel_frame" to true,
            "responsive_web_grok_share_attachment_enabled" to true,
            "articles_preview_enabled" to true,
            "responsive_web_edit_tweet_api_enabled" to true,
            "graphql_is_translatable_rweb_tweet_is_translatable_enabled" to true,
            "view_counts_everywhere_api_enabled" to true,
            "longform_notetweets_consumption_enabled" to true,
            "responsive_web_twitter_article_tweet_consumption_enabled" to true,
            "tweet_awards_web_tipping_enabled" to false,
            "responsive_web_grok_show_grok_translated_post" to false,
            "responsive_web_grok_analysis_button_from_backend" to true,
            "creator_subscriptions_quote_tweet_preview_enabled" to false,
            "freedom_of_speech_not_reach_fetch_enabled" to true,
            "standardized_nudges_misinfo" to true,
            "tweet_with_visibility_results_prefer_gql_limited_actions_policy_enabled" to true,
            "longform_notetweets_rich_text_read_enabled" to true,
            "longform_notetweets_inline_media_enabled" to true,
            "payments_enabled" to false,
            "responsive_web_grok_image_annotation_enabled" to true,
            "responsive_web_grok_imagine_annotation_enabled" to true,
            "responsive_web_grok_community_note_auto_translation_is_enabled" to false,
            "responsive_web_enhance_cards_enabled" to false,
            "hidden_profile_subscriptions_enabled" to false,
            "subscriptions_verification_info_is_identity_verified_enabled" to false,
            "subscriptions_verification_info_verified_since_enabled" to true,
            "highlights_tweets_tab_ui_enabled" to false,
            "responsive_web_twitter_article_notes_tab_enabled" to false,
            "subscriptions_feature_can_gift_premium" to false,
            "responsive_web_profile_redirect_enabled" to false,
            "post_ctas_fetch_enabled" to true,
            "rweb_cashtags_enabled" to true,
            "content_disclosure_indicator_enabled" to true,
            "content_disclosure_ai_generated_indicator_enabled" to true,
        )
    }
}


/** One GraphQL call of x.com's web client: its id, whether it is a POST, and the flags it sends. */
internal data class XOperation(val id: String, val post: Boolean = false, val features: Map<String, Boolean> = emptyMap())

private val OPERATION_PATTERNS = listOf(
    // queryId:"…",operationName:"…" (also with quoted keys and other properties in between).
    Regex("""["']?queryId["']?\s*:\s*["']([\w-]+)["'][^{}]{0,200}?["']?operationName["']?\s*:\s*["'](\w+)["']""") to false,
    // operationName first.
    Regex("""["']?operationName["']?\s*:\s*["'](\w+)["'][^{}]{0,200}?["']?queryId["']?\s*:\s*["']([\w-]+)["']""") to true,
    // A literal request path.
    Regex("""/i/api/graphql/([\w-]{10,})/(\w+)""") to false,
)

/** Operation ids named in a page or module of x.com's web client, added to [into] by name. */
internal fun collectOperations(text: String, into: MutableMap<String, String>) {
    OPERATION_PATTERNS.forEach { (pattern, nameFirst) ->
        pattern.findAll(text).forEach { match ->
            val (id, name) = if (nameFirst) match.groupValues[2] to match.groupValues[1] else match.groupValues[1] to match.groupValues[2]
            into.putIfAbsent(name, id)
        }
    }
}

/** The community mapping (operation name -> queryId, @method, features); malformed entries are skipped. */
internal fun parseCommunityOperations(root: JsonElement): Map<String, XOperation> {
    val entries = root as? JsonObject ?: return emptyMap()
    return entries.mapNotNull { (name, value) ->
        val entry = value as? JsonObject ?: return@mapNotNull null
        val id = (entry["queryId"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?.takeIf { it.isNotBlank() && it.all { c -> c.isLetterOrDigit() || c == '_' || c == '-' } } ?: return@mapNotNull null
        val method = (entry["@method"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val features = (entry["features"] as? JsonObject)?.mapNotNull { (key, flag) ->
            (flag as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull()?.let { key to it }
        }?.toMap().orEmpty()
        name to XOperation(id, post = method.equals("POST", ignoreCase = true), features = features)
    }.toMap()
}
