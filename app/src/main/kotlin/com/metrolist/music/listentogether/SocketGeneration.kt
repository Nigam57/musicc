/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.atomic.AtomicInteger

/**
 * Identifies the socket the client currently cares about. Every new socket takes a fresh
 * generation and closing one on purpose invalidates it, so callbacks that OkHttp delivers later
 * for an older socket (e.g. its onClosed after a forced reconnect) can be recognised and dropped.
 */
internal class SocketGeneration {
    private val current = AtomicInteger(0)

    fun next(): Int = current.incrementAndGet()

    fun invalidate() {
        current.incrementAndGet()
    }

    fun isCurrent(generation: Int): Boolean = current.get() == generation
}

/** Forwards OkHttp callbacks to [delegate] only while [generation] is still the current socket. */
internal class GenerationGuardedListener(
    private val generations: SocketGeneration,
    private val generation: Int,
    private val delegate: WebSocketListener,
) : WebSocketListener() {
    override fun onOpen(
        webSocket: WebSocket,
        response: Response,
    ) {
        if (generations.isCurrent(generation)) delegate.onOpen(webSocket, response)
    }

    override fun onMessage(
        webSocket: WebSocket,
        bytes: ByteString,
    ) {
        if (generations.isCurrent(generation)) delegate.onMessage(webSocket, bytes)
    }

    override fun onMessage(
        webSocket: WebSocket,
        text: String,
    ) {
        if (generations.isCurrent(generation)) delegate.onMessage(webSocket, text)
    }

    override fun onClosing(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) {
        if (generations.isCurrent(generation)) {
            delegate.onClosing(webSocket, code, reason)
        } else {
            webSocket.close(NORMAL_CLOSURE, null)
        }
    }

    override fun onClosed(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) {
        if (generations.isCurrent(generation)) delegate.onClosed(webSocket, code, reason)
    }

    override fun onFailure(
        webSocket: WebSocket,
        t: Throwable,
        response: Response?,
    ) {
        if (generations.isCurrent(generation)) delegate.onFailure(webSocket, t, response)
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
    }
}
