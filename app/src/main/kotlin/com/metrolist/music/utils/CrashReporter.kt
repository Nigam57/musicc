/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.metrolist.music.BuildConfig
import com.metrolist.music.constants.CrashReportingEnabledKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.PrintWriter
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

/**
 * Posts crash data to the project's GitHub Issues for remote debugging.
 *
 * Privacy contract: we send what is needed to diagnose a crash and nothing else.
 * The payload is deliberately limited to (a) the throwable's class, message, and stack
 * trace, sanitized to strip filesystem paths and high-entropy tokens, and (b) device /
 * app metadata that does not identify the user (manufacturer, model, Android version,
 * app version, ABI, locale). No account info, cookies, playlist names, song IDs,
 * Spotify/YouTube tokens, file URIs, or content from settings is included.
 *
 * Reports are throttled per-fingerprint (class + top stack frames) so a recurring
 * exception does not spam the Issues tracker.
 */
object CrashReporter {

    private const val DEDUPE_PREFS = "crash_reporter_dedupe"
    private const val DEDUPE_COOLDOWN_MS = 60 * 60 * 1000L // 1 hour
    private const val MAX_BODY_CHARS = 60_000 // GitHub Issues body limit is 65536
    private const val FATAL_TIMEOUT_MS = 4_000
    private const val NONFATAL_TIMEOUT_MS = 8_000

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * Synchronously posts a fatal crash report. Called from the uncaught exception
     * handler before the process is killed; capped at a few seconds so a slow network
     * never delays the crash dialog. Failures (network, misconfigured token, DataStore
     * unavailable, etc.) are swallowed — the original throwable always wins.
     */
    fun reportFatal(throwable: Throwable) {
        try {
            val ctx = appContext ?: return
            if (!isEnabledSafe(ctx)) return
            val fingerprint = fingerprint(throwable)
            if (isThrottledSafe(ctx, fingerprint)) return
            val (title, body) = buildIssue(throwable, kind = Kind.FATAL)
            val ok = postIssue(title, body, listOf("crash-report", "fatal"), FATAL_TIMEOUT_MS)
            if (ok) markReportedSafe(ctx, fingerprint)
        } catch (t: Throwable) {
            // Never let the reporter itself derail the crash flow.
            runCatching { Timber.tag("CrashReporter").w(t, "reportFatal failed") }
        }
    }

    /**
     * Asynchronously posts a non-fatal exception report. Safe to call from any thread.
     */
    fun reportNonFatal(throwable: Throwable) {
        val ctx = appContext ?: return
        if (!isEnabledSafe(ctx)) return
        // Coroutine cancellation is control flow, not a crash (issue #144: Ktor's
        // attachToUserJob cleanup handler propagates CancellationException whenever
        // the parent scope is cancelled — normal app behavior, not an error).
        if (isBenignCancellation(throwable)) return
        ioScope.launch {
            try {
                val fingerprint = fingerprint(throwable)
                if (isThrottledSafe(ctx, fingerprint)) return@launch
                val (title, body) = buildIssue(throwable, kind = Kind.NON_FATAL)
                val ok = postIssue(title, body, listOf("crash-report", "non-fatal"), NONFATAL_TIMEOUT_MS)
                if (ok) markReportedSafe(ctx, fingerprint)
            } catch (t: Throwable) {
                runCatching { Timber.tag("CrashReporter").w(t, "reportNonFatal failed") }
            }
        }
    }

    /**
     * Reports a suspected ANR with the captured main-thread stack. Non-fatal; the app
     * may recover. The stack is provided by [AnrWatchdog] which captured it at the
     * moment the watchdog detected the block.
     */
    fun reportAnr(mainThreadStack: Array<StackTraceElement>, blockedMs: Long) {
        val ctx = appContext ?: return
        if (!isEnabledSafe(ctx)) return
        ioScope.launch {
            try {
                val synthetic = AnrException(blockedMs).apply { stackTrace = mainThreadStack }
                val fingerprint = fingerprint(synthetic)
                if (isThrottledSafe(ctx, fingerprint)) return@launch
                val (title, body) = buildIssue(synthetic, kind = Kind.ANR)
                val ok = postIssue(title, body, listOf("crash-report", "anr"), NONFATAL_TIMEOUT_MS)
                if (ok) markReportedSafe(ctx, fingerprint)
            } catch (t: Throwable) {
                runCatching { Timber.tag("CrashReporter").w(t, "reportAnr failed") }
            }
        }
    }

