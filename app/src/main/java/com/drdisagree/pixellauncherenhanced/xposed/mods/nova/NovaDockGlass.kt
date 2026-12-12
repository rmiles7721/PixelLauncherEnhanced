package com.drdisagree.pixellauncherenhanced.xposed.mods.nova

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_BACKGROUND
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_BLUR_CORNER
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_BLUR_MARGIN
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_BLUR_PADDING_BOTTOM
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_BLUR_PADDING_TOP
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_BLUR_RADIUS
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_BLUR_TINT
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_BLUR_TINT_COLOR
import com.drdisagree.pixellauncherenhanced.data.glass.GlassStyle
import com.drdisagree.pixellauncherenhanced.data.glass.GlassTarget
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.mods.toolkit.WallpaperGlass
import com.drdisagree.pixellauncherenhanced.xposed.prefs.XPrefs.Xprefs

/**
 * Liquid glass behind Nova Launcher 8.1.1's dock, using Enhanced's "Glass and blur > Dock" settings.
 *
 * Nova's dock is com.teslacoilsw.launcher.Hotseat (a paged view of CellLayouts). The glass is
 * drawn at the start of Hotseat.dispatchDraw(), sized to the row of dock icons plus Enhanced's
 * dock padding and margin, and kept above the navigation bar.
 */
class NovaDockGlass(context: Context) : ModPack(context) {

