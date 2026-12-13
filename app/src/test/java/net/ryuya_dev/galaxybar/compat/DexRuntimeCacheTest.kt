package net.ryuya_dev.galaxybar.compat

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** DexRuntimeCache のバッチ共有ブリッジ・インメモリキャッシュ・identity キー区切りを検証するテスト。 */
class DexRuntimeCacheTest {
    @Before
    fun setUp() {
        DexRuntimeCache.clearMemoryCache()
    }

    @After
    fun tearDown() {
        DexRuntimeCache.clearMemoryCache()
    }

    @Test
    fun nativeBatteryProviderAcceptsOnlyCurrentRule() {
        val rule = GalaxyBarDexResolvers.RULE_NATIVE_BATTERY_VIEW
        assertEquals("native-battery-view-v2", rule)
        assertTrue(rule in DexKitConfig.FEATURE_PREFIXES)
        assertTrue(DexKitConfig.FEATURE_PREFIXES.none { "native-battery-view-v1".startsWith(it) })
    }

    @Test
    fun batchQueryOpensSingleBridgeForThreeCacheMissesAndUsesMemoryCacheAfterward() {
        val apk = "/system_ext/priv-app/SystemUI/SystemUI.apk"
        val bridgeOpens = AtomicInteger()
        val beginCalls = AtomicInteger()
        val finishCalls = AtomicInteger()
        val saved = linkedMapOf<String, GenerationStore.Result>()

        val tasks = linkedMapOf<String, (String) -> Map<String, String?>>(
            GalaxyBarDexResolvers.RULE_NATIVE_BATTERY_VIEW to { mapOf("drawLambda" to "BatteryDraw") },
            GalaxyBarDexResolvers.RULE_PRIVACY_SLIDE to { mapOf("commandQueue" to "PrivacyQueue") },
            GalaxyBarDexResolvers.RULE_CHARGING_MOTION to { mapOf("translationX" to "ChargeTx") },
        )

        val first = DexRuntimeCache.resolveBatchWithAdapter(
            apk = apk,
            tasks = tasks,
            begin = { rule ->
                beginCalls.incrementAndGet()
                GenerationStore.ExternalClaim(GenerationStore.Result("interrupted"), "token-$rule")
            },
            finish = { rule, _, result ->
                finishCalls.incrementAndGet()
                saved[rule] = result
                true
            },
            withBridge = { block ->
                bridgeOpens.incrementAndGet()
                block("fake-bridge")
            },
        )

        // 3 機能がすべてキャッシュミスでも DexKitBridge は 1 回しか開かれない。
        assertEquals(1, bridgeOpens.get())
        assertEquals(3, beginCalls.get())
        assertEquals(3, finishCalls.get())
        assertEquals("BatteryDraw", first[GalaxyBarDexResolvers.RULE_NATIVE_BATTERY_VIEW]?.bindings?.get("drawLambda"))
        assertEquals("PrivacyQueue", first[GalaxyBarDexResolvers.RULE_PRIVACY_SLIDE]?.bindings?.get("commandQueue"))
        assertEquals("ChargeTx", first[GalaxyBarDexResolvers.RULE_CHARGING_MOTION]?.bindings?.get("translationX"))

        // インメモリキャッシュから直接参照でき、2 回目は IPC もブリッジ生成も 0 回になる。
        assertEquals("BatteryDraw", DexRuntimeCache.peek(apk, GalaxyBarDexResolvers.RULE_NATIVE_BATTERY_VIEW)?.get("drawLambda"))
        val second = DexRuntimeCache.resolveBatchWithAdapter(
            apk = apk,
            tasks = tasks,
            begin = { error("インメモリヒット時は Provider を呼ばない") },
            finish = { _, _, _ -> error("インメモリヒット時は保存しない") },
            withBridge = { error("インメモリヒット時はブリッジを開かない") },
        )
        assertEquals(first, second)
    }

    @Test
    fun batchQueryOpensZeroBridgesWhenProviderHasCachedResults() {
        val apk = "/system_ext/priv-app/SystemUI/SystemUI.apk"
        val bridgeOpens = AtomicInteger()
        val tasks = linkedMapOf<String, (String) -> Map<String, String?>>(
            GalaxyBarDexResolvers.RULE_PRIVACY_SLIDE to { error("キャッシュヒット時は探索しない") },
        )

        val result = DexRuntimeCache.resolveBatchWithAdapter(
            apk = apk,
            tasks = tasks,
            begin = {
                GenerationStore.ExternalClaim(
                    GenerationStore.Result("ready", mapOf("commandQueue" to "CachedQueue")),
                    null,
                )
            },
            finish = { _, _, _ -> error("キャッシュヒット時は保存しない") },
            withBridge = { bridgeOpens.incrementAndGet() },
        )

        assertEquals(0, bridgeOpens.get())
        assertEquals("CachedQueue", result[GalaxyBarDexResolvers.RULE_PRIVACY_SLIDE]?.bindings?.get("commandQueue"))
        assertNotNull(DexRuntimeCache.peek(apk, GalaxyBarDexResolvers.RULE_PRIVACY_SLIDE))
    }

    @Test
    fun identityKeyIncludesPipeDelimiterBeforeApkPaths() {
        val key = DexKitProvider.buildIdentityKey(
            schema = 3,
            moduleVersion = 93L,
            profileHash = "abc",
            sdkInt = 37,
            fingerprint = "fp",
            packageName = "com.android.systemui",
            versionCode = 37L,
            lastUpdateTime = 1700000000000L,
            apkSpecs = listOf("/system/SystemUI.apk:100:200", "/system/split.apk:50:200"),
        )
        assertTrue(key.contains("|1700000000000|/system/SystemUI.apk:100:200|/system/split.apk:50:200"))
    }
}
