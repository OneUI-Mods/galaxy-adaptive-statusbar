package net.ryuya_dev.galaxybar.compat

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class ExternalClaimTest {
    private fun temporary(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("module-owned-discovery").toFile()
        try {
            test(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun onlyClaimantCanFinishAndCompletedResultCannotBeOverwritten() = temporary { directory ->
        val store = GenerationStore(directory)
        val token = store.beginExternal("v1").token!!
        val result =
            GenerationStore.Result("ready", mapOf("found" to "live.Type", "missing" to null))
        assertFalse(store.finishExternal("v1", "wrong", result))
        assertTrue(store.finishExternal("v1", token, result))
        assertFalse(store.finishExternal("v1", token, GenerationStore.Result("failed")))
        assertNull(store.beginExternal("v1").token)
        assertEquals(result, store.beginExternal("v1").result)
        assertEquals(result, store.readOrExplore("v1") { error("must not explore") })
    }

    @Test
    fun lostClaimIsTerminalAcrossStoreInstances() = temporary { directory ->
        var now = 1_000L
        val store = GenerationStore(directory, clock = { now }, staleClaimTimeoutMs = 30_000L)
        assertNotNull(store.beginExternal("v1").token)
        // 進行中（タイムアウト未満）のクレームは二重発行されない。
        val reopened = GenerationStore(directory, clock = { now + 5_000L }, staleClaimTimeoutMs = 30_000L)
            .beginExternal("v1")
        assertNull(reopened.token)
        assertEquals("interrupted", reopened.result.state)
        assertTrue(reopened.result.bindings.isEmpty())
        assertNotNull(GenerationStore(directory, clock = { now }).beginExternal("v2").token)
    }

    @Test
    fun staleInterruptedExternalClaimRecoversUpToLimit() = temporary { directory ->
        var now = 1_000L
        val store = GenerationStore(directory, clock = { now }, staleClaimTimeoutMs = 10_000L)
        // 1 回目のクレームが放置されてタイムアウトした場合、上限回数まで再発行される。
        val firstToken = store.beginExternal("stale").token
        assertNotNull(firstToken)

        now += 15_000L
        val secondToken = store.beginExternal("stale").token
        assertNotNull(secondToken)
        assertNotEquals(firstToken, secondToken)

        now += 15_000L
        val thirdToken = store.beginExternal("stale").token
        assertNotNull(thirdToken)

        // 上限回数 (3 回) に到達した後はタイムアウトしても再発行しない。
        now += 15_000L
        val fourth = store.beginExternal("stale")
        assertNull(fourth.token)
        assertEquals("interrupted", fourth.result.state)

        // 3 回目の有効トークンで完了報告すれば正常に ready へ確定できる。
        assertTrue(store.finishExternal("stale", thirdToken!!, GenerationStore.Result("ready", mapOf("k" to "v"))))
        assertEquals("ready", store.beginExternal("stale").result.state)
    }

    @Test
    fun concurrentHostsHaveOneClaimEvenWhenCreatingTheDirectoryTogether() = temporary { parent ->
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(50) { iteration ->
                val directory = File(parent, "first-start-$iteration")
                val results =
                    pool
                        .invokeAll(
                            (1..16).map {
                                Callable {
                                    GenerationStore(directory).beginExternal("same-version")
                                }
                            }
                        )
                        .map { it.get() }
                assertEquals(1, results.count { it.token != null })
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun nativeFailureReleasesOnlyTheMatchingClaimAndAllowsRecovery() = temporary { directory ->
        val store = GenerationStore(directory)
        val token = store.beginExternal("native").token!!
        val unavailable = GenerationStore.Result("native-unavailable")
        assertTrue(store.finishExternal("native", token, unavailable))
        assertNull(store.readExisting("native"))
        assertFalse(store.finishExternal("native", token, unavailable))

        val replacement = store.beginExternal("native").token!!
        assertNotEquals(token, replacement)
        assertFalse(store.finishExternal("native", token, unavailable))
        val ready = GenerationStore.Result("ready", mapOf("key" to "value"))
        assertTrue(store.finishExternal("native", replacement, ready))
        assertEquals(GenerationStore.ExternalClaim(ready, null), store.beginExternal("native"))
    }

    @Test
    fun legacyNativeFailureAllowsNewExternalClaim() = temporary { directory ->
        val store = GenerationStore(directory)
        File(directory, GenerationStore.digest("legacy") + ".bin").writeBytes(
            GenerationStore.encode(GenerationStore.Result("native-unavailable")),
        )
        val token = store.beginExternal("legacy").token!!
        assertEquals("1", store.readExisting("legacy")?.bindings?.get("attempts"))
        assertTrue(store.finishExternal("legacy", token, GenerationStore.Result("ready")))
        assertEquals("ready", store.readExisting("legacy")?.state)
    }

    @Test
    fun failureAndCorruptionNeverIssueAnotherClaim() = temporary { directory ->
        val store = GenerationStore(directory)
        val token = store.beginExternal("failure").token!!
        val failed = GenerationStore.Result("failed")
        assertTrue(store.finishExternal("failure", token, failed))
        assertEquals(GenerationStore.ExternalClaim(failed, null), store.beginExternal("failure"))
        val broken = store.beginExternal("broken").token!!
        File(directory, GenerationStore.digest("broken") + ".bin").writeText("invalid")
        val claim = store.beginExternal("broken")
        assertEquals("corrupt", claim.result.state)
        assertNull(claim.token)
        assertFalse(store.finishExternal("broken", broken, GenerationStore.Result("ready")))
    }
}
