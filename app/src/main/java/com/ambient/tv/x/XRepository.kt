package com.ambient.tv.x

import com.ambient.tv.util.suspendResult
import javax.inject.Inject
import kotlinx.coroutines.async
import javax.inject.Singleton
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What the X page offers. [operation] is the web client's call; a section whose call is unknown is not shown. */
enum class XSection(val key: String, val operation: String) {
    /** X's own recommendations, also from accounts the user does not follow (like SmartTube's start page). */
    FOR_YOU("for_you", "HomeTimeline"),
    /** Posts of the accounts the user follows, newest first; falls back to a search when the timeline fails. */
    FOLLOWING("following", "HomeLatestTimeline"),
    /** Only the videos of the followed accounts (no photos, no GIFs), like Monogram's "Videos". */
    VIDEOS("videos", "HomeLatestTimeline"),
    /** The media of the accounts subscribed in the app (local, X knows nothing of it), newest first. */
    SUBSCRIPTIONS("subscriptions", "SearchTimeline"),
    ACCOUNTS("accounts", "Following");

    companion object {
        fun fromKey(key: String?) = entries.firstOrNull { it.key == key }
    }
}

/**
 * The X media library: timelines reduced to their videos, GIFs and photos. Read-only; nothing here likes,
 * follows, posts or marks anything on X (subscriptions are local, [XSubscriptionStore]). Posts seen in this session are kept in memory so the
 * player can open a card without another request.
 */
