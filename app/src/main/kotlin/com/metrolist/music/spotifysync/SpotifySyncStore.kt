/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.spotifysync

import android.content.Context
import com.metrolist.spotify.models.SpotifyTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File

/** Progress of an interrupted run, so the next attempt resumes instead of starting over. */
@Serializable
data class SyncCheckpoint(
    val runId: String,
    val startedAt: Long,
    val nextOffset: Int = 0,
    val total: Int = -1,
    val fetchDone: Boolean = false,
    val reachedEnd: Boolean = false,
    val hadGaps: Boolean = false,
    val inferredNoRemovals: Boolean = false,
)

/** A plausible but uncertain match the user has to confirm, change or skip. */
@Serializable
data class ReviewEntry(
    val spotifyId: String,
    val title: String,
    val artist: String,
    val albumId: String? = null,
    val albumName: String? = null,
    val durationMs: Int = 0,
    val explicit: Boolean = false,
    val thumbnailUrl: String? = null,
    val isrc: String? = null,
    val candidateYoutubeId: String? = null,
    val candidateTitle: String? = null,
    val candidateArtist: String? = null,
    val score: Double = 0.0,
)

enum class SyncStatus { COMPLETED, PARTIAL, AUTH_REQUIRED, FAILED }

@Serializable
data class SyncResult(
    val status: SyncStatus,
    val finishedAt: Long,
    val total: Int = 0,
    val matched: Int = 0,
    val needsReview: Int = 0,
    val notFound: Int = 0,
    val failed: Int = 0,
)

/** The Spotify→YouTube mapping recorded at the last complete sync. Empty values mean unmatched. */
data class LibrarySnapshot(
    val mapping: Map<String, String>,
    val lastFullFetchAt: Long,
)

/**
 * File-backed state of the Spotify library sync, kept outside Room so the database schema does
 * not change. All access goes through one process-wide lock; the sync worker and the review UI
 * can touch the same files concurrently.
 */
class SpotifySyncStore(private val dir: File) {

    private fun file(name: String) = File(dir, name)

    fun readCheckpoint(): SyncCheckpoint? = locked {
        readJson<SyncCheckpoint>(CHECKPOINT)
    }

    fun writeCheckpoint(checkpoint: SyncCheckpoint) = locked {
        writeAtomic(CHECKPOINT, json.encodeToString(SyncCheckpoint.serializer(), checkpoint))
    }

    /** Drops the checkpoint and the per-run files it refers to. */
    fun clearRun() = locked {
        listOf(CHECKPOINT, REMOTE, RESOLVED).forEach { file(it).delete() }
    }

    fun appendRemoteTracks(tracks: List<SpotifyTrack>) = locked {
        if (tracks.isEmpty()) return@locked
        append(REMOTE, tracks.joinToString(separator = "\n", postfix = "\n") {
            json.encodeToString(SpotifyTrack.serializer(), it)
        })
    }

    fun readRemoteTracks(): List<SpotifyTrack> = locked {
        readLines(REMOTE).mapNotNull { line ->
            runCatching { json.decodeFromString(SpotifyTrack.serializer(), line) }.getOrNull()
        }
    }

    /** Records tracks processed this run (YouTube ID, or "" when unmatched) for resume. */
    fun appendResolved(entries: Map<String, String>) = locked {
        if (entries.isEmpty()) return@locked
        append(RESOLVED, entries.entries.joinToString(separator = "\n", postfix = "\n") { "${it.key}\t${it.value}" })
    }

    fun readResolved(): Map<String, String> = locked { readTsv(RESOLVED) }

