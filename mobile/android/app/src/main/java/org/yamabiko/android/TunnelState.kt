// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package org.yamabiko.android

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class VpnStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    STOPPING
}

enum class AppProxyMode {
    ALL,
    BYPASS,
    ALLOW
}

enum class LogLevel(val priority: Int) {
    OFF(0),
    ERROR(1),
    WARN(2),
    INFO(3),
    DEBUG(4)
}

data class LogEntry(
    val timestampMs: Long,
    val level: LogLevel,
    val message: String
)

data class ConnectionItem(
    val proto: String,
    val local: String,
    val remote: String,
    val host: String,
    val route: String,
    val upBytes: Long,
    val downBytes: Long,
    val lastSeenMs: Long,
    val active: Boolean
)

data class NameDecisionItem(
    val name: String,
    val verdict: String,
    val routed: String,
    val by: String,
    val asked: String,
    val addrs: List<String>,
    val count: Int,
    val at: String
)

data class NamesSnapshot(
    val enabled: Boolean,
    val totalQuestions: Long,
    val proxyCount: Long,
    val directCount: Long,
    val cachedCount: Long,
    val recent: List<NameDecisionItem>
)

data class LaneInfo(
    val name: String,
    val exit: String,
    val on: String,
    val closed: Boolean
)

data class PathInfo(
    val id: Int,
    val active: Boolean,
    val dead: Boolean,
    val rttMs: Long,
    val lossPct: Double?,
    val sent: Long,
    val received: Long
)

data class AppProxyImportResult(
    val count: Int,
    val mode: AppProxyMode?
)

data class TunnelUiState(
    val status: VpnStatus = VpnStatus.DISCONNECTED,
    val error: String? = null,
    val connectedAtMs: Long = 0L,
    val activeExit: String = "",
    val exits: List<String> = emptyList(),
    val lanes: List<LaneInfo> = emptyList(),
    val lossPct: Double = 0.0,
    val rttMs: Double = 0.0,
    val minRttMs: Double = 0.0,
    val delivered: Long = 0L,
    val recovered: Long = 0L,
    val secured: Boolean = false,
    val paths: List<PathInfo> = emptyList(),
    val bytesUp: Long = 0L,
    val bytesDown: Long = 0L,
    val speedUpBps: Long = 0L,
    val speedDownBps: Long = 0L,
    val logs: List<LogEntry> = emptyList()
)

object TunnelState {
    private const val PREFS_NAME = "yamabiko_prefs"
    private const val KEY_CONFIG = "config_toml"
    private const val KEY_APP_PROXY_MODE = "app_proxy_mode"
    private const val KEY_APP_PROXY_PACKAGES = "app_proxy_packages"
    private const val KEY_IPV4_ONLY = "ipv4_only"
    private const val KEY_SHOW_SYSTEM_APPS = "show_system_apps"
    private const val KEY_LOG_LEVEL = "log_level"
    private const val MAX_LOGS = 500

    @Volatile
    var currentLogLevel: LogLevel = LogLevel.INFO

    private val goTimestampPrefix = Regex("""^\d{4}/\d{2}/\d{2}\s+\d{2}:\d{2}:\d{2}\s+""")

    val DEFAULT_CONFIG = """
        nodes = ["tsubasa://CHANGE_ME@192.0.2.1:15300?obfs=tls#main"]
        active = "main"
        tun-addr = "10.9.0.2/24"
        dns = ["1.1.1.1", "8.8.8.8"]

        [fec]
        enabled = true

        [obfs]
        enabled = true

        [route]
        domestic = "cn"
        split = "client"
        ipv6 = "block"
    """.trimIndent() + "\n"

    private val _state = MutableStateFlow(TunnelUiState())
    val state: StateFlow<TunnelUiState> = _state.asStateFlow()

    @Volatile
    private var lastPollAtMs: Long = 0L
    @Volatile
    private var lastBytesUp: Long = 0L
    @Volatile
    private var lastBytesDown: Long = 0L

