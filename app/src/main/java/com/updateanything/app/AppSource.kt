package com.updateanything.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class AppSource(
    val id: String,
    val name: String,
    val pageUrl: String,
    val packageName: String = "",
    val lastApkUrl: String = "",
    val lastApkVersionName: String = "",
    val lastCheckedAtMs: Long = 0L,
    val lastRemoteModTag: String = "",
    val lastRemoteSizeBytes: Long = 0L,
    val lastApkSha256: String = "",
    val lastNotifiedTag: String = "",
    val updateHistory: List<String> = emptyList(),
    val updateAvailable: Boolean = false,
    val linkPattern: String = "",
    val installedCertSha256: String = "",
    val installedVersionCode: Long = 0L,
    val lastInstalledModTag: String = "",
    val isCustom: Boolean = false,
    val fallbackUrls: List<String> = emptyList(),
    val changelog: String = "",
    val ignoredModTag: String = "",
    val autoCheckEnabled: Boolean = true,
    val mutedNotifications: Boolean = false,
    val lastError: String = "",
    val consecutiveFailures: Int = 0,
    val rollbackApkPath: String = "",
    val rollbackModTag: String = "",
    val expectedCertSha256: String = "",
    val lastEtag: String = "",
    val lastModifiedHeader: String = ""
)

object AppStore {
    private val storeLock = Any()
    private const val PREFS = "update_anything_prefs"
    private const val KEY_APPS = "apps_json"
    const val REMOTE_SOURCES_URL = "https://raw.githubusercontent.com/Rehanprince/update-anything/main/sources.json"

