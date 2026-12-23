// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package org.yamabiko.android

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.yamabiko.core.mobile.Mobile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var mainToolbar: MaterialToolbar
    private lateinit var bottomNav: BottomNavigationView

    private lateinit var pageHome: View
    private lateinit var pageConnections: View
    private lateinit var pageConfig: View
    private lateinit var pageLogs: View
    private lateinit var pageSettings: View

    // Home dashboard views
    private lateinit var statusPill: View
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var pqBadge: TextView
    private lateinit var uptimeText: TextView
    private lateinit var heroExitText: TextView
    private lateinit var heroChipsRow: View
    private lateinit var heroIpv4Chip: TextView
    private lateinit var errorCard: MaterialCardView
    private lateinit var errorText: TextView
    private lateinit var toggleButton: MaterialButton

    private lateinit var lossTile: View
    private lateinit var lossText: TextView
    private lateinit var fecText: TextView
    private lateinit var rttText: TextView
    private lateinit var minRttText: TextView
    private lateinit var trafficUpText: TextView
    private lateinit var speedUpText: TextView
    private lateinit var trafficDownText: TextView
    private lateinit var speedDownText: TextView

    private lateinit var pathsAndExitsCard: MaterialCardView
    private lateinit var exitSwitchRow: View
    private lateinit var switchExitButton: MaterialButton
    private lateinit var lanesContainer: LinearLayout
    private lateinit var pathsHeaderRow: View
    private lateinit var pathsSummaryText: TextView
    private lateinit var pathsColumnsHeader: View
    private lateinit var pathsContainer: LinearLayout

    // Config tab views
    private lateinit var configInput: EditText
    private lateinit var saveButton: MaterialButton
    private lateinit var pasteButton: MaterialButton
    private lateinit var importConfigButton: MaterialButton
    private lateinit var exportConfigButton: MaterialButton
    private lateinit var templateButton: MaterialButton

    // Connections tab views
    private lateinit var connSubTabGroup: MaterialButtonToggleGroup
    private lateinit var connSearchInput: EditText
    private lateinit var connSummaryText: TextView
    private lateinit var connRefreshButton: MaterialButton
    private lateinit var connRecyclerView: RecyclerView
    private lateinit var connEmptyText: TextView

    // Logs tab views
    private lateinit var logCountText: TextView
    private lateinit var autoScrollSwitch: CheckBox
    private lateinit var exportLogButton: MaterialButton
    private lateinit var clearLogButton: MaterialButton
    private lateinit var logLevelChipGroup: ChipGroup
    private lateinit var logScrollView: ScrollView
    private lateinit var logText: TextView

    // Settings tab views
    private lateinit var rowPerAppProxy: View
    private lateinit var settingsPerAppSummary: TextView
    private lateinit var ipv4OnlySwitch: MaterialSwitch
    private lateinit var versionText: TextView

    private var activeTabId: Int = R.id.nav_home
    private var showNamesSubTab: Boolean = false
    private var latestConnections: List<ConnectionItem> = emptyList()
    private var latestNames: NamesSnapshot = NamesSnapshot(false, 0L, 0L, 0L, 0L, emptyList())
    private val connectionAdapter = ConnectionRowAdapter()
    private var lastRenderedLogs: List<LogEntry>? = null
    private var lastRenderedLogLevel: LogLevel? = null
    private val logTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startVpnService()
        } else {
            TunnelState.setError(getString(R.string.error_vpn_denied))
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        prepareAndStartVpn()
    }

    private val importConfigLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("cannot read file")
        }.onSuccess { text ->
            configInput.setText(text)
            TunnelState.saveConfig(this, text)
            syncSummaries()
            toast(getString(R.string.msg_import_ok))
        }.onFailure { err ->
            toast(getString(R.string.msg_import_failed, err.message ?: "error"))
        }
    }

    private val exportConfigLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val text = configInput.text.toString()
        runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(text)
            } ?: error("cannot write file")
        }.onSuccess {
            toast(getString(R.string.msg_export_ok))
        }.onFailure { err ->
            toast(getString(R.string.msg_export_failed, err.message ?: "error"))
        }
    }

    private val exportLogLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val text = buildExportLogText()
        if (text.isEmpty()) {
            toast(getString(R.string.msg_no_logs_to_export))
            return@registerForActivityResult
        }
        runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(text)
            } ?: error("cannot write file")
        }.onSuccess {
            toast(getString(R.string.msg_export_ok))
        }.onFailure { err ->
            toast(getString(R.string.msg_export_failed, err.message ?: "error"))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        configInput.setText(TunnelState.loadConfig(this))

        val appVer = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        }.getOrDefault("1.0")
        val coreVer = runCatching { Mobile.version() }.getOrDefault("yamabiko")
        versionText.text = "v$appVer\n$coreVer"

        setupNavigation()
        setupConnectionsTab()
        setupLogLevelChips()
        setupListeners()
        syncSummaries()
        observeState()
        startUptimeTicker()
        startConnectionsPolling()
    }

    override fun onResume() {
        super.onResume()
        syncSummaries()
        render(TunnelState.state.value)
    }

    private fun bindViews() {
        mainToolbar = findViewById(R.id.mainToolbar)
        bottomNav = findViewById(R.id.bottomNav)

        pageHome = findViewById(R.id.pageHome)
        pageConnections = findViewById(R.id.pageConnections)
        pageConfig = findViewById(R.id.pageConfig)
        pageLogs = findViewById(R.id.pageLogs)
        pageSettings = findViewById(R.id.pageSettings)

        statusPill = findViewById(R.id.statusPill)
        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        pqBadge = findViewById(R.id.pqBadge)
        uptimeText = findViewById(R.id.uptimeText)
        heroExitText = findViewById(R.id.heroExitText)
        heroChipsRow = findViewById(R.id.heroChipsRow)
        heroIpv4Chip = findViewById(R.id.heroIpv4Chip)
        errorCard = findViewById(R.id.errorCard)
        errorText = findViewById(R.id.errorText)
        toggleButton = findViewById(R.id.toggleButton)

        lossTile = findViewById(R.id.lossTile)
        lossText = findViewById(R.id.lossText)
        fecText = findViewById(R.id.fecText)
        rttText = findViewById(R.id.rttText)
        minRttText = findViewById(R.id.minRttText)
        trafficUpText = findViewById(R.id.trafficUpText)
        speedUpText = findViewById(R.id.speedUpText)
        trafficDownText = findViewById(R.id.trafficDownText)
        speedDownText = findViewById(R.id.speedDownText)

        pathsAndExitsCard = findViewById(R.id.pathsAndExitsCard)
        exitSwitchRow = findViewById(R.id.exitSwitchRow)
        switchExitButton = findViewById(R.id.switchExitButton)
        lanesContainer = findViewById(R.id.lanesContainer)
        pathsHeaderRow = findViewById(R.id.pathsHeaderRow)
        pathsSummaryText = findViewById(R.id.pathsSummaryText)
        pathsColumnsHeader = findViewById(R.id.pathsColumnsHeader)
        pathsContainer = findViewById(R.id.pathsContainer)

        configInput = findViewById(R.id.configInput)
        saveButton = findViewById(R.id.saveButton)
        pasteButton = findViewById(R.id.pasteButton)
        importConfigButton = findViewById(R.id.importConfigButton)
        exportConfigButton = findViewById(R.id.exportConfigButton)
        templateButton = findViewById(R.id.templateButton)

        connSubTabGroup = findViewById(R.id.connSubTabGroup)
        connSearchInput = findViewById(R.id.connSearchInput)
        connSummaryText = findViewById(R.id.connSummaryText)
        connRefreshButton = findViewById(R.id.connRefreshButton)
        connRecyclerView = findViewById(R.id.connRecyclerView)
        connEmptyText = findViewById(R.id.connEmptyText)

        logCountText = findViewById(R.id.logCountText)
        autoScrollSwitch = findViewById(R.id.autoScrollSwitch)
        exportLogButton = findViewById(R.id.exportLogButton)
        clearLogButton = findViewById(R.id.clearLogButton)
        logLevelChipGroup = findViewById(R.id.logLevelChipGroup)
        logScrollView = findViewById(R.id.logScrollView)
        logText = findViewById(R.id.logText)

        rowPerAppProxy = findViewById(R.id.rowPerAppProxy)
        settingsPerAppSummary = findViewById(R.id.settingsPerAppSummary)
        ipv4OnlySwitch = findViewById(R.id.ipv4OnlySwitch)
        versionText = findViewById(R.id.versionText)
    }

    private fun setupNavigation() {
        bottomNav.setOnItemSelectedListener { item ->
            showTab(item.itemId)
            true
        }
        showTab(R.id.nav_home)
    }

    private fun showTab(itemId: Int) {
        activeTabId = itemId
        pageHome.visibility = if (itemId == R.id.nav_home) View.VISIBLE else View.GONE
        pageConnections.visibility = if (itemId == R.id.nav_connections) View.VISIBLE else View.GONE
        pageConfig.visibility = if (itemId == R.id.nav_config) View.VISIBLE else View.GONE
        pageLogs.visibility = if (itemId == R.id.nav_logs) View.VISIBLE else View.GONE
        pageSettings.visibility = if (itemId == R.id.nav_settings) View.VISIBLE else View.GONE

        mainToolbar.title = when (itemId) {
            R.id.nav_connections -> getString(R.string.tab_connections)
            R.id.nav_config -> getString(R.string.tab_config)
            R.id.nav_logs -> getString(R.string.tab_logs)
            R.id.nav_settings -> getString(R.string.tab_settings)
            else -> getString(R.string.app_name)
        }
        if (itemId == R.id.nav_connections) {
            renderConnectionsView()
            lifecycleScope.launch { refreshConnectionsOnce() }
        }
        if (itemId == R.id.nav_logs && autoScrollSwitch.isChecked) {
            logScrollView.post { logScrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun setupConnectionsTab() {
        connRecyclerView.layoutManager = LinearLayoutManager(this)
        connRecyclerView.adapter = connectionAdapter
        connSubTabGroup.check(R.id.btnSubConnections)
        connSubTabGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            showNamesSubTab = checkedId == R.id.btnSubNames
            renderConnectionsView()
            lifecycleScope.launch { refreshConnectionsOnce() }
        }
        connSearchInput.doAfterTextChanged { renderConnectionsView() }
        connRefreshButton.setOnClickListener {
            lifecycleScope.launch { refreshConnectionsOnce() }
        }
    }

    private fun setupLogLevelChips() {
        val saved = TunnelState.loadLogLevel(this)
        val initialId = when (saved) {
            LogLevel.OFF -> R.id.chipLogOff
            LogLevel.ERROR -> R.id.chipLogError
            LogLevel.WARN -> R.id.chipLogWarn
            LogLevel.INFO -> R.id.chipLogInfo
            LogLevel.DEBUG -> R.id.chipLogDebug
        }
        logLevelChipGroup.check(initialId)
        logLevelChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val newLevel = when (checkedId) {
                R.id.chipLogOff -> LogLevel.OFF
                R.id.chipLogError -> LogLevel.ERROR
                R.id.chipLogWarn -> LogLevel.WARN
                R.id.chipLogDebug -> LogLevel.DEBUG
                else -> LogLevel.INFO
            }
            val prevLevel = TunnelState.currentLogLevel
            if (newLevel == prevLevel) return@setOnCheckedStateChangeListener
            TunnelState.saveLogLevel(this, newLevel)
            if (newLevel == LogLevel.DEBUG && TunnelState.state.value.status == VpnStatus.CONNECTED) {
                toast(getString(R.string.msg_log_debug_next_connect))
            }
            renderLogs(TunnelState.state.value.logs, force = true)
        }
    }

    private fun setupListeners() {
        toggleButton.setOnClickListener {
            when (TunnelState.state.value.status) {
                VpnStatus.DISCONNECTED -> requestStartVpn()
                VpnStatus.CONNECTED, VpnStatus.CONNECTING ->
                    sendServiceAction(YamabikoVpnService.ACTION_STOP)
                VpnStatus.STOPPING -> Unit
            }
        }

        heroIpv4Chip.setOnClickListener {
            bottomNav.selectedItemId = R.id.nav_settings
        }

        pqBadge.setOnClickListener {
            toast(getString(R.string.msg_pq_info))
        }

        lossTile.setOnClickListener {
            toast(getString(R.string.msg_fec_info))
        }

        pathsHeaderRow.setOnClickListener {
            toast(getString(R.string.msg_paths_info))
        }

        switchExitButton.setOnClickListener {
            val st = TunnelState.state.value
            if (st.exits.size > 1) {
                showExitPicker(getString(R.string.label_exit), st.exits, st.activeExit) { selected ->
                    sendSwitchAction(selected, null)
                }
            }
        }

        // Config tab
        saveButton.setOnClickListener {
            TunnelState.saveConfig(this, configInput.text.toString())
            syncSummaries()
            render(TunnelState.state.value)
            toast(getString(R.string.msg_config_saved))
        }

        pasteButton.setOnClickListener {
            val cm = getSystemService(ClipboardManager::class.java)
            val clip = cm?.primaryClip
            val text = if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0)?.coerceToText(this)?.toString()
            } else {
                null
            }
            if (!text.isNullOrBlank()) {
                configInput.setText(text)
                TunnelState.saveConfig(this, text)
                syncSummaries()
                render(TunnelState.state.value)
                toast(getString(R.string.msg_config_saved))
            } else {
                toast(getString(R.string.msg_clipboard_empty))
            }
        }

        importConfigButton.setOnClickListener {
            importConfigLauncher.launch(arrayOf("text/plain", "*/*"))
        }

        exportConfigButton.setOnClickListener {
            exportConfigLauncher.launch("yamabiko.toml")
        }

        templateButton.setOnClickListener {
            configInput.setText(TunnelState.DEFAULT_CONFIG)
            TunnelState.saveConfig(this, TunnelState.DEFAULT_CONFIG)
            syncSummaries()
            render(TunnelState.state.value)
            toast(getString(R.string.msg_template_loaded))
        }

        // Logs tab
        exportLogButton.setOnClickListener {
            showExportLogDialog()
        }

        clearLogButton.setOnClickListener {
            lastRenderedLogs = null
            lastRenderedLogLevel = null
            TunnelState.clearLogs()
        }

        // Settings tab
        rowPerAppProxy.setOnClickListener {
            startActivity(Intent(this, AppPickerActivity::class.java))
        }

        ipv4OnlySwitch.setOnCheckedChangeListener { _, isChecked ->
            TunnelState.saveIpv4Only(this, isChecked)
            syncSummaries()
        }
    }

    private fun syncSummaries() {
        val mode = TunnelState.loadAppProxyMode(this)
        val count = TunnelState.loadAppProxyPackages(this).size
        val ipv4Only = TunnelState.loadIpv4Only(this)

        if (ipv4OnlySwitch.isChecked != ipv4Only) {
            ipv4OnlySwitch.isChecked = ipv4Only
        }

        val modeSummary = when (mode) {
            AppProxyMode.ALL -> getString(R.string.summary_app_all)
            AppProxyMode.BYPASS -> getString(R.string.summary_mode_bypass, count)
            AppProxyMode.ALLOW -> getString(R.string.summary_mode_allow, count)
        }
        settingsPerAppSummary.text = modeSummary

        val chipVis = if (ipv4Only) View.VISIBLE else View.GONE
        heroChipsRow.visibility = chipVis
        heroIpv4Chip.visibility = chipVis
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TunnelState.state.collect { render(it) }
            }
        }
    }

    private fun startUptimeTicker() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val st = TunnelState.state.value
                    if (st.status == VpnStatus.CONNECTED && st.connectedAtMs > 0L) {
                        val elapsedSec = (SystemClock.elapsedRealtime() - st.connectedAtMs) / 1000L
                        uptimeText.text = TunnelState.formatDuration(elapsedSec)
                    }
                    delay(1000L)
                }
            }
        }
    }

    private fun render(st: TunnelUiState) {
        // Status pill styling
        val (statusRes, fgColorRes, bgColorRes) = when (st.status) {
            VpnStatus.CONNECTED -> Triple(
                R.string.status_connected,
                R.color.status_connected,
                R.color.status_connected_bg
            )
            VpnStatus.CONNECTING, VpnStatus.STOPPING -> Triple(
                if (st.status == VpnStatus.CONNECTING) R.string.status_connecting else R.string.status_stopping,
                R.color.status_connecting,
                R.color.status_connecting_bg
            )
            VpnStatus.DISCONNECTED -> Triple(
                R.string.status_disconnected,
                R.color.status_disconnected,
                R.color.status_disconnected_bg
            )
        }
        val fgColor = ContextCompat.getColor(this, fgColorRes)
        val bgColor = ContextCompat.getColor(this, bgColorRes)
        statusText.text = getString(statusRes)
        statusText.setTextColor(fgColor)
        statusDot.backgroundTintList = ColorStateList.valueOf(fgColor)
        statusPill.backgroundTintList = ColorStateList.valueOf(bgColor)

        // Hero exit title & badges
        val configuredExit = TunnelState.extractFirstExitName(TunnelState.loadConfig(this))
        heroExitText.text = when {
            st.activeExit.isNotEmpty() -> st.activeExit
            configuredExit.isNotEmpty() -> configuredExit
            else -> getString(R.string.app_name)
        }
        pqBadge.visibility = if (st.status == VpnStatus.CONNECTED && st.secured) View.VISIBLE else View.GONE
        if (st.status == VpnStatus.CONNECTED && st.connectedAtMs > 0L) {
            uptimeText.visibility = View.VISIBLE
            val elapsedSec = (SystemClock.elapsedRealtime() - st.connectedAtMs) / 1000L
            uptimeText.text = TunnelState.formatDuration(elapsedSec)
        } else {
            uptimeText.visibility = View.GONE
        }

        // Error card
        if (!st.error.isNullOrBlank()) {
            errorCard.visibility = View.VISIBLE
            errorText.text = st.error
        } else {
            errorCard.visibility = View.GONE
        }

        // Power button
        when (st.status) {
            VpnStatus.DISCONNECTED -> {
                toggleButton.isEnabled = true
                toggleButton.text = getString(R.string.btn_connect)
                toggleButton.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.brand_primary)
                )
            }
            VpnStatus.CONNECTING -> {
                toggleButton.isEnabled = true
                toggleButton.text = getString(R.string.btn_disconnect)
                toggleButton.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.status_connecting)
                )
            }
            VpnStatus.CONNECTED -> {
                toggleButton.isEnabled = true
                toggleButton.text = getString(R.string.btn_disconnect)
                toggleButton.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.status_error)
                )
            }
            VpnStatus.STOPPING -> {
                toggleButton.isEnabled = false
                toggleButton.text = getString(R.string.status_stopping)
                toggleButton.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.status_disconnected)
                )
            }
        }

        // 2x2 Telemetry grid
        if (st.status == VpnStatus.CONNECTED) {
            lossText.text = TunnelState.formatLossPct(st.lossPct)
            val lossColorRes = when {
                st.lossPct < 1.0 -> R.color.loss_good
                st.lossPct < 5.0 -> R.color.loss_warn
                else -> R.color.loss_bad
            }
            lossText.setTextColor(ContextCompat.getColor(this, lossColorRes))
            fecText.text = if (st.delivered > 0L) {
                getString(R.string.fmt_fec_ratio, st.recovered, st.delivered)
            } else {
                getString(R.string.fmt_fec_count, st.recovered)
            }

            rttText.text = if (st.rttMs > 0.0) "${st.rttMs.toInt()} ms" else "--"
            minRttText.text = if (st.minRttMs > 0.0) {
                getString(R.string.fmt_min_rtt, st.minRttMs.toInt())
            } else {
                getString(R.string.hint_min_rtt_idle)
            }

            speedUpText.text = TunnelState.formatSpeed(st.speedUpBps)
            trafficUpText.text = getString(R.string.fmt_total_bytes, TunnelState.formatBytes(st.bytesUp))
            speedDownText.text = TunnelState.formatSpeed(st.speedDownBps)
            trafficDownText.text = getString(R.string.fmt_total_bytes, TunnelState.formatBytes(st.bytesDown))
        } else {
            lossText.text = "--"
            lossText.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            fecText.text = getString(R.string.hint_fec_idle)
            rttText.text = "--"
            minRttText.text = getString(R.string.hint_min_rtt_idle)
            speedUpText.text = "0 B/s"
            trafficUpText.text = getString(R.string.fmt_total_bytes, "0 B")
            speedDownText.text = "0 B/s"
            trafficDownText.text = getString(R.string.fmt_total_bytes, "0 B")
        }

        // Exit / Lanes / Paths card
        val showSwitch = st.status == VpnStatus.CONNECTED && st.exits.size > 1
        val showLanes = st.status == VpnStatus.CONNECTED && st.lanes.isNotEmpty()
        val showPaths = st.status == VpnStatus.CONNECTED && st.paths.isNotEmpty()
        pathsAndExitsCard.visibility = if (showSwitch || showLanes || showPaths) View.VISIBLE else View.GONE
        exitSwitchRow.visibility = if (showSwitch) View.VISIBLE else View.GONE
        renderLanes(st, showLanes)
        renderPaths(st, showPaths)

        // Connections tab
        if (activeTabId == R.id.nav_connections) {
            renderConnectionsView()
        }

        // Logs tab
        renderLogs(st.logs)
    }

    private fun renderLanes(st: TunnelUiState, visible: Boolean) {
        lanesContainer.removeAllViews()
        lanesContainer.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        for (lane in st.lanes) {
            val btn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                val suffix = if (lane.closed) " (!)" else ""
                text = "${lane.name}: ${lane.exit}$suffix"
                isAllCaps = false
                setOnClickListener {
                    val choices = if (st.exits.contains(lane.exit)) {
                        st.exits
                    } else {
                        st.exits + lane.exit
                    }
                    showExitPicker(lane.name, choices, lane.exit) { selected ->
                        sendSwitchAction(selected, lane.name)
                    }
                }
            }
            lanesContainer.addView(btn)
        }
    }

    private fun renderPaths(st: TunnelUiState, visible: Boolean) {
        val vis = if (visible) View.VISIBLE else View.GONE
        pathsHeaderRow.visibility = vis
        pathsColumnsHeader.visibility = vis
        pathsContainer.visibility = vis
        pathsContainer.removeAllViews()
        if (!visible) return

        val activeCount = st.paths.count { it.active && !it.dead }
        val deadCount = st.paths.count { it.dead }
        val standbyCount = st.paths.size - activeCount - deadCount
        val summaryParts = mutableListOf<String>()
        if (activeCount > 0) summaryParts.add(getString(R.string.fmt_paths_active, activeCount))
        if (standbyCount > 0) summaryParts.add(getString(R.string.fmt_paths_standby, standbyCount))
        if (deadCount > 0) summaryParts.add(getString(R.string.fmt_paths_dead, deadCount))
        pathsSummaryText.text = summaryParts.joinToString(" · ")

        val inflater = LayoutInflater.from(this)
        for (p in st.paths) {
            val row = inflater.inflate(R.layout.item_path_row, pathsContainer, false)
            val dot = row.findViewById<View>(R.id.pathDot)
            val idText = row.findViewById<TextView>(R.id.pathIdText)
            val lossView = row.findViewById<TextView>(R.id.pathLossText)
            val rttView = row.findViewById<TextView>(R.id.pathRttText)
            val pktView = row.findViewById<TextView>(R.id.pathPacketsText)

            val dotColorRes = when {
                p.dead -> R.color.loss_bad
                p.active -> R.color.loss_good
                else -> R.color.status_disconnected
            }
            dot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, dotColorRes))
            idText.text = getString(R.string.fmt_path_name, p.id + 1)
            lossView.text = p.lossPct?.let { TunnelState.formatLossPct(it) } ?: "--"
            if (p.lossPct != null) {
                val c = when {
                    p.lossPct < 1.0 -> R.color.loss_good
                    p.lossPct < 5.0 -> R.color.loss_warn
                    else -> R.color.loss_bad
                }
                lossView.setTextColor(ContextCompat.getColor(this, c))
            } else {
                lossView.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
            rttView.text = if (p.rttMs > 0L) "${p.rttMs} ms" else "-"
            pktView.text = "↑${p.sent} ↓${p.received}"
            pathsContainer.addView(row)
        }
    }

    private fun startConnectionsPolling() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    if (activeTabId == R.id.nav_connections &&
                        TunnelState.state.value.status == VpnStatus.CONNECTED
                    ) {
                        refreshConnectionsOnce()
                    }
                    delay(2000L)
                }
            }
        }
    }

    private suspend fun refreshConnectionsOnce() {
        if (TunnelState.state.value.status != VpnStatus.CONNECTED) {
            latestConnections = emptyList()
            latestNames = NamesSnapshot(false, 0L, 0L, 0L, 0L, emptyList())
            renderConnectionsView()
            return
        }
        val fetchNames = showNamesSubTab
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val target = if (fetchNames) "/names" else "/connections"
                val raw = Mobile.tunnelControl("GET", target, "")
                val outer = JSONObject(raw)
                if (outer.optInt("status", 0) == 200) outer.optString("body", "") else ""
            }.getOrDefault("")
        }
        if (result.isEmpty()) return
        if (fetchNames) {
            latestNames = TunnelState.parseNamesJson(result)
        } else {
            latestConnections = TunnelState.parseConnectionsJson(result)
        }
        if (activeTabId == R.id.nav_connections) {
            renderConnectionsView()
        }
    }

    private fun renderConnectionsView() {
        if (TunnelState.state.value.status != VpnStatus.CONNECTED) {
            connSummaryText.text = ""
            connectionAdapter.submit(emptyList())
            connRecyclerView.visibility = View.GONE
            connEmptyText.visibility = View.VISIBLE
            connEmptyText.text = getString(R.string.msg_conn_disconnected)
            return
        }

        val query = connSearchInput.text?.toString()?.trim()?.lowercase(Locale.US).orEmpty()
        if (!showNamesSubTab) {
            val proxyCount = latestConnections.count { it.route.equals("proxy", true) }
            val directCount = latestConnections.count { it.route.equals("direct", true) }
            connSummaryText.text = getString(
                R.string.fmt_conn_summary,
                latestConnections.size,
                proxyCount,
                directCount
            )
            val filtered = latestConnections.filter { item ->
                query.isEmpty() ||
                    item.host.lowercase(Locale.US).contains(query) ||
                    item.remote.lowercase(Locale.US).contains(query) ||
                    item.proto.lowercase(Locale.US).contains(query) ||
                    item.route.lowercase(Locale.US).contains(query)
            }
            val rows = filtered.map { item ->
                val title = item.host.ifBlank { item.remote }
                val metaLeft = if (item.host.isNotBlank()) {
                    "${item.proto.uppercase(Locale.US)} · ${item.remote}"
                } else {
                    item.proto.uppercase(Locale.US)
                }
                val metaRight = "↑${TunnelState.formatBytes(item.upBytes)} ↓${TunnelState.formatBytes(item.downBytes)}"
                val (badge, fg, bg) = routeBadgeStyle(item.route)
                DisplayConnectionRow(
                    title = title,
                    badge = badge,
                    badgeFg = fg,
                    badgeBg = bg,
                    metaLeft = metaLeft,
                    metaRight = metaRight,
                    copyValue = title
                )
            }
            connectionAdapter.submit(rows)
            val hasRows = rows.isNotEmpty()
            connRecyclerView.visibility = if (hasRows) View.VISIBLE else View.GONE
            connEmptyText.visibility = if (hasRows) View.GONE else View.VISIBLE
            connEmptyText.text = getString(R.string.msg_conn_empty)
        } else {
            val snap = latestNames
            connSummaryText.text = getString(
                R.string.fmt_names_summary,
                snap.totalQuestions,
                snap.proxyCount,
                snap.directCount,
                snap.cachedCount
            )
            val filtered = snap.recent.filter { item ->
                query.isEmpty() ||
                    item.name.lowercase(Locale.US).contains(query) ||
                    item.verdict.lowercase(Locale.US).contains(query) ||
                    item.routed.lowercase(Locale.US).contains(query) ||
                    item.addrs.any { it.lowercase(Locale.US).contains(query) }
            }
            val rows = filtered.map { item ->
                val routeKey = when {
                    item.routed.equals("tunnel", true) -> "proxy"
                    item.routed.equals("direct", true) -> "direct"
                    item.verdict.equals("block", true) -> "block"
                    item.verdict.equals("proxy", true) || item.verdict.equals("foreign", true) -> "proxy"
                    item.verdict.equals("direct", true) || item.verdict.equals("domestic", true) -> "direct"
                    else -> ""
                }
                val reason = when {
                    item.by.equals("probe", true) -> getString(R.string.reason_probe)
                    item.by.isNotBlank() -> item.by
                    item.asked.equals("domestic", true) -> getString(R.string.reason_domestic)
                    item.asked.equals("tunnel", true) -> getString(R.string.reason_tunnel)
                    else -> ""
                }
                val firstAddr = item.addrs.firstOrNull().orEmpty()
                val metaLeft = listOf(firstAddr, reason).filter { it.isNotEmpty() }.joinToString(" · ")
                val metaRight = if (item.count > 0) "×${item.count}" else ""
                val (badge, fg, bg) = routeBadgeStyle(routeKey)
                DisplayConnectionRow(
                    title = item.name,
                    badge = badge,
                    badgeFg = fg,
                    badgeBg = bg,
                    metaLeft = metaLeft,
                    metaRight = metaRight,
                    copyValue = item.name
                )
            }
            connectionAdapter.submit(rows)
            val hasRows = rows.isNotEmpty()
            connRecyclerView.visibility = if (hasRows) View.VISIBLE else View.GONE
            connEmptyText.visibility = if (hasRows) View.GONE else View.VISIBLE
            connEmptyText.text = getString(R.string.msg_names_empty)
        }
    }

    private fun routeBadgeStyle(route: String): Triple<String, Int, Int> {
        return when (route.lowercase(Locale.US)) {
            "proxy", "tunnel" -> Triple(
                getString(R.string.route_proxy),
                ContextCompat.getColor(this, R.color.brand_primary),
                ContextCompat.getColor(this, R.color.brand_primary_container)
            )
            "direct" -> Triple(
                getString(R.string.route_direct),
                ContextCompat.getColor(this, R.color.status_connected),
                ContextCompat.getColor(this, R.color.status_connected_bg)
            )
            "block" -> Triple(
                getString(R.string.route_block),
                ContextCompat.getColor(this, R.color.status_error),
                ContextCompat.getColor(this, R.color.status_error_bg)
            )
            else -> Triple(
                getString(R.string.route_unknown),
                ContextCompat.getColor(this, R.color.status_disconnected),
                ContextCompat.getColor(this, R.color.status_disconnected_bg)
            )
        }
    }

    private fun levelTag(level: LogLevel): String = when (level) {
        LogLevel.ERROR -> getString(R.string.tag_log_error)
        LogLevel.WARN -> getString(R.string.tag_log_warn)
        LogLevel.DEBUG -> getString(R.string.tag_log_debug)
        else -> getString(R.string.tag_log_info)
    }

    private fun filteredLogEntries(entries: List<LogEntry>): List<LogEntry> {
        val level = TunnelState.currentLogLevel
        if (level == LogLevel.OFF) return emptyList()
        return entries.filter { it.level.priority <= level.priority }
    }

    private fun buildExportLogText(): String {
        val visible = filteredLogEntries(TunnelState.state.value.logs)
        if (visible.isEmpty()) return ""
        return visible.joinToString("\n") { entry ->
            val ts = synchronized(logTimeFormat) { logTimeFormat.format(Date(entry.timestampMs)) }
            "$ts [${levelTag(entry.level)}] ${entry.message}"
        }
    }

    private fun showExportLogDialog() {
        val text = buildExportLogText()
        if (text.isEmpty()) {
            toast(getString(R.string.msg_no_logs_to_export))
            return
        }
        val options = arrayOf(
            getString(R.string.opt_export_log_file),
            getString(R.string.opt_export_log_copy)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.btn_export_log)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> exportLogLauncher.launch("yamabiko-log.txt")
                    1 -> {
                        val cm = getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("yamabiko-log", text))
                        toast(getString(R.string.msg_log_copied))
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderLogs(entries: List<LogEntry>, force: Boolean = false) {
        val currentLevel = TunnelState.currentLogLevel
        if (!force && lastRenderedLogs === entries && lastRenderedLogLevel == currentLevel) return
        lastRenderedLogs = entries
        lastRenderedLogLevel = currentLevel

        if (currentLevel == LogLevel.OFF) {
            logCountText.text = getString(R.string.fmt_log_lines, 0)
            logText.text = getString(R.string.msg_logs_off)
            return
        }

        val visible = filteredLogEntries(entries)
        logCountText.text = getString(R.string.fmt_log_lines, visible.size)

        if (visible.isEmpty()) {
            logText.text = getString(R.string.msg_no_logs)
            return
        }

        val mutedColor = ContextCompat.getColor(this, R.color.log_muted)
        val errColor = ContextCompat.getColor(this, R.color.log_error)
        val warnColor = ContextCompat.getColor(this, R.color.log_warn)
        val infoColor = ContextCompat.getColor(this, R.color.log_accent)
        val textColor = ContextCompat.getColor(this, R.color.log_text)
        val sb = SpannableStringBuilder()
        val display = visible.takeLast(300)
        for ((idx, entry) in display.withIndex()) {
            val ts = synchronized(logTimeFormat) { logTimeFormat.format(Date(entry.timestampMs)) }
            val tsStart = sb.length
            sb.append(ts).append(' ')
            sb.setSpan(ForegroundColorSpan(mutedColor), tsStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

            val tagStart = sb.length
            sb.append('[').append(levelTag(entry.level)).append("] ")
            val tagColor = when (entry.level) {
                LogLevel.ERROR -> errColor
                LogLevel.WARN -> warnColor
                LogLevel.DEBUG -> mutedColor
                else -> infoColor
            }
            sb.setSpan(ForegroundColorSpan(tagColor), tagStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), tagStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

            val msgStart = sb.length
            sb.append(entry.message)
            val msgColor = if (entry.level == LogLevel.ERROR) errColor else textColor
            sb.setSpan(ForegroundColorSpan(msgColor), msgStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

            if (idx < display.lastIndex) sb.append('\n')
        }
        logText.text = sb
        if (autoScrollSwitch.isChecked && pageLogs.visibility == View.VISIBLE) {
            logScrollView.post { logScrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private data class DisplayConnectionRow(
        val title: String,
        val badge: String,
        val badgeFg: Int,
        val badgeBg: Int,
        val metaLeft: String,
        val metaRight: String,
        val copyValue: String
    )

    private inner class ConnectionRowAdapter : RecyclerView.Adapter<ConnectionRowViewHolder>() {
        private var items: List<DisplayConnectionRow> = emptyList()

        fun submit(newItems: List<DisplayConnectionRow>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ConnectionRowViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_connection, parent, false)
            return ConnectionRowViewHolder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: ConnectionRowViewHolder, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            holder.badge.text = item.badge
            holder.badge.setTextColor(item.badgeFg)
            holder.badge.backgroundTintList = ColorStateList.valueOf(item.badgeBg)
            holder.metaLeft.text = item.metaLeft
            holder.metaRight.text = item.metaRight
            holder.itemView.setOnClickListener {
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("yamabiko-conn", item.copyValue))
                toast(getString(R.string.msg_copied))
            }
        }
    }

    private class ConnectionRowViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.connTitleText)
        val badge: TextView = view.findViewById(R.id.connRouteBadge)
        val metaLeft: TextView = view.findViewById(R.id.connMetaLeftText)
        val metaRight: TextView = view.findViewById(R.id.connMetaRightText)
    }

    private fun showExitPicker(
        title: String,
        choices: List<String>,
        current: String,
        onPick: (String) -> Unit
    ) {
        val items = choices.toTypedArray()
        val checked = choices.indexOf(current)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(items, checked) { dialog, which ->
                dialog.dismiss()
                val picked = choices[which]
                if (picked != current) {
                    onPick(picked)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun requestStartVpn() {
        val cfg = configInput.text.toString()
        if (cfg.isBlank()) {
            TunnelState.setError(getString(R.string.error_empty_config))
            bottomNav.selectedItemId = R.id.nav_config
            return
        }
        if (TunnelState.loadAppProxyMode(this) == AppProxyMode.ALLOW &&
            TunnelState.loadAppProxyPackages(this).isEmpty()
        ) {
            TunnelState.setError(getString(R.string.error_allow_empty))
            return
        }
        TunnelState.saveConfig(this, cfg)
        TunnelState.setError(null)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        prepareAndStartVpn()
    }

    private fun prepareAndStartVpn() {
        val prep = VpnService.prepare(this)
        if (prep != null) {
            vpnPermissionLauncher.launch(prep)
        } else {
            startVpnService()
        }
    }

    private fun startVpnService() {
        val intent = Intent(this, YamabikoVpnService::class.java).apply {
            action = YamabikoVpnService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, YamabikoVpnService::class.java).apply {
            this.action = action
        }
        startService(intent)
    }

    private fun sendSwitchAction(exit: String, lane: String?) {
        val intent = Intent(this, YamabikoVpnService::class.java).apply {
            action = YamabikoVpnService.ACTION_SWITCH_EXIT
            putExtra(YamabikoVpnService.EXTRA_EXIT, exit)
            if (!lane.isNullOrEmpty()) {
                putExtra(YamabikoVpnService.EXTRA_LANE, lane)
            }
        }
        startService(intent)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