    private val pkgNameRegex = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")

    fun setStatus(status: VpnStatus, error: String? = null) {
        val now = SystemClock.elapsedRealtime()
        if (status == VpnStatus.DISCONNECTED || status == VpnStatus.CONNECTING) {
            lastPollAtMs = 0L
            lastBytesUp = 0L
            lastBytesDown = 0L
        }
        _state.update { current ->
            when (status) {
                VpnStatus.DISCONNECTED, VpnStatus.CONNECTING -> current.copy(
                    status = status,
                    error = error,
                    connectedAtMs = 0L,
                    activeExit = "",
                    exits = emptyList(),
                    lanes = emptyList(),
                    lossPct = 0.0,
                    rttMs = 0.0,
                    minRttMs = 0.0,
                    delivered = 0L,
                    recovered = 0L,
                    secured = false,
                    paths = emptyList(),
                    bytesUp = 0L,
                    bytesDown = 0L,
                    speedUpBps = 0L,
                    speedDownBps = 0L
                )
                VpnStatus.CONNECTED -> current.copy(
                    status = status,
                    error = error,
                    connectedAtMs = if (current.connectedAtMs > 0L) current.connectedAtMs else now
                )
                VpnStatus.STOPPING -> current.copy(status = status, error = error)
            }
        }
    }

    fun setError(error: String?) {
        _state.update { it.copy(error = error) }
    }

    fun applyStatusJson(body: String) {
        runCatching {
            val json = JSONObject(body)
            val active = json.optString("active", "")
            val exitsArr = json.optJSONArray("exits")
            val exits = buildList {
                if (exitsArr != null) {
                    for (i in 0 until exitsArr.length()) {
                        val item = exitsArr.optString(i, "")
                        if (item.isNotEmpty()) add(item)
                    }
                }
            }
            val stats = json.optJSONObject("stats")
            val up = stats?.optLong("bytes_up", 0L) ?: 0L
            val down = stats?.optLong("bytes_down", 0L) ?: 0L
            val lossPct = finiteNonNegative(stats?.optDouble("loss_pct", 0.0))
            val rttMs = finiteNonNegative(stats?.optDouble("rtt_ms", 0.0))
            val minRttMs = finiteNonNegative(stats?.optDouble("min_rtt_ms", 0.0))
            val delivered = stats?.optLong("delivered", 0L) ?: 0L
            val recovered = stats?.optLong("recovered", 0L) ?: 0L
            val secured = stats?.optBoolean("secured", false) ?: false

            val pathsArr = json.optJSONArray("paths")
            val paths = buildList {
                if (pathsArr != null) {
                    for (i in 0 until pathsArr.length()) {
                        val p = pathsArr.optJSONObject(i) ?: continue
                        val lossRatio = if (p.has("loss") && !p.isNull("loss")) {
                            val v = p.optDouble("loss", Double.NaN)
                            if (v.isFinite() && v >= 0.0) v * 100.0 else null
                        } else {
                            null
                        }
                        add(
                            PathInfo(
                                id = p.optInt("id", i),
                                active = p.optBoolean("active", false),
                                dead = p.optBoolean("dead", false),
                                rttMs = p.optLong("rtt_ms", 0L),
                                lossPct = lossRatio,
                                sent = p.optLong("sent", 0L),
                                received = p.optLong("received", 0L)
                            )
                        )
                    }
                }
            }

            val lanesArr = json.optJSONArray("lanes")
            val lanes = buildList {
                if (lanesArr != null) {
                    for (i in 0 until lanesArr.length()) {
                        val lane = lanesArr.optJSONObject(i) ?: continue
                        add(
                            LaneInfo(
                                name = lane.optString("name", ""),
                                exit = lane.optString("exit", ""),
                                on = lane.optString("on", ""),
                                closed = lane.optBoolean("closed", false)
                            )
                        )
                    }
                }
            }
            val now = SystemClock.elapsedRealtime()
            val prevAt = lastPollAtMs
            val dtMs = now - prevAt
            val speedUp: Long
            val speedDown: Long
            if (prevAt > 0L && dtMs >= 300L) {
                speedUp = ((up - lastBytesUp).coerceAtLeast(0L) * 1000L) / dtMs
                speedDown = ((down - lastBytesDown).coerceAtLeast(0L) * 1000L) / dtMs
                lastPollAtMs = now
                lastBytesUp = up
                lastBytesDown = down
            } else if (prevAt == 0L) {
                speedUp = 0L
                speedDown = 0L
                lastPollAtMs = now
                lastBytesUp = up
                lastBytesDown = down
            } else {
                speedUp = _state.value.speedUpBps
                speedDown = _state.value.speedDownBps
            }

            _state.update {
                it.copy(
                    activeExit = active,
                    exits = exits,
                    lanes = lanes,
                    lossPct = lossPct,
                    rttMs = rttMs,
                    minRttMs = minRttMs,
                    delivered = delivered,
                    recovered = recovered,
                    secured = secured,
                    paths = paths,
                    bytesUp = up,
                    bytesDown = down,
                    speedUpBps = speedUp,
                    speedDownBps = speedDown
                )
            }
        }
    }

