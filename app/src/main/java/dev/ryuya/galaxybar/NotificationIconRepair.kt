package dev.ryuya.galaxybar

import android.content.pm.ApplicationInfo
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.service.notification.StatusBarNotification
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.ImageView
import dev.ryuya.galaxybar.compat.compatibleDeclaredField
import dev.ryuya.galaxybar.compat.compatibleDeclaredMethod
import dev.ryuya.galaxybar.hook.HookCallback
import dev.ryuya.galaxybar.hook.HookCallback.MethodHookParam
import dev.ryuya.galaxybar.hook.Hooks
import dev.ryuya.galaxybar.hook.Reflect
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

internal object NotificationIconRepair {
    private const val OWNER = "com.android.systemui.statusbar.StatusBarIconView"

    private data class Contract(
        val view: Class<*>,
        val notification: Field,
        val boundIcon: Field,
        val smallIcon: Field,
        val refresh: Method,
    )

    private data class Key(
        val path: String,
        val icon: Int,
        val width: Int,
        val height: Int,
        val density: Int,
        val locale: String,
    )

    private class Decision(val mask: Bitmap?)
    private class Glyph(resources: Resources, bitmap: Bitmap) : BitmapDrawable(resources, bitmap)

    private val cache = LruCache<Key, Decision>(48)
    private val repaired = Collections.synchronizedMap(WeakHashMap<ImageView, Unit>())
    private var contract: Contract? = null

    fun install(loader: ClassLoader?) {
        try {
            val owner = Reflect.findClass(OWNER, loader)
            check(ImageView::class.java.isAssignableFrom(owner))
            val bound = owner.compatibleDeclaredField("mIcon").apply { isAccessible = true }
            val notification = owner.compatibleDeclaredField("mNotification").apply { isAccessible = true }
            val small = bound.type.getDeclaredField("icon").apply { isAccessible = true }
            val refresh = owner.compatibleDeclaredMethod("updateDrawable", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
            check(notification.type == StatusBarNotification::class.java)
            check(small.type == Icon::class.java && refresh.returnType == Boolean::class.javaPrimitiveType)
            check(Drawable::class.java.isAssignableFrom(
                owner.compatibleDeclaredMethod("getIcon", bound.type).returnType,
            ))
            val fields = Contract(owner, notification, bound, small, refresh)
            HookRegistry.hook(owner, "getIcon", bound.type, object : HookCallback() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? ImageView ?: return
                    val result = param.getResult() as? Drawable ?: return
                    val icon = param.args.singleOrNull() ?: return
                    val app = launcherIcon(view, icon, fields) ?: return
                    val mask = mask(view, app, result) ?: return
                    repaired[view] = Unit
                    param.setResult(Glyph(view.resources, mask))
                }
            })
            contract = fields
        } catch (failure: Exception) {
            Hooks.log("GalaxyBar: notification icon repair unavailable: " + failure.javaClass.simpleName)
        }
    }

    private fun launcherIcon(view: ImageView, icon: Any, fields: Contract): ApplicationInfo? {
        val resource = fields.smallIcon.get(icon) as? Icon ?: return null
        if (resource.type != Icon.TYPE_RESOURCE) return null
        val notification = fields.notification.get(view) as? StatusBarNotification ?: return null
        if (notification.packageName != resource.resPackage) return null
        val app = notification.notification.extras
            ?.getParcelable("android.appInfo", ApplicationInfo::class.java) ?: return null
        return app.takeIf {
            it.packageName == notification.packageName && it.uid == notification.uid && it.icon == resource.resId
        }
    }

    private fun mask(view: ImageView, app: ApplicationInfo, drawable: Drawable): Bitmap? {
        val resources = view.resources
        val width = drawable.intrinsicWidth
        val height = drawable.intrinsicHeight
        if (width !in 12..160 || height !in 12..160 || width * 5 !in (height * 4)..(height * 6))
            return null
        val key = Key(
            app.sourceDir, app.icon, width, height, resources.displayMetrics.densityDpi,
            resources.configuration.locales.toLanguageTags(),
        )
        cache.get(key)?.let { return it.mask }
        val result = if (looksOpaque(drawable)) {
            val label = runCatching { app.loadLabel(view.context.packageManager) }.getOrNull()
                ?: app.packageName.substringAfterLast('.')
            NotificationIconMask.glyph(label)?.let { drawGlyph(resources, it, width, height) }
        } else null
        cache.put(key, Decision(result))
        return result
    }

    private fun looksOpaque(drawable: Drawable): Boolean {
        val side = NotificationIconMask.SAMPLE_SIZE
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val bounds = Rect(drawable.bounds)
        return try {
            drawable.setBounds(0, 0, side, side)
            drawable.draw(Canvas(bitmap))
            val pixels = IntArray(side * side)
            bitmap.getPixels(pixels, 0, side, 0, 0, side, side)
            NotificationIconMask.needsReplacement(pixels)
        } finally {
            drawable.bounds = bounds
            bitmap.recycle()
        }
    }

    private fun drawGlyph(resources: Resources, glyph: String, width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            density = resources.displayMetrics.densityDpi
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                textSize = height * 0.80f
                val advance = measureText(glyph)
                if (advance > width * 0.86f) textSize *= width * 0.86f / advance
            }
            val bounds = Rect()
            paint.getTextBounds(glyph, 0, glyph.length, bounds)
            Canvas(this).drawText(glyph, width * 0.5f, (height - bounds.top - bounds.bottom) * 0.5f, paint)
        }

    fun refreshVisible() {
        val fields = contract ?: return
        fun visit(view: View) {
            if (fields.view.isInstance(view) && view is ImageView) {
                runCatching {
                    val icon = fields.boundIcon.get(view) ?: return@runCatching
                    if (launcherIcon(view, icon, fields) != null) fields.refresh.invoke(view, false)
                }
            } else if (view is ViewGroup) {
                for (index in 0 until view.childCount) visit(view.getChildAt(index))
            }
        }
        runCatching { WindowInspector.getGlobalWindowViews().forEach(::visit) }.onFailure(Hooks::log)
    }

    fun reset() {
        val fields = contract
        contract = null
        if (fields != null) {
            val views = synchronized(repaired) { repaired.keys.toList() }
            for (view in views) {
                if (view.drawable is Glyph) runCatching { fields.refresh.invoke(view, false) }
            }
        }
        repaired.clear()
        cache.evictAll()
    }
}
