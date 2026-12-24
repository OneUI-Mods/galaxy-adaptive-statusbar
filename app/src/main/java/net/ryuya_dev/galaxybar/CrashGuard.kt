package net.ryuya_dev.galaxybar

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings.Global
import android.util.AtomicFile
import dev.ryuya.xposedkit.AppCrashGuard
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.UnlockGate
import net.ryuya_dev.galaxybar.hook.Hooks
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.ArrayList
import java.util.Properties
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadFactory
import kotlin.jvm.JvmOverloads
import kotlin.jvm.JvmStatic

/** ロック中の通知を一つにまとめ、解除時点の最新状態を送る。 */
internal class UnlockPublishGate(
    private val isUnlocked: () -> Boolean,
    private val whenUnlocked: (onUnlocked: () -> Unit) -> CancelHandle,
    private val onPublish: () -> Unit,
    private val onRegistrationError: (Throwable) -> Unit,
) {
    private class Registration {
        var handle: CancelHandle? = null
    }

    private val lock = Any()
    private var pending: Registration? = null
    private var retired = false

    fun publishWhenUnlocked() {
        if (synchronized(lock) { retired }) return
        if (isUnlocked()) return publish(null)

        // 登録中にも同期通知や停止があり得るため、先に待機枠だけを確保する。
        val registration = synchronized(lock) {
            if (retired || pending != null) return
            Registration().also { pending = it }
        }
        val handle = try {
            whenUnlocked { publish(registration) }
        } catch (error: Throwable) {
            synchronized(lock) {
                if (pending === registration) pending = null
            }
            onRegistrationError(error)
            return
        }
        synchronized(lock) {
            if (pending === registration) {
                registration.handle = handle
                return
            }
        }
        // ハンドルを受け取る前に通知済み、または停止済みなら保管しない。
        handle.cancel()
    }

    private fun publish(source: Registration?) {
        val previous = synchronized(lock) {
            if (retired || (source != null && pending !== source)) return
            val handle = pending?.handle
            pending = null
            onPublish()
            handle
        }
        // 解除通知より先に直接送信した場合は、ロックの外で残った待機を取り消す。
        if (source == null) previous?.cancel()
    }

    fun retire() {
        val handle = synchronized(lock) {
            retired = true
            pending?.handle.also { pending = null }
        }
        handle?.cancel()
    }
}

/** 起動時の登録失敗と、フック有効中の異常終了を別々に監視する。 */
class CrashGuard private constructor(private val context: Context) {
    private val file: AtomicFile
    private val startupFile: File
    private var startupBlocked = false
    private var pendingStartup: (() -> Unit)? = null
    private val blockCause: String
        get() = if (startupBlocked) "startup_crash_guard" else state.cause
    private val reports = ThreadPoolExecutor(
        1, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>(),
        ThreadFactory { task -> Thread(task, "GalaxyBarGuardReport") },
    ).apply { allowCoreThreadTimeOut(true) }

    private val unlockPublishGate = UnlockPublishGate(
        isUnlocked = { UnlockGate.isUnlocked(context) },
        whenUnlocked = { ready -> UnlockGate.whenUnlocked(context, ready) },
        onPublish = ::publish,
        onRegistrationError = { Hooks.log("GalaxyBar: unlock receiver registration failed: $it") },
    )

    internal fun readyForHotReload() = reports.activeCount == 0 && reports.queue.isEmpty()

    internal fun retire() {
        unlockPublishGate.retire()
        pendingStartup = null
        reports.shutdown()
    }

    private var state: CrashLoopState = CrashLoopState()
    private var armed: Boolean = false

    init {
        val device = context.createDeviceProtectedStorageContext()
        file = AtomicFile(File(device.getFilesDir(), "galaxybar-crash-guard.properties"))
        val processSuffix = Uri.encode(Application.getProcessName())
        startupFile = File(device.filesDir, "galaxybar_startup_guard_${processSuffix}.properties")
    }

    fun allowsHooks(): Boolean = !state.blocked && !startupBlocked

    private fun beginStartupAttempt(now: Long) {
        val startupGuard = AppCrashGuard(startupFile.name, "GalaxyBar")
        // 既存の終了履歴判定で取得したバージョンを使い、ホスト情報の再照会を避ける。
        val hostSignature = "${Build.FINGERPRINT}|${context.packageName}|${state.hostVersion}"
        val resetEpoch = resetEpochFor(state.resetToken)
        startupBlocked = !startupGuard.beginAttempt(
            startupFile, BuildConfig.VERSION_CODE, hostSignature, resetEpoch, now,
        )
        if (!startupBlocked) {
            pendingStartup = {
                startupGuard.markHealthy(startupFile, BuildConfig.VERSION_CODE, hostSignature, resetEpoch)
            }
        }
    }

    /** 同じ試行の登録完了だけを記録し、通常の異常終了の監視は継続する。 */
    internal fun markStartupHealthy() {
        if (!allowsHooks()) return
        pendingStartup?.invoke()
        pendingStartup = null
    }

    @Throws(IOException::class)
    fun arm() {
        val pid = Process.myPid()
        if (armed) return
        check(!startupBlocked) { "Startup protection is active" }
        state.arm(pid, System.currentTimeMillis())
        save() // カラーまたはランチャーのフックを有効にする前に永続化する。
        armed = true
    }

    fun disarm() {
        if (!armed) return
        armed = false
        state.disarm(Process.myPid())
        try {
            save()
        } catch (error: Throwable) {
            state.stop("guard_error", System.currentTimeMillis())
            try {
                save()
            } catch (ignored: Throwable) {}
            Hooks.log("GalaxyBar: guard disarm failed: " + error)
            publishWhenUnlocked()
        }
    }

