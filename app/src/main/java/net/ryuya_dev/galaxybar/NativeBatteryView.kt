package net.ryuya_dev.galaxybar

import android.content.res.Resources.NotFoundException
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Paint.Align
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import android.view.View
import android.view.ViewGroup
import dev.ryuya.xposedkit.snapshotKeys
import dev.ryuya.xposedkit.snapshotPairs
import net.ryuya_dev.galaxybar.compat.GalaxyBarDexResolvers
import net.ryuya_dev.galaxybar.compat.compatibleDeclaredField
import net.ryuya_dev.galaxybar.compat.compatibleDeclaredMethod
import net.ryuya_dev.galaxybar.compat.compatibleName
import net.ryuya_dev.galaxybar.hook.HookCallback
import net.ryuya_dev.galaxybar.hook.HookCallback.MethodHookParam
import net.ryuya_dev.galaxybar.hook.Reflect
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmField
import kotlin.jvm.JvmRecord
import kotlin.jvm.JvmStatic
import kotlin.math.max
import kotlin.math.min

/*
 * Android 17 の純正描画を観測し、専用レイヤーで配色を適用する。
 */
object NativeBatteryView {
    private val drawing: ThreadLocal<View?> = ThreadLocal<View?>()
    @Volatile private var observation: String = "waiting for native draw"
    private var observationInstalled: Boolean = false
    private var failed: Boolean = false
    @Volatile private var effectState: String = "native"
    private var drawSize: Method? = null
    private val entries: MutableMap<View?, NativeBatteryView.Entry?> =
        WeakHashMap<View?, NativeBatteryView.Entry?>()

    @JvmStatic
    fun geometry(view: View?): NativeBatteryView.Geometry? {
        val entry = NativeBatteryView.entries.get(view)
        return if (entry == null || entry.snapshot == null) null else entry!!.snapshot!!.geometry
    }

    /** 幅変更前の座標を次の描画まで再利用しない。 */
    internal fun invalidateGeometry() {
        for ((view, entry) in entries.snapshotPairs()) {
            restore(view)
            entry?.snapshot = null
            entry?.owner?.get()?.invalidate()
        }
    }

    @JvmStatic
    fun drawingArea(view: View, bounds: Rect, geometry: BatteryAdapter.Geometry): Rect {
        val sx: Float = bounds.width() / view.getWidth().toFloat()
        val sy: Float = bounds.height() / view.getHeight().toFloat()
        val width: Float = geometry.width * sx
        val height: Float = geometry.height * sy
        val result = Rect()
        RectF(
                bounds.exactCenterX() - width / 2,
                bounds.exactCenterY() - height / 2,
                bounds.exactCenterX() + width / 2,
                bounds.exactCenterY() + height / 2,
            )
            .roundOut(result)
        return result
    }

    @JvmStatic
    fun apply(view: View?, body: Int, text: Int) {
        val entry = NativeBatteryView.entries.get(view)
        if (entry == null || entry.snapshot == null || NativeBatteryView.failed) return
        if (entry.active && entry.body == body && entry.text == text) return
        entry.active = true
        entry.body = body
        entry.text = text
        NativeBatteryView.effectState =
            "adaptive=" + Integer.toHexString(body) + "/" + Integer.toHexString(text)
        val owner = entry.owner.get()
        if (owner != null) owner.invalidate()
    }

    @JvmStatic
    fun restore(view: View?) {
        val entry = NativeBatteryView.entries.get(view)
        if (entry == null || !entry.active) return
        entry.active = false
        NativeBatteryView.effectState = "native"
        // 自前の描画レイヤーからのみ効果を外す。
        if (entry.layer != null) entry!!.layer!!.setRenderEffect(null)
        val owner = entry.owner.get()
        if (owner != null) owner.invalidate()
    }

