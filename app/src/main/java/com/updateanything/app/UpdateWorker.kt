package com.updateanything.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File

class UpdateWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        var apps = AppStore.load(applicationContext)
        var changed = false

        runCatching {
            val remoteJson = ApkUpdater.fetchHtml(AppStore.REMOTE_SOURCES_URL)
            val merged = AppStore.mergeRemoteManifest(apps, remoteJson)
            if (merged != apps) {
                apps = merged
                changed = true
            }
        }

        for (i in apps.indices) {
            val app = apps[i]
            if (!app.autoCheckEnabled) continue
            try {
                val now = System.currentTimeMillis()
                val release = ApkUpdater.resolveRemoteRelease(app)
                if (release == null) {
                    apps[i] = app.copy(
                        lastCheckedAtMs = now,
                        lastError = "No APK link found",
                        consecutiveFailures = app.consecutiveFailures + 1
                    )
                    changed = true
                    continue
                }
                if (app.ignoredModTag.isNotBlank() && app.ignoredModTag == release.modTag) {
                    apps[i] = app.copy(
                        lastCheckedAtMs = now,
                        lastError = "",
                        consecutiveFailures = 0,
                        updateAvailable = false
                    )
                    changed = true
                    continue
                }
                val installedVer = ApkUpdater.getInstalledVersion(applicationContext, app)
                val shouldNotify = !app.mutedNotifications &&
                    !(AppPrefs.isQuietHoursEnabled(applicationContext) &&
                        AppPrefs.isCurrentlyQuietHours(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)))
                if (ApkUpdater.hasPendingUpdate(app, installedVer, release)) {
                    if (app.lastNotifiedTag != release.modTag || !app.updateAvailable) {
                        if (app.lastNotifiedTag != release.modTag && shouldNotify) {
                            notifyUpdateAvailable(app.name, release)
                        }
                        apps[i] = app.copy(
                            lastCheckedAtMs = now,
                            lastRemoteModTag = release.modTag,
                            lastRemoteSizeBytes = if (release.contentLengthBytes > 0) release.contentLengthBytes else app.lastRemoteSizeBytes,
                            changelog = release.changelog.ifBlank { app.changelog },
                            lastNotifiedTag = release.modTag,
                            lastError = "",
                            consecutiveFailures = 0,
                            updateAvailable = true
                        )
                        changed = true
                    }
                    // Only background-download once per new modTag when the app is already installed
                    if (installedVer != null && app.lastNotifiedTag != release.modTag && ApkUpdater.hasEnoughStorage(applicationContext, release.contentLengthBytes)) {
                        try {
                            val dl = ApkUpdater.downloadApk(applicationContext, release.apkUrl)
                            val detectedPkg = ApkUpdater.getApkPackageName(applicationContext, dl.file)
                                ?.takeIf { it.isNotBlank() } ?: app.packageName
                            val apkVerName = ApkUpdater.getApkVersionName(applicationContext, dl.file).orEmpty()
                            val prevLabel = app.lastRemoteModTag.ifBlank { "v$installedVer" }
                            val newLabel = release.modTag.ifBlank { "v$apkVerName" }
                            val entry = "$prevLabel → $newLabel • ${ApkUpdater.formatTimestamp(now)}"
                            val updatedHist = (listOf(entry) + app.updateHistory).distinct().take(10)
                            apps[i] = apps[i].copy(
                                packageName = detectedPkg,
                                lastApkUrl = release.apkUrl,
                                lastApkVersionName = apkVerName,
                                lastCheckedAtMs = now,
                                lastRemoteModTag = release.modTag,
                                lastRemoteSizeBytes = dl.byteSize,
                                lastApkSha256 = dl.sha256,
                                changelog = release.changelog.ifBlank { app.changelog },
                                lastNotifiedTag = release.modTag,
                                lastError = "",
                                consecutiveFailures = 0,
                                updateHistory = updatedHist,
                                updateAvailable = true
                            )
                            changed = true
                            if (shouldNotify) notifyUpdateReady(app.name, release.modTag, dl.file)
                        } catch (_: Exception) {
                            // Keep the "Update Available" notification even if background download is interrupted
                        }
                    }
                } else {
                    ApkUpdater.cancelNotification(applicationContext, app.name)
                    apps[i] = app.copy(
                        lastCheckedAtMs = now,
                        lastRemoteModTag = release.modTag,
                        lastRemoteSizeBytes = if (release.contentLengthBytes > 0) release.contentLengthBytes else app.lastRemoteSizeBytes,
                        changelog = release.changelog.ifBlank { app.changelog },
                        lastError = "",
                        consecutiveFailures = 0,
                        updateAvailable = false
                    )
                    changed = true
                }
            } catch (e: Exception) {
                apps[i] = app.copy(
                    lastError = e.message?.take(80) ?: "Network error",
                    consecutiveFailures = app.consecutiveFailures + 1
                )
                changed = true
            }
        }

        if (changed) {
            AppStore.save(applicationContext, apps)
            UpdateWidgetProvider.refreshAll(applicationContext)
        }
        return Result.success()
    }

    private fun ensureChannel(nm: NotificationManager): String {
        val channelId = "update_anything_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "App Updates", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        return channelId
    }

    private fun notifyUpdateAvailable(appName: String, release: ApkUpdater.RemoteRelease) {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = ensureChannel(nm)
        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            applicationContext,
            appName.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val sizeStr = ApkUpdater.formatFileSize(release.contentLengthBytes)
        val body = if (sizeStr.isNotEmpty()) {
            "New update ${release.modTag} ($sizeStr) available — tap to update"
        } else {
            "New update ${release.modTag} available — tap to update"
        }
        val notif = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("$appName Update Available")
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        nm.notify(appName.hashCode(), notif)
    }

    private fun notifyUpdateReady(appName: String, modTag: String, apkFile: File) {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = ensureChannel(nm)
        val intent = ApkUpdater.installIntent(applicationContext, apkFile)
        val pending = PendingIntent.getActivity(
            applicationContext,
            appName.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("$appName $modTag Ready to Install")
            .setContentText("Tap to install")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        nm.notify(appName.hashCode(), notif)
    }
}
