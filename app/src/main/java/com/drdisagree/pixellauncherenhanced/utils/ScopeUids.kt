package com.drdisagree.pixellauncherenhanced.utils

import android.content.Context
import com.topjohnwu.superuser.Shell
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves whether a calling uid belongs to one of the given packages, even when those packages
 * are hidden from this app (e.g. by app-list hiding modules): falls back to the owner of the
 * package's data directory, read with root.
 */
object ScopeUids {

    private val cache = ConcurrentHashMap<String, Int>()

    fun matches(context: Context, uid: Int, packages: Collection<String>): Boolean {
        val pm = context.packageManager
        if (pm.getPackagesForUid(uid).orEmpty().any { it in packages }) return true
        return packages.any { pkg -> uidOf(context, pkg) == uid }
    }

    private fun uidOf(context: Context, pkg: String): Int? {
        cache[pkg]?.let { return it }
        val uid = runCatching { context.packageManager.getPackageUid(pkg, 0) }.getOrNull()
            ?: runCatching {
                if (!Shell.getShell().isRoot) return null
                Shell.cmd("stat -c %u /data/data/$pkg").exec().out.firstOrNull()?.trim()?.toIntOrNull()
            }.getOrNull()
            ?: return null
        cache[pkg] = uid
        return uid
    }
}
