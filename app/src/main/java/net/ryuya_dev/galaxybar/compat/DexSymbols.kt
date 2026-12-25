package net.ryuya_dev.galaxybar.compat

import net.ryuya_dev.galaxybar.BuildConfig
import net.ryuya_dev.galaxybar.BackgroundExecutors
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.WeakHashMap

/** フックからの参照には APK ごとの検証済みキャッシュだけを使う。 */
object DexSymbols {
    private data class Group(
        val paths: List<String>,
        val bindings: Map<String, String?>,
        val ambiguous: Boolean = false,
    ) {
        val classes =
            bindings.entries
                .filter { it.key.startsWith("C:") && it.value != null }
                .associate { it.value!! to it.key.removePrefix("C:") }
        val invocations =
            bindings.entries
                .filter { it.key.startsWith("M:") }
                .groupBy { entry ->
                    val key = entry.key
                    val params = key.substringAfter('(').removeSuffix(")")
                    key.substringBefore('(') +
                        "#" +
                        if (params.isEmpty()) 0 else params.count { it == ',' } + 1
                }
                .mapValues { (_, entries) -> entries.map { it.value }.distinct() }
        val members =
            buildMap<String, String> {
                for ((key, value) in bindings) {
                    if (value == null || (!key.startsWith("M:") && !key.startsWith("F:"))) continue
                    val owner = key.substring(2).substringBefore('#')
                    val actualOwner = bindings["C:$owner"] ?: owner
                    val legacy = key.substringAfter('#').substringBefore('(')
                    val suffix = if (key.startsWith("M:")) "(" + key.substringAfter('(') else ""
                    val actualKey = key.take(2) + actualOwner + "#" + value + suffix
                    val old = get(actualKey)
                    put(actualKey, if (old != null && old != legacy) "!ambiguous" else legacy)
                }
            }
    }

    private data class Snapshot(val epoch: Long, val groups: List<Group>)

    @Volatile private var snapshot = Snapshot(0, emptyList())
    @Volatile private var prepared = false
    private var reviewedHost = false
    private var failure: String? = null
    private val worker = BackgroundExecutors.serial("GalaxyBarBindings", daemon = true)
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private data class Waiting(
        val requireProof: Boolean,
        val onFailure: (String) -> Unit,
        val action: () -> Unit,
    )
    private val waiting = mutableListOf<Waiting>()
    private var preparation: Preparation? = null

    /** 初期化と終了はホストのメインスレッドで直列化する。 */
    fun whenPrepared(
        context: Context,
        requireProof: Boolean = false,
        onFailure: (String) -> Unit,
        action: () -> Unit,
    ) {
        configure(context)
        when {
            context.packageName !in DexKitConfig.HOSTS || prepared || (!requireProof && reviewedHost) -> action()
            failure != null -> onFailure(checkNotNull(failure))
            else -> waiting += Waiting(requireProof, onFailure, action)
        }
    }

    fun cancelPendingPreparation() {
        preparation?.cancel()
        preparation = null
        waiting.clear()
    }

    /** 記録済みの契約がすべて成立した場合にだけ、未知バージョンの制限を解除する。 */
    fun provenTarget(loader: ClassLoader?): Boolean {
        if (!prepared) return false
        val data = group(loader)?.bindings ?: return false
        return data.isNotEmpty() && data.values.all { it != null }
    }

    fun provesOwner(loader: ClassLoader?, owner: String): Boolean {
        if (!prepared) return false
        val bindings = group(loader)?.bindings ?: return false
        if (bindings["C:$owner"] == null) return false
        val members = bindings.filterKeys { it.startsWith("M:$owner#") || it.startsWith("F:$owner#") }
        return members.isNotEmpty() && members.values.all { it != null }
    }

    private val owners = WeakHashMap<ClassLoader, Pair<Long, Group?>>()

    fun configure(context: Context) {
        if (preparation != null || prepared || failure != null) return
        if (context.packageName != DexKitConfig.MODULE_ID && context.packageName !in DexKitConfig.HOSTS) return
        DexRuntimeCache.configure(context)
        val next = Preparation(context)
        preparation = next
        next.start()
    }

