package com.drdisagree.pixellauncherenhanced.xposed.mods.nova

import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import com.drdisagree.pixellauncherenhanced.BuildConfig
import com.drdisagree.pixellauncherenhanced.R
import com.drdisagree.pixellauncherenhanced.data.common.Constants.ENTRY_IN_LAUNCHER_SETTINGS
import com.drdisagree.pixellauncherenhanced.xposed.core.LoadedPackage
import com.drdisagree.pixellauncherenhanced.xposed.core.ModPack
import com.drdisagree.pixellauncherenhanced.xposed.core.ModuleRuntime.modRes
import com.drdisagree.pixellauncherenhanced.xposed.hook.findClass
import com.drdisagree.pixellauncherenhanced.xposed.hook.hookMethod
import com.drdisagree.pixellauncherenhanced.xposed.prefs.XPrefs.Xprefs

/**
 * Adds an "Enhanced" row to the bottom of Nova Launcher 8.1.1's main settings page, like
 * Enhanced does in Pixel Launcher's settings. Respects Enhanced's "Entry in launcher settings".
 *
 * Nova's main page is SettingsNova; its view binding is built in q(LayoutInflater, ViewGroup,
 * Bundle) from FancyPrefView rows inside a ScrollView. A FancyPrefView created in code inflates
 * Nova's standard row layout; A() sets the title, G() the summary, w() the icon.
 */
class NovaSettingsEntry(context: Context) : ModPack(context) {

    private var showEntry = true

    override fun updatePrefs(vararg key: String) {
        runCatching { showEntry = Xprefs.getBoolean(ENTRY_IN_LAUNCHER_SETTINGS, true) }
    }

    override fun handleLoadPackage(loadedPackage: LoadedPackage) {
        val rowClass = findClass("com.teslacoilsw.launcher.preferences.fancyprefs.FancyPrefView", suppressError = true)
        findClass("com.teslacoilsw.launcher.preferences.fragments.SettingsNova", suppressError = true)
            .hookMethod("q")
            .suppressError()
            .runAfter { param ->
                if (!showEntry || rowClass == null) return@runAfter
                val binding = param.result ?: return@runAfter
                runCatching { addEntry(binding, rowClass) }
                    .onFailure { Log.e(TAG, "settings entry failed", it) }
            }
    }

    private fun addEntry(binding: Any, rowClass: Class<*>) {
        val scroll = binding.javaClass.declaredFields
            .firstOrNull { ScrollView::class.java.isAssignableFrom(it.type) }
            ?.apply { isAccessible = true }?.get(binding) as? ScrollView ?: return
        val list = scroll.getChildAt(0) as? ViewGroup ?: return
        if (list.findViewWithTag<View>(TAG_ENTRY) != null) return

        // Insert after Nova's last regular settings row.
        var lastRow = -1
        for (i in 0 until list.childCount) if (rowClass.isInstance(list.getChildAt(i))) lastRow = i
        if (lastRow < 0) return
        val sibling = list.getChildAt(lastRow)

        val context = list.context
        val row = rowClass.getConstructor(Context::class.java, android.util.AttributeSet::class.java, Int::class.javaPrimitiveType)
            .newInstance(context, null, 0) as View
        row.tag = TAG_ENTRY
        rowClass.getMethod("A", CharSequence::class.java).invoke(row, modRes.getString(R.string.app_name_shortened))
        rowClass.getMethod("G", CharSequence::class.java).invoke(row, modRes.getString(R.string.app_motto))
        runCatching {
            val icon = context.packageManager.getApplicationIcon(BuildConfig.APPLICATION_ID)
            rowClass.getMethod("w", android.graphics.drawable.Drawable::class.java).invoke(row, icon)
        }
        row.setPadding(sibling.paddingLeft, sibling.paddingTop, sibling.paddingRight, sibling.paddingBottom)
        row.setOnClickListener {
            val intent = context.packageManager.getLaunchIntentForPackage(BuildConfig.APPLICATION_ID)
                ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(BuildConfig.APPLICATION_ID)
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { Log.e(TAG, "couldn't open Enhanced", it) }
        }
        list.addView(row, lastRow + 1)
        Log.i(TAG, "settings entry added")
    }

    companion object {
        private const val TAG = "NovaGlass"
        private const val TAG_ENTRY = "plenhanced_settings_entry"
    }
}
