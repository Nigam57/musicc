package com.metrolist.music.utils

import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class ScrobbleManagerListenBrainzTest {

    @Test
    fun `listenbrainz receives now playing and scrobble when enabled`() = runBlocking {
        val lastFm = NoopLastFm()
        val listenBrainz = RecordingListenBrainz()
        val manager = newManager(this, lastFm, listenBrainz)
        manager.listenBrainzEnabled = true
        manager.lastFmEnabled = false

        manager.onSongStart(metadata(), duration = 10_000L)
        awaitUntil { listenBrainz.events.any { it.startsWith("scrobble") } }

        assertEquals(listOf("nowPlaying:Song"), listenBrainz.events.filter { it.startsWith("now") })
        assertEquals(listOf("scrobble:Song"), listenBrainz.events.filter { it.startsWith("scrobble") })
        assertEquals(0, lastFm.calls)
    }

    @Test
    fun `listenbrainz is not notified when disabled`() = runBlocking {
        val lastFm = NoopLastFm()
        val listenBrainz = RecordingListenBrainz()
        val manager = newManager(this, lastFm, listenBrainz)

        manager.onSongStart(metadata(), duration = 10_000L)
        awaitUntil { lastFm.calls >= 2 }

        assertEquals(emptyList<String>(), listenBrainz.events)
        assertEquals(2, lastFm.calls)
    }

    @Test
    fun `listenbrainz now playing toggle is independent`() = runBlocking {
        val listenBrainz = RecordingListenBrainz()
        val manager = newManager(this, NoopLastFm(), listenBrainz)
        manager.listenBrainzEnabled = true
        manager.listenBrainzNowPlaying = false

        manager.onSongStart(metadata(), duration = 10_000L)
        awaitUntil { listenBrainz.events.isNotEmpty() }

        assertEquals(listOf("scrobble:Song"), listenBrainz.events)
    }

    /** Waits for the scrobble timer instead of sleeping a fixed time, which flaked under load. */
    private suspend fun awaitUntil(condition: () -> Boolean) {
        withTimeout(5_000) {
            while (!condition()) delay(10)
        }
    }

    private fun newManager(
        scope: kotlinx.coroutines.CoroutineScope,
        lastFm: LastFmScrobbleClient,
        listenBrainz: ListenBrainzScrobbleClient,
    ) = ScrobbleManager(
        scope = scope,
        minSongDuration = 1,
        scrobbleDelayPercent = 0.02f,
        scrobbleDelaySeconds = 10,
        client = lastFm,
        listenBrainzClient = listenBrainz,
    )

    private fun metadata() = MediaMetadata(
        id = "id",
        title = "Song",
        artists = listOf(MediaMetadata.Artist(id = null, name = "Artist")),
        duration = 10,
    )

    private class NoopLastFm : LastFmScrobbleClient {
        var calls = 0

        override suspend fun updateNowPlaying(
            artist: String,
            track: String,
            album: String?,
            duration: Int?,
        ): Result<Unit> {
            calls++
            return Result.success(Unit)
        }

        override suspend fun scrobble(
            artist: String,
            track: String,
            timestamp: Long,
            album: String?,
            duration: Int?,
        ): Result<Unit> {
            calls++
            return Result.success(Unit)
        }
    }

    private class RecordingListenBrainz : ListenBrainzScrobbleClient {
        val events = mutableListOf<String>()

        override suspend fun updateNowPlaying(
            artist: String,
            track: String,
            album: String?,
            duration: Int?,
        ): Result<Unit> {
            events += "nowPlaying:$track"
            return Result.success(Unit)
        }

        override suspend fun scrobble(
            artist: String,
            track: String,
            timestamp: Long,
            album: String?,
            duration: Int?,
        ): Result<Unit> {
            events += "scrobble:$track"
            return Result.failure(IllegalStateException("simulated failure"))
        }
    }
}
