package net.ryuya_dev.galaxybar

import android.view.View
import net.ryuya_dev.galaxybar.compat.compatibleDeclaredField
import net.ryuya_dev.galaxybar.compat.compatibleDeclaredMethod
import net.ryuya_dev.galaxybar.hook.HookCallback
import net.ryuya_dev.galaxybar.hook.HookCallback.MethodHookParam
import net.ryuya_dev.galaxybar.hook.Reflect
import java.lang.reflect.Modifier
import java.util.ArrayList
import java.util.WeakHashMap
import kotlin.jvm.JvmStatic

/* Uses the verified One UI binding API, including the Compose stacked-mobile icon. */
object ModernTintAdapter {
    private val standard: MutableMap<View?, IntArray?> = WeakHashMap<View?, IntArray?>()
    private val applied: MutableMap<View?, Int?> = WeakHashMap<View?, Int?>()
    private var applying: Boolean = false
    private var type: Class<*>? = null
    private var dispatcher: Class<*>? = null
    private var dependency: Class<*>? = null

    internal fun hasBindingContract(loader: ClassLoader?): Boolean = runCatching {
        val view = Reflect.findClass(
            "com.android.systemui.statusbar.pipeline.shared.ui.view.ModernStatusBarView", loader,
        ).asSubclass(View::class.java)
        val dispatcher = Reflect.findClass("com.android.systemui.plugins.DarkIconDispatcher", loader)
        val receiver = Reflect.findClass("com.android.systemui.plugins.DarkIconDispatcher\$DarkReceiver", loader)
        val implementation = Reflect.findClass(
            "com.android.systemui.statusbar.phone.DarkIconDispatcherImpl", loader,
        ).asSubclass(dispatcher)
        val dependency = Reflect.findClass("com.android.systemui.Dependency", loader)
        val int = Int::class.javaPrimitiveType!!
        check(receiver.isAssignableFrom(view))
        view.checkMethod("onDarkChangedWithContrast", Void.TYPE, false, ArrayList::class.java, int, int)
        view.checkMethod("setStaticDrawableColor", Void.TYPE, false, int, int)
        view.checkMethod("setDecorColor", Void.TYPE, false, int)
        dispatcher.checkMethod("getTint", int, true, Collection::class.java, View::class.java, int)
        dispatcher.checkMethod("getInverseTint", int, true, Collection::class.java, View::class.java, int)
        dependency.checkMethod("getDependencyInner", Any::class.java, false, Any::class.java)
        val singleton = dependency.compatibleDeclaredField("sDependency")
        check(singleton.type == dependency && Modifier.isStatic(singleton.modifiers))
        val receivers = implementation.compatibleDeclaredField("mReceivers")
        check(Map::class.java.isAssignableFrom(receivers.type) && !Modifier.isStatic(receivers.modifiers))
        implementation.checkMethod("applyDark", Void.TYPE, false, receiver)
    }.isSuccess

    private fun Class<*>.checkMethod(
        name: String, result: Class<*>, static: Boolean, vararg params: Class<*>,
    ) {
        val method = compatibleDeclaredMethod(name, *params)
        check(method.returnType == result && Modifier.isStatic(method.modifiers) == static)
    }

