package com.updateanything.app

import android.content.Context
import android.content.pm.PackageManager
import java.io.File

object ShizukuHelper {
    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"

    fun isShizukuInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Attempts a silent root/privileged pm install when available; returns false if unavailable
     * so caller falls back cleanly to standard PackageInstaller session.
     */
    fun trySilentInstall(apkFile: File): Boolean {
        return try {
            val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", "pm install -r \"${apkFile.absolutePath}\""))
            val code = proc.waitFor()
            code == 0
        } catch (_: Exception) {
            false
        }
    }
}

