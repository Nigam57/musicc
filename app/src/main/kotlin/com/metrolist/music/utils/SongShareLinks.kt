/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import com.metrolist.music.constants.SongShareLinkKey

enum class SongShareLink { YOUTUBE_MUSIC, SONG_LINK }

private const val YOUTUBE_MUSIC_WATCH_URL = "https://music.youtube.com/watch?v="
private const val SONG_LINK_URL = "https://song.link/y/"

/**
 * Builds the link used when sharing or copying a song in the format chosen in settings.
 * song.link cannot represent podcast episodes, so those always use YouTube Music.
 */
fun songShareUrl(
    videoId: String,
    useSongLink: Boolean,
    isEpisode: Boolean = false,
): String = if (useSongLink && !isEpisode) SONG_LINK_URL + videoId else YOUTUBE_MUSIC_WATCH_URL + videoId

fun Context.songShareUrl(
    videoId: String,
    isEpisode: Boolean = false,
): String =
    songShareUrl(
        videoId = videoId,
        useSongLink = dataStore[SongShareLinkKey] == SongShareLink.SONG_LINK.name,
        isEpisode = isEpisode,
    )