    fun defaultSources(): MutableList<AppSource> = mutableListOf(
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
            packageName = "com.snapchat.pro"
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

    fun parseJsonWithMigration(raw: String): Pair<MutableList<AppSource>, Boolean> {
        val arr = JSONArray(raw)
        val list = mutableListOf<AppSource>()
        var migrated = false
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val id = obj.getString("id")
            var pageUrl = obj.getString("pageUrl")
            var pkg = obj.optString("packageName", "")
            var lastUrl = obj.optString("lastApkUrl", "")
            var lastVer = obj.optString("lastApkVersionName", "")
            var modTag = obj.optString("lastRemoteModTag", "")
            var sizeBytes = obj.optLong("lastRemoteSizeBytes", 0L)
            var sha256 = obj.optString("lastApkSha256", "")
            val checkedAt = obj.optLong("lastCheckedAtMs", 0L)

            if (id == "instapro2" && (pageUrl.contains("instapro2apk.in") || pageUrl.contains("instmod.com") || pkg == "com.instapro.android")) {
                pageUrl = "https://www.instamod.app/"
                pkg = "com.instapro2"
                lastUrl = ""
                lastVer = ""
                modTag = ""
                sizeBytes = 0L
                sha256 = ""
                migrated = true
            }
            if (id == "snapchatpro" && (pageUrl.contains("apps2app.com") || pageUrl.contains("apkchatpro.com"))) {
                pageUrl = "https://www.apkchat.pro"
                lastUrl = ""
                lastVer = ""
                modTag = ""
                sizeBytes = 0L
                sha256 = ""
                migrated = true
            }
            val histArr = obj.optJSONArray("updateHistory")
            val history = mutableListOf<String>()
            if (histArr != null) {
                for (h in 0 until histArr.length()) {
                    histArr.optString(h).takeIf { it.isNotBlank() }?.let { history.add(it) }
                }
            }
            val fbArr = obj.optJSONArray("fallbackUrls")
            val fallbacks = mutableListOf<String>()
            if (fbArr != null) {
                for (f in 0 until fbArr.length()) {
                    fbArr.optString(f).takeIf { it.isNotBlank() }?.let { fallbacks.add(it) }
                }
            }
            list.add(
                AppSource(
                    id = id,
                    name = if (id == "instapro2") "InstaPro 2" else obj.getString("name"),
                    pageUrl = pageUrl,
                    packageName = pkg,
                    lastApkUrl = lastUrl,
                    lastApkVersionName = lastVer,
                    lastCheckedAtMs = checkedAt,
                    lastRemoteModTag = modTag,
                    lastRemoteSizeBytes = sizeBytes,
                    lastApkSha256 = sha256,
                    lastNotifiedTag = obj.optString("lastNotifiedTag", ""),
                    updateHistory = history,
                    updateAvailable = obj.optBoolean("updateAvailable", false),
                    linkPattern = obj.optString("linkPattern", ""),
                    installedCertSha256 = obj.optString("installedCertSha256", ""),
                    installedVersionCode = obj.optLong("installedVersionCode", 0L),
                    lastInstalledModTag = obj.optString("lastInstalledModTag", ""),
                    isCustom = obj.optBoolean("isCustom", false),
                    fallbackUrls = fallbacks,
                    changelog = obj.optString("changelog", ""),
                    ignoredModTag = obj.optString("ignoredModTag", ""),
                    autoCheckEnabled = obj.optBoolean("autoCheckEnabled", true),
                    mutedNotifications = obj.optBoolean("mutedNotifications", false),
                    lastError = obj.optString("lastError", ""),
                    consecutiveFailures = obj.optInt("consecutiveFailures", 0),
                    rollbackApkPath = obj.optString("rollbackApkPath", ""),
                    rollbackModTag = obj.optString("rollbackModTag", ""),
                    expectedCertSha256 = obj.optString("expectedCertSha256", ""),
                    lastEtag = obj.optString("lastEtag", ""),
                    lastModifiedHeader = obj.optString("lastModifiedHeader", "")
                )
            )
        }
        if (list.none { it.id == "snapchatpro" }) {
            list.add(
                AppSource(
                    id = "snapchatpro",
                    name = "Snapchat Pro",
                    pageUrl = "https://www.apkchat.pro",
                    packageName = "com.snapchat.pro"
                )
            )
            migrated = true
        }
        if (list.none { it.id == "youtubepro" }) {
            list.add(
                AppSource(
                    id = "youtubepro",
                    name = "YouTube Pro",
                    pageUrl = "https://www.youtubepro.app/",
                    packageName = "com.youtube.pro"
                )
            )
            migrated = true
        }
        if (list.none { it.id == "updateanything" }) {
            list.add(
                AppSource(
                    id = "updateanything",
                    name = "Update Anything",
                    pageUrl = "https://api.github.com/repos/Rehanprince/update-anything/releases/latest",
                    packageName = "com.updateanything.app"
                )
            )
            migrated = true
        }
        return list to migrated
    }

