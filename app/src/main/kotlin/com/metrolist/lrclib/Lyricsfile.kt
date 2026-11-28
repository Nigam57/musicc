package com.metrolist.lrclib

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
private data class Lyricsfile(
    val version: String? = null,
    val metadata: LyricsfileMetadata? = null,
    val lines: List<LyricsfileLine>? = null,
)

@Serializable
private data class LyricsfileMetadata(
    val instrumental: Boolean = false,
)

@Serializable
private data class LyricsfileLine(
    val text: String? = null,
    @SerialName("start_ms") val startMs: Long? = null,
    @SerialName("end_ms") val endMs: Long? = null,
    val words: List<LyricsfileWord>? = null,
)

@Serializable
private data class LyricsfileWord(
    val text: String? = null,
    @SerialName("start_ms") val startMs: Long? = null,
    @SerialName("end_ms") val endMs: Long? = null,
)

private val lyricsfileYaml = Yaml(configuration = YamlConfiguration(strictMode = false))

private const val MAX_TIMESTAMP_MS = 100L * 60_000L
private const val DEFAULT_WORD_DURATION_MS = 500L

private fun Long.toLrcTimestamp(): String {
    val minutes = this / 60_000
    val seconds = (this % 60_000) / 1000
    val millis = this % 1000
    return "%02d:%02d.%03d".format(minutes, seconds, millis)
}

private fun String.stripTimingDelimiters() = replace("<", "").replace(">", "")

/**
 * Converts an LRCLIB Lyricsfile 1.0 (YAML) document to the word-synced LRC used by the lyrics
 * parser: `[mm:ss.mmm]<mm:ss.mmm>word <mm:ss.mmm>word <mm:ss.mmm>`, where the trailing tag is the
 * end of the last word. Returns null for unknown versions, instrumentals and documents without
 * any timed text, so the caller can fall back to the plain line-synced lyrics.
 *
 * A word without `end_ms` ends where the next word starts, then at the line end, then 500 ms later.
 * Line ends are never taken from the next line because the spec allows lines to overlap.
 */
fun lyricsfileToLrc(lyricsfile: String): String? {
    val document = lyricsfileYaml.decodeFromString(Lyricsfile.serializer(), lyricsfile)
    if (document.version != "1.0" || document.metadata?.instrumental == true) return null

    val output = StringBuilder()
    document.lines
        .orEmpty()
        .filter { it.startMs != null && it.startMs in 0 until MAX_TIMESTAMP_MS }
        .sortedBy { it.startMs }
        .forEach { line ->
            val start = line.startMs!!
            val lineEnd = line.endMs?.takeIf { it >= start }
            val timedWords =
                line.words.orEmpty().filter {
                    !it.text.isNullOrEmpty() && it.startMs != null && it.startMs in 0 until MAX_TIMESTAMP_MS
                }

            // Spacing may be its own segment or lead the next word; carry it as the previous word's trailing space.
            class TimedWord(val text: String, val start: Long, val end: Long, var spaceAfter: Boolean)

            val words = mutableListOf<TimedWord>()
            timedWords.forEachIndexed { index, word ->
                val raw = word.text!!
                if (raw.first().isWhitespace()) words.lastOrNull()?.spaceAfter = true
                if (raw.isBlank()) return@forEachIndexed
                val wordStart = word.startMs!!
                val end =
                    word.endMs?.takeIf { it >= wordStart }
                        ?: timedWords.getOrNull(index + 1)?.startMs?.takeIf { it > wordStart }
                        ?: lineEnd?.takeIf { it > wordStart }
                        ?: (wordStart + DEFAULT_WORD_DURATION_MS)
                val cleaned = raw.trim().stripTimingDelimiters().replace(Regex("\\s+"), " ")
                if (cleaned.isNotEmpty()) words += TimedWord(cleaned, wordStart, end, raw.last().isWhitespace())
            }

            val text = line.text?.trim().orEmpty().replace(Regex("\\s+"), " ")
            when {
                words.isNotEmpty() -> {
                    val lineStart = minOf(start, words.minOf { it.start })
                    output.append('[').append(lineStart.toLrcTimestamp()).append(']')
                    words.forEachIndexed { index, word ->
                        output.append('<').append(word.start.toLrcTimestamp()).append('>').append(word.text)
                        if (index != words.lastIndex && word.spaceAfter) output.append(' ')
                    }
                    val end = maxOf(lineEnd ?: 0L, words.maxOf { it.end })
                    output.append('<').append(end.toLrcTimestamp()).append(">\n")
                }

                text.isNotEmpty() -> {
                    output.append('[').append(start.toLrcTimestamp()).append(']').append(text.stripTimingDelimiters()).append('\n')
                }
            }
        }
    return output.toString().trimEnd().takeIf { it.isNotEmpty() }
}
