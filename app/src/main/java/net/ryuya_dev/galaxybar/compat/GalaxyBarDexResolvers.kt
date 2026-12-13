package net.ryuya_dev.galaxybar.compat

import android.os.Handler
import android.os.Looper
import java.lang.reflect.Modifier
import net.ryuya_dev.galaxybar.BackgroundExecutors
import net.ryuya_dev.galaxybar.hook.Hooks
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType

/**
 * galaxy-adaptive-statusbar の SystemUI 合成クラス・ラムダを機能別に解決する DexKit リゾルバー群。
 * 3 機能をバックグラウンドワーカー上で 1 回の DexKitBridge.create(apk) により一括解析・キャッシュ保存し、
 * SystemUI メインスレッドではインメモリキャッシュの即時参照のみを行う。
 */
internal object GalaxyBarDexResolvers {
    private const val BASE = "com.android.systemui.statusbar."
    internal const val RULE_PRIVACY_SLIDE = "privacy-slide-v1"
    internal const val RULE_CHARGING_MOTION = "charging-motion-v1"
    internal const val RULE_NATIVE_BATTERY_VIEW = "native-battery-view-v2"

    private val worker = BackgroundExecutors.serial("GalaxyBarDexResolve", daemon = true)
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val preparationLock = Any()
    private val pendingCallbacks = mutableListOf<() -> Unit>()
    private var preparing = false
    private var generation = 0L

    /** PrivacySlide 用解決結果。 */
    data class PrivacySlideBindings(
        val commandQueueCallbackClass: String?,
        val isSystemInfoVisibleClass: String?,
        val shouldHomeBeVisibleClass: String?,
        val samsungCombineClass: String?,
    )

    /** ChargingMotion 用解決結果。 */
    data class ChargingMotionBindings(
        val shouldHomeBeVisibleClass: String?,
        val translationXClass: String?,
        val alphaClass: String?,
        val chargingViCleanupClass: String?,
    )

    /** NativeBatteryView 用解決結果。 */
    data class NativeBatteryViewBindings(
        val drawLambdaClass: String?,
        val layoutField: String?,
        val paintField: String?,
        val textField: String?,
        val showBackgroundField: String?,
        val measurePolicyClass: String?,
        val measureMethod: String?,
        val notifyBackgroundMethod: String?,
    )

    /** 3 機能のキャッシュがすべてインメモリに揃っているかを返す。 */
    fun isSystemUiPrepared(): Boolean {
        val apk = DexRuntimeCache.hostApkPath() ?: return false
        return DexRuntimeCache.hasMemoryEntry(apk, RULE_NATIVE_BATTERY_VIEW) &&
            DexRuntimeCache.hasMemoryEntry(apk, RULE_PRIVACY_SLIDE) &&
            DexRuntimeCache.hasMemoryEntry(apk, RULE_CHARGING_MOTION)
    }

    /** ホットリロード・フック停止時に進行中のバックグラウンド完了通知を破棄する。 */
    fun cancelPendingPreparation() {
        synchronized(preparationLock) {
            generation++
            pendingCallbacks.clear()
        }
    }

    /**
     * SystemUI 向け 3 機能の解決結果をバックグラウンドで一括準備する。
     * 既にインメモリキャッシュ済みの場合は即座に onReady を実行する。
     */
    fun prepareSystemUiFeaturesAsync(onReady: () -> Unit) {
        val apk = DexRuntimeCache.hostApkPath()
        if (apk == null) {
            onReady()
            return
        }
        if (isSystemUiPrepared()) {
            onReady()
            return
        }
        val currentGeneration: Long
        var shouldLaunch = false
        synchronized(preparationLock) {
            if (isSystemUiPrepared()) {
                onReady()
                return
            }
            pendingCallbacks += onReady
            currentGeneration = generation
            if (!preparing) {
                preparing = true
                shouldLaunch = true
            }
        }
        if (!shouldLaunch) return
        worker.execute {
            try {
                runCatching {
                    DexRuntimeCache.queryBatch(
                        apk,
                        linkedMapOf(
                            RULE_NATIVE_BATTERY_VIEW to ::scanNativeBatteryView,
                            RULE_PRIVACY_SLIDE to ::scanPrivacySlide,
                            RULE_CHARGING_MOTION to ::scanChargingMotion,
                        ),
                    )
                }.onFailure { error ->
                    Hooks.log("GalaxyBar: systemui batch DexKit unavailable: ${error.javaClass.simpleName}")
                }
            } finally {
                val callbacks = synchronized(preparationLock) {
                    preparing = false
                    if (generation != currentGeneration) {
                        emptyList()
                    } else {
                        pendingCallbacks.toList().also { pendingCallbacks.clear() }
                    }
                }
                if (callbacks.isNotEmpty()) {
                    main.post {
                        val valid = synchronized(preparationLock) { generation == currentGeneration }
                        if (!valid) return@post
                        callbacks.forEach { callback ->
                            runCatching(callback).onFailure { error ->
                                Hooks.log("GalaxyBar: deferred feature install failed: $error")
                            }
                        }
                    }
                }
            }
        }
    }

