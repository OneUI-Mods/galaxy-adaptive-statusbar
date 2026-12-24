package net.ryuya_dev.galaxybar.compat

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * 機能別 DexKit 解析結果のキャッシュ（インメモリ＋Provider 永続）。
 * インメモリまたは永続キャッシュヒット時は libdexkit.so をロードしない。
 * キャッシュミス時は複数機能を 1 回の DexKitBridge 生成でまとめて解析する。
 */
object DexRuntimeCache {
    @Volatile private var hostContext: Context? = null
    @Volatile private var moduleInfo: ApplicationInfo? = null
    @Volatile private var nativeLoaded = false

    // 同一プロセス内の再参照・ホットリロードで Binder IPC と再スキャンを省くインメモリキャッシュ
    private val memoryCache = ConcurrentHashMap<String, GenerationStore.Result>()

    fun configureModule(info: ApplicationInfo) {
        moduleInfo = info
    }

    fun configure(context: Context) {
        hostContext = context
    }

    /** ホストプロセスの APK パスを返す。 */
    fun hostApkPath(): String? = hostContext?.applicationInfo?.sourceDir

    /** インメモリキャッシュから解決済みバインディングのみを非同期ブロックなしで取得する。 */
    fun peek(apk: String, rule: String): Map<String, String?>? {
        val cached = memoryCache[cacheKey(apk, rule)] ?: return null
        return cached.bindings.takeIf { cached.state == "ready" }
    }

    /** インメモリキャッシュに指定ルールの結果が読み込まれているかを返す。 */
    fun hasMemoryEntry(apk: String, rule: String): Boolean =
        memoryCache.containsKey(cacheKey(apk, rule))

    /** テストやリセット時にインメモリキャッシュを初期化する。 */
    internal fun clearMemoryCache() {
        memoryCache.clear()
    }

    private fun cacheKey(apk: String, rule: String): String = "$apk|$rule"

    @Synchronized
    private fun loadNative() {
        if (nativeLoaded) return
        val info = moduleInfo
        if (info == null) {
            System.loadLibrary("dexkit")
        } else {
            val extracted = File(info.nativeLibraryDir, "libdexkit.so")
            if (extracted.isFile) {
                System.load(extracted.absolutePath)
            } else {
                val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
                val entry = ZipFile(info.sourceDir).use { zip ->
                    abis.map { "lib/$it/libdexkit.so" }.firstOrNull { name ->
                        zip.getEntry(name)?.method == ZipEntry.STORED
                    }
                }
                if (entry != null) System.load("${info.sourceDir}!/$entry")
                else System.loadLibrary("dexkit")
            }
        }
        nativeLoaded = true
    }

    /** モジュール更新時の道連れ終了を避けるため unstable client 経由で Provider を呼び出す。 */
    private fun callProvider(context: Context, uri: Uri, method: String, extras: Bundle): Bundle? =
        context.contentResolver.acquireUnstableContentProviderClient(uri)?.use { client ->
            client.call(method, context.packageName, extras)
        }

    /** 単一機能のキャッシュ取得・解析（内部ではバッチ経路を利用する）。 */
    fun query(
        apk: String,
        rule: String,
        block: (DexKitBridge) -> Map<String, String?>,
    ): Map<String, String?> {
        val results = queryBatch(apk, linkedMapOf(rule to block))
        val result = results[rule] ?: GenerationStore.Result("failed")
        check(result.state == "ready") { "Discovery unavailable for this version: ${result.state}" }
        return result.bindings
    }

