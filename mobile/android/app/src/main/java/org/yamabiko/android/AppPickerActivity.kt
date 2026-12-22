// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package org.yamabiko.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class AppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val icon: Drawable?
)

class AppPickerActivity : AppCompatActivity() {

    private lateinit var toolbar: MaterialToolbar
    private lateinit var modeGroup: MaterialButtonToggleGroup
    private lateinit var allModeNotice: View
    private lateinit var appListSection: View
    private lateinit var searchInput: EditText
    private lateinit var chipSelectedOnly: Chip
    private lateinit var chipShowSystem: Chip
    private lateinit var recyclerView: RecyclerView
    private lateinit var loadingBar: ProgressBar

    private val selected = HashSet<String>()
    private var allApps: List<AppEntry> = emptyList()
    private val adapter = AppListAdapter()

    private val importFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("cannot read file")
        }.onSuccess { text ->
            handleImportText(text)
        }.onFailure { err ->
            toast(getString(R.string.msg_import_failed, err.message ?: "error"))
        }
    }

    private val exportFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val json = TunnelState.exportAppProxyJson(this)
        runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(json)
            } ?: error("cannot write file")
        }.onSuccess {
            toast(getString(R.string.msg_export_ok))
        }.onFailure { err ->
            toast(getString(R.string.msg_export_failed, err.message ?: "error"))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_app_picker)

        toolbar = findViewById(R.id.pickerToolbar)
        modeGroup = findViewById(R.id.pickerModeGroup)
        allModeNotice = findViewById(R.id.allModeNotice)
        appListSection = findViewById(R.id.appListSection)
        searchInput = findViewById(R.id.appSearchInput)
        chipSelectedOnly = findViewById(R.id.chipSelectedOnly)
        chipShowSystem = findViewById(R.id.chipShowSystem)
        recyclerView = findViewById(R.id.appRecyclerView)
        loadingBar = findViewById(R.id.pickerLoading)

        selected.addAll(TunnelState.loadAppProxyPackages(this))
        updateCountChip()

        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_import_apps -> {
                    showImportDialog()
                    true
                }
                R.id.action_export_apps -> {
                    showExportDialog()
                    true
                }
                R.id.action_clear_apps -> {
                    selected.clear()
                    TunnelState.saveAppProxyPackages(this, selected)
                    updateCountChip()
                    applyFilter()
                    true
                }
                else -> false
            }
        }

        syncModeUi(TunnelState.loadAppProxyMode(this))
        modeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = when (checkedId) {
                R.id.pickerModeBypass -> AppProxyMode.BYPASS
                R.id.pickerModeAllow -> AppProxyMode.ALLOW
                else -> AppProxyMode.ALL
            }
            TunnelState.saveAppProxyMode(this, mode)
            updateSectionVisibility(mode)
        }

        searchInput.doAfterTextChanged { applyFilter() }
        chipSelectedOnly.setOnCheckedChangeListener { _, _ -> applyFilter() }
        chipShowSystem.isChecked = TunnelState.loadShowSystemApps(this)
        chipShowSystem.setOnCheckedChangeListener { _, isChecked ->
            TunnelState.saveShowSystemApps(this, isChecked)
            applyFilter()
        }

        loadApps()
    }

    private fun syncModeUi(mode: AppProxyMode) {
        val btnId = when (mode) {
            AppProxyMode.ALL -> R.id.pickerModeAll
            AppProxyMode.BYPASS -> R.id.pickerModeBypass
            AppProxyMode.ALLOW -> R.id.pickerModeAllow
        }
        if (modeGroup.checkedButtonId != btnId) {
            modeGroup.check(btnId)
        }
        updateSectionVisibility(mode)
    }

    private fun updateSectionVisibility(mode: AppProxyMode) {
        if (mode == AppProxyMode.ALL) {
            allModeNotice.visibility = View.VISIBLE
            appListSection.visibility = View.GONE
        } else {
            allModeNotice.visibility = View.GONE
            appListSection.visibility = View.VISIBLE
        }
    }

    private fun showImportDialog() {
        val options = arrayOf(
            getString(R.string.opt_import_file),
            getString(R.string.opt_import_clipboard)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.action_import)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> importFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    1 -> {
                        val cm = getSystemService(ClipboardManager::class.java)
                        val clip = cm?.primaryClip
                        val text = if (clip != null && clip.itemCount > 0) {
                            clip.getItemAt(0)?.coerceToText(this)?.toString()
                        } else {
                            null
                        }
                        if (text.isNullOrBlank()) {
                            toast(getString(R.string.msg_clipboard_empty))
                        } else {
                            handleImportText(text)
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun handleImportText(raw: String) {
        runCatching {
            TunnelState.importAppProxyText(this, raw)
        }.onSuccess { result ->
            selected.clear()
            selected.addAll(TunnelState.loadAppProxyPackages(this))
            if (result.mode != null) {
                syncModeUi(result.mode)
            }
            updateCountChip()
            sortAppsSelectedFirst()
            applyFilter()
            toast(getString(R.string.msg_apps_imported, result.count))
        }.onFailure { err ->
            toast(getString(R.string.msg_import_failed, err.message ?: "invalid format"))
        }
    }

    private fun showExportDialog() {
        val options = arrayOf(
            getString(R.string.opt_export_file),
            getString(R.string.opt_export_copy_json),
            getString(R.string.opt_export_copy_plain)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.action_export)
            .setItems(options) { _, which ->
                val cm = getSystemService(ClipboardManager::class.java)
                when (which) {
                    0 -> exportFileLauncher.launch("yamabiko-apps.json")
                    1 -> {
                        val json = TunnelState.exportAppProxyJson(this)
                        cm?.setPrimaryClip(ClipData.newPlainText("yamabiko-apps-json", json))
                        toast(getString(R.string.msg_copied))
                    }
                    2 -> {
                        val plain = TunnelState.exportAppProxyPlain(this)
                        cm?.setPrimaryClip(ClipData.newPlainText("yamabiko-apps", plain))
                        toast(getString(R.string.msg_copied))
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun loadApps() {
        loadingBar.visibility = View.VISIBLE
        recyclerView.visibility = View.GONE
        val selfPkg = packageName
        val initialSelected = HashSet(selected)
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val pm = packageManager
                val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                apps.asSequence()
                    .filter { it.packageName != selfPkg }
                    .map { info ->
                        val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                        val label = runCatching { pm.getApplicationLabel(info).toString() }
                            .getOrDefault(info.packageName)
                        val icon = runCatching { pm.getApplicationIcon(info) }.getOrNull()
                        AppEntry(
                            packageName = info.packageName,
                            label = label,
                            isSystem = isSys,
                            icon = icon
                        )
                    }
                    .sortedWith(
                        compareBy<AppEntry> { !initialSelected.contains(it.packageName) }
                            .thenBy { it.label.lowercase() }
                            .thenBy { it.packageName }
                    )
                    .toList()
            }
            allApps = loaded
            loadingBar.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
            applyFilter()
        }
    }

    private fun sortAppsSelectedFirst() {
        allApps = allApps.sortedWith(
            compareBy<AppEntry> { !selected.contains(it.packageName) }
                .thenBy { it.label.lowercase() }
                .thenBy { it.packageName }
        )
    }

    private fun applyFilter() {
        val query = searchInput.text?.toString()?.trim()?.lowercase().orEmpty()
        val showSystem = chipShowSystem.isChecked
        val selectedOnly = chipSelectedOnly.isChecked
        val filtered = allApps.filter { entry ->
            (!selectedOnly || selected.contains(entry.packageName)) &&
                (showSystem || !entry.isSystem || selected.contains(entry.packageName)) &&
                (query.isEmpty() ||
                    entry.label.lowercase().contains(query) ||
                    entry.packageName.lowercase().contains(query))
        }
        adapter.submit(filtered)
    }

    private fun updateCountChip() {
        chipSelectedOnly.text = getString(R.string.picker_selected_count, selected.size)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private inner class AppListAdapter : RecyclerView.Adapter<AppViewHolder>() {
        private var items: List<AppEntry> = emptyList()

        fun submit(newItems: List<AppEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_app, parent, false)
            return AppViewHolder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
            val entry = items[position]
            holder.icon.setImageDrawable(entry.icon)
            holder.label.text = entry.label
            holder.pkg.text = entry.packageName
            holder.systemBadge.visibility = if (entry.isSystem) View.VISIBLE else View.GONE
            holder.checkBox.isChecked = selected.contains(entry.packageName)
            holder.itemView.setOnClickListener {
                if (!selected.add(entry.packageName)) {
                    selected.remove(entry.packageName)
                }
                TunnelState.saveAppProxyPackages(this@AppPickerActivity, selected)
                updateCountChip()
                if (chipSelectedOnly.isChecked) {
                    applyFilter()
                } else {
                    val pos = holder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        notifyItemChanged(pos)
                    } else {
                        notifyDataSetChanged()
                    }
                }
            }
        }
    }

    private class AppViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.appIcon)
        val label: TextView = view.findViewById(R.id.appLabel)
        val pkg: TextView = view.findViewById(R.id.appPackage)
        val systemBadge: TextView = view.findViewById(R.id.appSystemBadge)
        val checkBox: MaterialCheckBox = view.findViewById(R.id.appCheckBox)
    }
}
