package com.metrolist.music.spotifysync

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AdaptiveRateLimiterTest {

    /** Virtual clock: sleeping advances time instantly, so tests run without real delays. */
    private class VirtualTime {
        var now = 0L
        val clock: () -> Long = { now }
        val sleep: suspend (Long) -> Unit = { ms ->
            now += ms
            yield()
        }
    }

    private fun limiter(time: VirtualTime, concurrency: Int = 5, rate: Double = 8.0) =
        AdaptiveRateLimiter(
            maxConcurrency = concurrency,
            maxPerSecond = rate,
            clock = time.clock,
            sleep = time.sleep,
            random = Random(42),
        )

    @Test
    fun `requests are spaced by the rate cap`() = runBlocking {
        val time = VirtualTime()
        val limiter = limiter(time, rate = 4.0)
        val starts = mutableListOf<Long>()
        repeat(5) {
            limiter.acquire()
            starts += time.now
            limiter.release(RequestOutcome.SUCCESS)
        }
        starts.zipWithNext().forEach { (a, b) -> assertTrue("gap ${b - a} < 250", b - a >= 250) }
        assertEquals(0L, starts.first())
    }

    @Test
    fun `never exceeds the concurrency cap`() = runBlocking {
        val time = VirtualTime()
        val limiter = limiter(time, concurrency = 2, rate = 1000.0)
        var inFlight = 0
        var maxInFlight = 0
        val jobs = List(8) {
            launch {
                limiter.acquire()
                inFlight++
                maxInFlight = maxOf(maxInFlight, inFlight)
                time.sleep(100)
                inFlight--
                limiter.release(RequestOutcome.SUCCESS)
            }
        }
        jobs.forEach { it.join() }
        assertEquals(2, maxInFlight)
    }

    @Test
    fun `throttling halves the limits and pauses every caller`() = runBlocking {
        val time = VirtualTime()
        val limiter = limiter(time, concurrency = 4, rate = 8.0)
        limiter.acquire()
        limiter.release(RequestOutcome.THROTTLED)
        assertEquals(2, limiter.currentConcurrency)
        assertEquals(4.0, limiter.currentRatePerSecond, 0.0001)

        val before = time.now
        limiter.acquire()
        // First cool-down is 2 s with ±20 % jitter.
        assertTrue("waited ${time.now - before}", time.now - before >= 1_600)
        limiter.release(RequestOutcome.SUCCESS)
    }

    @Test
    fun `limits never drop below the floor`() = runBlocking {
        val time = VirtualTime()
        val limiter = limiter(time, concurrency = 2, rate = 2.0)
        repeat(10) {
            limiter.acquire()
            limiter.release(RequestOutcome.THROTTLED)
        }
        assertEquals(1, limiter.currentConcurrency)
        assertEquals(1.0, limiter.currentRatePerSecond, 0.0001)
    }

    @Test
    fun `a success streak restores the limits up to the maximum`() = runBlocking {
        val time = VirtualTime()
        val limiter = limiter(time, concurrency = 4, rate = 8.0)
        limiter.acquire()
        limiter.release(RequestOutcome.THROTTLED)
        repeat(200) {
            limiter.acquire()
            limiter.release(RequestOutcome.SUCCESS)
        }
        assertEquals(4, limiter.currentConcurrency)
        assertEquals(8.0, limiter.currentRatePerSecond, 0.0001)
    }

    @Test
    fun `repeated errors shrink the limits gently`() = runBlocking {
        val time = VirtualTime()
        val limiter = limiter(time, concurrency = 5, rate = 8.0)
        repeat(2) {
            limiter.acquire()
            limiter.release(RequestOutcome.ERROR)
        }
        assertEquals(5, limiter.currentConcurrency)
        limiter.acquire()
        limiter.release(RequestOutcome.ERROR)
        assertEquals(4, limiter.currentConcurrency)
        assertEquals(6.0, limiter.currentRatePerSecond, 0.0001)
    }

    @Test
    fun `backoff grows exponentially and is capped`() {
        assertEquals(1_000L, backoffDelayMs(0, 1_000, 30_000, jitter = 0.0))
        assertEquals(2_000L, backoffDelayMs(1, 1_000, 30_000, jitter = 0.0))
        assertEquals(8_000L, backoffDelayMs(3, 1_000, 30_000, jitter = 0.0))
        assertEquals(30_000L, backoffDelayMs(10, 1_000, 30_000, jitter = 0.0))
        assertEquals(30_000L, backoffDelayMs(1_000, 1_000, 30_000, jitter = 0.0))
    }

    @Test
    fun `backoff jitter stays within bounds`() {
        val random = Random(7)
        repeat(500) {
            val delay = backoffDelayMs(2, 1_000, 30_000, jitter = 0.2, random = random)
            assertTrue("delay $delay", delay in 3_200L..4_800L)
        }
    }
}
