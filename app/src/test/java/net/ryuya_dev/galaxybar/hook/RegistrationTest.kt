package net.ryuya_dev.galaxybar.hook

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookBuilder
import io.github.libxposed.api.XposedInterface.HookHandle
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.ArrayList
import java.util.HashSet
import java.util.function.Consumer
import kotlin.jvm.JvmField
import net.ryuya_dev.galaxybar.HookRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

open class RegistrationTest {
    open class Sample {
        constructor()

        constructor(n: Int)

        open fun selected() {}

        open fun selected(n: Int) {}

        open fun untouched() {}
    }

    open class Framework {
        @JvmField val registered: MutableList<Executable?> = ArrayList<Executable?>()
        val unhookAttempts = mutableListOf<Executable?>()
        var failFirstUnhook = false
        @JvmField var failAt: Int = -1
        @JvmField val ids: MutableList<String?> = ArrayList<String?>()
        val deoptAttempts = mutableListOf<Executable>()
        var deoptResult = true

        open fun api(version: Int): XposedInterface {
            return Proxy.newProxyInstance(
                javaClass.getClassLoader(),
                arrayOf<Class<*>>(XposedInterface::class.java),
                InvocationHandler { o: Any?, m: Method, a: Array<Any?>? ->
                    if (m!!.getName() == "getApiVersion") return@InvocationHandler version
                    if (m!!.getName() == "log") return@InvocationHandler null
                    if (m.name == "deoptimize") {
                        deoptAttempts.add(a!![0] as Executable)
                        return@InvocationHandler deoptResult
                    }
                    if (m!!.getName() == "hook") {
                        val target: Executable? = a!![0] as Executable?
                        return@InvocationHandler Proxy.newProxyInstance(
                            javaClass.getClassLoader(),
                            arrayOf<Class<*>>(HookBuilder::class.java),
                            InvocationHandler { builder: Any?, method: Method, args: Array<Any?>? ->
                                if (method!!.getName() == "setExceptionMode") {
                                    assertEquals(ExceptionMode.PASSTHROUGH, args!![0])
                                    return@InvocationHandler builder
                                }
                                if (method!!.getName() == "setId") {
                                    ids.add(args!![0] as String?)
                                    return@InvocationHandler builder
                                }
                                if (method!!.getName() == "intercept") {
                                    check(registered.size != failAt) {
                                        "simulated registration failure"
                                    }
                                    registered.add(target)
                                    return@InvocationHandler Proxy.newProxyInstance(
                                        javaClass.getClassLoader(),
                                        arrayOf<Class<*>>(HookHandle::class.java),
                                        InvocationHandler {
                                            handle: Any?,
                                            operation: Method,
                                            arguments: Array<Any?>? ->
                                            if (operation!!.getName() == "unhook") {
                                                unhookAttempts.add(target)
                                                if (failFirstUnhook && unhookAttempts.size == 1)
                                                    error("simulated unhook failure")
                                                return@InvocationHandler null
                                            }
                                            if (operation!!.getName() == "getExecutable")
                                                return@InvocationHandler target
                                            null
                                        },
                                    )
                                }
                                builder
                            },
                        )
                    }
                    throw UnsupportedOperationException(m!!.getName())
                },
            ) as XposedInterface
        }
    }

    @After
    fun retireSessions() = Hooks.retireDeoptSessions()

    @Test
    fun recordsSuccessfulMethodsAndSeparatesDeferredHooks() {
        val framework = Framework()
        Hooks.attach(framework.api(102))
        val loader = requireNotNull(Sample::class.java.classLoader)
        val callback = object : HookCallback() {}
        val first = Sample::class.java.getDeclaredMethod("selected")
        val second = Sample::class.java.getDeclaredMethod("untouched")
        val deferred = Hooks.withDeoptSession(DeoptFeature.SYSTEM_UI, loader, null) { lifecycle ->
            Hooks.hook(Sample::class.java.getDeclaredConstructor(), callback)
            Hooks.deferredRegistration(DeoptFeature.DEX17, loader) { Hooks.hook(first, callback) }(null)
            assertEquals(1, lifecycle.recordedMethodCount)
            framework.failAt = framework.registered.size
            assertThrows(IllegalStateException::class.java) { Hooks.hook(second, callback) }
            assertEquals(1, lifecycle.recordedMethodCount)
            framework.failAt = -1
            Hooks.deferredRegistration(DeoptFeature.DEX17, loader) { Hooks.hook(second, callback) }
        }
        deferred(null)
        Hooks.withDeoptSession(DeoptFeature.DEX17, loader, null) { assertEquals(1, it.recordedMethodCount) }
        Hooks.withDeoptSession(DeoptFeature.SYSTEM_UI, loader, null) { assertEquals(1, it.recordedMethodCount) }
    }

