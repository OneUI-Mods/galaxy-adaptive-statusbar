package net.ryuya_dev.galaxybar.hook

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable

/** Java アダプターと同様に、呼び出し前後のコールバックで発生した例外を隔離する。 */
abstract class HookCallback {
    /** ゲート通過後に、引数の複製が必要な呼び出しだけを選別する。 */
    protected open fun shouldIntercept(receiver: Any?): Boolean = true

    @Throws(Throwable::class) protected open fun beforeHookedMethod(param: MethodHookParam) {}

    @Throws(Throwable::class) protected open fun afterHookedMethod(param: MethodHookParam) {}

    class MethodHookParam {
        @JvmField var method: Executable? = null
        @JvmField var thisObject: Any? = null
        @JvmField var args: Array<Any?> = emptyArray()
        @kotlin.jvm.JvmField internal var result: Any? = null
        @kotlin.jvm.JvmField internal var throwable: Throwable? = null
        @kotlin.jvm.JvmField internal var skip = false
        private var extras: MutableMap<String?, Any?>? = null

        fun getResult(): Any? = result

        fun getThrowable(): Throwable? = throwable

        fun hasThrowable(): Boolean = throwable != null

        fun setResult(value: Any?) {
            result = value
            throwable = null
            skip = true
        }

        fun setThrowable(value: Throwable?) {
            throwable = value
            result = null
            skip = true
        }

        fun getObjectExtra(key: String?): Any? = extras?.get(key)

        fun setObjectExtra(key: String?, value: Any?) {
            val values = extras ?: HashMap<String?, Any?>().also { extras = it }
            values[key] = value
        }
    }

    @Throws(Throwable::class)
    fun intercept(chain: XposedInterface.Chain): Any? {
        val receiver = chain.thisObject
        val selected = try {
            shouldIntercept(receiver)
        } catch (error: Throwable) {
            Hooks.log(error)
            false
        }
        if (!selected) return chain.proceed()
        val param =
            MethodHookParam().apply {
                method = chain.executable
                thisObject = receiver
                args = chain.args.toTypedArray()
            }
        try {
            beforeHookedMethod(param)
        } catch (error: Throwable) {
            Hooks.log(error)
            param.skip = false
            param.result = null
            param.throwable = null
        }
        if (!param.skip) {
            try {
                param.result = chain.proceed(param.args)
            } catch (error: Throwable) {
                param.throwable = error
            }
        }
        val result = param.result
        val throwable = param.throwable
        try {
            afterHookedMethod(param)
        } catch (error: Throwable) {
            Hooks.log(error)
            param.result = result
            param.throwable = throwable
        }
        param.throwable?.let { throw it }
        return param.result
    }

    class Unhook(internal val handle: XposedInterface.HookHandle) {
        fun unhook() {
            handle.unhook()
        }
    }
}
