package net.ryuya_dev.galaxybar

import dev.ryuya.xposedkit.AppCrashGuard
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.UnlockGate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashGuardTest {
    @get:Rule val folder = TemporaryFolder()

    private class UnlockSource {
        var unlocked = false
        var state = 0
        var registrations = 0
        var cancellations = 0
        var duringRegistration: () -> Unit = {}
        lateinit var signal: () -> Unit
        val published = mutableListOf<Int>()
        val errors = mutableListOf<Throwable>()

        val gate = UnlockPublishGate(
            isUnlocked = { unlocked },
            whenUnlocked = { ready ->
                UnlockGate.run(
                    isUnlocked = { unlocked },
                    subscribe = { check ->
                        registrations++
                        signal = check
                        duringRegistration()
                        CancelHandle { cancellations++ }
                    },
                    onUnlocked = ready,
                )
            },
            onPublish = { published.add(state) },
            onRegistrationError = { errors.add(it) },
        )
    }

    @Test
    fun unlockedPublishesEveryUpdateWithoutRegistering() {
        val source = UnlockSource()
        source.unlocked = true
        repeat(3) {
            source.state = it
            source.gate.publishWhenUnlocked()
        }
        assertEquals(listOf(0, 1, 2), source.published)
        assertEquals(0, source.registrations)
    }

    @Test
    fun lockedUpdatesShareOneRegistrationAndPublishOnlyTheLatestState() {
        val source = UnlockSource()
        repeat(3) {
            source.state = it
            source.gate.publishWhenUnlocked()
        }
        source.signal()
        assertTrue(source.published.isEmpty())
        assertEquals(1, source.registrations)
        source.unlocked = true
        source.signal()
        source.signal()
        assertEquals(listOf(2), source.published)
        assertEquals(1, source.cancellations)
        source.state = 3
        source.gate.publishWhenUnlocked()
        assertEquals(listOf(2, 3), source.published)
    }

    @Test
    fun unlockDuringRegistrationWithoutBroadcastPublishesAndClearsWait() {
        val source = UnlockSource()
        source.duringRegistration = { source.unlocked = true }
        source.gate.publishWhenUnlocked()
        assertEquals(listOf(0), source.published)
        assertEquals(1, source.cancellations)
        source.signal()
        assertEquals(listOf(0), source.published)

        // 同期完了したハンドルが残っていると、次の待機を登録できない。
        source.unlocked = false
        source.duringRegistration = {}
        source.gate.publishWhenUnlocked()
        assertEquals(2, source.registrations)
        source.gate.retire()
        assertEquals(2, source.cancellations)
    }

    @Test
    fun immediatePublishBeforeDelayedBroadcastCancelsTheOldWait() {
        val source = UnlockSource()
        source.gate.publishWhenUnlocked()
        source.unlocked = true
        source.state = 1
        source.gate.publishWhenUnlocked()
        assertEquals(1, source.cancellations)
        source.signal()
        assertEquals(listOf(1), source.published)
    }

    @Test
    fun retirementCancelsWaitAndRejectsLateSignalsAndNewRequests() {
        val source = UnlockSource()
        source.gate.publishWhenUnlocked()
        source.gate.retire()
        source.gate.retire()
        source.gate.publishWhenUnlocked()
        assertEquals(1, source.registrations)
        assertEquals(1, source.cancellations)
        source.unlocked = true
        source.signal()
        source.gate.publishWhenUnlocked()
        assertTrue(source.published.isEmpty())
    }

    @Test
    fun retirementWhileRegistrationIsInProgressCancelsTheReturnedHandle() {
        val source = UnlockSource()
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        source.duringRegistration = {
            started.countDown()
            check(resume.await(5, TimeUnit.SECONDS))
        }
        val registering = FutureTask { source.gate.publishWhenUnlocked() }
        thread(isDaemon = true) { registering.run() }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            source.gate.publishWhenUnlocked()
            source.gate.retire()
        } finally {
            resume.countDown()
        }
        registering.get(5, TimeUnit.SECONDS)
        assertTrue(source.errors.isEmpty())
        assertEquals(1, source.registrations)
        assertEquals(1, source.cancellations)
        source.unlocked = true
        source.signal()
        assertTrue(source.published.isEmpty())
    }

    @Test
    fun retirementDuringSynchronousUnlockSuppressesPendingPublish() {
        val source = UnlockSource()
        source.duringRegistration = {
            source.unlocked = true
            source.signal()
            source.gate.retire()
        }
        source.gate.publishWhenUnlocked()
        assertTrue(source.errors.isEmpty())
        assertTrue(source.published.isEmpty())
        assertEquals(1, source.cancellations)
    }

    @Test
    fun registrationFailureIsReportedAndNextRequestCanRetry() {
        val source = UnlockSource()
        val failure = IllegalStateException("登録失敗")
        source.duringRegistration = { throw failure }
        source.gate.publishWhenUnlocked()
        assertEquals(listOf(failure), source.errors)
        assertTrue(source.published.isEmpty())
        source.duringRegistration = {}
        source.gate.publishWhenUnlocked()
        assertEquals(2, source.registrations)
        source.unlocked = true
        source.signal()
        assertEquals(listOf(0), source.published)
        assertEquals(1, source.cancellations)
    }

    @Test
    fun onlyANewResetTokenReleasesStartupProtection() {
        val token = "292713db-0410-4172-9df5-d57794e17510"
        val replacement = "292713db-0410-4172-9df5-d57794e17511"
        val file = folder.newFile()
        val startup = AppCrashGuard(file.name, "GalaxyBar", onWarn = { _, _ -> })
        fun begin(reset: String) = startup.beginAttempt(
            file, BuildConfig.VERSION_CODE, "host", CrashGuard.resetEpochFor(reset), 1_000L,
        )

        assertEquals(0L, CrashGuard.resetEpochFor(""))
        assertTrue(CrashGuard.resetEpochFor(token) > 0L)
        repeat(startup.maxStrikes) { assertTrue(begin(token)) }
        assertFalse(begin(token))
        assertFalse(begin(""))
        assertTrue(begin(replacement))
        startup.markHealthy(file, BuildConfig.VERSION_CODE, "host", CrashGuard.resetEpochFor(replacement))
        repeat(startup.maxStrikes) { assertTrue(begin(replacement)) }
    }
}
