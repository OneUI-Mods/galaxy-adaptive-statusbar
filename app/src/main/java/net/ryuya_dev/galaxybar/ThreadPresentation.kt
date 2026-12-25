package net.ryuya_dev.galaxybar

import java.util.concurrent.ConcurrentHashMap

/** 表示を作成したスレッドでのみ復元し、ビュー切断後もそのスレッドの値を消去する。 */
internal class ThreadPresentation<T : Any>(
    private val create: () -> T,
    private val restore: (T) -> Unit,
) {
    private val local = ThreadLocal<T>()
    private val owners = ConcurrentHashMap<Thread, (Runnable) -> Unit>()

    fun current(enabled: Boolean): T? {
        if (!enabled || !owners.containsKey(Thread.currentThread())) return null
        return local.get()
    }

    fun acquire(enabled: Boolean, post: (Runnable) -> Unit): T? {
        if (!enabled) return null
        return local.get() ?: create().also {
            local.set(it)
            owners[Thread.currentThread()] = post
        }
    }

    fun clear() {
        for ((thread, post) in owners.entries.toList()) {
            val cleanup = Runnable {
                if (Thread.currentThread() !== thread || !owners.remove(thread, post)) return@Runnable
                try {
                    local.get()?.let(restore)
                } finally {
                    local.remove()
                }
            }
            if (Thread.currentThread() === thread) cleanup.run() else post(cleanup)
        }
    }
}
