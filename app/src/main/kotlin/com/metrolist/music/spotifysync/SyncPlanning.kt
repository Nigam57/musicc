/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.spotifysync

import com.metrolist.music.utils.likesToRemove

/** Difference between the last complete sync's Spotify IDs and the IDs fetched now. */
data class LibraryDiff(
    /** IDs liked on Spotify since the last complete sync, in Spotify order (newest first). */
    val added: List<String>,
    /** IDs that were liked at the last complete sync and are not any more. */
    val removed: Set<String>,
    /** IDs present in both, which need no matching. */
    val unchanged: Set<String>,
)

/**
 * Pure decisions of the Spotify library sync, kept free of I/O so they can be unit tested.
 */
object SyncPlanning {

    /** Days after which a full fetch is forced even if the early-stop heuristic would allow skipping it. */
    const val FULL_FETCH_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

    /** How long a "not found on YouTube" result is trusted before the track is searched again. */
    const val NOT_FOUND_RETRY_MS = 30L * 24 * 60 * 60 * 1000

    fun diff(previous: Set<String>?, current: List<String>): LibraryDiff {
        val prev = previous.orEmpty()
        val currentSet = current.toSet()
        return LibraryDiff(
            added = current.filter { it !in prev }.distinct(),
            removed = prev - currentSet,
            unchanged = currentSet intersect prev,
        )
    }

    /**
     * Whether paging can stop before the end of the library.
     *
     * Spotify lists likes newest first, so new likes are always on the first pages. Once a whole
     * page consists of already-known tracks, no more additions can follow. If, in addition, the
     * known count plus the new tracks seen so far equals Spotify's total, nothing was removed
     * either, and the rest of the library is exactly the previous snapshot.
     */
    fun canStopPagingEarly(
        snapshotIds: Set<String>,
        fetchedIds: Collection<String>,
        lastPageIds: List<String>,
        total: Int,
    ): Boolean {
        if (snapshotIds.isEmpty() || lastPageIds.isEmpty()) return false
        if (lastPageIds.any { it !in snapshotIds }) return false
        val newCount = fetchedIds.toSet().count { it !in snapshotIds }
        return snapshotIds.size + newCount == total
    }

    /** Whether the early-stop heuristic may be used, or a full fetch is due. */
    fun incrementalAllowed(hasSnapshot: Boolean, lastFullFetchAt: Long, now: Long): Boolean =
        hasSnapshot && lastFullFetchAt > 0 && now - lastFullFetchAt < FULL_FETCH_INTERVAL_MS

    /**
     * Whether the fetched list is the complete library, so it may drive local unlikes.
     *
     * A page that parsed to fewer tracks than Spotify sent (unavailable or malformed items) leaves
     * a gap: the missing tracks would look removed, so such a fetch never counts as complete.
     */
    fun isFetchComplete(reachedEnd: Boolean, hadGaps: Boolean, inferredNoRemovals: Boolean): Boolean =
        inferredNoRemovals || (reachedEnd && !hadGaps)

    /**
     * Local YouTube IDs to unlike: only songs Spotify reported as liked at the last complete sync
     * that no current Spotify like maps to any more. Nothing is removed after a partial fetch or
     * when no complete sync was recorded (see [likesToRemove]).
     *
     * @param stillLiked every YouTube ID that any currently liked Spotify track maps to, with any
     * confidence, including tracks that failed to match this run but were mapped earlier.
     */
    fun unlikes(previousReported: Set<String>?, stillLiked: Set<String>, complete: Boolean): Set<String> =
        likesToRemove(previousReported, stillLiked, complete)

    /**
     * The YouTube IDs to record as "reported liked by Spotify" after a complete sync: songs liked
     * through this sync, plus previously recorded ones that a current Spotify like still maps to.
     */
    fun reportedLiked(
        likedThroughSync: Set<String>,
        previousReported: Set<String>?,
        stillLiked: Set<String>,
    ): Set<String> = likedThroughSync + (previousReported.orEmpty() intersect stillLiked)

    /** Whether a cached "not found" result is still fresh enough to skip searching again. */
    fun isNotFoundFresh(recordedAt: Long, now: Long): Boolean =
        recordedAt in 1..now && now - recordedAt < NOT_FOUND_RETRY_MS
}