    fun readSnapshot(): LibrarySnapshot? = locked {
        val target = file(SNAPSHOT)
        if (!target.isFile) return@locked null
        try {
            var fullFetchAt = 0L
            val mapping = LinkedHashMap<String, String>()
            target.useLines { lines ->
                lines.forEach { line ->
                    when {
                        line.startsWith(SNAPSHOT_HEADER) -> fullFetchAt = line.removePrefix(SNAPSHOT_HEADER).toLongOrNull() ?: 0L
                        line.isNotEmpty() -> {
                            val tab = line.indexOf('\t')
                            if (tab > 0) mapping[line.substring(0, tab)] = line.substring(tab + 1) else mapping[line] = ""
                        }
                    }
                }
            }
            LibrarySnapshot(mapping, fullFetchAt)
        } catch (e: Exception) {
            Timber.w(e, "Unreadable Spotify sync snapshot")
            null
        }
    }

    fun writeSnapshot(snapshot: LibrarySnapshot) = locked {
        val body = buildString {
            append(SNAPSHOT_HEADER).append(snapshot.lastFullFetchAt).append('\n')
            snapshot.mapping.forEach { (spotifyId, youtubeId) -> append(spotifyId).append('\t').append(youtubeId).append('\n') }
        }
        writeAtomic(SNAPSHOT, body)
    }

    /** Sets the mapping of one track in the snapshot if the snapshot contains it. */
    fun updateSnapshotEntry(spotifyId: String, youtubeId: String) = locked {
        val current = readSnapshot() ?: return@locked
        if (spotifyId !in current.mapping) return@locked
        writeSnapshot(current.copy(mapping = current.mapping + (spotifyId to youtubeId)))
    }

    fun readNotFound(): Map<String, Long> = locked {
        readTsv(NOT_FOUND).mapNotNull { (id, at) -> at.toLongOrNull()?.let { id to it } }.toMap()
    }

    fun putNotFound(entries: Map<String, Long>) = locked {
        if (entries.isEmpty()) return@locked
        writeTsv(NOT_FOUND, (readNotFound() + entries).mapValues { it.value.toString() })
    }

    fun retainNotFound(spotifyIds: Set<String>) = locked {
        val current = readNotFound()
        val kept = current.filterKeys { it in spotifyIds }
        if (kept.size != current.size) writeTsv(NOT_FOUND, kept.mapValues { it.value.toString() })
    }

    fun readReview(): List<ReviewEntry> = locked { readJson<List<ReviewEntry>>(REVIEW).orEmpty() }

    fun addReview(entries: List<ReviewEntry>) = locked {
        if (entries.isEmpty()) return@locked
        val byId = LinkedHashMap<String, ReviewEntry>()
        readReview().forEach { byId[it.spotifyId] = it }
        entries.forEach { byId[it.spotifyId] = it }
        writeReview(byId.values.toList())
    }

    fun removeReview(spotifyId: String) = locked {
        val current = readReview()
        val kept = current.filterNot { it.spotifyId == spotifyId }
        if (kept.size != current.size) writeReview(kept)
    }

    fun retainReview(spotifyIds: Set<String>) = locked {
        val current = readReview()
        val kept = current.filter { it.spotifyId in spotifyIds }
        if (kept.size != current.size) writeReview(kept)
    }

    fun readSkipped(): Set<String> = locked { readLines(SKIPPED).toSet() }

    fun addSkipped(spotifyId: String) = locked { writeLines(SKIPPED, readSkipped() + spotifyId) }

    fun retainSkipped(spotifyIds: Set<String>) = locked {
        val current = readSkipped()
        val kept = current intersect spotifyIds
        if (kept.size != current.size) writeLines(SKIPPED, kept)
    }

    /** YouTube IDs this sync itself switched to liked (as opposed to likes the user made). */
    fun readSyncLiked(): Set<String> = locked { readLines(SYNC_LIKED).toSet() }

    fun addSyncLiked(youtubeIds: Collection<String>) = locked {
        if (youtubeIds.isEmpty()) return@locked
        append(SYNC_LIKED, youtubeIds.joinToString(separator = "\n", postfix = "\n"))
    }

    fun removeSyncLiked(youtubeIds: Collection<String>) = locked {
        if (youtubeIds.isEmpty()) return@locked
        val current = readSyncLiked()
        writeLines(SYNC_LIKED, current - youtubeIds.toSet())
    }

