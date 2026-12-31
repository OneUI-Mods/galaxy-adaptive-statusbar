package net.ryuya_dev.galaxybar

import android.graphics.RectF
import net.ryuya_dev.galaxybar.hook.HookCallback
import net.ryuya_dev.galaxybar.hook.Hooks
import net.ryuya_dev.galaxybar.hook.RegistrationTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LauncherMotionTest {
    private open class PhonePlayer {
        fun `catch`(rect: RectF, animate: Boolean) {}
    }

    private class TabletPlayer {
        fun `catch`(rect: RectF) {}
    }

    private class OverloadedPlayer : PhonePlayer() {
        fun `catch`(rect: RectF) {}
    }

    private class UnsupportedPlayer {
        fun `catch`(rect: RectF, animate: Boolean?) {}
        fun `catch`(rect: RectF): Boolean = false
    }

    private val framework = RegistrationTest.Framework()
    private val gesture = object : HookCallback() {}
    private val phoneMethod = PhonePlayer::class.java.getDeclaredMethod(
        "catch", RectF::class.java, Boolean::class.javaPrimitiveType,
    )

    @Before
    fun attachFramework() = Hooks.attach(framework.api(102))

    @Test
    fun registersTwoArgumentCatchOnPhone() {
        LauncherMotion.hookPlayerCatch(PhonePlayer::class.java, gesture)
        assertEquals(phoneMethod, framework.registered.single())
    }

    @Test
    fun registersSingleArgumentCatchOnTablet() {
        val player = TabletPlayer::class.java
        val handle = LauncherMotion.hookPlayerCatch(player, gesture)
        assertEquals(player.getDeclaredMethod("catch", RectF::class.java), framework.registered.single())
        handle.unhook()
        assertEquals(framework.registered, framework.unhookAttempts)
    }

    @Test
    fun prefersTwoArgumentsEvenWhenInheritedAndRegistersOnlyOnce() {
        LauncherMotion.hookPlayerCatch(OverloadedPlayer::class.java, gesture)
        assertEquals(phoneMethod, framework.registered.single())
    }

    @Test
    fun rejectsBoxedBooleanAndNonVoidOverloads() {
        val failure = assertThrows(IllegalStateException::class.java) {
            LauncherMotion.hookPlayerCatch(UnsupportedPlayer::class.java, gesture)
        }
        assertTrue(failure.message.orEmpty().contains("UnsupportedPlayer.catch"))
        assertTrue(framework.registered.isEmpty())
    }

    @Test
    fun registrationFailureDoesNotRetryAnotherOverload() {
        framework.failAt = 0
        val failure = assertThrows(IllegalStateException::class.java) {
            LauncherMotion.hookPlayerCatch(OverloadedPlayer::class.java, gesture)
        }
        assertEquals("simulated registration failure", failure.message)
        assertEquals(1, framework.ids.size)
    }
}
