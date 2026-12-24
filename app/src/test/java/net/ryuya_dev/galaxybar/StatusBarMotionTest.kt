package net.ryuya_dev.galaxybar

import android.content.pm.PackageManager
import android.os.Process
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBarMotionTest {
    @Test
    fun resolvesInstalledLauncherAndFallsBackOnlyForMissingPackage() {
        assertEquals(10234, StatusBarMotion.resolveLauncherUid { 10234 })
        val missing = StatusBarMotion.resolveLauncherUid { throw PackageManager.NameNotFoundException() }
        assertEquals(Process.INVALID_UID, missing)
        assertThrows(SecurityException::class.java) {
            StatusBarMotion.resolveLauncherUid { throw SecurityException() }
        }
    }

    @Test
    fun onlyMatchingNonNegativeLauncherUidIsAuthorized() {
        assertTrue(StatusBarMotion.isAuthorizedCaller(10234, 10234))
        assertFalse(StatusBarMotion.isAuthorizedCaller(10235, 10234))
        assertFalse(StatusBarMotion.isAuthorizedCaller(Process.INVALID_UID, 10234))
        for (invalid in listOf(Process.INVALID_UID, -2, Int.MIN_VALUE)) {
            assertFalse(StatusBarMotion.isAuthorizedCaller(invalid, invalid))
            assertFalse(StatusBarMotion.isAuthorizedCaller(10234, invalid))
        }
    }
}
