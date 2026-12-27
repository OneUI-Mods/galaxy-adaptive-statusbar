package net.ryuya_dev.galaxybar

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap.CompressFormat
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.PorterDuff.Mode
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Choreographer
import android.view.Choreographer.FrameCallback
import android.view.Surface
import android.view.SurfaceControl
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import net.ryuya_dev.galaxybar.compat.compatibleName
import net.ryuya_dev.galaxybar.hook.Hooks
import net.ryuya_dev.galaxybar.hook.Reflect
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayList
import java.util.Collections
import java.util.HashMap
import java.util.HashSet
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadFactory
import java.util.function.Consumer
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmRecord
import kotlin.jvm.JvmStatic
import kotlin.math.log
import kotlin.math.max
import kotlin.math.min

/* UIスレッドで座標を取得し、単一のワーカーでキャプチャと解析を行い、UIスレッドで配色する。 */
class Engine(private val root: View, private val onDetached: (Engine) -> Unit) {
    private val context: Context = root.context
    private val powerManager: PowerManager? = context.getSystemService(PowerManager::class.java)
    private val keyguardManager: KeyguardManager? = context.getSystemService(KeyguardManager::class.java)
    private val motion: StatusBarMotion
    private val main: Handler = Handler(Looper.getMainLooper())
    private val wakeups =
        CaptureWakeups(
            { callback, delay -> main.postDelayed(callback, delay) },
            { main.removeCallbacks(it) },
            { tick() },
        )
    private val capturePacing = CapturePacing()
    private val fadeGeometry = Rect()
    private data class DisplayAvailability(val canSample: Boolean, val powerSave: Boolean)

