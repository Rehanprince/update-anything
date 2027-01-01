package com.updateanything.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkUpdaterTest {

    @Test
    fun extractMediaFireAndDirectUrls() {
        val pageHtml = """
            <a href="https://www.mediafire.com/file_premium/exhc9in5yk12wab/InstaPro_V16.25_By.SamMods_.apk/file">InstaPro</a>
            <a href="https://www.mediafire.com/file_premium/q6ppnozw6pitx58/InstaPro2_V16.25_By.SamMods_.apk/file">InstaPro2</a>
        """.trimIndent()
        assertEquals(
            "https://www.mediafire.com/file_premium/q6ppnozw6pitx58/InstaPro2_V16.25_By.SamMods_.apk/file",
            ApkUpdater.extractMediaFirePageUrl(pageHtml)
        )

        val mfHtml = """
            <a id="downloadButton" href="https://download2436.mediafire.com/token123/q6ppnozw6pitx58/InstaPro2+V16.25+By.SamMods_.apk">Download</a>
        """.trimIndent()
        assertEquals(
            "https://download2436.mediafire.com/token123/q6ppnozw6pitx58/InstaPro2+V16.25+By.SamMods_.apk",
            ApkUpdater.extractMediaFireDirectUrl(mfHtml)
        )

        assertNull(ApkUpdater.extractMediaFirePageUrl("<html><body>No links</body></html>"))
        assertEquals(
            "https://example.com/app_v2.1.apk",
            ApkUpdater.extractDirectApkUrl("""<a href="https://example.com/app_v2.1.apk">DL</a>""")
        )
        val snapUrl = ApkUpdater.extractDirectApkUrl(
            """<a href="https://files.modapkdl.com/ROOT/All%20Documents%20File/Folder%202/Snapchat_Pro_V27 By_SamMods.apk">Snapchat Pro APK v27</a>"""
        )
        assertEquals(
            "https://files.modapkdl.com/ROOT/All%20Documents%20File/Folder%202/Snapchat_Pro_V27%20By_SamMods.apk",
            snapUrl
        )
        assertEquals("v27", ApkUpdater.extractModTag(snapUrl!!))
    }

    @Test
    fun versionComparisonHandlesNormalAndBaseModVersions() {
        assertTrue(ApkUpdater.isUpdateAvailable("16.20", "16.25"))
        assertFalse(ApkUpdater.isUpdateAvailable("16.25", "16.25"))
        assertFalse(ApkUpdater.isUpdateAvailable("16.26", "16.25"))
        // Base Instagram versionName (453.0.0.57.79) vs mod version (16.25)
        assertTrue(ApkUpdater.isUpdateAvailable("453.0.0.57.79", "16.25"))
    }

    @Test
    fun hasPendingUpdateDetectsModTagChangeEvenWithSameBaseVersion() {
        val app = AppSource(
            id = "instapro2",
            name = "InstaPro 2",
            pageUrl = "https://www.instamod.app/",
            packageName = "com.instapro2",
            lastApkUrl = "https://download1.mediafire.com/tokA/InstaPro2+V16.25+By.SamMods_.apk",
            lastApkVersionName = "453.0.0.57.79",
            lastRemoteModTag = "v16.25"
        )
        val sameRelease = ApkUpdater.RemoteRelease(
            apkUrl = "https://download9.mediafire.com/tokB/InstaPro2+V16.25+By.SamMods_.apk",
            fileName = "InstaPro2+V16.25+By.SamMods_.apk",
            modTag = "v16.25",
            contentLengthBytes = 193_864_486L
        )
        assertFalse(ApkUpdater.hasPendingUpdate(app, "453.0.0.57.79", sameRelease))

        val newerModRelease = ApkUpdater.RemoteRelease(
            apkUrl = "https://download9.mediafire.com/tokC/InstaPro2+V16.26+By.SamMods_.apk",
            fileName = "InstaPro2+V16.26+By.SamMods_.apk",
            modTag = "v16.26",
            contentLengthBytes = 195_000_000L
        )
        assertTrue(ApkUpdater.hasPendingUpdate(app, "453.0.0.57.79", newerModRelease))
    }

    @Test
    fun zipHeaderValidationRejectsHtmlAndAcceptsPkHeader() {
        assertTrue(ApkUpdater.isValidZipHeader(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14)))
        assertFalse(ApkUpdater.isValidZipHeader("<!DO".toByteArray()))
        assertFalse(ApkUpdater.isValidZipHeader(byteArrayOf(0x50, 0x4B)))
    }

    @Test
    fun githubReleaseJsonExtractsApkAndTag() {
        val json = """
            {
              "tag_name": "v1.1",
              "assets": [
                {
                  "name": "UpdateAnything.apk",
                  "size": 6700000,
                  "browser_download_url": "https://github.com/Rehanprince/update-anything/releases/download/v1.1/UpdateAnything.apk"
                }
              ]
            }
        """.trimIndent()
        val rel = ApkUpdater.extractGitHubRelease(json)!!
        assertEquals("v1.1", rel.modTag)
        assertEquals("UpdateAnything.apk", rel.fileName)
        assertEquals(6700000L, rel.contentLengthBytes)
    }

    @Test
    fun extractYoutubeProMediaFireUrl() {
        val html = """
            <a href="https://do.fantastindents.com/i3S0WZ3T3r6/131046,https://www.mediafire.com/file/9hfpln9oduigb9q/YouTube_V65+By.SamMods+.apk/file">Download Now Link 1</a>
        """.trimIndent()
        assertEquals(
            "https://www.mediafire.com/file/9hfpln9oduigb9q/YouTube_V65+By.SamMods+.apk/file",
            ApkUpdater.extractMediaFirePageUrl(html, "https://www.youtubepro.app/")
        )
    }

    @Test
    fun extractSnapchatProMediaFireUrlFromApkchatPro() {
        val html = """
            <a href="https://do.fantastindents.com/i3S0WZ3T3r6/131046,https://www.mediafire.com/file/5octjdwea6cpv1f/Snapchat+Pro+V27+By.SamMods.apk/file" rel="noopener noreferrer">Download Now Link 1</a>
        """.trimIndent()
        val mfUrl = ApkUpdater.extractMediaFirePageUrl(html, "https://www.apkchat.pro")
        assertEquals(
            "https://www.mediafire.com/file/5octjdwea6cpv1f/Snapchat+Pro+V27+By.SamMods.apk/file",
            mfUrl
        )
        assertEquals(
            "v27",
            ApkUpdater.extractModTag("https://download2388.mediafire.com/tok/5octjdwea6cpv1f/Snapchat+Pro+V27+By.SamMods.apk")
        )
    }

    @Test
    fun hasPendingUpdateRespectsLastInstalledModTag() {
        val app = AppSource(
            id = "snapchatpro",
            name = "Snapchat Pro",
            pageUrl = "https://www.apkchat.pro",
            packageName = "com.snapchat.android",
            lastInstalledModTag = "v27",
            updateAvailable = true
        )
        val releaseSame = ApkUpdater.RemoteRelease(
            apkUrl = "https://download2388.mediafire.com/tok/Snapchat+Pro+V27+By.SamMods.apk",
            fileName = "Snapchat+Pro+V27+By.SamMods.apk",
            modTag = "v27",
            contentLengthBytes = 209358778L
        )
        assertFalse(ApkUpdater.hasPendingUpdate(app, "397.0.0.46.81", releaseSame))

        val releaseNewer = releaseSame.copy(modTag = "v28", fileName = "Snapchat+Pro+V28+By.SamMods.apk")
        assertTrue(ApkUpdater.hasPendingUpdate(app, "397.0.0.46.81", releaseNewer))

        val alreadyDownloaded = AppSource(
            id = "snapchatpro",
            name = "Snapchat Pro",
            pageUrl = "https://www.apkchat.pro",
            packageName = "com.snapchat.android",
            lastApkUrl = "https://download1.mediafire.com/oldtok/Snapchat+Pro+V27+By.SamMods.apk",
            lastRemoteModTag = "v27",
            updateAvailable = true
        )
        assertFalse(ApkUpdater.hasPendingUpdate(alreadyDownloaded, "397.0.0.46.81", releaseSame))
    }
}

