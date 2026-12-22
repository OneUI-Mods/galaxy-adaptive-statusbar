package net.ryuya_dev.galaxybar

import dev.ryuya.xposedkit.AppCrashGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashGuardTest {
    @get:Rule val folder = TemporaryFolder()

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
