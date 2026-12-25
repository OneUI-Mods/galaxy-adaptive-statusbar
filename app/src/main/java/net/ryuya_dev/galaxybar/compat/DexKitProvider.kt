package net.ryuya_dev.galaxybar.compat

import net.ryuya_dev.galaxybar.BuildConfig
import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.*
import net.ryuya_dev.galaxybar.BackgroundExecutors
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/** モジュールで探索対象を固定し、外部から任意の APK や検索条件を指定できないようにする。 */
class DexKitProvider : ContentProvider() {
    private val worker = BackgroundExecutors.serial("DexKitFirstStartup")
    private val results = ConcurrentHashMap<String, Pair<String, GenerationStore.Result>>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val refreshQueued = AtomicBoolean()
    private val discoveryStarts = java.util.concurrent.atomic.AtomicInteger()

    override fun onCreate(): Boolean {
        // メインスレッドでの PackageManager / ディスク I/O ブロックを避けるため非同期で初期化する。
        requestRefresh()
        return true
    }

    private fun catalog(): JSONObject =
        DexKitProvider::class
            .java
            .classLoader!!
            .getResourceAsStream("oneui-dexkit-profiles.json")!!
            .bufferedReader()
            .use { JSONObject(it.readText()) }

    private fun identity(pkg: String): Pair<String, List<File>>? =
        try {
            val c = context!!
            val info = c.packageManager.getApplicationInfo(pkg, 0)
            val version = c.packageManager.getPackageInfo(pkg, 0)
            val paths = (listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()).map(::File)
            val moduleVersion = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
            val key =
                buildIdentityKey(
                    schema = DexKitConfig.SCHEMA,
                    moduleVersion = moduleVersion,
                    profileHash = DexKitConfig.PROFILE_HASH,
                    sdkInt = Build.VERSION.SDK_INT,
                    fingerprint = Build.FINGERPRINT,
                    packageName = pkg,
                    versionCode = version.longVersionCode,
                    lastUpdateTime = version.lastUpdateTime,
                    apkSpecs = paths.map { "${it.path}:${it.length()}:${it.lastModified()}" },
                )
            key to paths
        } catch (_: Exception) {
            null
        }

    private fun requestRefresh() {
        if (!refreshQueued.compareAndSet(false, true)) return
        worker.execute {
            try {
                refresh()
            } finally {
                refreshQueued.set(false)
            }
        }
    }

    /** 同じ探索バッチだけで共有し、全パッケージの処理後はカタログへの参照を残さない。 */
    private fun refresh() {
        val profiles by lazy(LazyThreadSafetyMode.NONE) { catalog().getJSONArray("profiles") }
        var changed = false
        for (pkg in DexKitConfig.PROFILE_PACKAGES[Build.VERSION.SDK_INT].orEmpty()) {
            val (generation, files) = identity(pkg) ?: continue
            if (results[pkg]?.first == generation || !pending.add(generation)) continue
            try {
                val store = GenerationStore(File(context!!.filesDir, "dexkit-bindings/$pkg"))
                val result = try {
                    store.discover(generation) {
                        discoveryStarts.incrementAndGet()
                        val output = linkedMapOf<String, String?>()
                        var matchedProfile = false
                        for (index in 0 until profiles.length()) {
                            val profile = profiles.getJSONObject(index)
                            if (profile.getString("package") != pkg ||
                                profile.getInt("sdk") != Build.VERSION.SDK_INT
                            ) continue
                            // ベース APK だけを探索し、異なる候補があれば未解決とする。
                            val resolved = DexKitEngine.explore(files.first(), profile)
                            for ((key, value) in resolved) {
                                if (!output.containsKey(key)) output[key] = value
                                else if (output[key] != value) output[key] = null
                            }
                            matchedProfile = true
                        }
                        check(matchedProfile) { "No reviewed Android profile" }
                        output
                    }
                } catch (_: Exception) {
                    GenerationStore.Result("failed")
                }
                if (identity(pkg)?.first != generation) continue
                results[pkg] = generation to result
                changed = true
                runCatching { store.pruneExcept(setOf(generation)) }
                    .onFailure { android.util.Log.w("GalaxyBar", "Failed to prune bindings", it) }
            } finally {
                pending.remove(generation)
            }
        }
        if (changed) context!!.contentResolver.notifyChange(
            Uri.parse("content://${context!!.packageName}.dexkit/ready"), null,
        )
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val uid = Binder.getCallingUid()
        val own = uid == context!!.applicationInfo.uid
        if (method == "status") {
            require(own || uid == 2000 || uid == 0) { "Status caller unavailable" }
            requestRefresh()
            return Bundle().apply {
                putString("state", if (pending.isEmpty()) "idle" else "preparing")
                putInt("completed", results.size)
                putInt("discoveryStarts", discoveryStarts.get())
                for ((pkg, value) in results) {
                    putString(pkg, value.second.state)
                    value.second.bindings["reason"]?.let { putString("$pkg.reason", it) }
                    putInt("$pkg.unresolved", value.second.bindings.values.count { it == null })
                }
            }
        }
        require(
            method in setOf("bindings", "feature_begin", "feature_finish") &&
                arg != null &&
                (own || arg in DexKitConfig.HOSTS),
        ) {
            "Unsupported request"
        }
        require(own || context!!.packageManager.getPackagesForUid(uid).orEmpty().contains(arg)) {
            "Host UID mismatch"
        }
        if (method.startsWith("feature_")) return feature(method, checkNotNull(extras))
        requestRefresh()
        val merged = linkedMapOf<String, String?>()
        var ready = true
        var failure: String? = null
        for (pkg in DexKitConfig.TARGETS) {
            if (pkg !in DexKitConfig.PROFILE_PACKAGES[Build.VERSION.SDK_INT].orEmpty()) continue
            val expected = identity(pkg)
            if (expected == null) {
                if (pkg == arg) ready = false
                continue
            }
            val result = results[pkg]
            if (result == null || result.first != expected.first) {
                ready = false
                continue
            }
            if (pkg == arg && result.second.state != "ready") {
                failure = result.second.bindings["reason"] ?: result.second.state
            }
            val data =
                if (result.second.state == "ready") result.second.bindings
                else DexKitConfig.CLASSES_BY_TARGET[pkg].orEmpty().associate { "C:$it" to null }
            DexRuntimeCache.putList(merged, "$pkg|paths", expected.second.map { it.path })
            for ((key, value) in data) merged["$pkg|$key"] = value
        }
        return Bundle().apply {
            putInt("moduleVersion", BuildConfig.VERSION_CODE)
            putString("state", when {
                failure != null -> "failed"
                ready -> "ready"
                else -> "preparing"
            })
            putBoolean("ready", ready && failure == null)
            if (failure != null) {
                putString("failure", failure)
            } else if (ready) {
                val bytes = GenerationStore.encode(GenerationStore.Result("ready", merged))
                check(bytes.size <= 512 * 1024) { "Binding bundle too large" }
                putByteArray("snapshot", bytes)
            }
        }
    }

