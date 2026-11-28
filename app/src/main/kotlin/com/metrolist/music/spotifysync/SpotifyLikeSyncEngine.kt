/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.spotifysync

import android.content.Context
import com.metrolist.music.constants.SpotifySpDcKey
import com.metrolist.music.constants.SpotifySyncLikesKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.SpotifyMatchEntity
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.SpotifyYouTubeMapper
import com.metrolist.music.playback.SpotifyYouTubeMapper.SyncSearchResult
import com.metrolist.music.utils.LikedSyncService
import com.metrolist.music.utils.LikedSyncStore
import com.metrolist.music.utils.SpotifyHashSync
import com.metrolist.music.utils.SpotifyTokenManager
import com.metrolist.music.utils.dataStore
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifySavedTrack
import com.metrolist.spotify.models.SpotifyTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/** Live progress of a sync run, published through WorkManager. */
data class SyncProgress(
    val phase: Phase,
    val done: Int,
    val total: Int,
    val matched: Int = 0,
    val needsReview: Int = 0,
    val notFound: Int = 0,
    val failed: Int = 0,
) {
    enum class Phase { FETCHING, MATCHING, SAVING }
}

/**
 * Pulls the user's Spotify liked songs into the local library.
 *
 * - **Resumable**: fetched pages and per-track results are checkpointed to files as the run goes,
 *   and likes are written in batches, so an interrupted run continues where it stopped.
 * - **Incremental**: after a complete sync, only tracks not in the last snapshot are matched, and
 *   paging stops early once no further changes are possible (with a full fetch every 7 days).
 * - **Polite and fast**: cache hits are resolved from one batched query; YouTube searches run
 *   five at a time, at most eight per second, and back off when throttled.
 * - **Safe**: only confident matches are liked; borderline ones go to the review list. Local likes
 *   are removed only after a complete fetch ([SyncPlanning.isFetchComplete]).
 */
