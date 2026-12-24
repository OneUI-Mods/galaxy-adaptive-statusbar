package net.ryuya_dev.galaxybar

import android.content.Context
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.ryuya.xposedkit.snapshotKeys
import dev.ryuya.xposedkit.snapshotPairs
import net.ryuya_dev.galaxybar.BatteryIconOnlyPolicy.Surface
import net.ryuya_dev.galaxybar.BatteryIconOnlyPolicy.ViewNode
import net.ryuya_dev.galaxybar.compat.GalaxyBarDexResolvers
import net.ryuya_dev.galaxybar.compat.compatibleDeclaredMethod
import net.ryuya_dev.galaxybar.compat.compatibleName
import net.ryuya_dev.galaxybar.hook.HookCallback
import net.ryuya_dev.galaxybar.hook.HookCallback.MethodHookParam
import net.ryuya_dev.galaxybar.hook.Hooks
import net.ryuya_dev.galaxybar.hook.Reflect
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/** 純正のバッテリー設定を変更せず、表示中のレイアウトだけを切り替える。 */
internal object BatteryIconOnly {
    const val KEY = "battery_icon_only"
    const val QUICK_PANEL_KEY = "battery_icon_only_quick_panel"
    private const val BASE = "com.android.systemui.battery."
    private const val MAX_NODES = 8192

    @Volatile private var statusBarActive = false
    @Volatile private var quickPanelActive = false
    private var compose: ComposeHooks? = null
    private var legacy: LegacyHooks? = null
    private var chargingChip: ChargingChipHooks? = null

    fun isActive(): Boolean = statusBarActive || quickPanelActive
    fun isStatusBarActive(): Boolean = statusBarActive
    fun isQuickPanelActive(): Boolean = quickPanelActive
    fun statusSummary(): String = "bar=$statusBarActive,qs=$quickPanelActive"

    fun configure(statusBar: Boolean, quickPanel: Boolean): Boolean {
        val statusBarChanged = statusBarActive != statusBar
        if (!statusBarChanged && quickPanelActive == quickPanel) return false
        statusBarActive = statusBar
        quickPanelActive = quickPanel
        if (statusBarChanged) NativeBatteryView.invalidateGeometry()
        refreshLiveBatteryViews()
        return true
    }

    fun reset() {
        configure(false, false)
        compose = null
        legacy = null
        chargingChip = null
    }

    fun installCompose(loader: ClassLoader) {
        if (Build.VERSION.SDK_INT != 37 || compose != null) return
        runCatching {
            compose = ComposeHooks(loader).also { it.install() }
            if (isActive()) refreshLiveBatteryViews()
        }.onFailure { Hooks.log("GalaxyBar: battery Compose unavailable: $it") }
    }

    fun installLegacy(loader: ClassLoader?) {
        if (loader == null || legacy != null) return
        runCatching {
            legacy = LegacyHooks(loader).also { it.install() }
        }.onFailure { Hooks.log("GalaxyBar: legacy battery unavailable: $it") }
    }

    fun installChargingChip(loader: ClassLoader?) {
        if (loader == null || chargingChip != null) return
        runCatching {
            chargingChip = ChargingChipHooks(loader).also { it.install() }
        }.onFailure { Hooks.log("GalaxyBar: charging chip unavailable: $it") }
    }

    private fun classifyView(view: View): Surface {
        val ancestors = ArrayList<ViewNode>()
        var current: View? = view
        while (current != null) {
            val id = current.id
            var entry: String? = null
            var resourcePackage: String? = null
            if ((id ushr 24) in 1..254) {
                try {
                    entry = current.resources.getResourceEntryName(id)
                    resourcePackage = current.resources.getResourcePackageName(id)
                } catch (_: Resources.NotFoundException) {
                    // リソースを解決できなくてもクラス名と祖先で判定を続ける。
                }
            }
            ancestors.add(ViewNode(entry, resourcePackage, current.javaClass.compatibleName()))
            current = current.parent as? View
        }
        return BatteryIconOnlyPolicy.classifySurface(ancestors)
    }

    private fun isEnabledFor(surface: Surface): Boolean =
        BatteryIconOnlyPolicy.isEnabledFor(surface, statusBarActive, quickPanelActive)

