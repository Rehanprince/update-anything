package com.updateanything.app

import android.Manifest
import android.content.Intent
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.progressindicator.CircularProgressIndicator
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var apps: MutableList<AppSource>
    private var displayedApps: List<AppSource> = emptyList()
    private lateinit var adapter: AppAdapter
    private lateinit var tvStatus: TextView
    private lateinit var tvLastChecked: TextView
    private lateinit var tvPendingTitle: TextView
    private lateinit var bannerProgressRing: CircularProgressIndicator
    private lateinit var btnCheckAll: MaterialButton
    private lateinit var recycler: RecyclerView

    private lateinit var tabAppsContainer: LinearLayout
    private lateinit var tabSettingsContainer: LinearLayout
    private lateinit var navApps: LinearLayout
    private lateinit var navSettings: LinearLayout
    private lateinit var tvInstallPermStatus: TextView
    private lateinit var historySection: LinearLayout
    private lateinit var tvUpdateHistory: TextView

    private val executor = Executors.newSingleThreadExecutor()
    private val inFlightJobs = ConcurrentHashMap<String, ApkUpdater.DownloadCancellation>()
    private val expandedIds = HashSet<String>()
    private val animatedIds = HashSet<String>()
    private var pendingInstallFile: File? = null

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
        bannerProgressRing = findViewById(R.id.bannerProgressRing)
        btnCheckAll = findViewById(R.id.btnCheckAll)
        tabAppsContainer = findViewById(R.id.tabAppsContainer)
        tabSettingsContainer = findViewById(R.id.tabSettingsContainer)
        navApps = findViewById(R.id.navApps)
        navSettings = findViewById(R.id.navSettings)
        tvInstallPermStatus = findViewById(R.id.tvInstallPermStatus)
        historySection = findViewById(R.id.historySection)
        tvUpdateHistory = findViewById(R.id.tvUpdateHistory)

        apps = AppStore.load(this)

        recycler = findViewById(R.id.recyclerApps)
        recycler.layoutManager = LinearLayoutManager(this)
        adapter = AppAdapter()
        recycler.adapter = adapter

        btnCheckAll.setOnClickListener { queueAllUpdates() }
        findViewById<ImageButton>(R.id.btnRefresh).setOnClickListener { queueAllUpdates() }

        findViewById<MaterialButton>(R.id.btnOpenInstallSettings).setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
            )
        }

        navApps.setOnClickListener { selectTab(0) }
        navSettings.setOnClickListener { selectTab(1) }
        selectTab(0)

        scheduleBackgroundChecks()
        rebuildDisplayedList()
        refreshSummary()
    }

    private fun selectTab(tabIndex: Int) {
        tabAppsContainer.visibility = if (tabIndex == 0) View.VISIBLE else View.GONE
        tabSettingsContainer.visibility = if (tabIndex == 1) View.VISIBLE else View.GONE

        navApps.setBackgroundResource(if (tabIndex == 0) R.drawable.bg_nav_active_pill else 0)
        navSettings.setBackgroundResource(if (tabIndex == 1) R.drawable.bg_nav_active_pill else 0)

        if (tabIndex == 1) {
            val allowed = packageManager.canRequestPackageInstalls()
            tvInstallPermStatus.text = if (allowed) {
                "Install unknown apps: Allowed"
            } else {
                "Install unknown apps: Not allowed yet (required to install updates)"
            }
        }
    }

    override fun onResume() {
        super.onResume()
        apps = AppStore.load(this)
        rebuildDisplayedList()
        refreshSummary()

        val queued = pendingInstallFile
        if (queued != null && queued.exists() && packageManager.canRequestPackageInstalls()) {
            pendingInstallFile = null
            startActivity(ApkUpdater.installIntent(this, queued))
        }
    }

    private fun rebuildDisplayedList() {
        displayedApps = apps.filter { !isAppUpdated(it) || inFlightJobs.containsKey(it.id) }
        adapter.notifyDataSetChanged()
    }

    private fun queueAllUpdates() {
        apps.forEachIndexed { index, app ->
            if (!isAppUpdated(app) || inFlightJobs.isEmpty()) {
                checkAndUpdate(index)
            }
        }
    }

    override fun onDestroy() {
        inFlightJobs.values.forEach { it.cancel() }
        inFlightJobs.clear()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun isAppUpdated(app: AppSource): Boolean {
        val installedVer = ApkUpdater.getInstalledVersion(this, app) ?: return false
        if (app.lastApkVersionName.isNotBlank() && installedVer == app.lastApkVersionName) return true
        val tagVer = ApkUpdater.extractVersionFromUrl(app.lastRemoteModTag)
        return !tagVer.isNullOrBlank() && !ApkUpdater.isUpdateAvailable(installedVer, tagVer)
    }

    private fun refreshSummary() {
        val pendingCount = apps.count { !isAppUpdated(it) }
        val isChecking = inFlightJobs.isNotEmpty()

        tvPendingTitle.text = when {
            isChecking -> "Checking for updates..."
            pendingCount == 0 -> "All apps up to date"
            pendingCount == 1 -> "1 update pending"
            else -> "$pendingCount updates pending"
        }

        if (isChecking) {
            bannerProgressRing.isIndeterminate = true
        } else {
            bannerProgressRing.isIndeterminate = false
            bannerProgressRing.progress = 100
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

        val allHistory = apps.flatMap { app ->
            app.updateHistory.map { entry -> "${app.name}  •  $entry" }
        }.take(6)
        if (allHistory.isNotEmpty()) {
            historySection.visibility = View.VISIBLE
            tvUpdateHistory.text = allHistory.joinToString("\n")
        } else {
            historySection.visibility = View.GONE
        }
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

    private fun launchInstaller(apkFile: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallFile = apkFile
            Toast.makeText(this, "Allow 'Install unknown apps' to continue", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        startActivity(ApkUpdater.installIntent(this, apkFile))
    }

    private fun checkAndUpdate(position: Int) {
        val app = apps[position]
        if (inFlightJobs[app.id] != null) return

        val cancellation = ApkUpdater.DownloadCancellation()
        inFlightJobs[app.id] = cancellation
        rebuildDisplayedList()
        refreshSummary()
        tvStatus.text = "Checking ${app.name}..."

        executor.execute {
            try {
                val now = System.currentTimeMillis()
                val release = ApkUpdater.resolveRemoteRelease(app.pageUrl)
                if (release == null) {
                    apps[position] = app.copy(lastCheckedAtMs = now)
                    AppStore.save(this, apps)
                    inFlightJobs.remove(app.id)
                    runOnUiThread {
                        rebuildDisplayedList()
                        refreshSummary()
                        tvStatus.text = "${app.name}: no APK link found"
                    }
                    return@execute
                }

                val installedVer = ApkUpdater.getInstalledVersion(this, app)
                if (!ApkUpdater.hasPendingUpdate(app, installedVer, release)) {
                    apps[position] = app.copy(
                        lastCheckedAtMs = now,
                        lastRemoteModTag = release.modTag,
                        lastRemoteSizeBytes = if (release.contentLengthBytes > 0) release.contentLengthBytes else app.lastRemoteSizeBytes
                    )
                    AppStore.save(this, apps)
                    inFlightJobs.remove(app.id)
                    runOnUiThread {
                        rebuildDisplayedList()
                        refreshSummary()
                        tvStatus.text = "${app.name}: Updated (${release.modTag})"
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
                        val doneLabel = ApkUpdater.formatFileSize(doneBytes)
                        val totalLabel = ApkUpdater.formatFileSize(totalBytes)
                        bannerProgressRing.isIndeterminate = false
                        bannerProgressRing.progress = percent
                        tvStatus.text = if (totalLabel.isNotEmpty()) {
                            "${app.name} • $doneLabel / $totalLabel"
                        } else {
                            "Downloading ${app.name} ($percent%)"
                        }
                        val dispPos = displayedApps.indexOfFirst { it.id == app.id }
                        val vh = if (dispPos >= 0) recycler.findViewHolderForAdapterPosition(dispPos) as? AppAdapter.VH else null
                        vh?.let {
                            it.progressRing.visibility = View.VISIBLE
                            it.progressRing.isIndeterminate = false
                            it.progressRing.progress = percent
                            it.tvLast.text = if (totalLabel.isNotEmpty()) {
                                "$totalLabel • Downloading ($percent%)"
                            } else {
                                "Downloading ($percent%)"
                            }
                            it.btnUpdate.text = "Cancel"
                        }
                    }
                }

                val detectedPkg = app.packageName.ifBlank {
                    ApkUpdater.getApkPackageName(this, dl.file).orEmpty()
                }
                val apkVerName = ApkUpdater.getApkVersionName(this, dl.file).orEmpty()
                val prevLabel = app.lastRemoteModTag.ifBlank {
                    if (installedVer != null) "v$installedVer" else "New"
                }
                val newLabel = release.modTag.ifBlank { "v$apkVerName" }
                val histEntry = "$prevLabel → $newLabel"
                val updatedHist = (listOf(histEntry) + app.updateHistory).distinct().take(5)
                apps[position] = app.copy(
                    packageName = detectedPkg,
                    lastApkUrl = release.apkUrl,
                    lastApkVersionName = apkVerName,
                    lastCheckedAtMs = now,
                    lastRemoteModTag = release.modTag,
                    lastRemoteSizeBytes = dl.byteSize,
                    lastApkSha256 = dl.sha256,
                    lastNotifiedTag = release.modTag,
                    updateHistory = updatedHist
                )
                AppStore.save(this, apps)
                inFlightJobs.remove(app.id)

                runOnUiThread {
                    rebuildDisplayedList()
                    refreshSummary()
                    tvStatus.text = "${app.name}: ready to install (${release.modTag})"
                    launchInstaller(dl.file)
                }
            } catch (_: ApkUpdater.CancelledException) {
                inFlightJobs.remove(app.id)
                runOnUiThread {
                    rebuildDisplayedList()
                    refreshSummary()
                    tvStatus.text = "${app.name}: cancelled"
                }
            } catch (e: Exception) {
                inFlightJobs.remove(app.id)
                runOnUiThread {
                    rebuildDisplayedList()
                    refreshSummary()
                    tvStatus.text = "${app.name} error: ${e.message}"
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
            val isRunning = inFlightJobs.containsKey(app.id)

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
            val updated = isAppUpdated(app)
            val sizeText = ApkUpdater.formatFileSize(app.lastRemoteSizeBytes)
            val tagText = app.lastRemoteModTag.ifBlank {
                if (installedVer != null) "v$installedVer" else "Ready"
            }

            holder.tvLast.text = when {
                isRunning -> "Checking..."
                updated && sizeText.isNotEmpty() -> "✓ Updated • $sizeText • $tagText"
                updated -> "✓ Updated • $tagText"
                installedVer != null && sizeText.isNotEmpty() -> "$sizeText • Installed $installedVer"
                installedVer != null -> "Installed $installedVer • Update ready"
                else -> "Tap Install to fetch latest"
            }

            holder.btnUpdate.text = when {
                isRunning -> "Cancel"
                updated -> "Updated"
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
                updated -> {
                    holder.btnUpdate.setTextColor(lime)
                    holder.btnUpdate.strokeColor = ColorStateList.valueOf(Color.parseColor("#4D6620"))
                    holder.btnUpdate.alpha = 0.8f
                }
                else -> {
                    holder.btnUpdate.setTextColor(lime)
                    holder.btnUpdate.strokeColor = ColorStateList.valueOf(Color.parseColor("#66CEFA00"))
                    holder.btnUpdate.alpha = 1.0f
                }
            }

            if (isRunning) {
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
                val realPos = apps.indexOfFirst { it.id == app.id }
                if (realPos < 0) return@setOnClickListener
                val activeJob = inFlightJobs[app.id]
                if (activeJob != null) {
                    activeJob.cancel()
                } else {
                    checkAndUpdate(realPos)
                }
            }
        }
    }
}