    @Volatile private var displayAvailability: DisplayAvailability? = null
    @Volatile private var displayGeneration = 0
    @Volatile private var lastDisplayVerifiedAtMs = 0L
    @Volatile private var lastDisplayVerifiedGeneration = -1
    private var displayCheckPending = false
    private val settingsObserver: ContentObserver =
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                if (closed || uri?.lastPathSegment == "motion_endpoint") return
                try {
                    configRevision++
                    invalidateCapture()
                    if (uri != null && "motion" == uri.getLastPathSegment()) motion.configure(false)
                    if (uri != null && "charging_motion" == uri.getLastPathSegment())
                        ChargingMotion.configure(false)
                    if (uri != null && "privacy_motion" == uri.getLastPathSegment())
                        PrivacySlide.configure(false)
                    // ワーカーが設定を読む前に旧セッションを無効化する。
                    // キャプチャや設定取得より短い間隔でオフからオンに戻した場合も対象になる。
                    val key: String? = if (uri == null) null else uri.getLastPathSegment()
                    if (uri == null || uri == ConfigProvider.URI || "enabled" == key) {
                        if (key == "enabled") session.status.resume()
                        suspendColors()
                    } else if (
                        java.util.Set.of<String?>(
                                "clock",
                                "notifications",
                                "signals",
                                "battery",
                                "fixed",
                                ColorGrouping.KEY,
                            )
                            .contains(key)
                    )
                        pendingTargetReset = true
                    val revision: Int = configRevision
                    worker.execute(Runnable { refreshConfig(revision) })
                } catch (error: Throwable) {
                    HookEntry.stopHooks(error)
                }
            }
        }
    private val screenState: BroadcastReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(ignored: Context?, intent: Intent) {
                if (closed) return
                displayGeneration++
                resetIdleCadence()
                if (Intent.ACTION_SCREEN_OFF == intent.getAction()) {
                    displayAvailability = DisplayAvailability(false, false)
                    motion.cancel("screen off")
                    PrivacySlide.cancel()
                    ChargingMotion.cancel()
                    session.invalidate()
                    restore()
                    worker.execute(Runnable { releaseCapture() })
                } else displayAvailability = null
                wakeups.request()
            }
        }
    private val worker = ThreadPoolExecutor(
        1, 1, 15, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>(),
        ThreadFactory { task -> Thread(task, "GalaxyBarCapture").apply { priority = Thread.MIN_PRIORITY } },
    ).apply { allowCoreThreadTimeOut(true) }
    private val originals: IdentityHashMap<ImageView?, ColorFilter?> =
        IdentityHashMap<ImageView?, ColorFilter?>()
    private val appliedColors: IdentityHashMap<ImageView?, Int?> =
        IdentityHashMap<ImageView?, Int?>()
    private val networkSpeeds: MutableSet<TextView?>? =
        Collections.newSetFromMap<TextView?>(IdentityHashMap<TextView?, Boolean?>())
    private val modern: MutableSet<View?>? =
        Collections.newSetFromMap<View?>(IdentityHashMap<View?, Boolean?>())
    private val nativeBatteries: MutableSet<View?>? =
        Collections.newSetFromMap<View?>(IdentityHashMap<View?, Boolean?>())
    private val batteries: MutableSet<Drawable?>? =
        Collections.newSetFromMap<Drawable?>(IdentityHashMap<Drawable?, Boolean?>())
    private val texts: MutableSet<TextView?>? =
        Collections.newSetFromMap<TextView?>(IdentityHashMap<TextView?, Boolean?>())
    private val previous: MutableMap<String?, Int?> = ConcurrentHashMap<String?, Int?>()
    // キャプチャ用ワーカーだけが使用し、解析世代の変更時にリセットする。
    private val automaticStates = HashMap<String, AutomaticColorGrouping.State>()
    private val automaticPartColors = HashMap<String, Int>()
    private var lastAppliedTargetsSignature = 0
    private var lastAppliedCrop: Rect? = null
    private var lastAppliedAnalysisEpoch = -1
    private var lastAppliedSummary = ""
    private val fades: MutableMap<String?, ColorFade?> = HashMap<String?, ColorFade?>()
    private val choreographer: Choreographer? = Choreographer.getInstance()
    private val fadeFrame: FrameCallback = FrameCallback { ignored: Long ->
        fadeScheduled = false
        renderFade()
    }
    private var fadeScheduled: Boolean = false
    private var fadeTargets: MutableList<Engine.Target?>? =
        java.util.Collections.emptyList<Engine.Target?>()
    private val fadeCrop: Rect = Rect()
    private var fadeEpoch: Int = 0
    private var fadeRotation: Int = 0
    private var fadeColors: IntArray = IntArray(0)
    private var fadePercentages: IntArray = IntArray(0)
    @Volatile private var config: Bundle = Bundle()
    @Volatile private var busy: Boolean = false
    @Volatile private var protectedContent: Boolean = false
    @Volatile private var unchangedFrames: Int = 0
    private var framePixels: IntArray = IntArray(0)
    private var frameHash: Int = 0
    private var capturedRotation: Int = -1
    private var lastConfig: Long = 0
    @Volatile private var configurationLoaded = false
    @Volatile private var configReads = 0
    private val session = CaptureSession()
    private var retryStatus: Runnable? = null
    private var waitingForVisibility = false
    private val visibleBounds = Rect()
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (waitingForVisibility) availabilityChanged()
    }
    private var watchingPosition = false
    private val positionListener = ViewTreeObserver.OnPreDrawListener {
        if (waitingForVisibility) availabilityChanged()
        true
    }
    private val visibilityListener = ViewTreeObserver.OnWindowVisibilityChangeListener {
        resetIdleCadence(requestWakeup = true)
    }
    private val rootListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit

        override fun onViewDetachedFromWindow(view: View) {
            if (view !== root || closed) return
            onDetached(this@Engine)
            runCatching { close() }.onFailure(Hooks::log)
        }
    }
    private var lastDebug: Long = 0
    private val epoch get() = session.epoch
    private var configRevision: Int = 0
    private var paletteEpoch: Int = 0
    private var analysisEpoch: Int = -1
    @Volatile private var renderState: String = "Color hooks: 0; fade callbacks: 0; fade targets: 0"
    private val stopped get() = session.stopped
    private var wasEnabled: Boolean = false
    private val closed get() = session.closed
    private var applying: Boolean = false
    private var pendingTargetReset: Boolean = false
    private var capture: LayerCapture? = null
    private var state: String = "Hook active; module disabled"
    private var lastError: String = ""
    private var lastMs: Double = 0.0
    private var frames: Long = 0
    private var started: Long = SystemClock.elapsedRealtime()

    private class BarSpan(c: Int) : ForegroundColorSpan(c)

    private data class AutoPart(val area: Rect, val start: Int, val end: Int, val key: String)

    private data class AutoPlan(
        val targets: MutableList<Target?>,
        val colors: Map<String, Int>,
        val settled: Boolean = true,
    )

    @JvmRecord
    private data class Target(
        val view: View?,
        val area: Rect?,
        val start: Int,
        val end: Int,
        val text: String?,
        val key: String?,
        val battery: BatteryAdapter.Geometry?,
        val nativeBattery: NativeBatteryView.Geometry?,
        val autoPart: AutoPart? = null,
        val dateAndTime: Boolean = false,
    ) {
        constructor(
            view: View?,
            area: Rect?,
            start: Int,
            end: Int,
            text: String?,
            key: String?,
        ) : this(view, area, start, end, text, key, null, null)

        constructor(
            view: View?,
            area: Rect?,
            start: Int,
            end: Int,
            text: String?,
            key: String?,
            battery: BatteryAdapter.Geometry?,
        ) : this(view, area, start, end, text, key, battery, null)

        fun hasBattery(): Boolean {
            return battery != null || nativeBattery != null
        }

        override fun toString(): String =
            "Target[view=$view, area=$area, start=$start, end=$end, text=$text, key=$key, battery=$battery, nativeBattery=$nativeBattery]"
    }

    init {
        PrivacySlide.attach(root)
        ChargingMotion.attach(root)
        motion =
            StatusBarMotion(
                root,
                main,
                Consumer { newBackground: Boolean? ->
                    session.invalidate()
                    // 画面の切り替えは不透明度のフェードで行い、初回の配色に前の画面の色を混ぜない。
                    choreographer!!.removeFrameCallback(fadeFrame)
                    fadeScheduled = false
                    fadeTargets = java.util.Collections.emptyList<Engine.Target?>()
                    if (newBackground!!) {
                        fades.clear()
                        paletteEpoch++
                    }
                    resetIdleCadence(requestWakeup = true)
                },
                worker,
            )
        context
            .getContentResolver()
            .registerContentObserver(ConfigProvider.URI!!, true, settingsObserver)
        val filter = IntentFilter()
        filter.addAction(Intent.ACTION_SCREEN_OFF)
        filter.addAction(Intent.ACTION_SCREEN_ON)
        filter.addAction(Intent.ACTION_USER_PRESENT)
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        filter.addAction(Intent.ACTION_CONFIGURATION_CHANGED)
        context.registerReceiver(screenState, filter, Context.RECEIVER_NOT_EXPORTED)
        root.addOnAttachStateChangeListener(rootListener)
        root.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        root.viewTreeObserver.addOnWindowVisibilityChangeListener(visibilityListener)
        Hooks.log(
            ("GalaxyBar: engine root=" +
                root.javaClass.compatibleName() +
                " " +
                root.getWidth() +
                "x" +
                root.getHeight()),
        )
        wakeups.request()
    }

    // ワーカーの加算とメインスレッドのリセットが競合して減速に戻るのを防ぐ。
    @Synchronized
    private fun resetIdleCadence(requestWakeup: Boolean = false) {
        unchangedFrames = 0
        if (requestWakeup && !closed) wakeups.request()
    }

    @Synchronized
    private fun updateIdleCadence(sameFrame: Boolean): Int {
        val prevUnchanged = unchangedFrames
        unchangedFrames = CaptureIntervalPolicy.nextUnchangedFrames(prevUnchanged, sameFrame)
        return prevUnchanged
    }

    private fun tick() {
        if (closed) return
        val availability = displayAvailability
        if (availability == null) {
            checkDisplayAvailability()
            return
        }
        val asleep = !availability.canSample
        if (busy) {
            wakeups.awaitWorker()
            return
        }
        val moving = motion.active()
        val requestedIntervalMs = CaptureIntervalPolicy.intervalMs(
            config.getInt("hz", 10), unchangedFrames, moving, availability.powerSave, protectedContent,
        )
        try {
            val now = SystemClock.elapsedRealtime()
            val enabled = config.getBoolean("enabled")
            val crop = Rect()
            val source = motion.colorSource()
            val sampleWindow: Boolean = moving && source == MotionPalette.Source.WINDOW
            var visible: Boolean =
                root.isAttachedToWindow && root.windowVisibility == View.VISIBLE &&
                    root.isShown && root.alpha > 0f && root.getGlobalVisibleRect(crop)
            if (moving) {
                val movingCrop = motion.sampleCrop()
                visible =
                    root.isAttachedToWindow() &&
                        movingCrop != null &&
                        !motion.waitingForSurface()
                if (movingCrop != null) crop.set(movingCrop)
            }
            var allowed: Boolean =
                enabled &&
                    !stopped &&
                    visible &&
                    !asleep &&
                    (moving || crop.top == 0) &&
                    crop.height() < root.getResources().getDisplayMetrics().heightPixels / 4
            // 座標の対応を確認していない画面の向きでは純正色を維持する。
            val currentDisplay = root.display
            allowed = allowed && currentDisplay != null &&
                currentDisplay.displayId == 0 && currentDisplay.rotation == Surface.ROTATION_0
            val holdCapture = moving && source == MotionPalette.Source.FROZEN && !asleep && enabled && !stopped
            allowed = allowed && !holdCapture
            waitingForVisibility = enabled && !stopped && !asleep && !moving && !allowed
            // 移動だけでバーが再表示される場合はレイアウト通知が来ない。
            watchPosition(waitingForVisibility && currentDisplay?.rotation == Surface.ROTATION_0 &&
                currentDisplay.displayId == 0 && root.windowVisibility == View.VISIBLE)
            // 休止への遷移には待ち時間を課さず、実キャプチャだけに負荷に応じた間隔を適用する。
            if (allowed || holdCapture) {
                val wait = capturePacing.delayMs(now, requestedIntervalMs)
                if (wait > 0L) {
                    wakeups.schedule(wait)
                    return
                }
            }
            if (allowed) motion.prepare(now)
            if (closed) return
            if (!allowed) restoreIfNeeded("capture ineligible", holdCapture)
            var targets = ArrayList<Engine.Target?>()
            var surfaces = arrayOfNulls<SurfaceControl>(0)
            if (allowed) {
                if (moving) {
                    for (view in motion.sourceViews()) collect(view!!, targets)
                    val mapped = ArrayList<Engine.Target?>()
                    for (target in targets) {
                        val area: Rect? =
                            if (sampleWindow) motion.mappedArea(target!!.area!!)
                            else Rect(target!!.area)
                        if (Rect.intersects(area!!, crop))
                            mapped.add(
                                Engine.Target(
                                    target!!.view,
                                    area,
                                    target!!.start,
                                    target!!.end,
                                    target!!.text,
                                    target!!.key,
                                    target!!.battery,
                                    target!!.nativeBattery,
                                    target.autoPart?.let { part ->
                                        val mappedPart =
                                            if (sampleWindow) motion.mappedArea(part.area)
                                            else Rect(part.area)
                                        mappedPart?.let { part.copy(area = it) }
                                    },
                                    target.dateAndTime,
                                ),
                            )
                    }
                    targets = mapped
                } else collect(root, targets)
                if (targets.isEmpty()) {
                    restoreIfNeeded("no targets", holdCapture)
                    allowed = false
                }
            }
            if (allowed) {
                val vr = Reflect.callMethod(root, "getViewRootImpl")
                val surface: SurfaceControl? =
                    Reflect.callMethod(vr!!, "getSurfaceControl") as SurfaceControl?
                val movingSurface: SurfaceControl? =
                    if (moving) motion.overlaySurface() else null
                surfaces =
                    if (movingSurface == null) arrayOf<SurfaceControl?>(surface)
                    else arrayOf<SurfaceControl?>(surface, movingSurface)
            }
            val generation = epoch
            val paletteGeneration = paletteEpoch
            val display = if (allowed) checkNotNull(currentDisplay).displayId else 0
            val rotation = if (allowed) checkNotNull(currentDisplay).rotation else 0
            // 設定は変更のたびに差し替えるため、この処理中は同じ内容を参照できる。
            val settings = config
            val revision = configRevision
            busy = true
            worker.execute {
                process(
                    now, allowed, moving, holdCapture, crop, surfaces, display, rotation, targets,
                    generation, paletteGeneration, settings, revision,
                )
            }
        } catch (t: Throwable) {
            busy = false
            fail(t)
            publishStatus(epoch, stopped)
        }
        // 画面状態・ロック解除・設定変更の通知で処理を再開する。
        // 設定取得の再試行は画面を使える間に限り、スリープ中はタイマーを使わない。
        wakeups.afterTurn(
            !asleep,
            configurationLoaded,
            config.getBoolean("enabled"),
            stopped,
            requestedIntervalMs,
            waitingForVisibility,
        )
    }

    private fun refreshConfig(revision: Int) {
        if (
            (context.getSystemService<UserManager?>(UserManager::class.java)?.isUserUnlocked() !=
                true)
        )
            return
        lastConfig = SystemClock.elapsedRealtime()
        try {
            configReads++
            val fresh =
                checkNotNull(
                    context.getContentResolver().call(ConfigProvider.URI!!, "config", null, null),
                ) {
                    "Settings unavailable"
                }
            main.post(Runnable { acceptConfig(fresh, revision) })
        } catch (error: Throwable) {
            main.post(
                Runnable {
                    if (!closed && revision == configRevision) {
                        configurationLoaded = false
                        suspendColors()
                        // 設定取得の一時的な失敗は画面表示中に再試行する。
                        state = "Waiting for settings"
                        wakeups.request()
                    }
                },
            )
        }
    }

    /** 設定の読み直し中は進行中のフェードを維持し、古いキャプチャ結果だけを破棄する。 */
    private fun invalidateCapture() {
        session.invalidate()
        if (fadeScheduled) fadeEpoch = epoch
    }

    private fun acceptConfig(fresh: Bundle, revision: Int) {
        if (closed || revision != configRevision) return
        val groupingChanged =
            ColorGrouping.fromPreference(config.getString(ColorGrouping.KEY)) !=
                ColorGrouping.fromPreference(fresh.getString(ColorGrouping.KEY))
        invalidateCapture()
        config = fresh
        configurationLoaded = true
        val enabled = fresh.getBoolean("enabled")
        NativeBatteryView.debug = enabled && fresh.getBoolean("debug")
        val statusBarIconOnly = enabled && fresh.getBoolean(BatteryIconOnly.KEY, false)
        val quickPanelIconOnly = enabled && fresh.getBoolean(BatteryIconOnly.QUICK_PANEL_KEY, false)
        if (BatteryIconOnly.configure(statusBarIconOnly, quickPanelIconOnly)) {
            pendingTargetReset = true
        }
        if (pendingTargetReset || groupingChanged) {
            paletteEpoch++
            restore()
            pendingTargetReset = false
        }
        NotificationIconRepair.configure(NotificationIconStyle.fromPreference(fresh.getString(NotificationIconStyle.KEY)))
        if (enabled != wasEnabled) {
            restore()
            session.status.resume()
            lastError = ""
            protectedContent = false
            session.resetErrors()
            wasEnabled = enabled
            if (enabled) {
                try {
                    HookEntry.enableColors()
                    worker.execute(Runnable { BatteryAdapter.validate(context) })
                } catch (error: Throwable) {
                    HookEntry.stopHooks(error)
                    return
                }
            } else HookEntry.disableColors()
        }
        PrivacySlide.configure(
            enabled && fresh.getBoolean("privacy_motion", false),
            fresh.getBoolean("privacy_fallback", true),
        )
        ChargingMotion.configure(enabled && fresh.getBoolean("charging_motion", true))
        NetworkSpeedTintAdapter.setSpacing(fresh.getInt(NetworkSpeedSpacing.KEY, 0))
        motion.configure(
            enabled && fresh.getBoolean("motion", true) && !stopped && !protectedContent,
        )
        updateRenderState()
        resetIdleCadence(requestWakeup = true)
    }

    private fun suspendColors(deferRelease: Boolean = true) {
        session.invalidate()
        val disabled = Bundle(config)
        disabled.putBoolean("enabled", false)
        config = disabled
        wasEnabled = false
        NativeBatteryView.debug = false
        if (BatteryIconOnly.configure(false, false)) pendingTargetReset = true
        motion.configure(false)
        // フック解除と基準値の消去より前に、稼働中のアダプターで表示を復元する。
        try {
            restore()
        } finally {
            if (deferRelease) worker.execute(::releaseCapture) else releaseCapture()
            HookEntry.disableColors()
            updateRenderState()
        }
    }

    private fun updateRenderState() {
        renderState =
            ("Color hooks: " +
                HookRegistry.colorCount() +
                "; fade callbacks: " +
                (if (fadeScheduled) 1 else 0) +
                "; fade targets: " +
                fadeTargets!!.size +
                "; applied views: " +
                (originals.size +
                    texts!!.size +
                    modern!!.size +
                    batteries!!.size +
                    nativeBatteries!!.size +
                    networkSpeeds!!.size))
    }

    private fun canSampleDisplay(power: PowerManager?): Boolean =
        power?.isInteractive == true && keyguardManager?.isKeyguardLocked == false

    private fun verifyDisplay(generation: Int, now: Long): Boolean {
        if (!canSampleDisplay(powerManager)) return false
        lastDisplayVerifiedAtMs = now
        lastDisplayVerifiedGeneration = generation
        return true
    }

    private fun checkDisplayAvailability() {
        if (closed || displayCheckPending) return
        displayCheckPending = true
        val generation = displayGeneration
        worker.execute {
            val next = runCatching {
                val canSample = verifyDisplay(generation, SystemClock.elapsedRealtime())
                DisplayAvailability(canSample, canSample && powerManager?.isPowerSaveMode == true)
            }.getOrDefault(DisplayAvailability(false, false))
            main.post {
                displayCheckPending = false
                if (closed) return@post
                if (displayGeneration != generation) {
                    if (displayAvailability == null) checkDisplayAvailability()
                    return@post
                }
                val previous = displayAvailability
                displayAvailability = next
                if (next != previous) {
                    if (next.canSample) resetIdleCadence()
                    wakeups.request()
                }
            }
        }
    }

    @androidx.annotation.WorkerThread
    private fun process(
        now: Long,
        run: Boolean,
        moving: Boolean,
        holdCapture: Boolean,
        crop: Rect,
        excluded: Array<SurfaceControl?>?,
        display: Int,
        rotation: Int,
        targets: MutableList<Engine.Target?>,
        generation: Int,
        paletteGeneration: Int,
        settings: Bundle,
        revision: Int,
    ) {
        var complete: () -> Unit = {}
        var run: Boolean = run
        var holdCapture: Boolean = holdCapture
        try {
            if (!session.current(generation)) return
            if (!configurationLoaded && now - lastConfig > 750) {
                refreshConfig(revision)
            }
            // 画面状態の通知で世代が変わったときと、前回の確認から3秒経過したときに再確認する。
            val displayCheckGeneration = displayGeneration
            val shouldCheckDisplay = (run || holdCapture) && displayAvailability?.canSample == true
            val needsDisplayVerify = lastDisplayVerifiedGeneration != displayCheckGeneration ||
                now - lastDisplayVerifiedAtMs >= 3_000L
            val canUseDisplay = shouldCheckDisplay &&
                (!needsDisplayVerify || verifyDisplay(displayCheckGeneration, now))
            if (shouldCheckDisplay && !canUseDisplay) {
                run = false
                holdCapture = false
                complete = {
                    if (displayGeneration == displayCheckGeneration) {
                        displayGeneration++
                        displayAvailability = DisplayAvailability(false, false)
                        session.invalidate()
                        motion.cancel("display unavailable")
                        restore("display unavailable")
                        state = PAUSED
                        wakeups.schedule(null)
                    }
                }
                releaseCapture()
                return
            }
            run = run && canUseDisplay
            holdCapture = holdCapture && canUseDisplay
            if (run && targets.isNotEmpty()) {
                if (analysisEpoch != paletteGeneration) {
                    lastAppliedAnalysisEpoch = -1
                    previous.clear()
                    automaticStates.clear()
                    automaticPartColors.clear()
                    analysisEpoch = paletteGeneration
                }
                if (capturedRotation != rotation) {
                    lastAppliedAnalysisEpoch = -1
                    if (capture != null) capture!!.close()
                    capture = null
                    capturedRotation = rotation
                    resetIdleCadence()
                    previous.clear()
                }
                if (capture == null) capture = LayerCapture()
                val start = SystemClock.elapsedRealtimeNanos()
                val currentCapture = capture!!
                var captureSucceeded = false
                val bmp =
                    try {
                        currentCapture.capture(display, crop, excluded!!).also {
                            captureSucceeded = it != null
                        }
                    } finally {
                        if (session.current(generation)) {
                            capturePacing.completed(
                                SystemClock.elapsedRealtime(),
                                currentCapture.lastCaptureCostMs,
                                captureSucceeded,
                            )
                        }
                    }
                try {
                    if (!session.current(generation)) return
                    val size: Int = bmp!!.getWidth() * bmp!!.getHeight()
                    if (framePixels.size != size) framePixels = IntArray(size)
                    bmp!!.getPixels(
                        framePixels,
                        0,
                        bmp!!.getWidth(),
                        0,
                        0,
                        bmp!!.getWidth(),
                        bmp!!.getHeight(),
                    )
                    val hash = framePixels.contentHashCode()
                    val sameFrame = framePixels.isNotEmpty() && hash == frameHash
                    val prevUnchanged = updateIdleCadence(sameFrame)
                    frameHash = hash
                    val frameWidth = bmp.width
                    val frameHeight = bmp.height
                    val debug = settings.getBoolean("debug")
                    val cacheable = !moving && !debug && !protectedContent
                    val currentTargetsSignature = if (cacheable) targetsSignature(targets) else 0

                    // 適用できなかったフレームは静止回数に含めず、次回は必ず解析する。
                    fun finishFrame(elapsed: Double, summary: String): Boolean {
                        if (!canApplyFrame(moving, crop, rotation, displayCheckGeneration)) {
                            discardFrame()
                            return false
                        }
                        lastMs = elapsed
                        frames++
                        session.resetErrors()
                        state = summary
                        return true
                    }

                    if (sameFrame && prevUnchanged >= 1 && cacheable &&
                        previous.isNotEmpty() && lastAppliedAnalysisEpoch == paletteGeneration &&
                        lastAppliedCrop == crop && lastAppliedTargetsSignature == currentTargetsSignature
                    ) {
                        val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                        val summary = lastAppliedSummary
                        complete = { finishFrame(elapsed, summary) }
                        return
                    }

                    lastAppliedAnalysisEpoch = -1
                    val plan = automaticPlan(targets, frameWidth, frameHeight, crop, settings, now)
                    val algorithm = settings.getString("algorithm", "robust")
                    val hysteresis = settings.getDouble("hysteresis", .15)
                    val fixed = settings.getBoolean("fixed")
                    val activeTargets = plan.targets
                    val colors = IntArray(activeTargets.size)
                    val percentageColors = IntArray(activeTargets.size)
                    val details = StringBuilder()
                    val nextPrevious = HashMap<String?, Int?>()
                    for (i in activeTargets.indices) {
                        val t = activeTargets.get(i)
                        val planned = plan.colors[t!!.key]
                        val values = if (planned == null || debug) {
                            Engine.samples(framePixels, frameWidth, frameHeight, t.area, crop)
                        } else null
                        var color = planned ?: Contrast.choose(
                            values!!, previous.getOrDefault(t.key, 0)!!, algorithm, hysteresis,
                        )
                        if (fixed && t.start >= 0 && t.dateAndTime)
                            color = if (t.start % 2 === 0) Color.WHITE else Color.BLACK
                        nextPrevious.put(t!!.key, color)
                        colors[i] = color
                        if (t!!.hasBattery()) {
                            val percentKey: String = t!!.key + ":percentage"
                            percentageColors[i] =
                                if (t!!.nativeBattery != null)
                                    NativeBatteryView.percentageColor(
                                        framePixels,
                                        frameWidth,
                                        frameHeight,
                                        crop,
                                        t!!.area!!,
                                        t!!.nativeBattery,
                                        color,
                                        previous.getOrDefault(percentKey, 0)!!,
                                        algorithm,
                                        hysteresis,
                                    )
                                else
                                    BatteryAdapter.percentageColor(
                                        framePixels,
                                        frameWidth,
                                        frameHeight,
                                        crop,
                                        t!!.area!!,
                                        t!!.battery!!,
                                        color,
                                        previous.getOrDefault(percentKey, 0)!!,
                                        algorithm,
                                        hysteresis,
                                    )
                            nextPrevious.put(percentKey, percentageColors[i])
                            if (debug)
                                details
                                    .append(percentKey)
                                    .append(
                                        if (percentageColors[i] == Color.BLACK) " black\n"
                                        else " white\n",
                                    )
                        }
                        if (debug) {
                            var avg: Double = 0.0
                            for (value in values!!) avg += value
                            details
                                .append(t!!.key)
                                .append(" L=")
                                .append(String.format(Locale.US, "%.3f", avg / values!!.size))
                                .append(if (color == Color.BLACK) " black" else " white")
                                .append('\n')
                        }
                    }
                    if (!session.current(generation)) return
                    val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                    val summary = "Capture OK: ${frameWidth}×$frameHeight; targets=${activeTargets.size}"
                    if (debug && now - lastDebug > 3000) {
                        val sample = File(context.cacheDir, "galaxybar-background.png")
                        FileOutputStream(sample).use { out -> bmp.compress(CompressFormat.PNG, 100, out) }
                        Hooks.log("GalaxyBar: $summary ms=$elapsed\n$details")
                        lastDebug = now
                    }
                    // 次の処理はメインスレッドで適用または破棄が完了してから開始する。
                    if (cacheable && plan.settled) {
                        lastAppliedTargetsSignature = currentTargetsSignature
                        lastAppliedCrop = crop
                        lastAppliedAnalysisEpoch = paletteGeneration
                        lastAppliedSummary = summary
                    }
                    val leavingIdle = !moving && !sameFrame &&
                        CaptureIntervalPolicy.shouldWakeOnIdleSystemTintChange(prevUnchanged)
                    complete = {
                        if (finishFrame(elapsed, summary)) {
                            previous.clear()
                            previous.putAll(nextPrevious)
                            val wasProtected = protectedContent
                            if (wasProtected) {
                                protectedContent = false
                                motion.configure(config.getBoolean("motion", true))
                            }
                            transition(activeTargets, colors, percentageColors, crop, generation, rotation)
                            // 変化を検出した直後に、取得前の長い予約間隔を持ち越さない。
                            if (wasProtected || leavingIdle) wakeups.request()
                        }
                    }
                } finally {
                    bmp!!.recycle()
                }
            } else {
                complete = {
                    state = when {
                        !settings.getBoolean("enabled") -> "Hook active; module disabled"
                        stopped -> "Stopped after consecutive errors; toggle module to retry"
                        else -> PAUSED
                    }
                }
            }
            if (!run && !holdCapture) releaseCapture()
        } catch (error: Throwable) {
            lastAppliedAnalysisEpoch = -1
            resetIdleCadence()
            complete = {
                when (error) {
                    is LayerCapture.ProtectedContentException -> {
                        session.resetErrors()
                        state = "Paused: protected content; standard status bar"
                        if (!protectedContent) {
                            protectedContent = true
                            session.invalidate()
                            motion.configure(false)
                            restore("protected content")
                        }
                    }
                    is BackgroundSamples.Unavailable -> {
                        session.resetErrors()
                        state = "Waiting for an opaque background; standard status bar"
                        restore("background not yet opaque")
                    }
                    is LayerCapture.UnavailableException -> {
                        session.resetErrors()
                        state = "Capture temporarily unavailable (secure, protected, or surface transition)"
                        restore("capture unavailable")
                    }
                    else -> fail(error, generation)
                }
            }
            if (error !is LayerCapture.UnavailableException && error !is BackgroundSamples.Unavailable) {
                runCatching { releaseCapture() }.onFailure(Hooks::log)
            }
        } finally {
            main.post {
                busy = false
                wakeups.workerFinished()
                if (!session.current(generation)) {
                    discardFrame()
                    return@post
                }
                try {
                    complete()
                } catch (error: Throwable) {
                    fail(error, generation)
                }
                if (!closed) publishStatus(epoch, (!run && !holdCapture) || stopped)
            }
        }
    }

    /** メインスレッドで破棄した解析結果を、次のキャプチャより先にワーカーで無効化する。 */
    private fun discardFrame() {
        resetIdleCadence()
        if (!closed) worker.execute { lastAppliedAnalysisEpoch = -1 }
    }

    private fun canApplyFrame(moving: Boolean, crop: Rect, rotation: Int, displayCheckGeneration: Int): Boolean =
        config.getBoolean("enabled") && !stopped &&
            displayAvailability?.canSample == true && displayGeneration == displayCheckGeneration &&
            root.display?.rotation == rotation && moving == motion.active() &&
            (moving || (root.windowVisibility == View.VISIBLE && root.isShown && root.alpha > 0f &&
                root.getGlobalVisibleRect(visibleBounds) && visibleBounds == crop))

    /** 診断の送信はキャプチャの失敗回数や停止判定に影響させない。 */
    private fun publishStatus(generation: Int, paused: Boolean) {
        if (!session.current(generation)) return
        val now = SystemClock.elapsedRealtime()
        val pause = if (paused) state else null
        if (!paused && retryStatus != null) {
            retryStatus?.let { main.removeCallbacks(it) }
            retryStatus = null
        }
        val minIntervalMs = CaptureIntervalPolicy.statusMinIntervalMs(
            unchangedFrames, motion.active(), paused, config.getBoolean("debug"),
        )
        if (!session.status.begin(now, generation, pause, minIntervalMs)) {
            scheduleStatusRetry(generation, paused, now)
            return
        }
        retryStatus?.let { main.removeCallbacks(it) }
        retryStatus = null
        try {
            val text: String =
                (state +
                    "\nFrame " +
                    frames +
                    "; capture+analysis " +
                    String.format(Locale.US, "%.1f", lastMs) +
                    " ms\nSession rate " +
                    String.format(Locale.US, "%.1f", frames * 1000.0 / max(1L, now - started)) +
                    " Hz" +
                    "\nConfiguration reads: " +
                    configReads +
                    "\nCapture rest: " +
                    capturePacing.minimumRestMs() +
                    " ms" +
                    (if (Build.VERSION.SDK_INT == 37) NativeBatteryView.health()
                    else "\nBattery: " + BatteryAdapter.health() + "; iconOnly=" + BatteryIconOnly.statusSummary()) +
                    "\nFade: " +
                    config.getInt("fade_ms", ColorFade.DEFAULT_DURATION_MS) +
                    " ms" +
                    "\n" +
                    renderState +
                    "\n" +
                    motion.status() +
                    "\nPrivacy motion: " +
                    PrivacySlide.status() +
                    "\nCharging motion: " +
                    ChargingMotion.status() +
                    "\nLast error: " +
                    lastError)
            val registration = motion.registration()
            worker.execute {
                if (!session.current(generation)) return@execute
                val error = runCatching {
                    checkNotNull(context.contentResolver.call(ConfigProvider.URI!!, "status", text, registration))
                }.exceptionOrNull()
                main.post { statusFinished(generation, pause, error) }
            }
        } catch (error: Throwable) {
            statusFinished(generation, pause, error)
        }
    }

    private fun statusFinished(generation: Int, pause: String?, error: Throwable?) {
        val now = SystemClock.elapsedRealtime()
        if (!session.finishStatus(generation, now, pause, error == null)) return
        if (error != null) {
            Hooks.log("GalaxyBar: status unavailable: $error")
            scheduleStatusRetry(generation, pause != null, now)
        }
    }

    private fun scheduleStatusRetry(generation: Int, paused: Boolean, now: Long) {
        val delay = session.status.retryDelay(now)
        // 稼働中は次のキャプチャで確認できるため、専用の起床は休止中に限る。
        if (delay == 0L || !paused) return
        retryStatus?.let { main.removeCallbacks(it) }
        retryStatus = Runnable { publishStatus(generation, paused) }.also { main.postDelayed(it, delay) }
    }

    private fun collect(view: View, out: MutableList<Engine.Target?>) {
        val virtual: Boolean = motion.active() && motion.nativeArea(view) != null
        if (!virtual && (!view.isShown() || view.getAlpha() <= 0)) return
        val name = view.javaClass.compatibleName()
        val id = Engine.id(view)
        if (StatusBarElements.isCompoundIndicator(name, id!!)) return
        if (NativeBatteryView.supports(view)) {
            ChargingMotion.observeBattery(view)
            val area = Rect()
            val geometry = NativeBatteryView.geometry(view)
            if (
                config.getBoolean("battery", true) &&
                    geometry != null &&
                    area(view, area) &&
                    !area.isEmpty()
            ) {
                val drawing = NativeBatteryView.drawingArea(view, area, geometry.shape)
                out.add(
                    Engine.Target(
                        view,
                        drawing,
                        -1,
                        -1,
                        "",
                        Engine.key(view) + ":native-battery",
                        null,
                        geometry,
                    ),
                )
            }
            return
        }
        if (view is TextView && NetworkSpeedTintAdapter.supports(view)) {
            ChargingMotion.observeSpeed(view)
            val area = Rect()
            if (config.getBoolean("signals", true) && area(view, area) && !area.isEmpty())
                out.add(Engine.Target(view, area, -1, -1, "", Engine.key(view) + ":network-speed"))
            return
        }
        if (ModernTintAdapter.supports(view)) {
            val area = Rect()
            if (
                config.getBoolean("signals", true) &&
                    ModernTintAdapter.canRestore(view) &&
                    area(view, area) &&
                    !area.isEmpty()
            )
                out.add(Engine.Target(view, area, -1, -1, "", Engine.key(view) + ":modern"))
            return
        }
        if (view is ImageView && BatteryAdapter.supports(view)) {
            val area = Rect()
            if (config.getBoolean("battery", true) && area(view, area) && !area.isEmpty())
                out.add(
                    Engine.Target(
                        view,
                        area,
                        -1,
                        -1,
                        "",
                        Engine.key(view) + ":battery",
                        BatteryAdapter.geometry(view),
                    ),
                )
            return
        }
        if (NotificationIconTintAdapter.hidden(view)) return

        if (
            view is TextView &&
                view.getLayout() != null &&
                !TextCompatibility.isBlank(view.getText().toString())
        ) {
            val clock = Engine.isClock(view)
            val battery = Engine.ancestor(view, "battery")
            if (
                if (clock) config.getBoolean("clock", true)
                else if (battery) config.getBoolean("battery", true)
                else config.getBoolean("signals", true)
            )
                addText(view, out, clock)
        }
        if (
            view is ImageView &&
                (view.getDrawable() != null || NotificationIconTintAdapter.supports(view))
        ) {
            val battery = Engine.ancestor(view, "battery")
            val notification = Engine.ancestor(view, "notification_icon")
            val selected: Boolean =
                !battery &&
                    (if (notification) config.getBoolean("notifications", true)
                    else config.getBoolean("signals", true))
            val r = Rect()
            if (selected && area(view, r) && r.width() > 0 && r.height() > 0)
                out.add(Engine.Target(view, r, -1, -1, "", Engine.key(view) + ":image"))
        }
        if (view is ViewGroup)
            for (i in 0 until view.getChildCount()) collect(view.getChildAt(i), out)
    }

    private fun addText(text: TextView, out: MutableList<Engine.Target?>, dateAndTime: Boolean) {
        val value = text.text.toString()
        val layout = text.layout ?: return
        val visible = Rect()
        if (!area(text, visible)) return
        val xy = IntArray(2)
        if (motion.active()) {
            xy[0] = visible.left
            xy[1] = visible.top
        } else text.getLocationOnScreen(xy)
        val grouping = ColorGrouping.fromPreference(config.getString(ColorGrouping.KEY))
        val x = xy[0] + text.totalPaddingLeft - text.scrollX
        val y = xy[1] + text.totalPaddingTop - text.scrollY
        val automatic = grouping == ColorGrouping.AUTO && dateAndTime
        val parts =
            if (automatic)
                TextColorUnits.ranges(value, ColorGrouping.PARTS, true, text.textLocale).map { range
                    ->
                    val bounds = TextUnitBounds.measure(value, range, layout, text.paint)
                    bounds.offset(x, y)
                    bounds.intersect(visible)
                    AutoPart(bounds, range.start, range.end, "${key(text)}:part:${range.start}")
                }
            else emptyList()
        val units =
            TextColorUnits.ranges(
                value,
                if (automatic) ColorGrouping.CHARACTERS else grouping,
                dateAndTime,
                text.textLocale,
            )
        for (range in units) {
            val bounds = TextUnitBounds.measure(value, range, layout, text.paint)
            bounds.offset(x, y)
            if (bounds.intersect(visible) && !bounds.isEmpty) {
                val unitKey =
                    if (grouping == ColorGrouping.PARTS) "part:${range.start}"
                    else "character:${range.start}:${value.substring(range.start, range.end)}"
                val part = parts.firstOrNull {
                    range.start >= it.start && range.end <= it.end && !it.area.isEmpty
                }
                out.add(
                    Target(
                        text,
                        bounds,
                        range.start,
                        range.end,
                        value,
                        "${key(text)}:$unitKey",
                        null,
                        null,
                        part,
                        dateAndTime,
                    ),
                )
            }
        }
    }

    private fun automaticPlan(
        targets: MutableList<Target?>,
        width: Int,
        height: Int,
        crop: Rect,
        settings: Bundle,
        now: Long,
    ): AutoPlan {
        if (
            ColorGrouping.fromPreference(settings.getString(ColorGrouping.KEY)) !=
                ColorGrouping.AUTO
        )
            return AutoPlan(targets, emptyMap())
        val selected = ArrayList<Target?>()
        val palette = HashMap<String, Int>()
        var settled = true
        val groups =
            targets.filterNotNull().filter { it.autoPart != null }.groupBy { it.autoPart!!.key }
        val emitted = HashSet<String>()
        for (target in targets) {
            val part = target?.autoPart
            if (part == null) {
                selected.add(target)
                continue
            }
            if (!emitted.add(part.key)) continue
            val glyphs = groups.getValue(part.key)
            val backgrounds = glyphs.map { samples(framePixels, width, height, it.area, crop)!! }
            val analysis =
                AutomaticColorGrouping.analyze(
                    backgrounds,
                    automaticPartColors[part.key] ?: previous[part.key] ?: 0,
                    IntArray(glyphs.size) {
                        previous[glyphs[it].key] ?: automaticPartColors[part.key] ?: 0
                    },
                    settings.getString("algorithm", "robust")!!,
                    settings.getDouble("hysteresis", .15),
                )
            automaticPartColors[part.key] = analysis.partColor
            val split =
                automaticStates
                    .getOrPut(part.key) { AutomaticColorGrouping.State() }
                    .select(analysis, now)
            // 分割・結合の待ち時間中は、同じ背景でも次の判定が必要になる。
            if (split != analysis.preferCharacters) settled = false
            if (split) {
                val characterColors = analysis.characterPhaseColors()
                for ((i, glyph) in glyphs.withIndex()) {
                    selected.add(glyph)
                    palette[glyph.key!!] = characterColors[i]
                }
            } else {
                selected.add(
                    target.copy(
                        area = part.area,
                        start = part.start,
                        end = part.end,
                        key = part.key,
                    ),
                )
                palette[part.key] = analysis.partColor
            }
        }
        automaticStates.keys.retainAll(emitted)
        automaticPartColors.keys.retainAll(emitted)
        return AutoPlan(selected, palette, settled)
    }

    private fun area(view: View, result: Rect): Boolean {
        if (motion.active()) {
            val saved = motion.nativeArea(view)
            if (saved == null) return false
            result.set(saved)
            return !result.isEmpty()
        }
        return view.getGlobalVisibleRect(result)
    }

    private fun transition(
        targets: MutableList<Engine.Target?>,
        colors: IntArray,
        percentages: IntArray,
        crop: Rect?,
        generation: Int,
        rotation: Int,
    ) {
        val now = SystemClock.uptimeMillis()
        val live = HashSet<String?>()
        for (i in targets.indices) {
            val target = targets.get(i)
            if (target?.autoPart != null && !fades.containsKey(target.key)) {
                val old =
                    fadeTargets!!.filterNotNull().firstOrNull {
                        it.view === target.view && it.start < target.end && it.end > target.start
                    }
                val seed = old?.let { fades[it.key]?.color(now) }
                if (seed != null) fades[target.key] = ColorFade(seed)
            }
            retarget(target!!.key, colors[i], now, live)
            if (target!!.hasBattery())
                retarget(target!!.key + ":percentage", percentages[i], now, live)
        }
        fades.keys.retainAll(live)
        fadeTargets = targets
        fadeCrop.set(crop!!)
        fadeEpoch = generation
        fadeRotation = rotation
        if (fadeColors.size != targets.size) {
            fadeColors = IntArray(targets.size)
            fadePercentages = IntArray(targets.size)
        }
        choreographer!!.removeFrameCallback(fadeFrame)
        fadeScheduled = false
        renderFade()
    }

    private fun retarget(key: String?, color: Int, now: Long, live: MutableSet<String?>) {
        live.add(key)
        val fade = fades.computeIfAbsent(key) { ignored: String? -> ColorFade(color) }
        fade!!.setDuration(config.getInt("fade_ms", ColorFade.DEFAULT_DURATION_MS), now)
        fade!!.setTarget(color, now)
    }

    private fun renderFade() {
        if (fadeTargets!!.isEmpty()) return
        if (
            closed ||
                stopped ||
                epoch != fadeEpoch ||
                !config.getBoolean("enabled") ||
                (if (motion.active()) !motion.sampleCrop(fadeGeometry)
                else
                    (!root.isShown || root.alpha <= 0f || root.windowVisibility != View.VISIBLE ||
                        !root.getGlobalVisibleRect(fadeGeometry) ||
                        (fadeGeometry != fadeCrop))) ||
                root.display?.rotation != fadeRotation ||
                displayAvailability?.canSample != true
        ) {
            restore("fade state invalid")
            return
        }
        try {
            val now = SystemClock.uptimeMillis()
            val animate = ValueAnimator.areAnimatorsEnabled()
            var running: Boolean = false
            for (i in fadeTargets!!.indices) {
                val target = fadeTargets!!.get(i)
                val body = fades.get(target!!.key)
                if (!animate) body!!.finish()
                fadeColors[i] = body!!.color(now)
                running = running or body!!.running(now)
                if (target!!.hasBattery()) {
                    val percentage = fades.get(target!!.key + ":percentage")
                    if (!animate) percentage!!.finish()
                    fadePercentages[i] = percentage!!.color(now)
                    running = running or percentage!!.running(now)
                }
            }
            apply(fadeTargets!!, fadeColors, fadePercentages)
            if (running && !fadeScheduled) {
                fadeScheduled = true
                choreographer!!.postFrameCallback(fadeFrame)
            }
            updateRenderState()
        } catch (error: Throwable) {
            fail(error)
        }
    }

    private fun apply(
        targets: MutableList<Engine.Target?>,
        colors: IntArray,
        percentageColors: IntArray,
    ) {
        var colorSpans: Int = 0
        val textPalette = HashSet<Int?>()
        applying = true
        try {
            val spans = IdentityHashMap<TextView?, SpannableString?>()
            val live =
                Collections.newSetFromMap<ImageView?>(IdentityHashMap<ImageView?, Boolean?>())
            val liveNetworkSpeed =
                Collections.newSetFromMap<TextView?>(IdentityHashMap<TextView?, Boolean?>())
            val liveModern = Collections.newSetFromMap<View?>(IdentityHashMap<View?, Boolean?>())
            val liveNativeBattery =
                Collections.newSetFromMap<View?>(IdentityHashMap<View?, Boolean?>())
            val liveBattery =
                Collections.newSetFromMap<Drawable?>(IdentityHashMap<Drawable?, Boolean?>())
            for (i in targets.indices) {
                val t = targets.get(i)
                if (!t!!.view!!.isAttachedToWindow()) continue
                if (t!!.nativeBattery != null) {
                    liveNativeBattery.add(t!!.view)
                    nativeBatteries!!.add(t!!.view)
                    NativeBatteryView.apply(t!!.view, colors[i], percentageColors[i])
                } else if (t!!.battery != null) {
                    if ((t!!.view as ImageView).getDrawable() === t!!.battery.drawable) {
                        liveBattery.add(t!!.battery.drawable)
                        batteries!!.add(t!!.battery.drawable)
                        BatteryAdapter.apply(t!!.battery, colors[i], percentageColors[i])
                    }
                } else if (ModernTintAdapter.supports(t!!.view)) {
                    liveModern.add(t!!.view)
                    modern!!.add(t!!.view)
                    ModernTintAdapter.apply(t!!.view, colors[i])
                } else if (
                    t!!.view is TextView && NetworkSpeedTintAdapter.supports(t!!.view as TextView)
                ) {
                    val speed = t!!.view as TextView
                    liveNetworkSpeed.add(speed)
                    networkSpeeds!!.add(speed)
                    NetworkSpeedTintAdapter.apply(speed, colors[i])
                } else if (t!!.view is TextView) {
                    val text = t!!.view as TextView
                    if (text.getText().toString() != t!!.text) continue
                    colorSpans++
                    textPalette.add(colors[i])
                    val s =
                        spans.computeIfAbsent(text) { v: TextView? ->
                            val a = SpannableString(v!!.getText())
                            for (span in
                                a.getSpans<Engine.BarSpan?>(
                                    0,
                                    a.length,
                                    Engine.BarSpan::class.java,
                                )) a.removeSpan(span)
                            a
                        }
                    s!!.setSpan(
                        Engine.BarSpan(colors[i]),
                        t!!.start,
                        t!!.end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                } else
                    run {
                        val image = t!!.view as? ImageView
                        if (image != null) {
                            live.add(image)
                            if (!originals.containsKey(image))
                                originals.put(image, image.getColorFilter())
                            if (appliedColors.get(image) != colors[i]) {
                                image.setColorFilter(colors[i], Mode.SRC_IN)
                                appliedColors.put(image, colors[i])
                            }
                            NotificationIconTintAdapter.apply(image, colors[i])
                        }
                    }
            }
            run {
                val it = networkSpeeds!!.iterator()
                while (it.hasNext()) {
                    val view = it.next()
                    if (!liveNetworkSpeed.contains(view)) {
                        NetworkSpeedTintAdapter.restore(view!!)
                        it.remove()
                    }
                }
            }
            run {
                val it = modern!!.iterator()
                while (it.hasNext()) {
                    val view = it.next()
                    if (!liveModern.contains(view)) {
                        ModernTintAdapter.restore(view)
                        it.remove()
                    }
                }
            }
            run {
                val it = nativeBatteries!!.iterator()
                while (it.hasNext()) {
                    val view = it.next()
                    if (!liveNativeBattery.contains(view)) {
                        NativeBatteryView.restore(view)
                        it.remove()
                    }
                }
            }
            val it = batteries!!.iterator()
            while (it.hasNext()) {
                val drawable = it.next()
                if (!liveBattery.contains(drawable)) {
                    BatteryAdapter.restore(drawable!!)
                    it.remove()
                }
            }
            for (e in spans.entries) {
                val view = e.key
                val s = e.value
                if (!Engine.sameSpans(view!!.getText(), s!!)) view!!.setText(s)
                texts!!.add(view)
            }
            val images = originals.keys.iterator()
            while (images.hasNext()) {
                val image = images.next()
                if (!live.contains(image)) {
                    image!!.setColorFilter(originals.get(image))
                    NotificationIconTintAdapter.restore(image)
                    appliedColors.remove(image)
                    images.remove()
                }
            }
            val textIterator = texts!!.iterator()
            while (textIterator.hasNext()) {
                val text = textIterator.next()
                if (!spans.containsKey(text)) {
                    Engine.clear(text!!)
                    textIterator.remove()
                }
            }
        } finally {
            applying = false
        }
        updateRenderState()
        motion.colorState(colorSpans, textPalette.size)
        motion.colorsChanged()
    }

    private fun hasTint(frozen: Boolean = false) = needsTintRestore(
        originals, texts, modern, batteries, nativeBatteries, networkSpeeds,
        fades, fadeTargets, fadeScheduled, frozen,
    )

    private fun restoreIfNeeded(reason: String, frozen: Boolean) {
        if (!hasTint(frozen)) return
        session.invalidate()
        restore(reason)
    }

    private fun restore(reason: String? = "configuration or lifecycle") {
        if (hasTint())
            Hooks.log("GalaxyBar: colors restored: " + reason + "; moving=" + motion.active())
        motion.colorState(0, 0)
        choreographer!!.removeFrameCallback(fadeFrame)
        fadeScheduled = false
        fadeTargets = java.util.Collections.emptyList<Engine.Target?>()
        fades.clear()
        fadePercentages = IntArray(0)
        fadeColors = fadePercentages
        applying = true
        try {
            for (e in originals.entries) {
                e.key!!.setColorFilter(e.value)
                NotificationIconTintAdapter.restore(e.key!!)
            }
            originals.clear()
            appliedColors.clear()
            for (view in networkSpeeds!!) NetworkSpeedTintAdapter.restore(view!!)
            networkSpeeds!!.clear()
            for (view in modern!!) ModernTintAdapter.restore(view)
            modern!!.clear()
            for (view in nativeBatteries!!) NativeBatteryView.restore(view)
            nativeBatteries!!.clear()
            for (drawable in batteries!!) BatteryAdapter.restore(drawable!!)
            batteries!!.clear()
            for (t in texts!!) Engine.clear(t!!)
            texts!!.clear()
            previous.clear()
        } finally {
            applying = false
        }
        updateRenderState()
    }

    fun standardFilter(view: ImageView?, filter: ColorFilter?): ColorFilter? {
        if (
            !applying && Looper.myLooper() == Looper.getMainLooper() && originals.containsKey(view)
        ) {
            val previousOriginal = originals.put(view, filter)
            if (filter != previousOriginal && CaptureIntervalPolicy.shouldWakeOnIdleSystemTintChange(unchangedFrames)) {
                resetIdleCadence(requestWakeup = true)
            }
            val color = appliedColors.get(view)
            if (color != null) return PorterDuffColorFilter(color, Mode.SRC_IN)
        }
        return filter
    }

    fun standardDrawable(view: ImageView) {
        if (
            !applying && Looper.myLooper() == Looper.getMainLooper() && originals.containsKey(view)
        ) {
            if (CaptureIntervalPolicy.shouldWakeOnIdleSystemTintChange(unchangedFrames)) {
                resetIdleCadence(requestWakeup = true)
            }
            val color = appliedColors.get(view)
            if (color == null) return
            applying = true
            try {
                view.setColorFilter(color, Mode.SRC_IN)
            } finally {
                applying = false
            }
        }
    }

    private fun fail(t: Throwable, generation: Int = epoch) {
        if (!session.recordFailure(generation)) return
        discardFrame()
        restore("error: " + t.javaClass.getSimpleName())
        lastError = t.toString()
        state = "Capture unavailable; standard colors restored"
        if (stopped) {
            motion.configure(false)
        }
        Hooks.log("GalaxyBar: " + lastError)
    }

    private fun watchPosition(watch: Boolean) {
        if (watchingPosition == watch) return
        watchingPosition = watch
        val tree = root.viewTreeObserver
        if (!tree.isAlive) return
        if (watch) tree.addOnPreDrawListener(positionListener)
        else tree.removeOnPreDrawListener(positionListener)
    }

    /** 通知を伴わない純正のロック解除も、ステータスバーのレイアウト変更で検出する。 */
    fun availabilityChanged() {
        if (closed) return
        if (displayAvailability?.canSample == false) checkDisplayAvailability()
        if (waitingForVisibility && root.isShown && root.alpha > 0f && root.windowVisibility == View.VISIBLE &&
            root.display?.rotation == Surface.ROTATION_0 && root.display?.displayId == 0 &&
            root.getGlobalVisibleRect(visibleBounds) && visibleBounds.top == 0 &&
            visibleBounds.height() < root.resources.displayMetrics.heightPixels / 4
        ) {
            waitingForVisibility = false
            watchPosition(false)
            resetIdleCadence(requestWakeup = true)
        }
    }

    fun isAttached(): Boolean {
        return root.isAttachedToWindow()
    }

    private fun releaseCapture() {
        lastAppliedAnalysisEpoch = -1
        lastAppliedCrop = null
        resetIdleCadence()
        if (capture != null) capture!!.close()
        capture = null
        framePixels = IntArray(0)
    }

    internal fun readyForHotReload() =
        !busy && !motion.active() && worker.activeCount == 0 && worker.queue.isEmpty()

    internal fun liveRoot(): View? = root.takeIf(View::isAttachedToWindow)

    fun close() = closeInternal(deferRelease = true)

    internal fun closeForHotReload() = closeInternal(deferRelease = false)

    private fun closeInternal(deferRelease: Boolean) {
        if (closed) return
        session.close()
        watchPosition(false)
        root.removeOnAttachStateChangeListener(rootListener)
        root.viewTreeObserver.takeIf { it.isAlive }?.let {
            it.removeOnGlobalLayoutListener(layoutListener)
            it.removeOnWindowVisibilityChangeListener(visibilityListener)
        }
        wakeups.close()
        runCatching { motion.close() }.onFailure(Hooks::log)
        runCatching { context.unregisterReceiver(screenState) }.onFailure(Hooks::log)
        runCatching { context.contentResolver.unregisterContentObserver(settingsObserver) }.onFailure(Hooks::log)
        try {
            suspendColors(deferRelease)
        } finally {
            main.removeCallbacksAndMessages(null)
            worker.shutdown()
        }
    }

    companion object {
        private const val PAUSED = "Paused: screen off/locked, status bar hidden, or unsupported display/rotation"

        /** 画面上の順序と領域に加え、文字範囲や電池残量による配色の変化も区別する。 */
        private fun targetsSignature(targets: List<Target?>): Int {
            var hash = targets.size
            for (target in targets) {
                if (target == null) continue
                hash = 31 * hash + target.key.hashCode()
                hash = 31 * hash + target.area.hashCode()
                hash = 31 * hash + target.start
                hash = 31 * hash + target.end
                hash = 31 * hash + target.text.hashCode()
                hash = 31 * hash + target.dateAndTime.hashCode()
                hash = 31 * hash + target.autoPart.hashCode()
                hash = 31 * hash + target.nativeBattery.hashCode()
                hash = 31 * hash + target.battery.hashCode()
            }
            return hash
        }

        @JvmStatic
        private fun samples(
            pixels: IntArray?,
            width: Int,
            height: Int,
            area: Rect?,
            crop: Rect,
        ): DoubleArray? {
            val r = Rect(area)
            check(r.intersect(crop)) { "Target outside crop" }
            val x0 = max(0, (r.left - crop.left) / 2)
            val y0 = max(0, (r.top - crop.top) / 2)
            val x1 = min(width, (r.right - crop.left + 1) / 2)
            val y1 = min(height, (r.bottom - crop.top + 1) / 2)
            return BackgroundSamples.read(pixels!!, width, height, x0, y0, x1, y1)
        }

        @JvmStatic
        private fun id(v: View): String? {
            val rawId = v.getId()
            // 未設定ID（View.NO_ID=0xffffffff）や動的IDのJNIログ出力・NotFoundException多発を防ぐ。
            if (rawId == View.NO_ID || (rawId ushr 24) == 0 || (rawId ushr 24) == 0xff) {
                return v.javaClass.getSimpleName()
            }
            try {
                return v.getResources().getResourceEntryName(rawId)
            } catch (e: Exception) {
                return v.javaClass.getSimpleName()
            }
        }

        @JvmStatic
        private fun isClock(view: View): Boolean {
            return TextColorUnits.isDateAndTime(view.javaClass.compatibleName(), id(view).orEmpty())
        }

        @JvmStatic
        private fun ancestor(v: View?, needle: String): Boolean {
            var v: View? = v
            var needle: String = needle
            needle = needle.replace("_", "")
            var i: Int = 0
            while (v != null && i < 12) {
                if (Engine.id(v)!!.lowercase().replace("_", "").contains(needle)) return true
                v = run {
                    val p = v.getParent() as? View
                    if (p != null) p else null
                }
                i++
            }
            return false
        }

        @JvmStatic
        private fun key(v: View): String? {
            return Engine.id(v) + "@" + System.identityHashCode(v)
        }

        @JvmStatic
        private fun sameSpans(a: CharSequence, b: SpannableString): Boolean {
            if (a !is Spanned) return false
            val x = a.getSpans<Engine.BarSpan?>(0, a.length, Engine.BarSpan::class.java)
            val y = b.getSpans<Engine.BarSpan?>(0, b.length, Engine.BarSpan::class.java)
            if (x.size != y.size) return false
            for (i in x.indices) if (
                x[i]?.getForegroundColor() != y[i]?.getForegroundColor() ||
                    a.getSpanStart(x[i]) != b.getSpanStart(y[i]) ||
                    a.getSpanEnd(x[i]) != b.getSpanEnd(y[i])
            )
                return false
            return true
        }

        @JvmStatic
        private fun clear(text: TextView) {
            val s = SpannableString(text.getText())
            for (span in s.getSpans<Engine.BarSpan?>(0, s.length, Engine.BarSpan::class.java)) s
                .removeSpan(span)
            text.setText(s)
        }
    }
}