class SpotifyLikeSyncEngine(
    private val context: Context,
    private val database: MusicDatabase,
    private val store: SpotifySyncStore = SpotifySyncStore.forContext(context),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    sealed interface Outcome {
        data class Finished(val result: SyncResult) : Outcome

        /** The Spotify session is gone; the user has to sign in again. */
        data object AuthRequired : Outcome

        /** A transient failure (network, rate limit, hash rotation); the checkpoint is kept. */
        data class Retry(val cause: Throwable) : Outcome

        /** Like sync is switched off. */
        data object Disabled : Outcome
    }

    private class AuthExpiredException : Exception("Spotify session expired")

    private class TransientSyncException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private val mapper = SpotifyYouTubeMapper(database)
    private val limiter = AdaptiveRateLimiter(maxConcurrency = MAX_CONCURRENT_SEARCHES, maxPerSecond = MAX_SEARCHES_PER_SECOND)

    suspend fun run(onProgress: suspend (SyncProgress) -> Unit): Outcome = withContext(Dispatchers.IO) {
        if (context.dataStore.data.first()[SpotifySyncLikesKey] != true) return@withContext Outcome.Disabled
        if (!SpotifyTokenManager.ensureAuthenticated()) {
            return@withContext if (sessionGone()) authRequired() else Outcome.Retry(TransientSyncException("Spotify token refresh failed"))
        }

        try {
            val checkpoint = loadOrStartCheckpoint()
            val snapshot = store.readSnapshot()
            val fetched = if (checkpoint.fetchDone) checkpoint else fetchLibrary(checkpoint, snapshot, onProgress)
            val result = matchAndApply(fetched, snapshot, onProgress)
            store.clearRun()
            store.writeLastResult(result)
            Outcome.Finished(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AuthExpiredException) {
            authRequired()
        } catch (e: Exception) {
            Timber.w(e, "Spotify library sync interrupted; checkpoint kept for resume")
            Outcome.Retry(e)
        }
    }

    /** True when the stored Spotify session can no longer be refreshed, as opposed to a network failure. */
    private suspend fun sessionGone(): Boolean =
        SpotifyTokenManager.needsReLogin.value ||
            context.dataStore.data.first()[SpotifySpDcKey].isNullOrEmpty()

    private fun authRequired(): Outcome {
        store.writeLastResult(SyncResult(status = SyncStatus.AUTH_REQUIRED, finishedAt = clock()))
        return Outcome.AuthRequired
    }

    private fun loadOrStartCheckpoint(): SyncCheckpoint {
        val now = clock()
        store.readCheckpoint()?.takeIf { now - it.startedAt in 0..CHECKPOINT_MAX_AGE_MS }?.let {
            Timber.d("Resuming Spotify sync ${it.runId} at offset ${it.nextOffset} (fetchDone=${it.fetchDone})")
            return it
        }
        store.clearRun()
        return SyncCheckpoint(runId = UUID.randomUUID().toString(), startedAt = now).also(store::writeCheckpoint)
    }

    // ── Fetch ────────────────────────────────────────────────────────────

    private suspend fun fetchLibrary(
        start: SyncCheckpoint,
        snapshot: LibrarySnapshot?,
        onProgress: suspend (SyncProgress) -> Unit,
    ): SyncCheckpoint {
        val incremental = SyncPlanning.incrementalAllowed(snapshot != null, snapshot?.lastFullFetchAt ?: 0L, clock())
        val snapshotIds = snapshot?.mapping?.keys.orEmpty()
        val fetchedIds = if (start.nextOffset > 0) store.readRemoteTracks().mapTo(mutableListOf()) { it.id } else mutableListOf()
        var checkpoint = start

        while (true) {
            val offset = checkpoint.nextOffset
            val page = fetchPage(offset)
            val total = page.total
            val expected = min(PAGE_SIZE, max(0, total - offset))
            val tracks = page.items.map { it.track }.filter { it.id.isNotBlank() && !it.isLocal }
            // Items the parser dropped, a missing total, or a total that changed between pages
            // (which shifts offsets) could each make present tracks look removed, so any of them
            // makes the fetch partial.
            val gap = page.items.size < expected ||
                (total == 0 && page.items.isNotEmpty()) ||
                (checkpoint.total >= 0 && total != checkpoint.total)
            store.appendRemoteTracks(tracks)
            fetchedIds += tracks.map { it.id }

            val nextOffset = offset + PAGE_SIZE
            val reachedEnd = nextOffset >= total || page.items.isEmpty()
            val inferred = incremental && !reachedEnd &&
                SyncPlanning.canStopPagingEarly(snapshotIds, fetchedIds, tracks.map { it.id }, total)
            checkpoint = checkpoint.copy(
                nextOffset = nextOffset,
                total = total,
                hadGaps = checkpoint.hadGaps || gap,
                reachedEnd = reachedEnd,
                inferredNoRemovals = inferred,
                fetchDone = reachedEnd || inferred,
            )
            store.writeCheckpoint(checkpoint)
            onProgress(SyncProgress(SyncProgress.Phase.FETCHING, done = min(nextOffset, total), total = total))
            if (checkpoint.fetchDone) return checkpoint
        }
    }

    private suspend fun fetchPage(offset: Int): SpotifyPaging<SpotifySavedTrack> {
        var authRefreshed = false
        var hashRefreshed = false
        var lastError: Throwable? = null
        for (attempt in 0 until MAX_PAGE_ATTEMPTS) {
            val result = Spotify.likedSongs(limit = PAGE_SIZE, offset = offset)
            result.onSuccess { return it }
            val error = result.exceptionOrNull() ?: continue
            if (error is CancellationException) throw error
            lastError = error
            val status = (error as? Spotify.SpotifyException)?.statusCode
            when (status) {
                401 -> {
                    if (authRefreshed) throw AuthExpiredException()
                    authRefreshed = true
                    if (!SpotifyTokenManager.ensureAuthenticated(force = true)) {
                        if (sessionGone()) throw AuthExpiredException()
                        throw TransientSyncException("Spotify token refresh failed", error)
                    }
                }
                412 -> {
                    if (hashRefreshed) throw TransientSyncException("Spotify rejected the query hash", error)
                    SpotifyHashSync(context).forceRefresh()
                    hashRefreshed = true
                }
                429 -> {
                    val retryAfterMs = (error as Spotify.SpotifyException).retryAfterSec * 1000
                    delay(max(retryAfterMs, backoffDelayMs(attempt, PAGE_BACKOFF_BASE_MS, PAGE_BACKOFF_MAX_MS)))
                }
                else -> delay(backoffDelayMs(attempt, PAGE_BACKOFF_BASE_MS, PAGE_BACKOFF_MAX_MS))
            }
        }
        throw TransientSyncException("Failed to fetch Spotify likes at offset $offset", lastError)
    }

    // ── Match and apply ──────────────────────────────────────────────────

    private class PendingLike(val position: Int, val metadata: MediaMetadata)

    private suspend fun matchAndApply(
        checkpoint: SyncCheckpoint,
        snapshot: LibrarySnapshot?,
        onProgress: suspend (SyncProgress) -> Unit,
    ): SyncResult {
        val remote = store.readRemoteTracks().distinctBy { it.id }
        val snapshotMapping = snapshot?.mapping.orEmpty()
        val now = clock()
        val resolved = store.readResolved()
        val notFound = store.readNotFound()
        val skipped = store.readSkipped()
        val inReview = store.readReview().mapTo(HashSet()) { it.spotifyId }

        val matched = AtomicInteger()
        val review = AtomicInteger()
        val missing = AtomicInteger()
        val failed = AtomicInteger()
        val done = AtomicInteger()

        // Classify without any network: already handled this run, unchanged since the last
        // snapshot, skipped or awaiting review, or recently not found.
        val toMatch = mutableListOf<IndexedValue<SpotifyTrack>>()
        remote.forEachIndexed { index, track ->
            val previous = resolved[track.id] ?: snapshotMapping[track.id]
            when {
                !previous.isNullOrEmpty() -> matched.incrementAndGet()
                track.id in resolved -> countUnmatched(track.id, inReview, review, missing)
                track.id in skipped -> missing.incrementAndGet()
                track.id in inReview -> review.incrementAndGet()
                notFound[track.id]?.let { SyncPlanning.isNotFoundFresh(it, now) } == true -> missing.incrementAndGet()
                else -> {
                    toMatch += IndexedValue(index, track)
                    return@forEachIndexed
                }
            }
            done.incrementAndGet()
        }
        Timber.d("Spotify sync: ${remote.size} fetched, ${toMatch.size} to match")

        val writer = BatchWriter(checkpoint.startedAt)
        var lastProgressAt = 0L
        suspend fun report(force: Boolean = false) {
            val at = clock()
            if (!force && at - lastProgressAt < PROGRESS_INTERVAL_MS) return
            lastProgressAt = at
            onProgress(
                SyncProgress(
                    SyncProgress.Phase.MATCHING,
                    done = done.get(),
                    total = remote.size,
                    matched = matched.get(),
                    needsReview = review.get(),
                    notFound = missing.get(),
                    failed = failed.get(),
                ),
            )
        }

        suspend fun record(position: Int, track: SpotifyTrack, outcome: SyncSearchResult) {
            when (outcome) {
                is SyncSearchResult.Found -> if (outcome.confidence == MatchConfidence.CONFIDENT) {
                    matched.incrementAndGet()
                    writer.like(track.id, PendingLike(position, outcome.metadata))
                } else {
                    review.incrementAndGet()
                    writer.review(track, outcome)
                }
                SyncSearchResult.NotFound -> {
                    missing.incrementAndGet()
                    writer.notFound(track.id, clock())
                }
                is SyncSearchResult.Failed -> failed.incrementAndGet()
            }
            done.incrementAndGet()
            if (writer.shouldFlush()) writer.flush()
            report()
        }

        try {
            // Cache hits: one batched query instead of one lookup per track.
            val cached = toMatch.map { it.value.id }.chunked(SQL_CHUNK)
                .flatMap { database.getSpotifyMatchesBySpotifyIds(it) }
                .associateBy { it.spotifyId }
            val needSearch = mutableListOf<IndexedValue<SpotifyTrack>>()
            for (item in toMatch) {
                val entity = cached[item.value.id]
                if (entity == null) {
                    needSearch += item
                } else {
                    record(item.index, item.value, cachedResult(item.value, entity))
                }
            }

            searchAll(needSearch) { position, track, outcome -> record(position, track, outcome) }
        } finally {
            withContext(NonCancellable) { writer.flush() }
        }
        report(force = true)

        onProgress(SyncProgress(SyncProgress.Phase.SAVING, done = remote.size, total = remote.size))
        return finish(checkpoint, remote, snapshot, failed.get())
    }

    private fun countUnmatched(id: String, inReview: Set<String>, review: AtomicInteger, missing: AtomicInteger) {
        if (id in inReview) review.incrementAndGet() else missing.incrementAndGet()
    }

    private fun cachedResult(track: SpotifyTrack, entity: SpotifyMatchEntity): SyncSearchResult {
        val confidence = mapper.evaluateCached(track, entity)
        if (confidence == MatchConfidence.NONE) return SyncSearchResult.NotFound
        return SyncSearchResult.Found(
            metadata = mapper.metadataFor(track, entity.youtubeId, entity.title, entity.artist),
            confidence = confidence,
            youtubeTitle = entity.title,
            youtubeArtist = entity.artist,
            score = entity.matchScore,
        )
    }

    /**
     * Runs YouTube searches through [limiter], retrying transient failures with backoff. Aborts
     * the run (to be retried by WorkManager) after many consecutive failures, which usually means
     * the network is gone.
     */
    private suspend fun searchAll(
        items: List<IndexedValue<SpotifyTrack>>,
        onResult: suspend (Int, SpotifyTrack, SyncSearchResult) -> Unit,
    ) {
        if (items.isEmpty()) return
        val queue = Channel<IndexedValue<SpotifyTrack>>(Channel.UNLIMITED)
        items.forEach { queue.trySend(it) }
        queue.close()
        val consecutiveFailures = AtomicInteger()
        val resultLock = Mutex()

        coroutineScope {
            repeat(MAX_CONCURRENT_SEARCHES) {
                launch {
                    for (item in queue) {
                        val outcome = searchWithRetry(item.value)
                        if (outcome is SyncSearchResult.Failed) {
                            if (consecutiveFailures.incrementAndGet() >= MAX_CONSECUTIVE_FAILURES) {
                                throw TransientSyncException("YouTube search keeps failing", outcome.cause)
                            }
                        } else {
                            consecutiveFailures.set(0)
                        }
                        resultLock.withLock { onResult(item.index, item.value, outcome) }
                    }
                }
            }
        }
    }

    private suspend fun searchWithRetry(track: SpotifyTrack): SyncSearchResult {
        var outcome: SyncSearchResult = SyncSearchResult.NotFound
        for (attempt in 0 until MAX_SEARCH_ATTEMPTS) {
            limiter.acquire()
            outcome = try {
                mapper.searchForSync(track)
            } catch (e: CancellationException) {
                limiter.release(RequestOutcome.ERROR)
                throw e
            } catch (e: Exception) {
                SyncSearchResult.Failed(throttled = false, cause = e)
            }
            val failure = outcome as? SyncSearchResult.Failed
            limiter.release(
                when {
                    failure == null -> RequestOutcome.SUCCESS
                    failure.throttled -> RequestOutcome.THROTTLED
                    else -> RequestOutcome.ERROR
                },
            )
            if (failure == null) return outcome
            delay(backoffDelayMs(attempt, SEARCH_BACKOFF_BASE_MS, SEARCH_BACKOFF_MAX_MS))
        }
        Timber.w((outcome as? SyncSearchResult.Failed)?.cause, "Giving up on ${track.id} for this run")
        return outcome
    }

    /** Buffers per-track results and writes them in one transaction plus one append per file. */
    private inner class BatchWriter(private val runStartedAt: Long) {
        private val likes = LinkedHashMap<String, PendingLike>()
        private val reviews = mutableListOf<ReviewEntry>()
        private val notFound = HashMap<String, Long>()
        private val processed = LinkedHashMap<String, String>()
        private var lastFlushAt = clock()

        fun like(spotifyId: String, like: PendingLike) {
            likes[spotifyId] = like
            processed[spotifyId] = like.metadata.id
        }

        fun review(track: SpotifyTrack, found: SyncSearchResult.Found) {
            reviews += ReviewEntry(
                spotifyId = track.id,
                title = track.name,
                artist = track.artists.joinToString(", ") { it.name },
                albumId = track.album?.id,
                albumName = track.album?.name,
                durationMs = track.durationMs,
                explicit = track.explicit,
                thumbnailUrl = found.metadata.thumbnailUrl,
                isrc = track.isrc,
                candidateYoutubeId = found.metadata.id,
                candidateTitle = found.youtubeTitle,
                candidateArtist = found.youtubeArtist,
                score = found.score,
            )
            processed[track.id] = ""
        }

        fun notFound(spotifyId: String, at: Long) {
            notFound[spotifyId] = at
            processed[spotifyId] = ""
        }

        fun shouldFlush() = processed.size >= FLUSH_SIZE || clock() - lastFlushAt >= FLUSH_INTERVAL_MS

        suspend fun flush() {
            lastFlushAt = clock()
            if (processed.isEmpty()) return
            applyLikes(likes.values.toList(), runStartedAt)
            store.addReview(reviews.toList())
            store.putNotFound(notFound.toMap())
            // Recorded last: a track counts as processed only once its effects are persisted.
            store.appendResolved(processed.toMap())
            likes.clear()
            reviews.clear()
            notFound.clear()
            processed.clear()
        }
    }

    private suspend fun applyLikes(batch: List<PendingLike>, runStartedAt: Long) {
        if (batch.isEmpty()) return
        val unique = batch.distinctBy { it.metadata.id }
        val existing = database.getSongsByIds(unique.map { it.metadata.id }).associateBy { it.id }
        val newlyLiked = mutableListOf<String>()
        database.withTransaction {
            unique.forEach { like ->
                // Spotify order is newest first; spacing by position keeps that order locally.
                val likedAt = LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(runStartedAt - like.position * 1000L),
                    ZoneId.systemDefault(),
                )
                try {
                    val song = existing[like.metadata.id]
                    if (song == null) {
                        insert(like.metadata) { it.copy(liked = true, likedDate = likedAt) }
                        newlyLiked += like.metadata.id
                    } else if (!song.song.liked) {
                        update(song.song.copy(liked = true, likedDate = likedAt))
                        newlyLiked += like.metadata.id
                    }
                } catch (e: Exception) {
                    Timber.e(e, "Failed to apply Spotify like for ${like.metadata.id}")
                }
            }
        }
        store.addSyncLiked(newlyLiked)
    }

    // ── Finish ───────────────────────────────────────────────────────────

    private suspend fun finish(
        checkpoint: SyncCheckpoint,
        remote: List<SpotifyTrack>,
        snapshot: LibrarySnapshot?,
        failed: Int,
    ): SyncResult {
        // Re-read: review confirmations during the run update the stored snapshot.
        val previousMapping = (store.readSnapshot() ?: snapshot)?.mapping.orEmpty()
        val resolved = store.readResolved()
        val currentIds = LinkedHashSet<String>(remote.map { it.id })
        // An early stop means nothing was removed: the unfetched rest is the previous snapshot.
        if (checkpoint.inferredNoRemovals) currentIds += previousMapping.keys
        val complete = SyncPlanning.isFetchComplete(checkpoint.reachedEnd, checkpoint.hadGaps, checkpoint.inferredNoRemovals)

        val mapping = LinkedHashMap<String, String>()
        currentIds.forEach { id ->
            mapping[id] = resolved[id]?.takeIf { it.isNotEmpty() } ?: previousMapping[id].orEmpty()
        }

        val cachedMatches = currentIds.toList().chunked(SQL_CHUNK)
            .flatMap { database.getSpotifyMatchesBySpotifyIds(it) }
        val stillLiked = mapping.values.filterTo(HashSet()) { it.isNotEmpty() } + cachedMatches.map { it.youtubeId }
        val likedThroughSync = mapping.values.filterTo(HashSet()) { it.isNotEmpty() }
        val previousReported = LikedSyncStore.read(context, LikedSyncService.SPOTIFY)
        val toUnlike = SyncPlanning.unlikes(previousReported, stillLiked, complete)

        if (toUnlike.isNotEmpty()) {
            val songs = database.getSongsByIds(toUnlike.toList())
            database.withTransaction {
                songs.filter { it.song.liked }.forEach { song ->
                    try {
                        update(song.song.copy(liked = false, likedDate = null))
                    } catch (e: Exception) {
                        Timber.e(e, "Failed to unlike ${song.id} after Spotify removal")
                    }
                }
            }
            store.removeSyncLiked(toUnlike)
            Timber.d("Spotify sync: unliked ${toUnlike.size} songs removed on Spotify")
        }

        if (complete) {
            LikedSyncStore.write(
                context,
                LikedSyncService.SPOTIFY,
                SyncPlanning.reportedLiked(likedThroughSync, previousReported, stillLiked),
            )
            val fullFetchAt = if (checkpoint.inferredNoRemovals) snapshot?.lastFullFetchAt ?: checkpoint.startedAt else checkpoint.startedAt
            store.writeSnapshot(LibrarySnapshot(mapping, fullFetchAt))
            store.retainReview(currentIds)
            store.retainNotFound(currentIds)
            store.retainSkipped(currentIds)
        }

        // Keep matches of still-liked tracks from age-based eviction.
        val now = clock()
        cachedMatches.map { it.spotifyId }.chunked(SQL_CHUNK).forEach { database.touchSpotifyMatches(it, now) }

        val notFound = store.readNotFound()
        val reviewCount = store.readReview().count { it.spotifyId in currentIds }
        val matchedCount = mapping.values.count { it.isNotEmpty() }
        return SyncResult(
            status = if (complete && failed == 0) SyncStatus.COMPLETED else SyncStatus.PARTIAL,
            finishedAt = now,
            total = currentIds.size,
            matched = matchedCount,
            needsReview = reviewCount,
            notFound = currentIds.count { it in notFound },
            failed = failed,
        )
    }

    private companion object {
        const val PAGE_SIZE = 50
        const val MAX_PAGE_ATTEMPTS = 5
        const val PAGE_BACKOFF_BASE_MS = 1_000L
        const val PAGE_BACKOFF_MAX_MS = 30_000L

        const val MAX_CONCURRENT_SEARCHES = 5
        const val MAX_SEARCHES_PER_SECOND = 8.0
        const val MAX_SEARCH_ATTEMPTS = 4
        const val SEARCH_BACKOFF_BASE_MS = 1_000L
        const val SEARCH_BACKOFF_MAX_MS = 20_000L
        const val MAX_CONSECUTIVE_FAILURES = 25

        const val FLUSH_SIZE = 100
        const val FLUSH_INTERVAL_MS = 5_000L
        const val PROGRESS_INTERVAL_MS = 500L
        const val SQL_CHUNK = 500

        /** A checkpoint older than this is discarded; the library may have changed a lot. */
        const val CHECKPOINT_MAX_AGE_MS = 24L * 60 * 60 * 1000
    }
}
