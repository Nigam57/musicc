/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

/**
 * Neuma's own Listen Together server (Cloudflare Worker `neuma-rooms`). [HOST] is the single
 * source of truth for the WebSocket endpoint, invite links and the App Link host in the manifest.
 */
object NeumaRoomServer {
    const val HOST = "neuma-rooms.neuma.workers.dev"
    const val WEBSOCKET_URL = "wss://$HOST/ws"
    const val INVITE_SCHEME = "neuma"
}
