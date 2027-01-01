package com.updateanything.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object ApkUpdater {
    private val resolvedPkgCache = ConcurrentHashMap<String, String>()
    private val iconCache = ConcurrentHashMap<String, Drawable>()
    private val APK_REGEX = Regex("""https?://[^"'<>]+\.apk""", RegexOption.IGNORE_CASE)
    private val MEDIAFIRE_INSTAPRO2_REGEX = Regex(
        """https?://(?:www\.)?mediafire\.com/file[^"'\s<>,]*InstaPro2[^"'\s<>,]*/file""",
        RegexOption.IGNORE_CASE
    )
    private val MEDIAFIRE_YOUTUBE_REGEX = Regex(
        """https?://(?:www\.)?mediafire\.com/file[^"'\s<>,]*YouTube[^"'\s<>,]*/file""",
        RegexOption.IGNORE_CASE
    )
    private val MEDIAFIRE_GENERIC_REGEX = Regex(
        """https?://(?:www\.)?mediafire\.com/file[^"'\s<>,]+\.apk/file""",
        RegexOption.IGNORE_CASE
    )
    private val MEDIAFIRE_DIRECT_REGEX = Regex(
        """https?://download\d+\.mediafire\.com/[^"'\s<>]+\.apk""",
        RegexOption.IGNORE_CASE
    )
    private val VERSION_REGEX = Regex("""v(\d+(?:\.\d+)*)""", RegexOption.IGNORE_CASE)

    data class RemoteRelease(
        val apkUrl: String,
        val fileName: String,
        val modTag: String,
        val contentLengthBytes: Long,
        val changelog: String = "",
        val etag: String = "",
        val lastModified: String = "",
        val notModified: Boolean = false
    )

    data class DownloadResult(
        val file: File,
        val sha256: String,
        val byteSize: Long
    )

    class DownloadCancellation {
        val cancelled = AtomicBoolean(false)
        @Volatile
        var activeConnection: HttpURLConnection? = null

        fun cancel() {
            cancelled.set(true)
            try {
                activeConnection?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    fun extractMediaFirePageUrl(html: String, pageUrl: String = ""): String? {
        val clean = html.replace("&amp;", "&")
        if (pageUrl.contains("youtubepro", ignoreCase = true)) {
            return MEDIAFIRE_YOUTUBE_REGEX.find(clean)?.value ?: MEDIAFIRE_GENERIC_REGEX.find(clean)?.value
        }
        if (pageUrl.contains("instamod", ignoreCase = true)) {
            return MEDIAFIRE_INSTAPRO2_REGEX.find(clean)?.value
        }
        return MEDIAFIRE_INSTAPRO2_REGEX.find(clean)?.value
            ?: MEDIAFIRE_YOUTUBE_REGEX.find(clean)?.value
            ?: MEDIAFIRE_GENERIC_REGEX.find(clean)?.value
    }

    fun extractMediaFireDirectUrl(html: String): String? =
        MEDIAFIRE_DIRECT_REGEX.find(html.replace("&amp;", "&"))?.value

    fun extractDirectApkUrl(html: String): String? =
        APK_REGEX.find(html.replace("&amp;", "&"))?.value?.trim()?.replace(" ", "%20")

    fun extractFileNameFromUrl(apkUrl: String): String {
        val clean = apkUrl.substringBefore('?').substringBefore('#')
        val segment = clean.substringAfterLast('/')
        return segment.ifBlank { "update.apk" }
    }

    fun extractVersionFromUrl(apkUrl: String): String? {
        val fileName = extractFileNameFromUrl(apkUrl)
        return VERSION_REGEX.find(fileName)?.groupValues?.getOrNull(1)
    }

    fun extractModTag(apkUrl: String): String {
        val ver = extractVersionFromUrl(apkUrl)
        return if (!ver.isNullOrBlank()) "v$ver" else extractFileNameFromUrl(apkUrl)
    }

    fun isValidZipHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 10.0) "${mb.toInt()} MB" else String.format("%.1f MB", mb)
    }

    fun formatTimestamp(ms: Long): String {
        val sdf = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
        return sdf.format(Date(ms))
    }

    fun parseTimestamp(formatted: String): Long {
        return try {
            val sdf = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
            sdf.parse(formatted)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    fun cancelNotification(context: Context, appName: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(appName.hashCode())
        } catch (_: Exception) {
        }
    }

    fun isUpdateAvailable(installedVersion: String?, remoteVersion: String?): Boolean {
        if (installedVersion.isNullOrBlank() || remoteVersion.isNullOrBlank()) return true
        val instParts = installedVersion.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val remParts = remoteVersion.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        // Modded apps (e.g. InstaPro 2) use base Instagram versionName (453.x) while APK URL uses mod version (16.25)
        if ((instParts.firstOrNull() ?: 0) >= 100 && (remParts.firstOrNull() ?: 0) < 100) {
            return true
        }
        val maxLen = maxOf(instParts.size, remParts.size)
        for (i in 0 until maxLen) {
            val a = instParts.getOrElse(i) { 0 }
            val b = remParts.getOrElse(i) { 0 }
            if (b > a) return true
            if (b < a) return false
        }
        return false
    }

    fun hasPendingUpdate(app: AppSource, installedVer: String?, release: RemoteRelease): Boolean {
        if (installedVer == null) return true
        if (app.lastInstalledModTag.isNotBlank() && app.lastInstalledModTag == release.modTag) return false
        val remoteVer = extractVersionFromUrl(release.apkUrl) ?: extractVersionFromUrl(release.modTag)
        if (!isUpdateAvailable(installedVer, remoteVer)) return false
        val modChanged = app.lastRemoteModTag.isNotBlank() && app.lastRemoteModTag != release.modTag
        if (modChanged) return true
        val sameModTag = app.lastRemoteModTag.isNotBlank() && app.lastRemoteModTag == release.modTag
        if (sameModTag && !app.updateAvailable) return false
        val savedFile = if (app.lastApkUrl.isNotBlank()) extractFileNameFromUrl(app.lastApkUrl) else ""
        if (savedFile.isNotBlank() && release.fileName == savedFile && sameModTag &&
            (app.lastApkVersionName.isBlank() || installedVer == app.lastApkVersionName)
        ) {
            return false
        }
        val sameInstalledApk = app.lastApkVersionName.isNotBlank() &&
            installedVer == app.lastApkVersionName &&
            (release.fileName == savedFile || sameModTag)
        return !sameInstalledApk
    }

    fun invalidatePackageCache(appId: String) {
        resolvedPkgCache.remove(appId)
        iconCache.remove(appId)
    }

    private fun resolvePackage(context: Context, source: AppSource): String? {
        resolvedPkgCache[source.id]?.let { cached ->
            if (cached.isNotEmpty()) {
                try {
                    context.packageManager.getPackageInfo(cached, 0)
                    return cached
                } catch (_: Exception) {
                    resolvedPkgCache.remove(source.id)
                }
            }
        }
        val found = resolvePackageUncached(context, source)
        if (!found.isNullOrBlank()) {
            resolvedPkgCache[source.id] = found
        }
        return found
    }

    private fun resolvePackageUncached(context: Context, source: AppSource): String? {
        val pm = context.packageManager
        val candidates = when (source.id) {
            "instapro2" -> listOf(source.packageName, "com.instapro2", "com.instapro2.android", "com.instapro.two")
            "snapchatpro" -> listOf(source.packageName, "com.snapchat.pro", "com.snapchat", "com.sammods.snapchat", "com.snapchatpro.android")
            "youtubepro" -> listOf(source.packageName, "com.youtube.pro", "com.sammods.youtube", "com.ytpro.app")
            else -> listOf(source.packageName)
        }.filter { it.isNotBlank() }.distinct()

        if (source.installedCertSha256.isNotBlank()) {
            for (pkg in candidates) {
                if (getInstalledCertSha256(context, pkg) == source.installedCertSha256) {
                    return pkg
                }
            }
        }
        for (pkg in candidates) {
            try {
                pm.getPackageInfo(pkg, 0)
                if (source.id == "snapchatpro" &&
                    pkg == "com.snapchat.android" &&
                    source.lastApkVersionName.isBlank() &&
                    !isSideloadedNonPlayStore(pm, pkg)
                ) {
                    continue
                }
                return pkg
            } catch (_: Exception) {
            }
        }
        if (source.id == "snapchatpro") {
            try {
                pm.getPackageInfo("com.snapchat.android", 0)
                if (source.lastApkVersionName.isNotBlank() || isSideloadedNonPlayStore(pm, "com.snapchat.android")) {
                    return "com.snapchat.android"
                }
            } catch (_: Exception) {
            }
        }
        if (source.id != "instapro2" && source.id != "youtubepro" && source.id != "snapchatpro") return null
        return try {
            val apps = pm.getInstalledApplications(PackageManager.MATCH_ALL)
            apps.firstOrNull { app ->
                val pkg = app.packageName.lowercase()
                val label = pm.getApplicationLabel(app).toString().lowercase()
                when (source.id) {
                    "instapro2" -> pkg.contains("instapro2") || label.contains("instapro 2") || label.contains("instapro2") || label.contains("insta pro 2")
                    "snapchatpro" -> label.contains("snapchat pro") || label.contains("snapchatpro") ||
                        (pkg != "com.snapchat.android" && (pkg.contains("snapchat") || label == "snapchat"))
                    else -> pkg.contains("youtubepro") || pkg.contains("ytpro") || label.contains("youtube pro") || label.contains("youtubepro")
                }
            }?.packageName
        } catch (_: Exception) {
            null
        }
    }

    private fun isSideloadedNonPlayStore(pm: PackageManager, pkg: String): Boolean {
        return try {
            val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(pkg).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(pkg)
            }
            installer != "com.android.vending"
        } catch (_: Exception) {
            true
        }
    }

    fun getInstalledVersion(context: Context, source: AppSource): String? {
        val resolved = resolvePackage(context, source) ?: return null
        return try {
            context.packageManager.getPackageInfo(resolved, 0).versionName
        } catch (_: Exception) {
            null
        }
    }

    fun getInstalledVersionCode(context: Context, source: AppSource): Long {
        val resolved = resolvePackage(context, source) ?: return 0L
        return try {
            val info = context.packageManager.getPackageInfo(resolved, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        } catch (_: Exception) {
            0L
        }
    }

    fun getInstalledCertSha256(context: Context, pkg: String): String {
        return try {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
            val info = pm.getPackageInfo(pkg, flags)
            val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            } ?: return ""
            MessageDigest.getInstance("SHA-256").digest(sigBytes).joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    fun getApkCertSha256(context: Context, apkFile: File): String {
        return try {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
            val info = pm.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return ""
            val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            } ?: return ""
            MessageDigest.getInstance("SHA-256").digest(sigBytes).joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    fun getApkPackageName(context: Context, apkFile: File): String? {
        return try {
            context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)?.packageName
        } catch (_: Exception) {
            null
        }
    }

    fun getApkVersionName(context: Context, apkFile: File): String? {
        return try {
            context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)?.versionName
        } catch (_: Exception) {
            null
        }
    }

    fun getAppIcon(context: Context, source: AppSource): Drawable? {
        iconCache[source.id]?.let { return it }
        val pm = context.packageManager
        val resolved = resolvePackage(context, source) ?: return null
        val drawable = try {
            pm.getApplicationIcon(resolved)
        } catch (_: Exception) {
            try {
                pm.getLaunchIntentForPackage(resolved)?.let { pm.getActivityIcon(it) }
            } catch (_: Exception) {
                null
            }
        }
        if (drawable != null) iconCache[source.id] = drawable
        return drawable
    }

    @Suppress("DEPRECATION")
    fun hasSignatureConflict(context: Context, apkFile: File, targetPackage: String): Boolean {
        if (targetPackage.isBlank()) return false
        val pm = context.packageManager
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val installedInfo = pm.getPackageInfo(targetPackage, PackageManager.GET_SIGNING_CERTIFICATES)
                val apkInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                    ?: return false
                val instSigs = installedInfo.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
                    ?: return false
                val apkSigs = apkInfo.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
                    ?: return false
                instSigs.isNotEmpty() && apkSigs.isNotEmpty() && instSigs.intersect(apkSigs).isEmpty()
            } else {
                val installedInfo = pm.getPackageInfo(targetPackage, PackageManager.GET_SIGNATURES)
                val apkInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
                    ?: return false
                val instSigs = installedInfo.signatures?.map { it.toCharsString() }?.toSet() ?: return false
                val apkSigs = apkInfo.signatures?.map { it.toCharsString() }?.toSet() ?: return false
                instSigs.isNotEmpty() && apkSigs.isNotEmpty() && instSigs.intersect(apkSigs).isEmpty()
            }
        } catch (_: Exception) {
            false
        }
    }

    fun fetchHtml(url: String): String = HttpClient.fetchText(url)

    private fun probeContentLength(url: String): Long = HttpClient.probeContentLength(url)

    fun extractGitHubRelease(jsonStr: String): RemoteRelease? {
        return try {
            val obj = org.json.JSONObject(jsonStr)
            val tag = obj.optString("tag_name", "").trim()
            val body = obj.optString("body", "").trim().replace(Regex("\\s+"), " ").take(350)
            val assets = obj.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val url = asset.optString("browser_download_url", "")
                if (url.endsWith(".apk", ignoreCase = true)) {
                    val fileName = asset.optString("name", extractFileNameFromUrl(url))
                    val size = asset.optLong("size", -1L)
                    val modTag = tag.ifBlank { extractModTag(url) }
                    return RemoteRelease(
                        apkUrl = url,
                        fileName = fileName,
                        modTag = modTag,
                        contentLengthBytes = size,
                        changelog = body
                    )
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun verifyPinnedCert(context: Context, apkFile: File, expectedCertSha256: String): Boolean {
        if (expectedCertSha256.isBlank()) return true
        val actual = getApkCertSha256(context, apkFile)
        return actual.isNotBlank() && actual.equals(expectedCertSha256, ignoreCase = true)
    }

    fun resolveRemoteRelease(app: AppSource): RemoteRelease? {
        if (app.lastRemoteModTag.isNotBlank() && (app.lastEtag.isNotBlank() || app.lastModifiedHeader.isNotBlank())) {
            val cond = runCatching {
                HttpClient.fetchConditional(app.pageUrl, app.lastEtag, app.lastModifiedHeader)
            }.getOrNull()
            if (cond != null && cond.notModified) {
                return RemoteRelease(
                    apkUrl = app.lastApkUrl,
                    fileName = extractFileNameFromUrl(app.lastApkUrl),
                    modTag = app.lastRemoteModTag,
                    contentLengthBytes = app.lastRemoteSizeBytes,
                    changelog = app.changelog,
                    etag = cond.etag,
                    lastModified = cond.lastModified,
                    notModified = true
                )
            }
        }
        val urls = listOf(app.pageUrl) + app.fallbackUrls
        for (url in urls) {
            if (url.isBlank()) continue
            val rel = runCatching { resolveRemoteRelease(url, app.linkPattern) }.getOrNull()
            if (rel != null) return rel
        }
        return null
    }

    fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun findCachedValidApk(context: Context, app: AppSource, release: RemoteRelease): File? {
        if (app.lastRemoteModTag != release.modTag) return null
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
        val candidate = File(dir, release.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
        if (!candidate.exists() || candidate.length() < 1024L) return null
        if (release.contentLengthBytes > 0L && candidate.length() != release.contentLengthBytes) return null
        val header = ByteArray(4)
        val okHeader = runCatching {
            FileInputStream(candidate).use { it.read(header) == 4 && isValidZipHeader(header) }
        }.getOrDefault(false)
        if (!okHeader) return null
        if (getApkPackageName(context, candidate).isNullOrBlank()) return null
        if (app.lastApkSha256.isNotBlank()) {
            val actual = runCatching { sha256File(candidate) }.getOrDefault("")
            if (actual != app.lastApkSha256) return null
        }
        return candidate
    }

    fun resolveRemoteRelease(pageUrl: String, linkPattern: String = ""): RemoteRelease? {
        if (pageUrl.contains("api.github.com/repos/")) {
            val jsonStr = fetchHtml(pageUrl)
            return extractGitHubRelease(jsonStr)
        }
        val html = fetchHtml(pageUrl)
        val customMatch = if (linkPattern.isNotBlank()) {
            runCatching { Regex(linkPattern, RegexOption.IGNORE_CASE).find(html)?.value }.getOrNull()
        } else {
            null
        }
        val mfPage = if (customMatch?.contains("mediafire.com", ignoreCase = true) == true) {
            customMatch
        } else {
            extractMediaFirePageUrl(html, pageUrl)
        }
        val apkUrl = if (mfPage != null) {
            val mfHtml = fetchHtml(mfPage)
            extractMediaFireDirectUrl(mfHtml) ?: customMatch ?: extractDirectApkUrl(html)
        } else {
            customMatch ?: extractDirectApkUrl(html)
        } ?: return null

        val fileName = extractFileNameFromUrl(apkUrl)
        val modTag = extractModTag(apkUrl)
        val sizeBytes = probeContentLength(apkUrl)
        return RemoteRelease(
            apkUrl = apkUrl,
            fileName = fileName,
            modTag = modTag,
            contentLengthBytes = sizeBytes
        )
    }

    fun hasEnoughStorage(context: Context, requiredBytes: Long): Boolean {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return true
        return try {
            val stat = android.os.StatFs(dir.absolutePath)
            val minNeeded = maxOf(requiredBytes * 2L, 150L * 1024L * 1024L)
            stat.availableBytes >= minNeeded
        } catch (_: Exception) {
            true
        }
    }

    fun getCacheSizeBytes(context: Context): Long {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return 0L
        return dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    fun clearApkCache(context: Context): Int {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return 0
        var count = 0
        dir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".apk") || f.name.endsWith(".part"))) {
                if (f.delete()) count++
            }
        }
        return count
    }

    fun copyToRollbackVault(context: Context, appId: String, apkFile: File): String {
        return try {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return ""
            val vaultFile = File(dir, "rollback_${appId}.apk")
            if (apkFile.absolutePath == vaultFile.absolutePath) return vaultFile.absolutePath
            apkFile.copyTo(vaultFile, overwrite = true)
            vaultFile.absolutePath
        } catch (_: Exception) {
            ""
        }
    }

    fun formatSpeedAndEta(bytesPerSec: Long, etaSec: Long): String {
        val mbPerSec = bytesPerSec / (1024.0 * 1024.0)
        val speedStr = if (mbPerSec >= 1.0) String.format("%.1f MB/s", mbPerSec) else "${(bytesPerSec / 1024L).coerceAtLeast(1L)} KB/s"
        val etaStr = if (etaSec in 1..3600) {
            if (etaSec >= 60) "${etaSec / 60}m ${etaSec % 60}s left" else "${etaSec}s left"
        } else ""
        return if (etaStr.isNotEmpty()) "$speedStr • $etaStr" else speedStr
    }

    fun downloadApk(
        context: Context,
        apkUrl: String,
        cancellation: DownloadCancellation? = null,
        onSpeed: ((Long, Long) -> Unit)? = null,
        onProgress: ((Int, Long, Long) -> Unit)? = null
    ): DownloadResult {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: throw IllegalStateException("Downloads dir unavailable")
        if (!dir.exists()) dir.mkdirs()

        val rawName = extractFileNameFromUrl(apkUrl)
        val fileName = if (rawName.endsWith(".apk", ignoreCase = true)) rawName else "update_${System.currentTimeMillis()}.apk"
        val outFile = File(dir, fileName)
        val partFile = File(dir, "$fileName.part")

        dir.listFiles()?.forEach { existing ->
            if ((existing.name.endsWith(".part") && existing.name != "$fileName.part") ||
                (existing.name.endsWith(".apk") && existing.name != fileName && !existing.name.startsWith("rollback_"))
            ) {
                existing.delete()
            }
        }

        val existingBytes = if (partFile.exists() && partFile.length() > 0L) partFile.length() else 0L
        val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            if (existingBytes > 0L) {
                setRequestProperty("Range", "bytes=$existingBytes-")
            }
        }
        cancellation?.activeConnection = conn

        var downloadedBytes = 0L
        var totalBytes = -1L

        try {
            if (cancellation?.cancelled?.get() == true) throw CancelledException()
            val code = conn.responseCode
            val isResuming = existingBytes > 0L && code == HttpURLConnection.HTTP_PARTIAL
            if (!isResuming && partFile.exists()) {
                partFile.delete()
                if (code == 416) {
                    conn.disconnect()
                    return downloadApk(context, apkUrl, cancellation, onSpeed, onProgress)
                }
            }
            downloadedBytes = if (isResuming) existingBytes else 0L
            val remaining = conn.contentLengthLong
            totalBytes = if (remaining > 0L) downloadedBytes + remaining else -1L
            var lastPercent = -1
            var lastReportedBytes = downloadedBytes
            val startedAtMs = System.currentTimeMillis()
            val sessionStartBytes = downloadedBytes
            val buffer = ByteArray(65536)

            conn.inputStream.use { input ->
                FileOutputStream(partFile, isResuming).use { output ->
                    while (true) {
                        if (cancellation?.cancelled?.get() == true) {
                            throw CancelledException()
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        val elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(1L)
                        val speedBps = ((downloadedBytes - sessionStartBytes) * 1000L) / elapsedMs
                        val etaSec = if (totalBytes > downloadedBytes && speedBps > 0L) {
                            (totalBytes - downloadedBytes) / speedBps
                        } else {
                            -1L
                        }
                        if (onProgress != null) {
                            if (totalBytes > 0) {
                                val percent = ((downloadedBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    onSpeed?.invoke(speedBps, etaSec)
                                    onProgress(percent, downloadedBytes, totalBytes)
                                }
                            } else if (downloadedBytes - lastReportedBytes >= 524288L) {
                                lastReportedBytes = downloadedBytes
                                onSpeed?.invoke(speedBps, -1L)
                                onProgress(-1, downloadedBytes, -1L)
                            }
                        }
                    }
                    output.flush()
                    output.fd.sync()
                }
            }

            val header = ByteArray(4)
            val headerRead = FileInputStream(partFile).use { it.read(header) }
            if (headerRead < 4 || !isValidZipHeader(header)) {
                throw IOException("Downloaded file is not a valid APK/ZIP archive")
            }

            if (outFile.exists()) outFile.delete()
            if (!partFile.renameTo(outFile)) {
                throw IOException("Failed to finalize downloaded APK")
            }
        } catch (t: Throwable) {
            if (cancellation?.cancelled?.get() == true) {
                partFile.delete()
                throw CancelledException()
            }
            if (downloadedBytes == 0L) partFile.delete()
            throw t
        } finally {
            cancellation?.activeConnection = null
            conn.disconnect()
        }

        val shaHex = sha256File(outFile)
        return DownloadResult(
            file = outFile,
            sha256 = shaHex,
            byteSize = outFile.length()
        )
    }

    fun installIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    class CancelledException : IOException("Download cancelled")
}
