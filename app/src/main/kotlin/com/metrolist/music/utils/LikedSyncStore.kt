package com.metrolist.music.utils

import android.content.Context
import java.io.File

enum class LikedSyncService(val fileName: String) {
    YOUTUBE("youtube_liked_ids.txt"),
    SPOTIFY("spotify_liked_ids.txt"),
}

/**
 * Decides which local likes a service sync may remove.
 *
 * A like is removed only when the service itself previously reported it as liked and no longer
 * does (the user unliked it there). Songs merely absent from the service's list are kept, since
 * they may be liked locally or through another service. Nothing is removed on the first sync
 * ([previous] == null) or when the fetch was incomplete.
 */
internal fun likesToRemove(
    previous: Set<String>?,
    current: Set<String>,
    complete: Boolean,
): Set<String> = if (previous == null || !complete) emptySet() else previous - current

/** Persists, per service, the song IDs it reported as liked at its last complete sync. */
object LikedSyncStore {
    private fun file(context: Context, service: LikedSyncService) =
        File(File(context.filesDir, "sync"), service.fileName)

    /** Returns null when no complete sync has been recorded (or the file is unreadable). */
    fun read(context: Context, service: LikedSyncService): Set<String>? = try {
        file(context, service).takeIf { it.isFile }?.useLines { lines ->
            lines.filter { it.isNotEmpty() }.toSet()
        }
    } catch (e: Exception) {
        null
    }

    fun write(context: Context, service: LikedSyncService, ids: Set<String>) {
        try {
            val target = file(context, service)
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, "${service.fileName}.tmp")
            temp.writeText(ids.joinToString("\n"))
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) temp.delete()
            }
        } catch (e: Exception) {
            timber.log.Timber.w(e, "Failed to persist liked-songs snapshot for $service")
        }
    }

    fun clear(context: Context, service: LikedSyncService) {
        file(context, service).delete()
    }
}
