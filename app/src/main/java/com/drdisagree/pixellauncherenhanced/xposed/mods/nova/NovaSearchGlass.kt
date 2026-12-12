package com.drdisagree.pixellauncherenhanced.xposed.mods.nova

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import androidx.core.graphics.ColorUtils
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DRAWER_SEARCH_BACKGROUND
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DRAWER_SEARCH_BLUR_RADIUS
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DRAWER_SEARCH_BLUR_TINT
import com.drdisagree.pixellauncherenhanced.data.common.Constants.SEARCH_BAR_BACKGROUND
import com.drdisagree.pixellauncherenhanced.data.common.Constants.SEARCH_BAR_BLUR_RADIUS
import com.drdisagree.pixellauncherenhanced.data.common.Constants.SEARCH_BAR_BLUR_TINT
import com.drdisagree.pixellauncherenhanced.data.glass.GlassStyle
import com.drdisagree.pixellauncherenhanced.data.glass.GlassTarget
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.mods.toolkit.WallpaperGlass
import com.drdisagree.pixellauncherenhanced.xposed.prefs.XPrefs.Xprefs

/**
 * Liquid glass for Nova Launcher 8.1.1's search bars.
 *
 * Every Nova search bar (home screen, dock and app drawer) is a NovaSearchBarView whose
 * background is jg.w, a drawable that stretches a pre-rendered pill bitmap across its bounds.
 * When glass is on, that drawable's draw() is replaced with glass in the same pill.
 * The app drawer's bar uses Enhanced's "App drawer > Search bar" glass settings; the others use
 * "Search bar".
 */
class NovaSearchGlass(context: Context) : ModPack(context) {

    private class Settings {
        var enabled = false
        var liquid = true
        var blurDp = DEFAULT_BLUR
        var tintPercent = DEFAULT_TINT
        var style = GlassStyle.DEFAULT
    }

    private val drawer = Settings()
    private val home = Settings()
    private val rect = RectF()
    private val hosts: MutableSet<View> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())
    private var logCount = 0

    override fun updatePrefs(vararg key: String) {
        runCatching {
            Xprefs.apply {
                read(drawer, DRAWER_SEARCH_BACKGROUND, DRAWER_SEARCH_BLUR_RADIUS, DRAWER_SEARCH_BLUR_TINT)
                drawer.style = GlassTarget.DRAWER_SEARCH.readStyle(this::getSliderInt, this::getInt)
                read(home, SEARCH_BAR_BACKGROUND, SEARCH_BAR_BLUR_RADIUS, SEARCH_BAR_BLUR_TINT)
                home.style = GlassTarget.SEARCH_BAR.readStyle(this::getSliderInt, this::getInt)
            }
            Log.i(TAG, "search prefs: drawer=${drawer.enabled}/${drawer.liquid} home=${home.enabled}/${home.liquid}")
        }.onFailure { Log.w(TAG, "search glass settings unavailable: $it") }
        hosts.toList().forEach { it.post { it.invalidate() } }
    }

    private fun read(settings: Settings, backgroundKey: String, blurKey: String, tintKey: String) {
        Xprefs.apply {
            val background = getString(backgroundKey, BACKGROUND_OFF) ?: BACKGROUND_OFF
            settings.enabled = background != BACKGROUND_OFF
            settings.liquid = background == BACKGROUND_LIQUID
            settings.blurDp = getSliderInt(blurKey, DEFAULT_BLUR)
            settings.tintPercent = getSliderInt(tintKey, DEFAULT_TINT)
        }
    }

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        val pill = findClass("jg.w", suppressError = true)
        Log.i(TAG, "search bar drawable ${if (pill != null) "FOUND" else "MISSING"}")

        pill.hookMethod("draw")
            .suppressError()
            .runBefore { param ->
                val drawable = param.thisObject as? Drawable ?: return@runBefore
                val canvas = param.args.firstOrNull() as? Canvas ?: return@runBefore
                val host = drawable.callback as? View ?: return@runBefore
                hosts.add(host)
                val settings = if (host.isInDrawer()) drawer else home
                if (!settings.enabled) return@runBefore
                val drawn = runCatching { drawGlass(drawable, host, canvas, settings) }
                    .onFailure { if (logCount++ < 3) Log.e(TAG, "search glass failed", it) }
                    .getOrDefault(false)
                if (drawn) param.result = null
            }
    }

    private fun drawGlass(drawable: Drawable, host: View, canvas: Canvas, settings: Settings): Boolean {
        val bounds = drawable.bounds
        if (bounds.width() < bounds.height()) return false // vertical bar: leave it to Nova

        val pillHeight = drawable.intField("f11688x") ?: return false
        val inset = drawable.intField("A") ?: 0
        val bitmap = drawable.field("F") as? Bitmap ?: return false
        val shadow = drawable.field("I") as? Bitmap ?: bitmap
        val margin = (bitmap.width - (pillHeight + 20)) / 2f
        val sideGap = (shadow.width - bitmap.width) / 2f
        val cornerFactor = drawable.field("f11689y")?.field("f11677d") as? Float ?: 1f
        val fill = drawable.field("f11689y")?.field("f11676c") as? Int ?: Color.BLACK

        val centerY = bounds.exactCenterY()
        rect.set(
            bounds.left + inset + sideGap + margin,
            centerY - pillHeight / 2f,
            bounds.right - inset - sideGap - margin,
            centerY + pillHeight / 2f
        )
        if (rect.width() <= 0f) return false
        val corner = minOf(pillHeight / 2f * cornerFactor, rect.height() / 2f)
        val density = host.resources.displayMetrics.density
        val alpha = drawable.alpha / 255f
        if (alpha <= 0f) return true

        val drawn = WallpaperGlass.draw(
            host = host,
            canvas = canvas,
            rect = rect,
            corner = corner,
            bottomCorner = corner,
            blurRadius = settings.blurDp * density,
            tintColor = ColorUtils.setAlphaComponent(fill, settings.tintPercent.coerceIn(0, 100) * 255 / 100),
            alpha = alpha,
            liquid = settings.liquid,
            style = settings.style
        )
        if (logCount < 4) {
            logCount++
            Log.i(TAG, "search glass drawn=$drawn drawer=${host.isInDrawer()} rect=$rect corner=$corner fill=${Integer.toHexString(fill)}")
        }
        return drawn
    }

    private fun View.isInDrawer(): Boolean {
        var current: Any? = this
        while (current is View) {
            val name = current.javaClass.name
            if (name.endsWith("AllAppsContainerView") || name.endsWith("NovaAppDrawerSearchBar")) return true
            current = current.parent
        }
        return false
    }

    private fun Any.field(name: String): Any? = runCatching {
        var type: Class<*>? = javaClass
        while (type != null) {
            runCatching { return@runCatching type!!.getDeclaredField(name).apply { isAccessible = true }.get(this) }
                .onSuccess { return it }
            type = type.superclass
        }
        null
    }.getOrNull()

    private fun Any.intField(name: String): Int? = field(name) as? Int

    companion object {
        private const val TAG = "NovaGlass"
        private const val DEFAULT_BLUR = 5
        private const val DEFAULT_TINT = 40
        private const val BACKGROUND_OFF = "off"
        private const val BACKGROUND_LIQUID = "liquid"
    }
}
