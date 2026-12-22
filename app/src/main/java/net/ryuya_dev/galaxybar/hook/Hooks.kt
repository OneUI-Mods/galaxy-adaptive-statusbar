package net.ryuya_dev.galaxybar.hook

import android.content.Context
import android.content.pm.ApplicationInfo
import dev.ryuya.xposedkit.AutoDeoptSession
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import net.ryuya_dev.galaxybar.BuildConfig
import net.ryuya_dev.galaxybar.compat.compatibleName

/** 解析中に追加された対象を取りこぼさないよう、登録時期と解除単位で分ける。 */
internal enum class DeoptFeature(val key: String) {
    LAUNCHER("launcher"),
    SYSTEM_UI("systemui"),
    COLORS("systemui_colors"),
    DEX17("systemui_dex17"),
    DEX17_COLORS("systemui_dex17_colors"),
}

/** 現在接続中の API 102 のフレームワークに対するフックを管理する。 */
object Hooks {
    @Volatile private var framework: XposedInterface? = null
    @Volatile private var moduleInfo: ApplicationInfo? = null
    private val deoptSessions = mutableMapOf<DeoptFeature, AutoDeoptSession>()
    private val recordingSession = ThreadLocal<AutoDeoptSession>()
    private val ids = AtomicLong()
    private val calls = ReentrantReadWriteLock()
    @Volatile private var retiresInPlace = false
    @Volatile private var retired = false

    fun enableRetirement() { retiresInPlace = true }

    fun stopDispatch(save: () -> Unit): Boolean {
        val lock = calls.writeLock()
        if (!lock.tryLock()) return false
        try {
            save()
            retired = true
            return true
        } finally {
            lock.unlock()
        }
    }

    @JvmStatic
    fun attach(api: XposedInterface) {
        check(api.apiVersion >= 102) { "libxposed API 102 required" }
        retireDeoptSessions()
        moduleInfo = (api as? XposedModule)?.moduleApplicationInfo
        framework = api
        api.log(4, "GalaxyModule", "libxposed API 102 attached")
    }

    /** 登録に成功したメソッドを集め、登録処理を抜けてから呼び出し元の解析を依頼する。 */
    internal fun <T> withDeoptSession(
        feature: DeoptFeature,
        loader: ClassLoader,
        context: Context?,
        install: (AutoDeoptSession) -> T,
    ): T {
        val session = synchronized(deoptSessions) {
            deoptSessions.getOrPut(feature) {
                AutoDeoptSession(
                    module = api(),
                    loader = loader,
                    moduleInfo = moduleInfo,
                    moduleVersion = BuildConfig.VERSION_CODE,
                    feature = feature.key,
                    logTag = "GalaxyBar",
                )
            }
        }
        val previous = recordingSession.get()
        if (previous === session) return install(session)
        recordingSession.set(session)
        try {
            val result = install(session)
            if (context != null) session.scheduleCallGraph(context)
            return result
        } catch (error: Throwable) {
            synchronized(deoptSessions) { deoptSessions.remove(feature, session) }
            session.retire()
            throw error
        } finally {
            if (previous == null) recordingSession.remove() else recordingSession.set(previous)
        }
    }

    internal fun retireDeoptSession(feature: DeoptFeature) {
        synchronized(deoptSessions) { deoptSessions.remove(feature) }?.retire()
    }

    internal fun retireDeoptSessions() {
        synchronized(deoptSessions) {
            deoptSessions.values.forEach { it.retire() }
            deoptSessions.clear()
        }
    }

    /** 即時実行なら登録元に含め、遅延実行なら登録元が有効な間だけ別の解析を始める。 */
    internal fun deferredRegistration(
        feature: DeoptFeature,
        loader: ClassLoader,
        install: () -> Unit,
    ): (Context?) -> Unit {
        val owner = checkNotNull(recordingSession.get())
        return { context ->
            if (synchronized(deoptSessions) { deoptSessions.containsValue(owner) }) {
                if (recordingSession.get() === owner) install()
                else withDeoptSession(feature, loader, context) { install() }
            }
        }
    }

    @kotlin.jvm.JvmStatic
    private fun api(): XposedInterface =
        checkNotNull(framework) { "Modern hook framework not attached" }

    @JvmStatic
    fun hook(method: Executable, callback: HookCallback): HookCallback.Unhook =
        HookCallback.Unhook(
            api()
                .hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .setId("galaxy-${ids.incrementAndGet()}")
                .intercept { chain ->
                    if (!retiresInPlace) callback.intercept(chain)
                    else if (retired) chain.proceed()
                    else {
                        val lock = calls.readLock()
                        lock.lock()
                        try {
                            if (retired) chain.proceed() else callback.intercept(chain)
                        } finally {
                            lock.unlock()
                        }
                    }
                }
        ).also {
            if (method is Method) recordingSession.get()?.record(method)
        }

    @JvmStatic
    fun hookAllMethods(
        type: Class<*>,
        name: String?,
        callback: HookCallback,
    ): MutableSet<HookCallback.Unhook> {
        val installed = linkedSetOf<HookCallback.Unhook>()
        try {
            for (method in type.declaredMethods) if (method.compatibleName() == name)
                installed += hook(method, callback)
            return installed
        } catch (error: Throwable) {
            installed.forEach { it.unhook() }
            throw error
        }
    }

    @JvmStatic
    fun hookAllConstructors(
        type: Class<*>,
        callback: HookCallback,
    ): MutableSet<HookCallback.Unhook> {
        val installed = linkedSetOf<HookCallback.Unhook>()
        try {
            for (constructor in type.declaredConstructors) installed += hook(constructor, callback)
            return installed
        } catch (error: Throwable) {
            installed.forEach { it.unhook() }
            throw error
        }
    }

    @JvmStatic
    fun deoptimize(method: Executable) {
        val session = recordingSession.get()
        if (session == null) {
            check(api().deoptimize(method)) { "Could not deoptimize $method" }
            return
        }
        // 同期処理の戻り値は今回の成功件数なので、試行済みによるスキップは失敗に含めない。
        val attemptsBefore = session.attemptedCount
        val successes = session.deoptimizeSync(listOf(method))
        check(successes > 0 || session.attemptedCount == attemptsBefore) {
            "Could not deoptimize $method"
        }
    }

    @JvmStatic
    fun log(message: String) {
        framework?.log(4, "GalaxyModule", message)
    }

    @JvmStatic
    fun log(error: Throwable) {
        framework?.log(6, "GalaxyModule", error.toString(), error)
    }
}
