package net.ryuya_dev.galaxybar

import android.app.Application
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.ColorFilter
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import android.view.View
import android.view.View.OnAttachStateChangeListener
import android.view.ViewTreeObserver.OnGlobalLayoutListener
import android.widget.ImageView
import dev.ryuya.xposedkit.PendingOldHooks
import dev.ryuya.xposedkit.ProcessGuards
import dev.ryuya.xposedkit.snapshotPairs
import net.ryuya_dev.galaxybar.compat.DexRuntimeCache
import net.ryuya_dev.galaxybar.compat.DexSymbols
import net.ryuya_dev.galaxybar.compat.GalaxyBarDexResolvers
import net.ryuya_dev.galaxybar.hook.DeoptFeature
import net.ryuya_dev.galaxybar.hook.HookCallback
import net.ryuya_dev.galaxybar.hook.HookCallback.MethodHookParam
import net.ryuya_dev.galaxybar.hook.HookCallback.Unhook
import net.ryuya_dev.galaxybar.hook.Hooks
import net.ryuya_dev.galaxybar.hook.Reflect
import net.ryuya_dev.galaxybar.startup.FirstUnlockGate
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import kotlin.jvm.JvmStatic

class HookEntry : XposedModule() {
    private var processName: String? = null

    override fun onModuleLoaded(p: ModuleLoadedParam) {
        Hooks.attach(this)
        DexRuntimeCache.configureModule(moduleApplicationInfo)
        processName = p.getProcessName()
    }

