package com.updateanything.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckCoordinatorTest {

    @Test
    fun formatIntervalStatusMatchesUserSetting() {
        assertEquals("Auto-check is off", UpdateCheckCoordinator.formatIntervalStatus(0L))
        assertEquals("Auto-checks every 15m", UpdateCheckCoordinator.formatIntervalStatus(15L))
        assertEquals("Auto-checks every 1h", UpdateCheckCoordinator.formatIntervalStatus(60L))
        assertEquals("Auto-checks every 6h", UpdateCheckCoordinator.formatIntervalStatus(360L))
        assertEquals("Auto-checks every 24h", UpdateCheckCoordinator.formatIntervalStatus(1440L))
    }

    @Test
    fun applyReleaseCheckTracksFailuresAndResetsOnSuccess() {
        val base = AppSource(
            id = "snapchatpro",
            name = "Snapchat Pro",
            pageUrl = "https://www.apkchat.pro",
            packageName = "com.snapchat.android"
        )

        val failedOnce = UpdateCheckCoordinator.applyReleaseCheck(base, "14.29.0.50", null, 1000L, "Timeout")
        assertEquals(1, failedOnce.consecutiveFailures)
        assertEquals("Timeout", failedOnce.lastError)

        val release = ApkUpdater.RemoteRelease(
            apkUrl = "https://download.example.com/Snapchat+Pro+V28.apk",
            fileName = "Snapchat+Pro+V28.apk",
            modTag = "v28",
            contentLengthBytes = 210_000_000L,
            changelog = "Bug fixes"
        )
        val recovered = UpdateCheckCoordinator.applyReleaseCheck(failedOnce, "14.29.0.50", release, 2000L)
        assertEquals(0, recovered.consecutiveFailures)
        assertEquals("", recovered.lastError)
        assertEquals("Bug fixes", recovered.changelog)
        assertTrue(recovered.updateAvailable)
    }

    @Test
    fun applyReleaseCheckRespectsIgnoredModTag() {
        val app = AppSource(
            id = "snapchatpro",
            name = "Snapchat Pro",
            pageUrl = "https://www.apkchat.pro",
            ignoredModTag = "v28",
            updateAvailable = true
        )
        val release = ApkUpdater.RemoteRelease(
            apkUrl = "https://download.example.com/Snapchat+Pro+V28.apk",
            fileName = "Snapchat+Pro+V28.apk",
            modTag = "v28",
            contentLengthBytes = 210_000_000L
        )
        val updated = UpdateCheckCoordinator.applyReleaseCheck(app, "14.29.0.50", release, 3000L)
        assertFalse(updated.updateAvailable)
    }
}

