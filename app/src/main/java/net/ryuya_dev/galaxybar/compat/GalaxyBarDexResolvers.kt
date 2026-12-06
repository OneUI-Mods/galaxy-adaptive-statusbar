package net.ryuya_dev.galaxybar.compat

import net.ryuya_dev.galaxybar.hook.Hooks
import org.luckypray.dexkit.query.enums.StringMatchType

/**
 * galaxy-adaptive-statusbar の SystemUI 合成クラス・ラムダを機能別に解決する DexKit リゾルバー群。
 * 各機能ごとに独立した DexRuntimeCache エントリへ永続キャッシュされる。
 */
internal object GalaxyBarDexResolvers {
    private const val BASE = "com.android.systemui.statusbar."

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
    )

    /** 機能: privacy-slide-v1 */
    fun resolvePrivacySlide(): PrivacySlideBindings? {
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        val map = runCatching {
            DexRuntimeCache.query(apk, "privacy-slide-v1") { bridge ->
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
                out
            }
        }.onFailure {
            Hooks.log("GalaxyBar: privacy-slide-v1 DexKit unavailable: ${it.javaClass.simpleName}")
        }.getOrNull() ?: return null

        return PrivacySlideBindings(
            commandQueueCallbackClass = map["commandQueue"],
            isSystemInfoVisibleClass = map["isSystemInfoVisible"],
            shouldHomeBeVisibleClass = map["shouldBeVisible"],
            samsungCombineClass = map["samsungCombine"],
        )
    }

    /** 機能: charging-motion-v1 */
    fun resolveChargingMotion(): ChargingMotionBindings? {
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        val map = runCatching {
            DexRuntimeCache.query(apk, "charging-motion-v1") { bridge ->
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
                out
            }
        }.onFailure {
            Hooks.log("GalaxyBar: charging-motion-v1 DexKit unavailable: ${it.javaClass.simpleName}")
        }.getOrNull() ?: return null

        return ChargingMotionBindings(
            shouldHomeBeVisibleClass = map["shouldBeVisible"],
            translationXClass = map["translationX"],
            alphaClass = map["alpha"],
            chargingViCleanupClass = map["chargingVi"],
        )
    }

    /** 機能: native-battery-view-v1 */
    fun resolveNativeBatteryView(): NativeBatteryViewBindings? {
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        val map = runCatching {
            DexRuntimeCache.query(apk, "native-battery-view-v1") { bridge ->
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
                Hooks.log("GalaxyBar: native-battery-view-v1 DexKit resolved ${out.values.count { it != null }}/${out.size}")
                out
            }
        }.onFailure {
            Hooks.log("GalaxyBar: native-battery-view-v1 DexKit unavailable: ${it.javaClass.simpleName}")
        }.getOrNull() ?: return null

        return NativeBatteryViewBindings(
            drawLambdaClass = map["drawLambda"],
            layoutField = map["layoutField"],
            paintField = map["paintField"],
            textField = map["textField"],
        )
    }

    private fun findShouldHomeBeVisible(bridge: org.luckypray.dexkit.DexKitBridge): String? =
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
