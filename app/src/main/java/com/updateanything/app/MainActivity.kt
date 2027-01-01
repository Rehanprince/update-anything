package com.updateanything.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.progressindicator.CircularProgressIndicator
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var apps: MutableList<AppSource>
    private var displayedApps: List<AppSource> = emptyList()
    private lateinit var adapter: AppAdapter
    private lateinit var tvStatus: TextView
    private lateinit var tvLastChecked: TextView
    private lateinit var tvPendingTitle: TextView
    private lateinit var tvEmptyState: TextView
    private lateinit var bannerProgressRing: CircularProgressIndicator
    private lateinit var btnCheckAll: MaterialButton
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var recycler: RecyclerView

    private lateinit var tabAppsContainer: LinearLayout
    private lateinit var tabHistoryContainer: LinearLayout
    private lateinit var tabSettingsContainer: LinearLayout
    private lateinit var navApps: LinearLayout
    private lateinit var navHistory: LinearLayout
    private lateinit var navSettings: LinearLayout
    private lateinit var tvInstallPermStatus: TextView
    private lateinit var tvUpdateHistory: TextView

    private val executor = Executors.newSingleThreadExecutor()
    private val checkExecutor = Executors.newFixedThreadPool(3)
    private val pendingQueue = ArrayDeque<Pair<String, Boolean>>() // (appId, downloadAndInstall)
    @Volatile
    private var activeAppId: String? = null
    @Volatile
    private var activeDownloadAndInstall: Boolean = false
    @Volatile
    private var isParallelChecking: Boolean = false
    @Volatile
    private var activeCancellation: ApkUpdater.DownloadCancellation? = null
    private val installingIds = HashSet<String>()
    private val installingStartedAtMs = HashMap<String, Long>()
    private val expandedIds = HashSet<String>()
    private val animatedIds = HashSet<String>()
    private var pendingInstallFile: Pair<String, File>? = null
    private var installReceiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.rootContainer)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }

        tvStatus = findViewById(R.id.tvStatus)
        tvLastChecked = findViewById(R.id.tvLastChecked)
        tvPendingTitle = findViewById(R.id.tvPendingTitle)
        tvEmptyState = findViewById(R.id.tvEmptyState)
        bannerProgressRing = findViewById(R.id.bannerProgressRing)
        btnCheckAll = findViewById(R.id.btnCheckAll)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        tabAppsContainer = findViewById(R.id.tabAppsContainer)
        tabHistoryContainer = findViewById(R.id.tabHistoryContainer)
        tabSettingsContainer = findViewById(R.id.tabSettingsContainer)
        navApps = findViewById(R.id.navApps)
        navHistory = findViewById(R.id.navHistory)
        navSettings = findViewById(R.id.navSettings)
        tvInstallPermStatus = findViewById(R.id.tvInstallPermStatus)
        tvUpdateHistory = findViewById(R.id.tvUpdateHistory)

        apps = AppStore.load(this)

        recycler = findViewById(R.id.recyclerApps)
        recycler.layoutManager = LinearLayoutManager(this)
        adapter = AppAdapter()
        recycler.adapter = adapter

        swipeRefresh.setColorSchemeColors(ContextCompat.getColor(this, R.color.accent_lime))
        swipeRefresh.setProgressBackgroundColorSchemeColor(ContextCompat.getColor(this, R.color.surface_card))
        swipeRefresh.setOnRefreshListener {
            queueChecks(downloadIfPending = false)
        }

        btnCheckAll.setOnClickListener { queueChecks(downloadIfPending = true) }
        findViewById<ImageButton>(R.id.btnRefresh).setOnClickListener {
            queueChecks(downloadIfPending = false)
        }

        findViewById<MaterialButton>(R.id.btnOpenInstallSettings).setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
            )
        }
        findViewById<MaterialButton>(R.id.btnAddCustomApp).setOnClickListener {
            showAddCustomAppDialog()
        }

        navApps.setOnClickListener { selectTab(0) }
        navHistory.setOnClickListener { selectTab(1) }
        navSettings.setOnClickListener { selectTab(2) }
        selectTab(0)

        installReceiver = InstallSessionHelper.registerReceiver(this) { appId, status, message, confirmIntent ->
            handleInstallCallback(appId, status, message, confirmIntent)
        }

        scheduleBackgroundChecks()
        reconcileInstalledStates()
        rebuildDisplayedList()
        refreshSummary()

        // Silently check for updates on launch only if never checked or stale (>6 hours)
        val latestCheck = apps.maxOfOrNull { it.lastCheckedAtMs } ?: 0L
        if (latestCheck == 0L || System.currentTimeMillis() - latestCheck > TimeUnit.HOURS.toMillis(6)) {
            queueChecks(downloadIfPending = false)
        }
    }

    private fun selectTab(tabIndex: Int) {
        tabAppsContainer.visibility = if (tabIndex == 0) View.VISIBLE else View.GONE
        tabHistoryContainer.visibility = if (tabIndex == 1) View.VISIBLE else View.GONE
        tabSettingsContainer.visibility = if (tabIndex == 2) View.VISIBLE else View.GONE

        navApps.setBackgroundResource(if (tabIndex == 0) R.drawable.bg_nav_active_pill else 0)
        navHistory.setBackgroundResource(if (tabIndex == 1) R.drawable.bg_nav_active_pill else 0)
        navSettings.setBackgroundResource(if (tabIndex == 2) R.drawable.bg_nav_active_pill else 0)

        if (tabIndex == 1) {
            refreshHistoryTab()
        } else if (tabIndex == 2) {
            val allowed = packageManager.canRequestPackageInstalls()
            val trackedSummary = apps.joinToString("\n") { app ->
                val v = ApkUpdater.getInstalledVersion(this, app)
                val pkgNote = if (app.packageName.isNotBlank()) " (${app.packageName})" else ""
                "• ${app.name}: " + (if (v != null) "v$v$pkgNote" else "Not installed")
            }
            tvInstallPermStatus.text = (if (allowed) {
                "Install unknown apps: Allowed\n\n"
            } else {
                "Install unknown apps: Not allowed yet (required to install updates)\n\n"
            }) + "Tracked apps:\n$trackedSummary"
        }
    }

    private fun refreshHistoryTab() {
        val allHistory = apps.flatMap { app ->
            app.updateHistory.map { entry -> "${app.name}\n$entry" }
        }
        tvUpdateHistory.text = if (allHistory.isNotEmpty()) {
            allHistory.joinToString("\n\n")
        } else {
            "No updates recorded yet."
        }
    }

    private fun reconcileInstalledStates() {
        var changed = false
        apps.forEachIndexed { idx, app ->
            val installedVer = ApkUpdater.getInstalledVersion(this, app) ?: return@forEachIndexed
            val tagVer = ApkUpdater.extractVersionFromUrl(app.lastRemoteModTag)
            val updatedByTag = !tagVer.isNullOrBlank() && !ApkUpdater.isUpdateAvailable(installedVer, tagVer)
            val updatedByInstalledVer = app.lastApkVersionName.isNotBlank() && installedVer == app.lastApkVersionName
            if (app.updateAvailable && (updatedByTag || updatedByInstalledVer)) {
                ApkUpdater.cancelNotification(this, app.name)
                apps[idx] = app.copy(updateAvailable = false)
                changed = true
            }
        }
        if (changed) AppStore.save(this, apps)
    }

    override fun onResume() {
        super.onResume()
        val now = System.currentTimeMillis()
        val staleInstalling = installingIds.filter { id ->
            now - (installingStartedAtMs[id] ?: 0L) > TimeUnit.SECONDS.toMillis(15)
        }
        if (staleInstalling.isNotEmpty()) {
            staleInstalling.forEach {
                installingIds.remove(it)
                installingStartedAtMs.remove(it)
            }
        }
        if (activeAppId == null && installingIds.isEmpty()) {
            apps = AppStore.load(this)
            // Re-sync updateAvailable flag against newly installed packages
            var changed = false
            apps.forEachIndexed { idx, app ->
                val installedVer = ApkUpdater.getInstalledVersion(this, app)
                if (installedVer != null && app.updateAvailable &&
                    ((app.lastApkVersionName.isNotBlank() && installedVer == app.lastApkVersionName) ||
                        (app.lastInstalledModTag.isNotBlank() && app.lastInstalledModTag == app.lastRemoteModTag))
                ) {
                    ApkUpdater.cancelNotification(this, app.name)
                    apps[idx] = app.copy(updateAvailable = false)
                    changed = true
                }
            }
            if (changed) AppStore.save(this, apps)
            rebuildDisplayedList()
            refreshSummary()
        }

        val queued = pendingInstallFile
        if (queued != null && queued.second.exists() && packageManager.canRequestPackageInstalls()) {
            pendingInstallFile = null
            launchSessionInstall(queued.first, queued.second)
        }
    }

    override fun onDestroy() {
        pendingQueue.clear()
        activeCancellation?.cancel()
        installReceiver?.let { runCatching { unregisterReceiver(it) } }
        executor.shutdownNow()
        checkExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun isAppUpdated(app: AppSource, installedVer: String? = ApkUpdater.getInstalledVersion(this, app)): Boolean {
        if (installedVer == null) return false
        if (app.updateAvailable) return false
        if (app.lastApkVersionName.isNotBlank() && installedVer == app.lastApkVersionName) {
            return true
        }
        val tagVer = ApkUpdater.extractVersionFromUrl(app.lastRemoteModTag)
        return !tagVer.isNullOrBlank() && !ApkUpdater.isUpdateAvailable(installedVer, tagVer)
    }

    private fun hasVisibleUpdate(app: AppSource): Boolean {
        if (app.id == activeAppId || installingIds.contains(app.id)) return true
        return app.updateAvailable && !isAppUpdated(app)
    }

    private fun rebuildDisplayedList() {
        displayedApps = apps.sortedBy { if (hasVisibleUpdate(it)) 0 else 1 }
        tvEmptyState.visibility = if (displayedApps.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun refreshSummary() {
        val pendingCount = apps.count { it.updateAvailable && !isAppUpdated(it) }
        val isChecking = isParallelChecking || activeAppId != null || pendingQueue.isNotEmpty() || installingIds.isNotEmpty()

        tvPendingTitle.text = when {
            installingIds.isNotEmpty() -> "Installing update..."
            isChecking -> "Checking for updates..."
            pendingCount == 0 -> "All apps up to date"
            pendingCount == 1 -> "1 update available"
            else -> "$pendingCount updates available"
        }

        if (isChecking) {
            bannerProgressRing.isIndeterminate = true
        } else {
            bannerProgressRing.isIndeterminate = false
            bannerProgressRing.progress = 100
            swipeRefresh.isRefreshing = false
        }

        val canUpdateAll = pendingCount > 0 && !isChecking
        btnCheckAll.isEnabled = canUpdateAll
        btnCheckAll.alpha = if (canUpdateAll) 1.0f else 0.45f

        val latestCheck = apps.maxOfOrNull { it.lastCheckedAtMs } ?: 0L
        tvLastChecked.text = if (latestCheck > 0L) {
            val rel = DateUtils.getRelativeTimeSpanString(
                latestCheck,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS
            )
            "Last checked: $rel"
        } else {
            "Last checked: never"
        }
        if (!isChecking) {
            tvStatus.text = if (pendingCount == 0) {
                "Auto-checks every 15m"
            } else {
                "Tap Update to install latest"
            }
        }
        refreshHistoryTab()
    }

    private fun scheduleBackgroundChecks() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "update_anything_periodic",
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    private fun queueChecks(downloadIfPending: Boolean) {
        if (downloadIfPending) {
            apps.filter { it.updateAvailable && !isAppUpdated(it) }.forEach { app ->
                enqueueItem(app.id, true)
            }
            startNextInQueue()
            return
        }
        if (isParallelChecking) return
        isParallelChecking = true
        refreshSummary()
        tvStatus.text = "Syncing sources & checking updates..."

        checkExecutor.execute {
            runCatching {
                val remoteJson = ApkUpdater.fetchHtml(AppStore.REMOTE_SOURCES_URL)
                val merged = AppStore.mergeRemoteManifest(apps, remoteJson)
                runOnUiThread {
                    apps = merged
                    AppStore.save(this, apps)
                    rebuildDisplayedList()
                }
            }
            val snapshot = apps.toList()
            val latch = java.util.concurrent.CountDownLatch(snapshot.size)
            for (app in snapshot) {
                checkExecutor.execute {
                    try {
                        val now = System.currentTimeMillis()
                        val release = ApkUpdater.resolveRemoteRelease(app.pageUrl, app.linkPattern)
                        runOnUiThread {
                            val idx = apps.indexOfFirst { it.id == app.id }
                            if (idx >= 0) {
                                if (release == null) {
                                    apps[idx] = apps[idx].copy(lastCheckedAtMs = now)
                                } else {
                                    val installedVer = ApkUpdater.getInstalledVersion(this, apps[idx])
                                    val hasUpdate = ApkUpdater.hasPendingUpdate(apps[idx], installedVer, release)
                                    if (!hasUpdate) ApkUpdater.cancelNotification(this, apps[idx].name)
                                    apps[idx] = apps[idx].copy(
                                        lastCheckedAtMs = now,
                                        lastRemoteModTag = release.modTag,
                                        lastRemoteSizeBytes = if (release.contentLengthBytes > 0) release.contentLengthBytes else apps[idx].lastRemoteSizeBytes,
                                        updateAvailable = hasUpdate
                                    )
                                }
                                AppStore.save(this, apps)
                                rebuildDisplayedList()
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
            isParallelChecking = false
            runOnUiThread {
                rebuildDisplayedList()
                refreshSummary()
            }
        }
    }

    private fun enqueueItem(appId: String, downloadAndInstall: Boolean) {
        if (activeAppId == appId) return
        if (pendingQueue.any { it.first == appId }) return
        pendingQueue.addLast(appId to downloadAndInstall)
    }

    private fun startNextInQueue() {
        if (activeAppId != null) return
        val next = pendingQueue.pollFirst() ?: run {
            rebuildDisplayedList()
            refreshSummary()
            return
        }
        processAppUpdate(next.first, next.second)
    }

    private fun launchSessionInstall(appId: String, apkFile: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallFile = appId to apkFile
            Toast.makeText(this, "Allow 'Install unknown apps' to continue", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }

        val appIdx = apps.indexOfFirst { it.id == appId }
        val app = apps.getOrNull(appIdx)
        val targetPkg = app?.packageName.orEmpty()
        if (ApkUpdater.hasSignatureConflict(this, apkFile, targetPkg)) {
            AlertDialog.Builder(this)
                .setTitle("Signature Conflict")
                .setMessage("${app?.name ?: "App"} is currently installed with a different developer signature. Uninstall the old app first to install this update?")
                .setPositiveButton("Uninstall Old") { _, _ ->
                    pendingInstallFile = appId to apkFile
                    startActivity(
                        Intent(Intent.ACTION_DELETE, Uri.parse("package:$targetPkg"))
                    )
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        installingIds.add(appId)
        installingStartedAtMs[appId] = System.currentTimeMillis()
        rebuildDisplayedList()
        refreshSummary()
        tvStatus.text = "Installing ${app?.name ?: "update"}..."

        executor.execute {
            try {
                InstallSessionHelper.startSessionInstall(this, appId, apkFile) { pct ->
                    runOnUiThread {
                        val dispPos = displayedApps.indexOfFirst { it.id == appId }
                        val vh = if (dispPos >= 0) recycler.findViewHolderForAdapterPosition(dispPos) as? AppAdapter.VH else null
                        vh?.let {
                            it.progressRing.visibility = View.VISIBLE
                            it.progressRing.isIndeterminate = false
                            it.progressRing.progress = pct
                            it.tvLast.text = "Installing ($pct%)"
                            it.btnUpdate.text = "Installing"
                        }
                    }
                }
            } catch (_: Exception) {
                installingIds.remove(appId)
                installingStartedAtMs.remove(appId)
                runOnUiThread {
                    rebuildDisplayedList()
                    refreshSummary()
                    startActivity(ApkUpdater.installIntent(this, apkFile))
                }
            }
        }
    }

    private fun handleInstallCallback(appId: String, status: Int, message: String?, confirmIntent: Intent?) {
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && confirmIntent != null) {
            confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(confirmIntent)
            return
        }
        installingIds.remove(appId)
        installingStartedAtMs.remove(appId)
        val idx = apps.indexOfFirst { it.id == appId }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            if (idx >= 0) {
                val app = apps[idx]
                ApkUpdater.cancelNotification(this, app.name)
                val freshVer = ApkUpdater.getInstalledVersion(this, app) ?: app.lastApkVersionName
                val freshCode = ApkUpdater.getInstalledVersionCode(this, app)
                val freshCert = if (app.packageName.isNotBlank()) ApkUpdater.getInstalledCertSha256(this, app.packageName) else ""
                apps[idx] = app.copy(
                    lastApkVersionName = freshVer,
                    installedVersionCode = if (freshCode > 0L) freshCode else app.installedVersionCode,
                    installedCertSha256 = freshCert.ifBlank { app.installedCertSha256 },
                    lastInstalledModTag = app.lastRemoteModTag.ifBlank { app.lastInstalledModTag },
                    updateAvailable = false
                )
                AppStore.save(this, apps)
                tvStatus.text = "${app.name} updated!"
            }
            Toast.makeText(this, "Update installed!", Toast.LENGTH_SHORT).show()
        } else {
            tvStatus.text = "Install failed: ${message ?: "cancelled"}"
        }
        rebuildDisplayedList()
        refreshSummary()
        startNextInQueue()
    }

    private fun processAppUpdate(appId: String, downloadAndInstall: Boolean) {
        val idx = apps.indexOfFirst { it.id == appId }
        if (idx < 0) {
            startNextInQueue()
            return
        }
        val app = apps[idx]
        val cancellation = ApkUpdater.DownloadCancellation()
        activeAppId = appId
        activeDownloadAndInstall = downloadAndInstall
        activeCancellation = cancellation
        rebuildDisplayedList()
        refreshSummary()
        tvStatus.text = "Checking ${app.name}..."

        executor.execute {
            try {
                val now = System.currentTimeMillis()
                val release = ApkUpdater.resolveRemoteRelease(app.pageUrl, app.linkPattern)
                val currentIdx = apps.indexOfFirst { it.id == appId }
                if (currentIdx < 0) return@execute

                if (release == null) {
                    apps[currentIdx] = apps[currentIdx].copy(lastCheckedAtMs = now)
                    AppStore.save(this, apps)
                    activeAppId = null
                    activeCancellation = null
                    runOnUiThread {
                        tvStatus.text = "${app.name}: no APK link found"
                        startNextInQueue()
                    }
                    return@execute
                }

                val installedVer = ApkUpdater.getInstalledVersion(this, apps[currentIdx])
                val hasUpdate = ApkUpdater.hasPendingUpdate(apps[currentIdx], installedVer, release)

                apps[currentIdx] = apps[currentIdx].copy(
                    lastCheckedAtMs = now,
                    lastRemoteModTag = release.modTag,
                    lastRemoteSizeBytes = if (release.contentLengthBytes > 0) release.contentLengthBytes else apps[currentIdx].lastRemoteSizeBytes,
                    updateAvailable = hasUpdate
                )
                AppStore.save(this, apps)

                if (!hasUpdate || !downloadAndInstall) {
                    if (!hasUpdate) ApkUpdater.cancelNotification(this, apps[currentIdx].name)
                    activeAppId = null
                    activeCancellation = null
                    runOnUiThread {
                        tvStatus.text = if (hasUpdate) "${app.name}: ${release.modTag} available" else "${app.name}: Up to date"
                        startNextInQueue()
                    }
                    return@execute
                }

                runOnUiThread {
                    val sizeLabel = ApkUpdater.formatFileSize(release.contentLengthBytes)
                    tvStatus.text = if (sizeLabel.isNotEmpty()) {
                        "Downloading ${app.name} ($sizeLabel)..."
                    } else {
                        "Downloading ${app.name}..."
                    }
                }

                val dl = ApkUpdater.downloadApk(this, release.apkUrl, cancellation) { percent, doneBytes, totalBytes ->
                    runOnUiThread {
                        val doneLabel = ApkUpdater.formatFileSize(doneBytes).ifEmpty { "0 MB" }
                        val totalLabel = ApkUpdater.formatFileSize(totalBytes)
                        if (percent >= 0) {
                            bannerProgressRing.isIndeterminate = false
                            bannerProgressRing.progress = percent
                            tvStatus.text = if (totalLabel.isNotEmpty()) {
                                "${app.name} • $doneLabel / $totalLabel"
                            } else {
                                "Downloading ${app.name} ($percent%)"
                            }
                        } else {
                            bannerProgressRing.isIndeterminate = true
                            tvStatus.text = "Downloading ${app.name} • $doneLabel"
                        }
                        val dispPos = displayedApps.indexOfFirst { it.id == appId }
                        val vh = if (dispPos >= 0) recycler.findViewHolderForAdapterPosition(dispPos) as? AppAdapter.VH else null
                        vh?.let {
                            it.progressRing.visibility = View.VISIBLE
                            if (percent >= 0) {
                                it.progressRing.isIndeterminate = false
                                it.progressRing.progress = percent
                                it.tvLast.text = if (totalLabel.isNotEmpty()) {
                                    "$totalLabel • Downloading ($percent%)"
                                } else {
                                    "Downloading ($percent%)"
                                }
                            } else {
                                it.progressRing.isIndeterminate = true
                                it.tvLast.text = "Downloading ($doneLabel)"
                            }
                            it.btnUpdate.text = "Cancel"
                        }
                    }
                }

                val saveIdx = apps.indexOfFirst { it.id == appId }
                if (saveIdx >= 0) {
                    val cur = apps[saveIdx]
                    val detectedPkg = ApkUpdater.getApkPackageName(this, dl.file)
                        ?.takeIf { it.isNotBlank() } ?: cur.packageName
                    val apkVerName = ApkUpdater.getApkVersionName(this, dl.file).orEmpty()
                    val apkCert = ApkUpdater.getApkCertSha256(this, dl.file)
                    val prevLabel = cur.lastRemoteModTag.ifBlank {
                        if (installedVer != null) "v$installedVer" else "New"
                    }
                    val newLabel = release.modTag.ifBlank { "v$apkVerName" }
                    val histEntry = "$prevLabel → $newLabel • ${ApkUpdater.formatTimestamp(now)}"
                    val updatedHist = (listOf(histEntry) + cur.updateHistory).distinct().take(10)
                    apps[saveIdx] = cur.copy(
                        packageName = detectedPkg,
                        lastApkUrl = release.apkUrl,
                        lastApkVersionName = apkVerName,
                        lastCheckedAtMs = now,
                        lastRemoteModTag = release.modTag,
                        lastRemoteSizeBytes = dl.byteSize,
                        lastApkSha256 = dl.sha256,
                        installedCertSha256 = apkCert.ifBlank { cur.installedCertSha256 },
                        lastNotifiedTag = release.modTag,
                        updateHistory = updatedHist,
                        updateAvailable = true
                    )
                    AppStore.save(this, apps)
                }

                activeAppId = null
                activeCancellation = null
                runOnUiThread {
                    launchSessionInstall(appId, dl.file)
                }
            } catch (_: ApkUpdater.CancelledException) {
                activeAppId = null
                activeCancellation = null
                runOnUiThread {
                    tvStatus.text = "${app.name}: cancelled"
                    startNextInQueue()
                }
            } catch (e: Exception) {
                activeAppId = null
                activeCancellation = null
                runOnUiThread {
                    tvStatus.text = "${app.name} error: ${e.message}"
                    startNextInQueue()
                }
            }
        }
    }

    inner class AppAdapter : RecyclerView.Adapter<AppAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val tvIcon: TextView = v.findViewById(R.id.tvAppIcon)
            val ivIcon: ShapeableImageView = v.findViewById(R.id.ivAppIcon)
            val tvName: TextView = v.findViewById(R.id.tvAppName)
            val tvLast: TextView = v.findViewById(R.id.tvLastVersion)
            val tvDetails: TextView = v.findViewById(R.id.tvDetails)
            val btnChevron: ImageButton = v.findViewById(R.id.btnChevron)
            val progressRing: CircularProgressIndicator = v.findViewById(R.id.progressRing)
            val btnUpdate: MaterialButton = v.findViewById(R.id.btnUpdate)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
            return VH(v)
        }

        override fun getItemCount() = displayedApps.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val app = displayedApps[position]
            val isRunning = app.id == activeAppId && activeDownloadAndInstall
            val isInstalling = installingIds.contains(app.id)

            val appIcon = ApkUpdater.getAppIcon(this@MainActivity, app)
            if (appIcon != null) {
                holder.ivIcon.setImageDrawable(appIcon)
                holder.ivIcon.visibility = View.VISIBLE
                holder.tvIcon.visibility = View.GONE
            } else {
                holder.tvIcon.text = app.name.firstOrNull()?.uppercase() ?: "A"
                holder.tvIcon.visibility = View.VISIBLE
                holder.ivIcon.visibility = View.GONE
            }

            holder.tvName.text = app.name
            val installedVer = ApkUpdater.getInstalledVersion(this@MainActivity, app)
            val isUpdated = installedVer != null && !app.updateAvailable && isAppUpdated(app, installedVer)
            val sizeText = ApkUpdater.formatFileSize(app.lastRemoteSizeBytes)
            val tagText = app.lastRemoteModTag.ifBlank {
                if (installedVer != null) "v$installedVer" else "New"
            }

            holder.tvLast.text = when {
                isInstalling -> "Installing..."
                isRunning -> "Checking..."
                isUpdated && sizeText.isNotEmpty() -> "✓ Updated • $sizeText • $tagText"
                isUpdated -> "✓ Updated • $tagText"
                installedVer != null && sizeText.isNotEmpty() -> "$sizeText • $tagText available"
                installedVer != null -> "$tagText update available"
                sizeText.isNotEmpty() -> "$sizeText • $tagText ready"
                else -> "$tagText ready to install"
            }

            holder.btnUpdate.text = when {
                isInstalling -> "Installing"
                isRunning -> "Cancel"
                isUpdated -> "Updated"
                installedVer != null -> "Update"
                else -> "Install"
            }
            val lime = ContextCompat.getColor(this@MainActivity, R.color.accent_lime)
            when {
                isRunning -> {
                    holder.btnUpdate.setTextColor(Color.WHITE)
                    holder.btnUpdate.strokeColor = ColorStateList.valueOf(Color.parseColor("#88FFFFFF"))
                    holder.btnUpdate.alpha = 1.0f
                }
                isInstalling -> {
                    holder.btnUpdate.setTextColor(lime)
                    holder.btnUpdate.strokeColor = ColorStateList.valueOf(Color.parseColor("#4D6620"))
                    holder.btnUpdate.alpha = 0.75f
                }
                isUpdated -> {
                    holder.btnUpdate.setTextColor(lime)
                    holder.btnUpdate.strokeColor = ColorStateList.valueOf(Color.parseColor("#4D6620"))
                    holder.btnUpdate.alpha = 0.75f
                }
                else -> {
                    holder.btnUpdate.setTextColor(lime)
                    holder.btnUpdate.strokeColor = ColorStateList.valueOf(Color.parseColor("#66CEFA00"))
                    holder.btnUpdate.alpha = 1.0f
                }
            }

            if (isRunning || isInstalling) {
                holder.progressRing.visibility = View.VISIBLE
                holder.progressRing.isIndeterminate = true
            } else {
                holder.progressRing.visibility = View.GONE
            }

            val expanded = expandedIds.contains(app.id)
            holder.tvDetails.visibility = if (expanded) View.VISIBLE else View.GONE
            holder.btnChevron.rotation = if (expanded) 180f else 0f
            val curVerText = if (installedVer != null) "v$installedVer" else "Not installed"
            val latestVerText = app.lastRemoteModTag.ifBlank { "Tap Update to check" }
            val lastChange = app.updateHistory.firstOrNull()
            holder.tvDetails.text = if (lastChange != null) {
                "Installed: $curVerText\nLatest: $latestVerText\nHistory: $lastChange"
            } else {
                "Installed: $curVerText\nLatest: $latestVerText"
            }

            holder.btnChevron.setOnClickListener {
                if (expandedIds.contains(app.id)) {
                    expandedIds.remove(app.id)
                } else {
                    expandedIds.add(app.id)
                }
                val pos = holder.adapterPosition
                if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos)
            }

            if (animatedIds.add(app.id)) {
                holder.itemView.alpha = 0f
                holder.itemView.translationY = 18f
                holder.itemView.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(240)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }

            holder.btnUpdate.setOnClickListener {
                if (isInstalling) return@setOnClickListener
                if (app.id == activeAppId) {
                    activeCancellation?.cancel()
                } else {
                    enqueueItem(app.id, true)
                    startNextInQueue()
                }
            }
            holder.btnUpdate.setOnLongClickListener {
                if (isRunning || isInstalling || installedVer == null || isUpdated) return@setOnLongClickListener false
                val tag = app.lastRemoteModTag.ifBlank { "latest" }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Mark as Updated")
                    .setMessage("Mark ${app.name} ($tag) as already updated?")
                    .setPositiveButton("Yes") { _, _ ->
                        val i = apps.indexOfFirst { it.id == app.id }
                        if (i >= 0) {
                            ApkUpdater.cancelNotification(this@MainActivity, apps[i].name)
                            apps[i] = apps[i].copy(
                                lastInstalledModTag = apps[i].lastRemoteModTag,
                                lastApkVersionName = installedVer,
                                updateAvailable = false
                            )
                            AppStore.save(this@MainActivity, apps)
                            rebuildDisplayedList()
                            refreshSummary()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                true
            }
        }
    }

    private fun showAddCustomAppDialog() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val etName = android.widget.EditText(this).apply {
            hint = "App Name (e.g. Spotify Mod)"
            setSingleLine()
        }
        val etUrl = android.widget.EditText(this).apply {
            hint = "Download Page / GitHub API URL"
            setSingleLine()
        }
        val etPkg = android.widget.EditText(this).apply {
            hint = "Package Name (optional, e.g. com.example.app)"
            setSingleLine()
        }
        container.addView(etName)
        container.addView(etUrl)
        container.addView(etPkg)

        AlertDialog.Builder(this)
            .setTitle("Add Custom App")
            .setView(container)
            .setPositiveButton("Add") { _, _ ->
                val name = etName.text.toString().trim()
                val url = etUrl.text.toString().trim()
                val pkg = etPkg.text.toString().trim()
                if (name.isEmpty() || !url.startsWith("http")) {
                    Toast.makeText(this, "Enter a valid name and http(s) URL", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val id = "custom_" + name.lowercase().replace(Regex("[^a-z0-9]+"), "_") + "_" + (System.currentTimeMillis() % 10000)
                apps.add(
                    AppSource(
                        id = id,
                        name = name,
                        pageUrl = url,
                        packageName = pkg,
                        isCustom = true
                    )
                )
                AppStore.save(this, apps)
                rebuildDisplayedList()
                refreshSummary()
                selectTab(0)
                queueChecks(downloadIfPending = false)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
