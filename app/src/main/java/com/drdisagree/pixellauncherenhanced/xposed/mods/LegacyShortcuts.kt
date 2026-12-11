package com.drdisagree.pixellauncherenhanced.xposed.mods

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Process
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.reflection.callMethod
import com.drdisagree.pixellauncherenhanced.xposed.reflection.callStaticMethod
import com.drdisagree.pixellauncherenhanced.xposed.reflection.getField
import com.drdisagree.pixellauncherenhanced.xposed.reflection.setField
import com.drdisagree.pixellauncherenhanced.xposed.mods.toolkit.log

/**
 * Brings back legacy (pre-Oreo, ACTION_CREATE_SHORTCUT / EXTRA_SHORTCUT_INTENT) shortcuts,
 * e.g. Tasker's "Task Shortcut".
 *
 * Recent Launcher3 dropped them in two places:
 *  1. Launcher.completeAddShortcut() only accepts a PinItemRequest, so a legacy
 *     result is discarded ("Unable to parse a valid shortcut result").
 *  2. ItemInflater.inflateItem() has no branch for ITEM_TYPE_SHORTCUT, so legacy
 *     items that are still in the database are loaded but never drawn.
 */
@Suppress("DEPRECATION")
class LegacyShortcuts(context: Context) : ModPack(context) {

    private val pendingLegacyResult = ThreadLocal<Intent?>()

    override fun updatePrefs(vararg key: String) {}

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        hookShortcutCreation()
        hookShortcutInflation()
    }

    // 1. Accept legacy results when a shortcut is created from the widget picker.
    private fun hookShortcutCreation() {
        findClass("com.android.launcher3.Launcher", suppressError = true)
            .hookMethod("completeAddShortcut")
            .suppressError()
            .runAround(
                before = { param ->
                    val data = param.args.firstOrNull() as? Intent
                    val isLegacy = data != null &&
                            data.getParcelableExtra<LauncherApps.PinItemRequest>(LauncherApps.EXTRA_PIN_ITEM_REQUEST) == null &&
                            data.getParcelableExtra<Intent>(Intent.EXTRA_SHORTCUT_INTENT) != null
                    pendingLegacyResult.set(if (isLegacy) data else null)
                },
                after = { pendingLegacyResult.set(null) }
            )

        findClass("com.android.launcher3.pm.PinRequestHelper", suppressError = true)
            .hookMethod("createWorkspaceItemFromPinItemRequest")
            .suppressError()
            .runAfter { param ->
                if (param.result != null) return@runAfter
                val data = pendingLegacyResult.get() ?: return@runAfter
                val context = param.args.firstOrNull() as? Context ?: mContext
                runCatching { buildLegacyItem(context, data) }
                    .onSuccess { param.result = it }
                    .onFailure { log(TAG, "Legacy shortcut not created: $it") }
            }
    }

    private fun buildLegacyItem(context: Context, data: Intent): Any? {
        val target = data.getParcelableExtra<Intent>(Intent.EXTRA_SHORTCUT_INTENT) ?: return null
        val title = data.getStringExtra(Intent.EXTRA_SHORTCUT_NAME) ?: ""

        val info = findClass("com.android.launcher3.model.data.WorkspaceItemInfo")!!
            .getDeclaredConstructor().newInstance()
        info.setField("itemType", ITEM_TYPE_SHORTCUT)
        info.setField("title", title)
        info.setField("contentDescription", title)
        info.setField("intent", target)
        info.setField("user", Process.myUserHandle())
        info.setField("bitmap", iconFor(context, data))
        return info
    }

    private fun iconFor(context: Context, data: Intent): Any {
        val drawable: Drawable? = runCatching {
            data.getParcelableExtra<Bitmap>(Intent.EXTRA_SHORTCUT_ICON)
                ?.let { BitmapDrawable(context.resources, it) }
                ?: data.getParcelableExtra<Intent.ShortcutIconResource>(Intent.EXTRA_SHORTCUT_ICON_RESOURCE)?.let { res ->
                    val pkgRes = context.packageManager.getResourcesForApplication(res.packageName)
                    val id = pkgRes.getIdentifier(res.resourceName, null, null)
                    if (id != 0) pkgRes.getDrawable(id, null) else null
                }
        }.getOrNull()

        if (drawable != null) {
            runCatching {
                val factory = findClass("com.android.launcher3.icons.LauncherIcons")
                    .callStaticMethod("obtain", context)
                try {
                    return factory.callMethod("createBadgedIconBitmap", drawable)!!
                } finally {
                    runCatching { factory.callMethod("close") }
                }
            }
        }

        // Fallback: the launcher's default icon.
        val iconCache = findClass("com.android.launcher3.LauncherAppState")
            .callStaticMethod("getInstance", context)
            .callMethod("getIconCache")
        return iconCache.callMethod("getDefaultIcon", Process.myUserHandle())!!
    }

    // 2. Draw legacy items (they are inflated exactly like app icons; the type is restored afterwards).
    private fun hookShortcutInflation() {
        findClass("com.android.launcher3.util.ItemInflater", suppressError = true)
            .hookMethod("inflateItem")
            .suppressError()
            .runAround(
                before = { param ->
                    val item = param.args.firstOrNull() ?: return@runAround
                    if (item.getField("itemType") == ITEM_TYPE_SHORTCUT) {
                        item.setField("itemType", ITEM_TYPE_APPLICATION)
                        param.setObjectExtra(KEY_RESTORE_TYPE, true)
                    }
                },
                after = { param ->
                    if (param.getObjectExtra(KEY_RESTORE_TYPE) == true) {
                        param.args.firstOrNull()?.setField("itemType", ITEM_TYPE_SHORTCUT)
                    }
                }
            )
    }

    companion object {
        private const val TAG = "PLE LegacyShortcuts"
        private const val ITEM_TYPE_APPLICATION = 0
        private const val ITEM_TYPE_SHORTCUT = 1
        private const val KEY_RESTORE_TYPE = "pleLegacyShortcutType"
    }
}
