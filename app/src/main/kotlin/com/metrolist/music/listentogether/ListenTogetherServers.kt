/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import kotlinx.serialization.Serializable

@Serializable
data class ListenTogetherServer(
    val name: String,
    val url: String,
    val location: String,
    val operator: String
)

object ListenTogetherServers {
    val neuma =
        ListenTogetherServer(
            name = "Neuma",
            url = NeumaRoomServer.WEBSOCKET_URL,
            location = "Cloudflare",
            operator = "Neuma",
        )

    /** Metrolist's public server, kept as a selectable legacy option. */
    val metrolistLegacy =
        ListenTogetherServer(
            name = "The Meowery (Metrolist)",
            url = "wss://metroserverx.meowery.eu/ws",
            location = "Poland",
            operator = "Nyx",
        )

    val servers: List<ListenTogetherServer> = listOf(neuma, metrolistLegacy)

    val defaultServerUrl: String
        get() = neuma.url

    fun findByUrl(url: String): ListenTogetherServer? = servers.firstOrNull { it.url == url }
}