    private class AnrException(blockedMs: Long) :
        RuntimeException("Application Not Responding: main thread blocked for ${blockedMs}ms")

    /**
     * Coroutine cancellation is a normal coroutine-cleanup signal, not an error.
     * Walks the cause chain so a CancellationException wrapped in another throwable
     * (e.g. Ktor's job-cleanup path) is also skipped.
     */
    private fun isBenignCancellation(throwable: Throwable): Boolean {
        var current: Throwable? = throwable
        while (current != null) {
            if (current is java.util.concurrent.CancellationException) return true
            current = current.cause
        }
        return false
    }

    private enum class Kind(val label: String, val severity: String) {
        FATAL("Crash", "fatal"),
        NON_FATAL("Non-fatal", "non-fatal"),
        ANR("ANR", "anr"),
    }

    /**
     * How crash reports can reach the Issues tracker in this build. Release builds never
     * embed a token (it could be extracted from the APK), so they fall back to [MANUAL]:
     * the user is offered a pre-filled "new issue" page and nothing is sent automatically.
     */
    internal enum class ReportingMode { AUTOMATIC, MANUAL, UNAVAILABLE }

    internal fun reportingMode(token: String, repo: String): ReportingMode = when {
        repo.isBlank() -> ReportingMode.UNAVAILABLE
        token.isBlank() -> ReportingMode.MANUAL
        else -> ReportingMode.AUTOMATIC
    }

    private val buildReportingMode: ReportingMode
        get() = reportingMode(BuildConfig.CRASH_REPORT_TOKEN, BuildConfig.CRASH_REPORT_REPO)

    /** True when this build posts reports itself; false when the user must submit them. */
    val isAutomaticReportingAvailable: Boolean
        get() = buildReportingMode == ReportingMode.AUTOMATIC

    /**
     * Returns a browser link to a pre-filled GitHub "new issue" page for [throwable], or
     * null when this build reports automatically, has no target repo, or the user turned
     * crash reporting off. Opening the link is left to the user; nothing is sent here.
     */
    fun manualIssueUrl(throwable: Throwable): String? = try {
        val ctx = appContext
        if (ctx == null || buildReportingMode != ReportingMode.MANUAL || !isUserEnabledSafe(ctx)) {
            null
        } else {
            val (title, body) = buildIssue(throwable, kind = Kind.FATAL)
            buildNewIssueUrl(BuildConfig.CRASH_REPORT_REPO, title, body, listOf("crash-report", "fatal"))
        }
    } catch (t: Throwable) {
        runCatching { Timber.tag("CrashReporter").w(t, "manualIssueUrl failed") }
        null
    }

    private fun isEnabledSafe(ctx: Context): Boolean =
        buildReportingMode == ReportingMode.AUTOMATIC && isUserEnabledSafe(ctx)

    private fun isUserEnabledSafe(ctx: Context): Boolean = try {
        ctx.dataStore.get(CrashReportingEnabledKey, defaultValue = true)
    } catch (_: Throwable) {
        // If reading prefs blows up (e.g. DataStore not yet ready during early crash),
        // err on the side of NOT reporting so we never hide the original exception
        // behind a reporter failure.
        false
    }

