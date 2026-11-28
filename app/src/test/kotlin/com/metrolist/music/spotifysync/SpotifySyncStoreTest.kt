package com.metrolist.music.spotifysync

import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SpotifySyncStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun dir() = File(folder.root, "spotify_sync")

    private fun track(id: String) = SpotifyTrack(
        id = id,
        name = "Song $id",
        artists = listOf(SpotifySimpleArtist(name = "Artist")),
        durationMs = 180_000,
    )

    @Test
    fun `checkpoint and per-run progress survive a restart`() {
        val before = SpotifySyncStore(dir())
        val checkpoint = SyncCheckpoint(runId = "run-1", startedAt = 1_000, nextOffset = 100, total = 5_000)
        before.writeCheckpoint(checkpoint)
        before.appendRemoteTracks((1..50).map { track("a$it") })
        before.appendRemoteTracks((1..50).map { track("b$it") })
        before.appendResolved(mapOf("a1" to "yt1", "a2" to ""))

        // A fresh instance stands in for the process after it was killed.
        val after = SpotifySyncStore(dir())
        assertEquals(checkpoint, after.readCheckpoint())
        val tracks = after.readRemoteTracks()
        assertEquals(100, tracks.size)
        assertEquals("a1", tracks.first().id)
        assertEquals("Song b50", tracks.last().name)
        assertEquals(mapOf("a1" to "yt1", "a2" to ""), after.readResolved())
    }

    @Test
    fun `clearing a run keeps long-lived state`() {
        val store = SpotifySyncStore(dir())
        store.writeCheckpoint(SyncCheckpoint(runId = "r", startedAt = 1))
        store.appendRemoteTracks(listOf(track("x")))
        store.appendResolved(mapOf("x" to "y"))
        store.writeSnapshot(LibrarySnapshot(mapOf("x" to "y"), lastFullFetchAt = 5))
        store.putNotFound(mapOf("z" to 10L))

        store.clearRun()

        assertNull(store.readCheckpoint())
        assertTrue(store.readRemoteTracks().isEmpty())
        assertTrue(store.readResolved().isEmpty())
        assertEquals(LibrarySnapshot(mapOf("x" to "y"), 5), store.readSnapshot())
        assertEquals(mapOf("z" to 10L), store.readNotFound())
    }

    @Test
    fun `truncated append from a crash is skipped on resume`() {
        val store = SpotifySyncStore(dir())
        store.appendRemoteTracks(listOf(track("ok")))
        File(dir(), "remote_tracks.jsonl").appendText("{\"id\":\"broken\",\"na")
        assertEquals(listOf("ok"), store.readRemoteTracks().map { it.id })
    }

    @Test
    fun `snapshot round trip keeps order and unmatched entries`() {
        val store = SpotifySyncStore(dir())
        val mapping = linkedMapOf("s3" to "y3", "s1" to "", "s2" to "y2")
        store.writeSnapshot(LibrarySnapshot(mapping, lastFullFetchAt = 42))
        val read = store.readSnapshot()!!
        assertEquals(listOf("s3", "s1", "s2"), read.mapping.keys.toList())
        assertEquals("", read.mapping["s1"])
        assertEquals(42L, read.lastFullFetchAt)

        store.updateSnapshotEntry("s1", "y1")
        store.updateSnapshotEntry("unknown", "y9")
        assertEquals(mapOf("s3" to "y3", "s1" to "y1", "s2" to "y2"), store.readSnapshot()!!.mapping)
    }

    @Test
    fun `missing snapshot reads as null`() {
        assertNull(SpotifySyncStore(dir()).readSnapshot())
    }

    @Test
    fun `review entries are de-duplicated and can be removed`() {
        val store = SpotifySyncStore(dir())
        store.addReview(listOf(ReviewEntry("s1", "A", "X", score = 0.4), ReviewEntry("s2", "B", "Y")))
        store.addReview(listOf(ReviewEntry("s1", "A", "X", score = 0.5)))
        assertEquals(listOf("s1", "s2"), store.readReview().map { it.spotifyId })
        assertEquals(0.5, store.readReview().first().score, 0.0)

        store.removeReview("s1")
        assertEquals(listOf("s2"), store.readReview().map { it.spotifyId })

        store.retainReview(emptySet())
        assertTrue(store.readReview().isEmpty())
    }

    @Test
    fun `not found entries merge and are pruned to current likes`() {
        val store = SpotifySyncStore(dir())
        store.putNotFound(mapOf("a" to 1L, "b" to 2L))
        store.putNotFound(mapOf("b" to 3L, "c" to 4L))
        assertEquals(mapOf("a" to 1L, "b" to 3L, "c" to 4L), store.readNotFound())
        store.retainNotFound(setOf("b"))
        assertEquals(mapOf("b" to 3L), store.readNotFound())
    }

    @Test
    fun `sync-made likes are tracked separately from user likes`() {
        val store = SpotifySyncStore(dir())
        store.addSyncLiked(listOf("y1", "y2"))
        store.addSyncLiked(listOf("y2", "y3"))
        store.removeSyncLiked(listOf("y1"))
        assertEquals(setOf("y2", "y3"), store.readSyncLiked())
    }

    @Test
    fun `last result round trip`() {
        val store = SpotifySyncStore(dir())
        val result = SyncResult(SyncStatus.PARTIAL, finishedAt = 9, total = 5_000, matched = 4_962, needsReview = 38)
        store.writeLastResult(result)
        assertEquals(result, SpotifySyncStore(dir()).readLastResult())
    }

    @Test
    fun `corrupt checkpoint starts over instead of crashing`() {
        dir().mkdirs()
        File(dir(), "checkpoint.json").writeText("not json")
        assertNull(SpotifySyncStore(dir()).readCheckpoint())
    }
}
