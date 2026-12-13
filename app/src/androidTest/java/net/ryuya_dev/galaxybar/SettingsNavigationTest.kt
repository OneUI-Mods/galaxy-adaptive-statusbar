package net.ryuya_dev.galaxybar

import android.view.*
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.tabs.TabLayout
import kotlin.jvm.JvmStatic
import org.junit.Assert.*
import org.junit.Test

/* タブ切り替えや画面の再作成をまたいで、設定とスクロール位置を確認する。 */
open class SettingsNavigationTest {
    @Test
    @SdkSuppress(minSdkVersion = 36)
    fun batterySwitchesSaveIndependentlyAcrossRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("config", 0)
        val statusKey = BatteryIconOnly.KEY
        val panelKey = BatteryIconOnly.QUICK_PANEL_KEY
        val original = prefs.all
        try {
            prefs.edit().putBoolean("enabled", true).remove(statusKey).remove(panelKey).apply()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    activity.findViewById<TabLayout>(R.id.settings_tabs).getTabAt(1)!!.select()
                    val status = activity.findViewById<MaterialSwitch>(R.id.battery_icon_only_status_bar)
                    val panel = activity.findViewById<MaterialSwitch>(R.id.battery_icon_only_quick_panel)
                    assertFalse(status.isChecked)
                    assertFalse(panel.isChecked)

                    status.performClick()
                    assertTrue(prefs.getBoolean(statusKey, false))
                    assertFalse(prefs.getBoolean(panelKey, false))
                    assertFalse(panel.isChecked)
                    panel.performClick()
                    assertTrue(prefs.getBoolean(statusKey, false))
                    assertTrue(prefs.getBoolean(panelKey, false))
                    status.performClick()
                    assertFalse(prefs.getBoolean(statusKey, true))
                    assertTrue(prefs.getBoolean(panelKey, false))
                }
                screen.recreate()
                screen.onActivity { activity ->
                    val status = activity.findViewById<MaterialSwitch>(R.id.battery_icon_only_status_bar)
                    val panel = activity.findViewById<MaterialSwitch>(R.id.battery_icon_only_quick_panel)
                    assertFalse(status.isChecked)
                    assertTrue(panel.isChecked)
                    panel.performClick()
                    assertFalse(prefs.getBoolean(statusKey, true))
                    assertFalse(prefs.getBoolean(panelKey, true))
                }
            }
        } finally {
            val edit = prefs.edit()
            for (key in listOf("enabled", statusKey, panelKey)) {
                val value = original[key] as? Boolean
                if (value == null) edit.remove(key) else edit.putBoolean(key, value)
            }
            edit.apply()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 36)
    fun masterSwitchesSyncImmediatelyAcrossTabs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("config", 0)
        val original = prefs.all["enabled"] as? Boolean
        try {
            prefs.edit().putBoolean("enabled", false).apply()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    val tabs = activity.findViewById<TabLayout>(R.id.settings_tabs)
                    val colors = activity.findViewById<MaterialSwitch>(R.id.module_enabled)
                    val grouping = activity.findViewById<View>(R.id.color_grouping)
                    assertSame(colors, shown(activity.window.decorView, MaterialSwitch::class.java))
                    tabs.getTabAt(1)!!.select()
                    val adjustments =
                        requireNotNull(shown(activity.window.decorView, MaterialSwitch::class.java))
                    assertNotSame(colors, adjustments)
                    assertEquals(activity.getString(R.string.enabled), adjustments.text.toString())
                    assertFalse(adjustments.isChecked)
                    assertTrue(adjustments.isEnabled)
                    assertFalse(grouping.isEnabled)

                    adjustments.performClick()
                    assertTrue(prefs.getBoolean("enabled", false))
                    assertTrue(colors.isChecked)
                    assertTrue(grouping.isEnabled)

                    tabs.getTabAt(0)!!.select()
                    colors.performClick()
                    assertFalse(prefs.getBoolean("enabled", true))
                    assertFalse(adjustments.isChecked)
                    assertTrue(adjustments.isEnabled)
                    assertFalse(grouping.isEnabled)
                }
            }
        } finally {
            val edit = prefs.edit()
            if (original == null) edit.remove("enabled") else edit.putBoolean("enabled", original)
            edit.apply()
        }
    }

    @Test
    open fun tabsRestoreSelectionAndPagePositionWithoutChangingSettings() {
        val context = InstrumentationRegistry.getInstrumentation().getTargetContext()
        val before = context.getSharedPreferences("config", 0).getAll()
        val scroll = intArrayOf(0)
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            screen.onActivity({ a ->
                val tabs: com.google.android.material.tabs.TabLayout =
                    a.findViewById(R.id.settings_tabs)
                assertEquals(4, tabs.getTabCount())
                assertEquals(0, tabs.getSelectedTabPosition())
                val page =
                    SettingsNavigationTest.shown(
                        a.getWindow().getDecorView(),
                        NestedScrollView::class.java,
                    )
                assertNotNull(page)
                page!!.scrollTo(0, 100000)
                scroll[0] = page!!.getScrollY()
                tabs.getTabAt(3)!!.select()
            })
            screen.recreate()
            screen.onActivity({ a ->
                val tabs: com.google.android.material.tabs.TabLayout =
                    a.findViewById(R.id.settings_tabs)
                assertEquals(3, tabs.getSelectedTabPosition())
                tabs.getTabAt(0)!!.select()
            })
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            screen.onActivity({ a ->
                assertEquals(
                    scroll[0],
                    SettingsNavigationTest.shown(
                            a.getWindow().getDecorView(),
                            NestedScrollView::class.java,
                        )!!
                        .getScrollY(),
                )
            })
            assertEquals(before, context.getSharedPreferences("config", 0).getAll())
        }
    }

    @Test
    open fun licenseSearchDetailsAndBackKeepTheQueryAndLicensePosition() {
        val scroll = intArrayOf(0)
        ActivityScenario.launch(LicensesActivity::class.java).use { screen ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            screen.onActivity({ a ->
                val search: com.google.android.material.textfield.TextInputEditText =
                    a.findViewById(R.id.license_search)
                search.setText("material")
                val list: ListView = a.findViewById(R.id.license_list)
                assertEquals(1, list.getAdapter().getCount())
            })
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            screen.onActivity({ a ->
                val list: ListView = a.findViewById(R.id.license_list)
                assertNotNull(list.getChildAt(0))
                list.getChildAt(0).performClick()
                val license: TextView = a.findViewById(R.id.license_text)
                assertTrue(license.getText().toString().contains("TERMS AND CONDITIONS"))
            })
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            screen.onActivity({ a ->
                val page =
                    SettingsNavigationTest.shown(
                        a.getWindow().getDecorView(),
                        NestedScrollView::class.java,
                    )
                page!!.scrollTo(0, 100000)
                scroll[0] = page!!.getScrollY()
                assertTrue(scroll[0] > 0)
                val tabs: com.google.android.material.tabs.TabLayout =
                    a.findViewById(R.id.settings_tabs)
                assertEquals(2, tabs.getTabCount())
                tabs.getTabAt(1)!!.select()
            })
            screen.recreate()
            screen.onActivity({ a ->
                val tabs: com.google.android.material.tabs.TabLayout =
                    a.findViewById(R.id.settings_tabs)
                assertEquals(1, tabs.getSelectedTabPosition())
                tabs.getTabAt(0)!!.select()
            })
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            screen.onActivity({ a ->
                assertEquals(
                    scroll[0],
                    SettingsNavigationTest.shown(
                            a.getWindow().getDecorView(),
                            NestedScrollView::class.java,
                        )!!
                        .getScrollY(),
                )
                a.onBackPressedDispatcher.onBackPressed()
                val search: com.google.android.material.textfield.TextInputEditText =
                    a.findViewById(R.id.license_search)
                assertEquals("material", search.getText().toString())
                val list: ListView = a.findViewById(R.id.license_list)
                assertEquals(1, list.getAdapter().getCount())
                search.setText("no-such-library-829403")
                assertEquals(0, list.getAdapter().getCount())
            })
        }
    }

    companion object {
        @JvmStatic
        private fun <T : View?> shown(node: View, type: Class<T>): T? {
            if (!node.isShown()) return null
            if (type.isInstance(node)) return type.cast(node)
            if (node is ViewGroup)
                for (i in 0 until node.getChildCount()) {
                    val found = SettingsNavigationTest.shown(node.getChildAt(i), type)
                    if (found != null) return found
                }
            return null
        }
    }
}
