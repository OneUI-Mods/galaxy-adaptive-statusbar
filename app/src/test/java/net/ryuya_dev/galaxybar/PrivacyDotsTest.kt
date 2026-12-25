package net.ryuya_dev.galaxybar

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class PrivacyDotsTest {
    @Test
    fun disabledDrawDoesNotCreateAndResetRemovesOnEachOwnerThread() {
        var created = 0
        val restored = CopyOnWriteArrayList<Thread>()
        val presentation = ThreadPresentation({ ++created }, { restored.add(Thread.currentThread()) })
        assertNull(presentation.current(false))
        assertNull(presentation.acquire(false) { fail() })
        assertNull(presentation.current(true))
        assertEquals(0, created)
        val main = Thread.currentThread()
        val decorations = Executors.newSingleThreadExecutor()
        try {
            assertEquals(1, presentation.acquire(true) { fail() })
            val other = decorations.submit<Thread> {
                assertEquals(2, presentation.acquire(true, decorations::execute))
                Thread.currentThread()
            }.get(5, TimeUnit.SECONDS)
            presentation.clear()
            assertNull(presentation.current(true))
            decorations.submit {
                assertNull(presentation.current(true))
                assertEquals(3, presentation.acquire(true, decorations::execute))
            }.get(5, TimeUnit.SECONDS)
            assertEquals(setOf(main, other), restored.toSet())
            assertEquals(4, presentation.acquire(true) { fail() })
            presentation.clear()
            decorations.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(4, restored.size)
        } finally {
            decorations.shutdownNow()
        }
    }
}