    @JvmStatic
    fun install(loader: ClassLoader?) {
        ModernTintAdapter.type =
            Reflect.findClass(
                "com.android.systemui.statusbar.pipeline.shared.ui.view.ModernStatusBarView",
                loader,
            )
        ModernTintAdapter.dispatcher =
            Reflect.findClass("com.android.systemui.plugins.DarkIconDispatcher", loader)
        ModernTintAdapter.dependency = Reflect.findClass("com.android.systemui.Dependency", loader)
        HookRegistry.hook(
            ModernTintAdapter.type,
            "onDarkChangedWithContrast",
            ArrayList::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            object : HookCallback() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (ModernTintAdapter.applying) return
                    val view: View? = p.thisObject as View?
                    val color: Int =
                        Reflect.callStaticMethod(
                            ModernTintAdapter.dispatcher!!,
                            "getTint",
                            p!!.args!![0],
                            view,
                            p!!.args!![1],
                        ) as Int
                    val inverse: Int =
                        Reflect.callStaticMethod(
                            ModernTintAdapter.dispatcher!!,
                            "getInverseTint",
                            p!!.args!![0],
                            view,
                            p!!.args!![2],
                        ) as Int
                    ModernTintAdapter.standard.put(view, intArrayOf(color, inverse))
                    // The dispatcher updates the binding directly, bypassing the static-color
                    // setter.
                    // Keep its new baseline, then restore our current paint before the frame is
                    // drawn.
                    val adaptive = ModernTintAdapter.applied.get(view)
                    if (adaptive != null) ModernTintAdapter.paint(view, adaptive)
                }
            },
        )
        HookRegistry.hook(
            ModernTintAdapter.type,
            "setStaticDrawableColor",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            object : HookCallback() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    if (!ModernTintAdapter.applying) {
                        val view: View? = p.thisObject as View?
                        ModernTintAdapter.standard.put(
                            view,
                            intArrayOf(p!!.args!![0] as Int, p!!.args!![1] as Int),
                        )
                        val adaptive = ModernTintAdapter.applied.get(view)
                        if (adaptive != null) {
                            p!!.args!![0] = adaptive
                            p!!.args!![1] = adaptive xor 0x00ffffff
                        }
                    }
                }
            },
        )
    }

    @JvmStatic
    fun supports(view: View?): Boolean {
        return ModernTintAdapter.type != null && ModernTintAdapter.type!!.isInstance(view)
    }

    @JvmStatic
    fun canRestore(view: View?): Boolean {
        if (!ModernTintAdapter.standard.containsKey(view)) {
            // Hooks were absent while OFF. Ask the verified native dispatcher for today's baseline,
            // rather than reusing a tint from before the user switched apps or changed the theme.
            val owner = Reflect.getStaticObjectField(ModernTintAdapter.dependency!!, "sDependency")
            if (owner != null) {
                val source =
                    Reflect.callMethod(owner, "getDependencyInner", ModernTintAdapter.dispatcher)
                val receivers: MutableMap<*, *>? =
                    Reflect.getObjectField(source!!, "mReceivers") as MutableMap<*, *>?
                if (receivers!!.containsKey(view)) Reflect.callMethod(source!!, "applyDark", view)
            }
        }
        return ModernTintAdapter.standard.containsKey(view)
    }

    @JvmStatic
    fun reset() {
        ModernTintAdapter.standard.clear()
        ModernTintAdapter.applied.clear()
        ModernTintAdapter.type = null
    }

    @JvmStatic
    fun apply(view: View?, color: Int) {
        if (!ModernTintAdapter.canRestore(view) || ModernTintAdapter.applied.get(view) == color)
            return
        ModernTintAdapter.paint(view, color)
        ModernTintAdapter.applied.put(view, color)
    }

    @JvmStatic
    private fun paint(view: View?, color: Int) {
        ModernTintAdapter.applying = true
        try {
            Reflect.callMethod(view!!, "setStaticDrawableColor", color, color xor 0x00ffffff)
            Reflect.callMethod(view!!, "setDecorColor", color)
        } finally {
            ModernTintAdapter.applying = false
        }
    }

    @JvmStatic
    fun restore(view: View?) {
        ModernTintAdapter.applied.remove(view)
        val colors = ModernTintAdapter.standard.get(view)
        if (colors == null) return
        ModernTintAdapter.applying = true
        try {
            Reflect.callMethod(view!!, "setStaticDrawableColor", colors[0], colors[1])
            Reflect.callMethod(view!!, "setDecorColor", colors[0])
        } finally {
            ModernTintAdapter.applying = false
        }
    }
}