    private val rect = RectF()
    private val hosts: MutableSet<View> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())
    private val location = IntArray(2)
    private var logCount = 0
    private var lastDrawn: Boolean? = null
    private var foundIcon = false

    private var enabled = true
    private var liquid = true
    private var blurDp = DEFAULT_BLUR
    private var tintPercent = DEFAULT_TINT
    private var tintWidgetColor = false
    private var cornerDp = DEFAULT_CORNER
    private var marginDp = DEFAULT_MARGIN
    private var paddingTopDp = DEFAULT_PADDING
    private var paddingBottomDp = DEFAULT_PADDING
    private var style = GlassStyle.DEFAULT

    override fun updatePrefs(vararg key: String) {
        runCatching {
            Xprefs.apply {
                val background = getString(DOCK_BACKGROUND, BACKGROUND_LIQUID) ?: BACKGROUND_LIQUID
                enabled = background != BACKGROUND_OFF
                liquid = background == BACKGROUND_LIQUID
                blurDp = getSliderInt(DOCK_BLUR_RADIUS, DEFAULT_BLUR)
                tintPercent = getSliderInt(DOCK_BLUR_TINT, DEFAULT_TINT)
                tintWidgetColor = getString(DOCK_BLUR_TINT_COLOR, TINT_FOLDER) == TINT_WIDGET
                cornerDp = getSliderInt(DOCK_BLUR_CORNER, DEFAULT_CORNER)
                marginDp = getSliderInt(DOCK_BLUR_MARGIN, DEFAULT_MARGIN)
                paddingTopDp = getSliderInt(DOCK_BLUR_PADDING_TOP, DEFAULT_PADDING)
                paddingBottomDp = getSliderInt(DOCK_BLUR_PADDING_BOTTOM, DEFAULT_PADDING)
                style = GlassTarget.DOCK.readStyle(this::getSliderInt, this::getInt)
            }
            Log.i(TAG, "prefs: background=$enabled/$liquid blur=$blurDp tint=$tintPercent corner=$cornerDp margin=$marginDp pad=$paddingTopDp/$paddingBottomDp style=$style")
        }.onFailure { Log.w(TAG, "using default dock glass settings: $it") }
        // Apply slider changes immediately.
        hosts.toList().forEach { it.post { it.invalidate() } }
    }

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        val hotseat = findClass("com.teslacoilsw.launcher.Hotseat", suppressError = true)
        Log.i(TAG, "Hotseat class ${if (hotseat != null) "FOUND" else "MISSING"}")

        hotseat.hookMethod("dispatchDraw")
            .suppressError()
            .runBefore { param ->
                val view = param.thisObject as? ViewGroup ?: return@runBefore
                hosts.add(view)
                if (!enabled) return@runBefore
                val canvas = param.args.firstOrNull() as? Canvas ?: return@runBefore
                runCatching { drawGlass(view, canvas) }
                    .onFailure { if (logCount++ < 3) Log.e(TAG, "dock glass failed", it) }
            }
    }

    private fun drawGlass(hotseat: ViewGroup, canvas: Canvas) {
        val density = hotseat.resources.displayMetrics.density
        if (!iconBounds(hotseat, rect)) return
        val iconRect = if (logCount < 6) RectF(rect) else null

        // Vertical: icon row plus padding, never below the navigation bar.
        val navLimit = navigationBarTop(hotseat)
        // Keep the icons centred: if there isn't room for the full bottom padding
        // above the screen edge, shrink the top padding by the same amount.
        val wantBottom = paddingBottomDp * density
        val roomBelow = (navLimit - rect.bottom).coerceAtLeast(0f)
        val cut = (wantBottom - roomBelow).coerceAtLeast(0f)
        rect.bottom += wantBottom - cut
        rect.top -= (paddingTopDp * density - cut).coerceAtLeast(MIN_PAD_DP * density)

        // Horizontal: full dock width minus the margin.
        val margin = marginDp * density
        rect.left = hotseat.scrollX + margin
        rect.right = hotseat.scrollX + hotseat.width - margin
        if (rect.width() <= 0f || rect.height() <= 0f) return

        val corner = cornerDp * density
        val drawn = WallpaperGlass.draw(
            host = hotseat,
            canvas = canvas,
            rect = rect,
            corner = corner,
            bottomCorner = corner,
            blurRadius = blurDp * density,
            tintColor = tintColor(hotseat),
            liquid = liquid,
            style = style
        )
        if (logCount < 6 && drawn != lastDrawn) {
            logCount++
            Log.i(TAG, "dock glass drawn=$drawn icons=$iconRect rect=$rect navLimit=$navLimit hotseat=${hotseat.width}x${hotseat.height} blur=$blurDp tint=$tintPercent corner=$cornerDp liquid=$liquid refraction=${style.refraction} | ${WallpaperGlass.debugState()}")
        }
        lastDrawn = drawn
    }

    /** Union of the dock icons on the current page, in Hotseat coordinates. */
    private fun iconBounds(hotseat: ViewGroup, out: RectF): Boolean {
        val page = currentPage(hotseat) ?: return false
        foundIcon = false
        out.setEmpty()
        collectIcons(page, page.left.toFloat(), page.top.toFloat(), out, 0)
        return foundIcon
    }

    private fun currentPage(hotseat: ViewGroup): View? {
        val center = hotseat.scrollX + hotseat.width / 2
        for (i in 0 until hotseat.childCount) {
            val child = hotseat.getChildAt(i)
            if (child.visibility == View.VISIBLE && center >= child.left && center < child.right) return child
        }
        return if (hotseat.childCount > 0) hotseat.getChildAt(0) else null
    }

    private fun collectIcons(view: View, x: Float, y: Float, out: RectF, depth: Int) {
        if (view is ViewGroup && view !is TextView && depth < MAX_DEPTH && view.childCount > 0) {
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i)
                if (child.visibility != View.VISIBLE || child.width == 0 || child.height == 0) continue
                collectIcons(child, x + child.left - view.scrollX, y + child.top - view.scrollY, out, depth + 1)
            }
            return
        }
        if (depth == 0) return
        if (!foundIcon) {
            out.set(x, y, x + view.width, y + view.height)
            foundIcon = true
        } else {
            out.union(x, y, x + view.width, y + view.height)
        }
    }

    private fun navigationBarTop(hotseat: View): Float {
        // Nova's dock icons sit inside the gesture area, so only stay off the screen edge.
        val navBottom = (MIN_BOTTOM_GAP_DP * hotseat.resources.displayMetrics.density).toInt()
        hotseat.getLocationInWindow(location)
        return (hotseat.rootView.height - navBottom - location[1]).toFloat() + hotseat.scrollY
    }

    private fun tintColor(view: View): Int {
        val night = (view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val base = runCatching {
            view.context.getColor(
                if (tintWidgetColor) {
                    if (night) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50
                } else {
                    if (night) android.R.color.system_neutral1_800 else android.R.color.system_neutral1_100
                }
            )
        }.getOrDefault(if (night) Color.BLACK else Color.WHITE)
        return ColorUtils.setAlphaComponent(base, tintPercent.coerceIn(0, 100) * 255 / 100)
    }

    companion object {
        private const val TAG = "NovaGlass"
        private const val MAX_DEPTH = 3
        private const val MIN_BOTTOM_GAP_DP = 4f
        private const val MIN_PAD_DP = 4f
        private const val DEFAULT_BLUR = 5
        private const val DEFAULT_TINT = 40
        private const val DEFAULT_CORNER = 28
        private const val DEFAULT_MARGIN = 12
        private const val DEFAULT_PADDING = 12
        private const val BACKGROUND_OFF = "off"
        private const val BACKGROUND_LIQUID = "liquid"
        private const val TINT_FOLDER = "folder"
        private const val TINT_WIDGET = "widget"
    }
}
