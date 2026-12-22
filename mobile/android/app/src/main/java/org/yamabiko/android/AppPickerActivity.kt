// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package org.yamabiko.android

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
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

    private lateinit var searchInput: EditText
    private lateinit var showSystemSwitch: MaterialSwitch
    private lateinit var countText: TextView
    private lateinit var clearButton: MaterialButton
    private lateinit var recyclerView: RecyclerView
    private lateinit var loadingBar: ProgressBar

    private val selected = HashSet<String>()
    private var allApps: List<AppEntry> = emptyList()
    private val adapter = AppListAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_app_picker)

        searchInput = findViewById(R.id.appSearchInput)
        showSystemSwitch = findViewById(R.id.showSystemSwitch)
        countText = findViewById(R.id.pickerCountText)
        clearButton = findViewById(R.id.pickerClearButton)
        recyclerView = findViewById(R.id.appRecyclerView)
        loadingBar = findViewById(R.id.pickerLoading)

        selected.addAll(TunnelState.loadAppProxyPackages(this))
        updateCount()

        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        findViewById<MaterialButton>(R.id.pickerBackButton).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.pickerDoneButton).setOnClickListener { finish() }

        clearButton.setOnClickListener {
            selected.clear()
            TunnelState.saveAppProxyPackages(this, selected)
            updateCount()
            adapter.notifyDataSetChanged()
        }

        searchInput.doAfterTextChanged { applyFilter() }
        showSystemSwitch.setOnCheckedChangeListener { _, _ -> applyFilter() }

        loadApps()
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

    private fun applyFilter() {
        val query = searchInput.text?.toString()?.trim()?.lowercase().orEmpty()
        val showSystem = showSystemSwitch.isChecked
        val filtered = allApps.filter { entry ->
            (showSystem || !entry.isSystem || selected.contains(entry.packageName)) &&
                (query.isEmpty() ||
                    entry.label.lowercase().contains(query) ||
                    entry.packageName.lowercase().contains(query))
        }
        adapter.submit(filtered)
    }

    private fun updateCount() {
        countText.text = getString(R.string.picker_selected_count, selected.size)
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
            holder.checkBox.isChecked = selected.contains(entry.packageName)
            holder.itemView.setOnClickListener {
                if (!selected.add(entry.packageName)) {
                    selected.remove(entry.packageName)
                }
                TunnelState.saveAppProxyPackages(this@AppPickerActivity, selected)
                updateCount()
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    notifyItemChanged(pos)
                } else {
                    notifyDataSetChanged()
                }
            }
        }
    }

    private class AppViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.appIcon)
        val label: TextView = view.findViewById(R.id.appLabel)
        val pkg: TextView = view.findViewById(R.id.appPackage)
        val checkBox: CheckBox = view.findViewById(R.id.appCheckBox)
    }
}
