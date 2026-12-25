package net.ryuya_dev.galaxybar.compat

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class GenerationStoreTest {
    private fun temporary(test: (File) -> Unit) {
        val dir = Files.createTempDirectory("oneui-discovery-test").toFile()
        try {
            test(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun positiveAndNegativeBindingsReuseOneAttempt() = temporary { dir ->
        val store = GenerationStore(dir)
        val expected = mapOf("class" to "actual.Type", "missing" to null)
        assertEquals(expected, store.readOrExplore("v1") { expected }.bindings)
        assertEquals(expected, store.readOrExplore("v1") { error("repeated exploration") }.bindings)
        assertEquals(expected, store.readExisting("v1")!!.bindings)
    }

    @Test
    fun updatesPermitExactlyOneNewAttempt() = temporary { dir ->
        val count = AtomicInteger()
        for (version in
            listOf(
                "apk1-module1",
                "apk1-module1",
                "apk2-module1",
                "apk2-module2",
                "apk2-module2",
            )) {
            GenerationStore(dir).readOrExplore(version) {
                count.incrementAndGet()
                emptyMap()
            }
        }
        assertEquals(3, count.get())
    }

    @Test
    fun failedExplorationIsTerminal() = temporary { dir ->
        val store = GenerationStore(dir)
        val failed = store.readOrExplore("failure") { throw IllegalStateException() }
        assertEquals("failed", failed.state)
        assertFalse(GenerationStore.isRetryable(failed))
        assertEquals(failed, store.readExisting("failure"))
        assertEquals(failed, store.readOrExplore("failure") { throw AssertionError("再探索された") })
    }

    @Test
    fun nativeFailureDoesNotPersistOrExhaustInterruptionLimit() = temporary { dir ->
        val store = GenerationStore(dir)
        repeat(GenerationStore.MAX_INTERRUPTED_ATTEMPTS) {
            val result = store.readOrExplore("native") { throw UnsatisfiedLinkError() }
            assertEquals("native-unavailable", result.state)
            assertTrue(GenerationStore.isRetryable(result))
            assertNull(store.readExisting("native"))
        }
        val recovered = store.readOrExplore("native") { mapOf("key" to "value") }
        assertEquals("ready", recovered.state)
        assertFalse(GenerationStore.isRetryable(recovered))
        assertEquals(recovered, store.readExisting("native"))
    }

    @Test
    fun providerDiscoveryBacksOffAndSignalsTerminalNativeFailure() = temporary { dir ->
        val store = GenerationStore(dir)
        val delays = mutableListOf<Long>()
        var attempts = 0
        val result = store.discover("native", { delays.add(it) }) {
            attempts++
            throw UnsatisfiedLinkError()
        }
        assertEquals(listOf(250L, 500L, 1000L), delays)
        assertEquals(4, attempts)
        assertEquals("failed", result.state)
        assertEquals("native-unavailable", result.bindings["reason"])
        assertFalse(GenerationStore.isRetryable(result))
        assertNull(store.readExisting("native"))
        val recovered = store.discover("native", { delays.add(it) }) {
            if (++attempts == 5) throw LinkageError()
            mapOf("binding" to "found")
        }
        assertEquals("ready", recovered.state)
        assertEquals(6, attempts)
        assertEquals(250L, delays.last())
    }

    @Test
    fun legacyNativeFailureRestartsAtFirstAttempt() = temporary { dir ->
        val store = GenerationStore(dir)
        val legacy = GenerationStore.Result("native-unavailable")
        File(dir, GenerationStore.digest("legacy") + ".bin").writeBytes(GenerationStore.encode(legacy))
        assertEquals(legacy, store.readExisting("legacy"))
        val recovered = store.readOrExplore("legacy") {
            assertEquals("1", store.readExisting("legacy")?.bindings?.get("attempts"))
            mapOf("key" to "value")
        }
        assertEquals("ready", recovered.state)
        assertEquals(recovered, store.readExisting("legacy"))
    }

    @Test
    fun interruptionRetriesUpToLimitAndCanRecover() = temporary { dir ->
        val store = GenerationStore(dir)
        // 1 回目・2 回目の中断後は再試行で回復できる。
        repeat(2) {
            try {
                store.readOrExplore("recover") { throw AssertionError("simulated abrupt termination") }
            } catch (_: AssertionError) {}
            assertTrue(GenerationStore.isRetryable(store.readExisting("recover")!!))
        }
        val recovered = store.readOrExplore("recover") { mapOf("ok" to "yes") }
        assertEquals("ready", recovered.state)
        assertEquals("yes", recovered.bindings["ok"])
    }

    @Test
    fun interruptionClaimPreventsCrashLoop() = temporary { dir ->
        val store = GenerationStore(dir)
        // 上限回数 (3 回) 連続で中断した場合はそれ以上再試行せず停止する。
        repeat(GenerationStore.MAX_INTERRUPTED_ATTEMPTS) {
            try {
                store.readOrExplore("v1") { throw AssertionError("simulated abrupt termination") }
            } catch (_: AssertionError) {}
        }
        assertEquals("interrupted", store.readOrExplore("v1") { error("must not retry") }.state)
        assertFalse(GenerationStore.isRetryableInterrupted(store.readExisting("v1")!!))
        assertFalse(GenerationStore.isRetryable(store.readExisting("v1")!!))
    }

    @Test
    fun pruneExceptRemovesOnlyStaleGenerationFiles() = temporary { dir ->
        val store = GenerationStore(dir)
        store.readOrExplore("old-gen") { mapOf("a" to "1") }
        store.readOrExplore("current-gen") { mapOf("b" to "2") }
        val removed = store.pruneExcept(setOf("current-gen"))
        assertTrue(removed >= 1)
        assertNull(store.readExisting("old-gen"))
        assertEquals("2", store.readExisting("current-gen")?.bindings?.get("b"))
    }

    @Test
    fun corruptionDoesNotCauseRepeatedExploration() = temporary { dir ->
        val store = GenerationStore(dir)
        store.readOrExplore("v1") { emptyMap() }
        File(dir, GenerationStore.digest("v1") + ".bin").writeBytes(byteArrayOf(0, 1))
        assertEquals("corrupt", store.readOrExplore("v1") { error("must not retry") }.state)
        assertFalse(GenerationStore.isRetryable(store.readExisting("v1")!!))
    }

    @Test
    fun concurrentInstancesShareOneExploration() = temporary { dir ->
        val count = AtomicInteger()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val jobs =
                (1..32).map {
                    Callable {
                        GenerationStore(dir).readOrExplore("same") {
                            count.incrementAndGet()
                            Thread.sleep(10)
                            mapOf("result" to "one")
                        }
                    }
                }
            pool.invokeAll(jobs).forEach { assertEquals("one", it.get().bindings["result"]) }
            assertEquals(1, count.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun unicodeRoundTripPreservesNullAndEmpty() {
        val expected = mapOf("日本語" to "絵文字✅", "empty" to "", "negative" to null)
        val result = GenerationStore.Result("ready", expected)
        assertEquals(result, GenerationStore.decode(GenerationStore.encode(result)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun oversizedValuesAreRejected() {
        GenerationStore.encode(GenerationStore.Result("ready", mapOf("key" to "x".repeat(4097))))
    }
}