    /** メインスレッド安全なノンブロッキング取得（PrivacySlide）。 */
    fun peekPrivacySlide(): PrivacySlideBindings? {
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        val map = DexRuntimeCache.peek(apk, RULE_PRIVACY_SLIDE) ?: return null
        return toPrivacySlideBindings(map)
    }

    /** メインスレッド安全なノンブロッキング取得（ChargingMotion）。 */
    fun peekChargingMotion(): ChargingMotionBindings? {
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        val map = DexRuntimeCache.peek(apk, RULE_CHARGING_MOTION) ?: return null
        return toChargingMotionBindings(map)
    }

    /** メインスレッド安全なノンブロッキング取得（NativeBatteryView）。 */
    fun peekNativeBatteryView(): NativeBatteryViewBindings? {
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        val map = DexRuntimeCache.peek(apk, RULE_NATIVE_BATTERY_VIEW) ?: return null
        return toNativeBatteryViewBindings(map)
    }

    /** 機能: privacy-slide-v1（メインスレッドでは同期スキャンせずキャッシュのみ参照）。 */
    fun resolvePrivacySlide(): PrivacySlideBindings? {
        peekPrivacySlide()?.let { return it }
        if (isMainThread()) return null
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        val map = runCatching {
            DexRuntimeCache.query(apk, RULE_PRIVACY_SLIDE, ::scanPrivacySlide)
        }.onFailure {
            Hooks.log("GalaxyBar: privacy-slide-v1 DexKit unavailable: ${it.javaClass.simpleName}")
        }.getOrNull() ?: return null
        return toPrivacySlideBindings(map)
    }

    /** 機能: charging-motion-v1（メインスレッドでは同期スキャンせずキャッシュのみ参照）。 */
    fun resolveChargingMotion(): ChargingMotionBindings? {
        peekChargingMotion()?.let { return it }
        if (isMainThread()) return null
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        val map = runCatching {
            DexRuntimeCache.query(apk, RULE_CHARGING_MOTION, ::scanChargingMotion)
        }.onFailure {
            Hooks.log("GalaxyBar: charging-motion-v1 DexKit unavailable: ${it.javaClass.simpleName}")
        }.getOrNull() ?: return null
        return toChargingMotionBindings(map)
    }

    /** 機能: native-battery-view-v2（メインスレッドでは同期スキャンせずキャッシュのみ参照）。 */
    fun resolveNativeBatteryView(): NativeBatteryViewBindings? {
        peekNativeBatteryView()?.let { return it }
        if (isMainThread()) return null
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        val map = runCatching {
            DexRuntimeCache.query(apk, RULE_NATIVE_BATTERY_VIEW, ::scanNativeBatteryView)
        }.onFailure {
            Hooks.log("GalaxyBar: native-battery-view-v2 DexKit unavailable: ${it.javaClass.simpleName}")
        }.getOrNull() ?: return null
        return toNativeBatteryViewBindings(map)
    }

    private fun isMainThread(): Boolean = runCatching {
        Looper.myLooper() == Looper.getMainLooper()
    }.getOrDefault(false)

