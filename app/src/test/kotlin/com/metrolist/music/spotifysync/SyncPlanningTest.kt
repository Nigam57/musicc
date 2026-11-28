package com.metrolist.music.spotifysync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlanningTest {

    // ── Incremental diff ────────────────────────────────────────────────

    @Test
    fun `diff finds additions in Spotify order, removals and unchanged`() {
        val diff = SyncPlanning.diff(previous = setOf("a", "b", "c"), current = listOf("new2", "new1", "a", "c"))
        assertEquals(listOf("new2", "new1"), diff.added)
        assertEquals(setOf("b"), diff.removed)
        assertEquals(setOf("a", "c"), diff.unchanged)
    }

    @Test
    fun `first sync treats everything as added and nothing as removed`() {
        val diff = SyncPlanning.diff(previous = null, current = listOf("a", "b"))
        assertEquals(listOf("a", "b"), diff.added)
        assertTrue(diff.removed.isEmpty())
    }

    @Test
    fun `paging stops once a known page shows no additions and no removals`() {
        val snapshot = (1..200).map { "t$it" }.toSet()
        val fetched = listOf("new1", "new2") + (1..48).map { "t$it" }
        val lastPage = (1..48).map { "t$it" }
        assertTrue(SyncPlanning.canStopPagingEarly(snapshot, fetched, lastPage, total = 202))
    }

    @Test
    fun `paging continues when the total reveals a removal`() {
        val snapshot = (1..200).map { "t$it" }.toSet()
        val fetched = listOf("new1") + (1..49).map { "t$it" }
        val lastPage = (1..49).map { "t$it" }
        // 200 known + 1 new would be 201; Spotify says 200, so one known track is gone.
        assertFalse(SyncPlanning.canStopPagingEarly(snapshot, fetched, lastPage, total = 200))
    }

    @Test
    fun `paging continues while the last page still has new tracks`() {
        val snapshot = setOf("a", "b")
        assertFalse(SyncPlanning.canStopPagingEarly(snapshot, listOf("x", "a"), listOf("x", "a"), total = 3))
    }

    @Test
    fun `no early stop without a snapshot`() {
        assertFalse(SyncPlanning.canStopPagingEarly(emptySet(), listOf("a"), listOf("a"), total = 1))
    }

    @Test
    fun `full fetch is forced after the interval`() {
        val now = 100L * 24 * 60 * 60 * 1000
        assertTrue(SyncPlanning.incrementalAllowed(true, now - 1_000, now))
        assertFalse(SyncPlanning.incrementalAllowed(true, now - SyncPlanning.FULL_FETCH_INTERVAL_MS, now))
        assertFalse(SyncPlanning.incrementalAllowed(false, now - 1_000, now))
        assertFalse(SyncPlanning.incrementalAllowed(true, 0, now))
    }

    // ── Partial-fetch safety ────────────────────────────────────────────

    @Test
    fun `fetch with parser gaps is never complete`() {
        assertFalse(SyncPlanning.isFetchComplete(reachedEnd = true, hadGaps = true, inferredNoRemovals = false))
        assertFalse(SyncPlanning.isFetchComplete(reachedEnd = false, hadGaps = false, inferredNoRemovals = false))
        assertTrue(SyncPlanning.isFetchComplete(reachedEnd = true, hadGaps = false, inferredNoRemovals = false))
        assertTrue(SyncPlanning.isFetchComplete(reachedEnd = false, hadGaps = false, inferredNoRemovals = true))
    }

    @Test
    fun `partial fetch removes no likes`() {
        assertEquals(emptySet<String>(), SyncPlanning.unlikes(setOf("y1", "y2"), setOf("y1"), complete = false))
    }

    @Test
    fun `first complete sync removes no likes`() {
        assertEquals(emptySet<String>(), SyncPlanning.unlikes(null, emptySet(), complete = true))
    }

    @Test
    fun `complete fetch removes only likes Spotify dropped`() {
        assertEquals(setOf("y2"), SyncPlanning.unlikes(setOf("y1", "y2"), setOf("y1", "y3"), complete = true))
    }

    @Test
    fun `track still liked but uncertain this run keeps its like`() {
        // y2 is now only in the review list, but its Spotify track is still liked.
        assertEquals(emptySet<String>(), SyncPlanning.unlikes(setOf("y1", "y2"), stillLiked = setOf("y1", "y2"), complete = true))
    }

    @Test
    fun `reported set keeps earlier likes that are still mapped`() {
        val reported = SyncPlanning.reportedLiked(
            likedThroughSync = setOf("y1", "y4"),
            previousReported = setOf("y2", "y3"),
            stillLiked = setOf("y1", "y2", "y4"),
        )
        assertEquals(setOf("y1", "y2", "y4"), reported)
    }

    // ── Not-found expiry ────────────────────────────────────────────────

    @Test
    fun `not found results are trusted for thirty days`() {
        val now = 1_000L * 24 * 60 * 60 * 1000
        assertTrue(SyncPlanning.isNotFoundFresh(now - 1_000, now))
        assertTrue(SyncPlanning.isNotFoundFresh(now - SyncPlanning.NOT_FOUND_RETRY_MS + 1, now))
        assertFalse(SyncPlanning.isNotFoundFresh(now - SyncPlanning.NOT_FOUND_RETRY_MS, now))
    }

    @Test
    fun `not found results from the future or unset are retried`() {
        val now = 1_000_000L
        assertFalse(SyncPlanning.isNotFoundFresh(now + 10, now))
        assertFalse(SyncPlanning.isNotFoundFresh(0, now))
    }
}
