package net.ryuya_dev.galaxybar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureIntervalPolicyTest {
    private val baseIntervals = mapOf(5 to 200L, 10 to 100L, 15 to 66L, 30 to 33L)

    @Test
    fun onlySupportedRatesAreAccepted() {
        for (hz in baseIntervals.keys) assertEquals(hz, CaptureIntervalPolicy.sanitizeHz(hz))
        for (hz in listOf(Int.MIN_VALUE, -1, 0, 1, 6, 20, 60, Int.MAX_VALUE)) {
            assertEquals(10, CaptureIntervalPolicy.sanitizeHz(hz))
            assertEquals(100L, CaptureIntervalPolicy.intervalMs(hz, 0, false, false, false))
        }
    }

    @Test
    fun normalModeSlowsInStagesAtEveryConfiguredRate() {
        for ((hz, baseMs) in baseIntervals) {
            val intervals = mapOf(
                0 to baseMs, 5 to baseMs,
                6 to 250L, 11 to 250L,
                12 to 500L, 19 to 500L,
                20 to 1_000L, 29 to 1_000L,
                30 to 2_000L, 1_000 to 2_000L,
            )
            for ((frames, expected) in intervals) {
                assertEquals(
                    "hz=$hz, frames=$frames",
                    expected,
                    CaptureIntervalPolicy.intervalMs(hz, frames, false, false, false),
                )
            }
        }
    }

    @Test
    fun motionIgnoresIdleAndProtectionButRespectsThePowerSaveLimit() {
        for ((hz, baseMs) in baseIntervals) {
            for (protectedContent in listOf(false, true)) {
                assertEquals(
                    baseMs,
                    CaptureIntervalPolicy.intervalMs(hz, 1_000, true, false, protectedContent),
                )
                assertEquals(
                    if (hz == 5) 200L else 100L,
                    CaptureIntervalPolicy.intervalMs(hz, 1_000, true, true, protectedContent),
                )
            }
        }
    }

    @Test
    fun protectedContentIsCheckedOncePerSecondEvenAfterLongIdle() {
        for (hz in baseIntervals.keys) {
            for (powerSave in listOf(false, true)) {
                for (frames in listOf(0, 6, 12, 30, 1_000)) {
                    assertEquals(
                        1_000L,
                        CaptureIntervalPolicy.intervalMs(hz, frames, false, powerSave, true),
                    )
                }
            }
        }
    }

    @Test
    fun powerSaveReachesTheLongestIntervalAfterTwelveUnchangedFrames() {
        for (hz in baseIntervals.keys) {
            for (frames in 0..1_000) {
                val expected = when (frames) {
                    in 0..5 -> 200L
                    in 6..11 -> 1_000L
                    else -> 2_000L
                }
                assertEquals(
                    "hz=$hz, frames=$frames",
                    expected,
                    CaptureIntervalPolicy.intervalMs(hz, frames, false, true, false),
                )
            }
        }
    }

    @Test
    fun unchangedCountSaturatesWithoutOverflowAndResetsOnChange() {
        assertEquals(1, CaptureIntervalPolicy.nextUnchangedFrames(0, true))
        assertEquals(6, CaptureIntervalPolicy.nextUnchangedFrames(5, true))
        for (frames in listOf(999, 1_000, 1_001, Int.MAX_VALUE)) {
            assertEquals(1_000, CaptureIntervalPolicy.nextUnchangedFrames(frames, true))
            assertEquals(0, CaptureIntervalPolicy.nextUnchangedFrames(frames, false))
        }
    }

    @Test
    fun onlyIdleActiveCapturesWithoutDebugDelayStatusUpdates() {
        for (frames in listOf(0, 5, 6, 1_000)) {
            assertEquals(
                if (frames < 6) 2_000L else 30_000L,
                CaptureIntervalPolicy.statusMinIntervalMs(frames, false, false, false),
            )
            assertEquals(2_000L, CaptureIntervalPolicy.statusMinIntervalMs(frames, true, false, false))
            assertEquals(2_000L, CaptureIntervalPolicy.statusMinIntervalMs(frames, false, true, false))
            assertEquals(2_000L, CaptureIntervalPolicy.statusMinIntervalMs(frames, false, false, true))
        }
    }

    @Test
    fun systemTintOnlyWakesSlowedCaptures() {
        assertFalse(CaptureIntervalPolicy.shouldWakeOnIdleSystemTintChange(0))
        assertFalse(CaptureIntervalPolicy.shouldWakeOnIdleSystemTintChange(5))
        assertTrue(CaptureIntervalPolicy.shouldWakeOnIdleSystemTintChange(6))
        assertTrue(CaptureIntervalPolicy.shouldWakeOnIdleSystemTintChange(1_000))
    }
}