    private fun toPrivacySlideBindings(map: Map<String, String?>): PrivacySlideBindings =
        PrivacySlideBindings(
            commandQueueCallbackClass = map["commandQueue"],
            isSystemInfoVisibleClass = map["isSystemInfoVisible"],
            shouldHomeBeVisibleClass = map["shouldBeVisible"],
            samsungCombineClass = map["samsungCombine"],
        )

    private fun toChargingMotionBindings(map: Map<String, String?>): ChargingMotionBindings =
        ChargingMotionBindings(
            shouldHomeBeVisibleClass = map["shouldBeVisible"],
            translationXClass = map["translationX"],
            alphaClass = map["alpha"],
            chargingViCleanupClass = map["chargingVi"],
        )

    private fun toNativeBatteryViewBindings(map: Map<String, String?>): NativeBatteryViewBindings =
        NativeBatteryViewBindings(
            drawLambdaClass = map["drawLambda"],
            layoutField = map["layoutField"],
            paintField = map["paintField"],
            textField = map["textField"],
            showBackgroundField = map["showBackgroundField"],
            measurePolicyClass = map["measurePolicyClass"],
            measureMethod = map["measureMethod"],
            notifyBackgroundMethod = map["notifyBackgroundMethod"],
        )

    private fun scanPrivacySlide(bridge: DexKitBridge): Map<String, String?> {
        val out = linkedMapOf<String, String?>()

        out["commandQueue"] = bridge.findClass {
            searchPackages("com.android.systemui.statusbar.data.repository")
            matcher {
                className("${BASE}data.repository.StatusBarModePerDisplayRepositoryImpl\$", StringMatchType.StartsWith)
                methods { add { name = "onSystemBarAttributesChanged"; paramCount = 8 } }
            }
        }.singleOrNull()?.name

        out["isSystemInfoVisible"] = bridge.findClass {
            searchPackages("com.android.systemui.statusbar.pipeline.shared.ui.viewmodel")
            matcher {
                className("${BASE}pipeline.shared.ui.viewmodel.HomeStatusBarViewModelImpl\$", StringMatchType.StartsWith)
                superClass = "kotlin.coroutines.jvm.internal.SuspendLambda"
                fields {
                    add { type = "${BASE}pipeline.shared.domain.model.StatusBarDisableFlagsVisibilityModel" }
                    add { type = "boolean" }
                }
                methods { add { name = "invoke"; paramCount = 3 } }
            }
        }.singleOrNull()?.name

        out["shouldBeVisible"] = findShouldHomeBeVisible(bridge)

        out["samsungCombine"] = bridge.findClass {
            searchPackages("com.android.systemui.statusbar.pipeline.shared.domain.interactor")
            matcher {
                className("${BASE}pipeline.shared.domain.interactor.SamsungHomeStatusBarInteractor\$", StringMatchType.StartsWith)
                superClass = "kotlin.coroutines.jvm.internal.SuspendLambda"
                fields {
                    add { type = "kotlinx.coroutines.flow.FlowCollector" }
                    add { name = "L\$4"; type = "java.lang.Object" }
                    add { name = "I\$0"; type = "int" }
                }
                methods { add { name = "invoke"; paramCount = 3 } }
            }
        }.singleOrNull()?.name

        Hooks.log("GalaxyBar: privacy-slide-v1 DexKit resolved ${out.values.count { it != null }}/${out.size}")
        return out
    }

