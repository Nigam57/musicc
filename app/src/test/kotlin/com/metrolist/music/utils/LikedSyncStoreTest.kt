package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class LikedSyncStoreTest {
    @Test
    fun `first sync removes nothing`() {
        assertEquals(emptySet<String>(), likesToRemove(null, setOf("a"), complete = true))
    }

    @Test
    fun `id removed on the service is removed locally`() {
        assertEquals(setOf("b"), likesToRemove(setOf("a", "b"), setOf("a"), complete = true))
    }

    @Test
    fun `id never reported by the service is not removed`() {
        // "s" is liked locally via another service; this service never listed it.
        assertEquals(emptySet<String>(), likesToRemove(setOf("a"), setOf("a"), complete = true))
    }

    @Test
    fun `partial sync removes nothing`() {
        assertEquals(emptySet<String>(), likesToRemove(setOf("a", "b"), setOf("a"), complete = false))
    }
}