    /** 準備ごとに別のオブジェクトを持ち、旧世代の通知・照会結果は交換前に破棄する。 */
    private class Preparation(private val context: Context) : ContentObserver(null) {
        private val uri = Uri.parse("content://${DexKitConfig.MODULE_ID}.dexkit/ready")
        private val timeout = Runnable { finish(null, "timeout") }
        private val retry = Runnable { query() }
        private var querying = false
        private var changed = false
        private var registered = false
        @Volatile private var cancelled = false

        fun start() {
            main.postDelayed(timeout, 60_000L)
            worker.execute {
                if (cancelled) return@execute
                val initial = mutableListOf<Group>()
                var reviewed = false
                for ((pkg, versions) in DexKitConfig.KNOWN_VERSIONS) {
                    try {
                        val info = context.packageManager.getApplicationInfo(pkg, 0)
                        val version = context.packageManager.getPackageInfo(pkg, 0).longVersionCode
                        if (pkg == context.packageName && version in versions) reviewed = true
                        val bindings =
                            if (version in versions) emptyMap()
                            else DexKitConfig.CLASSES_BY_TARGET[pkg].orEmpty().associate { "C:$it" to null }
                        initial += Group(listOf(info.sourceDir) + info.splitSourceDirs.orEmpty(), bindings)
                    } catch (_: Exception) {
                        // 未導入の対象は検証対象から除外する。
                    }
                }
                if (cancelled) return@execute
                // 初回照会より先に登録し、準備完了通知とのすれ違いを防ぐ。
                registered = runCatching {
                    context.contentResolver.registerContentObserver(uri, false, this)
                }.isSuccess
                main.post {
                    if (preparation !== this) return@post
                    snapshot = Snapshot(snapshot.epoch + 1, initial)
                    reviewedHost = reviewed
                    query()
                    if (reviewed) {
                        val immediate = waiting.filterNot { it.requireProof }
                        waiting.removeAll(immediate)
                        immediate.forEach { if (!cancelled) it.action() }
                    }
                }
            }
        }

        override fun onChange(selfChange: Boolean) {
            main.post { query() }
        }

        private fun query() {
            if (preparation !== this) return
            main.removeCallbacks(retry)
            if (querying) {
                changed = true
                return
            }
            querying = true
            worker.execute {
                if (cancelled) return@execute
                var reason: String? = null
                val groups = try {
                    val result = context.contentResolver.acquireUnstableContentProviderClient(uri)?.use {
                        it.call("bindings", context.packageName, null)
                    }
                    if (result == null || result.getInt("moduleVersion") != BuildConfig.VERSION_CODE) null
                    else {
                        reason = result.getString("failure")
                        if (result.getBoolean("ready")) decodeGroups(checkNotNull(result.getByteArray("snapshot")))
                        else null
                    }
                } catch (_: Exception) {
                    null
                }
                main.post {
                    if (preparation !== this) return@post
                    querying = false
                    when {
                        reason != null || groups != null -> finish(groups, reason)
                        changed -> {
                            changed = false
                            query()
                        }
                        // 提供元のプロセス再起動で通知が失われても、期限内は再接続する。
                        else -> main.postDelayed(retry, 2_000L)
                    }
                }
            }
        }

        private fun finish(groups: List<Group>?, reason: String?) {
            if (preparation !== this) return
            val callbacks = waiting.toList()
            cancelPendingPreparation()
            if (reason != null || groups == null) {
                val message = reason ?: "failed"
                failure = message
                callbacks.forEach { it.onFailure(message) }
                return
            }
            snapshot = Snapshot(snapshot.epoch + 1, groups)
            prepared = true
            callbacks.forEach { it.action() }
        }

        fun cancel() {
            cancelled = true
            main.removeCallbacks(retry)
            main.removeCallbacks(timeout)
            worker.execute {
                if (registered) runCatching { context.contentResolver.unregisterContentObserver(this) }
                    .onFailure { android.util.Log.w("GalaxyBar", "Failed to remove bindings observer", it) }
            }
        }
    }

    private fun decodeGroups(bytes: ByteArray): List<Group> {
        val decoded = GenerationStore.decode(bytes)
        check(decoded.state == "ready")
        return decoded.bindings.entries.groupBy { it.key.substringBefore('|') }.values.map { entries ->
            val values = entries.associate { it.key.substringAfter('|') to it.value }
            val count = checkNotNull(values["paths.count"]).toInt()
            require(count in 1..values.size)
            val paths = List(count) { checkNotNull(values["paths.$it"]) }
            Group(paths, values.filterKeys {
                it.startsWith("C:") || it.startsWith("M:") || it.startsWith("F:")
            })
        }
    }

