/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.listenbrainz

/** In-memory copy of the ListenBrainz settings, kept in sync with DataStore by MusicService. */
object ListenBrainzConfig {
    @Volatile
    var token: String = ""

    @Volatile
    var serverUrl: String = ""

    fun baseUrl(): String = ListenBrainz.normalizeBaseUrl(serverUrl) ?: ListenBrainz.DEFAULT_BASE_URL
}
