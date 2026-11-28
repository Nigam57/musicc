package com.metrolist.music.eq

import com.metrolist.music.eq.data.ParametricEQParser
import org.junit.Assert.assertEquals
import org.junit.Test

class ParametricEQParserBomTest {
    @Test
    fun `profile starting with a UTF-8 BOM keeps its preamp`() {
        val profile = ParametricEQParser.parseText("﻿Preamp: -5.2 dB\nFilter 1: ON PK Fc 100 Hz Gain 3.0 dB Q 1.00")

        assertEquals(-5.2, profile.preamp, 0.001)
        assertEquals(1, profile.bands.size)
    }
}
