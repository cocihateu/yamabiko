// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package org.yamabiko.android

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.yamabiko.core.mobile.Mobile

class MainActivity : AppCompatActivity() {

    private lateinit var mainToolbar: MaterialToolbar
    private lateinit var bottomNav: BottomNavigationView

    private lateinit var pageHome: View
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
    private lateinit var heroModeChip: TextView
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

    // Logs tab views
    private lateinit var logCountText: TextView
    private lateinit var autoScrollSwitch: CheckBox
    private lateinit var copyLogButton: MaterialButton
    private lateinit var clearLogButton: MaterialButton
    private lateinit var logScrollView: ScrollView
    private lateinit var logText: TextView

    // Settings tab views
    private lateinit var rowPerAppProxy: View
    private lateinit var settingsPerAppSummary: TextView
    private lateinit var ipv4OnlySwitch: MaterialSwitch
    private lateinit var versionText: TextView

    private var lastRenderedLogs: List<String>? = null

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
        setupListeners()
        syncSummaries()
        observeState()
        startUptimeTicker()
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
        pageConfig = findViewById(R.id.pageConfig)
        pageLogs = findViewById(R.id.pageLogs)
        pageSettings = findViewById(R.id.pageSettings)

        statusPill = findViewById(R.id.statusPill)
        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        pqBadge = findViewById(R.id.pqBadge)
        uptimeText = findViewById(R.id.uptimeText)
        heroExitText = findViewById(R.id.heroExitText)
        heroModeChip = findViewById(R.id.heroModeChip)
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

        logCountText = findViewById(R.id.logCountText)
        autoScrollSwitch = findViewById(R.id.autoScrollSwitch)
        copyLogButton = findViewById(R.id.copyLogButton)
        clearLogButton = findViewById(R.id.clearLogButton)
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
        pageHome.visibility = if (itemId == R.id.nav_home) View.VISIBLE else View.GONE
        pageConfig.visibility = if (itemId == R.id.nav_config) View.VISIBLE else View.GONE
        pageLogs.visibility = if (itemId == R.id.nav_logs) View.VISIBLE else View.GONE
        pageSettings.visibility = if (itemId == R.id.nav_settings) View.VISIBLE else View.GONE

        mainToolbar.title = when (itemId) {
            R.id.nav_config -> getString(R.string.tab_config)
            R.id.nav_logs -> getString(R.string.tab_logs)
            R.id.nav_settings -> getString(R.string.tab_settings)
            else -> getString(R.string.app_name)
        }
        if (itemId == R.id.nav_logs && autoScrollSwitch.isChecked) {
            logScrollView.post { logScrollView.fullScroll(View.FOCUS_DOWN) }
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

        heroModeChip.setOnClickListener {
            startActivity(Intent(this, AppPickerActivity::class.java))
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
        copyLogButton.setOnClickListener {
            val text = TunnelState.state.value.logs.joinToString("\n")
            if (text.isNotEmpty()) {
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("yamabiko-log", text))
                toast(getString(R.string.msg_log_copied))
            }
        }

        clearLogButton.setOnClickListener {
            lastRenderedLogs = null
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

        heroModeChip.text = when (mode) {
            AppProxyMode.ALL -> getString(R.string.mode_chip_all)
            AppProxyMode.BYPASS -> getString(R.string.mode_chip_bypass, count)
            AppProxyMode.ALLOW -> getString(R.string.mode_chip_allow, count)
        }
        heroIpv4Chip.visibility = if (ipv4Only) View.VISIBLE else View.GONE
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

    private fun renderLogs(lines: List<String>) {
        logCountText.text = getString(R.string.fmt_log_lines, lines.size)
        if (lastRenderedLogs === lines) return
        lastRenderedLogs = lines

        if (lines.isEmpty()) {
            logText.text = getString(R.string.msg_no_logs)
            return
        }

        val errColor = ContextCompat.getColor(this, R.color.log_error)
        val accentColor = ContextCompat.getColor(this, R.color.log_accent)
        val sb = SpannableStringBuilder()
        val display = lines.takeLast(300)
        for ((idx, line) in display.withIndex()) {
            val start = sb.length
            sb.append(line)
            val end = sb.length
            when {
                line.contains("ERROR", ignoreCase = true) ||
                    line.contains("failed", ignoreCase = true) -> {
                    sb.setSpan(ForegroundColorSpan(errColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.startsWith("per-app:") || line.startsWith("exit-ip:") -> {
                    sb.setSpan(ForegroundColorSpan(accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            if (idx < display.lastIndex) sb.append('\n')
        }
        logText.text = sb
        if (autoScrollSwitch.isChecked && pageLogs.visibility == View.VISIBLE) {
            logScrollView.post { logScrollView.fullScroll(View.FOCUS_DOWN) }
        }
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
