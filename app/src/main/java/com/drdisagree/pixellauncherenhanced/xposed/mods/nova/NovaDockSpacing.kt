package com.drdisagree.pixellauncherenhanced.xposed.mods.nova

import android.content.Context
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_BOTTOM_SPACING
import com.drdisagree.pixellauncherenhanced.data.common.Constants.DOCK_TOP_SPACING
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.mods.LauncherUtils.Companion.reloadLauncher
import com.drdisagree.pixellauncherenhanced.xposed.mods.toolkit.Helpers.toPx
import com.drdisagree.pixellauncherenhanced.xposed.prefs.XPrefs.Xprefs

/**
 * Enhanced's Dock "Bottom spacing" and "Top spacing" for Nova Launcher 8.1.1.
 *
 * Nova sizes its dock and home screen in j(Rect) (setInsets) on com.teslacoilsw.launcher.Hotseat
 * and com.android.launcher3.Workspace. After Nova has done that:
 *  - bottom spacing makes the dock taller with extra space below the icons, lifting them up;
 *  - the home screen's bottom padding grows by both values, so its grid stays clear of the
 *    raised dock and gets the extra gap above it.
 * Like in Pixel Launcher, changing either slider restarts the launcher.
 */
class NovaDockSpacing(context: Context) : ModPack(context) {

    private var bottomDp = 0
    private var topDp = 0

    override fun updatePrefs(vararg key: String) {
        runCatching {
            bottomDp = Xprefs.getSliderInt(DOCK_BOTTOM_SPACING, 0)
            topDp = Xprefs.getSliderInt(DOCK_TOP_SPACING, 0)
        }
        when (key.firstOrNull()) {
            DOCK_BOTTOM_SPACING, DOCK_TOP_SPACING -> reloadLauncher(mContext)
        }
    }

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        findClass("com.teslacoilsw.launcher.Hotseat", suppressError = true)
            .hookMethod("j")
            .suppressError()
            .runAfter { param ->
                val hotseat = param.thisObject as View
                if (bottomDp == 0 || !hotseat.isBottomDock()) return@runAfter
                val extra = mContext.toPx(bottomDp)
                val params = hotseat.layoutParams as FrameLayout.LayoutParams
                params.height = (params.height + extra).coerceAtLeast(0)
                hotseat.setPadding(
                    hotseat.paddingLeft, hotseat.paddingTop, hotseat.paddingRight,
                    (hotseat.paddingBottom + extra).coerceAtLeast(0)
                )
                hotseat.layoutParams = params
                Log.i(TAG, "dock spacing: bottom=${bottomDp}dp height=${params.height}")
            }

        findClass("com.android.launcher3.Workspace", suppressError = true)
            .hookMethod("j")
            .suppressError()
            .runAfter { param ->
                val workspace = param.thisObject as View
                if (bottomDp == 0 && topDp == 0) return@runAfter
                // Nova's vertical (side) dock in landscape: leave the home screen alone.
                if (workspace.javaClass.getDeclaredField("Z0").apply { isAccessible = true }.getBoolean(workspace)) {
                    return@runAfter
                }
                val extra = mContext.toPx(bottomDp) + mContext.toPx(topDp)
                workspace.setPadding(
                    workspace.paddingLeft, workspace.paddingTop, workspace.paddingRight,
                    (workspace.paddingBottom + extra).coerceAtLeast(0)
                )
                Log.i(TAG, "dock spacing: workspace bottom padding=${workspace.paddingBottom}")
            }
    }

    private fun View.isBottomDock(): Boolean {
        val params = layoutParams as? FrameLayout.LayoutParams ?: return false
        return params.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.BOTTOM && params.height > 0
    }

    companion object {
        private const val TAG = "NovaGlass"
    }
}
