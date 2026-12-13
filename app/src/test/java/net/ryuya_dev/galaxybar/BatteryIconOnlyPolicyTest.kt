package net.ryuya_dev.galaxybar

import net.ryuya_dev.galaxybar.BatteryIconOnlyPolicy.LayoutMetrics
import net.ryuya_dev.galaxybar.BatteryIconOnlyPolicy.Surface
import net.ryuya_dev.galaxybar.BatteryIconOnlyPolicy.ViewNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryIconOnlyPolicyTest {
    private val policy = BatteryIconOnlyPolicy
    private val stock = LayoutMetrics(
        totalWidthPx = 24, totalHeightPx = 14, iconWidthPx = 8, iconOffsetX = 3,
        textOffsetX = 17, shouldShowIcon = false, shouldShowText = true, shouldShowBackground = true,
        shouldShowPercentageIcon = false, shouldDrawTintIconWithoutBackground = false,
    )

    private fun node(id: String? = null, type: String = "android.view.View") =
        ViewNode(id, if (id == null) null else "com.android.systemui", type)

    private val composeOwner = node(type = "androidx.compose.ui.platform.AndroidComposeView")
    private val shadeWindow = node(type = "NotificationShadeWindowView")

    @Test fun homeAndLockScreenShareTheStatusBarSetting() {
        val icons = listOf(composeOwner, node(type = "ComposeView"), node("system_icons"))
        assertEquals(Surface.STATUS_BAR, policy.classifySurface(icons + node(type = "StatusBarWindowView")))
        val keyguard = listOf(
            node("system_icons_container"), node("status_icon_area"),
            node(type = "KeyguardStatusBarView"), shadeWindow,
        )
        assertEquals(Surface.STATUS_BAR, policy.classifySurface(icons + keyguard))
        assertEquals(Surface.STATUS_BAR, policy.classifySurface(listOf(node("battery")) + keyguard))
    }

    @Test fun composeAndLegacyBatteriesInTheShadeUseQuickPanel() {
        val header = listOf(
            node("hover_system_icons_container"), node("shade_header_system_icons"),
            node("split_shade_status_bar"), shadeWindow,
        )
        val compose = listOf(composeOwner, node("battery_meter_composable_view", "ComposeView"))
        val legacy = node("batteryRemainingIcon", "BatteryMeterView")
        assertEquals(Surface.QUICK_PANEL, policy.classifySurface(compose + header))
        assertEquals(Surface.QUICK_PANEL, policy.classifySurface(listOf(legacy) + header))
    }

    @Test fun chargingChipLevelTextUsesItsHostSurface() {
        val chip = listOf(
            node(type = "com.android.systemui.statusbar.events.BatteryStatusChipClearTextView"),
            node(type = "android.widget.LinearLayout"),
            node(type = "com.android.systemui.statusbar.events.SamsungBatteryStatusChip"),
        )
        assertEquals(Surface.STATUS_BAR, policy.classifySurface(chip + node(type = "StatusBarWindowView")))
        assertEquals(Surface.QUICK_PANEL, policy.classifySurface(chip + node("split_shade_status_bar") + shadeWindow))
        assertEquals(Surface.QUICK_PANEL, policy.classifySurface(chip + node(type = "ShadeHeader") + shadeWindow))
    }

    @Test fun eachQuickPanelIdIsSufficientOnItsOwn() {
        for (id in listOf(
            "battery_meter_composable_view", "batteryRemainingIcon", "shade_header_system_icons",
            "hover_system_icons_container", "split_shade_status_bar", "qs_header",
            "quick_status_bar_header", "quick_qs_status_icons", "subscreen_quick_panel_header",
        )) {
            val marker = node(id)
            assertEquals(marker.toString(), Surface.QUICK_PANEL, policy.classifySurface(listOf(marker)))
        }
    }

    @Test fun quickPanelClassesAlsoMatchWithoutResourceIds() {
        for (type in listOf("ShadeHeader", "QuickStatusBarHeader", "SubScreenQuickPanelHeader", "SecQSPanelComposeRoot")) {
            val header = node(type = "com.android.systemui.$type")
            assertEquals(type, Surface.QUICK_PANEL, policy.classifySurface(listOf(composeOwner, header)))
        }
    }

    @Test fun alwaysOnDisplayTakesPriorityEvenOverQuickPanelMarkers() {
        val meter = node("batteryRemainingIcon", "BatteryMeterView")
        assertEquals(Surface.EXCLUDED, policy.classifySurface(listOf(meter), isAodBattery = true))
        for (ancestor in listOf(
            ViewNode("other", "com.samsung.android.app.aodservice", "FrameLayout"),
            node("common_statusbar_battery_container"), node("common_statusbar_battery_container_internal"),
        )) {
            assertEquals(Surface.EXCLUDED, policy.classifySurface(listOf(meter, ancestor)))
        }
    }

    @Test fun switchesAreIndependentAndNeverEnableExcludedSurfaces() {
        for (statusBar in listOf(false, true)) {
            for (quickPanel in listOf(false, true)) {
                assertEquals(statusBar, policy.isEnabledFor(Surface.STATUS_BAR, statusBar, quickPanel))
                assertEquals(quickPanel, policy.isEnabledFor(Surface.QUICK_PANEL, statusBar, quickPanel))
                assertFalse(policy.isEnabledFor(Surface.EXCLUDED, statusBar, quickPanel))
            }
        }
    }

    @Test fun normalTwoDigitsKeepStandardWidth() {
        val result = policy.transformForIconOnly(stock)
        assertEquals(24, result.totalWidthPx)
        assertEquals(12, result.textOffsetX)
        assertFalse(result.shouldShowText)
        assertFalse(result.shouldShowIcon)
        assertTrue(stock.shouldShowText)
    }

    @Test fun chargingAndFullyChargedDropExtraWidth() {
        for (width in listOf(30, 36)) {
            val result = policy.transformForIconOnly(stock.copy(totalWidthPx = width, shouldShowIcon = true))
            assertTrue(result.shouldShowIcon)
            assertEquals(24, result.totalWidthPx)
            assertEquals(8, result.iconOffsetX)
        }
        assertEquals(70, policy.transformForIconOnly(stock.copy(totalHeightPx = 41)).totalWidthPx)
    }

    @Test fun rtlAndLtrGiveTheSameCenter() {
        val rtl = stock.copy(totalWidthPx = 30, iconOffsetX = 19, textOffsetX = 9)
        assertEquals(policy.transformForIconOnly(stock), policy.transformForIconOnly(rtl))
    }

    @Test fun hiddenStockBackgroundBecomesVisibleWithoutPercentage() {
        val result = policy.transformForIconOnly(stock.copy(
            shouldShowBackground = false, shouldShowIcon = true, shouldShowPercentageIcon = true,
            shouldDrawTintIconWithoutBackground = true,
        ))
        assertTrue(result.shouldShowBackground)
        assertFalse(result.shouldShowIcon)
        assertFalse(result.shouldShowPercentageIcon)
        assertFalse(result.shouldDrawTintIconWithoutBackground)
    }

    @Test fun zeroHeightFallsBackToPositiveStockWidth() {
        val zero = stock.copy(totalHeightPx = 0)
        assertEquals(24, policy.transformForIconOnly(zero).totalWidthPx)
        val empty = policy.transformForIconOnly(zero.copy(totalWidthPx = 0))
        assertEquals(1, empty.totalWidthPx)
        assertEquals(0, empty.iconOffsetX)
    }

    @Test fun legacyChargingIconIsCenteredAndClamped() {
        assertEquals(8, policy.centerLegacyChargingIconLeft(24, 8))
        assertEquals(7, policy.centerLegacyChargingIconLeft(24, 9))
        assertEquals(0, policy.centerLegacyChargingIconLeft(7, 9))
    }

    /** 純正と同じ順序・型の引数で、計測と描画が共有するコピーの復元を確認する。 */
    private data class Layout(
        val displayLevel: Int = 61, val shouldShowIcon: Boolean = true,
        val shouldShowText: Boolean = true, val shouldShowWarningText: Boolean = false,
        val shouldShowPercentageIcon: Boolean = true, val shouldDrawTintIconWithoutBackground: Boolean = true,
        val frameColor: Int = 1, val gaugeColor: Int = 2, val backgroundColor: Int = 3,
        val textColor: Int = 4, val iconColor: Int? = 5, val fixedLevelColor: Int? = null,
        val totalWidthPx: Int = 30, val totalHeightPx: Int = 14,
        val iconWidthPx: Int = 8, val iconHeightPx: Int = 10, val textFontSizePx: Float = 11f,
        val iconOffsetX: Int = 19, val iconOffsetY: Int = 2, val textOffsetX: Int = 10,
        val textBaselineY: Float = 9f, val isRtl: Boolean = true, val isFull: Boolean = false,
        val isCharging: Boolean = false, val isFixedPercent: Boolean = false,
        val shouldShowBackground: Boolean = false,
    )

    @Test fun immutableCopiesAreSharedAndReversible() {
        val copies = BatteryIconOnly.LayoutCopies(Layout::class.java)
        val original = Layout()
        val compact = copies.effective(original, true)
        assertNotSame(original, compact)
        assertEquals(Layout(), original)
        assertEquals(original.copy(
            totalWidthPx = 24, iconOffsetX = 8, textOffsetX = 12, shouldShowText = false,
            shouldShowBackground = true, shouldShowIcon = false, shouldShowPercentageIcon = false,
            shouldDrawTintIconWithoutBackground = false,
        ), compact)
        assertSame(compact, copies.effective(original, true))
        assertSame(compact, copies.effective(compact, true))
        assertSame(original, copies.effective(compact, false))
        assertSame(original, copies.effective(original, false))
    }

    @Test fun chargingIconSurvivesCopyAndOtherSurfaceKeepsStockLayout() {
        val copies = BatteryIconOnly.LayoutCopies(Layout::class.java)
        val charging = Layout(isCharging = true, shouldShowPercentageIcon = false)
        val compact = copies.effective(charging, true) as Layout
        assertTrue(compact.shouldShowIcon)
        assertFalse(compact.shouldShowText)
        assertEquals(8, compact.iconOffsetX)
        assertSame(charging, copies.effective(charging, false))
        assertSame(charging, copies.effective(compact, false))
        assertTrue(charging.shouldShowText)
        assertFalse(charging.shouldShowBackground)
    }

    @Test fun visuallyIdenticalCopiesRestoreTheirOwnPercentageAndBackground() {
        val copies = BatteryIconOnly.LayoutCopies(Layout::class.java)
        val percentage = Layout()
        val gauge = percentage.copy(
            shouldShowIcon = false, shouldShowPercentageIcon = false, shouldShowBackground = true,
        )
        val first = copies.effective(percentage, true)
        val second = copies.effective(gauge, true)
        assertEquals(first, second)
        assertSame(percentage, copies.effective(first, false))
        assertSame(gauge, copies.effective(second, false))
    }
}