@Singleton
class XRepository @Inject constructor(
    private val client: XClient,
    private val accounts: XAccountStore,
    private val subscriptions: XSubscriptionStore,
) {
    private val posts = object : LinkedHashMap<String, XPost>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, XPost>?) = size > MAX_CACHED_POSTS
    }
    private val userIds = HashMap<String, String>()
    /** The account's sensitive-media setting, read once per session (auth token). */
    @Volatile private var sensitiveSetting: Pair<String, Boolean>? = null

    val signedIn: Boolean get() = accounts.current() != null
    /** The signed-in account's id (null when unknown or signed out); keys caches per account. */
    val accountId: String? get() = accounts.current()?.userId

    /** Sections this session can load, in display order. */
    suspend fun sections(): List<XSection> = XSection.entries.filter { section ->
        when (section) {
            XSection.FOLLOWING, XSection.VIDEOS, XSection.SUBSCRIPTIONS, XSection.ACCOUNTS -> true
            XSection.FOR_YOU -> client.hasOperation(section.operation)
        }
    }

    /**
     * One page of clips. Timelines mix in posts without video, so up to [MAX_PAGES_PER_LOAD]
     * pages are read until at least [MIN_CLIPS_PER_LOAD] clips are found.
     */
    suspend fun clips(section: XSection, cursor: String?): Result<XPage<XClip>> = suspendResult {
        // Everything but X's ranked recommendations is a newest-first grid.
        val chronological = section != XSection.FOR_YOU
        if (section == XSection.SUBSCRIPTIONS) collectClips(cursor, chronological = true, load = ::subscriptionPosts)
        else if (section == XSection.VIDEOS) collectClips(cursor, maxPages = MAX_VIDEO_PAGES_PER_LOAD, keep = ::isVideoClip,
            chronological = true) { next -> timeline(section, next) }
        else collectClips(cursor, chronological = chronological) { next -> timeline(section, next) }
    }

    suspend fun userClips(screenName: String, cursor: String?): Result<XPage<XClip>> = suspendResult {
        val userId = userId(screenName)
        collectClips(cursor, chronological = true) { next ->
            XParser.posts(client.graphql("UserMedia", buildJsonObject {
                put("userId", userId); put("count", PAGE_SIZE); next?.let { put("cursor", it) }
                put("includePromotedContent", false); put("withClientEventToken", false)
                put("withBirdwatchNotes", false); put("withVoice", true)
            }))
        }
    }

    suspend fun search(query: String, cursor: String?): Result<XPage<XClip>> = suspendResult {
        collectClips(cursor) { next -> searchPosts("${query.trim()} filter:media", next, product = "Top") }
    }

    /** The accounts the signed-in user follows. */
    suspend fun followedAccounts(cursor: String?): Result<XPage<XUser>> = suspendResult {
        val userId = accounts.current()?.userId ?: throw XSignedOut("X account id unknown")
        XParser.users(client.graphql("Following", buildJsonObject {
            put("userId", userId); put("count", PAGE_SIZE); cursor?.let { put("cursor", it) }
            put("includePromotedContent", false)
        }))
    }

    /**
     * One page of cards for a page key: a section (`following`, …), `user:<handle>` (one account's
     * media) or `search:<query>`. Shared by the X page, Home, search and the player's queue.
     */
    suspend fun mediaPage(pageKey: String, cursor: String?): Result<XPage<com.ambient.tv.domain.model.MediaItem>> = when {
        pageKey.startsWith(USER_PREFIX) -> userClips(pageKey.removePrefix(USER_PREFIX), cursor).map { it.cards() }
        pageKey.startsWith(SEARCH_PREFIX) -> search(pageKey.removePrefix(SEARCH_PREFIX), cursor).map { it.cards() }
        XSection.fromKey(pageKey) == XSection.ACCOUNTS -> followedAccounts(cursor).map { page -> XPage(page.items.map { it.toMediaItem() }, page.cursor) }
        else -> clips(XSection.fromKey(pageKey) ?: XSection.FOLLOWING, cursor).map { it.cards() }
    }

    private fun XPage<XClip>.cards() = XPage(items.map { it.toMediaItem() }, cursor)

    fun cachedPost(id: String): XPost? = synchronized(posts) { posts[id] }

    suspend fun post(id: String): Result<XPost> = suspendResult {
        cachedPost(id) ?: XParser.posts(client.graphql("TweetResultByRestId", buildJsonObject {
            put("tweetId", id); put("withCommunity", false); put("includePromotedContent", false); put("withVoice", false)
        })).items.firstOrNull { it.id == id }?.also(::remember) ?: throw java.io.IOException("Post $id not found")
    }

    private suspend fun timeline(section: XSection, cursor: String?): XPage<XPost> {
        val followed = section == XSection.FOLLOWING || section == XSection.VIDEOS
        // The followed accounts' media through search, when the timeline call is unknown or refused.
        val search: suspend () -> XPage<XPost> = {
            searchPosts(if (section == XSection.VIDEOS) "filter:follows filter:native_video" else "filter:follows filter:media",
                cursor?.takeIf { it.startsWith(SEARCH_CURSOR) }?.removePrefix(SEARCH_CURSOR), product = "Latest")
                .let { page -> XPage(page.items, page.cursor?.let { SEARCH_CURSOR + it }) }
        }
        if (followed && (cursor?.startsWith(SEARCH_CURSOR) == true || !client.hasOperation(section.operation))) return search()
        val variables: JsonObject = buildJsonObject {
            put("count", PAGE_SIZE)
            cursor?.let { put("cursor", it) }
            put("includePromotedContent", false)
            put("latestControlAvailable", true)
            put("requestContext", "launch")
            putJsonArray("seenTweetIds") {}
            // Following: X's chronological list, not its ranked one.
            if (followed) put("enableRanking", false)
        }
        return try {
            XParser.posts(client.graphql(section.operation, variables))
        } catch (failure: java.io.IOException) {
            // Session and rate limit are reported as they are; a refused timeline call is not the end.
            if (!followed || cursor != null || failure is XSignedOut || failure is XRateLimited) throw failure
            search()
        } catch (failure: XClientChanged) {
            if (!followed || cursor != null) throw failure
            search()
        }
    }

    /** Videos only (no photos, no GIF loops). */
    private fun isVideoClip(clip: XClip): Boolean = clip.media.kind == XMediaKind.VIDEO

    private suspend fun searchPosts(rawQuery: String, cursor: String?, product: String): XPage<XPost> =
        XParser.posts(client.graphql("SearchTimeline", buildJsonObject {
            put("rawQuery", rawQuery); put("count", PAGE_SIZE); put("querySource", "typed_query"); put("product", product)
            cursor?.let { put("cursor", it) }
            put("withGrokTranslatedBio", false)
        }))

    /**
     * One page of the subscribed accounts' posts with media, newest first: an X search
     * `(from:a OR from:b …) filter:media` (Latest) per group of [SUBSCRIPTION_GROUP] accounts, so a
     * page costs one request per group instead of one per account. The groups are merged like sorted
     * lists: a page only gives posts at least as new as the oldest post fetched for every group that
     * still has more, so a later page never holds a newer post. Posts past that line wait in the
     * cursor (by id) for the next page; only groups whose waiting posts are used up are asked again.
     * A changed subscription list starts over.
     */
    private suspend fun subscriptionPosts(cursor: String?): XPage<XPost> {
        val groups = subscriptions.subscriptions.value.map { it.screenName }.chunked(SUBSCRIPTION_GROUP)
        if (groups.isEmpty()) return XPage(emptyList(), null)
        val state = cursor?.let(::decodeGroupCursors)?.takeIf { it.cursors.size == groups.size }
            ?: if (cursor == null) XSubscriptionMerge(List(groups.size) { null }, List(groups.size) { emptyList() })
            else return XPage(emptyList(), null)
        val waiting: List<List<XPost>> = state.waiting.map { ids -> ids.mapNotNull(::cachedPost) }
        val fetched = kotlinx.coroutines.coroutineScope {
            groups.indices.map { index ->
                async {
                    val own = state.cursors[index]
                    if (own == GROUP_DONE || waiting[index].isNotEmpty()) null
                    else searchPosts(groups[index].joinToString(" OR ", "(", ")") { "from:$it" } + " filter:media", own, product = "Latest")
                }
            }.map { it.await() }
        }
        val cursors = groups.indices.map { index ->
            val page = fetched[index] ?: return@map state.cursors[index]
            page.cursor?.takeIf { it != state.cursors[index] && page.items.isNotEmpty() } ?: GROUP_DONE
        }
        val buffers = groups.indices.map { index -> newestFirst((waiting[index] + fetched[index]?.items.orEmpty()).distinctBy { it.id }) }
        val (posts, rest) = mergeSubscriptionGroups(buffers, cursors.map { it != GROUP_DONE })
        rest.flatten().forEach(::remember)
        val next = XSubscriptionMerge(cursors, rest.map { list -> list.map { it.id } })
        val more = cursors.any { it != GROUP_DONE } || rest.any { it.isNotEmpty() }
        return XPage(posts, next.takeIf { more }?.let(::encodeGroupCursors))
    }

    private fun encodeGroupCursors(state: XSubscriptionMerge): String =
        SUBSCRIPTION_CURSOR + kotlinx.serialization.json.buildJsonObject {
            put("c", kotlinx.serialization.json.JsonArray(state.cursors.map { kotlinx.serialization.json.JsonPrimitive(it) }))
            put("w", kotlinx.serialization.json.JsonArray(state.waiting.map { ids ->
                kotlinx.serialization.json.JsonArray(ids.map { kotlinx.serialization.json.JsonPrimitive(it) })
            }))
        }.toString()

    private fun decodeGroupCursors(raw: String): XSubscriptionMerge? = runCatching {
        if (!raw.startsWith(SUBSCRIPTION_CURSOR)) return@runCatching null
        val root = kotlinx.serialization.json.Json.parseToJsonElement(raw.removePrefix(SUBSCRIPTION_CURSOR)) as kotlinx.serialization.json.JsonObject
        fun strings(element: kotlinx.serialization.json.JsonElement?) = (element as kotlinx.serialization.json.JsonArray)
            .map { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        val cursors = strings(root["c"])
        val waiting = (root["w"] as kotlinx.serialization.json.JsonArray).map { strings(it).filterNotNull() }
        XSubscriptionMerge(cursors, waiting).takeIf { waiting.size == cursors.size }
    }.getOrNull()

    /** Whether the account shows sensitive media on X; read lazily, false when unknown. */
    private suspend fun showsSensitiveMedia(): Boolean {
        val token = accounts.current()?.authToken ?: return false
        sensitiveSetting?.takeIf { it.first == token }?.let { return it.second }
        // Unreadable now (network, rate limit): hidden for this page, asked again on the next one.
        val shows = client.displaysSensitiveMedia() ?: return false
        sensitiveSetting = token to shows
        return shows
    }

    private suspend fun collectClips(
        cursor: String?,
        maxPages: Int = MAX_PAGES_PER_LOAD,
        keep: (XClip) -> Boolean = { true },
        chronological: Boolean = false,
        load: suspend (String?) -> XPage<XPost>,
    ): XPage<XClip> {
        // Like x.com: media marked sensitive only shows when the account allows it.
        val showSensitive = showsSensitiveMedia()
        val clips = ArrayList<XClip>()
        var next = cursor
        var pages = 0
        do {
            val page = load(next)
            page.items.forEach(::remember)
            clips += page.items.filter { showSensitive || !it.sensitive }.clips().filter(keep)
            // A cursor that does not move would loop on the same page.
            next = page.cursor?.takeIf { it != next && page.items.isNotEmpty() }
            pages++
        } while (next != null && clips.size < MIN_CLIPS_PER_LOAD && pages < maxPages)
        val distinct = clips.distinctBy { it.key }
        // Threads and conversation modules list a reply chain oldest first; reposts come at repost
        // time. A newest-first grid orders each load by when the post entered the timeline.
        return XPage(if (chronological) newestFirst(distinct) else distinct, next)
    }

    private suspend fun userId(screenName: String): String {
        val handle = screenName.removePrefix("@").lowercase()
        synchronized(userIds) { userIds[handle] }?.let { return it }
        return lookUpUser(handle).id
    }

    /** One account by handle (with whether the signed-in account follows it), for its page. */
    suspend fun user(screenName: String): Result<XUser> = suspendResult { lookUpUser(screenName.removePrefix("@").lowercase()) }

    private suspend fun lookUpUser(handle: String): XUser {
        val user = XParser.singleUser(client.graphql("UserByScreenName", buildJsonObject {
            put("screen_name", handle); put("withSafetyModeUserFields", true)
        })) ?: throw java.io.IOException("@$handle not found")
        synchronized(userIds) { userIds[handle] = user.id }
        return user
    }

    private fun remember(post: XPost) = synchronized(posts) { posts[post.id] = post }


    fun signOut() {
        accounts.clear()
        synchronized(posts) { posts.clear() }
        synchronized(userIds) { userIds.clear() }
        sensitiveSetting = null
    }

    companion object {
        const val USER_PREFIX = "user:"
        const val SEARCH_PREFIX = "search:"
        /** Accounts per subscription search; keeps the query well under X's length limit. */
        private const val SUBSCRIPTION_GROUP = 15
        private const val SUBSCRIPTION_CURSOR = "subs:"
        private const val GROUP_DONE = "~"
        private const val PAGE_SIZE = 40
        private const val MIN_CLIPS_PER_LOAD = 12
        private const val MAX_PAGES_PER_LOAD = 3
        /** Timelines carry few videos among photos and text: more pages until a screenful is found. */
        private const val MAX_VIDEO_PAGES_PER_LOAD = 6
        /** Marks a cursor of the search fallback, so the next page continues the search, not the timeline. */
        private const val SEARCH_CURSOR = "fallback:"
        private const val MAX_CACHED_POSTS = 2000
    }
}