    /** 既定の機能と導入済みの対象 APK の組み合わせにだけキャッシュを許可する。 */
    private fun feature(method: String, request: Bundle): Bundle {
        val rule = checkNotNull(request.getString("rule"))
        require(rule.length <= 4096 && DexKitConfig.FEATURE_PREFIXES.any { rule.startsWith(it) }) {
            "Unrecognized feature rule"
        }
        val apk = checkNotNull(request.getString("apk"))
        val sources =
            DexKitConfig.TARGETS.mapNotNull { pkg ->
                identity(pkg)?.let { Triple(pkg, it.first, it.second) }
            }
        val source =
            sources.singleOrNull { (_, _, files) -> files.any { it.path == apk } }
                ?: throw SecurityException("Feature APK is not an installed target")
        val store = GenerationStore(File(context!!.filesDir, "dexkit-features/${source.first}"))
        val generation = source.second + "|feature=" + rule
        return Bundle().apply {
            if (method == "feature_begin") {
                val claim = store.beginExternal(generation)
                claim.token?.let { putString("token", it) }
                val bytes = GenerationStore.encode(claim.result)
                check(bytes.size <= 512 * 1024)
                putByteArray("snapshot", bytes)
            } else {
                val bytes = checkNotNull(request.getByteArray("snapshot"))
                require(bytes.size <= 512 * 1024)
                val saved =
                    store.finishExternal(
                        generation,
                        checkNotNull(request.getString("token")),
                        GenerationStore.decode(bytes),
                    )
                if (saved) {
                    // 同一世代に属する全機能キャッシュを保持し、旧世代ファイルのみ掃除する。
                    val activeFeatureGenerations =
                        DexKitConfig.FEATURE_PREFIXES.mapTo(HashSet()) { "${source.second}|feature=$it" }
                    activeFeatureGenerations.add(generation)
                    store.pruneExcept(activeFeatureGenerations)
                }
                putBoolean("saved", saved)
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int = throw UnsupportedOperationException()

    companion object {
        /** ターゲットパッケージの世代キーを `|` 区切りで組み立てる。 */
        internal fun buildIdentityKey(
            schema: Int,
            moduleVersion: Long,
            profileHash: String,
            sdkInt: Int,
            fingerprint: String,
            packageName: String,
            versionCode: Long,
            lastUpdateTime: Long,
            apkSpecs: List<String>,
        ): String =
            (listOf(
                schema.toString(),
                moduleVersion.toString(),
                profileHash,
                sdkInt.toString(),
                fingerprint,
                packageName,
                versionCode.toString(),
                lastUpdateTime.toString(),
            ) + apkSpecs).joinToString("|")
    }
}
