package net.ryuya_dev.galaxybar

import java.util.concurrent.atomic.AtomicReference

/** 新しいルートの登録を旧ルートの終了通知で消さない。 */
internal class MotionEndpointRegistry<T : Any> {
    private val endpoint = AtomicReference<T?>()
    fun current(): T? = endpoint.get()
    fun register(value: T): Boolean = endpoint.getAndSet(value) !== value
    fun unregister(value: T): Boolean = endpoint.compareAndSet(value, null)
}

/** 呼び出し中のフレーム受け渡しと終了を直列化し、終了後は所有者を保持しない。 */
internal class MotionConnection<T : Any>(owner: T) {
    private var target: T? = owner

    @Synchronized fun deliver(action: (T) -> Unit): Boolean {
        val current = target ?: return false
        action(current)
        return true
    }

    @Synchronized fun disconnect(unregister: () -> Unit): Boolean {
        if (target == null) return false
        target = null
        unregister()
        return true
    }
}
