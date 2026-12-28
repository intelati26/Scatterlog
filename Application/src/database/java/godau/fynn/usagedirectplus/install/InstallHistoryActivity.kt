// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.install

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityInstallHistoryBinding
import godau.fynn.usagedirectplus.databinding.RowAppCategoryBinding
import godau.fynn.usagedirectplus.limit.LimitService
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.InstallEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Which apps were installed and removed, and when, with the newest first. */
class InstallHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityInstallHistoryBinding
    private val adapter = Adapter()
    private val icons = HashMap<String, Drawable>()
    private var events: List<InstallEvent> = emptyList()
    private var visible: List<InstallEvent> = emptyList()

    private val dateFormat by lazy {
        val skeleton = if (DateFormat.is24HourFormat(this)) "MMMdyyyyHHmm" else "MMMdyyyyhmma"
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton)).withZone(ZoneId.systemDefault())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityInstallHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        binding.filter.addOnButtonCheckedListener { _, _, checked ->
            if (checked) {
                render()
                binding.list.scrollToPosition(0)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            events = withContext(Dispatchers.IO) {
                val database = HistoryDatabase.get(this@InstallHistoryActivity)
                try {
                    InstallLog.sync(applicationContext, database)
                    database.getInstallEventDao().getAll()
                } finally {
                    database.close()
                }
            }
            render()
        }
    }

    private fun render() {
        visible = when (binding.filter.checkedButtonId) {
            R.id.installed -> events.filter { !it.removed }
            R.id.removed -> events.filter { it.removed }
            else -> events
        }
        binding.empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun describe(event: InstallEvent): String {
        val time = dateFormat.format(Instant.ofEpochMilli(event.timestamp))
        val text = getString(
            when {
                !event.removed -> R.string.install_installed_at
                event.approximate -> R.string.install_removed_before
                else -> R.string.install_removed_at
            }, time
        )
        val minutes = event.timeUsed / 60_000
        return if (minutes == 0L) text
            else getString(R.string.install_with_usage, text, LimitService.formatMinutes(this, minutes))
    }

    private class Holder(val row: RowAppCategoryBinding) : RecyclerView.ViewHolder(row.root) {
        var loading: Job? = null
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = visible.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(RowAppCategoryBinding.inflate(layoutInflater, parent, false).apply { selected.visibility = View.GONE })

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val event = visible[position]
            holder.row.name.text = event.label ?: event.applicationId
            holder.row.category.text = describe(event)
            holder.loading?.cancel()
            holder.row.icon.setImageDrawable(icons[event.applicationId])
            if (event.applicationId in icons) return
            holder.loading = lifecycleScope.launch {
                val icon = withContext(Dispatchers.IO) {
                    try {
                        packageManager.getApplicationIcon(event.applicationId)
                    } catch (e: PackageManager.NameNotFoundException) {
                        packageManager.defaultActivityIcon
                    }
                }
                icons[event.applicationId] = icon
                holder.row.icon.setImageDrawable(icon)
            }
        }
    }
}
