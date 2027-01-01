package com.updateanything.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStoreTest {

    @Test
    fun parseJsonMigratesLegacyInstaPro1EntryAndAddsAllDefaults() {
        val legacyJson = """
            [
              {
                "id": "instapro2",
                "name": "Insta Pro 2",
                "pageUrl": "https://instapro2apk.in/download-insta-pro2-apk/",
                "packageName": "com.instapro.android",
                "lastApkUrl": "https://instapromod.in/download/Insta_Pro_v16.25.apk",
                "lastApkVersionName": "453.0.0.57.79"
              }
            ]
        """.trimIndent()

        val (list, migrated) = AppStore.parseJsonWithMigration(legacyJson)
        assertTrue(migrated)
        assertEquals(4, list.size)
        assertEquals("InstaPro 2", list[0].name)
        assertEquals("https://www.instamod.app/", list[0].pageUrl)
        assertEquals("com.instapro2", list[0].packageName)
        assertEquals("snapchatpro", list[1].id)
        assertEquals("youtubepro", list[2].id)
        assertEquals("updateanything", list[3].id)
    }

    @Test
    fun roundTripPreservesUpdatedMetadataWithoutMigration() {
        val insta = AppSource(
            id = "instapro2",
            name = "InstaPro 2",
            pageUrl = "https://www.instamod.app/",
            packageName = "com.instapro2",
            lastApkUrl = "https://download2436.mediafire.com/tok/InstaPro2+V16.25+By.SamMods_.apk",
            lastApkVersionName = "453.0.0.57.79",
            lastCheckedAtMs = 1735380000000L,
            lastRemoteModTag = "v16.25",
            lastRemoteSizeBytes = 193864486L,
            lastApkSha256 = "abcdef1234567890"
        )
        val snap = AppSource(
            id = "snapchatpro",
            name = "Snapchat Pro",
            pageUrl = "https://www.apkchat.pro",
            packageName = "com.snapchat.pro"
        )
        val yt = AppSource(
            id = "youtubepro",
            name = "YouTube Pro",
            pageUrl = "https://www.youtubepro.app/",
            packageName = "com.youtube.pro"
        )
        val selfApp = AppSource(
            id = "updateanything",
            name = "Update Anything",
            pageUrl = "https://api.github.com/repos/Rehanprince/update-anything/releases/latest",
            packageName = "com.updateanything.app"
        )
        val encoded = AppStore.toJsonString(listOf(insta, snap, yt, selfApp))
        val (decoded, migrated) = AppStore.parseJsonWithMigration(encoded)
        assertFalse(migrated)
        assertEquals(listOf(insta, snap, yt, selfApp), decoded)
    }

    @Test
    fun parseJsonMigratesLegacySnapchatProSourcesToApkchatPro() {
        val legacyJson = """
            [
              {
                "id": "snapchatpro",
                "name": "Snapchat Pro",
                "pageUrl": "https://apps2app.com/snapchat-pro-apk/download/",
                "packageName": "com.snapchat.pro",
                "lastApkUrl": "https://files.modapkdl.com/old.apk",
                "lastRemoteModTag": "v27"
              }
            ]
        """.trimIndent()

        val (list, migrated) = AppStore.parseJsonWithMigration(legacyJson)
        assertTrue(migrated)
        val snap = list.first { it.id == "snapchatpro" }
        assertEquals("https://www.apkchat.pro", snap.pageUrl)
        assertEquals("com.snapchat.pro", snap.packageName)
        assertEquals("", snap.lastApkUrl)
    }

    @Test
    fun mergeRemoteManifestAddsNewAppsAndUpdatesNonCustomUrls() {
        val local = listOf(
            AppSource(
                id = "snapchatpro",
                name = "Snapchat Pro",
                pageUrl = "https://old.example.com",
                packageName = "com.snapchat.android",
                lastInstalledModTag = "v27",
                installedCertSha256 = "deadbeef"
            ),
            AppSource(
                id = "custom_1",
                name = "My Custom App",
                pageUrl = "https://custom.example.com",
                isCustom = true
            )
        )
        val remoteJson = """
            [
              {
                "id": "snapchatpro",
                "name": "Snapchat Pro",
                "pageUrl": "https://www.apkchat.pro",
                "packageName": "com.snapchat.pro"
              },
              {
                "id": "newapp",
                "name": "New App",
                "pageUrl": "https://example.com/new",
                "packageName": "com.new.app"
              }
            ]
        """.trimIndent()

        val merged = AppStore.mergeRemoteManifest(local, remoteJson)
        assertEquals(3, merged.size)
        val snap = merged.first { it.id == "snapchatpro" }
        assertEquals("https://www.apkchat.pro", snap.pageUrl)
        assertEquals("com.snapchat.android", snap.packageName)
        assertEquals("v27", snap.lastInstalledModTag)
        assertEquals("deadbeef", snap.installedCertSha256)
        assertTrue(merged.any { it.id == "custom_1" && it.isCustom })
        assertTrue(merged.any { it.id == "newapp" })
    }

    @Test
    fun snapchatProWithComSnapchatAndroidDoesNotResetMetadata() {
        val savedJson = AppStore.toJsonString(
            listOf(
                AppSource(
                    id = "instapro2",
                    name = "InstaPro 2",
                    pageUrl = "https://www.instamod.app/",
                    packageName = "com.instapro2"
                ),
                AppSource(
                    id = "snapchatpro",
                    name = "Snapchat Pro",
                    pageUrl = "https://www.apkchat.pro",
                    packageName = "com.snapchat.android",
                    lastApkUrl = "https://download1.mediafire.com/tok/Snapchat+Pro+V27+By.SamMods.apk",
                    lastApkVersionName = "14.29.0.50",
                    lastRemoteModTag = "v27",
                    lastInstalledModTag = "v27"
                ),
                AppSource(
                    id = "youtubepro",
                    name = "YouTube Pro",
                    pageUrl = "https://www.youtubepro.app/",
                    packageName = "com.youtube.pro"
                ),
                AppSource(
                    id = "updateanything",
                    name = "Update Anything",
                    pageUrl = "https://api.github.com/repos/Rehanprince/update-anything/releases/latest",
                    packageName = "com.updateanything.app"
                )
            )
        )
        val (decoded, migrated) = AppStore.parseJsonWithMigration(savedJson)
        assertFalse(migrated)
        val snap = decoded.first { it.id == "snapchatpro" }
        assertEquals("com.snapchat.android", snap.packageName)
        assertEquals("14.29.0.50", snap.lastApkVersionName)
        assertEquals("v27", snap.lastRemoteModTag)
        assertEquals("v27", snap.lastInstalledModTag)
    }
}