    fun toJsonString(apps: List<AppSource>): String {
        val arr = JSONArray()
        for (app in apps) {
            arr.put(JSONObject().apply {
                put("id", app.id)
                put("name", app.name)
                put("pageUrl", app.pageUrl)
                put("packageName", app.packageName)
                put("lastApkUrl", app.lastApkUrl)
                put("lastApkVersionName", app.lastApkVersionName)
                put("lastCheckedAtMs", app.lastCheckedAtMs)
                put("lastRemoteModTag", app.lastRemoteModTag)
                put("lastRemoteSizeBytes", app.lastRemoteSizeBytes)
                put("lastApkSha256", app.lastApkSha256)
                put("lastNotifiedTag", app.lastNotifiedTag)
                put("updateHistory", JSONArray(app.updateHistory))
                put("updateAvailable", app.updateAvailable)
                if (app.linkPattern.isNotEmpty()) put("linkPattern", app.linkPattern)
                if (app.installedCertSha256.isNotEmpty()) put("installedCertSha256", app.installedCertSha256)
                if (app.installedVersionCode != 0L) put("installedVersionCode", app.installedVersionCode)
                if (app.lastInstalledModTag.isNotEmpty()) put("lastInstalledModTag", app.lastInstalledModTag)
                if (app.isCustom) put("isCustom", true)
                if (app.fallbackUrls.isNotEmpty()) put("fallbackUrls", JSONArray(app.fallbackUrls))
                if (app.changelog.isNotEmpty()) put("changelog", app.changelog)
                if (app.ignoredModTag.isNotEmpty()) put("ignoredModTag", app.ignoredModTag)
                if (!app.autoCheckEnabled) put("autoCheckEnabled", false)
                if (app.mutedNotifications) put("mutedNotifications", true)
                if (app.lastError.isNotEmpty()) put("lastError", app.lastError)
                if (app.consecutiveFailures > 0) put("consecutiveFailures", app.consecutiveFailures)
                if (app.rollbackApkPath.isNotEmpty()) put("rollbackApkPath", app.rollbackApkPath)
                if (app.rollbackModTag.isNotEmpty()) put("rollbackModTag", app.rollbackModTag)
                if (app.expectedCertSha256.isNotEmpty()) put("expectedCertSha256", app.expectedCertSha256)
                if (app.lastEtag.isNotEmpty()) put("lastEtag", app.lastEtag)
                if (app.lastModifiedHeader.isNotEmpty()) put("lastModifiedHeader", app.lastModifiedHeader)
            })
        }
        return arr.toString()
    }

    fun mergeRemoteManifest(local: List<AppSource>, remoteJson: String): MutableList<AppSource> {
        val arr = JSONArray(remoteJson)
        val merged = local.toMutableList()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val id = obj.optString("id").trim()
            val name = obj.optString("name").trim()
            val pageUrl = obj.optString("pageUrl").trim()
            if (id.isEmpty() || name.isEmpty() || pageUrl.isEmpty()) continue
            val pkg = obj.optString("packageName", "").trim()
            val pattern = obj.optString("linkPattern", "").trim()
            val expectedCert = obj.optString("expectedCertSha256", "").trim()
            val fbArr = obj.optJSONArray("fallbackUrls")
            val fallbacks = mutableListOf<String>()
            if (fbArr != null) {
                for (f in 0 until fbArr.length()) {
                    fbArr.optString(f).takeIf { it.isNotBlank() }?.let { fallbacks.add(it) }
                }
            }

            val idx = merged.indexOfFirst { it.id == id }
            if (idx < 0) {
                merged.add(
                    AppSource(
                        id = id,
                        name = name,
                        pageUrl = pageUrl,
                        packageName = pkg,
                        linkPattern = pattern,
                        fallbackUrls = fallbacks,
                        expectedCertSha256 = expectedCert
                    )
                )
            } else {
                val cur = merged[idx]
                if (!cur.isCustom) {
                    val urlChanged = cur.pageUrl != pageUrl
                    merged[idx] = cur.copy(
                        name = name,
                        pageUrl = pageUrl,
                        linkPattern = pattern,
                        fallbackUrls = fallbacks,
                        expectedCertSha256 = expectedCert.ifBlank { cur.expectedCertSha256 },
                        packageName = cur.packageName.ifBlank { pkg },
                        lastApkUrl = if (urlChanged) "" else cur.lastApkUrl,
                        lastRemoteModTag = if (urlChanged) "" else cur.lastRemoteModTag,
                        lastEtag = if (urlChanged) "" else cur.lastEtag,
                        lastModifiedHeader = if (urlChanged) "" else cur.lastModifiedHeader
                    )
                }
            }
        }
        return merged
    }

    fun load(context: Context): MutableList<AppSource> = synchronized(storeLock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_APPS, null)
        if (raw == null) {
            val defaults = defaultSources()
            save(context, defaults)
            return defaults
        }
        val (list, migrated) = parseJsonWithMigration(raw)
        if (migrated) save(context, list)
        return list
    }

    fun save(context: Context, apps: List<AppSource>) = synchronized(storeLock) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APPS, toJsonString(apps))
            .commit()
    }
}
