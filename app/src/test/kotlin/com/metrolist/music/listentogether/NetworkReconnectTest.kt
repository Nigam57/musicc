package com.metrolist.music.listentogether

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkReconnectTest {
    @Test
    fun `returning network replaces a pending backoff with an immediate reconnect`() {
        assertTrue(shouldReconnectOnNetworkAvailable(ConnectionState.RECONNECTING, hasSessionToResume = true, isBusy = false))
        assertTrue(shouldReconnectOnNetworkAvailable(ConnectionState.DISCONNECTED, hasSessionToResume = true, isBusy = false))
        assertTrue(shouldReconnectOnNetworkAvailable(ConnectionState.ERROR, hasSessionToResume = true, isBusy = false))
    }

    @Test
    fun `open or opening sockets are left alone`() {
        assertFalse(shouldReconnectOnNetworkAvailable(ConnectionState.CONNECTED, hasSessionToResume = true, isBusy = false))
        assertFalse(shouldReconnectOnNetworkAvailable(ConnectionState.CONNECTING, hasSessionToResume = true, isBusy = false))
    }

    @Test
    fun `nothing to resume or a busy server means no reconnect`() {
        assertFalse(shouldReconnectOnNetworkAvailable(ConnectionState.RECONNECTING, hasSessionToResume = false, isBusy = false))
        assertFalse(shouldReconnectOnNetworkAvailable(ConnectionState.RECONNECTING, hasSessionToResume = true, isBusy = true))
    }
}
