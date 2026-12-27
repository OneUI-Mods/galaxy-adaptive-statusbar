package net.ryuya_dev.galaxybar

/** 状態の変更はメインスレッドだけで行い、ワーカーは処理の有効性だけを確認する。 */
internal class CaptureSession {
    @Volatile var epoch = 0
        private set
    @Volatile var closed = false
        private set
    var errors = 0
        private set
    val stopped get() = errors >= 5
    val status = StatusPacing()

    fun current(generation: Int) = !closed && epoch == generation

    fun invalidate() { epoch++ }

    fun close() {
        closed = true
        invalidate()
    }

    fun resetErrors() { errors = 0 }

    fun finishStatus(generation: Int, now: Long, pause: String?, success: Boolean): Boolean {
        if (!current(generation)) return false
        status.finish(now, pause, success)
        return true
    }

    fun recordFailure(generation: Int): Boolean {
        if (!current(generation)) return false
        errors++
        invalidate()
        return true
    }
}

/** 送信中の重複と休止中の同一報告を省き、診断の失敗はキャプチャ回数に含めない。 */
internal class StatusPacing {
    private var lastSent: Long? = null
    private var pausedState: String? = null
    private var inFlight: Int? = null
    private var retryAt = 0L
    private var deferredUntil = 0L
    private var backoff = 2_000L

    fun resume() {
        pausedState = null
        deferredUntil = 0L
    }

    fun begin(now: Long, generation: Int, pause: String?, minIntervalMs: Long = 2_000L): Boolean {
        if (pause == null) resume()
        if (inFlight == generation || now < retryAt) return false
        deferredUntil = 0L
        if (pause != null && pause == pausedState) return false
        // 稼働から休止への遷移だけは即時送信し、休止理由だけの変化は通常の周期にまとめる。
        val next = lastSent?.plus(minIntervalMs.coerceAtLeast(0L))
        if ((pause == null || pausedState != null) && next != null && now < next) {
            if (pause != null) deferredUntil = next
            return false
        }
        inFlight = generation
        return true
    }

    fun finish(now: Long, pause: String?, success: Boolean) {
        inFlight = null
        if (success) {
            lastSent = now
            pausedState = pause
            retryAt = 0L
            backoff = 2_000L
        } else {
            retryAt = now + backoff
            backoff = minOf(backoff * 2, 60_000L)
        }
    }

    fun retryDelay(now: Long) = (maxOf(retryAt, deferredUntil) - now).coerceAtLeast(0L)
}

/** 純正表示へ戻す必要のある状態を全経路で共通に判定する。 */
internal fun needsTintRestore(
    originals: Map<*, *>,
    texts: Collection<*>?,
    modern: Collection<*>?,
    batteries: Collection<*>?,
    nativeBatteries: Collection<*>?,
    networkSpeeds: Collection<*>?,
    fades: Map<*, *>,
    fadeTargets: Collection<*>?,
    fadeScheduled: Boolean,
    frozen: Boolean,
): Boolean = !frozen && (
    originals.isNotEmpty() || !texts.isNullOrEmpty() || !modern.isNullOrEmpty() ||
        !batteries.isNullOrEmpty() || !nativeBatteries.isNullOrEmpty() || !networkSpeeds.isNullOrEmpty() ||
        fades.isNotEmpty() || !fadeTargets.isNullOrEmpty() || fadeScheduled
    )
