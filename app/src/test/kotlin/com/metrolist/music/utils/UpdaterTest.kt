package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {

    @Test
    fun `release assets map to the build they are for`() {
        assertEquals("universal" to "foss", Updater.assetTarget("Neuma.apk"))
        assertEquals("universal" to "gms", Updater.assetTarget("Neuma-with-Google-Cast.apk"))
        assertEquals("universal" to "izzy", Updater.assetTarget("Neuma-izzy.apk"))
        assertNull(Updater.assetTarget("mapping.txt"))
    }

    @Test
    fun `foss users are never offered the izzy build`() {
        // Izzy sorts before Neuma.apk in GitHub's asset list, so it must not match foss.
        val fossAssets = listOf("Neuma-izzy.apk", "Neuma.apk", "Neuma-with-Google-Cast.apk")
            .filter { Updater.assetTarget(it) == ("universal" to "foss") }
        assertEquals(listOf("Neuma.apk"), fossAssets)
    }

    @Test
    fun `version comparison ignores the v prefix and compares numerically`() {
        assertTrue(Updater.isUpdateAvailable("0.0.1", "v0.1.0"))
        assertTrue(Updater.isUpdateAvailable("0.9.0", "v0.10.0"))
        assertFalse(Updater.isUpdateAvailable("0.1.0", "v0.1.0"))
        assertFalse(Updater.isUpdateAvailable("0.2.0", "v0.1.0"))
    }
}
