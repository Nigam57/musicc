/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.net.Uri

/**
 * Builds navigation routes from ids found in external links. Ids are encoded as a single path
 * segment so characters such as '/' or '?' cannot change which destination is matched;
 * Navigation decodes path arguments once, so screens still receive the original id.
 */
object DeepLinkRoutes {
    private const val MAX_ID_LENGTH = 256

    fun album(browseId: String?): String? = encodeId(browseId)?.let { "album/$it" }

    fun artist(artistId: String?): String? = encodeId(artistId)?.let { "artist/$it" }

    fun onlinePlaylist(playlistId: String?): String? = encodeId(playlistId)?.let { "online_playlist/$it" }

    /** Returns [id] encoded as a route path segment, or null if it is blank or implausibly long. */
    fun encodeId(id: String?): String? {
        val trimmed = id?.trim()
        if (trimmed.isNullOrEmpty() || trimmed.length > MAX_ID_LENGTH) return null
        return Uri.encode(trimmed)
    }
}
