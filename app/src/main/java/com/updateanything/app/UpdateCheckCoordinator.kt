package com.updateanything.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

object UpdateCheckCoordinator {

    private val workerPool: ExecutorService = Executors.newFixedThreadPool(4)

    fun formatIntervalStatus(intervalMinutes: Long): String = when (intervalMinutes) {
        0L -> "Auto-check is off"
        60L -> "Auto-checks every 1h"
        360L -> "Auto-checks every 6h"
        1440L -> "Auto-checks every 24h"
        else -> "Auto-checks every ${intervalMinutes}m"
    }

    fun applyReleaseCheck(
        app: AppSource,
        installedVer: String?,
        release: ApkUpdater.RemoteRelease?,
        nowMs: Long,
        errorMsg: String? = null
    ): AppSource {
        if (release == null) {
            return app.copy(
                lastCheckedAtMs = nowMs,
                lastError = errorMsg?.take(80) ?: "No APK link found",
                consecutiveFailures = app.consecutiveFailures + 1
            )
        }
        if (release.notModified) {
            val hasUpdate = if (app.ignoredModTag.isNotBlank() && app.ignoredModTag == app.lastRemoteModTag) {
                false
            } else {
                app.updateAvailable
            }
            return app.copy(
                lastCheckedAtMs = nowMs,
                lastEtag = release.etag.ifBlank { app.lastEtag },
                lastModifiedHeader = release.lastModified.ifBlank { app.lastModifiedHeader },
                lastError = "",
                consecutiveFailures = 0,
                updateAvailable = hasUpdate
            )
        }
        val ignored = app.ignoredModTag.isNotBlank() && app.ignoredModTag == release.modTag
        val hasUpdate = if (ignored) false else ApkUpdater.hasPendingUpdate(app, installedVer, release)
        return app.copy(
            lastCheckedAtMs = nowMs,
            lastRemoteModTag = release.modTag,
            lastRemoteSizeBytes = if (release.contentLengthBytes > 0L) release.contentLengthBytes else app.lastRemoteSizeBytes,
            changelog = release.changelog.ifBlank { app.changelog },
            lastEtag = release.etag.ifBlank { app.lastEtag },
            lastModifiedHeader = release.lastModified.ifBlank { app.lastModifiedHeader },
            lastError = "",
            consecutiveFailures = 0,
            updateAvailable = hasUpdate
        )
    }

    fun runParallelChecks(
        currentApps: List<AppSource>,
        fetchRemoteJson: () -> String,
        mergeManifest: (List<AppSource>, String) -> List<AppSource>,
        resolveRelease: (AppSource) -> ApkUpdater.RemoteRelease?,
        getInstalledVersion: (AppSource) -> String?,
        onEachResolved: (AppSource, ApkUpdater.RemoteRelease?, String?, String?, Long) -> Unit,
        onManifestMerged: (List<AppSource>) -> Unit,
        onAllDone: () -> Unit
    ) {
        Thread {
            val merged = runCatching {
                val json = fetchRemoteJson()
                mergeManifest(currentApps, json)
            }.getOrDefault(currentApps)

            if (merged !== currentApps) {
                onManifestMerged(merged)
            }

            val latch = CountDownLatch(merged.size)
            for (app in merged) {
                workerPool.execute {
                    val now = System.currentTimeMillis()
                    var release: ApkUpdater.RemoteRelease? = null
                    var err: String? = null
                    try {
                        release = resolveRelease(app)
                    } catch (e: Exception) {
                        err = e.message ?: "Network error"
                    }
                    val installedVer = runCatching { getInstalledVersion(app) }.getOrNull()
                    onEachResolved(app, release, installedVer, err, now)
                    latch.countDown()
                }
            }
            latch.await()
            onAllDone()
        }.start()
    }
}

