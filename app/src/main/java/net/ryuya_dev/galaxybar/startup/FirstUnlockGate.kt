package net.ryuya_dev.galaxybar.startup

import android.content.Context
import android.util.Log
import dev.ryuya.xposedkit.UnlockGate
import java.util.concurrent.atomic.AtomicBoolean

/** 初回のアンロックまで認証情報に依存する初期化を待ち、その後の再ロックでは停止しない。 */
internal class FirstUnlockGate {
    private val waiting = AtomicBoolean()

    fun run(context: Context, ready: () -> Unit) {
        val host = context.applicationContext ?: context
        fun initialize() {
            try {
                ready()
            } catch (error: Throwable) {
                Log.e("FirstUnlockGate", "Deferred initialization stopped", error)
            }
        }
        if (UnlockGate.isUnlocked(host)) {
            initialize()
            return
        }
        // ロック中にライフサイクル通知が重なっても待機登録は一つに限る。
        if (!waiting.compareAndSet(false, true)) return
        try {
            UnlockGate.whenUnlocked(host) {
                waiting.set(false)
                initialize()
            }
        } catch (error: Throwable) {
            waiting.set(false)
            Log.e("FirstUnlockGate", "Unlock registration failed", error)
        }
    }
}
