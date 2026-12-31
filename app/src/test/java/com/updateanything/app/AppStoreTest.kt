package com.updateanything.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStoreTest {

    @Test
    fun parseJsonMigratesLegacyInstaPro1EntryAndAddsSnapchatAndSelfUpdate() {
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
        assertEquals(3, list.size)
        assertEquals("InstaPro 2", list[0].name)
        assertEquals("https://www.instamod.app/", list[0].pageUrl)
        assertEquals("com.instapro2", list[0].packageName)
        assertEquals("snapchatpro", list[1].id)
        assertEquals("updateanything", list[2].id)
        assertEquals("com.updateanything.app", list[2].packageName)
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
            pageUrl = "https://apps2app.com/snapchat-pro-apk/download/",
            packageName = "com.snapchat.android"
        )
        val selfApp = AppSource(
            id = "updateanything",
            name = "Update Anything",
            pageUrl = "https://api.github.com/repos/Rehanprince/update-anything/releases/latest",
            packageName = "com.updateanything.app"
        )
        val encoded = AppStore.toJsonString(listOf(insta, snap, selfApp))
        val (decoded, migrated) = AppStore.parseJsonWithMigration(encoded)
        assertFalse(migrated)
        assertEquals(listOf(insta, snap, selfApp), decoded)
    }
}