    private fun group(loader: ClassLoader?): Group? {
        if (loader == null) return null
        val current = snapshot
        synchronized(owners) {
            owners[loader]
                ?.takeIf { it.first == current.epoch }
                ?.let {
                    check(it.second?.ambiguous != true) { "Ambiguous APK classloader" }
                    return it.second
                }
        }
        val text = loader.toString()
        val matches = current.groups.filter { it.paths.any { path -> text.contains(path) } }
        // 別のプラグインの同名クラスや曖昧なローダーを使わない。
        val found =
            if (matches.size > 1) Group(emptyList(), emptyMap(), true) else matches.singleOrNull()
        synchronized(owners) { owners[loader] = current.epoch to found }
        check(found?.ambiguous != true) { "Ambiguous APK classloader" }
        return found
    }

    fun findClass(name: String?, initialize: Boolean, loader: ClassLoader?): Class<*> {
        if (name == null) throw NullPointerException("name")
        if (name.startsWith("[")) {
            var dimensions = 0
            while (name.getOrNull(dimensions) == '[') dimensions++
            if (name.getOrNull(dimensions) == 'L' && name.endsWith(';')) {
                val component =
                    findClass(name.substring(dimensions + 1, name.length - 1), false, loader)
                return java.lang.reflect.Array.newInstance(component, *IntArray(dimensions))
                    .javaClass
            }
        }
        val existing =
            try {
                Class.forName(name, false, loader)
            } catch (_: ClassNotFoundException) {
                null
            }
        val requested = group(loader)
        val source =
            if (requested?.bindings?.containsKey("C:$name") == true) requested
            else existing?.let { group(it.classLoader) } ?: requested
        if (source != null) {
            val key = "C:$name"
            if (source.bindings.containsKey(key)) {
                val actual =
                    source.bindings[key]
                        ?: throw ClassNotFoundException("Unproven updated class: $name")
                val resolved = Class.forName(actual, false, loader)
                // 名前が変わったクラスは別 APK の親ローダーとの衝突を避け、同名の共有依存には通常の委譲を許す。
                if (actual != name && group(resolved.classLoader) !== source) {
                    throw ClassNotFoundException("Updated class belongs to another APK: $name")
                }
                return if (initialize) Class.forName(actual, true, loader) else resolved
            }
        }
        if (existing != null) return if (initialize) Class.forName(name, true, loader) else existing
        val candidates =
            snapshot.groups
                .mapNotNull { candidate ->
                    val actual = candidate.bindings["C:$name"] ?: return@mapNotNull null
                    val type =
                        try {
                            Class.forName(actual, false, loader)
                        } catch (_: ClassNotFoundException) {
                            return@mapNotNull null
                        }
                    if (group(type.classLoader) !== candidate) null else type
                }
                .distinct()
        val type =
            candidates.singleOrNull()
                ?: throw ClassNotFoundException("Missing or ambiguous updated class: $name")
        return if (initialize) Class.forName(type.name, true, loader) else type
    }

    fun findClass(name: String?): Class<*> =
        findClass(name, true, DexSymbols::class.java.classLoader)

    fun findClass(name: String?, loader: ClassLoader?): Class<*> = findClass(name, false, loader)

    fun logicalName(type: Class<*>): String {
        if (!type.isArray) return group(type.classLoader)?.classes?.get(type.name) ?: type.name
        var component = type
        var dimensions = 0
        while (component.isArray) {
            dimensions++
            component = component.componentType!!
        }
        return if (component.isPrimitive) type.name
        else "[".repeat(dimensions) + "L" + logicalName(component) + ";"
    }

    private fun symbolType(type: Class<*>): String =
        if (type.isArray) symbolType(type.componentType!!) + "[]" else logicalName(type)

    private fun methodKey(owner: Class<*>, name: String, params: Array<out Class<*>?>): String =
        "M:${logicalName(owner)}#$name(${params.joinToString(",") { symbolType(it ?: throw NullPointerException("parameter type")) }})"

    private fun methodName(owner: Class<*>, name: String, params: Array<out Class<*>?>): String {
        val data = group(owner.classLoader)?.bindings ?: return name
        val key = methodKey(owner, name, params)
        return if (data.containsKey(key))
            data[key] ?: throw NoSuchMethodException("Unproven updated method: $key")
        else name
    }