    private fun isThrottledSafe(ctx: Context, fingerprint: String): Boolean = try {
        val prefs = ctx.getSharedPreferences(DEDUPE_PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(fingerprint, 0L)
        System.currentTimeMillis() - last < DEDUPE_COOLDOWN_MS
    } catch (_: Throwable) {
        false
    }

    private fun markReportedSafe(ctx: Context, fingerprint: String) {
        try {
            ctx.getSharedPreferences(DEDUPE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(fingerprint, System.currentTimeMillis())
                .apply()
        } catch (_: Throwable) {
            // Best-effort; if dedupe cache write fails the worst case is a duplicate
            // report later.
        }
    }

    private fun fingerprint(throwable: Throwable): String {
        val root = throwable.deepestCause()
        val key = buildString {
            append(root.javaClass.name)
            root.stackTrace.take(5).forEach { f ->
                append('|').append(f.className).append('#').append(f.methodName).append(':').append(f.lineNumber)
            }
        }
        val md = MessageDigest.getInstance("SHA-1")
        return md.digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun buildIssue(throwable: Throwable, kind: Kind): Pair<String, String> {
        val root = throwable.deepestCause()
        val rawMessage = root.message?.takeIf { it.isNotBlank() } ?: ""
        val sanitizedMessage = sanitize(rawMessage).take(160)
        val topFrame = root.stackTrace.firstOrNull()?.let {
            "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}"
        } ?: "?"
        val title = buildString {
            append("[${kind.label}] ")
            append(root.javaClass.simpleName)
            if (sanitizedMessage.isNotEmpty()) append(": ").append(sanitizedMessage)
            append(" @ ").append(topFrame)
        }.take(200)

        val stackTrace = StringWriter().apply {
            throwable.printStackTrace(PrintWriter(this))
        }.toString()
        val sanitizedStack = sanitize(stackTrace)

        val ctx = appContext
        val mem = ctx?.let(::memoryInfo).orEmpty()

        val body = buildString {
            appendLine("**Severity:** ${kind.severity}")
            appendLine("**App:** ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.FLAVOR}/${BuildConfig.BUILD_TYPE}")
            appendLine("**Device:** ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("**Android:** ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ABI ${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"}")
            appendLine("**Locale:** ${Locale.getDefault().toLanguageTag()}")
            if (mem.isNotEmpty()) appendLine("**Memory:** $mem")
            appendLine()
            appendLine("```")
            append(sanitizedStack)
            appendLine()
            appendLine("```")
        }
        return title to body.take(MAX_BODY_CHARS)
    }

    private fun memoryInfo(ctx: Context): String = try {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        if (info.totalMem > 0) {
            val freeMb = info.availMem / (1024 * 1024)
            val totalMb = info.totalMem / (1024 * 1024)
            val low = if (info.lowMemory) " (low)" else ""
            "${freeMb}MB free / ${totalMb}MB$low"
        } else ""
    } catch (_: Throwable) {
        ""
    }

    /**
     * Strips data that could leak user state from a string.
     * - Filesystem paths under /storage/emulated, /data/user, /data/data
     * - URLs reduced to scheme + host + path (no query/fragment)
     * - Long opaque tokens (>= 24 chars of base64/hex/url-safe alphabet)
     * - Email addresses
     */
    internal fun sanitize(input: String): String {
        if (input.isEmpty()) return input
        var out = input
        out = STORAGE_PATH.replace(out, "<storage>")
        out = DATA_USER_PATH.replace(out, "<data>")
        out = DATA_DATA_PATH.replace(out, "<data>")
        out = URL_REGEX.replace(out) { match ->
            // Strip query/fragment but keep scheme://host/path
            match.value.substringBefore('?').substringBefore('#')
        }
        out = EMAIL_REGEX.replace(out, "<email>")
        out = TOKEN_REGEX.replace(out) { match ->
            // Don't blank-out short identifiers/words; only redact opaque blobs.
            if (looksLikeToken(match.value)) "<redacted>" else match.value
        }
        return out
    }

    private fun looksLikeToken(value: String): Boolean {
        if (value.length < 24) return false
        // Letters-only runs are camelCase code identifiers (e.g. throwRemoteServiceException);
        // redacting them strips method names from stack traces. Opaque tokens carry digits or
        // base64 symbols.
        if (value.all { it.isLetter() || it == '_' }) return false
        // Heuristic: must contain mixed case OR digits + letters.
        val hasUpper = value.any { it.isUpperCase() }
        val hasLower = value.any { it.isLowerCase() }
        val hasDigit = value.any { it.isDigit() }
        return (hasUpper && hasLower) || (hasLower && hasDigit) || (hasUpper && hasDigit)
    }

    private val STORAGE_PATH = Regex("""/storage/emulated/\d+(?:/[^\s"')\]]*)?""")
    private val DATA_USER_PATH = Regex("""/data/user/\d+/[^\s"')\]]*""")
    private val DATA_DATA_PATH = Regex("""/data/data/[^\s"')\]]*""")
    private val URL_REGEX = Regex("""https?://[^\s"')\]]+""")
    private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val TOKEN_REGEX = Regex("""[A-Za-z0-9+/=_\-]{24,}""")

    /**
     * Builds `https://github.com/<repo>/issues/new?...` with every parameter URL-encoded.
     * The body is shortened so its encoded form stays within [maxEncodedBodyChars],
     * keeping the whole link well below the ~8 KB that browsers and GitHub accept.
     * Labels only apply when the reporter can triage the repo; GitHub ignores them otherwise.
     */
    internal fun buildNewIssueUrl(
        repo: String,
        title: String,
        body: String,
        labels: List<String> = emptyList(),
        maxEncodedBodyChars: Int = MAX_URL_BODY_CHARS,
    ): String = buildString {
        append("https://github.com/").append(repo).append("/issues/new")
        append("?title=").append(urlEncode(title))
        append("&body=").append(urlEncode(truncateForUrl(body, maxEncodedBodyChars)))
        if (labels.isNotEmpty()) append("&labels=").append(urlEncode(labels.joinToString(",")))
    }

    /**
     * Returns [body] unchanged when its encoded form fits [maxEncodedChars]; otherwise the
     * longest whole-line prefix that fits alongside a closing code fence (if one is open)
     * and [URL_TRUNCATION_NOTE].
     */
    internal fun truncateForUrl(body: String, maxEncodedChars: Int): String {
        if (urlEncode(body).length <= maxEncodedChars) return body
        val budget = maxEncodedChars - urlEncode(CODE_FENCE_CLOSE + URL_TRUNCATION_NOTE).length

        // Encoded length grows monotonically with prefix length, so binary-search the cut.
        var low = 0
        var high = body.length
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (urlEncode(safePrefix(body, mid)).length <= budget) low = mid else high = mid - 1
        }
        var kept = safePrefix(body, low)
        val lastNewline = kept.lastIndexOf('\n')
        if (lastNewline >= 0) kept = kept.substring(0, lastNewline)

        val insideCodeBlock = (kept.split(CODE_FENCE).size - 1) % 2 == 1
        return buildString {
            append(kept)
            if (insideCodeBlock) append(CODE_FENCE_CLOSE)
            append(URL_TRUNCATION_NOTE)
        }
    }

    /** First [length] chars of [text], never ending in the middle of a surrogate pair. */
    private fun safePrefix(text: String, length: Int): String {
        val end = if (length > 0 && text[length - 1].isHighSurrogate()) length - 1 else length
        return text.substring(0, end)
    }

    // URLEncoder targets form encoding; "%20" is the unambiguous space in a query string.
    internal fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private const val MAX_URL_BODY_CHARS = 6_000
    private const val CODE_FENCE = "```"
    private const val CODE_FENCE_CLOSE = "\n```"
    internal const val URL_TRUNCATION_NOTE =
        "\n\n_Report truncated to fit in a link. Please attach the full log using " +
            "\"Share logs\" on the crash screen._"

    private fun postIssue(
        title: String,
        body: String,
        labels: List<String>,
        timeoutMs: Int,
    ): Boolean {
        val url = URL("https://api.github.com/repos/${BuildConfig.CRASH_REPORT_REPO}/issues")
        val payload = JSONObject().apply {
            put("title", title)
            put("body", body)
            put("labels", JSONArray().apply { labels.forEach { put(it) } })
        }.toString()

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${BuildConfig.CRASH_REPORT_TOKEN}")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "Neuma-CrashReporter/${BuildConfig.VERSION_NAME}")
        }
        return try {
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                true
            } else {
                val err = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()
                Timber.tag("CrashReporter").w("GitHub Issues API returned %d: %s", code, err?.take(200))
                false
            }
        } catch (t: Throwable) {
            Timber.tag("CrashReporter").w(t, "Failed to post issue")
            false
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private tailrec fun Throwable.deepestCause(): Throwable {
        val c = cause
        return if (c == null || c === this) this else c.deepestCause()
    }
}
