// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package org.yamabiko.android

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

enum class VpnStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    STOPPING
}

data class LaneInfo(
    val name: String,
    val exit: String,
    val on: String,
    val closed: Boolean
)

data class TunnelUiState(
    val status: VpnStatus = VpnStatus.DISCONNECTED,
    val error: String? = null,
    val activeExit: String = "",
    val exits: List<String> = emptyList(),
    val lanes: List<LaneInfo> = emptyList(),
    val bytesUp: Long = 0L,
    val bytesDown: Long = 0L,
    val logs: List<String> = emptyList()
)

object TunnelState {
    private const val PREFS_NAME = "yamabiko_prefs"
    private const val KEY_CONFIG = "config_toml"
    private const val MAX_LOGS = 500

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

    fun setStatus(status: VpnStatus, error: String? = null) {
        _state.update { current ->
            if (status == VpnStatus.DISCONNECTED || status == VpnStatus.CONNECTING) {
                current.copy(
                    status = status,
                    error = error,
                    activeExit = "",
                    exits = emptyList(),
                    lanes = emptyList(),
                    bytesUp = 0L,
                    bytesDown = 0L
                )
            } else {
                current.copy(status = status, error = error)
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
            _state.update {
                it.copy(
                    activeExit = active,
                    exits = exits,
                    lanes = lanes,
                    bytesUp = up,
                    bytesDown = down
                )
            }
        }
    }

    fun appendLogs(chunk: String) {
        if (chunk.isBlank()) return
        val newLines = chunk.lineSequence()
            .map { it.trimEnd('\r') }
            .filter { it.isNotEmpty() }
            .toList()
        if (newLines.isEmpty()) return
        _state.update { current ->
            val merged = (current.logs + newLines)
            val trimmed = if (merged.size > MAX_LOGS) merged.takeLast(MAX_LOGS) else merged
            current.copy(logs = trimmed)
        }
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