    private fun scanChargingMotion(bridge: DexKitBridge): Map<String, String?> {
        val out = linkedMapOf<String, String?>()

        out["shouldBeVisible"] = findShouldHomeBeVisible(bridge)

        out["translationX"] = bridge.findClass {
            searchPackages("com.android.systemui.statusbar.events")
            matcher {
                className("${BASE}events.SamsungBatteryStatusChip\$", StringMatchType.StartsWith)
                fields {
                    add { name = "\$targetTranslation"; type = "float" }
                    add { type = "android.view.View" }
                    add { type = "androidx.core.animation.ValueAnimator" }
                }
                methods { add { name = "onAnimationUpdate"; paramTypes("androidx.core.animation.Animator") } }
            }
        }.singleOrNull()?.name

        out["alpha"] = bridge.findClass {
            searchPackages("com.android.systemui.statusbar.events")
            matcher {
                className("${BASE}events.SamsungBatteryStatusChip\$", StringMatchType.StartsWith)
                fields {
                    add { name = "\$isIn"; type = "boolean" }
                    add { name = "this\$0"; type = "${BASE}events.SamsungBatteryStatusChip" }
                    add { type = "androidx.core.animation.ValueAnimator" }
                }
                methods { add { name = "onAnimationUpdate"; paramTypes("androidx.core.animation.Animator") } }
            }
        }.singleOrNull()?.name

        out["chargingVi"] = bridge.findClass {
            searchPackages("com.android.systemui.statusbar.pipeline.shared.ui.composable")
            matcher {
                className("${BASE}pipeline.shared.ui.composable.ChargingVIKt\$", StringMatchType.StartsWith)
                superClass = "kotlin.coroutines.jvm.internal.SuspendLambda"
                fields {
                    add { name = "\$chipView\$delegate" }
                    add { name = "\$shouldHideStatusBarForChargingVI\$delegate" }
                }
                methods { add { name = "invokeSuspend"; paramTypes("java.lang.Object") } }
            }
        }.singleOrNull()?.name

        Hooks.log("GalaxyBar: charging-motion-v1 DexKit resolved ${out.values.count { it != null }}/${out.size}")
        return out
    }

    private fun scanNativeBatteryView(bridge: DexKitBridge): Map<String, String?> {
        val out = linkedMapOf<String, String?>()
        val draw = bridge.findClass {
            searchPackages("com.android.systemui.battery.view")
            matcher {
                className("com.android.systemui.battery.view.SamsungBatteryComposeViewKt\$", StringMatchType.StartsWith)
                fields {
                    add { type = "com.android.systemui.battery.BatteryLayoutState" }
                    add { type = "android.graphics.Paint" }
                    add { type = "java.lang.String" }
                }
                methods { add { name = "invoke"; paramCount = 1 } }
            }
        }.singleOrNull()
        out["drawLambda"] = draw?.name
        out["layoutField"] = draw?.fields?.singleOrNull {
            it.typeName == "com.android.systemui.battery.BatteryLayoutState"
        }?.name
        out["paintField"] = draw?.fields?.singleOrNull {
            it.typeName == "android.graphics.Paint"
        }?.name
        out["textField"] = draw?.fields?.singleOrNull {
            it.typeName == "java.lang.String"
        }?.name
        out["showBackgroundField"] = draw?.fields?.singleOrNull {
            it.typeName == "boolean" && !Modifier.isStatic(it.modifiers)
        }?.name
        val measure = bridge.findClass {
            matcher { className = "com.android.systemui.battery.SamsungBatteryMeasurePolicy" }
        }.singleOrNull()
        out["measurePolicyClass"] = measure?.name
        out["measureMethod"] = measure?.methods?.singleOrNull {
            it.paramCount == 3 && it.paramTypeNames == listOf(
                "androidx.compose.ui.layout.MeasureScope", "java.util.List", "long",
            ) && it.returnTypeName == "androidx.compose.ui.layout.MeasureResult"
        }?.name
        val controller = "com.android.systemui.battery.BatteryConfigurationControllerImpl"
        out["notifyBackgroundMethod"] = bridge.findClass {
            matcher { className = controller }
        }.singleOrNull()?.methods?.singleOrNull {
            Modifier.isStatic(it.modifiers) && it.returnTypeName == "void" &&
                it.paramTypeNames == listOf(controller, "boolean")
        }?.name
        Hooks.log("GalaxyBar: native-battery-view-v2 DexKit resolved ${out.values.count { it != null }}/${out.size}")
        return out
    }

    private fun findShouldHomeBeVisible(bridge: DexKitBridge): String? =
        bridge.findClass {
            searchPackages("com.android.systemui.statusbar.pipeline.shared.ui.viewmodel")
            matcher {
                className("${BASE}pipeline.shared.ui.viewmodel.HomeStatusBarViewModelImpl\$", StringMatchType.StartsWith)
                superClass = "kotlin.coroutines.jvm.internal.SuspendLambda"
                fields {
                    add { type = "${BASE}events.shared.model.SystemEventAnimationState" }
                }
                methods { add { name = "invoke"; paramCount = 6 } }
            }
        }.singleOrNull()?.name
}
