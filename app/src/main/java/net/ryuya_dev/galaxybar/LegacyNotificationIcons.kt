package net.ryuya_dev.galaxybar

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import net.ryuya_dev.galaxybar.hook.DeoptFeature
import net.ryuya_dev.galaxybar.hook.Hooks

/** One UI 7 では画面のサンプリングやランチャーのフックから独立して通知アイコンを補正する。 */
internal class LegacyNotificationIcons(
    private val context: Context,
    private val loader: ClassLoader,
    private val guard: CrashGuard,
) : AutoCloseable {
    private val settings = context.contentResolver
    private val uri = requireNotNull(ConfigProvider.URI)
    private var installed = false
    private var observing = false
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (!observing) return
            if (uri == null || uri == this@LegacyNotificationIcons.uri ||
                uri.lastPathSegment == "enabled" || uri.lastPathSegment == NotificationIconStyle.KEY
            ) {
                try {
                    applyConfiguration()
                } catch (failure: Exception) {
                    close()
                    guard.initializationFailed(failure)
                }
            }
        }
    }

    fun start() {
        settings.registerContentObserver(uri, true, observer)
        observing = true
        try {
            applyConfiguration()
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun applyConfiguration() {
        val configuration = try {
            settings.call(uri, "config", null, null)
        } catch (failure: RuntimeException) {
            Hooks.log("GalaxyBar: notification settings unavailable: " + failure.javaClass.simpleName)
            null
        }
        if (configuration?.getBoolean("enabled") != true) {
            disable()
            return
        }
        NotificationIconRepair.configure(
            NotificationIconStyle.fromPreference(configuration.getString(NotificationIconStyle.KEY)),
        )
        if (installed) return
        guard.arm()
        // 起動後に設定から有効化された場合も、登録したメソッドを解析対象に含める。
        Hooks.withDeoptSession(DeoptFeature.SYSTEM_UI, loader, context) {
            check(NotificationIconRepair.install(loader)) { "Notification icon repair unavailable" }
        }
        installed = true
        NotificationIconRepair.refreshVisible()
        Hooks.log("GalaxyBar: One UI 7 notification icon repair enabled")
    }

    private fun disable() {
        if (installed) Hooks.retireDeoptSession(DeoptFeature.SYSTEM_UI)
        HookRegistry.clearColors()
        NotificationIconRepair.reset()
        guard.disarm()
        installed = false
    }

    override fun close() {
        if (observing) {
            observing = false
            settings.unregisterContentObserver(observer)
        }
        disable()
    }
}