    internal fun effectiveLayout(layout: Any?, view: View? = null): Any? {
        if (layout == null) return null
        val enabled = if (view != null) isEnabledFor(classifyView(view)) else statusBarActive
        return compose?.layouts?.effective(layout, enabled) ?: layout
    }

    internal fun useLegacyIconOnly(drawable: Drawable): Boolean =
        isActive() && legacy?.let { isEnabledFor(it.surface(drawable)) } == true

    /** コンストラクタの引数順はフィールドの列挙順と異なる。色や縦位置はそのまま引き継ぐ。 */
    internal class LayoutCopies(type: Class<*>) {
        private val fields = listOf(
            "displayLevel", "shouldShowIcon", "shouldShowText", "shouldShowWarningText",
            "shouldShowPercentageIcon", "shouldDrawTintIconWithoutBackground", "frameColor",
            "gaugeColor", "backgroundColor", "textColor", "iconColor", "fixedLevelColor",
            "totalWidthPx", "totalHeightPx", "iconWidthPx", "iconHeightPx", "textFontSizePx",
            "iconOffsetX", "iconOffsetY", "textOffsetX", "textBaselineY", "isRtl", "isFull",
            "isCharging", "isFixedPercent", "shouldShowBackground",
        ).map { Reflect.field(type, it) }
        private val constructor = type.getDeclaredConstructor(*fields.map { it.type }.toTypedArray())
            .apply { isAccessible = true }

        // 変換後の値が同じでも元の背景や記号は異なり得るため、参照の同一性で対応付ける。
        private class LayoutCopy(val original: Any, copy: Any) : WeakReference<Any>(copy)
        private val copies = ArrayList<LayoutCopy>()

        @Synchronized
        fun effective(layout: Any, enabled: Boolean): Any {
            for (index in copies.lastIndex downTo 0) {
                val entry = copies[index]
                val copy = entry.get()
                when {
                    copy == null -> copies.removeAt(index)
                    copy === layout -> return if (enabled) copy else entry.original
                    entry.original === layout -> return if (enabled) copy else layout
                }
            }
            if (!enabled) return layout
            val metrics = BatteryIconOnlyPolicy.transformForIconOnly(
                BatteryIconOnlyPolicy.LayoutMetrics(
                    Reflect.getIntField(layout, "totalWidthPx"),
                    Reflect.getIntField(layout, "totalHeightPx"),
                    Reflect.getIntField(layout, "iconWidthPx"),
                    Reflect.getIntField(layout, "iconOffsetX"),
                    Reflect.getIntField(layout, "textOffsetX"),
                    Reflect.getBooleanField(layout, "shouldShowIcon"),
                    Reflect.getBooleanField(layout, "shouldShowText"),
                    Reflect.getBooleanField(layout, "shouldShowBackground"),
                    Reflect.getBooleanField(layout, "shouldShowPercentageIcon"),
                    Reflect.getBooleanField(layout, "shouldDrawTintIconWithoutBackground"),
                )
            )
            val args = Array(fields.size) { index ->
                val field = fields[index]
                when (field.compatibleName()) {
                    "totalWidthPx" -> metrics.totalWidthPx
                    "iconOffsetX" -> metrics.iconOffsetX
                    "textOffsetX" -> metrics.textOffsetX
                    "shouldShowIcon" -> metrics.shouldShowIcon
                    "shouldShowText" -> metrics.shouldShowText
                    "shouldShowBackground" -> metrics.shouldShowBackground
                    "shouldShowPercentageIcon" -> metrics.shouldShowPercentageIcon
                    "shouldDrawTintIconWithoutBackground" -> metrics.shouldDrawTintIconWithoutBackground
                    else -> field.get(layout)
                }
            }
            val copy = constructor.newInstance(*args)
            copies.add(LayoutCopy(layout, copy))
            return copy
        }
    }

