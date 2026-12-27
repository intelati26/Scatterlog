// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import com.google.android.material.tabs.TabLayout
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityCategoriesBinding
import godau.fynn.usagedirectplus.databinding.RowCategoryBinding
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Today's usage by category, and how the categories developed month by month. */
class CategoryActivity : AppCompatActivity() {

    private class Data(
        val categories: List<StoredCategory>,
        val today: CategoryHistory<LocalDate>,
        val monthly: CategoryHistory<java.time.YearMonth>
    )

    private lateinit var binding: ActivityCategoriesBinding
    private var data: Data? = null
    private var month = 0
    private var hasHighlight = false
    private var highlightedId: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCategoriesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        for (title in intArrayOf(
            R.string.category_today, R.string.category_percentage, R.string.category_line, R.string.category_bars
        )) binding.tabs.addTab(binding.tabs.newTab().setText(title))
        binding.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = render()
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        binding.chart.onPeriodSelected = { month = it; render() }
        binding.manage.setOnClickListener { openManage() }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val database = HistoryDatabase.get(this@CategoryActivity)
                try {
                    val today = LocalDate.now()
                    val usage = database.getCategoryDao().getUsage(Long.MIN_VALUE, today.toEpochDay())
                    Data(
                        database.getCategoryDao().getCategories(),
                        CategoryHistory.singleDay(today, usage), CategoryHistory.monthly(usage)
                    )
                } finally {
                    database.close()
                }
            }
            data = loaded
            month = loaded.monthly.periods.lastIndex.coerceAtLeast(0)
            render()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_MANAGE, 0, R.string.category_manage).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != MENU_MANAGE) return super.onOptionsItemSelected(item)
        openManage()
        return true
    }

    private fun openManage() = startActivity(Intent(this, ManageCategoriesActivity::class.java))

    private fun render() {
        val data = data ?: return
        val mode = CategoryChartView.Mode.values()[binding.tabs.selectedTabPosition.coerceAtLeast(0)]
        val isToday = mode == CategoryChartView.Mode.PIE
        val history: CategoryHistory<*> = if (isToday) data.today else data.monthly
        val index = if (isToday) 0 else month

        val others = StoredCategory(
            0, getString(R.string.category_others),
            MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOutline), 0
        )
        // Others has no row in the database, so its usage is stored under null
        val entries = data.categories.map { it.id as Long? to it } + (null to others)

        val series = entries.map { (id, category) ->
            CategoryChartView.Series(id, category.color, history.periods.indices.map { p ->
                if (mode == CategoryChartView.Mode.SHARE) history.share(p, id)
                else (history.times[p][id] ?: 0L) / 3_600_000f
            })
        }
        val labels = if (isToday) listOf("") else data.monthly.periods.map {
            it.format(DateTimeFormatter.ofPattern(if (it.monthValue == 1) "MMM yy" else "MMM"))
        }
        val total = if (history.periods.isEmpty()) 0L else history.total(index)
        binding.chart.show(mode, series, labels, index, highlightedId, hasHighlight)
        binding.empty.visibility = if (total == 0L) View.VISIBLE else View.GONE
        binding.manage.visibility = if (data.categories.isEmpty()) View.VISIBLE else View.GONE
        binding.total.text = if (isToday || history.periods.isEmpty()) formatTime(total) else getString(
            R.string.category_total,
            data.monthly.periods[index].format(DateTimeFormatter.ofPattern("MMMM yyyy")), formatTime(total)
        )

        binding.list.removeAllViews()
        if (total == 0L) return
        for ((id, category) in entries.sortedByDescending { history.times[index][it.first] ?: 0L }) {
            val time = history.times[index][id] ?: 0L
            if (time == 0L) continue
            val row = RowCategoryBinding.inflate(layoutInflater, binding.list, true)
            row.swatch.setBackgroundColor(category.color)
            row.name.text = category.name
            row.detail.text = getString(
                R.string.category_share, history.share(index, id) * 100, formatTime(time)
            )
            val selected = hasHighlight && highlightedId == id
            row.root.isSelected = selected
            row.name.paint.isFakeBoldText = selected
            row.root.setOnClickListener {
                hasHighlight = !selected
                highlightedId = id
                render()
            }
        }
    }

    private fun formatTime(millis: Long): String {
        val minutes = millis / 60_000
        return when {
            minutes >= 24 * 60 -> getString(R.string.category_days_hours, minutes / 1440, minutes / 60 % 24)
            minutes >= 60 -> getString(R.string.category_hours_minutes, minutes / 60, minutes % 60)
            else -> getString(R.string.category_minutes_seconds, minutes, millis / 1000 % 60)
        }
    }

    private companion object {
        const val MENU_MANAGE = 1
    }
}