    @JvmStatic
    fun supports(view: View): Boolean {
        if (
            Build.VERSION.SDK_INT != 37 ||
                view.javaClass.compatibleName() != "androidx.compose.ui.platform.ComposeView"
        ) {
            return false
        }
        val parent = view.getParent() as? ViewGroup ?: return false
        // 親ビューのIDが無い場合は即座に除外し、不要な子ビュー走査とNullPointerExceptionを防ぐ。
        val parentResource = NativeBatteryView.resource(parent)
        if (parentResource != "system_icons") return false
        var nativeSibling = false
        for (i in 0 until parent.getChildCount()) {
            val sibling = parent.getChildAt(i) ?: continue
            if (
                sibling.javaClass.compatibleName() ==
                    "com.android.systemui.battery.BatteryMeterView" &&
                    NativeBatteryView.resource(sibling) == "battery"
            ) {
                nativeSibling = true
                break
            }
        }
        return StatusBarElements.isDedicatedComposeBattery(
            Build.VERSION.SDK_INT,
            view.javaClass.compatibleName(),
            parentResource,
            nativeSibling,
        )
    }

    @JvmStatic
    private fun resource(view: View): String? {
        val rawId = view.getId()
        if (rawId == View.NO_ID || (rawId ushr 24) == 0 || (rawId ushr 24) == 0xff) return null
        try {
            return view.getResources().getResourceEntryName(rawId)
        } catch (ignored: NotFoundException) {
            return ""
        }
    }

    @JvmStatic
    fun installObservation(loader: ClassLoader?) {
        if (NativeBatteryView.observationInstalled) return
        try {
            NativeBatteryView.installValidatedObservation(loader)
            if (Build.VERSION.SDK_INT == 37) NativeBatteryView.observationInstalled = true
        } catch (error: Exception) {
            NativeBatteryView.failed = true
            NativeBatteryView.observation =
                "native draw observation unavailable: " + error.javaClass.getSimpleName()
        }
    }

    /** ホットリロードまたはフック停止時に観測フックの登録状態を初期化する。 */
    @JvmStatic
    fun resetObservation() {
        NativeBatteryView.observationInstalled = false
        NativeBatteryView.failed = false
        NativeBatteryView.drawSize = null
        NativeBatteryView.drawing.remove()
        NativeBatteryView.observation = "waiting for native draw"
        NativeBatteryView.effectState = "native"
        for (view in NativeBatteryView.entries.snapshotKeys()) NativeBatteryView.restore(view)
        NativeBatteryView.entries.clear()
    }