    @Test
    fun retiredCallbacksCannotInstallIntoReplacementSessions() {
        Hooks.attach(Framework().api(102))
        val loader = requireNotNull(Sample::class.java.classLoader)
        val installed = mutableListOf<String>()
        val lifecycle = Hooks.withDeoptSession(DeoptFeature.SYSTEM_UI, loader, null) {
            Hooks.deferredRegistration(DeoptFeature.DEX17, loader) { installed.add("lifecycle") }
        }
        fun colorRegistration(name: String) = Hooks.withDeoptSession(DeoptFeature.COLORS, loader, null) {
            Hooks.deferredRegistration(DeoptFeature.DEX17_COLORS, loader) { installed.add(name) }
        }
        val old = colorRegistration("old")
        Hooks.retireDeoptSession(DeoptFeature.COLORS)
        val current = colorRegistration("current")
        old(null)
        lifecycle(null)
        current(null)
        Hooks.retireDeoptSessions()
        current(null)
        lifecycle(null)
        assertEquals(listOf("lifecycle", "current"), installed)
    }

    @Test
    fun synchronousDeoptChecksNewFailuresButSkipsDuplicateAttempts() {
        val framework = Framework()
        Hooks.attach(framework.api(102))
        val loader = requireNotNull(Sample::class.java.classLoader)
        val first = Sample::class.java.getDeclaredMethod("selected")
        val second = Sample::class.java.getDeclaredMethod("untouched")
        Hooks.withDeoptSession(DeoptFeature.COLORS, loader, null) {
            Hooks.deoptimize(first)
            Hooks.deoptimize(first)
            framework.deoptResult = false
            assertThrows(IllegalStateException::class.java) { Hooks.deoptimize(second) }
            Hooks.deoptimize(second)
            assertEquals(listOf(first, second), framework.deoptAttempts)
        }
        assertThrows(IllegalStateException::class.java) { Hooks.deoptimize(first) }
        assertEquals(3, framework.deoptAttempts.size)
    }

    @Test
    open fun registersOnlyNamedOverloadsAndUnhooksOnlyOwnHandles() {
        val f = RegistrationTest.Framework()
        Hooks.attach(f.api(102)!!)
        val handles =
            Hooks.hookAllMethods(
                RegistrationTest.Sample::class.java,
                "selected",
                object : HookCallback() {},
            )
        assertEquals(2, f.registered.size)
        assertEquals(2, handles.size)
        assertTrue(f.registered.stream().allMatch { m: Executable? -> m!!.getName() == "selected" })
        handles.forEach(Consumer { handle -> handle.unhook() })
        assertEquals(2, f.unhookAttempts.size)
        assertEquals(2, HashSet<String?>(f.ids).size)
    }

    @Test
    open fun partialRegistrationFailureRollsBackInstalledMembers() {
        val f = RegistrationTest.Framework()
        f.failAt = 1
        Hooks.attach(f.api(102)!!)
        try {
            Hooks.hookAllMethods(
                RegistrationTest.Sample::class.java,
                "selected",
                object : HookCallback() {},
            )
            fail()
        } catch (expected: IllegalStateException) {}
        assertEquals(1, f.unhookAttempts.size)
    }

    private class Batch {
        constructor()
        constructor(value: Int)
        constructor(value: String)

        fun update() {}
        fun update(value: Int) {}
        fun update(value: String) {}
    }

    @Test
    fun rollbackContinuesInReverseOrderAndPreservesRegistrationFailure() {
        val type = Batch::class.java
        val callback = object : HookCallback() {}
        fun verify(install: () -> Unit) {
            val framework = Framework().apply {
                failAt = 2
                failFirstUnhook = true
            }
            Hooks.attach(framework.api(102))
            val failure = assertThrows(IllegalStateException::class.java) { install() }
            assertEquals("simulated registration failure", failure.message)
            assertEquals(2, framework.registered.size)
            assertEquals(framework.registered.reversed(), framework.unhookAttempts)
        }

        verify { Hooks.hookAllMethods(type, "update", callback) }
        verify { Hooks.hookAllConstructors(type, callback) }
        verify {
            HookRegistry.lifecycle(
                type.getDeclaredMethod("update") to callback,
                type.getDeclaredMethod("update", Int::class.javaPrimitiveType) to callback,
                type.getDeclaredMethod("update", String::class.java) to callback,
            )
        }
    }

    @Test
    open fun constructorRegistrationUsesModernHandles() {
        val f = RegistrationTest.Framework()
        Hooks.attach(f.api(102)!!)
        val handles =
            Hooks.hookAllConstructors(
                RegistrationTest.Sample::class.java,
                object : HookCallback() {},
            )
        assertEquals(2, handles.size)
        assertTrue(f.registered.stream().allMatch { m: Executable? -> m is Constructor<*> })
    }

    @Test
    open fun olderModernApiIsRejected() {
        val f = RegistrationTest.Framework()
        try {
            Hooks.attach(f.api(101)!!)
            fail()
        } catch (expected: IllegalStateException) {}
    }
}