    override fun onPackageReady(p: PackageReadyParam) {
        if (!p.isFirstPackage()) return
        loadPackage(p.getPackageName(), p.getClassLoader())
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (processName == LAUNCHER) return retireLauncher(param)
        if (processName != SYSTEM_UI) return false
        return MainThreadReload.run(main) handOff@{
            val context = systemHost
            val loader = systemLoader
            if (context == null || loader == null) {
                val fallback = reconnectState ?: failedReloadState ?: return@handOff false
                failedReloadState = null
                param.setSavedInstanceState(fallback)
                removeSystemUiHooks()
                reconnectState = null
                return@handOff true
            }
            if (engine?.readyForHotReload() == false ||
                protection?.readyForHotReload() == false
            ) return@handOff false
            if (!Hooks.stopDispatch {
                    param.setSavedInstanceState(arrayOf(context, loader, WeakReference(engine?.liveRoot())))
                }) return@handOff false
            removeSystemUiHooks()
            true
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        if (param.processName == LAUNCHER) {
            reloadLauncher(param)
            return
        }
        check(param.processName == SYSTEM_UI)
        val state = requireNotNull(param.savedInstanceState as? Array<*>)
        val context = requireNotNull(state.getOrNull(0) as? Context)
        check(context.packageName == SYSTEM_UI)
        reconnectAfterDiscovery(param, context, state) { loader ->
            val root = (state.getOrNull(2) as? WeakReference<*>)?.get() as? View
            check(canInstallSystemUi(loader)) { "SystemUI binding proof is unavailable" }
            check(installSystemUi(context, loader, root?.takeIf(View::isAttachedToWindow))) {
                "Adaptive Bar startup protection is active"
            }
        }
    }

    private fun reconnectAfterDiscovery(
        param: HotReloadedParam,
        context: Context,
        state: Array<*>,
        reconnect: (ClassLoader) -> Unit,
    ) {
        pendingOldHooks.track(param.oldHookHandles)
        try {
            onModuleLoaded(param)
            check(MainThreadReload.run(main) {
                reconnectState = state
                val restore: () -> Unit = restore@{
                    // 古い通知で次の世代が預かったフックを解除しない。
                    if (reconnectState !== state) return@restore
                    pendingOldHooks.unhookAfter {
                        try {
                            reconnect(context.classLoader)
                            reconnectState = null
                            Hooks.log("ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} " +
                                "version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
                        } catch (error: Throwable) {
                            Hooks.log("Adaptive Bar hot reload failed in ${context.packageName}: $error")
                        }
                    }
                }
                if (isLegacyPlatform()) restore()
                else DexSymbols.whenPrepared(
                    context,
                    requireProof = true,
                    onFailure = { reason ->
                        if (reconnectState === state) {
                            reconnectState = null
                            // 待機や旧 Binder を残さず、次の更新に必要なホスト情報だけを引き継ぐ。
                            failedReloadState = if (context.packageName == LAUNCHER)
                                arrayOf(context, context.classLoader, false, null)
                            else arrayOf(context, context.classLoader, state.getOrNull(2) as? WeakReference<*>)
                            pendingOldHooks.unhookAll()
                            Hooks.log("Adaptive Bar hot reload failed in ${context.packageName}: $reason")
                        }
                    },
                    action = restore,
                )
                true
            }) { "Adaptive Bar host main thread was unavailable" }
        } catch (error: Throwable) {
            // 再接続の予約自体に失敗した場合も旧世代を残さない。
            pendingOldHooks.unhookAll()
            throw error
        }
    }

    private fun retireLauncher(param: HotReloadingParam): Boolean =
        MainThreadReload.run(main) {
            val motion = launcherMotion
            val context = launcherHost
            if (motion == null || context == null) {
                val pending = reconnectState ?: failedReloadState ?: return@run false
                failedReloadState = null
                param.setSavedInstanceState(pending)
                pendingOldHooks.unhookAll()
                protection?.retire()
                protection = null
                Hooks.retireDeoptSessions()
                DexSymbols.cancelPendingPreparation()
                reconnectState = null
                return@run true
            }
            val loader = launcherLoader ?: return@run false
            if (!motion.readyForHotReload() || protection?.readyForHotReload() != true) {
                return@run false
            }
            if (!Hooks.stopDispatch {
                    val (wanted, endpoint) = motion.currentConfiguration()
                    param.setSavedInstanceState(arrayOf(context, loader, wanted, endpoint))
                }) return@run false
            pendingOldHooks.unhookAll()
            // 終了処理で監視を解除するときに、旧世代の状態を再送しない。
            protection?.retire()
            Hooks.retireDeoptSessions()
            motion.close()
            launcherMotion = null
            launcherHost = null
            launcherLoader = null
            DexSymbols.cancelPendingPreparation()
            protection = null
            true
        }

    private fun reloadLauncher(param: HotReloadedParam) {
        val state = requireNotNull(param.savedInstanceState as? Array<*>)
        val context = requireNotNull(state.getOrNull(0) as? Context)
        check(context.packageName == LAUNCHER)
        reconnectAfterDiscovery(param, context, state) { loader ->
            check(HookCompatibility.isCurrentSupported() || DexSymbols.provenTarget(loader)) {
                "Launcher binding proof is unavailable"
            }
            check(installLauncher(context, loader)) {
                "Launcher startup protection is active"
            }
        }
    }

    private fun loadPackage(packageName: String, classLoader: ClassLoader?) {
        val launcher: Boolean = packageName == LAUNCHER
        if (
            (!launcher && packageName != SYSTEM_UI) ||
                !ProcessGuards.isEligibleAppProcess(
                    packageName = packageName,
                    processName = processName,
                    isFirstPackage = true,
                    requireMainProcess = true,
                )
        ) {
            // 対象外の補助プロセス（:screenshot等）は即座にデタッチし、ホットリロード拒否によるDEXリークを防ぐ。
            detach()
            return
        }
        // メーカー名縛りは設けず、対応 SDK とクラス・ライブラリ契約の一致で判定する。
        val canVerifyTargets = Build.VERSION.SDK_INT >= 36
        if (isLegacyPlatform() && launcher) {
            detach()
            return
        }
        if (!HookCompatibility.isCurrentSupported() && !canVerifyTargets && !isLegacyPlatform()) {
            Hooks.log("GalaxyBar: unsupported firmware " + Build.DISPLAY)
            detach()
            return
        }
        val bootstrap = arrayOfNulls<Unhook>(1)
        bootstrap[0] =
            Reflect.findAndHookMethod(
                Application::class.java,
                "attach",
                Context::class.java,
                object : HookCallback() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        val context: Context? = p!!.args!![0] as Context?
                        if (packageName != context!!.getPackageName()) return
                        if (bootstrap[0] != null) bootstrap[0]!!.unhook()
                        HookEntry.initialize(context!!, classLoader)
                    }
                },
            )
    }

