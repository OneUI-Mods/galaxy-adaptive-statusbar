package net.ryuya_dev.galaxybar

import android.content.res.Resources.NotFoundException
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.ViewTreeObserver.OnPreDrawListener
import android.widget.ImageView
import dev.ryuya.xposedkit.snapshotKeys
import net.ryuya_dev.galaxybar.compat.compatibleDeclaredField
import net.ryuya_dev.galaxybar.compat.compatibleDeclaredMethod
import net.ryuya_dev.galaxybar.hook.HookCallback
import net.ryuya_dev.galaxybar.hook.HookCallback.MethodHookParam
import net.ryuya_dev.galaxybar.hook.Hooks
import net.ryuya_dev.galaxybar.hook.Reflect
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.min

/** 純正ビューの拡大率を維持し、静止した真円のドットだけを拡大する。 */
object PrivacyDots {
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val corners = ArrayList<WeakReference<View>>()
    @Volatile private var controller = WeakReference<Any>(null)
    @Volatile private var installed = false
    @Volatile private var enabled = false
    @Volatile private var permitted = false
    @Volatile private var reservedAlpha = 0f
    @Volatile private var active = false
    @Volatile private var displayedFactor = 1f
    private val pending = AtomicReference<DotSnapshot?>()
    private val posted = AtomicBoolean()
    private val presentation = ThreadPresentation(::Presentation) { current ->
        runCatching { current.close() }.onFailure(Hooks::log)
    }
    private val observer = OnPreDrawListener {
        presentation.current(enabled && installed)?.update()
        true
    }

    private data class DotSnapshot(val left: Float, val alpha: Float, val round: Boolean)

    fun status(): String =
        if (!installed) "unavailable"
        else if (!enabled) "off" else "ready; active=$active; drawScale=$displayedFactor"

    fun reservationAlpha() = reservedAlpha

    fun attach(root: View?) {
        // ステータスバーとドットの描画スレッドは異なるので、各ビューの所有スレッドに処理を委ねる。
        refresh()
    }

    fun refresh() {
        if (!enabled || !installed) return
        val views =
            synchronized(lock) {
                corners.removeAll { it.get() == null }
                corners.mapNotNull { it.get() }
            }
        for (view in views) dispatch(view)
    }

    fun configure(value: Boolean) {
        enabled = value && installed
        if (!enabled) {
            permitted = false
            reservedAlpha = 0f
            synchronized(lock) { presentation.clear() }
            pending.set(null)
            onMain { PrivacySlide.releaseDot() }
        }
        refresh()
    }

    fun reset() {
        configure(false)
        installed = false
        synchronized(lock) { corners.clear() }
        controller.clear()
    }

