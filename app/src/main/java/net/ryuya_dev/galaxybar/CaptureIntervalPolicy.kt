package net.ryuya_dev.galaxybar

/** 背景の変化と画面の状態から、キャプチャの要求間隔と診断の送信間隔を決める。 */
internal object CaptureIntervalPolicy {
    private const val IDLE_THRESHOLD = 6
    private const val MAX_UNCHANGED_FRAMES = 1_000

    fun sanitizeHz(configuredHz: Int): Int =
        when (configuredHz) {
            5, 10, 15, 30 -> configuredHz
            else -> 10
        }

    fun intervalMs(
        configuredHz: Int,
        unchangedFrames: Int,
        moving: Boolean,
        powerSave: Boolean,
        protectedContent: Boolean,
    ): Long {
        val hz = sanitizeHz(configuredHz)
        val baseMs = maxOf(33L, 1_000L / hz)
        if (moving) return if (powerSave) maxOf(100L, baseMs) else baseMs
        if (protectedContent) return 1_000L

        val minimumMs = if (powerSave) {
            when {
                unchangedFrames >= 12 -> 2_000L
                unchangedFrames >= IDLE_THRESHOLD -> 1_000L
                else -> 200L
            }
        } else {
            when {
                unchangedFrames >= 30 -> 2_000L
                unchangedFrames >= 20 -> 1_000L
                unchangedFrames >= 12 -> 500L
                unchangedFrames >= IDLE_THRESHOLD -> 250L
                else -> baseMs
            }
        }
        return maxOf(baseMs, minimumMs)
    }

    fun nextUnchangedFrames(current: Int, sameFrame: Boolean): Int =
        when {
            !sameFrame -> 0
            current >= MAX_UNCHANGED_FRAMES -> MAX_UNCHANGED_FRAMES
            else -> current + 1
        }

    fun statusMinIntervalMs(
        unchangedFrames: Int,
        moving: Boolean,
        paused: Boolean,
        debug: Boolean,
    ): Long =
        if (!paused && !moving && !debug && unchangedFrames >= IDLE_THRESHOLD) 30_000L else 2_000L

    fun shouldWakeOnIdleSystemTintChange(unchangedFrames: Int): Boolean =
        unchangedFrames >= IDLE_THRESHOLD
}
