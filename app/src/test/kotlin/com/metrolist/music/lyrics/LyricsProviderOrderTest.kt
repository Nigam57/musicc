/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricsProviderOrderTest {

    private val defaults = LyricsProviderRegistry.getDefaultProviderOrder()

    @Test
    fun `blank order uses the default order`() {
        assertEquals(defaults, LyricsProviderRegistry.deserializeProviderOrder(""))
    }

    @Test
    fun `lone Paxsenix written by the old migration is treated as the default order`() {
        // A fresh install ran the SimpMusic migration with no saved order, which stored just
        // "Paxsenix" and pushed it ahead of every default provider.
        assertEquals(defaults, LyricsProviderRegistry.deserializeProviderOrder("Paxsenix"))
    }

    @Test
    fun `a full custom order is kept`() {
        val custom = listOf("Paxsenix") + defaults.filter { it != "Paxsenix" }
        assertEquals(
            custom,
            LyricsProviderRegistry.deserializeProviderOrder(custom.joinToString(",")),
        )
    }

    @Test
    fun `migration leaves a blank order blank`() {
        assertNull(LyricsProviderRegistry.migrateRemovedProviders(""))
    }

    @Test
    fun `migration drops SimpMusic and appends Paxsenix to a saved order`() {
        assertEquals(
            "BetterLyrics,LrcLib,Paxsenix",
            LyricsProviderRegistry.migrateRemovedProviders("BetterLyrics,SimpMusic,LrcLib"),
        )
    }

    @Test
    fun `migration leaves an order that already has Paxsenix and no SimpMusic untouched`() {
        assertNull(LyricsProviderRegistry.migrateRemovedProviders("LrcLib,Paxsenix,BetterLyrics"))
    }
}
