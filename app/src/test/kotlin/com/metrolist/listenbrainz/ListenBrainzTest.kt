package com.metrolist.listenbrainz

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenBrainzTest {

    @Test
    fun `playing_now body has no listened_at`() {
        val body = Json.parseToJsonElement(
            ListenBrainz.buildSubmitBody("playing_now", "Artist", "Track", null, "Album", 200)
        ).jsonObject
        assertEquals("playing_now", body["listen_type"]!!.jsonPrimitive.content)
        val listen = body["payload"]!!.jsonArray.single().jsonObject
        assertFalse(listen.containsKey("listened_at"))
        val metadata = listen["track_metadata"]!!.jsonObject
        assertEquals("Artist", metadata["artist_name"]!!.jsonPrimitive.content)
        assertEquals("Track", metadata["track_name"]!!.jsonPrimitive.content)
        assertEquals("Album", metadata["release_name"]!!.jsonPrimitive.content)
        assertEquals(200_000L, metadata["additional_info"]!!.jsonObject["duration_ms"]!!.jsonPrimitive.content.toLong())
    }

    @Test
    fun `single body carries listened_at and omits blank album and unknown duration`() {
        val body = Json.parseToJsonElement(
            ListenBrainz.buildSubmitBody("single", "A", "T", 1_700_000_000L, " ", null)
        ).jsonObject
        assertEquals("single", body["listen_type"]!!.jsonPrimitive.content)
        val listen = body["payload"]!!.jsonArray.single().jsonObject
        assertEquals(1_700_000_000L, listen["listened_at"]!!.jsonPrimitive.content.toLong())
        val metadata = listen["track_metadata"]!!.jsonObject
        assertFalse(metadata.containsKey("release_name"))
        assertFalse(metadata["additional_info"]!!.jsonObject.containsKey("duration_ms"))
    }

    @Test
    fun `base url normalisation`() {
        assertEquals(ListenBrainz.DEFAULT_BASE_URL, ListenBrainz.normalizeBaseUrl(""))
        assertEquals(ListenBrainz.DEFAULT_BASE_URL, ListenBrainz.normalizeBaseUrl("   "))
        assertEquals("https://lb.example.com", ListenBrainz.normalizeBaseUrl(" https://lb.example.com/// "))
        assertEquals("http://10.0.0.2:8100", ListenBrainz.normalizeBaseUrl("http://10.0.0.2:8100/1/"))
        assertNull(ListenBrainz.normalizeBaseUrl("ftp://lb.example.com"))
        assertNull(ListenBrainz.normalizeBaseUrl("lb.example.com"))
        assertTrue(ListenBrainz.normalizeBaseUrl("https://lb.example.com/path") == "https://lb.example.com/path")
    }
}
