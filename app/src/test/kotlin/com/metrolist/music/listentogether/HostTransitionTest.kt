package com.metrolist.music.listentogether

import org.junit.Assert.assertEquals
import org.junit.Test

class HostTransitionTest {
    @Test
    fun `guest promoted to host gains the role even though the client role already says host`() {
        // The client sets its role flow to HOST before HOST_CHANGED reaches the manager, so the
        // decision must use the manager's previous role, which is still GUEST.
        assertEquals(HostTransition.GAINED, hostTransition(RoomRole.GUEST, newHostId = "me", localUserId = "me"))
    }

    @Test
    fun `host that hands over the role loses it`() {
        assertEquals(HostTransition.LOST, hostTransition(RoomRole.HOST, newHostId = "friend", localUserId = "me"))
    }

    @Test
    fun `unrelated host changes do nothing`() {
        assertEquals(HostTransition.UNCHANGED, hostTransition(RoomRole.GUEST, newHostId = "friend", localUserId = "me"))
        assertEquals(HostTransition.UNCHANGED, hostTransition(RoomRole.HOST, newHostId = "me", localUserId = "me"))
        assertEquals(HostTransition.UNCHANGED, hostTransition(RoomRole.NONE, newHostId = "friend", localUserId = null))
    }

    @Test
    fun `unknown local user never becomes host`() {
        assertEquals(HostTransition.LOST, hostTransition(RoomRole.HOST, newHostId = "", localUserId = null))
    }
}
