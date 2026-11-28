package com.metrolist.music.listentogether

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SocketGenerationTest {
    private class FakeWebSocket : WebSocket {
        var closeCode: Int? = null

        override fun request(): Request = Request.Builder().url("https://example.com/ws").build()

        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean = true

        override fun send(bytes: ByteString): Boolean = true

        override fun close(
            code: Int,
            reason: String?,
        ): Boolean {
            closeCode = code
            return true
        }

        override fun cancel() = Unit
    }

    private class RecordingListener : WebSocketListener() {
        val calls = mutableListOf<String>()

        override fun onOpen(
            webSocket: WebSocket,
            response: Response,
        ) {
            calls += "open"
        }

        override fun onMessage(
            webSocket: WebSocket,
            bytes: ByteString,
        ) {
            calls += "message"
        }

        override fun onClosed(
            webSocket: WebSocket,
            code: Int,
            reason: String,
        ) {
            calls += "closed"
        }

        override fun onFailure(
            webSocket: WebSocket,
            t: Throwable,
            response: Response?,
        ) {
            calls += "failure"
        }
    }

    private fun response(socket: WebSocket) =
        Response
            .Builder()
            .request(socket.request())
            .protocol(Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()

    @Test
    fun `callbacks of the current socket are delivered`() {
        val generations = SocketGeneration()
        val listener = RecordingListener()
        val guarded = GenerationGuardedListener(generations, generations.next(), listener)
        val socket = FakeWebSocket()

        guarded.onOpen(socket, response(socket))
        guarded.onMessage(socket, ByteString.EMPTY)
        guarded.onClosed(socket, 1000, "")

        assertEquals(listOf("open", "message", "closed"), listener.calls)
    }

    @Test
    fun `late callbacks of a replaced socket are ignored`() {
        val generations = SocketGeneration()
        val oldListener = RecordingListener()
        val oldSocket = GenerationGuardedListener(generations, generations.next(), oldListener)
        // forceReconnect(): a new socket replaces the old one before the old one reports closing.
        val newListener = RecordingListener()
        val newSocket = GenerationGuardedListener(generations, generations.next(), newListener)
        val socket = FakeWebSocket()

        oldSocket.onClosed(socket, 1000, "Forcing reconnection")
        oldSocket.onFailure(socket, RuntimeException("late"), null)
        oldSocket.onMessage(socket, ByteString.EMPTY)
        newSocket.onOpen(socket, response(socket))

        assertTrue(oldListener.calls.isEmpty())
        assertEquals(listOf("open"), newListener.calls)
    }

    @Test
    fun `invalidated socket is closed but not reported`() {
        val generations = SocketGeneration()
        val listener = RecordingListener()
        val guarded = GenerationGuardedListener(generations, generations.next(), listener)
        val socket = FakeWebSocket()

        generations.invalidate()
        guarded.onClosing(socket, 4004, "room_not_found")

        assertEquals(1000, socket.closeCode)
        assertTrue(listener.calls.isEmpty())
    }
}
