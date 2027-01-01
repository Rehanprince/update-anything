package com.updateanything.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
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
import com.google.android.material.switchmaterial.SwitchMaterial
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
    private lateinit var etSearchApps: EditText
    private lateinit var btnFilterAll: MaterialButton
    private lateinit var btnFilterUpdates: MaterialButton
    private lateinit var btnFilterInstalled: MaterialButton
    private lateinit var switchWifiOnly: SwitchMaterial
    private lateinit var switchAutoDelete: SwitchMaterial
    private lateinit var switchQuietHours: SwitchMaterial
    private lateinit var switchShizuku: SwitchMaterial
    private lateinit var btnCheckInterval: MaterialButton
    private lateinit var btnClearCache: MaterialButton

    private var searchQuery: String = ""
    private var filterMode: Int = 0 // 0=All, 1=Updates, 2=Installed
    @Volatile
    private var lastSpeedLabel: String = ""
    private var cancelDlReceiver: BroadcastReceiver? = null

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(AppStore.toJsonString(apps).toByteArray()) }
                Toast.makeText(this, "Backup exported!", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "Export failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val json = contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                val (loaded, _) = AppStore.parseJsonWithMigration(json)
                apps = loaded
                AppStore.save(this, apps)
                UpdateWidgetProvider.refreshAll(this)
                rebuildDisplayedList()
                refreshSummary()
                Toast.makeText(this, "Backup imported (${apps.size} apps)", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "Invalid backup file", Toast.LENGTH_SHORT).show()
            }
        }
    }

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
        etSearchApps = findViewById(R.id.etSearchApps)
        btnFilterAll = findViewById(R.id.btnFilterAll)
        btnFilterUpdates = findViewById(R.id.btnFilterUpdates)
        btnFilterInstalled = findViewById(R.id.btnFilterInstalled)
        switchWifiOnly = findViewById(R.id.switchWifiOnly)
        switchAutoDelete = findViewById(R.id.switchAutoDelete)
        switchQuietHours = findViewById(R.id.switchQuietHours)
        switchShizuku = findViewById(R.id.switchShizuku)
        btnCheckInterval = findViewById(R.id.btnCheckInterval)
        btnClearCache = findViewById(R.id.btnClearCache)

        val btnClearSearch = findViewById<TextView>(R.id.btnClearSearch)
        btnClearSearch.setOnClickListener {
            etSearchApps.setText("")
        }
        findViewById<MaterialButton>(R.id.btnClearHistory).setOnClickListener {
            apps = apps.map { it.copy(updateHistory = emptyList()) }.toMutableList()
            AppStore.save(this, apps)
            refreshHistoryTab()
            Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
        }

        etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty().trim()
                btnClearSearch.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                rebuildDisplayedList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        btnFilterAll.setOnClickListener { updateFilterMode(0) }
        btnFilterUpdates.setOnClickListener { updateFilterMode(1) }
        btnFilterInstalled.setOnClickListener { updateFilterMode(2) }

        switchWifiOnly.isChecked = AppPrefs.isWifiOnly(this)
        switchWifiOnly.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setWifiOnly(this, checked)
            scheduleBackgroundChecks()
        }
        switchAutoDelete.isChecked = AppPrefs.isAutoDeleteEnabled(this)
        switchAutoDelete.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setAutoDeleteEnabled(this, checked)
        }
        switchQuietHours.isChecked = AppPrefs.isQuietHoursEnabled(this)
        switchQuietHours.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setQuietHoursEnabled(this, checked)
        }
        switchShizuku.isChecked = AppPrefs.isPreferShizuku(this)
        switchShizuku.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setPreferShizuku(this, checked)
        }
        updateIntervalButtonText()
        btnCheckInterval.setOnClickListener {
            val options = listOf(15L, 60L, 360L, 1440L, 0L)
            val cur = AppPrefs.getCheckIntervalMinutes(this)
            val next = options[(options.indexOf(cur) + 1) % options.size]
            AppPrefs.setCheckIntervalMinutes(this, next)
            updateIntervalButtonText()
            scheduleBackgroundChecks()
        }
        btnClearCache.setOnClickListener {
            val removed = ApkUpdater.clearApkCache(this)
            refreshSettingsTab()
            Toast.makeText(this, "Cleared $removed cached file(s)", Toast.LENGTH_SHORT).show()
        }
        findViewById<MaterialButton>(R.id.btnExportBackup).setOnClickListener {
            exportLauncher.launch("update_anything_backup.json")
        }
        findViewById<MaterialButton>(R.id.btnImportBackup).setOnClickListener {
            importLauncher.launch(arrayOf("application/json", "*/*"))
        }

        cancelDlReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                activeCancellation?.cancel()
            }
        }
        ContextCompat.registerReceiver(
            this,
            cancelDlReceiver,
            IntentFilter(DownloadKeepAliveService.ACTION_CANCEL_DL),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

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

        navApps.setOnClickListener { selectTab(0) }
        navHistory.setOnClickListener { selectTab(1) }
        navSettings.setOnClickListener { selectTab(2) }
        selectTab(0)

        installReceiver = InstallSessionHelper.registerReceiver(this) { appId, status, message, confirmIntent ->
            handleInstallCallback(appId, status, message, confirmIntent)
        }

        scheduleBackgroundChecks()
        reconcileInstalledStates()
        updateFilterMode(0)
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
            refreshSettingsTab()
        }
    }

    private fun refreshSettingsTab() {
        val allowed = packageManager.canRequestPackageInstalls()
        val trackedSummary = apps.joinToString("\n") { app ->
            val v = ApkUpdater.getInstalledVersion(this, app)
            val pkgNote = if (app.packageName.isNotBlank()) " (${app.packageName})" else ""
            "• ${app.name}: " + (if (v != null) "v$v$pkgNote" else "Not installed")
        }
        val shizukuStatus = if (ShizukuHelper.isShizukuInstalled(this)) "Installed" else "Not installed"
        tvInstallPermStatus.text = (if (allowed) {
            "Install unknown apps: Allowed\n"
        } else {
            "Install unknown apps: Not allowed yet\n"
        }) + "Shizuku: $shizukuStatus\n\nTracked apps:\n$trackedSummary"
        val cacheBytes = ApkUpdater.getCacheSizeBytes(this)
        val cacheLabel = ApkUpdater.formatFileSize(cacheBytes).ifEmpty { "0 MB" }
        btnClearCache.text = "Clear Cache ($cacheLabel)"
    }

    private fun updateIntervalButtonText() {
        val mins = AppPrefs.getCheckIntervalMinutes(this)
        btnCheckInterval.text = when (mins) {
            0L -> "Off"
            60L -> "Every 1h"
            360L -> "Every 6h"
            1440L -> "Every 24h"
            else -> "Every 15m"
        }
    }

    private fun updateFilterMode(mode: Int) {
        filterMode = mode
        val lime = ContextCompat.getColor(this, R.color.accent_lime)
        val sec = ContextCompat.getColor(this, R.color.text_secondary)
        val activeBg = ColorStateList.valueOf(Color.parseColor("#1A240B"))
        val idleBg = ColorStateList.valueOf(Color.parseColor("#14171A"))
        val buttons = listOf(btnFilterAll, btnFilterUpdates, btnFilterInstalled)
        buttons.forEachIndexed { idx, btn ->
            val active = idx == mode
            btn.setTextColor(if (active) lime else sec)
            btn.strokeColor = ColorStateList.valueOf(if (active) lime else Color.parseColor("#2A2F36"))
            btn.backgroundTintList = if (active) activeBg else idleBg
        }
        rebuildDisplayedList()
    }

    private fun refreshHistoryTab() {
        val allHistory = apps.flatMap { app ->
            app.updateHistory.map { entry ->
                val ts = ApkUpdater.parseTimestamp(entry.substringAfterLast("• ").trim())
                ts to "${app.name}\n$entry"
            }
        }.sortedByDescending { it.first }
            .map { it.second }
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
        cancelDlReceiver?.let { runCatching { unregisterReceiver(it) } }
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
        displayedApps = apps
            .filter { app ->
                val matchesSearch = searchQuery.isEmpty() || app.name.contains(searchQuery, ignoreCase = true)
                val matchesFilter = when (filterMode) {
                    1 -> hasVisibleUpdate(app)
                    2 -> ApkUpdater.getInstalledVersion(this, app) != null
                    else -> true
                }
                matchesSearch && matchesFilter
            }
            .sortedBy { if (hasVisibleUpdate(it)) 0 else 1 }
        tvEmptyState.visibility = if (displayedApps.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
        UpdateWidgetProvider.refreshAll(this)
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
        val mins = AppPrefs.getCheckIntervalMinutes(this)
        if (mins <= 0L) {
            WorkManager.getInstance(this).cancelUniqueWork("update_anything_periodic")
            return
        }
        val netType = if (AppPrefs.isWifiOnly(this)) NetworkType.UNMETERED else NetworkType.CONNECTED
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(netType)
            .build()
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(mins, TimeUnit.MINUTES)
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
                        val release = ApkUpdater.resolveRemoteRelease(app)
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
                if (AppPrefs.isAutoDeleteEnabled(this)) {
                    val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
                    dir?.listFiles()?.forEach { f ->
                        if (f.name.endsWith(".apk") && !f.name.startsWith("rollback_") && f.name == ApkUpdater.extractFileNameFromUrl(app.lastApkUrl)) {
                            f.delete()
                        }
                    }
                }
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
            val cached = pendingInstallFile?.second ?: apps.getOrNull(idx)?.let { app ->
                val name = ApkUpdater.extractFileNameFromUrl(app.lastApkUrl)
                getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)?.let { File(it, name) }
            }
            if (cached != null && cached.exists() && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                tvStatus.text = "Opening standard installer..."
                runCatching { startActivity(ApkUpdater.installIntent(this, cached)) }
            } else {
                tvStatus.text = "Install failed: ${message ?: "cancelled"}"
            }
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
                val release = ApkUpdater.resolveRemoteRelease(app)
                val currentIdx = apps.indexOfFirst { it.id == appId }
                if (currentIdx < 0) return@execute

                if (release == null) {
                    apps[currentIdx] = apps[currentIdx].copy(
                        lastCheckedAtMs = now,
                        lastError = "No APK link found",
                        consecutiveFailures = apps[currentIdx].consecutiveFailures + 1
                    )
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
                val hasUpdate = if (apps[currentIdx].ignoredModTag.isNotBlank() && apps[currentIdx].ignoredModTag == release.modTag) {
                    false
                } else {
                    ApkUpdater.hasPendingUpdate(apps[currentIdx], installedVer, release)
                }

                apps[currentIdx] = apps[currentIdx].copy(
                    lastCheckedAtMs = now,
                    lastRemoteModTag = release.modTag,
                    lastRemoteSizeBytes = if (release.contentLengthBytes > 0) release.contentLengthBytes else apps[currentIdx].lastRemoteSizeBytes,
                    changelog = release.changelog.ifBlank { apps[currentIdx].changelog },
                    lastError = "",
                    consecutiveFailures = 0,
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

                val cachedFile = ApkUpdater.findCachedValidApk(this, apps[currentIdx], release)
                if (cachedFile != null) {
                    activeAppId = null
                    activeCancellation = null
                    runOnUiThread {
                        tvStatus.text = "Installing cached ${app.name}..."
                        launchSessionInstall(appId, cachedFile)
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
                runCatching {
                    DownloadKeepAliveService.start(
                        this,
                        "Downloading ${app.name}",
                        "Download continues safely in background"
                    )
                }

                if (!ApkUpdater.hasEnoughStorage(this, release.contentLengthBytes)) {
                    activeAppId = null
                    activeCancellation = null
                    runOnUiThread {
                        tvStatus.text = "${app.name}: not enough free storage"
                        Toast.makeText(this, "Not enough free storage space", Toast.LENGTH_LONG).show()
                        startNextInQueue()
                    }
                    return@execute
                }

                // Archive current cached APK to rollback vault before overwriting
                val prevApk = ApkUpdater.findCachedValidApk(this, apps[currentIdx], release)
                if (prevApk == null) {
                    val oldFileName = ApkUpdater.extractFileNameFromUrl(apps[currentIdx].lastApkUrl)
                    if (oldFileName.isNotBlank()) {
                        val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
                        val oldFile = dir?.let { File(it, oldFileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")) }
                        if (oldFile != null && oldFile.exists()) {
                            val vaultPath = ApkUpdater.copyToRollbackVault(this, appId, oldFile)
                            if (vaultPath.isNotBlank()) {
                                apps[currentIdx] = apps[currentIdx].copy(
                                    rollbackApkPath = vaultPath,
                                    rollbackModTag = apps[currentIdx].lastRemoteModTag
                                )
                                AppStore.save(this, apps)
                            }
                        }
                    }
                }

                val dl = try {
                    lastSpeedLabel = ""
                    ApkUpdater.downloadApk(
                        this,
                        release.apkUrl,
                        cancellation,
                        onSpeed = { bps, eta ->
                            lastSpeedLabel = ApkUpdater.formatSpeedAndEta(bps, eta)
                        }
                    ) { percent, doneBytes, totalBytes ->
                        val speedSuffix = if (lastSpeedLabel.isNotBlank()) " • $lastSpeedLabel" else ""
                        val doneLabel = ApkUpdater.formatFileSize(doneBytes).ifEmpty { "0 MB" }
                        val totalLabel = ApkUpdater.formatFileSize(totalBytes)
                        val notifText = if (totalLabel.isNotEmpty()) "$doneLabel / $totalLabel$speedSuffix" else "$doneLabel$speedSuffix"
                        runCatching { DownloadKeepAliveService.updateProgress(this, "Downloading ${app.name}", notifText, percent) }
                        runOnUiThread {
                            if (percent >= 0) {
                                bannerProgressRing.isIndeterminate = false
                                bannerProgressRing.progress = percent
                                tvStatus.text = "${app.name} • $notifText"
                            } else {
                                bannerProgressRing.isIndeterminate = true
                                tvStatus.text = "Downloading ${app.name} • $doneLabel$speedSuffix"
                            }
                            val dispPos = displayedApps.indexOfFirst { it.id == appId }
                            val vh = if (dispPos >= 0) recycler.findViewHolderForAdapterPosition(dispPos) as? AppAdapter.VH else null
                            vh?.let {
                                it.progressRing.visibility = View.VISIBLE
                                if (percent >= 0) {
                                    it.progressRing.isIndeterminate = false
                                    it.progressRing.progress = percent
                                    it.tvLast.text = "$percent%$speedSuffix"
                                } else {
                                    it.progressRing.isIndeterminate = true
                                    it.tvLast.text = "$doneLabel$speedSuffix"
                                }
                                it.btnUpdate.text = "Cancel"
                            }
                        }
                    }
                } finally {
                    DownloadKeepAliveService.stop(this)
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
                if (AppPrefs.isPreferShizuku(this) && ShizukuHelper.trySilentInstall(dl.file)) {
                    runOnUiThread {
                        handleInstallCallback(appId, PackageInstaller.STATUS_SUCCESS, null, null)
                    }
                } else {
                    runOnUiThread {
                        launchSessionInstall(appId, dl.file)
                    }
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
            val layoutCardActions: View = v.findViewById(R.id.layoutCardActions)
            val btnActionOpen: MaterialButton = v.findViewById(R.id.btnActionOpen)
            val btnActionSkip: MaterialButton = v.findViewById(R.id.btnActionSkip)
            val btnActionMute: MaterialButton = v.findViewById(R.id.btnActionMute)
            val btnActionAuto: MaterialButton = v.findViewById(R.id.btnActionAuto)
            val btnActionRollback: MaterialButton = v.findViewById(R.id.btnActionRollback)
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
            holder.layoutCardActions.visibility = if (expanded) View.VISIBLE else View.GONE
            holder.btnChevron.rotation = if (expanded) 180f else 0f
            val curVerText = if (installedVer != null) "v$installedVer" else "Not installed"
            val latestVerText = app.lastRemoteModTag.ifBlank { "Tap Update to check" }
            val lastChange = app.updateHistory.firstOrNull()
            val detailLines = mutableListOf("Installed: $curVerText • Latest: $latestVerText")
            if (app.consecutiveFailures >= 2 && app.lastError.isNotBlank()) {
                detailLines.add("Status: ${app.lastError} (${app.consecutiveFailures}x failed)")
            }
            if (app.changelog.isNotBlank()) {
                detailLines.add("What's New: ${app.changelog}")
            }
            if (lastChange != null) {
                detailLines.add("History: $lastChange")
            }
            holder.tvDetails.text = detailLines.joinToString("\n")

            holder.btnActionOpen.visibility = if (installedVer != null && app.packageName.isNotBlank()) View.VISIBLE else View.GONE
            holder.btnActionOpen.setOnClickListener {
                val launch = packageManager.getLaunchIntentForPackage(app.packageName)
                if (launch != null) startActivity(launch)
                else Toast.makeText(this@MainActivity, "Cannot open ${app.name}", Toast.LENGTH_SHORT).show()
            }
            holder.btnActionSkip.text = if (app.ignoredModTag == app.lastRemoteModTag && app.ignoredModTag.isNotBlank()) "Unskip" else "Skip"
            holder.btnActionSkip.setOnClickListener {
                val i = apps.indexOfFirst { it.id == app.id }
                if (i >= 0) {
                    val cur = apps[i]
                    val unskip = cur.ignoredModTag == cur.lastRemoteModTag && cur.ignoredModTag.isNotBlank()
                    apps[i] = cur.copy(
                        ignoredModTag = if (unskip) "" else cur.lastRemoteModTag,
                        updateAvailable = if (unskip) cur.updateAvailable else false
                    )
                    AppStore.save(this@MainActivity, apps)
                    rebuildDisplayedList()
                    refreshSummary()
                }
            }
            holder.btnActionMute.text = if (app.mutedNotifications) "Unmute" else "Mute"
            holder.btnActionMute.setOnClickListener {
                val i = apps.indexOfFirst { it.id == app.id }
                if (i >= 0) {
                    apps[i] = apps[i].copy(mutedNotifications = !apps[i].mutedNotifications)
                    AppStore.save(this@MainActivity, apps)
                    notifyItemChanged(holder.adapterPosition)
                }
            }
            holder.btnActionAuto.text = if (app.autoCheckEnabled) "Auto: ON" else "Auto: OFF"
            holder.btnActionAuto.setOnClickListener {
                val i = apps.indexOfFirst { it.id == app.id }
                if (i >= 0) {
                    apps[i] = apps[i].copy(autoCheckEnabled = !apps[i].autoCheckEnabled)
                    AppStore.save(this@MainActivity, apps)
                    notifyItemChanged(holder.adapterPosition)
                }
            }
            val rbFile = if (app.rollbackApkPath.isNotBlank()) File(app.rollbackApkPath) else null
            holder.btnActionRollback.visibility = if (rbFile != null && rbFile.exists()) View.VISIBLE else View.GONE
            holder.btnActionRollback.text = if (app.rollbackModTag.isNotBlank()) "Rollback ${app.rollbackModTag}" else "Rollback"
            holder.btnActionRollback.setOnClickListener {
                if (rbFile != null && rbFile.exists()) {
                    launchSessionInstall(app.id, rbFile)
                }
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
}
