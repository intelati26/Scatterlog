// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityManageCategoriesBinding
import godau.fynn.usagedirectplus.databinding.DialogCategoryBinding
import godau.fynn.usagedirectplus.databinding.DialogLimitBinding
import godau.fynn.usagedirectplus.databinding.RowCategoryBinding
import godau.fynn.usagedirectplus.limit.LimitService
import godau.fynn.usagedirectplus.persistence.CategorizedApp
import godau.fynn.usagedirectplus.persistence.CategoryDao
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import godau.fynn.usagedirectplus.persistence.StoredCategoryLimit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ManageCategoriesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityManageCategoriesBinding
    private lateinit var database: HistoryDatabase
    private val palette by lazy { resources.getIntArray(R.array.category_palette).toList() }
    private var categories: List<StoredCategory> = emptyList()
    private var apps: List<CategorizedApp> = emptyList()
    private var limits: Map<Long, StoredCategoryLimit> = emptyMap()

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityManageCategoriesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        database = HistoryDatabase.get(this)
        binding.add.setOnClickListener { edit(null) }
        change { }
    }

    /** Runs [action] on the database, then shows the result. */
    private fun change(action: CategoryDao.() -> Unit) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val dao = database.getCategoryDao()
                val hadLimits = limits.isNotEmpty()
                dao.action()
                categories = dao.getCategories()
                apps = dao.getApps()
                limits = dao.getLimits().associateBy { it.categoryId }
                if (limits.isNotEmpty() || hadLimits) LimitService.refresh(applicationContext)
            }
            render()
        }
    }

    private fun render() {
        binding.list.removeAllViews()
        for (category in categories) {
            val row = RowCategoryBinding.inflate(layoutInflater, binding.list, true)
            val count = apps.count { it.categoryId == category.id }
            row.swatch.setBackgroundColor(category.color)
            row.name.text = category.name
            val appCount = resources.getQuantityString(R.plurals.category_apps, count, count)
            row.detail.text = limits[category.id]?.let {
                getString(R.string.limit_summary, appCount, LimitService.formatMinutes(this, it.limitMinutes.toLong()))
            } ?: appCount
            row.root.setOnClickListener { showActions(category) }
        }
    }

    private fun showActions(category: StoredCategory) {
        val actions = arrayOf(
            getString(R.string.category_choose_apps), getString(R.string.limit_title), getString(R.string.category_edit),
            getString(R.string.category_delete)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(category.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> chooseApps(category)
                    1 -> editLimit(category)
                    2 -> edit(category)
                    else -> confirmDelete(category)
                }
            }
            .show()
    }

    private fun edit(category: StoredCategory?) {
        val view = DialogCategoryBinding.inflate(layoutInflater)
        var color = category?.color ?: palette[categories.size % palette.size]
        view.name.setText(category?.name)
        view.color.setBackgroundColor(color)
        view.color.setOnClickListener {
            color = palette[(palette.indexOf(color) + 1) % palette.size]
            view.color.setBackgroundColor(color)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (category == null) R.string.category_add else R.string.category_edit)
            .setView(view.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm) { _, _ ->
                val name = view.name.text.toString().trim()
                if (name.isEmpty() || categories.any { it.name == name && it.id != category?.id }) {
                    Toast.makeText(this, R.string.category_name_invalid, Toast.LENGTH_SHORT).show()
                } else if (category == null) {
                    val position = (categories.maxOfOrNull { it.position } ?: -1) + 1
                    change { insert(StoredCategory(name = name, color = color, position = position)) }
                } else {
                    change { update(category.copy(name = name, color = color)) }
                }
            }
            .show()
    }

    private fun editLimit(category: StoredCategory) {
        val view = DialogLimitBinding.inflate(layoutInflater)
        limits[category.id]?.let {
            view.limit.setText(it.limitMinutes.toString())
            if (it.repeatMinutes > 0) view.repeat.setText(it.repeatMinutes.toString())
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(category.name)
            .setView(view.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm) { _, _ ->
                val minutes = view.limit.text.toString().toIntOrNull() ?: 0
                val repeat = view.repeat.text.toString().toIntOrNull() ?: 0
                if (minutes == 0) change { clearLimit(category.id) }
                else {
                    change { setLimit(StoredCategoryLimit(category.id, minutes, repeat)) }
                    requestPopupPermission()
                }
            }
            .show()
    }

    private fun requestPopupPermission() {
        if (Settings.canDrawOverlays(this)) return requestNotificationPermission()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.limit_permission)
            .setMessage(R.string.limit_permission_message)
            .setNegativeButton(R.string.cancel) { _, _ -> requestNotificationPermission() }
            .setPositiveButton(R.string.limit_open_settings) { _, _ ->
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            .show()
    }

    /** Today's usage is shown as a notification, and so are limits if popups are not allowed. */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun chooseApps(category: StoredCategory) {
        val names = categories.associate { it.id to it.name }
        lifecycleScope.launch {
            val shown = apps
            val labels = withContext(Dispatchers.IO) {
                shown.map { app ->
                    val other = app.categoryId?.takeIf { it != category.id }?.let(names::get)
                    if (other == null) label(app.applicationId) else "${label(app.applicationId)} ($other)"
                }.toTypedArray()
            }
            val checked = BooleanArray(shown.size) { shown[it].categoryId == category.id }
            MaterialAlertDialogBuilder(this@ManageCategoriesActivity)
                .setTitle(category.name)
                .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.confirm) { _, _ ->
                    val chosen = shown.filterIndexed { i, _ -> checked[i] }.map { it.appId }
                    change { setApps(category.id, chosen) }
                }
                .show()
        }
    }

    private fun confirmDelete(category: StoredCategory) {
        MaterialAlertDialogBuilder(this)
            .setTitle(category.name)
            .setMessage(R.string.category_delete_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.category_delete) { _, _ -> change { delete(category.id) } }
            .show()
    }

    private fun label(applicationId: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(applicationId, 0)).toString()
    } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
        applicationId // since uninstalled, but its history still counts
    }
}
