package com.drdisagree.pixellauncherenhanced.xposed.mods.nova

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.View
import androidx.core.graphics.ColorUtils
import com.drdisagree.pixellauncherenhanced.data.common.Constants.FOLDER_BACKGROUND
import com.drdisagree.pixellauncherenhanced.data.common.Constants.FOLDER_BACKGROUND_BLUR
import com.drdisagree.pixellauncherenhanced.data.common.Constants.FOLDER_BACKGROUND_OPACITY
import com.drdisagree.pixellauncherenhanced.data.glass.GlassStyle
import com.drdisagree.pixellauncherenhanced.data.glass.GlassTarget
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.mods.toolkit.WallpaperGlass
import com.drdisagree.pixellauncherenhanced.xposed.prefs.XPrefs.Xprefs

/**
 * Liquid glass behind Nova Launcher 8.1.1's open folder window, using Enhanced's
 * "Folders" glass settings.
 *
 * Nova keeps Launcher3's com.android.launcher3.folder.Folder. Its dispatchDraw() fills the
 * window with the colour of its GradientDrawable background; for the duration of that call the
 * colour is made transparent and the glass is drawn in its place, tinted with Nova's own folder
 * colour at Enhanced's folder opacity.
 */
class NovaFolderGlass(context: Context) : ModPack(context) {

    private val rect = RectF()
    private val outline = Outline()
    private val outlineRect = Rect()
    private val saved = ThreadLocal<Pair<GradientDrawable, Pair<ColorStateList?, Drawable.Callback?>>?>()
    private var logCount = 0

    private var enabled = false
    private var liquid = true
    private var blurDp = DEFAULT_BLUR
    private var opacityPercent = DEFAULT_TINT
    private var style = GlassStyle.DEFAULT

    override fun updatePrefs(vararg key: String) {
        runCatching {
            Xprefs.apply {
                val background = getString(FOLDER_BACKGROUND, BACKGROUND_OFF) ?: BACKGROUND_OFF
                enabled = background != BACKGROUND_OFF
                liquid = background == BACKGROUND_LIQUID
                blurDp = getSliderInt(FOLDER_BACKGROUND_BLUR, DEFAULT_BLUR)
                opacityPercent = getSliderInt(FOLDER_BACKGROUND_OPACITY, DEFAULT_TINT)
                style = GlassTarget.FOLDERS.readStyle(this::getSliderInt, this::getInt)
            }
            Log.i(TAG, "folder prefs: background=$enabled/$liquid blur=$blurDp opacity=$opacityPercent")
        }.onFailure { Log.w(TAG, "folder glass settings unavailable: $it") }
    }

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        val folder = findClass("com.android.launcher3.folder.Folder", suppressError = true)
        Log.i(TAG, "Folder class ${if (folder != null) "FOUND" else "MISSING"}")

        folder.hookMethod("dispatchDraw")
            .suppressError()
            .runBefore { param ->
                saved.set(null)
                if (!enabled) return@runBefore
                val view = param.thisObject as? View ?: return@runBefore
                val canvas = param.args.firstOrNull() as? Canvas ?: return@runBefore
                runCatching { drawGlass(view, canvas) }
                    .onFailure { if (logCount++ < 3) Log.e(TAG, "folder glass failed", it) }
            }
            .runAfter {
                // Put Nova's folder colour back without triggering another redraw.
                val (drawable, state) = saved.get() ?: return@runAfter
                saved.set(null)
                drawable.callback = null
                drawable.setColor(state.first)
                drawable.callback = state.second
            }
    }

    private fun drawGlass(folder: View, canvas: Canvas) {
        val background = folder.background as? GradientDrawable ?: return
        val color = background.color
        val base = color?.defaultColor ?: Color.TRANSPARENT
        // Nova's "no background" folder style: leave it alone.
        if (Color.alpha(base) == 0) return

        val radius: Float
        val provider = folder.outlineProvider
        if (provider != null) {
            outline.setEmpty()
            provider.getOutline(folder, outline)
            if (!outline.getRect(outlineRect) || outlineRect.isEmpty) return
            rect.set(outlineRect)
            radius = outline.radius
        } else {
            val bounds = background.bounds
            if (bounds.isEmpty) rect.set(0f, 0f, folder.width.toFloat(), folder.height.toFloat())
            else rect.set(bounds)
            radius = background.cornerRadius
        }
        if (rect.width() <= 0f || rect.height() <= 0f) return
        val corner = minOf(radius, minOf(rect.width(), rect.height()) / 2f)

        val density = folder.resources.displayMetrics.density
        val tint = ColorUtils.setAlphaComponent(base, opacityPercent.coerceIn(0, 100) * 255 / 100)
        val drawn = WallpaperGlass.draw(
            host = folder,
            canvas = canvas,
            rect = rect,
            corner = corner,
            bottomCorner = corner,
            blurRadius = blurDp * density,
            tintColor = tint,
            liquid = liquid,
            style = style
        )
        if (logCount < 4) {
            logCount++
            Log.i(TAG, "folder glass drawn=$drawn rect=$rect corner=$corner color=${Integer.toHexString(base)}")
        }
        if (!drawn) return

        // Hide Nova's solid fill for this frame.
        val callback = background.callback
        background.callback = null
        background.setColor(Color.TRANSPARENT)
        background.callback = callback
        saved.set(background to (color to callback))
    }

    companion object {
        private const val TAG = "NovaGlass"
        private const val DEFAULT_BLUR = 5
        private const val DEFAULT_TINT = 40
        private const val BACKGROUND_OFF = "off"
        private const val BACKGROUND_LIQUID = "liquid"
    }
}