    fun appendLog(level: LogLevel, message: String) {
        if (currentLogLevel == LogLevel.OFF) return
        val clean = message.trimEnd('\r', '\n')
        if (clean.isEmpty()) return
        val entry = LogEntry(
            timestampMs = System.currentTimeMillis(),
            level = level,
            message = clean
        )
        _state.update { current ->
            val merged = current.logs + entry
            val trimmed = if (merged.size > MAX_LOGS) merged.takeLast(MAX_LOGS) else merged
            current.copy(logs = trimmed)
        }
    }

    fun appendLogs(chunk: String) {
        if (currentLogLevel == LogLevel.OFF || chunk.isBlank()) return
        val now = System.currentTimeMillis()
        val newEntries = chunk.lineSequence()
            .map { it.trimEnd('\r') }
            .filter { it.isNotEmpty() }
            .map { raw ->
                val msg = raw.replaceFirst(goTimestampPrefix, "")
                LogEntry(
                    timestampMs = now,
                    level = classifyLogLevel(raw, msg),
                    message = msg
                )
            }
            .toList()
        if (newEntries.isEmpty()) return
        _state.update { current ->
            val merged = current.logs + newEntries
            val trimmed = if (merged.size > MAX_LOGS) merged.takeLast(MAX_LOGS) else merged
            current.copy(logs = trimmed)
        }
    }

    private fun classifyLogLevel(raw: String, msg: String): LogLevel {
        val lower = msg.lowercase(Locale.US)
        return when {
            msg.startsWith("ERROR:", ignoreCase = true) ||
                lower.contains("fatal") ||
                lower.contains("error:") ||
                lower.contains("failed to") ||
                lower.contains("cannot ") -> LogLevel.ERROR
            lower.contains("warning") ||
                lower.contains("timeout") ||
                lower.contains("timed out") ||
                lower.contains("dead") ||
                lower.contains("retry") ||
                lower.contains("dropped") ||
                lower.contains("refused") ||
                lower.contains("not kept") -> LogLevel.WARN
            raw.contains("yamabiko ") && !msg.startsWith("yamabiko:") -> LogLevel.DEBUG
            else -> LogLevel.INFO
        }
    }

