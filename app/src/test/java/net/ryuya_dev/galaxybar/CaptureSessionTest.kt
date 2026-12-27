package net.ryuya_dev.galaxybar

import org.junit.Assert.*
import org.junit.Test

class CaptureSessionTest {
    @Test
    fun idleStatusUsesTheCurrentIntervalAndPausesImmediately() {
        val pacing = StatusPacing()
        assertTrue(pacing.begin(0L, 0, null, minIntervalMs = 30_000L))
        pacing.finish(0L, null, true)
        for (now in listOf(2_000L, 10_000L, 29_999L)) {
            assertFalse(pacing.begin(now, 0, null, minIntervalMs = 30_000L))
        }
        assertTrue(pacing.begin(30_000L, 0, null, minIntervalMs = 30_000L))
        pacing.finish(30_000L, null, true)
        assertFalse(pacing.begin(31_999L, 0, null, minIntervalMs = 2_000L))
        assertFalse(pacing.begin(32_000L, 0, null, minIntervalMs = 30_000L))
        assertTrue(pacing.begin(32_000L, 0, null, minIntervalMs = 2_000L))
        pacing.finish(32_000L, null, true)
        assertTrue(pacing.begin(32_001L, 1, "hidden", minIntervalMs = 30_000L))
        pacing.finish(32_001L, "hidden", true)
        assertFalse(pacing.begin(62_001L, 1, "hidden", minIntervalMs = 30_000L))
    }

    @Test
    fun pausedAtThirtyHertzPublishesOnceAndSleepsUntilAnEvent() {
        val pacing = StatusPacing()
        assertTrue(pacing.begin(0, 0, null))
        pacing.finish(0, null, true)
        val pause = "hidden"
        assertTrue(pacing.begin(33, 1, pause))
        pacing.finish(33, pause, true)
        assertFalse(pacing.begin(34, 1, "rotation"))
        assertEquals(1999L, pacing.retryDelay(34))
        repeat(1800) { assertFalse(pacing.begin(66L + 33L * it, 1, pause)) }
        assertTrue(pacing.begin(61_000, 2, null))
        pacing.finish(61_000, null, true)
        assertFalse(pacing.begin(62_999, 2, null))
        assertTrue(pacing.begin(63_000, 2, null))
        pacing.finish(63_000, null, true)
        assertTrue(pacing.begin(63_001, 2, pause))

        val scheduled = mutableListOf<Long>()
        val wakeups = CaptureWakeups({ _, delay -> scheduled.add(delay) }, {}) {}
        wakeups.afterTurn(true, true, true, false, 33, waitingForVisibility = true)
        assertTrue(scheduled.isEmpty())
        wakeups.request()
        assertEquals(listOf(0L), scheduled)
    }

    @Test
    fun nativeBatteryNetworkSpeedAndFadeEachRequireRestorationExceptWhileFrozen() {
        val empty = emptySet<Any>()
        val applied = setOf(Any())
        fun needsRestore(
            battery: Boolean = false,
            speed: Boolean = false,
            fade: Boolean = false,
            scheduled: Boolean = false,
            frozen: Boolean = false,
        ) = needsTintRestore(
            emptyMap<Any, Any>(), empty, empty, empty,
            if (battery) applied else empty, if (speed) applied else empty,
            emptyMap<Any, Any>(), if (fade) applied else empty, scheduled, frozen,
        )
        assertFalse(needsRestore())
        assertTrue(needsRestore(battery = true))
        assertTrue(needsRestore(speed = true))
        assertTrue(needsRestore(fade = true))
        assertTrue(needsRestore(scheduled = true))
        assertFalse(needsRestore(battery = true, speed = true, fade = true, frozen = true))
    }

    @Test
    fun diagnosticFailuresBackOffWithoutStoppingCaptureAndOldErrorsAreIgnored() {
        val session = CaptureSession()
        val pacing = session.status
        var now = 0L
        for (delay in listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L)) {
            assertTrue(pacing.begin(now, session.epoch, "paused"))
            assertTrue(session.finishStatus(session.epoch, now, "paused", false))
            assertEquals(delay, pacing.retryDelay(now))
            now += delay
            assertFalse(pacing.begin(now - 1, session.epoch, "paused"))
        }
        assertFalse(session.stopped)
        assertEquals(0, session.errors)
        val stale = session.epoch
        session.invalidate()
        assertFalse(session.finishStatus(stale, now, "paused", false))
        assertEquals(0L, pacing.retryDelay(now))
        repeat(5) { assertFalse(session.recordFailure(stale)) }
        assertEquals(0, session.errors)
        repeat(5) { assertTrue(session.recordFailure(session.epoch)) }
        assertTrue(session.stopped)
        session.resetErrors()
        session.close()
        assertFalse(session.recordFailure(session.epoch))
        assertFalse(session.stopped)
    }
}
