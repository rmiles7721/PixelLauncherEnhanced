package com.drdisagree.pixellauncherenhanced.xposed.mods.nova

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Process
import android.os.UserHandle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.drdisagree.pixellauncherenhanced.R
import com.drdisagree.pixellauncherenhanced.data.common.Constants.POPUP_KILL_APP
import com.drdisagree.pixellauncherenhanced.data.common.Constants.POPUP_UNINSTALL_APP
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.core.ModuleRuntime.modRes
import com.drdisagree.pixellauncherenhanced.xposed.core.RootProxyClient.enqueueProxyCommand
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.prefs.XPrefs.Xprefs
import java.util.WeakHashMap

/**
 * Enhanced's "Kill app" and "Uninstall" long-press popup options, in Nova Launcher 8.1.1.
 *
 * Nova's PopupContainerWithArrow adds each system shortcut (App info, Widgets, ...) with
 * r0(layoutRes, parent, shortcut). The layout and parent Nova used for its list-style shortcuts
 * are recorded, and once s0() has built the popup, matching rows are added for the enabled
 * options. The long-pressed item is the popup's A0 field: e() is its component, L its user.
 */
class NovaPopupActions(context: Context) : ModPack(context) {

    private enum class Action(val iconRes: Int, val labelRes: Int) {
        KILL(R.drawable.ic_kill_app, R.string.kill_app),
        UNINSTALL(R.drawable.ic_uninstall, R.string.uninstall_app)
    }

    private var killApp = false
    private var uninstallApp = false
    private val rowTemplates = WeakHashMap<Any, Pair<Int, ViewGroup>>()
    private val iconRows = WeakHashMap<Any, View>()

    override fun updatePrefs(vararg key: String) {
        runCatching {
            killApp = Xprefs.getBoolean(POPUP_KILL_APP, false)
            uninstallApp = Xprefs.getBoolean(POPUP_UNINSTALL_APP, false)
        }
    }

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        val popupClass = findClass("com.android.launcher3.popup.PopupContainerWithArrow", suppressError = true)
        val widgetsShortcut = findClass("s7.s", suppressError = true)

        popupClass.hookMethod("r0")
            .suppressError()
            .runAfter { param ->
                val shortcut = param.args.getOrNull(2)
                if (widgetsShortcut?.isInstance(shortcut) == true) return@runAfter // icon-only header item
                val layout = param.args.getOrNull(0) as? Int ?: return@runAfter
                val parent = param.args.getOrNull(1) as? ViewGroup ?: return@runAfter
                rowTemplates[param.thisObject] = layout to parent
                (param.result as? View)?.let { iconRows[param.thisObject] = it }
            }

        popupClass.hookMethod("s0")
            .suppressError()
            .runAfter { param ->
                if (!killApp && !uninstallApp) return@runAfter
                runCatching { addActions(param.thisObject as View) }
                    .onFailure { Log.e(TAG, "popup actions failed", it) }
            }
    }

    private fun addActions(popup: View) {
        val (layout, parent) = rowTemplates.remove(popup) ?: return
        val template = iconRows.remove(popup)
        val item = popup.field("A0") ?: return
        val component = runCatching { item.javaClass.getMethod("e").invoke(item) as? ComponentName }.getOrNull() ?: return
        val packageName = component.packageName
        if (packageName == mContext.packageName) return
        val user = item.field("L") as? UserHandle ?: Process.myUserHandle()

        val actions = buildList {
            if (killApp) add(Action.KILL)
            if (uninstallApp && isUninstallable(packageName, user)) add(Action.UNINSTALL)
        }
        actions.forEach { action ->
            val row = LayoutInflater.from(parent.context).inflate(layout, parent, false)
            dress(row, template, action)
            row.setOnClickListener {
                perform(action, popup.context, packageName, user, item)
                closePopups(popup.context)
            }
            parent.addView(row)
        }
    }

    /** Make a freshly inflated row look like Nova's own: icon, label and tint. */
    private fun dress(row: View, template: View?, action: Action) {
        val icon: Drawable = modRes.getDrawable(action.iconRes, null).mutate()
        val label = modRes.getString(action.labelRes)
        if (row is ImageView) {
            row.setImageDrawable(icon)
            row.imageTintList = (template as? ImageView)?.imageTintList
            row.contentDescription = label
            row.tooltipText = label
            return
        }
        // DeepShortcutView: y = label view, z = icon view.
        val iconView = row.field("z") as? View
        val textView = row.field("y") as? TextView
        iconView?.background = icon
        iconView?.backgroundTintList = (template?.field("z") as? View)?.backgroundTintList
            ?: ColorStateList.valueOf((textView?.currentTextColor ?: 0))
        textView?.text = label
        row.contentDescription = label
        // Nova colours the divider/background child (id 2131427723) per theme.
        val themed = template?.findViewById<View>(THEMED_CHILD_ID)
        row.findViewById<View>(THEMED_CHILD_ID)?.background = themed?.background?.constantState?.newDrawable()
    }

    private fun perform(action: Action, context: Context, packageName: String, user: UserHandle, item: Any) {
        when (action) {
            Action.KILL -> {
                val userId = runCatching { user.javaClass.getMethod("getIdentifier").invoke(user) as Int }.getOrDefault(0)
                enqueueProxyCommand { proxy -> proxy.runCommand("am force-stop --user $userId $packageName") }
                val label = item.field("I") as? CharSequence ?: packageName
                Toast.makeText(context, modRes.getString(R.string.app_killed, label), Toast.LENGTH_SHORT).show()
            }

            Action.UNINSTALL -> runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_DELETE, Uri.fromParts("package", packageName, null))
                        .putExtra(Intent.EXTRA_USER, user)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { Log.e(TAG, "uninstall failed", it) }
        }
    }

    /** Nova's own shortcuts close the popup with w6.a.M(launcher). */
    private fun closePopups(context: Context) {
        runCatching {
            val floating = findClass("w6.a", suppressError = true) ?: return
            val close = floating.declaredMethods.firstOrNull {
                it.name == "M" && it.parameterTypes.size == 1 && java.lang.reflect.Modifier.isStatic(it.modifiers)
            } ?: return
            close.isAccessible = true
            close.invoke(null, context)
        }.onFailure { Log.w(TAG, "couldn't close popup: $it") }
    }

    private fun isUninstallable(packageName: String, user: UserHandle): Boolean {
        val appInfo = runCatching {
            mContext.getSystemService(LauncherApps::class.java).getApplicationInfo(packageName, 0, user)
        }.getOrNull() ?: return false
        return appInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0 ||
                appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
    }

    private fun Any.field(name: String): Any? {
        var type: Class<*>? = javaClass
        while (type != null) {
            try {
                return type.getDeclaredField(name).apply { isAccessible = true }.get(this)
            } catch (_: NoSuchFieldException) {
                type = type.superclass
            }
        }
        return null
    }

    companion object {
        private const val TAG = "NovaGlass"
        private const val THEMED_CHILD_ID = 2131427723
    }
}
