/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.spotifysync

/** How much the library sync trusts an automatic Spotify→YouTube match. */
enum class MatchConfidence {
    /** Liked automatically. */
    CONFIDENT,

    /** Plausible but uncertain: not liked until the user confirms it. */
    REVIEW,

    /** Too weak to be the same song: treated as not found. */
    NONE,
}

/**
 * Acceptance gates for automatic matches during library sync.
 *
 * The combined score weights title 0.45, artist 0.35 and duration 0.20, so a different song by
 * the same artist with a similar length still scores about 0.55. These gates look at each signal
 * separately so such a candidate is never liked without the user confirming it.
 */
object MatchConfidenceGate {
    /** Below this combined score the best candidate is not considered at all (matches the mapper). */
    const val MIN_SCORE = 0.35

    /** Combined score needed for an automatic like. */
    const val CONFIDENT_SCORE = 0.6

    /** Title similarity needed for an automatic like. */
    const val CONFIDENT_TITLE = 0.6

    /** Artist similarity needed for an automatic like. */
    const val CONFIDENT_ARTIST = 0.4

    /** Largest duration difference, in seconds, accepted for an automatic like. */
    const val CONFIDENT_DURATION_DIFF_SEC = 10

    /**
     * @param durationDiffSec absolute duration difference, or null when unknown (cached matches
     * store no duration). Unknown durations do not block a confident match on their own.
     */
    fun evaluate(
        score: Double,
        titleSimilarity: Double,
        artistSimilarity: Double,
        durationDiffSec: Int?,
    ): MatchConfidence {
        if (score < MIN_SCORE) return MatchConfidence.NONE
        val durationOk = durationDiffSec == null || durationDiffSec <= CONFIDENT_DURATION_DIFF_SEC
        val confident = score >= CONFIDENT_SCORE &&
            titleSimilarity >= CONFIDENT_TITLE &&
            artistSimilarity >= CONFIDENT_ARTIST &&
            durationOk
        return if (confident) MatchConfidence.CONFIDENT else MatchConfidence.REVIEW
    }
}