/** Where the subscription groups stand: each group's search cursor and its posts waiting for a later page (ids). */
internal data class XSubscriptionMerge(val cursors: List<String?>, val waiting: List<List<String>>)

/** Newest first by when each post entered the timeline; stable, so a post's media keep their order. */
@JvmName("newestFirstPosts")
internal fun newestFirst(posts: List<XPost>): List<XPost> = posts.sortedByDescending { it.timelineAtMs }

@JvmName("newestFirstClips")
internal fun newestFirst(clips: List<XClip>): List<XClip> = clips.sortedByDescending { it.post.timelineAtMs }

/**
 * Merges per-group buffers (each newest first) into one newest-first page. A group that [continues]
 * may still hold posts newer than any it has not fetched yet only down to its oldest fetched post, so
 * the page stops at the newest of those floors; everything older waits (returned per group). With no
 * group continuing, every post is given.
 */
internal fun mergeSubscriptionGroups(buffers: List<List<XPost>>, continues: List<Boolean>): Pair<List<XPost>, List<List<XPost>>> {
    val floor = buffers.indices.filter { continues[it] && buffers[it].isNotEmpty() }
        .maxOfOrNull { index -> buffers[index].minOf { it.timelineAtMs } }
    if (floor == null) return newestFirst(buffers.flatten()).distinctBy { it.id } to buffers.map { emptyList() }
    val given = newestFirst(buffers.flatten().filter { it.timelineAtMs >= floor }).distinctBy { it.id }
    val ids = given.mapTo(HashSet()) { it.id }
    return given to buffers.map { list -> list.filter { it.id !in ids } }
}
