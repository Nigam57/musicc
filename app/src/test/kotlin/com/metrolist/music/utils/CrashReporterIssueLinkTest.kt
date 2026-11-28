/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.music.utils.CrashReporter.ReportingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class CrashReporterIssueLinkTest {

    @Test
    fun `missing token means the user files the report manually`() {
        assertEquals(ReportingMode.MANUAL, CrashReporter.reportingMode(token = "", repo = "owner/repo"))
        assertEquals(ReportingMode.MANUAL, CrashReporter.reportingMode(token = "  ", repo = "owner/repo"))
    }

    @Test
    fun `token and repo enable automatic reporting`() {
        assertEquals(ReportingMode.AUTOMATIC, CrashReporter.reportingMode(token = "abc", repo = "owner/repo"))
    }

    @Test
    fun `missing repo disables reporting even with a token`() {
        assertEquals(ReportingMode.UNAVAILABLE, CrashReporter.reportingMode(token = "abc", repo = ""))
        assertEquals(ReportingMode.UNAVAILABLE, CrashReporter.reportingMode(token = "", repo = ""))
    }

    @Test
    fun `url encodes every query parameter`() {
        val url = CrashReporter.buildNewIssueUrl(
            repo = "owner/repo",
            title = "[Crash] Foo: a b",
            body = "line1\nline2 & x=y+z#frag",
            labels = listOf("crash-report", "fatal"),
        )

        assertEquals(
            "https://github.com/owner/repo/issues/new" +
                "?title=%5BCrash%5D%20Foo%3A%20a%20b" +
                "&body=line1%0Aline2%20%26%20x%3Dy%2Bz%23frag" +
                "&labels=crash-report%2Cfatal",
            url,
        )
    }

    @Test
    fun `labels parameter is omitted when there are none`() {
        val url = CrashReporter.buildNewIssueUrl(repo = "owner/repo", title = "t", body = "b")

        assertEquals("https://github.com/owner/repo/issues/new?title=t&body=b", url)
    }

    @Test
    fun `non ascii text survives an encode and decode round trip`() {
        val text = "Café ü 💥 `code` \"quoted\""

        assertEquals(text, URLDecoder.decode(CrashReporter.urlEncode(text), "UTF-8"))
    }

    @Test
    fun `short body is not truncated`() {
        val body = "**Severity:** fatal\n```\nstack\n```\n"

        assertSame(body, CrashReporter.truncateForUrl(body, maxEncodedChars = 6_000))
    }

    @Test
    fun `long body is cut at a line boundary, closes the code fence and adds a note`() {
        val header = "**Severity:** fatal\n\n```\n"
        val frames = (1..2_000).joinToString("\n") { "\tat com.example.Foo.method$it(Foo.kt:$it)" }
        val body = "$header$frames\n```\n"
        val max = 6_000

        val truncated = CrashReporter.truncateForUrl(body, max)

        assertTrue(CrashReporter.urlEncode(truncated).length <= max)
        assertTrue(truncated.endsWith(CrashReporter.URL_TRUNCATION_NOTE))
        val kept = truncated.removeSuffix(CrashReporter.URL_TRUNCATION_NOTE).removeSuffix("\n```")
        assertTrue(kept.startsWith(header))
        assertTrue(body.startsWith("$kept\n"))
        assertEquals(0, (truncated.split("```").size - 1) % 2)
    }

    @Test
    fun `truncation never splits a surrogate pair`() {
        val body = "💥".repeat(5_000)

        val truncated = CrashReporter.truncateForUrl(body, maxEncodedChars = 1_000)

        assertTrue(CrashReporter.urlEncode(truncated).length <= 1_000)
        assertEquals(truncated, URLDecoder.decode(CrashReporter.urlEncode(truncated), "UTF-8"))
    }

    @Test
    fun `full link stays within a browser safe length for a maximal report`() {
        val url = CrashReporter.buildNewIssueUrl(
            repo = "owner/repo",
            title = "t".repeat(200),
            body = "x y\n".repeat(20_000),
            labels = listOf("crash-report", "fatal"),
        )

        assertTrue("url length ${url.length}", url.length < 8_000)
        assertFalse(url.contains(' '))
    }

    @Test
    fun `long method names in stack traces are kept`() {
        val frame = "at android.app.ActivityThread.throwRemoteServiceException(ActivityThread.java:2513)"

        assertTrue(CrashReporter.sanitize(frame).contains("throwRemoteServiceException"))
        assertFalse(CrashReporter.sanitize("token=github_pat_11ABCDEFG0123456789abcdef").contains("github_pat_11"))
    }

    @Test
    fun `sanitized report text does not leak tokens into the link`() {
        val secret = "AbCdEfGhIjKlMnOpQrStUvWx1234"
        val body = CrashReporter.sanitize("java.lang.IllegalStateException: token=$secret at /data/data/pkg/files/a")

        val url = CrashReporter.buildNewIssueUrl(repo = "owner/repo", title = "t", body = body)

        assertFalse(url.contains(secret))
        assertFalse(URLDecoder.decode(url, "UTF-8").contains("/data/data/pkg"))
    }
}
