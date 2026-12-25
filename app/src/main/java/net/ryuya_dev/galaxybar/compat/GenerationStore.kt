package net.ryuya_dev.galaxybar.compat

import java.io.*
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 世代ごとの探索結果を永続化するストア。
 * 中断 ("interrupted") は上限回数まで自動リトライ回復し、上限到達後はクラッシュループ防止のため停止する。
 */
class GenerationStore(
    private val directory: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val staleClaimTimeoutMs: Long = DEFAULT_STALE_CLAIM_TIMEOUT_MS,
) {
    data class Result(val state: String, val bindings: Map<String, String?> = emptyMap())

    fun readExisting(generation: String): Result? {
        val file = File(directory, digest(generation) + ".bin")
        return if (file.exists()) read(file) else null
    }

    private fun <T> locked(generation: String, block: (File) -> T): T {
        // 別プロセスが先にディレクトリを作成した場合も mkdirs は false を返す。
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) {
            "Cache directory unavailable"
        }
        val key = digest(generation)
        return synchronized(
            locks.computeIfAbsent(File(directory, "$key.bin").absolutePath) { Any() },
        ) {
            FileChannel.open(
                    File(directory, "$key.lock").toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                )
                .use { channel ->
                    channel.lock().use { block(File(directory, "$key.bin")) }
                }
        }
    }

    /** 旧版が保存した一時的な読み込み失敗は、初回の探索としてやり直す。 */
    private fun readForAttempt(file: File): Result? =
        if (file.exists()) read(file).takeUnless { it.state == "native-unavailable" } else null

    /** ネイティブライブラリの読み込み失敗時は、今回のクレームだけを取り消す。 */
    private fun finishAttempt(file: File, result: Result) {
        if (result.state == "native-unavailable") Files.deleteIfExists(file.toPath())
        else write(file, result)
    }

    fun readOrExplore(generation: String, explore: () -> Map<String, String?>): Result =
        locked(generation) { file ->
            var nextAttempt = 1
            readForAttempt(file)?.let { existing ->
                if (existing.state != "interrupted") return@locked existing
                val attempts = existing.bindings[KEY_ATTEMPTS]?.toIntOrNull() ?: 1
                if (attempts >= MAX_INTERRUPTED_ATTEMPTS) return@locked Result("interrupted")
                nextAttempt = attempts + 1
            }
            // ネイティブコード実行前に試行回数を永続化し、上限到達時は中断状態を確定する。
            write(
                file,
                Result(
                    "interrupted",
                    mapOf(
                        KEY_ATTEMPTS to nextAttempt.toString(),
                        KEY_CLAIMED_AT to clock().toString(),
                    ),
                ),
            )
            val result =
                try {
                    Result("ready", explore())
                } catch (_: Exception) {
                    Result("failed")
                } catch (_: LinkageError) {
                    Result("native-unavailable")
                }
            finishAttempt(file, result)
            result
        }

    /** 探索ワーカー専用。中断回数とは別に、同じ世代内でネイティブ読込の再試行を制限する。 */
    internal fun discover(
        generation: String,
        waitForRetry: (Long) -> Unit = Thread::sleep,
        explore: () -> Map<String, String?>,
    ): Result {
        var result = readOrExplore(generation, explore)
        for (delay in NATIVE_RETRY_DELAYS_MS) {
            if (result.state != "native-unavailable") return result
            // ロック解放後に待機し、他プロセスで完了した探索も次回取得できるようにする。
            waitForRetry(delay)
            result = readOrExplore(generation, explore)
        }
        return if (result.state == "native-unavailable") Result("failed", mapOf("reason" to result.state))
        else result
    }

    data class ExternalClaim(val result: Result, val token: String?)

    /** ホストプロセスが探索する場合も、ファイルはモジュール側で管理する。 */
    fun beginExternal(generation: String): ExternalClaim =
        locked(generation) { file ->
            var nextAttempt = 1
            readForAttempt(file)?.let { result ->
                if (result.state != "interrupted") {
                    return@locked ExternalClaim(result, null)
                }
                val attempts = result.bindings[KEY_ATTEMPTS]?.toIntOrNull() ?: 1
                val claimedAt = result.bindings[KEY_CLAIMED_AT]?.toLongOrNull() ?: 0L
                val now = clock()
                val stale = claimedAt == 0L || now < claimedAt || (now - claimedAt) >= staleClaimTimeoutMs
                if (!stale || attempts >= MAX_INTERRUPTED_ATTEMPTS) {
                    return@locked ExternalClaim(Result("interrupted"), null)
                }
                nextAttempt = attempts + 1
            }
            val token = java.util.UUID.randomUUID().toString()
            write(
                file,
                Result(
                    "interrupted",
                    mapOf(
                        KEY_CLAIM to token,
                        KEY_ATTEMPTS to nextAttempt.toString(),
                        KEY_CLAIMED_AT to clock().toString(),
                    ),
                ),
            )
            ExternalClaim(Result("interrupted"), token)
        }

    /** 同じクレームの二重完了や過去のトークンによる上書きを防ぐ。 */
    fun finishExternal(generation: String, token: String, result: Result): Boolean =
        locked(generation) { file ->
            require(result.state in setOf("ready", "failed", "native-unavailable"))
            if (!file.exists()) return@locked false
            val current = read(file)
            if (current.state != "interrupted" || current.bindings[KEY_CLAIM] != token)
                return@locked false
            finishAttempt(file, result)
            true
        }

    /** 現在有効な世代集合に含まれない古いキャッシュファイル (.bin / .lock / .tmp) を削除する。 */
    fun pruneExcept(activeGenerations: Set<String>): Int {
        if (!directory.isDirectory) return 0
        val activeDigests = activeGenerations.mapTo(HashSet(activeGenerations.size)) { digest(it) }
        var removed = 0
        val entries = directory.listFiles() ?: return 0
        for (entry in entries) {
            if (!entry.isFile) continue
            val name = entry.name
            val base = name.substringBefore('.')
            val isManaged = name.endsWith(".bin") || name.endsWith(".lock") || name.endsWith(".tmp")
            if (isManaged && base !in activeDigests) {
                if (entry.delete()) removed++
            }
        }
        return removed
    }

    private fun read(file: File): Result =
        try {
            check(file.length() <= MAX_BYTES)
            decode(file.readBytes())
        } catch (_: Exception) {
            Result("corrupt")
        }

    private fun write(file: File, result: Result) {
        val bytes = encode(result)
        val pending = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(pending).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(
            pending.toPath(),
            file.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    }

    companion object {
        private val NATIVE_RETRY_DELAYS_MS = longArrayOf(250L, 500L, 1_000L)
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
        const val MAX_BYTES = 16 * 1024 * 1024
        const val MAX_INTERRUPTED_ATTEMPTS = 3
        const val DEFAULT_STALE_CLAIM_TIMEOUT_MS = 30_000L
        private const val KEY_CLAIM = "claim"
        private const val KEY_ATTEMPTS = "attempts"
        private const val KEY_CLAIMED_AT = "claimedAt"
        private const val MAGIC = 0x4f554431

        /** 中断結果が上限回数未満で再試行可能かを判定する。 */
        fun isRetryableInterrupted(result: Result): Boolean =
            result.state == "interrupted" &&
                (result.bindings[KEY_ATTEMPTS]?.toIntOrNull() ?: 1) < MAX_INTERRUPTED_ATTEMPTS

        fun isRetryable(result: Result): Boolean =
            isRetryableInterrupted(result) || result.state == "native-unavailable"

        fun digest(value: String): String {
            val bytes =
                MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            val hex = "0123456789abcdef"
            val output = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val byte = bytes[i].toInt() and 255
                output[i * 2] = hex[byte ushr 4]
                output[i * 2 + 1] = hex[byte and 15]
            }
            return output.concatToString()
        }

        fun encode(result: Result): ByteArray =
            ByteArrayOutputStream()
                .also { bytes ->
                    GZIPOutputStream(bytes).use { gzip ->
                        DataOutputStream(gzip).use { out ->
                            require(result.bindings.size <= 40_000)
                            out.writeInt(MAGIC)
                            out.writeUTF(result.state)
                            out.writeInt(result.bindings.size)
                            for ((key, value) in result.bindings.toSortedMap()) {
                                require(key.length <= 4096 && (value?.length ?: 0) <= 4096)
                                out.writeUTF(key)
                                out.writeBoolean(value != null)
                                if (value != null) out.writeUTF(value)
                            }
                        }
                    }
                }
                .toByteArray()

        fun decode(bytes: ByteArray): Result {
            require(bytes.size <= MAX_BYTES)
            // 展開後のサイズに上限を設け、Java オブジェクトの逆シリアル化を避ける。
            val expanded =
                GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(out.size() + count <= MAX_BYTES)
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                }
            return DataInputStream(ByteArrayInputStream(expanded)).use { input ->
                require(input.readInt() == MAGIC)
                val state = input.readUTF()
                require(state in setOf("ready", "failed", "interrupted", "native-unavailable"))
                val count = input.readInt()
                require(count in 0..40_000)
                val map = linkedMapOf<String, String?>()
                repeat(count) {
                    val key = input.readUTF()
                    require(key.length <= 4096 && !map.containsKey(key))
                    val value = if (input.readBoolean()) input.readUTF() else null
                    require((value?.length ?: 0) <= 4096)
                    map[key] = value
                }
                require(input.available() == 0)
                Result(state, map)
            }
        }
    }
}
