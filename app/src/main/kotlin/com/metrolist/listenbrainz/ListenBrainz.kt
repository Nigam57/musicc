/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.listenbrainz

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class ListenBrainzUser(val username: String)

class ListenBrainzException(message: String, val statusCode: Int? = null) : Exception(message)

object ListenBrainz {
    const val DEFAULT_BASE_URL = "https://api.listenbrainz.org"
    private const val API_VERSION_PATH = "/1"

    private val json = Json { ignoreUnknownKeys = true }

    private val client by lazy {
        HttpClient(CIO) {
            install(HttpTimeout) {
                connectTimeoutMillis = 10_000
                requestTimeoutMillis = 15_000
            }
            expectSuccess = false
        }
    }

    /**
     * Returns the server base URL for [input] without a trailing slash (or trailing "/1"),
     * [DEFAULT_BASE_URL] when blank, or null when it is not an http(s) URL.
     */
    fun normalizeBaseUrl(input: String): String? {
        var trimmed = input.trim().trimEnd('/')
        if (trimmed.endsWith(API_VERSION_PATH)) trimmed = trimmed.removeSuffix(API_VERSION_PATH).trimEnd('/')
        if (trimmed.isEmpty()) return DEFAULT_BASE_URL
        val url = runCatching { Url(trimmed) }.getOrNull() ?: return null
        if (url.protocol != URLProtocol.HTTPS && url.protocol != URLProtocol.HTTP) return null
        if (url.host.isBlank() || !trimmed.startsWith("${url.protocol.name}://", ignoreCase = true)) return null
        return trimmed
    }

    /** Builds the `POST /1/submit-listens` body. [timestamp] must be null for "playing_now". */
    fun buildSubmitBody(
        listenType: String,
        artist: String,
        track: String,
        timestamp: Long?,
        album: String? = null,
        durationSeconds: Int? = null,
    ): String {
        val metadata = buildJsonObject {
            put("artist_name", artist)
            put("track_name", track)
            album?.takeIf { it.isNotBlank() }?.let { put("release_name", it) }
            put(
                "additional_info",
                buildJsonObject {
                    durationSeconds?.takeIf { it > 0 }?.let { put("duration_ms", it * 1000L) }
                    put("submission_client", "Neuma")
                },
            )
        }
        val listen = buildJsonObject {
            timestamp?.let { put("listened_at", it) }
            put("track_metadata", metadata)
        }
        return buildJsonObject {
            put("listen_type", listenType)
            put("payload", buildJsonArray { add(listen) })
        }.toString()
    }

    suspend fun validateToken(token: String, baseUrl: String = DEFAULT_BASE_URL): Result<ListenBrainzUser> =
        catching {
            require(token.isNotBlank()) { "ListenBrainz token is empty" }
            val response = client.get("$baseUrl$API_VERSION_PATH/validate-token") {
                header(HttpHeaders.Authorization, "Token $token")
                header(HttpHeaders.UserAgent, USER_AGENT)
            }
            val body = parse(response.status.value, response.bodyAsText())
            if (body["valid"]?.jsonPrimitive?.content != "true") {
                throw ListenBrainzException("ListenBrainz token is invalid", response.status.value)
            }
            val username = body["user_name"]?.jsonPrimitive?.content.orEmpty()
            if (username.isBlank()) throw ListenBrainzException("ListenBrainz response is missing the username")
            ListenBrainzUser(username)
        }

    suspend fun updateNowPlaying(
        token: String,
        baseUrl: String,
        artist: String,
        track: String,
        album: String? = null,
        duration: Int? = null,
    ): Result<Unit> = submit(token, baseUrl, buildSubmitBody("playing_now", artist, track, null, album, duration))

    suspend fun scrobble(
        token: String,
        baseUrl: String,
        artist: String,
        track: String,
        timestamp: Long,
        album: String? = null,
        duration: Int? = null,
    ): Result<Unit> = submit(token, baseUrl, buildSubmitBody("single", artist, track, timestamp, album, duration))

    private suspend fun submit(token: String, baseUrl: String, body: String): Result<Unit> =
        catching {
            require(token.isNotBlank()) { "ListenBrainz token is empty" }
            val response = client.post("$baseUrl$API_VERSION_PATH/submit-listens") {
                header(HttpHeaders.Authorization, "Token $token")
                header(HttpHeaders.UserAgent, USER_AGENT)
                header(HttpHeaders.ContentType, ContentType.Application.Json)
                setBody(body)
            }
            val parsed = parse(response.status.value, response.bodyAsText())
            if (parsed["status"]?.jsonPrimitive?.content != "ok") {
                throw ListenBrainzException("ListenBrainz rejected the listen", response.status.value)
            }
        }

    private fun parse(statusCode: Int, body: String) =
        runCatching { json.parseToJsonElement(body).jsonObject }
            .getOrElse { throw ListenBrainzException("Invalid ListenBrainz response (HTTP $statusCode)", statusCode) }
            .also { response ->
                if (statusCode !in 200..299) {
                    val message = response["error"]?.jsonPrimitive?.content
                    throw ListenBrainzException(message ?: "ListenBrainz request failed (HTTP $statusCode)", statusCode)
                }
            }

    private const val USER_AGENT = "Neuma (https://github.com/Nigam57/musicc)"

    private suspend inline fun <T> catching(crossinline block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
}
