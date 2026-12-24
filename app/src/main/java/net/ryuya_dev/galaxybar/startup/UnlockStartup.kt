package net.ryuya_dev.galaxybar.startup

import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.UnlockGate

/** 登録中にアンロックされた場合も含め、初回の解除を一度だけ通知する。 */
internal class UnlockStartup(
    private val isUnlocked: () -> Boolean,
    private val subscribe: (() -> Unit) -> (() -> Unit),
) {
    fun run(ready: () -> Unit) {
        UnlockGate.run(
            isUnlocked = isUnlocked,
            subscribe = { check -> CancelHandle(subscribe(check)) },
            onUnlocked = ready,
        )
    }
}
