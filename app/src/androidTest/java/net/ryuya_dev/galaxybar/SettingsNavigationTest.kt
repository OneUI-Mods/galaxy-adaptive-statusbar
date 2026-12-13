package net.ryuya_dev.galaxybar

import android.content.SharedPreferences
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.children
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import org.junit.Assert.*
import org.junit.Test

/** 固定領域、設定の連動、ページごとの表示復元を確認する。 */
open class SettingsNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val prefs = instrumentation.targetContext.getSharedPreferences("config", 0)

    private fun withSettings(vararg keys: String, test: (SharedPreferences.Editor) -> Unit) {
        val original = prefs.all
        try {
            test(prefs.edit().putBoolean("enabled", true))
        } finally {
            val edit = prefs.edit()
            for (key in keys.toList() + "enabled") {
                when (val value = original[key]) {
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Float -> edit.putFloat(key, value)
                    is String -> edit.putString(key, value)
                    null -> edit.remove(key)
                    else -> error(key)
                }
            }
            edit.commit()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 36)
    fun batteryFiltersSaveIndependentlyAcrossRecreation() {
        val barKey = BatteryIconOnly.KEY
        val panelKey = BatteryIconOnly.QUICK_PANEL_KEY
        withSettings(barKey, panelKey) { edit ->
            edit.remove(barKey).remove(panelKey).apply()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                fun verify(activity: MainActivity, bar: Boolean, panel: Boolean, label: Int) {
                    val status = activity.findViewById<Chip>(R.id.battery_icon_only_status_bar)
                    val quick = activity.findViewById<Chip>(R.id.battery_icon_only_quick_panel)
                    val summary = activity.findViewById<TextView>(R.id.battery_icon_only_summary)
                    assertEquals(bar, status.isChecked)
                    assertEquals(panel, quick.isChecked)
                    assertEquals(bar, prefs.getBoolean(barKey, false))
                    assertEquals(panel, prefs.getBoolean(panelKey, false))
                    assertFalse(status.isSaveEnabled)
                    assertFalse(quick.isSaveEnabled)
                    assertEquals(activity.getString(label), summary.text.toString())
                }
                screen.onActivity { activity ->
                    activity.findViewById<TabLayout>(R.id.settings_tabs).getTabAt(1)!!.select()
                    val status = activity.findViewById<Chip>(R.id.battery_icon_only_status_bar)
                    val panel = activity.findViewById<Chip>(R.id.battery_icon_only_quick_panel)
                    verify(activity, false, false, R.string.battery_hidden_none)
                    status.performClick()
                    verify(activity, true, false, R.string.battery_hidden_bar)
                    panel.performClick()
                    verify(activity, true, true, R.string.battery_hidden_both)
                    status.performClick()
                    verify(activity, false, true, R.string.battery_hidden_panel)
                }
                screen.recreate()
                screen.onActivity { activity ->
                    verify(activity, false, true, R.string.battery_hidden_panel)
                    activity.findViewById<Chip>(R.id.battery_icon_only_quick_panel).performClick()
                    verify(activity, false, false, R.string.battery_hidden_none)
                }
            }
        }
    }

    @Test
    fun oneFixedMasterControlsAllFeaturePages() {
        withSettings { edit ->
            edit.putBoolean("enabled", false).apply()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    val tabs = activity.findViewById<TabLayout>(R.id.settings_tabs)
                    val master = activity.findViewById<MaterialSwitch>(R.id.module_enabled)
                    val root = activity.window.decorView as ViewGroup
                    fun countMasters(view: View): Int = when (view) {
                        is MaterialSwitch -> if (view.text.toString() == activity.getString(R.string.enabled)) 1 else 0
                        is ViewGroup -> view.children.sumOf(::countMasters)
                        else -> 0
                    }
                    assertEquals(1, countMasters(root))
                    assertFalse(master.isSaveEnabled)
                    assertFalse(master.isChecked)
                    val legacy = Build.VERSION.SDK_INT == 35
                    assertEquals(if (legacy) 3 else 4, tabs.tabCount)
                    val icons = activity.findViewById<MaterialButtonToggleGroup>(R.id.notification_icon_style)
                    val controls = mutableListOf<View>(icons, icons.getChildAt(0))
                    if (legacy) {
                        assertNull(activity.findViewById<View>(R.id.motion_enabled))
                        assertNull(activity.findViewById<View>(R.id.color_advanced_toggle))
                        assertNull(activity.findViewById<View>(R.id.developer_tools_toggle))
                        assertTrue(icons.isShown)
                    } else {
                        val grouping = activity.findViewById<MaterialButtonToggleGroup>(R.id.color_grouping)
                        val targets = activity.findViewById<ChipGroup>(R.id.color_targets)
                        assertEquals(4, targets.childCount)
                        assertFalse(icons.isShown)
                        controls.addAll(listOf(
                            grouping, grouping.getChildAt(0), targets.getChildAt(0),
                            activity.findViewById(R.id.motion_enabled),
                            activity.findViewById(R.id.color_advanced_toggle),
                            activity.findViewById(R.id.fade_duration_slider),
                            activity.findViewById(R.id.background_algorithm),
                            activity.findViewById(R.id.battery_icon_only_status_bar),
                        ))
                    }
                    for (index in 0 until tabs.tabCount) {
                        tabs.getTabAt(index)!!.select()
                        assertSame(master, activity.findViewById<MaterialSwitch>(R.id.module_enabled))
                        assertTrue(master.isShown && master.isEnabled)
                        val page = requireNotNull(shown(root, NestedScrollView::class.java))
                        val feature = index < tabs.tabCount - 2
                        assertEquals(if (feature) .5f else 1f, page.getChildAt(0).alpha, 0f)
                        assertTrue(controls.none { it.isEnabled })
                        master.performClick()
                        assertTrue(prefs.getBoolean("enabled", false))
                        assertTrue(controls.all { it.isEnabled })
                        assertEquals(1f, page.getChildAt(0).alpha, 0f)
                        master.performClick()
                        assertFalse(prefs.getBoolean("enabled", true))
                        assertTrue(controls.none { it.isEnabled })
                        assertTrue(activity.findViewById<View>(R.id.ui_theme).isEnabled)
                        assertTrue(activity.findViewById<View>(R.id.status_details_toggle).isEnabled)
                    }
                }
            }
        }
    }

    @Test
    fun notificationChoicesPersistOnTheCorrectTab() {
        withSettings(NotificationIconStyle.KEY) { edit ->
            edit.remove(NotificationIconStyle.KEY).apply()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    val tab = if (Build.VERSION.SDK_INT == 35) 0 else 1
                    activity.findViewById<TabLayout>(R.id.settings_tabs).getTabAt(tab)!!.select()
                    val group = activity.findViewById<MaterialButtonToggleGroup>(R.id.notification_icon_style)
                    assertTrue(group.isShown)
                    assertFalse(group.isSaveEnabled)
                    assertEquals(group.getChildAt(0).id, group.checkedButtonId)
                    group.getChildAt(1).performClick()
                    assertEquals("monochrome", prefs.getString(NotificationIconStyle.KEY, null))
                }
                screen.recreate()
                screen.onActivity { activity ->
                    val group = activity.findViewById<MaterialButtonToggleGroup>(R.id.notification_icon_style)
                    assertEquals(group.getChildAt(1).id, group.checkedButtonId)
                    group.getChildAt(0).performClick()
                    assertEquals("letters", prefs.getString(NotificationIconStyle.KEY, null))
                }
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 36)
    fun targetsCanAllBeDeselectedWithoutChangingTheMaster() {
        val keys = listOf("clock", "notifications", "signals", "battery")
        withSettings(*keys.toTypedArray()) { edit ->
            keys.forEach { edit.remove(it) }
            edit.apply()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    val targets = activity.findViewById<ChipGroup>(R.id.color_targets)
                    for ((index, key) in keys.withIndex()) {
                        val chip = targets.getChildAt(index) as Chip
                        assertTrue(chip.isChecked && chip.isCheckable && chip.isCheckedIconVisible)
                        assertFalse(chip.isSaveEnabled)
                        chip.performClick()
                        assertFalse(prefs.getBoolean(key, true))
                    }
                    assertTrue(targets.checkedChipIds.isEmpty())
                    assertTrue(activity.findViewById<MaterialSwitch>(R.id.module_enabled).isChecked)
                }
                screen.recreate()
                screen.onActivity { activity ->
                    val targets = activity.findViewById<ChipGroup>(R.id.color_targets)
                    assertTrue(targets.checkedChipIds.isEmpty())
                }
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 37, maxSdkVersion = 37)
    fun privacyFallbackRequiresBothParentsAndRetainsItsValue() {
        withSettings("privacy_motion", "privacy_fallback") { edit ->
            edit.putBoolean("privacy_motion", false).putBoolean("privacy_fallback", true).apply()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    activity.findViewById<TabLayout>(R.id.settings_tabs).getTabAt(1)!!.select()
                    val master = activity.findViewById<MaterialSwitch>(R.id.module_enabled)
                    val motion = activity.findViewById<MaterialSwitch>(R.id.privacy_motion)
                    val child = activity.findViewById<MaterialSwitch>(R.id.privacy_fallback)
                    val container = activity.findViewById<View>(R.id.privacy_options)
                    assertFalse(child.isEnabled)
                    assertEquals(.5f, container.alpha, 0f)
                    motion.performClick()
                    assertTrue(child.isEnabled)
                    child.performClick()
                    master.performClick()
                    assertFalse(child.isEnabled)
                    assertEquals(.5f, container.alpha, 0f)
                    master.performClick()
                    assertTrue(child.isEnabled)
                    assertEquals(1f, container.alpha, 0f)
                    assertFalse(child.isChecked)
                    motion.performClick()
                    assertFalse(child.isEnabled)
                    assertFalse(prefs.getBoolean("privacy_fallback", true))
                }
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 36)
    fun advancedSummaryFollowsValuesAndRestoresFromPreferences() {
        withSettings("fade_ms", "hz", "algorithm", "hysteresis") { edit ->
            edit.putInt("fade_ms", 110).putInt("hz", 10).putString("algorithm", "robust")
                .putFloat("hysteresis", .15f).apply()
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    val header = activity.findViewById<View>(R.id.color_advanced_toggle)
                    val content = activity.findViewById<View>(R.id.color_advanced_content)
                    val summary = activity.findViewById<TextView>(R.id.color_advanced_summary)
                    assertEquals(View.GONE, content.visibility)
                    assertTrue(summary.isShown)
                    header.performClick()
                    assertTrue(content.isShown)
                    val rates = activity.findViewById<ChipGroup>(R.id.update_rate)
                    assertTrue(rates.isSingleSelection && rates.isSelectionRequired)
                    rates.getChildAt(3).performClick()
                    rates.getChildAt(3).performClick()
                    assertEquals(30, prefs.getInt("hz", 0))
                    assertEquals(rates.getChildAt(3).id, rates.checkedChipId)
                    val algorithm = activity.findViewById<MaterialAutoCompleteTextView>(R.id.background_algorithm)
                    algorithm.onItemClickListener!!.onItemClick(null, null, 2, 2L)
                    assertEquals("median", prefs.getString("algorithm", null))
                    header.performClick()
                    assertEquals(View.GONE, content.visibility)
                    assertEquals(
                        activity.getString(R.string.advanced_summary, 110, 30, activity.getString(R.string.median), 15),
                        summary.text.toString(),
                    )
                    header.performClick()
                    prefs.edit().putInt("fade_ms", 0).putInt("hz", 5).apply()
                }
                screen.recreate()
                screen.onActivity { activity ->
                    assertTrue(activity.findViewById<View>(R.id.color_advanced_content).isShown)
                    assertEquals(0f, activity.findViewById<Slider>(R.id.fade_duration_slider).value, 0f)
                    val rates = activity.findViewById<ChipGroup>(R.id.update_rate)
                    assertEquals(rates.getChildAt(0).id, rates.checkedChipId)
                    assertEquals(
                        activity.getString(R.string.advanced_summary, 0, 5, activity.getString(R.string.median), 15),
                        activity.findViewById<TextView>(R.id.color_advanced_summary).text.toString(),
                    )
                }
            }
        }
    }

    @Test
    fun tabsRestoreSelectionSectionsAndPagePositionWithoutChangingSettings() {
        withSettings { edit ->
            edit.apply()
            val before = prefs.all
            val legacy = Build.VERSION.SDK_INT == 35
            var scroll = 0
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { activity ->
                    if (!legacy) activity.findViewById<View>(R.id.color_advanced_toggle).performClick()
                }
                instrumentation.waitForIdleSync()
                screen.onActivity { activity ->
                    val tabs = activity.findViewById<TabLayout>(R.id.settings_tabs)
                    assertEquals(0, tabs.selectedTabPosition)
                    val page = requireNotNull(shown(activity.window.decorView, NestedScrollView::class.java))
                    page.scrollTo(0, 100000)
                    scroll = page.scrollY
                    tabs.getTabAt(tabs.tabCount - 2)!!.select()
                    assertFalse(activity.findViewById<View>(R.id.status_details_content).isShown)
                    activity.findViewById<View>(R.id.status_details_toggle).performClick()
                    if (!legacy) {
                        assertFalse(activity.findViewById<View>(R.id.developer_tools_content).isShown)
                        activity.findViewById<View>(R.id.developer_tools_toggle).performClick()
                    }
                    tabs.getTabAt(tabs.tabCount - 1)!!.select()
                }
                screen.recreate()
                screen.onActivity { activity ->
                    val tabs = activity.findViewById<TabLayout>(R.id.settings_tabs)
                    assertEquals(tabs.tabCount - 1, tabs.selectedTabPosition)
                    tabs.getTabAt(tabs.tabCount - 2)!!.select()
                    assertTrue(activity.findViewById<View>(R.id.status_details_content).isShown)
                    if (!legacy) assertTrue(activity.findViewById<View>(R.id.developer_tools_content).isShown)
                    tabs.getTabAt(0)!!.select()
                    if (!legacy) assertTrue(activity.findViewById<View>(R.id.color_advanced_content).isShown)
                }
                instrumentation.waitForIdleSync()
                screen.onActivity { activity ->
                    val page = requireNotNull(shown(activity.window.decorView, NestedScrollView::class.java))
                    assertEquals(scroll, page.scrollY)
                }
                assertEquals(before, prefs.all)
            }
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
                scroll[0] = page.scrollY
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
