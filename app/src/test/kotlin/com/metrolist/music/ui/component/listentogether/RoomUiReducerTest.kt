package com.metrolist.music.ui.component.listentogether

import com.metrolist.music.listentogether.JoinRequestPayload
import com.metrolist.music.listentogether.OwnSuggestion
import com.metrolist.music.listentogether.RoomRole
import com.metrolist.music.listentogether.RoomState
import com.metrolist.music.listentogether.SuggestionReceivedPayload
import com.metrolist.music.listentogether.TrackInfo
import com.metrolist.music.listentogether.UserInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomUiReducerTest {
    private val current = TrackInfo(id = "now", title = "Sugar", artist = "Maroon 5", duration = 235_000L)
    private val queue = (1..5).map { TrackInfo(id = "q$it", title = "Song $it", artist = "Artist", duration = 1L) }

    private fun room(
        users: List<UserInfo> = listOf(UserInfo("host", "Sam", true), UserInfo("me", "Nigam", false)),
        isPlaying: Boolean = true,
        currentTrack: TrackInfo? = current,
    ) = RoomState(
        roomCode = "ABC234",
        hostId = "host",
        users = users,
        currentTrack = currentTrack,
        isPlaying = isPlaying,
        position = 0L,
        lastUpdate = 0L,
        queue = listOf(current) + queue,
    )

    private fun inputs(
        room: RoomState = room(),
        role: RoomRole = RoomRole.GUEST,
        userId: String = "me",
        buffering: List<String> = emptyList(),
        link: LinkHealth = LinkHealth.OK,
        online: Boolean = true,
        trackUnavailable: Boolean = false,
        requests: List<JoinRequestPayload> = emptyList(),
        suggestions: List<SuggestionReceivedPayload> = emptyList(),
        own: List<OwnSuggestion> = emptyList(),
    ) = RoomInputs(room, userId, role, buffering, requests, suggestions, own, link, online, trackUnavailable)

    @Test
    fun `members keep reconnecting people, host first, and mark you`() {
        val ui =
            reduceRoomUi(
                inputs(
                    room(
                        users =
                            listOf(
                                UserInfo("me", "Nigam", false),
                                UserInfo("kai", "Kai", false, isConnected = false),
                                UserInfo("host", "Sam", true),
                            ),
                    ),
                ),
            )

        assertEquals(listOf("host", "me", "kai"), ui.members.map { it.userId })
        assertTrue(ui.members[1].isYou)
        assertEquals(MemberStatus.RECONNECTING, ui.members[2].status)
        assertEquals("Sam", ui.hostName)
    }

    @Test
    fun `up next skips the current track and counts the rest`() {
        val ui = reduceRoomUi(inputs())

        assertEquals(listOf("q1", "q2", "q3"), ui.upNext.map { it.id })
        assertEquals(2, ui.upNextRemaining)
    }

    @Test
    fun `buffering members become a waiting status with names`() {
        val users = listOf(UserInfo("host", "Sam", true), UserInfo("me", "Nigam", false), UserInfo("ana", "Ana", false), UserInfo("leo", "Leo", false))

        val two = reduceRoomUi(inputs(room(users), buffering = listOf("ana", "leo"))).status
        val self = reduceRoomUi(inputs(room(users), buffering = listOf("me"))).status

        assertEquals(RoomStatus.WaitingFor(listOf("Ana", "Leo"), 2), two)
        assertEquals(RoomStatus.LoadingForYou, self)
    }

    @Test
    fun `connection problems outrank playback status`() {
        assertEquals(RoomStatus.Offline, reduceRoomUi(inputs(online = false, link = LinkHealth.LOST)).status)
        assertEquals(RoomStatus.Disconnected, reduceRoomUi(inputs(link = LinkHealth.LOST)).status)
        assertEquals(RoomStatus.Reconnecting, reduceRoomUi(inputs(link = LinkHealth.RECONNECTING, buffering = listOf("host"))).status)
    }

    @Test
    fun `guest sees host offline and unavailable track, host does not`() {
        val hostGone = room(users = listOf(UserInfo("host", "Sam", true, isConnected = false), UserInfo("me", "Nigam", false)))

        assertEquals(RoomStatus.HostOffline, reduceRoomUi(inputs(hostGone)).status)
        assertEquals(RoomStatus.TrackUnavailable, reduceRoomUi(inputs(trackUnavailable = true)).status)
        assertEquals(RoomStatus.InSync, reduceRoomUi(inputs(role = RoomRole.HOST, userId = "host", trackUnavailable = true)).status)
    }

    @Test
    fun `paused and empty rooms have their own status`() {
        assertEquals(RoomStatus.Paused, reduceRoomUi(inputs(room(isPlaying = false))).status)
        assertEquals(RoomStatus.NothingPlaying, reduceRoomUi(inputs(room(currentTrack = null))).status)
    }

    @Test
    fun `banner appears only for lasting problems`() {
        assertNull(reduceRoomUi(inputs(link = LinkHealth.RECONNECTING)).banner)
        assertEquals(RoomBanner.RECONNECTING, reduceRoomUi(inputs(link = LinkHealth.RECONNECTING_LONG)).banner)
        assertEquals(RoomBanner.DISCONNECTED, reduceRoomUi(inputs(link = LinkHealth.LOST)).banner)
        assertEquals(RoomBanner.OFFLINE, reduceRoomUi(inputs(online = false, link = LinkHealth.LOST)).banner)
    }

    @Test
    fun `requests and suggestions reach only the host, own suggestions only guests`() {
        val request = JoinRequestPayload.newBuilder().setUserId("priya").setUsername("Priya").build()
        val suggestion =
            SuggestionReceivedPayload
                .newBuilder()
                .setSuggestionId("s1")
                .setFromUsername("Ana")
                .setTrackInfo(queue[0])
                .build()
        val own = listOf(OwnSuggestion(queue[1], OwnSuggestion.Outcome.PENDING))

        val host = reduceRoomUi(inputs(role = RoomRole.HOST, userId = "host", requests = listOf(request), suggestions = listOf(suggestion), own = own))
        val guest = reduceRoomUi(inputs(requests = listOf(request), suggestions = listOf(suggestion), own = own))

        assertEquals(listOf(JoinRequestUi("priya", "Priya")), host.joinRequests)
        assertEquals("Ana", host.suggestions.single().fromName)
        assertTrue(host.ownSuggestions.isEmpty())
        assertTrue(guest.joinRequests.isEmpty() && guest.suggestions.isEmpty())
        assertEquals("q2", guest.ownSuggestions.single().track.id)
    }

    @Test
    fun `alone only with a single member`() {
        assertTrue(reduceRoomUi(inputs(room(users = listOf(UserInfo("host", "Sam", true))), role = RoomRole.HOST, userId = "host")).isAlone)
        assertFalse(reduceRoomUi(inputs()).isAlone)
    }

    @Test
    fun `link grace hides short drops and escalates long ones`() {
        assertEquals(LinkHealth.OK, linkHealthAfter(2_999L))
        assertEquals(LinkHealth.RECONNECTING, linkHealthAfter(3_000L))
        assertEquals(LinkHealth.RECONNECTING_LONG, linkHealthAfter(10_000L))
    }
}
