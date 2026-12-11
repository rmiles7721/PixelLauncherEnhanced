package com.drdisagree.pixellauncherenhanced.xposed.mods

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Process
import android.util.Log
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
        reportHookTargets()
        hookDiagnostics()
        hookDirectConfigLaunch()
        hookShortcutCreation()
        hookShortcutInflation()
    }

    // Quickstep starts shortcut config activities through ProxyActivityStarter in a separate task.
    // When the launcher resumes while that request is pending (handlePendingActivityRequest) it
    // reports RESULT_CANCELED and clears the proxy task, killing the config app mid-flow
    // (Tasker then shows "Data blocked..."). Start CREATE_SHORTCUT activities directly instead,
    // like Launcher3 without Quickstep (and Nova) do.
    private fun hookDirectConfigLaunch() {
        findClass("com.android.launcher3.uioverrides.QuickstepLauncher", suppressError = true)
            .hookMethod("startActivityForResult")
            .suppressError()
            .runBefore { param ->
                val intent = param.args.getOrNull(0) as? Intent ?: return@runBefore
                val requestCode = param.args.getOrNull(1) as? Int ?: return@runBefore
                if (intent.action != Intent.ACTION_CREATE_SHORTCUT || requestCode == -1) return@runBefore
                val activity = param.thisObject as? android.app.Activity ?: return@runBefore
                val options = param.args.getOrNull(2) as? android.os.Bundle
                runCatching {
                    val started = activity.startActivityIfNeeded(intent, requestCode, options)
                    Log.i(TAG, "CREATE_SHORTCUT started directly (started=$started) ${describe(intent)}")
                    param.result = null
                }.onFailure { Log.e(TAG, "direct CREATE_SHORTCUT launch failed, using proxy", it) }
            }
    }

    // Diagnostics: report which Launcher3 methods exist in this Pixel Launcher build.
    private fun reportHookTargets() {
        val targets = mapOf(
            "com.android.launcher3.Launcher" to listOf("completeAddShortcut", "onActivityResult", "handleActivityResult", "completeAdd"),
            "com.android.launcher3.pm.PinRequestHelper" to listOf("createWorkspaceItemFromPinItemRequest"),
            "com.android.launcher3.util.ItemInflater" to listOf("inflateItem", "createShortcut"),
            "com.android.launcher3.proxy.StartActivityParams" to listOf("deliverResult")
        )
        targets.forEach { (cls, methods) ->
            val c = findClass(cls, suppressError = true)
            if (c == null) {
                Log.i(TAG, "class missing: $cls")
            } else {
                val found = c.declaredMethods.map { it.name }.toSet()
                methods.forEach { m -> Log.i(TAG, "$cls.$m ${if (m in found) "FOUND" else "MISSING"}") }
            }
        }
    }

    private fun describe(intent: Intent?): String =
        if (intent == null) "null" else "action=${intent.action} extras=${intent.extras?.keySet()}"

    private fun hookDiagnostics() {
        findClass("com.android.launcher3.proxy.StartActivityParams", suppressError = true)
            .hookMethod("deliverResult").suppressError().runBefore { param ->
                Log.i(TAG, "deliverResult res=${param.args.getOrNull(1)} data=${describe(param.args.getOrNull(2) as? Intent)}")
            }
    }

    // 1. Accept legacy results when a shortcut is created from the widget picker.
    private fun hookShortcutCreation() {
        // Pixel Launcher passes the CREATE_SHORTCUT result from handleActivityResult straight to
        // PinRequestHelper (completeAddShortcut is not always on the path), so flag it here.
        val launcher = findClass("com.android.launcher3.Launcher", suppressError = true)
        listOf("onActivityResult", "handleActivityResult", "completeAddShortcut").forEach { name ->
            launcher.hookMethod(name)
                .suppressError()
                .runAround(
                    before = { param ->
                        val data = param.args.firstOrNull { it is Intent } as? Intent
                        Log.i(TAG, "$name args=${param.args.map { if (it is Intent) describe(it) else it?.javaClass?.simpleName ?: "null" }} res=${param.args.getOrNull(1)}")
                        if (data != null && isLegacyResult(data)) {
                            Log.i(TAG, "$name: legacy shortcut result ${describe(data)}")
                            pendingLegacyResult.set(data)
                        }
                    },
                    after = { if (name == "onActivityResult") pendingLegacyResult.set(null) }
                )
        }

        findClass("com.android.launcher3.pm.PinRequestHelper", suppressError = true)
            .hookMethod("createWorkspaceItemFromPinItemRequest")
            .suppressError()
            .runAfter { param ->
                Log.i(TAG, "createWorkspaceItemFromPinItemRequest result=${param.result} pendingLegacy=${pendingLegacyResult.get() != null}")
                if (param.result != null) return@runAfter
                val data = pendingLegacyResult.get() ?: return@runAfter
                val context = param.args.firstOrNull() as? Context ?: mContext
                pendingLegacyResult.set(null)
                runCatching { buildLegacyItem(context, data) }
                    .onSuccess { Log.i(TAG, "legacy item built: $it"); param.result = it }
                    .onFailure { Log.e(TAG, "Legacy shortcut not created", it); log(TAG, "Legacy shortcut not created: $it") }
            }
    }

    private fun isLegacyResult(data: Intent): Boolean =
        data.getParcelableExtra<LauncherApps.PinItemRequest>(LauncherApps.EXTRA_PIN_ITEM_REQUEST) == null &&
                data.getParcelableExtra<Intent>(Intent.EXTRA_SHORTCUT_INTENT) != null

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
        private const val TAG = "PLELegacy"
        private const val ITEM_TYPE_APPLICATION = 0
        private const val ITEM_TYPE_SHORTCUT = 1
        private const val KEY_RESTORE_TYPE = "pleLegacyShortcutType"
    }
}
