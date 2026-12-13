package net.ryuya_dev.galaxybar

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeBatteryContrastPolicyTest {
    private val policy = NativeBatteryContrastPolicy
    private val black = -0x1000000
    private val white = -1
    private val light = Palette(0x66000000, 0x80000000.toInt(), 0xb2000000.toInt())
    private val dark = Palette(0xcbffffff.toInt(), white, 0xcbffffff.toInt())

    private data class Palette(val frame: Int, val gauge: Int, val background: Int)

    @Test fun nativeAlphaUsesDifferentBlendModes() {
        assertEquals(179, policy.filledAlpha(light.frame, light.gauge))
        assertEquals(255, policy.filledAlpha(dark.frame, dark.gauge))
        assertEquals(71, policy.unfilledAlpha(light.frame, light.background))
        assertEquals(162, policy.unfilledAlpha(dark.frame, dark.background))
    }

    @Test fun frameUnderGaugePreservesNeutralAndWarningColors() {
        assertEquals(0xff4c4c4c.toInt(), policy.compositeFilledPixel(white, black, 102, black, 128))
        assertEquals(0xffb8b8b8.toInt(), Contrast.over(white, black, 71))
        val warning = 0xffd93e36.toInt()
        assertEquals(warning, policy.compositeFilledPixel(white, black, 102, warning, 255))
        assertEquals(0xffb96b67.toInt(), policy.compositeFilledPixel(white, black, 102, warning, 128))
    }

    @Test fun textAndIconShareTheSameSampleBudget() {
        fun samples(text: Int?, icon: Int?) =
            policy.sampleForeground(text, icon) { region, _, _ -> region.toDouble() }
        val both = samples(1, 2)
        assertEquals(96, both.count { it == 1.0 })
        assertEquals(96, both.count { it == 2.0 })
        assertEquals(192, samples(null, 2).count { it == 2.0 })
        assertEquals(192, samples(1, null).count { it == 1.0 })
    }

    // 純正の横幅とアイコン位置を模した領域を使い、数字だけに偏ると判定が逆転する状況を再現する。
    private fun foreground(
        level: Int,
        palette: Palette = light,
        backdrop: Int = white,
        charging: Boolean = true,
        iconOnly: Boolean = false,
    ): Int {
        val body = if (backdrop == white) black else white
        val width = if (!charging || iconOnly) 24 else if (level == 100) 36 else 30
        val text = if (iconOnly) null else if (charging) 12..(width - 3) else 5..19
        val icon = if (!charging) null else if (iconOnly) 8..16 else 3..10
        val filled = policy.compositeFilledPixel(
            backdrop, body, palette.frame ushr 24, body, palette.gauge ushr 24,
        )
        val unfilled = Contrast.over(backdrop, body, policy.unfilledAlpha(palette.frame, palette.background))
        val samples = policy.sampleForeground(text, icon) { bounds, u, _ ->
            val x = bounds.first + u * (bounds.last - bounds.first)
            Contrast.luminance(if (x <= width * level / 100f) filled else unfilled)
        }
        return policy.chooseInsidePillForeground(samples, black, .15)
    }

    @Test fun lightPillOnWhiteChangesFromBlackToWhite() {
        assertEquals(black, foreground(10))
        assertEquals(black, foreground(35))
        assertEquals(white, foreground(100))
    }

    @Test fun chargingAt61PercentKeepsLightningAndDigitsWhite() {
        assertEquals(white, foreground(61))
        assertEquals(white, foreground(61, charging = false))
        assertEquals(white, foreground(61, iconOnly = true))
    }

    @Test fun darkPillRespectsAdaptiveBodyOnBothBackdrops() {
        for (level in 10..100) {
            assertEquals("暗背景 $level", black, foreground(level, dark, black))
            assertEquals("明背景 $level", white, foreground(level, dark, white))
        }
    }

    @Test fun lightPillOnBlackUsesBlackAbove61Percent() {
        for (level in 61..100) assertEquals(black, foreground(level, light, black))
    }

    @Test fun hysteresisHoldsEitherPreviousColorNearCrossover() {
        fun choose(value: Double, previous: Int) =
            policy.chooseInsidePillForeground(doubleArrayOf(value), previous, .15)
        assertEquals(white, choose(.17, 0))
        assertEquals(black, choose(.17, black))
        assertEquals(black, choose(.19, 0))
        assertEquals(white, choose(.19, white))
        assertEquals(white, choose(.14, black))
        assertEquals(black, choose(.22, white))
    }
}
