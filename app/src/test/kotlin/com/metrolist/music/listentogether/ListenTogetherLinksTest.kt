package com.metrolist.music.listentogether

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenTogetherLinksTest {
    @Test
    fun `invite url points at the Neuma host`() {
        assertEquals(
            "https://${NeumaRoomServer.HOST}/listen?code=ABC234",
            ListenTogetherLinks.inviteUrl("abc234"),
        )
    }

    @Test
    fun `built invite url parses back to the same code`() {
        assertEquals("XYZ789", ListenTogetherLinks.parseInviteCode(ListenTogetherLinks.inviteUrl("XYZ789")))
    }

    @Test
    fun `parses neuma scheme and legacy links`() {
        assertEquals("ABC234", ListenTogetherLinks.parseInviteCode("neuma://listen?code=abc234"))
        assertEquals("ABCD1234", ListenTogetherLinks.parseInviteCode("https://metrolist.cc/listen?code=ABCD1234"))
        assertEquals("ABCD1234", ListenTogetherLinks.parseInviteCode("https://metrolist.meowery.eu/listen/?code=abcd1234"))
        assertEquals("ABC234", ListenTogetherLinks.parseInviteCode("https://${NeumaRoomServer.HOST}/listen?utm=x&code=ABC234"))
    }

    @Test
    fun `rejects links that are not invites`() {
        assertNull(ListenTogetherLinks.parseInviteCode(null))
        assertNull(ListenTogetherLinks.parseInviteCode("not a link"))
        assertNull(ListenTogetherLinks.parseInviteCode("https://music.youtube.com/listen?code=ABC234"))
        assertNull(ListenTogetherLinks.parseInviteCode("https://${NeumaRoomServer.HOST}/other?code=ABC234"))
        assertNull(ListenTogetherLinks.parseInviteCode("https://${NeumaRoomServer.HOST}/listen"))
        assertNull(ListenTogetherLinks.parseInviteCode("neuma://elsewhere?code=ABC234"))
        assertNull(ListenTogetherLinks.parseInviteCode("mailto:someone@example.com"))
    }

    @Test
    fun `rejects invalid codes inside otherwise valid links`() {
        assertNull(ListenTogetherLinks.parseInviteCode("neuma://listen?code=ABC"))
        assertNull(ListenTogetherLinks.parseInviteCode("neuma://listen?code=ABC10O"))
        assertNull(ListenTogetherLinks.parseInviteCode("neuma://listen?code=AB%2FC23"))
    }

    @Test
    fun `room codes follow the Neuma alphabet or the legacy format`() {
        assertEquals("ABC234", RoomCodes.normalize(" abc234 "))
        assertTrue(RoomCodes.isValid("HJKMNP"))
        // 0, O, 1, I and L are excluded from six-character Neuma codes.
        listOf("ABC230", "ABCO23", "ABC123", "ABCI23", "ABCL23").forEach { assertFalse(it, RoomCodes.isValid(it)) }
        // Metrolist's server uses eight characters from 0-9A-Z.
        assertEquals("0O1IL234", RoomCodes.normalize("0o1il234"))
        assertFalse(RoomCodes.isValid("ABCDEFG"))
        assertFalse(RoomCodes.isValid("ABCD-123"))
        assertFalse(RoomCodes.isValid(""))
    }

    @Test
    fun `socket url carries the room routing query`() {
        assertEquals("wss://host/ws?create=1", socketUrlFor("wss://host/ws", null))
        assertEquals("wss://host/ws?room=ABC234", socketUrlFor("wss://host/ws", "ABC234"))
        assertEquals("wss://host/ws?token=1&room=ABC234", socketUrlFor(" wss://host/ws?token=1 ", "ABC234"))
    }
}