    /**
     * 複数機能の解析結果をまとめて取得する。
     * キャッシュミスした機能群がある場合のみ DexKitBridge.create(apk) を 1 回だけ生成して共有する。
     */
    fun queryBatch(
        apk: String,
        tasks: Map<String, (DexKitBridge) -> Map<String, String?>>,
    ): Map<String, GenerationStore.Result> {
        val context = checkNotNull(hostContext) { "Discovery cache not configured" }
        val uri = Uri.parse("content://${DexKitConfig.MODULE_ID}.dexkit/ready")
        return resolveBatchWithAdapter(
            apk = apk,
            tasks = tasks,
            begin = { rule ->
                val request = Bundle().apply {
                    putString("apk", apk)
                    putString("rule", rule)
                }
                val start = checkNotNull(callProvider(context, uri, "feature_begin", request)) {
                    "Discovery provider unavailable"
                }
                val token = start.getString("token")
                val result = GenerationStore.decode(checkNotNull(start.getByteArray("snapshot")))
                GenerationStore.ExternalClaim(result, token)
            },
            finish = { rule, token, explored ->
                val bytes = GenerationStore.encode(explored)
                check(bytes.size <= 512 * 1024) { "Feature result too large" }
                val request = Bundle().apply {
                    putString("apk", apk)
                    putString("rule", rule)
                    putString("token", token)
                    putByteArray("snapshot", bytes)
                }
                val saved = callProvider(context, uri, "feature_finish", request)
                saved?.getBoolean("saved") == true
            },
            withBridge = { block ->
                loadNative()
                DexKitBridge.create(apk).use { bridge ->
                    bridge.setThreadNum(2)
                    block(bridge)
                }
            },
        )
    }

    /**
     * バッチ解決の中核ロジック。
     * ユニットテストから Provider 呼び出しと DexKitBridge 生成を差し替えて検証できる。
     */
    internal fun <B> resolveBatchWithAdapter(
        apk: String,
        tasks: Map<String, (B) -> Map<String, String?>>,
        begin: (String) -> GenerationStore.ExternalClaim,
        finish: (String, String, GenerationStore.Result) -> Boolean,
        withBridge: ((B) -> Unit) -> Unit,
    ): Map<String, GenerationStore.Result> {
        val output = linkedMapOf<String, GenerationStore.Result>()
        val pendingClaims = linkedMapOf<String, String>()

        for (rule in tasks.keys) {
            val memKey = cacheKey(apk, rule)
            val cached = memoryCache[memKey]
            if (cached != null) {
                output[rule] = cached
                continue
            }
            val claim = runCatching { begin(rule) }.getOrNull()
            if (claim == null) {
                output[rule] = GenerationStore.Result("failed")
                continue
            }
            if (claim.token == null) {
                // 中断や一時的な読み込み失敗は次回もプロバイダーに問い合わせる。
                if (claim.result.state != "interrupted" && claim.result.state != "native-unavailable") {
                    memoryCache[memKey] = claim.result
                }
                output[rule] = claim.result
            } else {
                pendingClaims[rule] = claim.token
            }
        }

        if (pendingClaims.isEmpty()) return output

        val exploredResults = linkedMapOf<String, GenerationStore.Result>()
        try {
            withBridge { bridge ->
                for ((rule, _) in pendingClaims) {
                    val task = tasks[rule] ?: continue
                    val explored =
                        try {
                            GenerationStore.Result("ready", task(bridge))
                        } catch (_: Exception) {
                            GenerationStore.Result("failed")
                        } catch (_: LinkageError) {
                            GenerationStore.Result("native-unavailable")
                        }
                    exploredResults[rule] = explored
                }
            }
        } catch (_: LinkageError) {
            for (rule in pendingClaims.keys) {
                exploredResults.putIfAbsent(rule, GenerationStore.Result("native-unavailable"))
            }
        } catch (_: Exception) {
            for (rule in pendingClaims.keys) {
                exploredResults.putIfAbsent(rule, GenerationStore.Result("failed"))
            }
        }

        for ((rule, token) in pendingClaims) {
            val explored = exploredResults[rule] ?: GenerationStore.Result("failed")
            if (explored.state != "native-unavailable") {
                memoryCache[cacheKey(apk, rule)] = explored
            }
            // 一時的な失敗でも、プロバイダー側のクレームを解放する。
            runCatching { finish(rule, token, explored) }
            output[rule] = explored
        }

        return output
    }

    fun list(values: Map<String, String?>, key: String): List<String> =
        (0 until (values["$key.count"]?.toInt() ?: 0)).map { checkNotNull(values["$key.$it"]) }

    fun putList(values: MutableMap<String, String?>, key: String, list: List<String>) {
        values["$key.count"] = list.size.toString()
        list.forEachIndexed { index, value -> values["$key.$index"] = value }
    }
}