    fun initializationFailed(error: Throwable?) {
        pendingStartup = null
        if (armed) {
            armed = false
            state.disarm(Process.myPid())
        }
        val tripped = state.recordInitializationFailure(System.currentTimeMillis(), "hook_initialization")
        try {
            save()
        } catch (ignored: Throwable) {}
        publishWhenUnlocked()
        Hooks.log(
            "GalaxyBar: hook initialization failed (count=${state.crashes.size}/${CrashLoopState.LIMIT}, blocked=$tripped): $error",
        )
    }

    @Throws(IOException::class)
    private fun save() {
        var output: FileOutputStream? = null
        try {
            output = file.startWrite()
            state.encode().store(output, "Galaxy Adaptive Bar crash protection")
            file.finishWrite(output)
        } catch (error: Throwable) {
            if (output != null) file.failWrite(output)
            throw IOException("Could not persist crash guard", error)
        }
    }

    private fun publishWhenUnlocked() = unlockPublishGate.publishWhenUnlocked()

    private fun publish() {
        val result = Bundle()
        result.putBoolean("blocked", !allowsHooks())
        result.putInt("count", state.crashes.size)
        result.putString("cause", blockCause)
        if (reports.isShutdown) return
        runCatching {
            reports.execute(
                Runnable {
                    for (attempt in 0..2) {
                        try {
                            callConfigProvider(context, "guard_status", null, result)
                            return@Runnable
                        } catch (error: Throwable) {
                            if (attempt == 2) Hooks.log("GalaxyBar: guard status unavailable: " + error)
                            else SystemClock.sleep(1000)
                        }
                    }
                },
            )
        }
    }

    companion object {
        /** 未設定時はキットのリセットなしを示す 0、設定済みのトークンは安定した正の値にする。 */
        internal fun resetEpochFor(token: String): Long {
            if (token.isEmpty()) return 0L
            val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
            return (ByteBuffer.wrap(digest).long and Long.MAX_VALUE).coerceAtLeast(1L)
        }

        @JvmStatic
        @JvmOverloads
        fun open(context: Context, armOnOpen: Boolean = true): CrashGuard {
            val guard = CrashGuard(context)
            try {
                if (
                    guard.file.getBaseFile().exists() ||
                        File(guard.file.getBaseFile().getPath() + ".bak").exists()
                ) {
                    if (guard.file.getBaseFile().length() > 16384)
                        throw IOException("Guard file bounds")
                    val p = Properties()
                    guard.file.openRead().use { input ->
                        p.load(input)
                    }
                    guard.state = CrashLoopState.decode(p)
                }
                var reset: String = ""
                if (UnlockGate.isUnlocked(context)) {
                    try {
                        val config = callConfigProvider(context, "config", null, null)
                        if (config != null) reset = config.getString("guard_reset_token", "")
                    } catch (ignored: Throwable) {
                        /* 起動時に設定アプリのデータを読めない場合は前回のトークンを維持する。 */
                    }
                }
                val boot = Global.getInt(context.getContentResolver(), Global.BOOT_COUNT, -1)
                val exits = ArrayList<CrashLoopState.Exit?>()
                for (exit in
                    context
                        .getSystemService<ActivityManager?>(ActivityManager::class.java)
                        ?.getHistoricalProcessExitReasons(context.getPackageName(), 0, 32)
                        .orEmpty()) {
                    if (context.getPackageName() == exit.getProcessName())
                        exits.add(
                            CrashLoopState.Exit(
                                exit.getPid(),
                                exit.getTimestamp(),
                                exit.getReason(),
                                exit.getStatus(),
                                exit.getImportance(),
                                exit.getDescription(),
                            ),
                        )
                }
                val now = System.currentTimeMillis()
                val hostVersion = runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
                }.getOrDefault(0L)
                guard.state.observe(now, boot, reset, exits, BuildConfig.VERSION_CODE, hostVersion)
                if (!guard.state.blocked) guard.beginStartupAttempt(now)
                if (guard.allowsHooks() && armOnOpen) {
                    guard.state.arm(Process.myPid(), now)
                    guard.armed = true
                }
                guard.save() // フック登録前に監視状態を永続化する。
            } catch (error: Throwable) {
                guard.state.stop("guard_error", System.currentTimeMillis())
                try {
                    guard.save()
                } catch (ignored: Throwable) {}
                Hooks.log("GalaxyBar: guard failed closed: " + error)
            }
            guard.publishWhenUnlocked()
            Hooks.log(
                ("GalaxyBar: crash guard " +
                    (if (!guard.allowsHooks()) "BLOCKED " + guard.blockCause
                    else if (guard.armed) "armed" else "idle") +
                    "; recent crashes=" +
                    guard.state.crashes.size),
            )
            return guard
        }

        @JvmStatic
        fun failClosed(context: Context, error: Throwable?) {
            Hooks.log("GalaxyBar: guard unavailable; hooks not installed: " + error)
            Thread(
                    Runnable {
                        try {
                            val data = Bundle()
                            data.putBoolean("blocked", true)
                            data.putString("cause", "guard_error")
                            callConfigProvider(context, "guard_status", null, data)
                        } catch (ignored: Throwable) {}
                    },
                    "GalaxyBarGuardFailure",
                )
                .start()
        }

        /** モジュール更新時の道連れ終了を避けるため unstable client 経由で ConfigProvider を呼び出す。 */
        private fun callConfigProvider(
            context: Context,
            method: String,
            arg: String?,
            extras: Bundle?,
        ): Bundle? =
            context.contentResolver.acquireUnstableContentProviderClient(ConfigProvider.URI!!)
                ?.use { client -> client.call(method, arg, extras) }
    }
}
