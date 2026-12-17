package com.ambient.tv.x

import org.junit.Assert.assertEquals
import org.junit.Test

class XTimelineOrderTest {
    private val user = XUser("1", "a", "A")
    private fun post(id: String, at: Long, repostedAt: Long? = null) =
        XPost(id, user, "", createdAtMs = at, media = emptyList(), repostedAtMs = repostedAt)

    @Test fun newestFirstUsesTheRepostTimeAndKeepsTiesInOrder() {
        val thread = listOf(post("root", 100), post("reply", 300), post("repost", 50, repostedAt = 400), post("tie", 300))
        assertEquals(listOf("repost", "reply", "tie", "root"), newestFirst(thread).map { it.id })
    }

    @Test fun subscriptionGroupsMergeWithoutANewerPostOnALaterPage() {
        // Group A fetched down to 500 and has more; group B is done. Nothing older than 500 may be given yet:
        // A's next page can still bring posts between 500 and the rest.
        val a = listOf(post("a1", 900), post("a2", 500))
        val b = listOf(post("b1", 800), post("b2", 600), post("b3", 100))
        val (page, rest) = mergeSubscriptionGroups(listOf(a, b), listOf(true, false))
        assertEquals(listOf("a1", "b1", "b2", "a2"), page.map { it.id })
        assertEquals(listOf(emptyList(), listOf("b3")), rest.map { list -> list.map { it.id } })
        // Once no group continues, everything left is given, newest first.
        val (last, none) = mergeSubscriptionGroups(listOf(emptyList(), rest[1]), listOf(false, false))
        assertEquals(listOf("b3"), last.map { it.id })
        assertEquals(listOf(emptyList<XPost>(), emptyList()), none)
    }

    @Test fun theFloorIsTheNewestOfTheContinuingGroupsOldestPosts() {
        val a = listOf(post("a1", 900), post("a2", 700))
        val b = listOf(post("b1", 800), post("b2", 200))
        val (page, rest) = mergeSubscriptionGroups(listOf(a, b), listOf(true, true))
        // A may still have posts just under 700, B under 200: stop at 700.
        assertEquals(listOf("a1", "b1", "a2"), page.map { it.id })
        assertEquals(listOf(emptyList(), listOf("b2")), rest.map { list -> list.map { it.id } })
    }
}
