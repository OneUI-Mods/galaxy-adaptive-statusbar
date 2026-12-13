package net.ryuya_dev.galaxybar

import kotlin.math.exp
import kotlin.math.ln

/** 純正ピルの描画順に合わせて、数字と状態アイコンに共通の前景色を決める。 */
internal object NativeBatteryContrastPolicy {
    private const val BLACK = -0x1000000
    private const val WHITE = -1

    fun filledAlpha(frameColor: Int, gaugeColor: Int): Int {
        val gaugeAlpha = gaugeColor ushr 24
        return gaugeAlpha + ((frameColor ushr 24) * (255 - gaugeAlpha) + 127) / 255
    }

    fun unfilledAlpha(frameColor: Int, backgroundColor: Int): Int =
        ((frameColor ushr 24) * (backgroundColor ushr 24) + 127) / 255

    fun compositeFilledPixel(
        background: Int,
        frameOverlay: Int,
        frameAlpha: Int,
        gaugeOverlay: Int,
        gaugeAlpha: Int,
    ): Int = Contrast.over(Contrast.over(background, frameOverlay, frameAlpha), gaugeOverlay, gaugeAlpha)

    /** 両領域が見える場合は面積にかかわらず同じ重みで評価する。 */
    inline fun <T : Any> sampleForeground(
        text: T?,
        icon: T?,
        luminance: (T, Float, Float) -> Double,
    ): DoubleArray {
        val both = text != null && icon != null
        val columns = if (both) 12 else 16
        val rows = if (both) 8 else 12
        val samples = DoubleArray(192)
        var index = 0
        for (region in 0..1) {
            val bounds = (if (region == 0) text else icon) ?: continue
            for (row in 0 until rows) for (column in 0 until columns) {
                samples[index++] = luminance(bounds, (column + .5f) / columns, (row + .5f) / rows)
            }
        }
        return samples
    }

    fun chooseInsidePillForeground(values: DoubleArray, previous: Int, hysteresis: Double): Int {
        require(values.isNotEmpty())
        // 充電済み側と未充電側で明暗が分かれるため、全点のコントラスト比の幾何平均を使う。
        var sum = 0.0
        for (value in values) {
            val whiteContrast = 1.05 / (value + .05)
            val blackContrast = (value + .05) / .05
            sum += ln(blackContrast) - ln(whiteContrast)
        }
        val ratio = exp(sum / values.size)
        if (previous == BLACK && ratio >= 1 / (1 + hysteresis)) return BLACK
        if (previous == WHITE && ratio <= 1 + hysteresis) return WHITE
        return if (ratio >= 1.0) BLACK else WHITE
    }
}
