package net.ryuya_dev.galaxybar

import kotlin.math.roundToInt

/** 数字を隠しても充電状態や文字方向でピルの幅とアイコンの中心が動かないようにする。 */
internal object BatteryIconOnlyPolicy {
    const val STANDARD_PILL_WIDTH_DP = 24f
    const val STANDARD_PILL_HEIGHT_DP = 14f

    enum class Surface { STATUS_BAR, QUICK_PANEL, EXCLUDED }

    data class ViewNode(
        val resourceEntryName: String?,
        val resourcePackageName: String?,
        val className: String,
    )

    private val quickPanelIds = setOf(
        "battery_meter_composable_view", "batteryRemainingIcon", "shade_header_system_icons",
        "hover_system_icons_container", "split_shade_status_bar", "qs_header",
        "quick_status_bar_header", "quick_qs_status_icons", "subscreen_quick_panel_header",
    )
    private val quickPanelClasses = listOf(
        "ShadeHeader", "QuickStatusBarHeader", "QuickPanelHeader", "SecQSPanelComposeRoot",
    )

    /** ロック画面も通知パネルと同じウィンドウにあるため、ヘッダーの目印で区別する。 */
    fun classifySurface(ancestorsFromLeaf: List<ViewNode>, isAodBattery: Boolean = false): Surface {
        if (isAodBattery) return Surface.EXCLUDED
        var surface = Surface.STATUS_BAR
        for (node in ancestorsFromLeaf) {
            if (node.resourcePackageName == "com.samsung.android.app.aodservice" ||
                node.resourceEntryName == "common_statusbar_battery_container" ||
                node.resourceEntryName == "common_statusbar_battery_container_internal"
            ) return Surface.EXCLUDED
            if (surface == Surface.STATUS_BAR &&
                (node.resourceEntryName in quickPanelIds || quickPanelClasses.any { node.className.contains(it) })
            ) surface = Surface.QUICK_PANEL
        }
        return surface
    }

    fun isEnabledFor(surface: Surface, statusBar: Boolean, quickPanel: Boolean): Boolean =
        when (surface) {
            Surface.STATUS_BAR -> statusBar
            Surface.QUICK_PANEL -> quickPanel
            Surface.EXCLUDED -> false
        }

    data class LayoutMetrics(
        val totalWidthPx: Int,
        val totalHeightPx: Int,
        val iconWidthPx: Int,
        val iconOffsetX: Int,
        val textOffsetX: Int,
        val shouldShowIcon: Boolean,
        val shouldShowText: Boolean,
        val shouldShowBackground: Boolean,
        val shouldShowPercentageIcon: Boolean,
        val shouldDrawTintIconWithoutBackground: Boolean,
    )

    fun transformForIconOnly(stock: LayoutMetrics): LayoutMetrics {
        val compactWidthPx =
            if (stock.totalHeightPx > 0)
                (stock.totalHeightPx * (STANDARD_PILL_WIDTH_DP / STANDARD_PILL_HEIGHT_DP))
                    .roundToInt().coerceAtLeast(1)
            else stock.totalWidthPx.coerceAtLeast(1)
        return stock.copy(
            totalWidthPx = compactWidthPx,
            iconOffsetX = centerLegacyChargingIconLeft(compactWidthPx, stock.iconWidthPx),
            textOffsetX = compactWidthPx / 2,
            // 純正の背景がオフの場合、通常のアイコン枠がパーセント記号に使われる。
            shouldShowIcon = stock.shouldShowIcon && !stock.shouldShowPercentageIcon,
            shouldShowText = false,
            shouldShowBackground = true,
            shouldShowPercentageIcon = false,
            shouldDrawTintIconWithoutBackground = false,
        )
    }

    fun centerLegacyChargingIconLeft(intrinsicWidth: Int, iconWidth: Int): Int =
        ((intrinsicWidth - iconWidth) / 2).coerceAtLeast(0)
}