    companion object {
        private const val LAUNCHER = "com.sec.android.app.launcher"
        private const val SYSTEM_UI = "com.android.systemui"
        private val main = Handler(Looper.getMainLooper())
        private val clockWatches = WeakHashMap<View, ClockWatch>()
        private val pendingOldHooks = PendingOldHooks(onError = Hooks::log)
        @Volatile private var reconnectState: Array<*>? = null
        private var failedReloadState: Array<*>? = null
        private var systemHost: Context? = null
        private var engine: Engine? = null
        private var legacyNotificationIcons: LegacyNotificationIcons? = null
        private var protection: CrashGuard? = null
        private var initialized: Boolean = false
        private val firstUnlock = FirstUnlockGate()
        private var systemLoader: ClassLoader? = null
        private var launcherMotion: LauncherMotion? = null
        private var launcherHost: Context? = null
        private var launcherLoader: ClassLoader? = null

        @JvmStatic
        private fun initialize(context: Context, loader: ClassLoader?) {
            if (HookEntry.initialized) return
            HookEntry.initialized = true
            firstUnlock.run(context) {
                if (isLegacyPlatform()) {
                    if (canInstallSystemUi(loader)) installPrepared(context, loader)
                    else Hooks.log("GalaxyBar: One UI 7 notification icon contract unavailable")
                    return@run
                }
                val reviewed = HookCompatibility.isCurrentSupported()
                DexSymbols.whenPrepared(context, requireProof = !reviewed, onFailure = { reason ->
                    Hooks.log("GalaxyBar: discovery failed in ${context.packageName}: $reason")
                }) {
                    val supported = if (context.packageName == LAUNCHER) {
                        reviewed || DexSymbols.provenTarget(loader)
                    } else {
                        canInstallSystemUi(loader)
                    }
                    if (supported) installPrepared(context, loader)
                    else Hooks.log("GalaxyBar: target members could not be verified")
                }
            }
        }

        private const val CLOCK = "com.android.systemui.statusbar.policy.QSClockIndicatorView"
        private const val NETWORK_SPEED = "com.android.systemui.statusbar.policy.NetspeedView"
        private const val NOTIFICATION_ICON = "com.android.systemui.statusbar.StatusBarIconView"

        private fun fullSystemUiContract(loader: ClassLoader?) =
            HookCompatibility.isCurrentSupported() || DexSymbols.provenTarget(loader)

        private fun isLegacyPlatform() = Build.VERSION.SDK_INT == 35

        private fun canInstallSystemUi(loader: ClassLoader?) =
            if (isLegacyPlatform()) loader != null && NotificationIconRepair.supports(loader)
            else fullSystemUiContract(loader) || (DexSymbols.provesOwner(loader, CLOCK) &&
                (DexSymbols.provesOwner(loader, NETWORK_SPEED) || DexSymbols.provesOwner(loader, NOTIFICATION_ICON)))

        private fun installPrepared(context: Context, loader: ClassLoader?) {
            if (context.packageName == LAUNCHER) {
                try {
                    installLauncher(context, requireNotNull(loader))
                } catch (error: Throwable) {
                    if (HookEntry.protection != null)
                        HookEntry.protection!!.initializationFailed(error)
                    else CrashGuard.failClosed(context, error)
                    Hooks.log("GalaxyBar: launcher motion unavailable: " + error)
                }
                return
            }
            try {
                installSystemUi(context, requireNotNull(loader))
            } catch (error: Throwable) {
                HookEntry.stopHooks(error)
                if (HookEntry.protection == null) CrashGuard.failClosed(context, error)
            }
        }

        private fun installLauncher(
            context: Context,
            loader: ClassLoader,
        ): Boolean {
            val guard = CrashGuard.open(context, false)
            protection = guard
            if (!guard.allowsHooks()) return false
            Hooks.enableRetirement()
            val motion = Hooks.withDeoptSession(DeoptFeature.LAUNCHER, loader, context) {
                LauncherMotion(context, loader, guard)
            }
            launcherMotion = motion
            launcherHost = context
            launcherLoader = loader
            // 通常起動で設定を取得中の場合は、取得後のフック登録完了まで正常判定を待つ。
            if (!motion.awaitingInitialConfiguration) guard.markStartupHealthy()
            return true
        }

        private fun installSystemUi(context: Context, loader: ClassLoader, root: View? = null): Boolean {
            val guard = CrashGuard.open(context, false)
            protection = guard
            if (!guard.allowsHooks()) return false
            Hooks.enableRetirement()
            systemLoader = loader
            Hooks.withDeoptSession(DeoptFeature.SYSTEM_UI, loader, context) {
                if (isLegacyPlatform()) {
                    legacyNotificationIcons = LegacyNotificationIcons(context, loader, guard)
                        .also(LegacyNotificationIcons::start)
                } else {
                    installHooks(loader)
                    if (root != null) attachRoot(root)
                }
            }
            systemHost = context
            guard.markStartupHealthy()
            return true
        }

        private fun removeSystemUiHooks() {
            pendingOldHooks.unhookAll()
            protection?.retire()
            Hooks.retireDeoptSessions()
            main.removeCallbacksAndMessages(null)
            for ((view, watch) in clockWatches.snapshotPairs()) watch.detach(view)
            clockWatches.clear()
            runCatching { legacyNotificationIcons?.close() }.onFailure(Hooks::log)
            legacyNotificationIcons = null
            runCatching { engine?.closeForHotReload() }.onFailure(Hooks::log)
            engine = null
            disableColors()
            HookRegistry.clear()
            GalaxyBarDexResolvers.cancelPendingPreparation()
            BatteryIconOnly.reset()
            NativeBatteryView.resetObservation()
            DexSymbols.cancelPendingPreparation()
            protection = null
            systemHost = null
            systemLoader = null
        }

        @JvmStatic
        fun stopHooks(error: Throwable?) {
            DexSymbols.cancelPendingPreparation()
            pendingOldHooks.unhookAll()
            Hooks.retireDeoptSessions()
            if (HookEntry.engine != null) {
                try {
                    HookEntry.engine!!.close()
                } catch (ignored: Throwable) {}
                HookEntry.engine = null
            }
            HookEntry.disableColors()
            GalaxyBarDexResolvers.cancelPendingPreparation()
            BatteryIconOnly.reset()
            NativeBatteryView.resetObservation()
            HookRegistry.clear()
            if (HookEntry.protection != null) HookEntry.protection!!.initializationFailed(error)
            Hooks.log(error!!)
        }

        @JvmStatic
        @Throws(Throwable::class)
        private fun installHooks(loader: ClassLoader) {
            BatteryIconOnly.installLegacy(loader)
            BatteryIconOnly.installChargingChip(loader)
            if (fullSystemUiContract(loader) && Build.VERSION.SDK_INT == 37) {
                scheduleSystemUiDexFeatures(loader, DeoptFeature.DEX17) {
                    BatteryIconOnly.installCompose(loader)
                    NativeBatteryView.installObservation(loader)
                }
            }
            val clock = Reflect.findClass(CLOCK, loader)
            check(View::class.java.isAssignableFrom(clock))
            val layout = clock.getDeclaredMethod("onLayout", Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            val attached = clock.getDeclaredMethod("onAttachedToWindow")
            check(layout.returnType == Void.TYPE && attached.returnType == Void.TYPE &&
                !java.lang.reflect.Modifier.isStatic(layout.modifiers) &&
                !java.lang.reflect.Modifier.isStatic(attached.modifiers))
            HookRegistry.lifecycle(
                clock,
                "onLayout",
                object : HookCallback() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        try {
                            val view = p.thisObject as? View ?: return
                            attachRoot(view.rootView)
                        } catch (error: Throwable) {
                            HookEntry.stopHooks(error)
                        }
                    }
                },
            )
            HookEntry.installAttachmentHook(clock)
            Hooks.log("GalaxyBar: QSClockIndicatorView lifecycle hook installed " + Build.DISPLAY)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun enableColors() {
            if (HookRegistry.colorCount() != 0) return
            val loader = checkNotNull(systemLoader)
            if (HookEntry.protection != null) HookEntry.protection!!.arm()
            Hooks.withDeoptSession(DeoptFeature.COLORS, loader, systemHost) {
                installColorHooks(loader)
            }
        }

        private fun installColorHooks(loader: ClassLoader) {
            if (!fullSystemUiContract(loader)) {
                if (ModernTintAdapter.hasBindingContract(loader)) ModernTintAdapter.install(loader)
                if (DexSymbols.provesOwner(loader, NOTIFICATION_ICON)) {
                    NotificationIconTintAdapter.install(loader)
                    NotificationIconRepair.install(loader)
                    NotificationIconRepair.refreshVisible()
                }
                if (DexSymbols.provesOwner(loader, NETWORK_SPEED)) {
                    NetworkSpeedTintAdapter.install(loader)
                }
                return
            }
            ModernTintAdapter.install(loader)
            NotificationIconTintAdapter.install(loader)
            NotificationIconRepair.install(loader)
            NetworkSpeedTintAdapter.install(loader)
            if (Build.VERSION.SDK_INT == 37) {
                scheduleSystemUiDexFeatures(loader, DeoptFeature.DEX17_COLORS) {
                    PrivacySlide.install(loader)
                    ChargingMotion.install(loader)
                }
            }
            BatteryAdapter.install(loader)
            HookRegistry.hook(
                ImageView::class.java,
                "setColorFilter",
                ColorFilter::class.java,
                object : HookCallback() {
                    override fun beforeHookedMethod(p: MethodHookParam) {
                        if (HookEntry.engine != null)
                            p!!.args!![0] =
                                HookEntry.engine!!.standardFilter(
                                    p.thisObject as ImageView?,
                                    p!!.args!![0] as ColorFilter?,
                                )
                    }
                },
            )
            val tintChange: HookCallback =
                object : HookCallback() {
                    override fun afterHookedMethod(p: MethodHookParam) {
                        if (HookEntry.engine != null)
                            HookEntry.engine!!.standardDrawable(p.thisObject as ImageView)
                    }
                }
            HookRegistry.hook(
                ImageView::class.java,
                "setImageTintList",
                ColorStateList::class.java,
                tintChange,
            )
            HookRegistry.hook(
                ImageView::class.java,
                "setImageDrawable",
                Drawable::class.java,
                tintChange,
            )
            NotificationIconRepair.refreshVisible()
            Hooks.log("GalaxyBar: color hooks enabled count=" + HookRegistry.colorCount())
        }

        @JvmStatic
        fun disableColors() {
            Hooks.retireDeoptSession(DeoptFeature.COLORS)
            Hooks.retireDeoptSession(DeoptFeature.DEX17_COLORS)
            val hadHooks: Boolean = HookRegistry.colorCount() != 0
            PrivacySlide.reset()
            ChargingMotion.reset()
            HookRegistry.clearColors()
            NotificationIconRepair.reset()
            NotificationIconTintAdapter.reset()
            ModernTintAdapter.reset()
            NetworkSpeedTintAdapter.reset()
            BatteryAdapter.reset()
            if (HookEntry.protection != null) HookEntry.protection!!.disarm()
            if (hadHooks) Hooks.log("GalaxyBar: color hooks disabled count=0")
        }

        /** Android 17 の一括解析を共有し、常駐フックとカラーの登録は別々に管理する。 */
        private fun scheduleSystemUiDexFeatures(
            loader: ClassLoader,
            feature: DeoptFeature,
            install: () -> Unit,
        ) {
            val register = Hooks.deferredRegistration(feature, loader, install)
            GalaxyBarDexResolvers.prepareSystemUiFeaturesAsync {
                if (systemLoader !== loader || protection?.allowsHooks() != true) return@prepareSystemUiFeaturesAsync
                register(systemHost)
            }
        }

        private fun attachRoot(root: View): Boolean {
            if (root.height <= 0 || root.height >= root.resources.displayMetrics.heightPixels / 4) {
                return false
            }
            if (engine?.isAttached() == false) {
                engine?.close()
                engine = null
            }
            if (!root.isAttachedToWindow) return false
            if (engine == null) engine = Engine(root) { detached ->
                if (engine === detached) engine = null
            }
            engine?.availabilityChanged()
            return true
        }

        private fun installAttachmentHook(clock: Class<*>?) {
            HookRegistry.lifecycle(clock, "onAttachedToWindow", object : HookCallback() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    val view = p.thisObject as? View ?: return
                    if (clockWatches.containsKey(view)) return
                    val watch = ClockWatch(view)
                    clockWatches[view] = watch
                    view.viewTreeObserver.addOnGlobalLayoutListener(watch)
                    view.addOnAttachStateChangeListener(watch)
                    main.post { watch.onGlobalLayout() }
                }
            })
        }

        private class ClockWatch(view: View) : OnGlobalLayoutListener, OnAttachStateChangeListener {
            private val view = WeakReference(view)
            private var detached = false

            override fun onGlobalLayout() {
                val owner = view.get() ?: return
                if (detached) return
                try {
                    if (attachRoot(owner.rootView)) owner.viewTreeObserver.removeOnGlobalLayoutListener(this)
                } catch (error: Throwable) {
                    detach(owner)
                    stopHooks(error)
                }
            }

            override fun onViewAttachedToWindow(view: View) = Unit

            override fun onViewDetachedFromWindow(view: View) {
                detach(view)
            }

            fun detach(view: View) {
                detached = true
                if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnGlobalLayoutListener(this)
                view.removeOnAttachStateChangeListener(this)
                clockWatches.remove(view)
            }
        }
    }
}
