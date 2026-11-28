/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

object RoomCodes {
    /** Neuma room codes: no 0/O/1/I/L so they survive being read aloud or typed by hand. */
    const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    const val LENGTH = 6

    /** Rooms on Metrolist's legacy server use 8 alphanumeric characters. */
    const val LEGACY_LENGTH = 8

    /** Returns the canonical upper-case code, or null if [raw] is not a plausible room code. */
    fun normalize(raw: String?): String? {
        val code = raw?.trim()?.uppercase() ?: return null
        return when (code.length) {
            LENGTH -> code.takeIf { it.all(ALPHABET::contains) }
            LEGACY_LENGTH -> code.takeIf { it.all { char -> char in 'A'..'Z' || char in '0'..'9' } }
            else -> null
        }
    }

    fun isValid(raw: String?): Boolean = normalize(raw) != null
}

object ListenTogetherLinks {
    private const val LISTEN_PATH = "/listen"
    private const val CODE_PARAMETER = "code"
    private val legacyHosts = setOf("metrolist.cc", "metrolist.meowery.eu")

    fun inviteUrl(roomCode: String): String = "https://${NeumaRoomServer.HOST}$LISTEN_PATH?$CODE_PARAMETER=${roomCode.uppercase()}"

    /**
     * Extracts the room code from a Listen Together invite link, or returns null when [link] is not
     * one. Accepted: `https://<neuma host>/listen?code=`, `neuma://listen?code=` and the legacy
     * `metrolist.cc` / `metrolist.meowery.eu` `/listen?code=` links.
     */
    fun parseInviteCode(link: String?): String? {
        val uri =
            try {
                URI(link?.trim() ?: return null)
            } catch (_: URISyntaxException) {
                return null
            }
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        val isInvite =
            when (scheme) {
                NeumaRoomServer.INVITE_SCHEME -> host == "listen"
                "https", "http" -> (host == NeumaRoomServer.HOST || host in legacyHosts) && uri.path.trimEnd('/') == LISTEN_PATH
                else -> false
            }
        if (!isInvite) return null
        return RoomCodes.normalize(queryParameter(uri.rawQuery, CODE_PARAMETER))
    }

    private fun queryParameter(
        rawQuery: String?,
        name: String,
    ): String? =
        rawQuery
            ?.split('&')
            ?.firstNotNullOfOrNull { pair ->
                val separator = pair.indexOf('=')
                if (separator <= 0 || pair.substring(0, separator) != name) return@firstNotNullOfOrNull null
                runCatching { URLDecoder.decode(pair.substring(separator + 1), Charsets.UTF_8.name()) }.getOrNull()
            }
}

/** Appends the room routing query (`create=1` / `room=CODE`) the Neuma Worker expects; legacy servers ignore it. */
internal fun socketUrlFor(
    baseUrl: String,
    roomCode: String?,
): String {
    val separator = if ('?' in baseUrl) '&' else '?'
    val query = if (roomCode == null) "create=1" else "room=$roomCode"
    return "${baseUrl.trim()}$separator$query"
}
