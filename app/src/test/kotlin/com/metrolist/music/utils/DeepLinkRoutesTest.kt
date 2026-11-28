/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DeepLinkRoutesTest {
    @Test
    fun `plain YouTube ids are used unchanged`() {
        assertEquals("album/MPREb_abc-123", DeepLinkRoutes.album("MPREb_abc-123"))
        assertEquals("artist/UCabc_DEF-1", DeepLinkRoutes.artist("UCabc_DEF-1"))
        assertEquals("online_playlist/PLabc", DeepLinkRoutes.onlinePlaylist("PLabc"))
    }

    @Test
    fun `route syntax inside an id stays within a single path segment`() {
        val route = DeepLinkRoutes.artist("a/songs?x={y}")!!

        assertEquals("artist/a%2Fsongs%3Fx%3D%7By%7D", route)
        assertEquals("a/songs?x={y}", Uri.decode(route.removePrefix("artist/")))
    }

    @Test
    fun `blank or oversized ids are rejected`() {
        assertNull(DeepLinkRoutes.album(null))
        assertNull(DeepLinkRoutes.album(""))
        assertNull(DeepLinkRoutes.artist("   "))
        assertNull(DeepLinkRoutes.onlinePlaylist("x".repeat(257)))
    }
}
