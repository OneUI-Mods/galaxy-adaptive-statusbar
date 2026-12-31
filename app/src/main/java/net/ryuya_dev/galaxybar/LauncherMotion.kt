package net.ryuya_dev.galaxybar

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.PowerManager
import android.os.RemoteException
import android.os.SystemClock
import android.os.Trace
import android.os.UserManager
import dev.ryuya.xposedkit.snapshotValues
import net.ryuya_dev.galaxybar.compat.compatibleName
import net.ryuya_dev.galaxybar.hook.DeoptFeature
import net.ryuya_dev.galaxybar.hook.HookCallback
import net.ryuya_dev.galaxybar.hook.HookCallback.MethodHookParam
import net.ryuya_dev.galaxybar.hook.HookCallback.Unhook
import net.ryuya_dev.galaxybar.hook.Hooks
import net.ryuya_dev.galaxybar.hook.Reflect
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.ArrayList
import java.util.WeakHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.function.Consumer
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmField
import kotlin.math.log
import kotlin.math.max
import kotlin.math.min

/** 標準処理と Home Up の計算を経た、タスクウィンドウの最終的な変形を監視する。 */
class LauncherMotion(
    context: Context,
    loader: ClassLoader,
    protection: CrashGuard,
) {
    private val context: Context
    private val loader: ClassLoader
    private val protection: CrashGuard
    private val main: Handler = Handler(Looper.getMainLooper())
    private val io: ExecutorService? =
        Executors.newSingleThreadExecutor(
            ThreadFactory { r: Runnable? ->
                val t = Thread(r, "GalaxyBarMotionConfig")
                t.setDaemon(true)
                t
            },
        )
    private val sessions: MutableMap<Any?, LauncherMotion.Session?> =
        WeakHashMap<Any?, LauncherMotion.Session?>()
    private val hooks: MutableList<Unhook?> = ArrayList<Unhook?>()
    private var foreground: LauncherMotion.Session? = null
    private val overview: LauncherOverview
    @Volatile private var endpoint: IBinder? = null
    private var enabled: Boolean = false
    private var failed: Boolean = false
    @Volatile private var revision: Int = 0
    private var appliedRevision: Int = -1
    private var registered = false
    @Volatile private var retired = false
    private var wanted = false

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refresh()
        }
    }
    private var updateFields: UpdateFields? = null

    private class UpdateFields(val playerClass: Class<*>, val infoClass: Class<*>) {
        val point = Reflect.field(infoClass, "point")
        val crop = Reflect.field(infoClass, "crop")
        val scale = Reflect.field(infoClass, "scale")
        val alpha = Reflect.field(infoClass, "alpha")
        val cornerRadius = Reflect.field(infoClass, "cornerRadius")
        val forward = Reflect.field(playerClass, "isForward")
        val taskId = Reflect.noArgMethod(playerClass, "getRunningTaskId")

        fun readFloat(field: Field, receiver: Any): Float =
            if (field.type == Float::class.javaPrimitiveType) field.getFloat(receiver)
            else (field.get(receiver) as Number).toFloat()
    }
    private var heartbeatDue = 0L
    private var heartbeatCheckingDisplay = false
    private val heartbeat: Runnable = Runnable {
        try {
            runHeartbeat()
        } catch (error: Throwable) {
            fail(error)
        }
    }
    private val observer: ContentObserver =
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                if (retired) return
                val key = uri?.lastPathSegment
                if (uri != null && uri != ConfigProvider.URI &&
                    key != "enabled" && key != "motion" && key != "motion_endpoint"
                ) return
                if (
                    uri == null || uri == ConfigProvider.URI || "enabled" == key || "motion" == key
                ) {
                    disable()
                    failed = !protection.allowsHooks()
                }
                refresh()
            }
        }

    init {
        this.context = context
        this.loader = loader
        this.protection = protection
        overview =
            LauncherOverview(
                context,
                main,
                object : LauncherOverview.Sink {
                    override fun frame(
                        owner: Any?,
                        task: Int,
                        opening: Boolean,
                        recent: Boolean,
                        rect: RectF,
                        alpha: Float,
                        radius: Float,
                    ) {
                        if (!enabled || endpoint == null) return
                        var s = sessions.get(owner)
                        if (s == null || s.ended || s != foreground) s = begin(owner)
                        val now = SystemClock.uptimeMillis()
                        s.lastSent = now
                        s.last =
                            MotionFrame(
                                s.id,
                                now,
                                opening,
                                task,
                                recent,
                                recent,
                                rect.left,
                                rect.top,
                                rect.width(),
                                rect.height(),
                                max(0f, min(1f, alpha)),
                                -1f,
                                max(0f, radius),
                                false,
                            )
                        send(s.last!!)
                    }

                    override fun end(owner: Any?) {
                        val s = sessions.get(owner)
                        if (s != null) this@LauncherMotion.end(s)
                    }
                },
                Consumer { error: Throwable? -> this.fail(error) },
            )
        try {
            registerMotion()
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun registerMotion() {
        if (
            !HookCompatibility.matchesLauncherVersion(
                Build.VERSION.SDK_INT,
                context
                    .getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0)
                    .getLongVersionCode(),
            )
        ) {
            Hooks.log("GalaxyBar: unsupported One UI Home version; motion hooks not installed")
            return
        }
        context.contentResolver.registerContentObserver(ConfigProvider.URI!!, true, observer)
        registered = true
        context.registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_UNLOCKED),
            Context.RECEIVER_NOT_EXPORTED)
        // 監視の空白期間に設定と送信先の両方が変わるため、退避値は適用しない。
        refresh()
    }

    internal val awaitingInitialConfiguration: Boolean
        get() = registered && appliedRevision < 0

    fun readyForHotReload(): Boolean =
        registered && appliedRevision == revision && !failed &&
            sessions.snapshotValues().none { it?.ended == false } && !overview.ownsCard()

    fun currentConfiguration(): Pair<Boolean, IBinder?> = Pair(wanted, endpoint)

    fun close() {
        retired = true
        if (registered) {
            registered = false
            runCatching { context.contentResolver.unregisterContentObserver(observer) }.onFailure(Hooks::log)
            runCatching { context.unregisterReceiver(unlockReceiver) }.onFailure(Hooks::log)
        }
        main.removeCallbacksAndMessages(null)
        io?.shutdownNow()
        disable()
        endpoint = null
    }

    private fun applyConfiguration(requested: Boolean, binder: IBinder?) {
        wanted = requested
        endpoint = binder
        if (!wanted) {
            disable()
            failed = !protection.allowsHooks()
        } else if (!enabled && !failed && protection.allowsHooks()) {
            protection.arm()
            // 通常起動ではコンストラクタを抜けた後に、設定に応じて初めて登録する。
            Hooks.withDeoptSession(DeoptFeature.LAUNCHER, loader, context) { install() }
            enabled = true
        }
    }

    private fun refresh() {
        if (retired) return
        val request = ++revision
        io!!.execute {
            if (retired || request != revision) return@execute
            try {
                if (context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return@execute
                if (retired || request != revision) return@execute
                val result = checkNotNull(context.contentResolver.call(
                    ConfigProvider.URI!!, "motion_endpoint", null, null,
                ))
                check(result.containsKey("enabled") && result.containsKey("motion"))
                val requested = result.getBoolean("enabled") && result.getBoolean("motion")
                val binder = result.getBinder("motion_endpoint")
                main.post {
                    if (retired || request != revision) return@post
                    try {
                        applyConfiguration(requested, binder)
                        appliedRevision = request
                        protection.markStartupHealthy()
                    } catch (error: Throwable) {
                        fail(error)
                    }
                }
            } catch (error: Throwable) {
                main.post {
                    if (!retired && request == revision) {
                        disable()
                        endpoint = null
                        // 更新直後の一時的な切断中も、次の変更通知を待たずに再接続する。
                        main.postDelayed({ if (!retired && request == revision) refresh() }, 2_000L)
                    }
                }
            }
        }
    }

    private fun install() {
        val player = Reflect.findClass(LauncherMotion.PLAYER, loader)
        val input =
            Reflect.findClass(
                "com.honeyspace.transition.anim.floating.entity.FloatingInputData",
                loader,
            )
        val desktop =
            Reflect.findClass(
                "com.honeyspace.transition.anim.floating.entity.DesktopInputData",
                loader,
            )
        val transaction =
            Reflect.findClass("com.honeyspace.transition.utils.SurfaceTransaction", loader)
        val start: HookCallback =
            object : HookCallback() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    try {
                        if (!enabled) return
                        overview.stop()
                        val s = begin(p.thisObject)
                        s.input = p!!.args!![0]
                        s.opening = Reflect.getBooleanField(p!!.args!![0]!!, "isForward")
                        s.spring = p.method!!.compatibleName() == "startSpring"
                    } catch (error: Throwable) {
                        fail(error)
                    }
                }

                override fun afterHookedMethod(p: MethodHookParam) {
                    try {
                        val s = sessions.get(p.thisObject)
                        if (s == null || !enabled) return
                        val animator: AnimatorSet? =
                            Reflect.callMethod(p!!.args!![0]!!, "getAnimatorSet") as AnimatorSet?
                        if (!s.spring && s.duration <= 0) {
                            val params =
                                Reflect.getObjectField(p.thisObject!!, "appTransitionParams")
                            val opening = Reflect.callMethod(params!!, "getOpenParams")
                            s.duration =
                                ((Reflect.callMethod(opening!!, "getWindowPositionDuration")
                                        as Number)
                                    .toFloat() * ValueAnimator.getDurationScale())
                        }
                        animator!!.addListener(
                            object : AnimatorListenerAdapter() {
                                override fun onAnimationEnd(ignored: Animator) {
                                    end(s)
                                    animator!!.removeListener(this)
                                }

                                override fun onAnimationCancel(ignored: Animator) {
                                    end(s)
                                }
                            },
                        )
                    } catch (error: Throwable) {
                        fail(error)
                    }
                }
            }
        hooks.add(
            Reflect.findAndHookMethod(
                player,
                "start",
                input,
                Boolean::class.javaPrimitiveType,
                start,
            ),
        )
        hooks.add(Reflect.findAndHookMethod(player, "startSpring", input, desktop, start))
        hooks.add(
            Reflect.findAndHookMethod(
                player,
                "makeUpdateInfo",
                transaction,
                object : HookCallback() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        try {
                            if (
                                !enabled ||
                                    endpoint == null ||
                                    p.hasThrowable() ||
                                    overview.ownsCard()
                            )
                                return
                            val s = sessions.get(p.thisObject)
                            if (s == null || s.ended || s != foreground) return
                            if (!s.verified) {
                                if (!fullscreen(p.thisObject)) return
                                s.verified = true
                            }
                            val now = SystemClock.uptimeMillis()
                            if (now == s.lastSent) return
                            val receiver = checkNotNull(p.thisObject)
                            val info = checkNotNull(p.getResult())
                            val fields = updateFields?.takeIf {
                                it.playerClass == receiver.javaClass && it.infoClass == info.javaClass
                            } ?: UpdateFields(receiver.javaClass, info.javaClass).also { updateFields = it }
                            val point = fields.point.get(info) as PointF
                            val crop = fields.crop.get(info) as Rect
                            val scale = fields.readFloat(fields.scale, info)
                            val width = crop.width() * scale
                            var remaining: Float = -1f
                            val opening = fields.forward.get(receiver) as Boolean
                            if (opening != s.opening) {
                                s.opening = opening
                                // 遷移先が変わると、それまでの終了時刻の予測は使えない。
                                s.spring = true
                            }
                            if (!s.spring && !s.interactive && s.duration > 0)
                                remaining = max(0f, s.duration - (now - s.started))
                            s.lastSent = now
                            val task = (fields.taskId.invoke(receiver) as Number).toInt()
                            s.last =
                                MotionFrame(
                                    s.id,
                                    now,
                                    s.opening,
                                    task,
                                    s.interactive,
                                    overview.followsTask(task),
                                    point.x + crop.left * scale,
                                    point.y + crop.top * scale,
                                    width,
                                    crop.height() * scale,
                                    fields.readFloat(fields.alpha, info),
                                    remaining,
                                    fields.readFloat(fields.cornerRadius, info) * scale,
                                    false,
                                )
                            send(s.last!!)
                        } catch (error: Throwable) {
                            fail(error)
                        }
                    }
                },
            ),
        )
        val finish: HookCallback =
            object : HookCallback() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    val s = sessions.get(p.thisObject)
                    if (s != null) end(s)
                }
            }
        for (method in HookCompatibility.playerFinishMethods(Build.VERSION.SDK_INT)!!) hooks.add(
            Reflect.findAndHookMethod(player, method!!, finish),
        )
        // start や startSpring の前に、以前の AnimatorSet を一時停止したまま移動が始まる場合がある。
        val gesture: HookCallback =
            object : HookCallback() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    try {
                        if (!enabled) return
                        var s = sessions.get(p.thisObject)
                        if (s == null || s.ended || s != foreground) s = begin(p.thisObject)
                        foreground = s
                        s.interactive = true
                        s.spring = true
                        postponeHeartbeat()
                    } catch (error: Throwable) {
                        fail(error)
                    }
                }
            }
        hooks.add(hookPlayerCatch(player, gesture))
        hooks.add(
            Reflect.findAndHookMethod(
                player,
                "moving",
                RectF::class.java,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
                gesture,
            ),
        )
        val valuePlayer =
            Reflect.findClass(
                "com.honeyspace.transition.anim.floating.animator.ValueAnimPlayer",
                loader,
            )
        val function = Reflect.findClass("kotlin.jvm.functions.Function1", loader)
        hooks.add(
            Reflect.findAndHookMethod(
                valuePlayer,
                "play",
                function,
                object : HookCallback() {
                    override fun beforeHookedMethod(p: MethodHookParam) {
                        try {
                            if (!enabled || foreground == null) return
                            val calculator = Reflect.getObjectField(p.thisObject!!, "calculator")
                            if (Reflect.callMethod(calculator!!, "getInput") !== foreground!!.input)
                                return
                            foreground!!.duration =
                                ((Reflect.callMethod(calculator!!, "getPositionDuration") as Number)
                                    .toFloat() * ValueAnimator.getDurationScale())
                        } catch (error: Throwable) {
                            fail(error)
                        }
                    }
                },
            ),
        )
        overview.install(loader, hooks)
        Hooks.log("GalaxyBar: One UI Home window motion hooks installed")
    }

    private fun fullscreen(player: Any?): Boolean {
        if (Reflect.getBooleanField(player!!, "isMultiTargets")) return false
        val targets = Reflect.getObjectField(player!!, "finalRemoteTargets")
        if (targets == null) return false
        val apps: Array<Any?>? = Reflect.callMethod(targets, "getApps") as Array<Any?>?
        if (apps == null) return false
        for (target in apps) {
            val info = Reflect.getObjectField(target!!, "taskInfo")
            if (info == null || Reflect.getIntField(info, "displayId") != 0) continue
            val configuration = Reflect.getObjectField(target!!, "windowConfiguration")
            if (
                Reflect.callMethod(configuration!!, "getWindowingMode") as Int? == 1 &&
                    Reflect.callMethod(configuration!!, "getActivityType") as Int? == 1
            )
                return true
        }
        return false
    }

    private fun send(frame: MotionFrame) {
        val target: IBinder? = endpoint
        if (target == null) return
        val data = Parcel.obtain()
        try {
            frame.write(data)
            if (!target.transact(IBinder.FIRST_CALL_TRANSACTION, data, null, IBinder.FLAG_ONEWAY))
                endpoint = null
        } catch (error: RemoteException) {
            endpoint = null
        } catch (error: RuntimeException) {
            endpoint = null
        } finally {
            data.recycle()
        }
    }

    private fun end(s: LauncherMotion.Session) {
        if (s.ended) return
        s.ended = true
        // 入力からプレイヤーとアニメーションを参照できるため、終了後は他のモジュールのコールバックごと解放する。
        s.input = null
        send(
            MotionFrame(
                s.id,
                SystemClock.uptimeMillis(),
                s.opening,
                0,
                false,
                false,
                0f,
                0f,
                0f,
                0f,
                0f,
                -1f,
                0f,
                true,
            ),
        )
    }

    private fun begin(player: Any?): LauncherMotion.Session {
        val previous = sessions.remove(player)
        if (previous != null) end(previous)
        val s = LauncherMotion.Session()
        s.id = SystemClock.elapsedRealtimeNanos()
        s.started = SystemClock.uptimeMillis()
        sessions.put(player, s)
        foreground = s
        return s
    }

    private fun postponeHeartbeat() {
        val first = heartbeatDue == 0L
        heartbeatDue = SystemClock.uptimeMillis() + HEARTBEAT_MS
        if (first) main.postAtTime(heartbeat, heartbeatDue)
    }

    private fun runHeartbeat() {
        if (heartbeatDue == 0L) return
        if (SystemClock.uptimeMillis() < heartbeatDue) {
            main.postAtTime(heartbeat, heartbeatDue)
            return
        }
        heartbeatDue = 0L
        val session = foreground ?: return
        if (!enabled || session.ended || !session.interactive || heartbeatCheckingDisplay) return
        heartbeatCheckingDisplay = true
        io!!.execute {
            val tracing = Trace.isEnabled()
            if (tracing) Trace.beginSection("Galaxy Bar launcher heartbeat display check")
            val available = try {
                runCatching {
                    context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
                        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
                }.getOrDefault(false)
            } finally {
                if (tracing) Trace.endSection()
            }
            main.post {
                if (retired) return@post
                heartbeatCheckingDisplay = false
                try {
                    finishHeartbeat(session, available)
                } catch (error: Throwable) {
                    fail(error)
                }
            }
        }
    }

    private fun finishHeartbeat(session: Session, available: Boolean) {
        if (!enabled) return
        val current = foreground ?: return
        if (current.ended || !current.interactive) return
        if (session !== current) {
            if (heartbeatDue == 0L) postponeHeartbeat()
            return
        }
        if (!available) {
            for (active in sessions.snapshotValues()) {
                if (active?.interactive == true) end(active)
            }
            return
        }
        if (heartbeatDue != 0L) return

        val now = SystemClock.uptimeMillis()
        val frame = session.last
        if (frame != null && now - session.lastSent >= 60) {
            send(
                MotionFrame(
                    frame.session,
                    now,
                    frame.opening,
                    frame.taskId,
                    true,
                    frame.overview,
                    frame.x,
                    frame.y,
                    frame.width,
                    frame.height,
                    frame.alpha,
                    -1f,
                    frame.radius,
                    false,
                ),
            )
            session.lastSent = now
        }
        postponeHeartbeat()
    }

    private fun disable() {
        if (enabled) Hooks.retireDeoptSession(DeoptFeature.LAUNCHER)
        enabled = false
        overview.stop()
        if (heartbeatDue != 0L) {
            heartbeatDue = 0L
            main.removeCallbacks(heartbeat)
        }
        for (session in sessions.snapshotValues()) if (session != null) end(session)
        sessions.clear()
        foreground = null
        for (hook in hooks) {
            try {
                hook!!.unhook()
            } catch (error: Throwable) {
                Hooks.log(error)
            }
        }
        hooks.clear()
        protection.disarm()
    }

    private fun fail(error: Throwable?) {
        disable()
        failed = true
        protection.initializationFailed(error)
        Hooks.log("GalaxyBar: launcher motion disabled: " + error)
    }

    private class Session {
        @JvmField var id: Long = 0
        @JvmField var started: Long = 0
        @JvmField var lastSent: Long = 0
        @JvmField var opening: Boolean = false
        @JvmField var spring: Boolean = false
        @JvmField var verified: Boolean = false
        @JvmField var ended: Boolean = false
        @JvmField var interactive: Boolean = false
        @JvmField var duration: Float = 0f
        @JvmField var last: MotionFrame? = null
        @JvmField var input: Any? = null
    }

    companion object {
        private const val PLAYER: String = "com.honeyspace.transition.anim.floating.PlayerImpl"
        private const val HEARTBEAT_MS = 75L

        internal fun hookPlayerCatch(player: Class<*>, gesture: HookCallback): Unhook {
            fun find(vararg types: Class<*>) =
                Reflect.findMethodOrNull(player, "catch", *types)?.takeIf {
                    !Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE
                }

            // 従来の2引数版を優先し、タブレットの1引数版でも同じジェスチャーを監視する。
            val method = find(RectF::class.java, Boolean::class.javaPrimitiveType!!)
                ?: find(RectF::class.java)
                ?: error("Method not found: ${player.name}.catch(RectF, boolean) or catch(RectF)")
            return Hooks.hook(method, gesture)
        }
    }
}