    fun readLastResult(): SyncResult? = locked { readJson<SyncResult>(LAST_RESULT) }

    fun writeLastResult(result: SyncResult) = locked {
        writeAtomic(LAST_RESULT, json.encodeToString(SyncResult.serializer(), result), notify = true)
    }

    /** Removes everything, e.g. when the user signs out of Spotify. */
    fun clearAll() = locked {
        dir.listFiles()?.forEach { it.delete() }
        version.value++
    }

    private fun writeReview(entries: List<ReviewEntry>) {
        writeAtomic(REVIEW, json.encodeToString(reviewListSerializer, entries), notify = true)
    }

    private inline fun <reified T> readJson(name: String): T? {
        val target = file(name)
        if (!target.isFile) return null
        return try {
            json.decodeFromString<T>(target.readText())
        } catch (e: Exception) {
            Timber.w(e, "Unreadable Spotify sync file $name")
            null
        }
    }

    private fun readLines(name: String): List<String> {
        val target = file(name)
        if (!target.isFile) return emptyList()
        return try {
            target.useLines { lines -> lines.filter { it.isNotEmpty() }.toList() }
        } catch (e: Exception) {
            Timber.w(e, "Unreadable Spotify sync file $name")
            emptyList()
        }
    }

    private fun readTsv(name: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        readLines(name).forEach { line ->
            val tab = line.indexOf('\t')
            if (tab > 0) result[line.substring(0, tab)] = line.substring(tab + 1)
        }
        return result
    }

    private fun writeTsv(name: String, entries: Map<String, String>) {
        writeAtomic(name, entries.entries.joinToString(separator = "\n") { "${it.key}\t${it.value}" })
    }

    private fun writeLines(name: String, lines: Collection<String>) {
        writeAtomic(name, lines.joinToString(separator = "\n"))
    }

    private fun append(name: String, text: String) {
        try {
            dir.mkdirs()
            file(name).appendText(text)
        } catch (e: Exception) {
            Timber.w(e, "Failed to append Spotify sync file $name")
        }
    }

    private fun writeAtomic(name: String, text: String, notify: Boolean = false) {
        try {
            dir.mkdirs()
            val target = file(name)
            val temp = File(dir, "$name.tmp")
            temp.writeText(text)
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) temp.delete()
            }
        } catch (e: Exception) {
            Timber.w(e, "Failed to write Spotify sync file $name")
        }
        if (notify) version.value++
    }

    private inline fun <T> locked(block: () -> T): T = synchronized(LOCK) { block() }

    companion object {
        private const val CHECKPOINT = "checkpoint.json"
        private const val REMOTE = "remote_tracks.jsonl"
        private const val RESOLVED = "resolved.tsv"
        private const val SNAPSHOT = "snapshot.tsv"
        private const val SNAPSHOT_HEADER = "#fullFetchAt="
        private const val NOT_FOUND = "not_found.tsv"
        private const val REVIEW = "review.json"
        private const val SKIPPED = "skipped.txt"
        private const val SYNC_LIKED = "sync_liked.txt"
        private const val LAST_RESULT = "last_result.json"

        private val LOCK = Any()
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        private val reviewListSerializer = kotlinx.serialization.builtins.ListSerializer(ReviewEntry.serializer())

        private val version = MutableStateFlow(0L)

        /** Increments whenever the review list or the last result changes, so the UI can reload them. */
        val changes: StateFlow<Long> = version.asStateFlow()

        @Volatile
        private var appContext: Context? = null

        fun directory(context: Context): File = File(context.filesDir, "spotify_sync")

        fun forContext(context: Context): SpotifySyncStore {
            attach(context)
            return SpotifySyncStore(directory(context))
        }

        /**
         * Remembers the application context for callers that only hold a database, such as the
         * rematch action in [com.metrolist.music.playback.SpotifyYouTubeMapper].
         */
        fun attach(context: Context) {
            if (appContext == null) appContext = context.applicationContext ?: context
        }

        fun attachedContextOrNull(): Context? = appContext
    }
}
