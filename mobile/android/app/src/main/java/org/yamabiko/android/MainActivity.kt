// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package org.yamabiko.android

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch
import org.yamabiko.core.mobile.Mobile

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var errorText: TextView
    private lateinit var toggleButton: MaterialButton

    private lateinit var runtimeCard: MaterialCardView
    private lateinit var activeExitText: TextView
    private lateinit var switchExitButton: MaterialButton
    private lateinit var lossText: TextView
    private lateinit var rttText: TextView
    private lateinit var fecText: TextView
    private lateinit var trafficUpText: TextView
    private lateinit var trafficDownText: TextView
    private lateinit var pathsLabel: TextView
    private lateinit var pathsText: TextView
    private lateinit var lanesContainer: LinearLayout

    private lateinit var ipv4OnlySwitch: MaterialSwitch
    private lateinit var appProxyModeGroup: RadioGroup
    private lateinit var modeAllRadio: RadioButton
    private lateinit var modeBypassRadio: RadioButton
    private lateinit var modeAllowRadio: RadioButton
    private lateinit var appProxySummaryText: TextView
    private lateinit var selectAppsButton: MaterialButton

    private lateinit var configInput: EditText
    private lateinit var pasteButton: MaterialButton
    private lateinit var templateButton: MaterialButton
    private lateinit var saveButton: MaterialButton

    private lateinit var logText: TextView
    private lateinit var copyLogButton: MaterialButton
    private lateinit var clearLogButton: MaterialButton
    private lateinit var versionText: TextView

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
        // Connect regardless of notification permission result.
        prepareAndStartVpn()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        errorText = findViewById(R.id.errorText)
        toggleButton = findViewById(R.id.toggleButton)

        runtimeCard = findViewById(R.id.runtimeCard)
        activeExitText = findViewById(R.id.activeExitText)
        switchExitButton = findViewById(R.id.switchExitButton)
        lossText = findViewById(R.id.lossText)
        rttText = findViewById(R.id.rttText)
        fecText = findViewById(R.id.fecText)
        trafficUpText = findViewById(R.id.trafficUpText)
        trafficDownText = findViewById(R.id.trafficDownText)
        pathsLabel = findViewById(R.id.pathsLabel)
        pathsText = findViewById(R.id.pathsText)
        lanesContainer = findViewById(R.id.lanesContainer)

        ipv4OnlySwitch = findViewById(R.id.ipv4OnlySwitch)
        appProxyModeGroup = findViewById(R.id.appProxyModeGroup)
        modeAllRadio = findViewById(R.id.modeAllRadio)
        modeBypassRadio = findViewById(R.id.modeBypassRadio)
        modeAllowRadio = findViewById(R.id.modeAllowRadio)
        appProxySummaryText = findViewById(R.id.appProxySummaryText)
        selectAppsButton = findViewById(R.id.selectAppsButton)

        configInput = findViewById(R.id.configInput)
        pasteButton = findViewById(R.id.pasteButton)
        templateButton = findViewById(R.id.templateButton)
        saveButton = findViewById(R.id.saveButton)

        logText = findViewById(R.id.logText)
        copyLogButton = findViewById(R.id.copyLogButton)
        clearLogButton = findViewById(R.id.clearLogButton)
        versionText = findViewById(R.id.versionText)

        configInput.setText(TunnelState.loadConfig(this))
        versionText.text = runCatching { Mobile.version() }.getOrDefault("yamabiko")

        syncAppProxyUi()
        setupListeners()
        observeState()
    }

    override fun onResume() {
        super.onResume()
        syncAppProxyUi()
    }

    private fun syncAppProxyUi() {
        ipv4OnlySwitch.isChecked = TunnelState.loadIpv4Only(this)
        val mode = TunnelState.loadAppProxyMode(this)
        val checkedId = when (mode) {
            AppProxyMode.ALL -> R.id.modeAllRadio
            AppProxyMode.BYPASS -> R.id.modeBypassRadio
            AppProxyMode.ALLOW -> R.id.modeAllowRadio
        }
        if (appProxyModeGroup.checkedRadioButtonId != checkedId) {
            appProxyModeGroup.check(checkedId)
        }
        val count = TunnelState.loadAppProxyPackages(this).size
        appProxySummaryText.text = if (mode == AppProxyMode.ALL) {
            getString(R.string.summary_app_all)
        } else {
            getString(R.string.summary_app_count, count)
        }
        selectAppsButton.isEnabled = mode != AppProxyMode.ALL
    }

    private fun setupListeners() {
        toggleButton.setOnClickListener {
            when (TunnelState.state.value.status) {
                VpnStatus.DISCONNECTED -> requestStartVpn()
                VpnStatus.CONNECTED, VpnStatus.CONNECTING -> sendServiceAction(YamabikoVpnService.ACTION_STOP)
                VpnStatus.STOPPING -> Unit
            }
        }

        switchExitButton.setOnClickListener {
            val st = TunnelState.state.value
            if (st.exits.size > 1) {
                showExitPicker(getString(R.string.label_exit), st.exits, st.activeExit) { selected ->
                    sendSwitchAction(selected, null)
                }
            }
        }

        ipv4OnlySwitch.setOnCheckedChangeListener { _, isChecked ->
            TunnelState.saveIpv4Only(this, isChecked)
        }

        appProxyModeGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.modeBypassRadio -> AppProxyMode.BYPASS
                R.id.modeAllowRadio -> AppProxyMode.ALLOW
                else -> AppProxyMode.ALL
            }
            TunnelState.saveAppProxyMode(this, mode)
            syncAppProxyUi()
        }

        selectAppsButton.setOnClickListener {
            startActivity(Intent(this, AppPickerActivity::class.java))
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
                toast(getString(R.string.msg_config_saved))
            } else {
                toast(getString(R.string.msg_clipboard_empty))
            }
        }

        templateButton.setOnClickListener {
            configInput.setText(TunnelState.DEFAULT_CONFIG)
            TunnelState.saveConfig(this, TunnelState.DEFAULT_CONFIG)
            toast(getString(R.string.msg_template_loaded))
        }

        saveButton.setOnClickListener {
            TunnelState.saveConfig(this, configInput.text.toString())
            toast(getString(R.string.msg_config_saved))
        }

        copyLogButton.setOnClickListener {
            val text = TunnelState.state.value.logs.joinToString("\n")
            if (text.isNotEmpty()) {
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("yamabiko-log", text))
                toast(getString(R.string.msg_log_copied))
            }
        }

        clearLogButton.setOnClickListener {
            TunnelState.clearLogs()
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TunnelState.state.collect { render(it) }
            }
        }
    }

    private fun render(st: TunnelUiState) {
        statusText.text = when (st.status) {
            VpnStatus.DISCONNECTED -> getString(R.string.status_disconnected)
            VpnStatus.CONNECTING -> getString(R.string.status_connecting)
            VpnStatus.CONNECTED -> getString(R.string.status_connected)
            VpnStatus.STOPPING -> getString(R.string.status_stopping)
        }

        if (!st.error.isNullOrBlank()) {
            errorText.visibility = View.VISIBLE
            errorText.text = st.error
        } else {
            errorText.visibility = View.GONE
        }

        when (st.status) {
            VpnStatus.DISCONNECTED -> {
                toggleButton.isEnabled = true
                toggleButton.text = getString(R.string.btn_connect)
            }
            VpnStatus.CONNECTING -> {
                toggleButton.isEnabled = true
                toggleButton.text = getString(R.string.btn_disconnect)
            }
            VpnStatus.CONNECTED -> {
                toggleButton.isEnabled = true
                toggleButton.text = getString(R.string.btn_disconnect)
            }
            VpnStatus.STOPPING -> {
                toggleButton.isEnabled = false
                toggleButton.text = getString(R.string.status_stopping)
            }
        }

        if (st.status == VpnStatus.CONNECTED) {
            runtimeCard.visibility = View.VISIBLE
            activeExitText.text = st.activeExit.ifEmpty { "-" }
            switchExitButton.visibility = if (st.exits.size > 1) View.VISIBLE else View.GONE
            lossText.text = TunnelState.formatLossPct(st.lossPct)
            rttText.text = if (st.rttMs > 0.0) {
                "${st.rttMs.toInt()} ms (min ${st.minRttMs.toInt()} ms)"
            } else {
                "-"
            }
            fecText.text = if (st.delivered > 0L) {
                "${st.recovered} / ${st.delivered}"
            } else {
                "${st.recovered}"
            }
            trafficUpText.text = TunnelState.formatBytes(st.bytesUp)
            trafficDownText.text = TunnelState.formatBytes(st.bytesDown)
            if (st.paths.isNotEmpty()) {
                pathsLabel.visibility = View.VISIBLE
                pathsText.visibility = View.VISIBLE
                pathsText.text = st.paths.joinToString("\n") { p ->
                    val mark = when {
                        p.dead -> "×"
                        p.active -> "●"
                        else -> "○"
                    }
                    val loss = p.lossPct?.let { TunnelState.formatLossPct(it) } ?: "--"
                    val rtt = if (p.rttMs > 0L) "${p.rttMs} ms" else "-"
                    "$mark #${p.id}  loss $loss  rtt $rtt  ↑${p.sent} ↓${p.received}"
                }
            } else {
                pathsLabel.visibility = View.GONE
                pathsText.visibility = View.GONE
            }
            renderLanes(st)
        } else {
            runtimeCard.visibility = View.GONE
        }

        val logBody = st.logs.takeLast(120).joinToString("\n")
        logText.text = logBody.ifEmpty { getString(R.string.msg_no_logs) }
    }

    private fun renderLanes(st: TunnelUiState) {
        lanesContainer.removeAllViews()
        if (st.lanes.isEmpty()) {
            lanesContainer.visibility = View.GONE
            return
        }
        lanesContainer.visibility = View.VISIBLE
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
