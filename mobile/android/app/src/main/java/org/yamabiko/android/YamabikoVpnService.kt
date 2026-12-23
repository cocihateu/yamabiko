// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package org.yamabiko.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.yamabiko.core.mobile.Mobile
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class YamabikoVpnService : VpnService() {
    companion object {
        const val ACTION_START = "org.yamabiko.android.action.START"
        const val ACTION_STOP = "org.yamabiko.android.action.STOP"
        const val ACTION_SWITCH_EXIT = "org.yamabiko.android.action.SWITCH_EXIT"
        const val EXTRA_EXIT = "exit"
        const val EXTRA_LANE = "lane"

        private const val CHANNEL_ID = "yamabiko_vpn"
        private const val NOTIF_ID = 1001
        private const val POLL_INTERVAL_MS = 1000L
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opMutex = Mutex()
    private var pollJob: Job? = null
    @Volatile
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopping = true
                pollJob?.cancel()
                serviceScope.launch {
                    runCatching { Mobile.stopTunnel() }
                    stopVpnInternal()
                }
            }
            ACTION_SWITCH_EXIT -> {
                val exit = intent.getStringExtra(EXTRA_EXIT).orEmpty()
                val lane = intent.getStringExtra(EXTRA_LANE).orEmpty()
                if (exit.isNotEmpty()) {
                    serviceScope.launch { switchExitInternal(exit, lane) }
                }
            }
            ACTION_START, null -> {
                stopping = false
                startForegroundCompat(getString(R.string.status_connecting))
                val config = TunnelState.loadConfig(this)
                serviceScope.launch { startVpnInternal(config) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        stopping = true
        pollJob?.cancel()
        serviceScope.launch {
            runCatching { Mobile.stopTunnel() }
            stopVpnInternal()
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        stopping = true
        pollJob?.cancel()
        pollJob = null
        runCatching { Mobile.stopTunnel() }
        drainLogs()
        TunnelState.setStatus(VpnStatus.DISCONNECTED, TunnelState.state.value.error)
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun startVpnInternal(config: String) {
        opMutex.withLock {
            if (stopping) {
                finishService(null)
                return
            }
            if (config.isBlank()) {
                finishService(getString(R.string.error_empty_config))
                return
            }
            val appMode = TunnelState.loadAppProxyMode(this)
            val selectedApps = TunnelState.loadAppProxyPackages(this)
            val ipv4Only = TunnelState.loadIpv4Only(this)
            val logLevel = TunnelState.loadLogLevel(this)
            if (appMode == AppProxyMode.ALLOW && selectedApps.isEmpty()) {
                finishService(getString(R.string.error_allow_empty))
                return
            }

            pollJob?.cancel()
            pollJob = null
            TunnelState.setStatus(VpnStatus.CONNECTING)
            TunnelState.appendLog(LogLevel.INFO, getString(R.string.log_connecting))
            updateNotification(getString(R.string.status_connecting))

            try {
                // Ensure any previous tunnel instance is completely stopped.
                runCatching { Mobile.stopTunnel() }

                val stateDir = File(filesDir, "yamabiko").apply { mkdirs() }
                if (ipv4Only) {
                    TunnelState.appendLog(LogLevel.INFO, "exit-ip: IPv4-only")
                }
                val settingsJson = Mobile.startTunnelDeferredWithSettings(
                    config,
                    stateDir.absolutePath,
                    ipv4Only,
                    logLevel == LogLevel.DEBUG
                )
                if (stopping) {
                    runCatching { Mobile.stopTunnel() }
                    finishService(null)
                    return
                }

                val wanted = JSONObject(settingsJson)
                val address = wanted.optString("address", "10.9.0.2")
                val prefix = wanted.optInt("prefix", 24).coerceIn(1, 32)
                val mtu = wanted.optInt("mtu", 1380).coerceIn(576, 65535)
                val ipv6 = wanted.optBoolean("ipv6", false)
                val address6 = wanted.optString("address6", "").ifBlank { "fd79:616d:6162::2" }
                val prefix6 = wanted.optInt("prefix6", 64).let { if (it in 1..128) it else 64 }

                val builder = Builder()
                    .setSession("yamabiko")
                    .setMtu(mtu)
                    .setBlocking(false)
                    .addAddress(address, prefix)
                    .addRoute("0.0.0.0", 0)
                    .setConfigureIntent(mainActivityIntent())

                if (ipv6) {
                    builder.addAddress(address6, prefix6)
                    builder.addRoute("::", 0)
                }

                val dnsArr = wanted.optJSONArray("dns")
                if (dnsArr != null) {
                    for (i in 0 until dnsArr.length()) {
                        val server = dnsArr.optString(i, "").trim()
                        if (server.isNotEmpty()) {
                            runCatching { builder.addDnsServer(server) }
                        }
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    builder.setMetered(false)
                }

                // Apply per-app routing. Never mix addAllowedApplication and
                // addDisallowedApplication on the same Builder.
                when (appMode) {
                    AppProxyMode.ALL -> {
                        runCatching { builder.addDisallowedApplication(packageName) }
                        TunnelState.appendLogs("per-app: ALL (bypass self)")
                    }
                    AppProxyMode.BYPASS -> {
                        runCatching { builder.addDisallowedApplication(packageName) }
                        var applied = 0
                        for (pkg in selectedApps) {
                            if (pkg != packageName) {
                                runCatching { builder.addDisallowedApplication(pkg) }
                                    .onSuccess { applied++ }
                            }
                        }
                        TunnelState.appendLog(LogLevel.INFO, "per-app: BYPASS $applied app(s)")
                    }
                    AppProxyMode.ALLOW -> {
                        var applied = 0
                        for (pkg in selectedApps) {
                            if (pkg != packageName) {
                                runCatching { builder.addAllowedApplication(pkg) }
                                    .onSuccess { applied++ }
                            }
                        }
                        if (applied == 0) {
                            throw IllegalStateException(getString(R.string.error_allow_empty))
                        }
                        TunnelState.appendLog(LogLevel.INFO, "per-app: ALLOW $applied app(s)")
                    }
                }

                val pfd = builder.establish()
                    ?: throw IllegalStateException(getString(R.string.error_establish_failed))

                // Transfer ownership of the TUN file descriptor to Go.
                Mobile.attachTunnelFd(pfd.detachFd())

                drainLogs()
                TunnelState.setStatus(VpnStatus.CONNECTED)
                TunnelState.appendLog(LogLevel.INFO, getString(R.string.log_connected))
                refreshStatus()
                updateNotification(statusNotificationText())
                startPolling()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                runCatching { Mobile.stopTunnel() }
                drainLogs()
                val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                TunnelState.appendLog(LogLevel.ERROR, msg)
                finishService(msg)
            }
        }
    }

    private suspend fun stopVpnInternal() {
        opMutex.withLock {
            pollJob?.cancel()
            pollJob = null
            if (TunnelState.state.value.status == VpnStatus.DISCONNECTED) {
                finishService(TunnelState.state.value.error)
                return
            }
            TunnelState.setStatus(VpnStatus.STOPPING)
            runCatching { Mobile.stopTunnel() }
            drainLogs()
            finishService(null)
        }
    }

    private suspend fun switchExitInternal(exit: String, lane: String) {
        if (!Mobile.tunnelRunning()) return
        val encodedExit = URLEncoder.encode(exit, StandardCharsets.UTF_8.name())
        val target = if (lane.isNotEmpty()) {
            val encodedLane = URLEncoder.encode(lane, StandardCharsets.UTF_8.name())
            "/switch?exit=$encodedExit&lane=$encodedLane"
        } else {
            "/switch?exit=$encodedExit"
        }
        runCatching {
            val raw = Mobile.tunnelControl("POST", target, "")
            val outer = JSONObject(raw)
            val status = outer.optInt("status", 500)
            val body = outer.optString("body", "")
            if (status == 200) {
                TunnelState.setError(null)
                TunnelState.applyStatusJson(body)
                updateNotification(statusNotificationText())
            } else {
                TunnelState.setError(body.trim().ifEmpty { "switch failed ($status)" })
            }
        }.onFailure { err ->
            TunnelState.setError(err.message ?: "switch failed")
        }
        drainLogs()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = serviceScope.launch {
            while (isActive && !stopping) {
                delay(POLL_INTERVAL_MS)
                if (stopping) break
                if (!runCatching { Mobile.tunnelRunning() }.getOrDefault(false)) {
                    val lastErr = runCatching { Mobile.tunnelLastError() }.getOrDefault("")
                    drainLogs()
                    val reason = lastErr.ifBlank { getString(R.string.error_tunnel_stopped) }
                    TunnelState.appendLog(LogLevel.ERROR, reason)
                    finishService(reason)
                    break
                }
                refreshStatus()
                drainLogs()
                updateNotification(statusNotificationText())
            }
        }
    }

    private fun refreshStatus() {
        runCatching {
            val raw = Mobile.tunnelControl("GET", "/status", "")
            val outer = JSONObject(raw)
            if (outer.optInt("status", 0) == 200) {
                TunnelState.applyStatusJson(outer.optString("body", ""))
            }
        }
    }

    private fun drainLogs() {
        runCatching {
            val text = Mobile.logs()
            if (text.isNotEmpty()) {
                TunnelState.appendLogs(text)
            }
        }
    }

    private fun finishService(error: String?) {
        if (error == null && TunnelState.state.value.status != VpnStatus.DISCONNECTED) {
            TunnelState.appendLog(LogLevel.INFO, getString(R.string.log_disconnected))
        }
        TunnelState.setStatus(VpnStatus.DISCONNECTED, error)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun statusNotificationText(): String {
        val st = TunnelState.state.value
        return if (st.activeExit.isNotEmpty()) {
            getString(
                R.string.notif_connected_detail,
                st.activeExit,
                TunnelState.formatLossPct(st.lossPct),
                TunnelState.formatSpeed(st.speedUpBps),
                TunnelState.formatSpeed(st.speedDownBps)
            )
        } else {
            getString(R.string.status_connected)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun mainActivityIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun disconnectIntent(): PendingIntent {
        val intent = Intent(this, YamabikoVpnService::class.java).apply {
            action = ACTION_STOP
        }
        return PendingIntent.getService(
            this,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_key)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(mainActivityIntent())
            .addAction(0, getString(R.string.btn_disconnect), disconnectIntent())
            .build()
    }

    private fun startForegroundCompat(text: String) {
        val notification = buildNotification(text)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIF_ID, buildNotification(text))
    }
}
