package com.metrolist.music.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class GuestControlExplainerTest {
    private val explainer = GuestControlExplainer(repeatIntervalMs = 10_000L)

    @Test
    fun `first tap explains without a buzz`() {
        assertEquals(GuestControlExplainer.Response(showExplanation = true, haptic = false), explainer.onBlockedTap(GuestControl.SKIP, 0L))
    }

    @Test
    fun `repeated taps buzz and explain again only after the interval`() {
        explainer.onBlockedTap(GuestControl.SKIP, 0L)

        assertEquals(GuestControlExplainer.Response(showExplanation = false, haptic = true), explainer.onBlockedTap(GuestControl.SKIP, 9_999L))
        assertEquals(GuestControlExplainer.Response(showExplanation = true, haptic = true), explainer.onBlockedTap(GuestControl.SKIP, 10_000L))
    }

    @Test
    fun `each control explains itself once`() {
        explainer.onBlockedTap(GuestControl.SKIP, 0L)

        assertEquals(true, explainer.onBlockedTap(GuestControl.SEEK, 1L).showExplanation)
    }

    @Test
    fun `reset starts a new room fresh`() {
        explainer.onBlockedTap(GuestControl.SKIP, 0L)
        explainer.reset()

        assertEquals(GuestControlExplainer.Response(showExplanation = true, haptic = false), explainer.onBlockedTap(GuestControl.SKIP, 1L))
    }
}
