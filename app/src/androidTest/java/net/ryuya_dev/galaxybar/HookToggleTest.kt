package net.ryuya_dev.galaxybar

import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager.LayoutParams
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import java.util.function.Predicate
import kotlin.jvm.JvmStatic
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/* 着色エンジンの対象端末で、ロックを解除しモジュールを読み込んだ状態で実行する。 */
@SdkSuppress(minSdkVersion = 36)
@RunWith(AndroidJUnit4::class)
open class HookToggleTest {
    @Test
    open fun settingsSwitchUnhooksWithoutWaitingForScreenUnlock() {
        val context = InstrumentationRegistry.getInstrumentation().getTargetContext()
        val prefs = context.getSharedPreferences("config", 0)
        val status = context.getSharedPreferences("status", 0)
        val hadEnabled = prefs.contains("enabled")
        val enabled = prefs.getBoolean("enabled", false)
        try {
            var onAt = System.currentTimeMillis()
            prefs.edit().putBoolean("enabled", true).commit()
            HookToggleTest.awaitStatus(
                status,
                onAt,
                Predicate { s: String? -> activeHooks.containsMatchIn(s!!) },
            )
            var offAt = System.currentTimeMillis()
            ActivityScenario.launch(MainActivity::class.java).use { settings ->
                settings.onActivity({ activity ->
                    val master: com.google.android.material.materialswitch.MaterialSwitch =
                        activity.findViewById(R.id.module_enabled)
                    assertTrue(master.isChecked())
                    master.performClick()
                    assertFalse(master.isChecked())
                })
            }
            HookToggleTest.assertStopped(status, offAt)
            for (i in 0..7) {
                prefs.edit().putBoolean("enabled", true).commit()
                SystemClock.sleep(15)
                offAt = System.currentTimeMillis()
                prefs.edit().putBoolean("enabled", false).commit()
                SystemClock.sleep(15)
            }
            HookToggleTest.assertStopped(status, offAt)
            onAt = System.currentTimeMillis()
            prefs.edit().putBoolean("enabled", true).commit()
            val resumed =
                HookToggleTest.awaitStatus(
                    status,
                    onAt,
                    Predicate { s: String? -> activeHooks.containsMatchIn(s!!) },
                )
            assertTrue(resumed, resumed.contains(batteryStatus))
            assertTrue(resumed.endsWith("Last error: "))
        } finally {
            val edit = prefs.edit()
            if (hadEnabled) edit.putBoolean("enabled", enabled) else edit.remove("enabled")
            edit.commit()
        }
    }

    @Test
    open fun disablingDuringFadeUnhooksAndRejectsOldFramesAfterRapidToggles() {
        val context = InstrumentationRegistry.getInstrumentation().getTargetContext()
        val prefs = context.getSharedPreferences("config", 0)
        val status = context.getSharedPreferences("status", 0)
        val original = prefs.getAll()
        assertFalse(context.getSharedPreferences("guard", 0).getBoolean("blocked", false))
        prefs.edit().putInt("fade_ms", 500).putInt("hz", 30).putBoolean("enabled", true).commit()
        val pattern = Intent(context, PatternActivity::class.java).putExtra("pattern", 4)
        try {
            ActivityScenario.launch<android.app.Activity>(pattern).use { screen ->
                screen.onActivity({ activity ->
                    activity.getWindow().addFlags(LayoutParams.FLAG_KEEP_SCREEN_ON)
                })
                val active =
                    HookToggleTest.awaitStatus(
                        status,
                        0,
                        Predicate { s: String? ->
                            s!!.contains("Capture OK") && s!!.contains("fade callbacks: 1")
                        },
                    )
                assertTrue(activeHooks.containsMatchIn(active))
                assertFalse(active.contains("applied views: 0"))

                // 動く背景を維持したまま設定を変更する。スイッチ操作は別の試験で確認する。
                var offAt = System.currentTimeMillis()
                prefs.edit().putBoolean("enabled", false).commit()
                HookToggleTest.assertStopped(status, offAt)

                // SystemUI を再起動せず、キャプチャ待ちの状態で連続切り替えを行う。
                val restartAt = System.currentTimeMillis()
                prefs.edit().putBoolean("enabled", true).commit()
                HookToggleTest.awaitStatus(
                    status,
                    restartAt,
                    Predicate { s: String? ->
                        s!!.contains("Capture OK") && activeHooks.containsMatchIn(s)
                    },
                )
                for (i in 0..7) {
                    prefs.edit().putBoolean("enabled", false).commit()
                    SystemClock.sleep(15)
                    prefs.edit().putBoolean("enabled", true).commit()
                    SystemClock.sleep(15)
                }
                offAt = System.currentTimeMillis()
                prefs.edit().putBoolean("enabled", false).commit()
                HookToggleTest.assertStopped(status, offAt)

                val onAt = System.currentTimeMillis()
                prefs.edit().putBoolean("enabled", true).commit()
                val resumed =
                    HookToggleTest.awaitStatus(
                        status,
                        onAt,
                        Predicate { s: String? ->
                            s!!.contains("Capture OK") && s!!.contains("fade callbacks: 1")
                        },
                    )
                assertTrue(activeHooks.containsMatchIn(resumed))
                assertTrue(resumed, resumed.contains(batteryStatus))
                assertTrue(resumed.endsWith("Last error: "))
            }
        } finally {
            val edit = prefs.edit()
            for (key in arrayOf<String>("enabled", "fade_ms", "hz")) {
                val value = original.get(key)
                if (value is Boolean) edit.putBoolean(key, value)
                else if (value is Int) edit.putInt(key, value) else edit.remove(key)
            }
            edit.commit()
        }
    }

    companion object {
        private val activeHooks = Regex("Color hooks: [1-9][0-9]*;")
        private val batteryStatus = if (Build.VERSION.SDK_INT == 37) "Native battery:" else "Battery: synthetic draw OK"

        @JvmStatic
        private fun assertStopped(status: SharedPreferences, after: Long) {
            val stopped = Predicate { s: String? ->
                s!!.contains("module disabled") &&
                    s!!.contains(
                        "Color hooks: 0; fade callbacks: 0; fade targets: 0; applied views: 0"
                    )
            }
            val first = HookToggleTest.awaitStatus(status, after, stopped)
            // 停止後は次の通知が来なくてもよい。通常の報告周期を超えて同じフレームを維持する。
            val deadline = SystemClock.elapsedRealtime() + 2_250L
            do {
                SystemClock.sleep(100)
                val latest = status.getString("text", "")!!
                assertTrue(latest, stopped.test(latest))
                assertEquals("Capture must stop while OFF", frame(first), frame(latest))
                assertTrue(latest.endsWith("Last error: "))
            } while (SystemClock.elapsedRealtime() < deadline)
        }

        @JvmStatic
        private fun frame(status: String): String? {
            return status.substring(status.indexOf("Frame "), status.indexOf("; capture+analysis"))
        }

        @JvmStatic
        private fun awaitStatus(
            status: SharedPreferences,
            after: Long,
            expected: Predicate<String?>,
        ): String {
            val deadline: Long = SystemClock.elapsedRealtime() + 15000
            var latest: String = ""
            while (SystemClock.elapsedRealtime() < deadline) {
                latest = status.getString("text", "")!!
                if (status.getLong("time", 0) >= after && expected.test(latest)) return latest
                SystemClock.sleep(50)
            }
            throw AssertionError("SystemUI state did not arrive: " + latest)
        }
    }
}
