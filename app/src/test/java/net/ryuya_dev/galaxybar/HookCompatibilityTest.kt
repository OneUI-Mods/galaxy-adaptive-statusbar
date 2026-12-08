package net.ryuya_dev.galaxybar

import org.junit.Assert.*
import org.junit.Test

open class HookCompatibilityTest {
    @Test
    open fun samsungAndroid16And17AllowAnyBuildWithoutHardcodedBuildLock() {
        assertEquals(HookCompatibility.Platform.ANDROID_16, HookCompatibility.platform(36))
        assertEquals(HookCompatibility.Platform.ANDROID_17, HookCompatibility.platform(37))
        assertEquals(HookCompatibility.Platform.ANDROID_17, HookCompatibility.platform(38))
        assertTrue(HookCompatibility.supports(36, "samsung", "SM-S948Q", "m3q", Android16Hooks.BUILD))
        assertTrue(HookCompatibility.supports(36, "samsung", "other", "other", "any-a16-build"))
        assertTrue(HookCompatibility.supports(37, "samsung", "SM-S948Q", "m3q", Android17Hooks.BUILD))
        assertTrue(HookCompatibility.supports(37, "samsung", "SM-S948Q", "m3q", Android17Hooks.BZJC_BUILD))
        assertTrue(HookCompatibility.supports(37, "samsung", "SM-S948Q", "m3q", "CP2A.260605.016.S948QOPS1BZK6"))
        assertTrue(HookCompatibility.supports(37, "samsung", "other", "other", "future-ota-build"))
        // メーカー名縛り撤廃後は他メーカー名でも対象 SDK なら契約検証へ進める。
        assertTrue(HookCompatibility.supports(37, "other", "SM-S948Q", "m3q", Android17Hooks.BUILD))
        assertTrue(HookCompatibility.supports(36, "other", "SM-S948Q", "m3q", Android16Hooks.BUILD))
        assertTrue(Android17Hooks.isCandidate(37, "Samsung"))
        assertTrue(Android17Hooks.isCandidate(37, "other"))
        assertFalse(Android17Hooks.isCandidate(36, "Samsung"))
    }

    @Test
    open fun olderSdkIsRejected() {
        assertEquals(HookCompatibility.Platform.UNSUPPORTED, HookCompatibility.platform(35))
        assertFalse(HookCompatibility.supports(35, "samsung", "SM-S948Q", "m3q", Android16Hooks.BUILD))
    }

    @Test
    open fun launcherVersionAcceptsUpdatedVersionsOnSupportedPlatforms() {
        assertTrue(HookCompatibility.matchesLauncherVersion(36, 1750305027L))
        assertTrue(HookCompatibility.matchesLauncherVersion(37, 1800705053L))
        assertTrue(HookCompatibility.matchesLauncherVersion(37, 1900000000L))
        assertTrue(HookCompatibility.matchesLauncherVersion(38, 1900000000L))
        assertFalse(HookCompatibility.matchesLauncherVersion(35, 1800705053L))
        assertFalse(HookCompatibility.matchesLauncherVersion(37, 0L))
    }

    @Test
    open fun taskSceneRelocationIsVersionSpecific() {
        assertEquals(
            "com.honeyspace.ui.common.taskScene.TaskSceneView",
            HookCompatibility.taskSceneView(36),
        )
        assertEquals(
            "com.honeyspace.common.taskscene.TaskSceneView",
            HookCompatibility.taskSceneView(37),
        )
        assertEquals(
            "com.honeyspace.common.taskscene.TaskSceneData",
            HookCompatibility.taskSceneData(37),
        )
    }

    @Test
    open fun removedAndroid17EndMethodIsNotRegistered() {
        assertArrayEquals(
            arrayOf<String>("end", "finish"),
            HookCompatibility.playerFinishMethods(36),
        )
        assertArrayEquals(arrayOf<String>("finish"), HookCompatibility.playerFinishMethods(37))
    }
}