    fun loadLogLevel(context: Context): LogLevel {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LOG_LEVEL, null)
        val level = runCatching {
            if (raw != null) LogLevel.valueOf(raw) else LogLevel.INFO
        }.getOrDefault(LogLevel.INFO)
        currentLogLevel = level
        return level
    }

    fun saveLogLevel(context: Context, level: LogLevel) {
        currentLogLevel = level
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LOG_LEVEL, level.name)
            .apply()
    }

    fun parseConnectionsJson(raw: String): List<ConnectionItem> {
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        ConnectionItem(
                            proto = obj.optString("proto", ""),
                            local = obj.optString("local", ""),
                            remote = obj.optString("remote", ""),
                            host = obj.optString("host", ""),
                            route = obj.optString("route", ""),
                            upBytes = obj.optLong("up_bytes", 0L).coerceAtLeast(0L),
                            downBytes = obj.optLong("down_bytes", 0L).coerceAtLeast(0L),
                            lastSeenMs = obj.optLong("last_seen_ms", 0L),
                            active = obj.optBoolean("active", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun parseNamesJson(raw: String): NamesSnapshot {
        return runCatching {
            val obj = JSONObject(raw)
            val enabled = obj.optBoolean("enabled", false)
            val stats = obj.optJSONObject("stats")
            val recentArr = obj.optJSONArray("recent")
            val recent = buildList {
                if (recentArr != null) {
                    for (i in 0 until recentArr.length()) {
                        val item = recentArr.optJSONObject(i) ?: continue
                        val addrsArr = item.optJSONArray("addrs")
                        val addrs = buildList {
                            if (addrsArr != null) {
                                for (j in 0 until addrsArr.length()) {
                                    val a = addrsArr.optString(j, "")
                                    if (a.isNotEmpty()) add(a)
                                }
                            }
                        }
                        add(
                            NameDecisionItem(
                                name = item.optString("name", ""),
                                verdict = item.optString("verdict", ""),
                                routed = item.optString("routed", ""),
                                by = item.optString("by", ""),
                                asked = item.optString("asked", ""),
                                addrs = addrs,
                                count = item.optInt("count", 0),
                                at = item.optString("at", "")
                            )
                        )
                    }
                }
            }
            NamesSnapshot(
                enabled = enabled,
                totalQuestions = stats?.optLong("questions", 0L) ?: 0L,
                proxyCount = (stats?.optLong("proxy", 0L) ?: 0L) + (stats?.optLong("foreign", 0L) ?: 0L),
                directCount = (stats?.optLong("direct", 0L) ?: 0L) + (stats?.optLong("domestic", 0L) ?: 0L),
                cachedCount = stats?.optLong("cached", 0L) ?: 0L,
                recent = recent
            )
        }.getOrDefault(
            NamesSnapshot(
                enabled = false,
                totalQuestions = 0L,
                proxyCount = 0L,
                directCount = 0L,
                cachedCount = 0L,
                recent = emptyList()
            )
        )
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }

    fun loadConfig(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_CONFIG, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_CONFIG
    }

    fun saveConfig(context: Context, config: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CONFIG, config)
            .apply()
    }

    fun loadAppProxyMode(context: Context): AppProxyMode {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APP_PROXY_MODE, null)
        return runCatching {
            if (raw != null) AppProxyMode.valueOf(raw) else AppProxyMode.ALL
        }.getOrDefault(AppProxyMode.ALL)
    }

    fun saveAppProxyMode(context: Context, mode: AppProxyMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APP_PROXY_MODE, mode.name)
            .apply()
    }

    fun loadAppProxyPackages(context: Context): Set<String> {
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_APP_PROXY_PACKAGES, null)
        val copy = HashSet<String>()
        if (stored != null) {
            for (pkg in stored) {
                if (pkg.isNotBlank() && pkg != context.packageName) {
                    copy.add(pkg)
                }
            }
        }
        return copy
    }

    fun saveAppProxyPackages(context: Context, packages: Set<String>) {
        val clean = HashSet<String>()
        for (pkg in packages) {
            if (pkg.isNotBlank() && pkg != context.packageName) {
                clean.add(pkg)
            }
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_APP_PROXY_PACKAGES, clean)
            .apply()
    }

    fun loadIpv4Only(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_IPV4_ONLY, false)
    }

    fun saveIpv4Only(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_IPV4_ONLY, enabled)
            .apply()
    }

    fun loadShowSystemApps(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOW_SYSTEM_APPS, false)
    }

    fun saveShowSystemApps(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHOW_SYSTEM_APPS, enabled)
            .apply()
    }

    fun exportAppProxyJson(context: Context): String {
        val obj = JSONObject()
        obj.put("version", 1)
        obj.put("mode", loadAppProxyMode(context).name)
        val arr = JSONArray()
        for (pkg in loadAppProxyPackages(context).sorted()) {
            arr.put(pkg)
        }
        obj.put("packages", arr)
        return obj.toString(2) + "\n"
    }

    fun exportAppProxyPlain(context: Context): String {
        return loadAppProxyPackages(context).sorted().joinToString("\n")
    }

    fun importAppProxyText(context: Context, raw: String): AppProxyImportResult {
        val text = raw.trim()
        require(text.isNotEmpty()) { "empty" }

        var parsedMode: AppProxyMode? = null
        val pkgs = LinkedHashSet<String>()

        when {
            text.startsWith("{") -> {
                val obj = JSONObject(text)
                if (obj.has("mode") && !obj.isNull("mode")) {
                    val m = obj.optString("mode", "").trim().uppercase(Locale.US)
                    parsedMode = runCatching { AppProxyMode.valueOf(m) }.getOrNull()
                }
                val arr = obj.optJSONArray("packages")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val pkg = arr.optString(i, "").trim()
                        if (pkg.isNotEmpty() && pkg != context.packageName && pkgNameRegex.matches(pkg)) {
                            pkgs.add(pkg)
                        }
                    }
                }
            }
            text.startsWith("[") -> {
                val arr = JSONArray(text)
                for (i in 0 until arr.length()) {
                    val pkg = arr.optString(i, "").trim()
                    if (pkg.isNotEmpty() && pkg != context.packageName && pkgNameRegex.matches(pkg)) {
                        pkgs.add(pkg)
                    }
                }
            }
            else -> {
                for (line in text.lineSequence()) {
                    val cleaned = line.substringBefore('#').trim()
                    if (cleaned.isEmpty()) continue
                    for (tok in cleaned.split(',', ';', ' ', '\t')) {
                        val pkg = tok.trim()
                        if (pkg.isNotEmpty() && pkg != context.packageName && pkgNameRegex.matches(pkg)) {
                            pkgs.add(pkg)
                        }
                    }
                }
            }
        }

        if (pkgs.isEmpty() && parsedMode != AppProxyMode.ALL) {
            throw IllegalArgumentException("no valid packages")
        }
        saveAppProxyPackages(context, pkgs)
        if (parsedMode != null) {
            saveAppProxyMode(context, parsedMode)
        }
        return AppProxyImportResult(count = pkgs.size, mode = parsedMode)
    }

    fun extractFirstExitName(toml: String): String {
        val activeMatch = Regex("""(?m)^\s*active\s*=\s*["']([^"']+)["']""").find(toml)
        if (activeMatch != null) return activeMatch.groupValues[1].trim()
        val exitMatch = Regex("""(?m)^\s*exits\s*=\s*\[\s*["']([^="'\]]+)=""").find(toml)
        if (exitMatch != null) return exitMatch.groupValues[1].trim()
        val nodeMatch = Regex("""(?m)#([A-Za-z0-9._-]+)["']""").find(toml)
        if (nodeMatch != null) return nodeMatch.groupValues[1].trim()
        return ""
    }

    fun formatSpeed(bytesPerSec: Long): String {
        return "${formatBytes(bytesPerSec.coerceAtLeast(0L))}/s"
    }

    fun formatDuration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val sec = s % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, sec)
    }

    fun formatLossPct(pct: Double): String {
        return String.format(Locale.US, "%.2f%%", finiteNonNegative(pct))
    }

    private fun finiteNonNegative(v: Double?): Double {
        return if (v != null && v.isFinite() && v >= 0.0) v else 0.0
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble() / 1024.0
        var idx = 0
        while (value >= 1024.0 && idx < units.lastIndex) {
            value /= 1024.0
            idx++
        }
        return String.format("%.2f %s", value, units[idx])
    }
}
