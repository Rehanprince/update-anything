package com.updateanything.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File
import java.io.FileInputStream

object InstallSessionHelper {
    const val ACTION_INSTALL_STATUS = "com.updateanything.app.INSTALL_STATUS"
    const val EXTRA_APP_ID = "extra_app_id"

    fun startSessionInstall(
        context: Context,
        appId: String,
        apkFile: File,
        onProgress: ((Int) -> Unit)? = null
    ) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            val lowerName = apkFile.name.lowercase()
            if (lowerName.endsWith(".apkm") || lowerName.endsWith(".xapk")) {
                java.util.zip.ZipInputStream(FileInputStream(apkFile)).use { zis ->
                    val buf = ByteArray(65536)
                    var splitIndex = 0
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                            val size = if (entry.size > 0L) entry.size else -1L
                            session.openWrite("split_${splitIndex++}.apk", 0, size).use { out ->
                                while (true) {
                                    val r = zis.read(buf)
                                    if (r == -1) break
                                    out.write(buf, 0, r)
                                }
                                session.fsync(out)
                            }
                        }
                        zis.closeEntry()
                    }
                    onProgress?.invoke(100)
                }
            } else {
                val total = apkFile.length().coerceAtLeast(1L)
                var written = 0L
                val buf = ByteArray(65536)
                FileInputStream(apkFile).use { input ->
                    session.openWrite("package.apk", 0, total).use { out ->
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            out.write(buf, 0, read)
                            written += read
                            val pct = ((written * 100) / total).toInt().coerceIn(0, 100)
                            session.setStagingProgress(written.toFloat() / total.toFloat())
                            onProgress?.invoke(pct)
                        }
                        session.fsync(out)
                    }
                }
            }

            val callbackIntent = Intent(ACTION_INSTALL_STATUS).apply {
                setPackage(context.packageName)
                putExtra(EXTRA_APP_ID, appId)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)
            session.commit(pending.intentSender)
        }
    }

    fun registerReceiver(
        context: Context,
        onResult: (appId: String, status: Int, message: String?, confirmIntent: Intent?) -> Unit
    ): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val appId = intent.getStringExtra(EXTRA_APP_ID).orEmpty()
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                onResult(appId, status, msg, confirm)
            }
        }
        val filter = IntentFilter(ACTION_INSTALL_STATUS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        return receiver
    }
}

