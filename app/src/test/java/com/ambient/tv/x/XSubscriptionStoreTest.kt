package com.ambient.tv.x

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XSubscriptionStoreTest {
    @Test fun roundTripsAndDropsBrokenOrDuplicateEntries() {
        val list = listOf(XSubscription("1", "alice", "Alice", "https://a/1.jpg", 5L), XSubscription("2", "bob", "Bob"))
        assertEquals(list, XSubscriptionStore.decode(XSubscriptionStore.encode(list)))
        assertEquals("", XSubscriptionStore.encode(emptyList()))
        assertTrue(XSubscriptionStore.decode("not json").isEmpty())
        assertTrue(XSubscriptionStore.decode(null).isEmpty())
        val raw = """[{"id":"1","screenName":"alice","name":"A"},{"id":"1","screenName":"alice","name":"A2"},{"id":"","screenName":"x","name":"X"},{"id":"3","screenName":"c","name":"C","extra":1}]"""
        assertEquals(listOf("1", "3"), XSubscriptionStore.decode(raw).map { it.id })
    }
}
