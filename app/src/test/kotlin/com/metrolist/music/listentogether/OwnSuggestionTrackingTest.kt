package com.metrolist.music.listentogether

import android.app.Application
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.google.protobuf.MessageLite
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The guest's own suggestions and their outcomes, as the "Your suggestions" section shows them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class OwnSuggestionTrackingTest {
    private val codec = MessageCodec(compressionEnabled = true)
    private lateinit var client: ListenTogetherClient

    private val song = TrackInfo(id = "levitating", title = "Levitating", artist = "Dua Lipa", duration = 1L)
    private val other = TrackInfo(id = "payphone", title = "Payphone", artist = "Maroon 5", duration = 1L)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        runBlocking { context.dataStore.edit { it.clear() } }
        client = ListenTogetherClient(context)
        joinAsGuest()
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

    private fun outcomeOf(trackId: String) = client.ownSuggestions.value.single { it.track.id == trackId }.outcome

    @Test
    fun `joining clears the room request`() {
        assertNull(client.roomRequest.value)
    }

    @Test
    fun `a suggestion is pending until the host adds it`() {
        client.suggestTrack(song)
        assertEquals(OwnSuggestion.Outcome.PENDING, outcomeOf(song.id))

        deliver(
            MessageTypes.SUGGESTION_APPROVED,
            SuggestionApprovedPayload
                .newBuilder()
                .setSuggestionId("sug_1")
                .setTrackInfo(song)
                .build(),
        )

        assertEquals(OwnSuggestion.Outcome.ADDED, outcomeOf(song.id))
    }

    @Test
    fun `a declined suggestion is matched by the track id in the reason`() {
        client.suggestTrack(song)
        client.suggestTrack(other)

        deliver(
            MessageTypes.SUGGESTION_REJECTED,
            SuggestionRejectedPayload
                .newBuilder()
                .setSuggestionId("sug_2")
                .setReason(ListenTogetherReasons.declinedSuggestion(other.id))
                .build(),
        )

        assertEquals(OwnSuggestion.Outcome.PENDING, outcomeOf(song.id))
        assertEquals(OwnSuggestion.Outcome.NOT_ADDED, outcomeOf(other.id))
    }

    @Test
    fun `a declined suggestion without a track id is matched only when unambiguous`() {
        client.suggestTrack(song)
        client.suggestTrack(other)
        deliver(MessageTypes.SUGGESTION_REJECTED, SuggestionRejectedPayload.newBuilder().setSuggestionId("sug_3").build())

        assertTrue(client.ownSuggestions.value.all { it.outcome == OwnSuggestion.Outcome.PENDING })
    }

    @Test
    fun `leaving forgets the suggestions`() {
        client.suggestTrack(song)
        client.leaveRoom()

        assertTrue(client.ownSuggestions.value.isEmpty())
    }
}
