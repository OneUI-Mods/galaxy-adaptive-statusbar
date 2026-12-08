package net.ryuya_dev.galaxybar

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings.Global
import android.util.AtomicFile
import net.ryuya_dev.galaxybar.hook.Hooks
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.ArrayList
import java.util.Properties
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadFactory
import kotlin.jvm.JvmOverloads
import kotlin.jvm.JvmStatic
import kotlin.math.log

/*
 * Checked before color hooks are installed. No polling, wake locks, or uncaught-handler changes.
 */
class CrashGuard private constructor(context: Context) {
    private val context: Context
    private val file: AtomicFile
    private val reports = ThreadPoolExecutor(
        1, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>(),
        ThreadFactory { task -> Thread(task, "GalaxyBarGuardReport") },
    ).apply { allowCoreThreadTimeOut(true) }

    private val receiverLock = Any()
    private var unlockReceiver: BroadcastReceiver? = null
    private var retired: Boolean = false

    internal fun readyForHotReload() = reports.activeCount == 0 && reports.queue.isEmpty()

    internal fun retire() {
        synchronized(receiverLock) { retired = true }
        unregisterUnlockReceiver()
        reports.shutdown()
    }

    private fun unregisterUnlockReceiver() {
        val receiver = synchronized(receiverLock) {
            unlockReceiver.also { unlockReceiver = null }
        } ?: return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            /* 既に解除済みの場合は無視する。 */
        }
    }

    private var state: CrashLoopState = CrashLoopState()
    private var armed: Boolean = false

    init {
        this.context = context
        val device = context.createDeviceProtectedStorageContext()
        file = AtomicFile(File(device.getFilesDir(), "galaxybar-crash-guard.properties"))
    }

    fun allowsHooks(): Boolean {
        return !state.blocked
    }

    @Throws(IOException::class)
    fun arm() {
        val pid = Process.myPid()
        if (armed) return
        state.arm(pid, System.currentTimeMillis())
        save() // Durable before enabling color or launcher hooks.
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
            publishWhenUnlocked()
            Hooks.log("GalaxyBar: guard disarm failed: " + error)
        }
    }

    fun initializationFailed(error: Throwable?) {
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

    private fun publishWhenUnlocked() {
        if (synchronized(receiverLock) { retired }) return
        if (
            (context.getSystemService<UserManager?>(UserManager::class.java)?.isUserUnlocked() ==
                true)
        ) {
            publish()
            return
        }
        val receiver: BroadcastReceiver =
            object : BroadcastReceiver() {
                private var handled: Boolean = false

                override fun onReceive(c: Context?, i: Intent?) {
                    if (handled) return
                    handled = true
                    unregisterUnlockReceiver()
                    if (!synchronized(receiverLock) { retired }) publish()
                }
            }
        synchronized(receiverLock) {
            if (retired || unlockReceiver != null) return
            unlockReceiver = receiver
        }
        try {
            context.registerReceiver(
                receiver,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                Context.RECEIVER_NOT_EXPORTED,
            )
        } catch (error: Throwable) {
            synchronized(receiverLock) {
                if (unlockReceiver === receiver) unlockReceiver = null
            }
            Hooks.log("GalaxyBar: unlock receiver registration failed: $error")
        }
    }

    private fun publish() {
        val result = Bundle()
        result.putBoolean("blocked", state.blocked)
        result.putInt("count", state.crashes.size)
        result.putString("cause", state.cause)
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
                if (
                    (context
                        .getSystemService<UserManager?>(UserManager::class.java)
                        ?.isUserUnlocked() == true)
                ) {
                    try {
                        val config = callConfigProvider(context, "config", null, null)
                        if (config != null) reset = config.getString("guard_reset_token", "")
                    } catch (ignored: Throwable) {
                        /* Companion CE data may be unavailable at startup. */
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
                if (!guard.state.blocked && armOnOpen) {
                    guard.state.arm(Process.myPid(), now)
                    guard.armed = true
                }
                guard.save() // Arm durably before executing any color-hook initialization.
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
                    (if (guard.state.blocked) "BLOCKED " + guard.state.cause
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
