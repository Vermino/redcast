package com.oak404.redcast

import com.oak404.redcast.data.ApiGate
import com.oak404.redcast.data.ApiPriority
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gate on virtual time: nothing here sleeps. */
@OptIn(ExperimentalCoroutinesApi::class)
class ApiGateTest {

    private fun TestScope.gate(limits: ApiGate.Limits = ApiGate.Limits()) =
        ApiGate(nowMs = { testScheduler.currentTime }, wallMs = { 1_000_000 + testScheduler.currentTime }, limits = limits)

    @Test
    fun aRateLimitHoldsEveryRequestUntilItsWaitIsOver() = runTest {
        val gate = gate()
        gate.onRateLimited(5)
        assertEquals(1_005_000L, gate.coolingOffUntil.value)

        var sentAt = -1L
        launch { gate.withPermit { sentAt = testScheduler.currentTime } }
        advanceTimeBy(4_999)
        assertEquals(-1L, sentAt)
        advanceTimeBy(2)
        assertEquals(5_000L, sentAt)
        assertNull(gate.coolingOffUntil.value)
    }

    @Test
    fun aMissingRetryAfterWaitsTheDefaultDoublingEachTimeUpToTheCap() = runTest {
        val gate = gate(ApiGate.Limits(defaultCoolOffMs = 30_000, maxCoolOffMs = 100_000))
        gate.onRateLimited(null)
        assertEquals(1_030_000L, gate.coolingOffUntil.value)
        gate.onRateLimited(null)
        assertEquals(1_060_000L, gate.coolingOffUntil.value)
        gate.onRateLimited(null)
        assertEquals(1_100_000L, gate.coolingOffUntil.value)
        // A site asking for an hour still only gets the cap.
        gate.onRateLimited(3_600)
        assertEquals(1_100_000L, gate.coolingOffUntil.value)
    }

    @Test
    fun aSuccessStartsTheDefaultOver() = runTest {
        val gate = gate(ApiGate.Limits(defaultCoolOffMs = 10_000))
        gate.onRateLimited(null)
        gate.onSuccess()
        advanceTimeBy(20_000)
        gate.onRateLimited(null)
        assertEquals(1_000_000L + 30_000, gate.coolingOffUntil.value)
    }

    @Test
    fun trafficComesBackOneAtATimeAfterAStop() = runTest {
        val gate = gate(ApiGate.Limits(maxInFlight = 4, rampMs = 10_000, rampInFlight = 1))
        gate.onRateLimited(1)
        var running = 0
        repeat(3) { launch { gate.withPermit { running++; awaitCancellation() } } }
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(1, running)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(3, running)
        coroutineContext.cancelChildren()
    }

    @Test
    fun withoutAStopRequestsGoAtOnce() = runTest {
        val gate = gate()
        var done = false
        launch { gate.withPermit { done = true } }
        runCurrent()
        assertTrue(done)
        assertFalse(testScheduler.currentTime > 0)
    }

    @Test
    fun requestsArePacedAfterTheFirstBurst() = runTest {
        val gate = gate(ApiGate.Limits(foregroundPerSecond = 4.0, foregroundBurst = 8, maxInFlight = 100))
        val sentAt = mutableListOf<Long>()
        repeat(12) { launch { gate.withPermit { sentAt += testScheduler.currentTime } } }
        advanceTimeBy(5_000)
        assertEquals(listOf(0L, 0, 0, 0, 0, 0, 0, 0, 250, 500, 750, 1000), sentAt)
    }

    @Test
    fun backgroundWorkNeverDelaysThePageOnScreen() = runTest {
        val gate = gate()
        // A pile of background work, each request slow to answer.
        repeat(20) {
            launch(ApiPriority.background) { gate.withPermit { delay(3_000) } }
        }
        advanceTimeBy(1_500)
        // Then the viewer opens a page: four requests, all of which go out at once.
        val sentAt = mutableListOf<Long>()
        repeat(4) { launch { gate.withPermit { sentAt += testScheduler.currentTime } } }
        runCurrent()
        assertEquals(List(4) { 1_500L }, sentAt)
        coroutineContext.cancelChildren()
    }

    @Test
    fun backgroundWorkWaitsWhileThePageOnScreenIsWaiting() = runTest {
        val gate = gate(ApiGate.Limits(foregroundPerSecond = 4.0, foregroundBurst = 8, maxInFlight = 100))
        val foregroundDone = mutableListOf<Long>()
        repeat(12) { launch { gate.withPermit { foregroundDone += testScheduler.currentTime } } }
        var backgroundAt = -1L
        launch(ApiPriority.background) { gate.withPermit { backgroundAt = testScheduler.currentTime } }
        advanceTimeBy(5_000)
        assertEquals(1_000L, foregroundDone.last())
        assertTrue("background went at $backgroundAt", backgroundAt >= foregroundDone.last())
    }

    @Test
    fun aRateLimitHoldsBackgroundWorkToo() = runTest {
        val gate = gate()
        gate.onRateLimited(2)
        var sentAt = -1L
        launch(ApiPriority.background) { gate.withPermit { sentAt = testScheduler.currentTime } }
        advanceTimeBy(5_000)
        assertTrue("sent at $sentAt", sentAt >= 2_000)
    }

    private fun kotlin.coroutines.CoroutineContext.cancelChildren() =
        this[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
}