    fun install(loader: ClassLoader?) {
        if (Build.VERSION.SDK_INT != 37 || installed) return
        try {
            val owner =
                Reflect.findClass(
                    "com.android.systemui.statusbar.events.PrivacyDotViewControllerImpl",
                    loader,
                )
            val state = Reflect.findClass("com.android.systemui.statusbar.events.ViewState", loader)
            owner.compatibleDeclaredMethod(
                "initialize",
                View::class.java,
                View::class.java,
                View::class.java,
                View::class.java,
            )
            owner.compatibleDeclaredMethod("showDotView", View::class.java)
            owner.compatibleDeclaredField("currentViewState")
            owner.compatibleDeclaredField("displayId")
            state.compatibleDeclaredField("systemPrivacyEventLocationOnlyIsActive")
            state.compatibleDeclaredField("designatedCorner")
            ImageView::class.java.compatibleDeclaredMethod("onDraw", Canvas::class.java)
            val remember =
                object : HookCallback() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        remember(p.thisObject ?: return, p.args)
                    }
                }
            HookRegistry.hook(
                owner,
                "initialize",
                View::class.java,
                View::class.java,
                View::class.java,
                View::class.java,
                remember,
            )
            HookRegistry.hook(owner, "showDotView", View::class.java, remember)
            HookRegistry.hook(
                ImageView::class.java,
                "onDraw",
                Canvas::class.java,
                object : HookCallback() {
                    override fun shouldIntercept(receiver: Any?): Boolean {
                        val visual = presentation.current(enabled && installed)?.visual ?: return false
                        return visual.dot === receiver && visual.factor > 1.001f
                    }

                    override fun beforeHookedMethod(p: MethodHookParam) {
                        val visual = presentation.current(enabled && installed)?.visual ?: return
                        if (visual.dot !== p.thisObject || visual.factor <= 1.001f) return
                        val canvas = p.args[0] as? Canvas ?: return
                        val save = canvas.save()
                        p.setObjectExtra("privacy-dot-canvas", save)
                        canvas.scale(
                            visual.factor,
                            visual.factor,
                            visual.dot.width / 2f,
                            visual.dot.height / 2f,
                        )
                    }

                    override fun afterHookedMethod(p: MethodHookParam) {
                        val save = p.getObjectExtra("privacy-dot-canvas") as? Int ?: return
                        (p.args[0] as Canvas).restoreToCount(save)
                    }
                },
            )
            installed = true
        } catch (error: Throwable) {
            Hooks.log("GalaxyBar: privacy dot contract unavailable: $error")
        }
    }

    private fun remember(owner: Any, views: Array<Any?>) {
        if (Reflect.getIntField(owner, "displayId") != 0) return
        controller = WeakReference(owner)
        for (view in views) {
            if (view !is View) continue
            synchronized(lock) {
                if (corners.none { it.get() === view }) corners.add(WeakReference(view))
            }
            dispatch(view)
        }
    }

    private fun dispatch(view: View) {
        if (!enabled || !installed) return
        val update = Runnable {
            val handler = view.handler ?: return@Runnable
            val tree = view.viewTreeObserver
            if (!tree.isAlive) return@Runnable
            val current = synchronized(lock) {
                if (!enabled || !installed || corners.none { it.get() === view }) return@Runnable
                presentation.acquire(enabled) { handler.post(it) }
            } ?: return@Runnable
            current.observe(tree)
            current.update()
        }
        val handler = view.handler
        if (handler != null) handler.post(update) else if (installed && enabled) view.post(update)
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() === main.looper) action() else main.post { action() }
    }

    private fun publish(snapshot: DotSnapshot) {
        pending.set(snapshot)
        if (!posted.compareAndSet(false, true)) return
        main.post {
            posted.set(false)
            val latest = pending.getAndSet(null) ?: return@post
            try {
                val next =
                    enabled &&
                        latest.round &&
                        PrivacySlide.allowDot() &&
                        PrivacySlide.reserveDot(latest.left, latest.alpha)
                reservedAlpha = if (next) latest.alpha else 0f
                if (!next) PrivacySlide.releaseDot()
                if (permitted != next) {
                    permitted = next
                    refresh()
                }
            } catch (error: Throwable) {
                // 予約の失敗を描画機能内に閉じ込め、例外を SystemUI に伝播させない。
                enabled = false
                synchronized(lock) { presentation.clear() }
                permitted = false
                reservedAlpha = 0f
                runCatching { PrivacySlide.releaseDot() }.onFailure(Hooks::log)
                refresh()
                Hooks.log("GalaxyBar: privacy dot reservation stopped: $error")
            }
        }
    }

    private class Presentation {
        var visual: Visual? = null
        private val location = IntArray(2)
        private val trees = java.util.WeakHashMap<ViewTreeObserver, Boolean>()

        fun observe(tree: ViewTreeObserver) {
            if (trees.put(tree, true) == null) tree.addOnPreDrawListener(observer)
        }

        fun close() {
            // ビューの切断後も、生きている観測先から所有スレッド上で登録を取り除く。
            try {
                for (tree in trees.snapshotKeys()) if (tree.isAlive) tree.removeOnPreDrawListener(observer)
            } finally {
                trees.clear()
                restore()
            }
        }

        fun update() {
            try {
                val owner = controller.get()
                if (!enabled || owner == null) {
                    restore()
                    return
                }
                val state = Reflect.getObjectField(owner, "currentViewState")
                val target =
                    if (state == null) null
                    else Reflect.getObjectField(state, "designatedCorner") as? View
                if (
                    state == null ||
                        Reflect.getBooleanField(state, "systemPrivacyEventLocationOnlyIsActive") ||
                        target == null ||
                        !target.isShown
                ) {
                    restore()
                    return
                }
                // 回転でウィンドウが交代しても、別のスレッドから階層を参照しない。
                if (target.handler?.looper !== Looper.myLooper()) return
                val dot =
                    findDot(target)
                        ?: run {
                            restore()
                            return
                        }
                val wanted =
                    PrivacyDotScale.target(
                        min(dot.width, dot.height).toFloat(),
                        dot.resources.displayMetrics.density,
                        dot.scaleX,
                        dot.scaleY,
                    )
                val round = wanted > 1f
                if (visual?.dot !== dot) {
                    visual?.close()
                    visual = null
                }
                if (permitted && round) {
                    if (visual == null) visual = Visual(dot)
                    visual!!.update(wanted)
                } else {
                    visual?.close()
                    visual = null
                }
                active = visual != null
                displayedFactor = visual?.factor ?: 1f
                dot.getLocationOnScreen(location)
                val extra = dot.width * (displayedFactor - 1f) / 2f
                if (enabled) publish(
                    DotSnapshot(location[0] - extra, PrivacySlideGeometry.unit(target.alpha), round)
                )
            } catch (error: Throwable) {
                // 所有スレッドで描画を復元してから、メインスレッドの予約を解除する。
                visual?.close()
                visual = null
                active = false
                displayedFactor = 1f
                configure(false)
                Hooks.log("GalaxyBar: privacy dot presentation stopped: $error")
            }
        }

        fun restore() {
            visual?.close()
            visual = null
            active = false
            displayedFactor = 1f
            if (enabled) publish(DotSnapshot(0f, 0f, false))
        }
    }

    private class Visual(val dot: View) : AutoCloseable {
        // クリップは所有スレッド内で管理し、純正のアニメーション設定には変更を加えない。
        private val clipping = IconClipping.acquire(dot, dot.rootView)
        var factor = 1f
            private set

        private var lastTime = SystemClock.uptimeMillis()

        fun update(target: Float) {
            val now = SystemClock.uptimeMillis()
            factor = PrivacyDotScale.step(factor, target, (now - lastTime) / 1000f)
            lastTime = now
            if (abs(factor - target) > .001f) dot.postInvalidateOnAnimation()
        }

        override fun close() {
            factor = 1f
            clipping.close()
            dot.invalidate()
        }
    }

    private fun findDot(view: View): View? {
        val rawId = view.id
        if (rawId != View.NO_ID && (rawId ushr 24) != 0 && (rawId ushr 24) != 0xff) {
            try {
                if (view.resources.getResourceEntryName(rawId) == "privacy_dot") return view
            } catch (_: NotFoundException) {}
        }
        if (view is ViewGroup)
            for (i in 0 until view.childCount) findDot(view.getChildAt(i))?.let {
                return it
            }
        return null
    }
}
