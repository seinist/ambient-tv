package com.ambient.tv.x

import com.ambient.tv.util.suspendResult
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What the X page offers. [operation] is the web client's call; a section whose call is unknown is not shown. */
enum class XSection(val key: String, val operation: String) {
    /** Posts of the accounts the user follows, newest first; falls back to a search when the timeline call is unknown. */
    FOLLOWING("following", "HomeLatestTimeline"),
    FOR_YOU("for_you", "HomeTimeline"),
    BOOKMARKS("bookmarks", "Bookmarks"),
    LIKES("likes", "Likes"),
    ACCOUNTS("accounts", "Following");

    companion object {
        fun fromKey(key: String?) = entries.firstOrNull { it.key == key }
    }
}

/**
 * The X media library: timelines reduced to their videos, GIFs and photos. Read-only; nothing here likes,
 * follows, posts or marks anything on X. Posts seen in this session are kept in memory so the
 * player can open a card without another request.
 */
@Singleton
class XRepository @Inject constructor(
    private val client: XClient,
    private val accounts: XAccountStore,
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
            XSection.FOLLOWING, XSection.ACCOUNTS -> true
            XSection.LIKES -> accounts.current()?.userId != null && client.hasOperation(section.operation)
            else -> client.hasOperation(section.operation)
        }
    }

    /**
     * One page of clips. Timelines mix in posts without video, so up to [MAX_PAGES_PER_LOAD]
     * pages are read until at least [MIN_CLIPS_PER_LOAD] clips are found.
     */
    suspend fun clips(section: XSection, cursor: String?): Result<XPage<XClip>> = suspendResult {
        collectClips(cursor) { next -> timeline(section, next) }
    }

    suspend fun userClips(screenName: String, cursor: String?): Result<XPage<XClip>> = suspendResult {
        val userId = userId(screenName)
        collectClips(cursor) { next ->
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
        if (section == XSection.FOLLOWING && !client.hasOperation(section.operation)) {
            return searchPosts("filter:follows filter:media", cursor, product = "Latest")
        }
        val variables: JsonObject = buildJsonObject {
            put("count", PAGE_SIZE)
            cursor?.let { put("cursor", it) }
            put("includePromotedContent", false)
            when (section) {
                XSection.FOLLOWING, XSection.FOR_YOU -> {
                    put("latestControlAvailable", true)
                    put("requestContext", "launch")
                    putJsonArray("seenTweetIds") {}
                }
                XSection.LIKES -> {
                    put("userId", accounts.current()?.userId ?: throw XSignedOut("X account id unknown"))
                    put("withClientEventToken", false); put("withBirdwatchNotes", false); put("withVoice", true)
                }
                XSection.BOOKMARKS, XSection.ACCOUNTS -> Unit
            }
        }
        return XParser.posts(client.graphql(section.operation, variables))
    }

    private suspend fun searchPosts(rawQuery: String, cursor: String?, product: String): XPage<XPost> =
        XParser.posts(client.graphql("SearchTimeline", buildJsonObject {
            put("rawQuery", rawQuery); put("count", PAGE_SIZE); put("querySource", "typed_query"); put("product", product)
            cursor?.let { put("cursor", it) }
            put("withGrokTranslatedBio", false)
        }))

    /** Whether the account shows sensitive media on X; read lazily, false when unknown. */
    private suspend fun showsSensitiveMedia(): Boolean {
        val token = accounts.current()?.authToken ?: return false
        sensitiveSetting?.takeIf { it.first == token }?.let { return it.second }
        // Unreadable now (network, rate limit): hidden for this page, asked again on the next one.
        val shows = client.displaysSensitiveMedia() ?: return false
        sensitiveSetting = token to shows
        return shows
    }

    private suspend fun collectClips(cursor: String?, load: suspend (String?) -> XPage<XPost>): XPage<XClip> {
        // Like x.com: media marked sensitive only shows when the account allows it.
        val showSensitive = showsSensitiveMedia()
        val clips = ArrayList<XClip>()
        var next = cursor
        var pages = 0
        do {
            val page = load(next)
            page.items.forEach(::remember)
            clips += page.items.filter { showSensitive || !it.sensitive }.clips()
            // A cursor that does not move would loop on the same page.
            next = page.cursor?.takeIf { it != next && page.items.isNotEmpty() }
            pages++
        } while (next != null && clips.size < MIN_CLIPS_PER_LOAD && pages < MAX_PAGES_PER_LOAD)
        return XPage(clips.distinctBy { it.key }, next)
    }

    private suspend fun userId(screenName: String): String {
        val handle = screenName.removePrefix("@").lowercase()
        synchronized(userIds) { userIds[handle] }?.let { return it }
        val user = XParser.singleUser(client.graphql("UserByScreenName", buildJsonObject {
            put("screen_name", handle); put("withSafetyModeUserFields", true)
        })) ?: throw java.io.IOException("@$handle not found")
        synchronized(userIds) { userIds[handle] = user.id }
        return user.id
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
        private const val PAGE_SIZE = 40
        private const val MIN_CLIPS_PER_LOAD = 12
        private const val MAX_PAGES_PER_LOAD = 3
        private const val MAX_CACHED_POSTS = 2000
    }
}