    private class ComposeHooks(loader: ClassLoader) {
        private val dex = GalaxyBarDexResolvers.peekNativeBatteryView()
        private val layout = Reflect.findClass(BASE + "BatteryLayoutState", loader)
        val layouts = LayoutCopies(layout)
        private val controller = Reflect.findClass(BASE + "BatteryConfigurationControllerImpl", loader)
        private val controllers = WeakHashMap<Any, Unit>()
        private val observedOwners = WeakHashMap<View, Unit>()
        private val showBackground = controller.compatibleDeclaredMethod("isShowBatteryBackground")
            .apply { isAccessible = true }
        private val notifyBackground = controller.declaredMethods.singleOrNull {
            (dex?.notifyBackgroundMethod == null || it.name == dex.notifyBackgroundMethod) &&
                Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE &&
                it.parameterTypes.contentEquals(arrayOf(controller, Boolean::class.javaPrimitiveType))
        }?.apply { isAccessible = true }
        private val measurePolicy = Reflect.findClass(
            dex?.measurePolicyClass ?: BASE + "SamsungBatteryMeasurePolicy", loader,
        )
        private val measure = measurePolicy.declaredMethods.single {
            (dex?.measureMethod == null || it.name == dex.measureMethod) &&
                it.parameterTypes.map { type -> type.compatibleName() } ==
                    listOf("androidx.compose.ui.layout.MeasureScope", "java.util.List", "long") &&
                it.returnType.compatibleName() == "androidx.compose.ui.layout.MeasureResult"
        }
        private val draw = Reflect.findClass(
            dex?.drawLambdaClass ?: BASE + "view.SamsungBatteryComposeViewKt\$\$ExternalSyntheticLambda0",
            loader,
        )
        private val factory = Reflect.findClass("androidx.compose.runtime.SnapshotStateKt", loader)
        private val revisionState = requireNotNull(Reflect.callStaticMethod(
            factory, "mutableStateOf", 0, Reflect.callStaticMethod(factory, "structuralEqualityPolicy"),
        ))
        private val companion = Reflect.findClass("androidx.compose.runtime.snapshots.Snapshot\$Companion", loader)
        private var revision = 0

        private val state = Reflect.field(measurePolicy, "state")
        private val captured = Reflect.field(draw, dex?.layoutField ?: "f\$1")
        private val background = Reflect.field(draw, dex?.showBackgroundField ?: "f\$0")