    fun declaredMethod(owner: Class<*>, name: String?, vararg params: Class<*>?): Method =
        if (name == null) throw NullPointerException("name")
        else if (params.any { it == null }) owner.getDeclaredMethod(name, *params)
        else owner.getDeclaredMethod(methodName(owner, name, params), *params)

    fun publicMethod(owner: Class<*>, name: String?, vararg params: Class<*>?): Method {
        if (name == null) throw NullPointerException("name")
        if (params.any { it == null }) return owner.getMethod(name, *params)
        val visited = mutableSetOf<Class<*>>()
        val pending = java.util.ArrayDeque<Class<*>>()
        pending.add(owner)
        while (pending.isNotEmpty()) {
            val type = pending.removeFirst()
            if (!visited.add(type)) continue
            val actual = methodName(type, name, params)
            if (actual != name) return owner.getMethod(actual, *params)
            type.superclass?.let(pending::add)
            type.interfaces.forEach(pending::add)
        }
        return owner.getMethod(name, *params)
    }

    private fun fieldName(owner: Class<*>, name: String): String {
        val data = group(owner.classLoader)?.bindings ?: return name
        val key = "F:${logicalName(owner)}#$name"
        return if (data.containsKey(key))
            data[key] ?: throw NoSuchFieldException("Unproven updated field: $key")
        else name
    }

    fun declaredField(owner: Class<*>, name: String?): Field =
        if (name == null) throw NullPointerException("name")
        else owner.getDeclaredField(fieldName(owner, name))

    fun publicField(owner: Class<*>, name: String?): Field {
        if (name == null) throw NullPointerException("name")
        val visited = mutableSetOf<Class<*>>()
        fun translated(type: Class<*>): String? {
            if (!visited.add(type)) return null
            val actual = fieldName(type, name)
            if (actual != name) return actual
            for (contract in type.interfaces) translated(contract)?.let {
                return it
            }
            return type.superclass?.let(::translated)
        }
        translated(owner)?.let {
            return owner.getField(it)
        }
        return owner.getField(name)
    }

    /** 検証済みの名前に変換後、呼び出し元のオーバーロードとボックス化の解決規則を維持する。 */
    fun invocationName(owner: Class<*>, name: String, parameterCount: Int): String {
        var current: Class<*>? = owner
        while (current != null) {
            val group = group(current.classLoader)
            val names = group?.invocations?.get("M:${logicalName(current)}#$name#$parameterCount")
            if (names != null) {
                check(names.size == 1 && names.single() != null) {
                    "Unproven or ambiguous invocation"
                }
                return names.single()!!
            }
            current = current.superclass
        }
        return name
    }

    fun memberName(member: Member): String {
        val data = group(member.declaringClass.classLoader) ?: return member.name
        val prefix = if (member is Method) "M:" else "F:"
        val suffix =
            if (member is Method) "(${member.parameterTypes.joinToString(",") { symbolType(it) }})"
            else ""
        val legacy = data.members[prefix + member.declaringClass.name + "#" + member.name + suffix]
        check(legacy != "!ambiguous") { "Ambiguous updated member" }
        if (legacy != null) return legacy
        val key = prefix + logicalName(member.declaringClass) + "#" + member.name + suffix
        check(!data.bindings.containsKey(key) || data.bindings[key] != null) {
            "Unproven updated member"
        }
        return member.name
    }
}

fun Class<*>.compatibleDeclaredMethod(name: String?, vararg params: Class<*>?): Method =
    DexSymbols.declaredMethod(this, name, *params)

fun Class<*>.compatibleMethod(name: String?, vararg params: Class<*>?): Method =
    DexSymbols.publicMethod(this, name, *params)

fun Class<*>.compatibleDeclaredField(name: String?): Field = DexSymbols.declaredField(this, name)

fun Class<*>.compatibleField(name: String?): Field = DexSymbols.publicField(this, name)

fun ClassLoader.compatibleClass(name: String?): Class<*> = DexSymbols.findClass(name, false, this)

fun Class<*>.compatibleName(): String = DexSymbols.logicalName(this)

fun File.compatibleName(): String = name

fun java.lang.Thread.compatibleName(): String = name

fun java.lang.Package.compatibleName(): String = name

fun Member.compatibleName(): String = DexSymbols.memberName(this)
