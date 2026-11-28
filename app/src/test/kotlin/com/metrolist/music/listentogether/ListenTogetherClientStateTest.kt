package com.metrolist.music.listentogether

import android.app.Application
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.google.protobuf.MessageLite
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Drives the client's message handling the way the socket would and checks the resulting room state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ListenTogetherClientStateTest {
    private val codec = MessageCodec(compressionEnabled = true)
    private lateinit var client: ListenTogetherClient

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        // A session saved by an earlier test would make the new client try to resume it over the network.
        runBlocking { context.dataStore.edit { it.clear() } }
        client = ListenTogetherClient(context)
    }

    private fun deliver(
        type: String,
        payload: MessageLite,
    ) {
        ListenTogetherClient::class.java
            .getDeclaredMethod("handleMessage", ByteArray::class.java)
            .apply { isAccessible = true }
            .invoke(client, codec.encode(type, payload))
    }

    private fun joinAsGuest() {
        val state =
            RoomState(
                roomCode = "ABC234",
                hostId = "host",
                users = listOf(UserInfo("host", "Host", true), UserInfo("me", "Me", false)),
                isPlaying = false,
                position = 0L,
                lastUpdate = 0L,
            )
        deliver(
            MessageTypes.JOIN_APPROVED,
            JoinApprovedPayload
                .newBuilder()
                .setRoomCode("ABC234")
                .setUserId("me")
                .setSessionToken("token")
                .setState(state)
                .build(),
        )
    }

    @Test
    fun `kick clears the room and the saved session`() {
        joinAsGuest()
        assertEquals(RoomRole.GUEST, client.role.value)
        assertTrue(client.hasPersistedSession)

        // An empty reason encodes to an empty payload, which must still be handled.
        deliver(MessageTypes.KICKED, KickedPayload.getDefaultInstance())

        assertNull(client.roomState.value)
        assertEquals(RoomRole.NONE, client.role.value)
        assertNull(client.userId.value)
        assertFalse(client.hasPersistedSession)
        assertNull(client.getPersistedRoomCode())
        assertEquals(ConnectionState.DISCONNECTED, client.connectionState.value)
    }

    @Test
    fun `host change to the local user makes it host`() {
        joinAsGuest()

        deliver(
            MessageTypes.HOST_CHANGED,
            HostChangedPayload
                .newBuilder()
                .setNewHostId("me")
                .setNewHostName("Me")
                .build(),
        )

        assertEquals(RoomRole.HOST, client.role.value)
        assertEquals("me", client.roomState.value?.hostId)
        assertTrue(client.roomState.value!!.users.single { it.userId == "me" }.isHost)
    }

    @Test
    fun `host sees its own playback actions in the room state`() {
        joinAsGuest()
        deliver(
            MessageTypes.HOST_CHANGED,
            HostChangedPayload.newBuilder().setNewHostId("me").setNewHostName("Me").build(),
        )
        val sugar = TrackInfo(id = "sugar", title = "Sugar", artist = "Maroon 5", duration = 301_000L)
        val maps = TrackInfo(id = "maps", title = "Maps", artist = "Maroon 5", duration = 196_000L)

        // The server never echoes these back to the sender, so the host must apply them itself.
        client.sendPlaybackAction(PlaybackActions.CHANGE_TRACK, "sugar", 0L, sugar, queue = listOf(maps))
        client.sendPlaybackAction(PlaybackActions.PLAY, "sugar", 1_000L, sugar)

        val state = client.roomState.value!!
        assertEquals("sugar", state.currentTrack.id)
        assertTrue(state.isPlaying)
        assertEquals(1_000L, state.position)
        assertEquals(listOf("maps"), state.queueList.map { it.id })
    }

    @Test
    fun `room updates from the socket thread are applied`() {
        joinAsGuest()

        deliver(
            MessageTypes.USER_JOINED,
            UserJoinedPayload
                .newBuilder()
                .setUserId("friend")
                .setUsername("Friend")
                .build(),
        )
        deliver(
            MessageTypes.USER_DISCONNECTED,
            UserDisconnectedPayload
                .newBuilder()
                .setUserId("friend")
                .setUsername("Friend")
                .build(),
        )

        val friend = client.roomState.value!!.users.single { it.userId == "friend" }
        assertFalse(friend.isConnected)
    }

    @Test
    fun `invalid room code is rejected without opening a socket`() {
        client.joinRoom("nope", "Me")

        assertEquals(ConnectionState.DISCONNECTED, client.connectionState.value)
        assertNull(client.roomState.value)
    }
}