        fun install() {
            check(state.type == layout && captured.type == layout && background.type == Boolean::class.javaPrimitiveType)
            HookRegistry.lifecycle(
                showBackground to object : HookCallback() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val receiver = param.thisObject ?: return
                        synchronized(controllers) { controllers[receiver] = Unit }
                        if (statusBarActive && quickPanelActive) param.setResult(true)
                    }
                },
                // スロットの消費順を保つため、コンポーザブル関数には介入しない。
                measure to temporaryLayout(state),
                draw.compatibleDeclaredMethod("invoke", Any::class.java) to temporaryLayout(captured, background),
            )
        }

        private fun resolveMeasureOwner(scope: Any?): View? = runCatching {
            var coordinator = scope ?: return null
            for (depth in 0 until 4) {
                if (coordinator.javaClass.compatibleName() != "androidx.compose.ui.layout.IntrinsicsMeasureScope") break
                coordinator = Reflect.getObjectField(coordinator, "\$\$delegate_0") ?: return null
            }
            val node = runCatching { Reflect.callMethod(coordinator, "getLayoutNode") }.getOrNull()
                ?: runCatching { Reflect.getObjectField(coordinator, "layoutNode") }.getOrNull()
                ?: Reflect.getObjectField(coordinator, "coordinator")?.let {
                    Reflect.getObjectField(it, "layoutNode")
                }
                ?: return null
            Reflect.getObjectField(node, "owner") as? View
        }.getOrNull()

        /** グラフィックスレイヤーから再描画された場合も、描画中のノードから所有ビューを辿る。 */
        private fun resolveDrawOwner(scope: Any?): View? = runCatching {
            val drawNode = Reflect.getObjectField(scope ?: return null, "drawNode") ?: return null
            val coordinator = runCatching { Reflect.getObjectField(drawNode, "coordinator") }.getOrNull()
                ?: Reflect.callMethod(drawNode, "getNode")?.let { Reflect.getObjectField(it, "coordinator") }
                ?: return null
            val node = Reflect.getObjectField(coordinator, "layoutNode") ?: return null
            Reflect.getObjectField(node, "owner") as? View
        }.getOrNull()

        /** 計測・描画の呼び出し中だけコピーを使い、終了時に純正の参照と背景設定を戻す。 */
        private fun temporaryLayout(field: Field, background: Field? = null) = object : HookCallback() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                // オフの側も次の設定変更で再計測・再描画されるよう購読する。
                Reflect.callMethod(revisionState, "getValue")
                val scope = param.args.firstOrNull()
                val ownerView = if (background == null) resolveMeasureOwner(scope) else resolveDrawOwner(scope)
                val enabled = if (ownerView != null) {
                    synchronized(observedOwners) { observedOwners[ownerView] = Unit }
                    isEnabledFor(classifyView(ownerView))
                } else {
                    // 所属が不明な場合、片側だけの設定をもう一方へ波及させない。
                    statusBarActive && quickPanelActive
                }
                if (!enabled) return
                val owner = param.thisObject ?: return
                val stock = field.get(owner) ?: return
                val effective = layouts.effective(stock, enabled)
                if (effective !== stock) {
                    param.setObjectExtra("layout", stock)
                    field.set(owner, effective)
                }
                if (background != null && !background.getBoolean(owner)) {
                    param.setObjectExtra("background", false)
                    background.setBoolean(owner, true)
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                try {
                    val old = param.getObjectExtra("background") as? Boolean
                    if (old != null) background?.setBoolean(param.thisObject, old)
                } finally {
                    param.getObjectExtra("layout")?.let { field.set(param.thisObject, it) }
                }
            }
        }

        fun refresh() {
            runCatching {
                Reflect.callMethod(revisionState, "setValue", ++revision)
                Reflect.callStaticMethod(companion, "sendApplyNotifications")
            }.onFailure(Hooks::log)
            notifyBackground?.let { notify ->
                for (receiver in synchronized(controllers) { controllers.snapshotKeys() }) {
                    runCatching {
                        val show = (statusBarActive && quickPanelActive) || showBackground.invoke(receiver) as Boolean
                        notify.invoke(null, receiver, show)
                    }.onFailure(Hooks::log)
                }
            }
            for (owner in synchronized(observedOwners) { observedOwners.snapshotKeys() }) {
                if (owner.isAttachedToWindow && owner.handler?.looper == Looper.getMainLooper()) {
                    runCatching { invalidate(owner) }.onFailure(Hooks::log)
                }
            }
        }

        fun invalidate(owner: View) {
            val root = Reflect.getObjectField(owner, "root") ?: return
            val children = root.javaClass.declaredMethods.single {
                it.name.startsWith("get_children") && it.parameterCount == 0
            }.apply { isAccessible = true }
            val invalidate = root.javaClass.declaredMethods.single {
                it.name.startsWith("invalidateMeasurements") && it.parameterCount == 0
            }.apply { isAccessible = true }
            val policy = Reflect.field(root, "measurePolicy")
            var found = false
            val pending = ArrayDeque<Any>()
            pending.add(root)
            var remaining = MAX_NODES
            while (pending.isNotEmpty() && remaining-- > 0) {
                val node = pending.removeLast()
                if (measurePolicy.isInstance(policy.get(node))) {
                    invalidate.invoke(node)
                    found = true
                }
                val vector = children.invoke(node) ?: continue
                val content = Reflect.getObjectField(vector, "content") as? Array<*> ?: continue
                val size = minOf(Reflect.getIntField(vector, "size"), content.size, remaining - pending.size)
                for (index in 0 until size) content[index]?.let { pending.add(it) }
            }
            if (found) {
                owner.invalidate()
                (owner.parent as? View)?.invalidate()
            }
        }
    }

    /** 充電開始時は通常のバッテリーとは別のビューが残量と抜き文字を描画する。 */
    private class ChargingChipHooks(loader: ClassLoader) {
        val levelText = Reflect.findClass(
            "com.android.systemui.statusbar.events.BatteryStatusChipClearTextView", loader,
        )
        private val setMeasuredDimension = View::class.java.getDeclaredMethod(
            "setMeasuredDimension", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        fun install() {
            HookRegistry.lifecycle(
                levelText.compatibleDeclaredMethod("onDraw", Canvas::class.java) to object : HookCallback() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val view = param.thisObject as? View ?: return
                        if (isActive() && isEnabledFor(classifyView(view))) param.setResult(null)
                    }
                },
                levelText.compatibleDeclaredMethod(
                    "onMeasure", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                ) to object : HookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val view = param.thisObject as? View ?: return
                        if (param.hasThrowable() || !isActive() || !isEnabledFor(classifyView(view))) return
                        // 稲妻の配置と移動量の計算に残量の幅を含めず、純正の高さは保つ。
                        setMeasuredDimension.invoke(view, 0, view.measuredHeight)
                    }
                },
            )
        }
    }

    private class LegacyHooks(loader: ClassLoader) {
        val meter = Reflect.findClass(BASE + "BatteryMeterView", loader)
        private val drawableType = Reflect.findClass(BASE + "SamsungBatteryMeterDrawable", loader)
        private val aod = WeakHashMap<Drawable, Unit>()
        private val backgrounds = WeakHashMap<Drawable, Boolean>()
        private val alphas = WeakHashMap<Drawable, Int>()
        private var widthResource = 0
        private val isAod = Reflect.field(meter, "mIsOnAodBattery")
        private val samsungDrawable = Reflect.field(meter, "mSamsungDrawable")

        private fun markAod(drawable: Drawable) {
            aod[drawable] = Unit
            backgrounds.remove(drawable)?.let { original -> refreshDrawable(drawable, original) }
        }

        // ワーカー上の配色検証用ドローワブルには適用しない。
        fun surface(drawable: Drawable): Surface {
            if (Looper.myLooper() != Looper.getMainLooper() || aod.containsKey(drawable)) return Surface.EXCLUDED
            val callbackView = drawable.callback as? View ?: return Surface.EXCLUDED
            val meterView = when {
                meter.isInstance(callbackView) -> callbackView
                meter.isInstance(callbackView.parent) -> callbackView.parent as View
                else -> null
            }
            val surface = if (meterView != null && isAod.getBoolean(meterView)) {
                Surface.EXCLUDED
            } else {
                classifyView(meterView ?: callbackView)
            }
            if (surface == Surface.EXCLUDED) markAod(drawable)
            return surface
        }

        fun install() {
            val update = meter.compatibleDeclaredMethod("updateShowPercent")
            val aodColor = meter.compatibleDeclaredMethod(
                "setAodBatteryColorAlpha", Float::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            )
            HookRegistry.lifecycle(
                update to object : HookCallback() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (isAod.getBoolean(param.thisObject)) {
                            (samsungDrawable.get(param.thisObject) as? Drawable)?.let(::markAod)
                        }
                    }
                },
                aodColor to object : HookCallback() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        (samsungDrawable.get(param.thisObject) as? Drawable)?.let(::markAod)
                    }
                },
                drawableType.compatibleDeclaredMethod(
                    "setNotShowBatteryBackgroundSetting", Boolean::class.javaPrimitiveType,
                ) to object : HookCallback() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val drawable = param.thisObject as Drawable
                        val surface = surface(drawable)
                        if (surface == Surface.EXCLUDED) return
                        backgrounds[drawable] = param.args[0] as Boolean
                        if (isEnabledFor(surface)) param.args[0] = false
                    }
                },
                drawableType.compatibleDeclaredMethod("getBatteryWidthLevelBased") to object : HookCallback() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val drawable = param.thisObject as Drawable
                        if (!useLegacyIconOnly(drawable)) return
                        if (widthResource == 0) {
                            val context = Reflect.getObjectField(drawable, "context") as Context
                            widthResource = context.resources.getIdentifier(
                                "samsung_status_bar_battery_icon_width", "dimen", "com.android.systemui",
                            )
                        }
                        if (widthResource != 0) param.setResult(widthResource)
                    }
                },
                drawableType.compatibleDeclaredMethod("getTextOriginX", Rect::class.java) to object : HookCallback() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val drawable = param.thisObject as Drawable
                        if (!useLegacyIconOnly(drawable)) return
                        val paint = Reflect.getObjectField(drawable, "textPaint") as Paint
                        alphas.putIfAbsent(drawable, paint.alpha)
                        paint.alpha = 0
                        param.setResult(-10000f)
                    }
                },
                drawableType.compatibleDeclaredMethod("draw", Canvas::class.java) to object : HookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (Looper.myLooper() == Looper.getMainLooper()) restoreAlpha(param.thisObject as Drawable)
                    }
                },
                drawableType.compatibleDeclaredMethod("getChargingIconBounds") to object : HookCallback() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val rect = param.getResult() as? Rect ?: return
                        val drawable = param.thisObject as Drawable
                        if (!useLegacyIconOnly(drawable)) return
                        val left = BatteryIconOnlyPolicy.centerLegacyChargingIconLeft(
                            drawable.intrinsicWidth, rect.width(),
                        )
                        rect.offsetTo(left, rect.top)
                    }
                },
            )
        }

        private fun restoreAlpha(drawable: Drawable) {
            val alpha = alphas.remove(drawable) ?: return
            (Reflect.getObjectField(drawable, "textPaint") as Paint).alpha = alpha
        }

        fun refreshMeter(view: View) {
            val drawable = samsungDrawable.get(view) as? Drawable ?: return
            if (isAod.getBoolean(view)) markAod(drawable)
            if (surface(drawable) == Surface.EXCLUDED) return
            backgrounds.getOrPut(drawable) {
                Reflect.getBooleanField(drawable, "notShowBatteryBackgroundSetting")
            }
            Reflect.callMethod(view, "updateShowPercent")
            Reflect.callMethod(view, "scaleBatteryMeterViewsLegacy")
            view.invalidate()
        }

        private fun refreshDrawable(drawable: Drawable, off: Boolean) {
            restoreAlpha(drawable)
            Reflect.setBooleanField(drawable, "notShowBatteryBackgroundSetting", off)
            Reflect.callMethod(drawable, "resizeDrawable")
            Reflect.callMethod(drawable, "postInvalidate")
        }

        fun refresh() {
            for (drawable in alphas.snapshotKeys()) runCatching { restoreAlpha(drawable) }.onFailure(Hooks::log)
            for ((drawable, off) in backgrounds.snapshotPairs()) {
                runCatching {
                    val surface = surface(drawable)
                    if (surface != Surface.EXCLUDED) refreshDrawable(drawable, !isEnabledFor(surface) && off)
                }.onFailure(Hooks::log)
            }
        }
    }

    /** 設定反映とフックの着脱はメインスレッドで行う。ウィンドウ一覧のロック中には描画を呼ばない。 */
    private fun refreshLiveBatteryViews() {
        compose?.refresh()
        runCatching {
            val global = Reflect.findClass("android.view.WindowManagerGlobal", null)
            val manager = requireNotNull(Reflect.callStaticMethod(global, "getInstance"))
            val lock = Reflect.getObjectField(manager, "mLock") ?: manager
            val roots = synchronized(lock) {
                (Reflect.getObjectField(manager, "mViews") as List<*>).filterIsInstance<View>()
            }
            val pending = ArrayDeque(roots)
            var remaining = MAX_NODES
            while (pending.isNotEmpty() && remaining-- > 0) {
                val view = pending.removeLast()
                if (view.handler?.looper != Looper.getMainLooper()) continue
                runCatching {
                    if (legacy?.meter?.isInstance(view) == true) legacy?.refreshMeter(view)
                    if (chargingChip?.levelText?.isInstance(view) == true) {
                        view.requestLayout()
                        view.invalidate()
                    }
                    if (compose != null && view.javaClass.compatibleName() ==
                        "androidx.compose.ui.platform.AndroidComposeView"
                    ) compose?.invalidate(view)
                }.onFailure(Hooks::log)
                if (view is ViewGroup) {
                    val count = minOf(view.childCount, remaining - pending.size)
                    for (index in 0 until count) view.getChildAt(index)?.let { pending.add(it) }
                }
            }
        }.onFailure(Hooks::log)
        legacy?.refresh()
    }
}
