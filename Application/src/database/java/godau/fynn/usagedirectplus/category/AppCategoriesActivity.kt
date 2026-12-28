// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityAppCategoriesBinding
import godau.fynn.usagedirectplus.databinding.RowAppCategoryBinding
import godau.fynn.usagedirectplus.limit.LimitDialog
import godau.fynn.usagedirectplus.limit.LimitService
import godau.fynn.usagedirectplus.limit.PopupPermission
import godau.fynn.usagedirectplus.persistence.CategorizedApp
import godau.fynn.usagedirectplus.persistence.CategoryDao
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredAppLimit
import godau.fynn.usagedirectplus.persistence.StoredCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** All apps with the category and limit each has. Tap one to change them, or check several to move them together. */
class AppCategoriesActivity : AppCompatActivity() {

    private class Item(val app: CategorizedApp, val label: String)

    private lateinit var binding: ActivityAppCategoriesBinding
    private val adapter = Adapter()
    private val popupPermission = PopupPermission(this)
    private val icons = HashMap<String, Drawable>()

    private var categories: Map<Long, StoredCategory> = emptyMap()
    private var limits: Map<Long, StoredAppLimit> = emptyMap()
    private var items: List<Item> = emptyList()
    private var visible: List<Item> = emptyList()
    private val selected = LinkedHashSet<Long>()
    private var filter: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppCategoriesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        binding.search.doAfterTextChanged { render() }
        binding.filter.setOnClickListener { chooseFilter() }
        binding.move.setOnClickListener { chooseCategory(selected.toList()) }
        change(emptyList(), null)
    }

    /** Moves apps to a category, or to Others if null, and shows the result. */
    internal fun move(appIds: List<Long>, categoryId: Long?) = change(appIds) { moveApps(appIds, categoryId) }

    /** Sets the daily limit of an app, or removes it if 0. */
    internal fun setLimit(appId: Long, minutes: Int, repeatMinutes: Int) = change(emptyList()) {
        if (minutes == 0) clearAppLimit(appId) else setAppLimit(StoredAppLimit(appId, minutes, repeatMinutes))
    }

    /** Runs [action] on the database, then shows the result with [deselect] no longer checked. */
    private fun change(deselect: List<Long>, action: (CategoryDao.() -> Unit)?) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val database = HistoryDatabase.get(this@AppCategoriesActivity)
                try {
                    val dao = database.getCategoryDao()
                    if (action != null) dao.action()
                    val labels = items.associate { it.app.appId to it.label }
                    val loaded = dao.getApps().filter { it.appId in labels || isRelevant(it) }.map { Item(it, labels[it.appId] ?: label(it.applicationId)) }
                        .sortedBy { it.label.lowercase() }
                    val stored = dao.getCategories().associateBy { it.id }
                    val storedLimits = dao.getAppLimits().associateBy { it.appId }
                    withContext(Dispatchers.Main) {
                        items = loaded
                        categories = stored
                        limits = storedLimits
                        selected -= deselect.toSet()
                        render()
                    }
                } finally {
                    database.close()
                }
                if (action != null) LimitService.refresh(applicationContext)
            }
        }
    }

    private fun matches(item: Item, filter: Long?) =
        filter == null || (item.app.categoryId ?: OTHERS) == filter

    private fun render() {
        val search = binding.search.text.toString().trim()
        visible = items.filter { matches(it, filter) && (it.label.contains(search, true) || it.app.applicationId.contains(search, true)) }
        binding.filter.text = getString(R.string.category_choose, describe(filter))
        binding.move.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        binding.move.text = resources.getQuantityString(R.plurals.apps_move, selected.size, selected.size)
        adapter.notifyDataSetChanged()
    }

    private fun name(categoryId: Long?) = categories[categoryId]?.name ?: getString(R.string.category_others)

    private fun describe(filter: Long?) = getString(
        R.string.apps_count, if (filter == null) getString(R.string.apps_all) else name(filter), items.count { matches(it, filter) }
    )

    private fun chooseFilter() {
        val choices = listOf(null) + categories.keys + OTHERS
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.apps_filter)
            .setItems(choices.map { describe(it) }.toTypedArray()) { _, which ->
                filter = choices[which]
                render()
                binding.list.scrollToPosition(0)
            }
            .show()
    }

    private fun chooseCategory(appIds: List<Long>) {
        val choices = categories.keys.toList() + null
        val single = items.firstOrNull { it.app.appId == appIds.singleOrNull() }
        MaterialAlertDialogBuilder(this)
            .setTitle(single?.label ?: resources.getQuantityString(R.plurals.apps_move, appIds.size, appIds.size))
            .setSingleChoiceItems(
                choices.map { name(it) }.toTypedArray(), if (single == null) -1 else choices.indexOf(single.app.categoryId)
            ) { dialog, which ->
                dialog.dismiss()
                move(appIds, choices[which])
            }
            .setNegativeButton(R.string.cancel, null)
            .apply { if (single != null) setNeutralButton(R.string.limit_title) { _, _ -> editLimit(single) } }
            .show()
    }

    private fun editLimit(item: Item) {
        val current = limits[item.app.appId]
        LimitDialog.show(this, item.label, current?.limitMinutes ?: 0, current?.repeatMinutes ?: 0) { minutes, repeat ->
            setLimit(item.app.appId, minutes, repeat)
            if (minutes > 0) popupPermission.request()
        }
    }

    /** Imports can name every package of the system, most of which nobody ever opens. */
    private fun isRelevant(app: CategorizedApp) =
        app.timeUsed > 0 || packageManager.getLaunchIntentForPackage(app.applicationId) != null

    private fun label(applicationId: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(applicationId, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        applicationId // since uninstalled, but its history still counts
    }

    private inner class Holder(val row: RowAppCategoryBinding) : RecyclerView.ViewHolder(row.root) {
        var loading: Job? = null
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = visible.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(RowAppCategoryBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = visible[position]
            val id = item.app.appId
            holder.row.name.text = item.label
            holder.row.category.text = limits[id]?.let {
                getString(
                    R.string.limit_summary, name(item.app.categoryId),
                    LimitService.formatMinutes(this@AppCategoriesActivity, it.limitMinutes.toLong())
                )
            } ?: name(item.app.categoryId)
            holder.row.selected.setOnCheckedChangeListener(null)
            holder.row.selected.isChecked = id in selected
            holder.row.selected.jumpDrawablesToCurrentState()
            holder.row.selected.contentDescription = item.label
            holder.row.selected.setOnCheckedChangeListener { _, checked ->
                if (checked) selected += id else selected -= id
                render()
            }
            holder.row.root.setOnClickListener { chooseCategory(listOf(id)) }
            showIcon(holder, item.app.applicationId)
        }

        private fun showIcon(holder: Holder, applicationId: String) {
            holder.loading?.cancel()
            holder.row.icon.setImageDrawable(icons[applicationId])
            if (applicationId in icons) return
            holder.loading = lifecycleScope.launch {
                val icon = withContext(Dispatchers.IO) {
                    try {
                        packageManager.getApplicationIcon(applicationId)
                    } catch (e: PackageManager.NameNotFoundException) {
                        packageManager.defaultActivityIcon
                    }
                }
                icons[applicationId] = icon
                holder.row.icon.setImageDrawable(icon)
            }
        }
    }

    private companion object {
        /** Not used by any stored category, as their ids start at 1. */
        const val OTHERS = 0L
    }
}
