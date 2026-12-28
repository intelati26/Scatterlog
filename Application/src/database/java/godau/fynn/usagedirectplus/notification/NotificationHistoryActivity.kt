// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.notification

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityNotificationHistoryBinding
import godau.fynn.usagedirectplus.databinding.RowNotificationBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The notifications of other apps, newest first. Offers no way to share or export them, on purpose. */
class NotificationHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNotificationHistoryBinding
    private val adapter = Adapter()
    private val icons = HashMap<String, Drawable>()
    private var shown: List<StoredNotification> = emptyList()
    private var limit = PAGE
    private var loading: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNotificationHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        binding.search.doAfterTextChanged {
            limit = PAGE
            load()
        }
        binding.access.setOnClickListener { openSettings() }
        binding.restricted.visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) View.VISIBLE else View.GONE
    }

    override fun onStart() {
        super.onStart()
        binding.setup.visibility = if (NotificationLog.isAllowed(this)) View.GONE else View.VISIBLE
        load()
    }

    private fun openSettings() = try {
        startActivity(NotificationLog.settings(this))
    } catch (e: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun load() {
        val query = binding.search.text.toString().trim()
        loading?.cancel()
        loading = lifecycleScope.launch {
            shown = withContext(Dispatchers.IO) { NotificationDatabase.get(applicationContext).getDao().find(query, limit) }
            binding.empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            binding.empty.setText(if (query.isEmpty()) R.string.notifications_empty else R.string.notifications_not_found)
            adapter.notifyDataSetChanged()
        }
    }

    private fun change(action: (NotificationDao) -> Unit) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { action(NotificationDatabase.get(applicationContext).getDao()) }
            load()
        }
    }

    private fun confirm(message: String, action: (NotificationDao) -> Unit) {
        MaterialAlertDialogBuilder(this).setMessage(message)
            .setPositiveButton(R.string.notifications_delete) { _, _ -> change(action) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun showOptions(notification: StoredNotification) {
        val (app, name) = notification.applicationId to notification.label
        MaterialAlertDialogBuilder(this).setTitle(name).setItems(arrayOf(
            getString(R.string.notifications_delete_one), getString(R.string.notifications_delete_app, name),
            getString(R.string.notifications_exclude, name)
        )) { _, choice ->
            when (choice) {
                0 -> change { it.delete(notification.id) }
                1 -> confirm(getString(R.string.notifications_delete_app_question, name)) { it.deleteApp(app) }
                2 -> NotificationLog.setExcluded(this, NotificationLog.getExcluded(this) + app)
            }
        }.show()
    }

    /** Unchecking one has it recorded again. */
    private fun showExcluded() {
        val apps = NotificationLog.getExcluded(this).sortedBy { NotificationLog.label(this, it).lowercase() }
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.notifications_excluded)
        if (apps.isEmpty()) {
            dialog.setMessage(R.string.notifications_excluded_none).setPositiveButton(android.R.string.ok, null).show()
            return
        }
        val checked = BooleanArray(apps.size) { true }
        dialog.setMultiChoiceItems(apps.map { NotificationLog.label(this, it) }.toTypedArray(), checked) { _, index, value ->
            checked[index] = value
        }.setPositiveButton(android.R.string.ok) { _, _ ->
            NotificationLog.setExcluded(this, apps.filterIndexed { index, _ -> checked[index] }.toSet())
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_ACCESS, 0, R.string.notifications_access)
        menu.add(0, MENU_EXCLUDED, 1, R.string.notifications_excluded)
        menu.add(0, MENU_DELETE, 2, R.string.notifications_delete_all)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            MENU_ACCESS -> openSettings()
            MENU_EXCLUDED -> showExcluded()
            MENU_DELETE -> confirm(getString(R.string.notifications_delete_all_question)) { it.deleteAll() }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private class Holder(val row: RowNotificationBinding) : RecyclerView.ViewHolder(row.root) {
        var loading: Job? = null
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(RowNotificationBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val notification = shown[position]
            if (position == limit - 1) holder.row.root.post {
                limit += PAGE
                load()
            }
            val time = DateUtils.formatDateTime(
                this@NotificationHistoryActivity, notification.timestamp,
                DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL
            )
            holder.row.app.text = getString(R.string.notifications_app_time, notification.label, time)
            fun android.widget.TextView.showText(value: String) {
                text = value
                visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
            }
            holder.row.title.showText(notification.title)
            holder.row.text.showText(notification.text)
            holder.row.text.maxLines = SHORT
            holder.row.root.setOnClickListener {
                holder.row.text.maxLines = if (holder.row.text.maxLines == SHORT) Int.MAX_VALUE else SHORT
            }
            holder.row.root.setOnLongClickListener {
                showOptions(notification)
                true
            }
            holder.loading?.cancel()
            holder.row.icon.setImageDrawable(icons[notification.applicationId])
            if (notification.applicationId in icons) return
            holder.loading = lifecycleScope.launch {
                val icon = withContext(Dispatchers.IO) {
                    try {
                        packageManager.getApplicationIcon(notification.applicationId)
                    } catch (e: PackageManager.NameNotFoundException) {
                        packageManager.defaultActivityIcon
                    }
                }
                icons[notification.applicationId] = icon
                holder.row.icon.setImageDrawable(icon)
            }
        }
    }

    private companion object {
        const val PAGE = 300
        const val SHORT = 3
        const val MENU_ACCESS = 1
        const val MENU_EXCLUDED = 2
        const val MENU_DELETE = 3
    }
}
