/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.spotifysync

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** How a rate-limited request ended, which drives the limiter's adaptation. */
enum class RequestOutcome { SUCCESS, THROTTLED, ERROR }

/**
 * Caps both concurrency and request rate, and adapts both to how the remote service responds.
 *
 * Requests are spaced at least `1000 / rate` ms apart, so the rate cap holds no matter how many
 * callers are waiting. A throttling response halves concurrency and rate and pauses every caller
 * for an exponentially growing cool-down. Repeated errors shrink the limits more gently. A streak
 * of successes slowly restores them up to the configured maximum.
 *
 * [clock] and [sleep] are injectable so the behaviour can be tested with virtual time.
 */
class AdaptiveRateLimiter(
    private val maxConcurrency: Int = 5,
    private val maxPerSecond: Double = 8.0,
    private val minPerSecond: Double = 1.0,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val random: Random = Random.Default,
) {
    init {
        require(maxConcurrency >= 1) { "maxConcurrency must be >= 1" }
        require(maxPerSecond >= minPerSecond && minPerSecond > 0) { "invalid rate bounds" }
    }

    private val mutex = Mutex()
    private var concurrency = maxConcurrency
    private var rate = maxPerSecond
    private var inFlight = 0
    private var nextSlotAt = 0L
    private var cooldownUntil = 0L
    private var successStreak = 0
    private var consecutiveErrors = 0
    private var throttleLevel = 0

    val currentConcurrency: Int get() = concurrency
    val currentRatePerSecond: Double get() = rate

    /** Suspends until a request may start. Every successful call must be paired with [release]. */
    suspend fun acquire() {
        while (true) {
            val waitMs = mutex.withLock {
                val now = clock()
                when {
                    now < cooldownUntil -> cooldownUntil - now
                    inFlight >= concurrency -> POLL_INTERVAL_MS
                    now < nextSlotAt -> nextSlotAt - now
                    else -> {
                        inFlight++
                        nextSlotAt = now + (1000.0 / rate).toLong()
                        return
                    }
                }
            }
            sleep(max(1L, waitMs))
        }
    }

    suspend fun release(outcome: RequestOutcome) {
        mutex.withLock {
            inFlight = max(0, inFlight - 1)
            when (outcome) {
                RequestOutcome.SUCCESS -> {
                    consecutiveErrors = 0
                    if (++successStreak >= RECOVERY_STREAK) {
                        successStreak = 0
                        concurrency = min(maxConcurrency, concurrency + 1)
                        rate = min(maxPerSecond, rate * RECOVERY_FACTOR)
                        if (concurrency == maxConcurrency && rate == maxPerSecond) throttleLevel = 0
                    }
                }
                RequestOutcome.THROTTLED -> {
                    successStreak = 0
                    concurrency = max(1, concurrency / 2)
                    rate = max(minPerSecond, rate / 2)
                    val pause = backoffDelayMs(throttleLevel++, THROTTLE_BASE_MS, THROTTLE_MAX_MS, random = random)
                    cooldownUntil = max(cooldownUntil, clock() + pause)
                }
                RequestOutcome.ERROR -> {
                    successStreak = 0
                    if (++consecutiveErrors >= ERROR_STREAK) {
                        consecutiveErrors = 0
                        concurrency = max(1, concurrency - 1)
                        rate = max(minPerSecond, rate * ERROR_FACTOR)
                    }
                }
            }
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 25L
        const val RECOVERY_STREAK = 20
        const val RECOVERY_FACTOR = 1.25
        const val ERROR_STREAK = 3
        const val ERROR_FACTOR = 0.75
        const val THROTTLE_BASE_MS = 2_000L
        const val THROTTLE_MAX_MS = 60_000L
    }
}

/**
 * Exponential backoff: `base * 2^attempt`, capped at [maxMs], with ±[jitter] proportional
 * randomisation so parallel retries do not fire in lockstep.
 */
fun backoffDelayMs(
    attempt: Int,
    baseMs: Long,
    maxMs: Long,
    jitter: Double = 0.2,
    random: Random = Random.Default,
): Long {
    val exponent = attempt.coerceIn(0, 30)
    val raw = min(maxMs.toDouble(), baseMs.toDouble() * (1L shl exponent))
    val spread = raw * jitter
    val jittered = raw + if (spread > 0) random.nextDouble(-spread, spread) else 0.0
    return jittered.toLong().coerceIn(0L, maxMs)
}