    @JvmStatic
    @Throws(Exception::class)
    private fun installValidatedObservation(loader: ClassLoader?) {
        if (Build.VERSION.SDK_INT != 37) return
        val dex = GalaxyBarDexResolvers.peekNativeBatteryView()
        val owner = Reflect.findClass("androidx.compose.ui.platform.AndroidComposeView", loader)
        val draw =
            Reflect.findClass(
                dex?.drawLambdaClass
                    ?: "com.android.systemui.battery.view.SamsungBatteryComposeViewKt\$\$ExternalSyntheticLambda0",
                loader,
            )
        val layoutFieldName = dex?.layoutField ?: "f\$1"
        val paintFieldName = dex?.paintField ?: "f\$4"
        val textFieldName = dex?.textField ?: "f\$3"
        // 観測に必要なメソッドとフィールドを登録前に確認する。
        owner!!.compatibleDeclaredMethod("dispatchDraw", Canvas::class.java)
        draw!!.compatibleDeclaredMethod("invoke", Any::class.java)
        draw!!.compatibleDeclaredField(layoutFieldName)
        draw!!.compatibleDeclaredField(paintFieldName)
        val scope = Reflect.findClass("androidx.compose.ui.graphics.drawscope.DrawScope", loader)
        for (method in scope!!.getMethods()) if (
            method.compatibleName().startsWith("getSize-") &&
                method.getParameterCount() == 0 &&
                method.getReturnType() == Long::class.javaPrimitiveType
        )
            NativeBatteryView.drawSize = method
        if (NativeBatteryView.drawSize == null) throw NoSuchMethodException("DrawScope size")
        HookRegistry.lifecycle(
            owner,
            "dispatchDraw",
            object : HookCallback() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    p.setObjectExtra("battery-draw-previous", NativeBatteryView.drawing.get())
                    val child = p.thisObject as? View
                    val parent = child?.getParent() as? View
                    if (parent != null && NativeBatteryView.supports(parent)) {
                        NativeBatteryView.drawing.set(parent)
                        val entry =
                            NativeBatteryView.entries.computeIfAbsent(parent) { ignored: View? ->
                                NativeBatteryView.Entry()
                            }
                        entry!!.owner = WeakReference<View?>(child)
                        val destination = p.args?.getOrNull(0) as? Canvas
                        if (
                            entry.active &&
                                !entry.recording &&
                                !NativeBatteryView.failed &&
                                destination?.isHardwareAccelerated() == true
                        ) {
                            if (entry.layer == null)
                                entry.layer = RenderNode("GalaxyBar native battery")
                            entry.layer!!.setPosition(0, 0, child.getWidth(), child.getHeight())
                            val recording = entry.layer!!.beginRecording()
                            entry.recording = true
                            p.setObjectExtra(
                                "battery-render-session",
                                NativeBatteryView.Session(entry, destination),
                            )
                            p.args!![0] = recording
                        }
                    } else {
                        NativeBatteryView.drawing.remove()
                    }
                }

                override fun afterHookedMethod(p: MethodHookParam) {
                    try {
                        val session: NativeBatteryView.Session? =
                            p.getObjectExtra("battery-render-session") as NativeBatteryView.Session?
                        if (session == null) return
                        val entry = session.entry
                        try {
                            entry!!.layer!!.endRecording()
                            if (!p.hasThrowable()) {
                                try {
                                    if (entry!!.active && !NativeBatteryView.failed) {
                                        if (entry!!.palette == null)
                                            entry!!.palette = NativeBatteryPalette()
                                        entry!!
                                            .layer!!
                                            .setRenderEffect(
                                                entry!!
                                                    .palette!!
                                                    .effect(
                                                        entry!!.body,
                                                        entry!!.text,
                                                        entry!!.snapshot!!.body,
                                                        entry!!.snapshot!!.text,
                                                    )
                                            )
                                    } else entry!!.layer!!.setRenderEffect(null)
                                } catch (error: RuntimeException) {
                                    NativeBatteryView.disableEffect(
                                        "native battery effect unavailable: " +
                                            error.javaClass.getSimpleName()
                                    )
                                    entry!!.layer!!.setRenderEffect(null)
                                }
                                session.destination!!.drawRenderNode(entry!!.layer!!)
                            }
                        } finally {
                            entry!!.recording = false
                        }
                    } finally {
                        val previous: View? = p.getObjectExtra("battery-draw-previous") as View?
                        if (previous == null) NativeBatteryView.drawing.remove()
                        else NativeBatteryView.drawing.set(previous)
                    }
                }
            },
        )
        HookRegistry.lifecycle(
            draw,
            "invoke",
            object : HookCallback() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    val view = NativeBatteryView.drawing.get()
                    if (view == null || NativeBatteryView.failed) return
                    try {
                        val layout = BatteryIconOnly.effectiveLayout(
                            Reflect.getObjectField(p.thisObject!!, layoutFieldName), view,
                        )
                        val paint: Paint? = Reflect.getObjectField(p.thisObject!!, paintFieldName) as Paint?
                        val size: Long = NativeBatteryView.drawSize!!.invoke(p!!.args!![0]) as Long
                        val context = Reflect.callMethod(p!!.args!![0]!!, "getDrawContext")
                        val composeCanvas = Reflect.callMethod(context!!, "getCanvas")
                        val canvas: Canvas? =
                            Reflect.getObjectField(composeCanvas!!, "internalCanvas") as Canvas?
                        val matrix = Matrix()
                        canvas!!.getMatrix(matrix)
                        val entry = NativeBatteryView.entries.get(view)
                        entry!!.snapshot =
                            NativeBatteryView.snapshot(
                                layout,
                                paint!!,
                                Reflect.getObjectField(p.thisObject!!, textFieldName).toString(),
                            )
                        val position = IntArray(2)
                        view.getLocationOnScreen(position)
                        NativeBatteryView.observation =
                            ("view=" +
                                view.getWidth() +
                                "x" +
                                view.getHeight() +
                                " at " +
                                position[0] +
                                "," +
                                position[1] +
                                "; canvas=" +
                                java.lang.Float.intBitsToFloat((size shr 32).toInt()) +
                                "x" +
                                java.lang.Float.intBitsToFloat(size.toInt()) +
                                "; layout=" +
                                Reflect.getIntField(layout!!, "totalWidthPx") +
                                "x" +
                                Reflect.getIntField(layout!!, "totalHeightPx") +
                                "; frame=" +
                                Integer.toHexString(Reflect.getIntField(layout!!, "frameColor")) +
                                "; text=" +
                                Integer.toHexString(paint!!.getColor()) +
                                "; transform=" +
                                matrix.toShortString())
                    } catch (error: Throwable) {
                        NativeBatteryView.disableEffect(
                            "native draw observation unavailable: " +
                                error.javaClass.getSimpleName()
                        )
                    }
                }
            },
        )
    }

    @JvmStatic
    private fun disableEffect(reason: String) {
        NativeBatteryView.failed = true
        NativeBatteryView.observation = reason
        for (view in NativeBatteryView.entries.snapshotKeys()) NativeBatteryView.restore(view)
    }

    @JvmStatic
    private fun snapshot(layout: Any?, paint: Paint, value: String): NativeBatteryView.Snapshot? {
        val width = Reflect.getIntField(layout!!, "totalWidthPx")
        val height = Reflect.getIntField(layout!!, "totalHeightPx")
        val glyph = Rect()
        paint.getTextBounds(value, 0, value.length, glyph)
        var x = Reflect.getIntField(layout!!, "textOffsetX").toFloat()
        if (paint.getTextAlign() == Align.CENTER) x -= paint.measureText(value) / 2
        else if (paint.getTextAlign() == Align.RIGHT) x -= paint.measureText(value)
        val y = Reflect.getFloatField(layout!!, "textBaselineY")
        val level = Reflect.getIntField(layout!!, "displayLevel")
        val fill: Float =
            if (Reflect.getBooleanField(layout!!, "isFixedPercent")) .15f
            else if (level >= 96) 1f else if (level <= 4) 0f else level / 100f
        val frame = Reflect.getIntField(layout, "frameColor")
        val gauge = Reflect.getIntField(layout, "gaugeColor")
        val background = Reflect.getIntField(layout, "backgroundColor")
        val icon = if (Reflect.getBooleanField(layout, "shouldShowIcon")) {
            val left = Reflect.getIntField(layout, "iconOffsetX").toFloat()
            val top = Reflect.getIntField(layout, "iconOffsetY").toFloat()
            RectF(
                left, top,
                left + Reflect.getIntField(layout, "iconWidthPx"),
                top + Reflect.getIntField(layout, "iconHeightPx"),
            )
        } else null
        val geometry =
            BatteryAdapter.Geometry(
                null,
                width,
                height,
                RectF(x + glyph.left, y + glyph.top, x + glyph.right, y + glyph.bottom),
                fill,
                NativeBatteryContrastPolicy.unfilledAlpha(frame, background),
                !Reflect.getBooleanField(layout!!, "shouldShowBackground"),
                Reflect.getBooleanField(layout!!, "isRtl"),
            )
        return NativeBatteryView.Snapshot(
            NativeBatteryView.Geometry(
                geometry,
                gauge,
                background,
                frame ushr 24,
                gauge ushr 24,
                icon,
                Reflect.getBooleanField(layout, "shouldShowText"),
            ),
            frame,
            paint.getColor(),
        )
    }

    @JvmStatic
    fun percentageColor(
        pixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        crop: Rect,
        area: Rect,
        geometry: NativeBatteryView.Geometry,
        body: Int,
        previous: Int,
        algorithm: String?,
        hysteresis: Double,
    ): Int {
        val shape = geometry.shape
        val text = shape.percent.takeIf { geometry.showText }
        if (text == null && geometry.icon == null) {
            return if (body == Color.BLACK) Color.WHITE else Color.BLACK
        }
        val gaugeOverlay = if (isNeutral(geometry.gauge)) body else geometry.gauge
        val bgOverlay = if (isNeutral(geometry.background)) body else geometry.background
        val samples = NativeBatteryContrastPolicy.sampleForeground(text, geometry.icon) { bounds, u, v ->
            val x = bounds.left + u * bounds.width()
            val y = bounds.top + v * bounds.height()
            val sx = ((area.left + x / shape.width * area.width() - crop.left) / 2)
                .toInt().coerceIn(0, frameWidth - 1)
            val sy = ((area.top + y / shape.height * area.height() - crop.top) / 2)
                .toInt().coerceIn(0, frameHeight - 1)
            var pixel = pixels[sy * frameWidth + sx]
            if (!shape.backgroundOff) {
                val filled = if (shape.rtl) x >= shape.width * (1 - shape.fill)
                    else x <= shape.width * shape.fill
                pixel = if (filled) {
                    NativeBatteryContrastPolicy.compositeFilledPixel(
                        pixel, body, geometry.frameAlpha, gaugeOverlay, geometry.gaugeAlpha,
                    )
                } else Contrast.over(pixel, bgOverlay, shape.backgroundAlpha)
            }
            Contrast.luminance(pixel)
        }
        return if (shape.backgroundOff) Contrast.choose(samples, previous, algorithm!!, hysteresis)
            else NativeBatteryContrastPolicy.chooseInsidePillForeground(samples, previous, hysteresis)
    }

    @JvmStatic
    private fun isNeutral(color: Int): Boolean {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        return max(max(r, g), b) - min(min(r, g), b) <= 17
    }

    @JvmStatic
    fun health(): String? {
        return if (Build.VERSION.SDK_INT == 37)
            "\nNative battery: " +
                NativeBatteryView.observation +
                "; " +
                NativeBatteryView.effectState + "; iconOnly=" + BatteryIconOnly.statusSummary()
        else ""
    }

    private class Entry {
        @JvmField var owner: WeakReference<View?> = WeakReference<View?>(null)
        @JvmField var snapshot: NativeBatteryView.Snapshot? = null
        @JvmField var palette: NativeBatteryPalette? = null
        @JvmField var layer: RenderNode? = null
        @JvmField var active: Boolean = false
        @JvmField var recording: Boolean = false
        @JvmField var body: Int = 0
        @JvmField var text: Int = 0
    }

    @JvmRecord
    data class Geometry(
        val shape: BatteryAdapter.Geometry,
        val gauge: Int,
        val background: Int,
        val frameAlpha: Int,
        val gaugeAlpha: Int,
        val icon: RectF?,
        val showText: Boolean,
    )

    @JvmRecord
    private data class Snapshot(
        val geometry: NativeBatteryView.Geometry?,
        val body: Int,
        val text: Int,
    ) {
        override fun toString(): String = "Snapshot[geometry=$geometry, body=$body, text=$text]"
    }

    @JvmRecord
    private data class Session(val entry: NativeBatteryView.Entry?, val destination: Canvas?) {
        override fun toString(): String = "Session[entry=$entry, destination=$destination]"
    }
}
