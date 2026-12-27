package com.oak404.redcast.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil

/**
 * Whether a request is for what the viewer is looking at now or for something that can wait.
 * Set it around background work with `withContext(ApiPriority.background)`; requests without
 * it count as foreground.
 */
class ApiPriority private constructor(val isBackground: Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ApiPriority> {
        val foreground = ApiPriority(false)
        val background = ApiPriority(true)
    }

    override fun toString() = if (isBackground) "background" else "foreground"
}

/**
 * The one door every RedGIFs API request goes through.
 *
 * - **Pacing.** Requests spend from a budget of so many per second. What the viewer is waiting
 *   for (the page on screen) and background work (new-clip counts, tag sizes) have budgets and
 *   in-flight slots of their own, and background work also stands aside while any foreground
 *   request waits, so it can never hold up the page on screen.
 * - **Cooling off.** A 429 closes the door for everyone: nothing goes out until the wait the
 *   site asked for has passed, and then traffic comes back slowly (one at a time, budgets
 *   starting nearly empty), so a limited client stops sending instead of each request finding out
 *   for itself.
 *
 * Time comes from [nowMs] (monotonic) and waits use coroutine delays, so tests run it on
 * virtual time without sleeping.
 */
class ApiGate(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val limits: Limits = Limits(),
) {

    data class Limits(
        val foregroundPerSecond: Double = 4.0,
        val foregroundBurst: Int = 8,
        val maxInFlight: Int = 4,
        val backgroundPerSecond: Double = 1.0,
        val backgroundBurst: Int = 2,
        val maxBackgroundInFlight: Int = 2,
        /** How long to stop when a 429 gives no Retry-After; doubled for each one in a row. */
        val defaultCoolOffMs: Long = 30_000,
        /** The longest stop, whatever the site asks. */
        val maxCoolOffMs: Long = 120_000,
        val minCoolOffMs: Long = 1_000,
        /** After a stop, only [rampInFlight] request at a time, and no bursts, for this long. */
        val rampMs: Long = 10_000,
        val rampInFlight: Int = 1,
    )

    /** Tokens that refill at [perMs] up to a burst, from the end of the latest stop at the earliest. */
    private inner class Budget(private val perMs: Double, private val burst: Int) {
        private var tokens = burst.toDouble()
        private var refilledAt = Long.MIN_VALUE / 4

        /** Spends a token and returns 0, or returns the ms until one will be there. */
        fun take(now: Long, ramping: Boolean): Long {
            val from = maxOf(refilledAt, coolUntil)
            val cap = if (ramping) 1.0 else burst.toDouble()
            if (now > from) tokens = minOf(cap, tokens + (now - from) * perMs)
            refilledAt = now
            if (tokens >= 1.0) {
                tokens -= 1.0
                return 0
            }
            return ceil((1.0 - tokens) / perMs).toLong().coerceAtLeast(1)
        }

        /** Leaves one token, so after a stop one request goes at once and the rest at the steady rate. */
        fun drain() {
            tokens = 1.0
        }
    }

    private val lock = Any()
    private var coolUntil = Long.MIN_VALUE / 4
    private var strikes = 0
    private var foregroundInFlight = 0
    private var backgroundInFlight = 0
    private var foregroundWaiting = 0
    private val foreground = Budget(limits.foregroundPerSecond / 1000, limits.foregroundBurst)
    private val background = Budget(limits.backgroundPerSecond / 1000, limits.backgroundBurst)

    // Bumped whenever a waiting request might now go: a slot freed, a stop begun, a foreground
    // request no longer waiting.
    private val changes = MutableStateFlow(0L)

    private val _coolingOffUntil = MutableStateFlow<Long?>(null)

    /** While stopped by a 429, when requests go again, in wall-clock ms; null otherwise. */
    val coolingOffUntil: StateFlow<Long?> = _coolingOffUntil.asStateFlow()

    /** Runs [block] once the budget, the slots and any stop allow, at [priority] or the caller's. */
    suspend fun <T> withPermit(priority: ApiPriority? = null, block: suspend () -> T): T {
        val isBackground = (priority ?: currentCoroutineContext()[ApiPriority])?.isBackground == true
        acquire(isBackground)
        try {
            return block()
        } finally {
            synchronized(lock) { if (isBackground) backgroundInFlight-- else foregroundInFlight-- }
            changes.update { it + 1 }
        }
    }

    /** RedGIFs answered 429; [retryAfterSec] is its Retry-After, or null without a usable one. */
    fun onRateLimited(retryAfterSec: Int?) {
        synchronized(lock) {
            strikes++
            val asked = retryAfterSec?.takeIf { it >= 0 }?.let { it * 1000L }
                ?: (limits.defaultCoolOffMs shl (strikes - 1).coerceAtMost(MAX_DOUBLINGS))
            val wait = asked.coerceIn(limits.minCoolOffMs, limits.maxCoolOffMs)
            val until = nowMs() + wait
            if (until > coolUntil) {
                coolUntil = until
                _coolingOffUntil.value = wallMs() + wait
            }
            foreground.drain()
            background.drain()
        }
        changes.update { it + 1 }
    }

    /** A request got through, so the next missing Retry-After starts from the default again. */
    fun onSuccess() {
        synchronized(lock) { strikes = 0 }
    }

    private suspend fun acquire(isBackground: Boolean) {
        if (!isBackground) synchronized(lock) { foregroundWaiting++ }
        try {
            while (true) {
                val seen = changes.value
                val waitMs = synchronized(lock) { tryTake(isBackground) }
                if (waitMs == 0L) return
                withTimeoutOrNull(waitMs) { changes.first { it != seen } }
            }
        } finally {
            if (!isBackground) {
                synchronized(lock) { foregroundWaiting-- }
                changes.update { it + 1 }
            }
        }
    }

    /** Takes a slot and a token and returns 0, or returns how long to wait before trying again. */
    private fun tryTake(isBackground: Boolean): Long {
        val now = nowMs()
        if (now < coolUntil) return coolUntil - now
        if (_coolingOffUntil.value != null) _coolingOffUntil.value = null

        val ramping = now < coolUntil + limits.rampMs
        val untilRampEnds = if (ramping) coolUntil + limits.rampMs - now else FOREVER
        if (ramping && foregroundInFlight + backgroundInFlight >= limits.rampInFlight) return untilRampEnds
        if (isBackground) {
            // Woken again when the foreground request stops waiting.
            if (foregroundWaiting > 0) return FOREVER
            if (backgroundInFlight >= limits.maxBackgroundInFlight) return untilRampEnds
        } else if (foregroundInFlight >= limits.maxInFlight) {
            return untilRampEnds
        }
        val wait = (if (isBackground) background else foreground).take(now, ramping)
        if (wait > 0) return wait
        if (isBackground) backgroundInFlight++ else foregroundInFlight++
        return 0
    }

    private companion object {
        const val FOREVER = Long.MAX_VALUE
        const val MAX_DOUBLINGS = 3
    }
}
