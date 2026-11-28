package com.metrolist.music.spotifysync

import com.metrolist.spotify.SpotifyMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MatchConfidenceGateTest {

    @Test
    fun `strong match on every signal is confident`() {
        assertEquals(
            MatchConfidence.CONFIDENT,
            MatchConfidenceGate.evaluate(score = 0.95, titleSimilarity = 1.0, artistSimilarity = 1.0, durationDiffSec = 1),
        )
    }

    @Test
    fun `unknown duration alone does not block a confident match`() {
        assertEquals(
            MatchConfidence.CONFIDENT,
            MatchConfidenceGate.evaluate(score = 0.9, titleSimilarity = 1.0, artistSimilarity = 1.0, durationDiffSec = null),
        )
    }

    @Test
    fun `different song by the same artist needs review`() {
        // title 0.1, artist 1.0, same length: 0.045 + 0.35 + 0.2 = 0.595 overall.
        assertEquals(
            MatchConfidence.REVIEW,
            MatchConfidenceGate.evaluate(score = 0.595, titleSimilarity = 0.1, artistSimilarity = 1.0, durationDiffSec = 1),
        )
    }

    @Test
    fun `large duration difference needs review`() {
        assertEquals(
            MatchConfidence.REVIEW,
            MatchConfidenceGate.evaluate(score = 0.8, titleSimilarity = 1.0, artistSimilarity = 1.0, durationDiffSec = 45),
        )
    }

    @Test
    fun `wrong artist needs review`() {
        assertEquals(
            MatchConfidence.REVIEW,
            MatchConfidenceGate.evaluate(score = 0.65, titleSimilarity = 1.0, artistSimilarity = 0.1, durationDiffSec = 0),
        )
    }

    @Test
    fun `score below the floor is no match`() {
        assertEquals(
            MatchConfidence.NONE,
            MatchConfidenceGate.evaluate(score = 0.2, titleSimilarity = 0.3, artistSimilarity = 0.2, durationDiffSec = null),
        )
    }

    @Test
    fun `real scoring does not auto-accept another song by the same artist`() {
        val spotify = SpotifyMapper.precompute(title = "As It Was", artist = "Harry Styles", durationMs = 167_000)
        val other = SpotifyMapper.scoreBreakdown(spotify, "Satellite", "Harry Styles", 218)
        val confidence = MatchConfidenceGate.evaluate(other.total, other.titleSimilarity, other.artistSimilarity, other.durationDiffSec)
        assertNotEquals(MatchConfidence.CONFIDENT, confidence)

        val same = SpotifyMapper.scoreBreakdown(spotify, "As It Was", "Harry Styles", 167)
        assertEquals(
            MatchConfidence.CONFIDENT,
            MatchConfidenceGate.evaluate(same.total, same.titleSimilarity, same.artistSimilarity, same.durationDiffSec),
        )
    }

    @Test
    fun `breakdown total equals the combined match score`() {
        val spotify = SpotifyMapper.precompute(title = "Blinding Lights", artist = "The Weeknd", durationMs = 200_000)
        val breakdown = SpotifyMapper.scoreBreakdown(spotify, "Blinding Lights (Official Audio)", "The Weeknd", 203)
        val score = SpotifyMapper.matchScorePrecomputed(spotify, "Blinding Lights (Official Audio)", "The Weeknd", 203)
        assertEquals(score, breakdown.total, 1e-9)
        assertEquals(3, breakdown.durationDiffSec)
    }

    @Test
    fun `scoring is safe from many threads`() {
        val pool = Executors.newFixedThreadPool(8)
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        repeat(4_000) { i ->
            pool.execute {
                try {
                    val spotify = SpotifyMapper.precompute("Song $i", "Artist ${i % 37}", 180_000)
                    SpotifyMapper.scoreBreakdown(spotify, "Song ${i + 1}", "Artist ${i % 41}", 181)
                } catch (t: Throwable) {
                    errors += t
                }
            }
        }
        pool.shutdown()
        pool.awaitTermination(30, TimeUnit.SECONDS)
        assertEquals(emptyList<Throwable>(), errors.toList())
    }
}
