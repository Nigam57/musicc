package com.metrolist.music.listentogether

import com.metrolist.music.R
import com.metrolist.music.ui.component.listentogether.messageRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoomRequestFailureTest {
    private val joining = RoomRequest.Joining("ABC234", awaitingApproval = true)

    @Test
    fun `room creation limit is its own failure, not a connection problem`() {
        assertEquals(RoomRequestFailure.ROOM_LIMIT, roomRequestFailure("rate_limited", RoomRequest.Creating))
        assertEquals(R.string.lt_error_room_limit, RoomRequestFailure.ROOM_LIMIT.messageRes)
    }

    @Test
    fun `message rate limit does not end a join`() {
        assertNull(roomRequestFailure("rate_limited", joining))
    }

    @Test
    fun `join and create rejections map to specific messages`() {
        assertEquals(RoomRequestFailure.ROOM_FULL, roomRequestFailure("room_full", joining))
        assertEquals(RoomRequestFailure.TOO_MANY_PENDING, roomRequestFailure("too_many_pending", joining))
        assertEquals(RoomRequestFailure.INVALID_NAME, roomRequestFailure("invalid_username", RoomRequest.Creating))
        assertEquals(RoomRequestFailure.INVALID_NAME, roomRequestFailure("missing_username", joining))
        assertEquals(RoomRequestFailure.SERVER_PROBLEM, roomRequestFailure("server_error", RoomRequest.Creating))
        assertEquals(RoomRequestFailure.SERVER_PROBLEM, roomRequestFailure("bad_request", joining))
    }

    @Test
    fun `codes handled elsewhere or harmless to a request do not end it`() {
        listOf("room_not_found", "session_not_found", "already_pending", "not_host", "unknown_code").forEach { code ->
            assertNull(code, roomRequestFailure(code, joining))
            assertNull(code, roomRequestFailure(code, RoomRequest.Creating))
        }
    }

    @Test
    fun `every failure has its own message`() {
        val messages = RoomRequestFailure.entries.map { it.messageRes }
        assertEquals(messages.size, messages.toSet().size)
    }
}
