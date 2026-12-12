package com.drdisagree.pixellauncherenhanced.xposed.mods.nova

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import com.drdisagree.pixellauncherenhanced.data.glass.GlassStyle
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.mods.toolkit.WallpaperGlass

/**
 * Liquid glass behind Nova Launcher 8.1.1's dock.
 *
 * Nova's dock is com.teslacoilsw.launcher.Hotseat. When "Dock background" is enabled in Nova,
 * its background drawable is the obfuscated field I0 (type gg.h) and is drawn at the start of
 * Hotseat.dispatchDraw(). We draw the glass first, inside the same bounds, so Nova's own
 * background (set its colour to mostly transparent in Nova) acts as a tint on top of the glass.
 * If Nova's dock background is off, the glass fills the whole dock.
 */
class NovaDockGlass(context: Context) : ModPack(context) {

    private val rect = RectF()
    private val bounds = Rect()
    private var logged = false
    private var lastDrawn: Boolean? = null
    private var failCount = 0
    private var logCount = 0

    override fun updatePrefs(vararg key: String) {}

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        val hotseat = findClass("com.teslacoilsw.launcher.Hotseat", suppressError = true)
        Log.i(TAG, "Hotseat class ${if (hotseat != null) "FOUND" else "MISSING"}")

        hotseat.hookMethod("dispatchDraw")
            .suppressError()
            .runBefore { param ->
                val view = param.thisObject as? View ?: return@runBefore
                val canvas = param.args.firstOrNull() as? Canvas ?: return@runBefore
                runCatching { drawGlass(view, canvas) }
                    .onFailure { if (!logged) { logged = true; Log.e(TAG, "dock glass failed", it) } }
            }
    }

    private fun drawGlass(view: View, canvas: Canvas) {
        val background = runCatching {
            view.javaClass.getDeclaredField(BACKGROUND_FIELD).apply { isAccessible = true }.get(view) as? Drawable
        }.getOrNull()

        if (background != null) {
            bounds.set(background.bounds)
        } else {
            bounds.set(0, 0, view.width, view.height)
        }
        if (bounds.isEmpty) return

        val density = view.resources.displayMetrics.density
        val inset = MARGIN_DP * density
        rect.set(bounds)
        if (background == null) rect.inset(inset, inset)
        rect.offset(view.scrollX.toFloat(), view.scrollY.toFloat())

        val corner = CORNER_DP * density
        val drawn = WallpaperGlass.draw(
            host = view,
            canvas = canvas,
            rect = rect,
            corner = corner,
            bottomCorner = corner,
            blurRadius = BLUR_DP * density,
            tintColor = TINT_COLOR,
            liquid = true,
            style = GlassStyle.DEFAULT
        )
        if (!drawn) failCount++
        if (logCount < 12 && (drawn != lastDrawn || (!drawn && failCount % 40 == 1))) {
            logCount++
            Log.i(TAG, "dock glass drawn=$drawn fails=$failCount rect=$rect novaBackground=${background != null} ${WallpaperGlass.debugState()}")
        }
        lastDrawn = drawn
    }

    companion object {
        private const val TAG = "NovaGlass"
        private const val BACKGROUND_FIELD = "I0"
        private const val CORNER_DP = 28f
        private const val BLUR_DP = 12f
        private const val MARGIN_DP = 12f
        private const val TINT_COLOR = 0x14FFFFFF
    }
}
