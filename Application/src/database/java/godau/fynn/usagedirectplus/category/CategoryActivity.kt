// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.format.DateFormat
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
import java.time.temporal.WeekFields
import java.util.Locale

/** Today's usage by category, and how the categories developed by day, week or month. */
class CategoryActivity : AppCompatActivity() {

    private class Data(
        val categories: List<StoredCategory>,
        val limits: Map<Long, Int>,
        val today: CategoryHistory,
        val history: Map<Granularity, CategoryHistory>
    )

    private lateinit var binding: ActivityCategoriesBinding
    private var data: Data? = null
    private var granularity = Granularity.WEEK
    private var period = 0
    private var hasHighlight = false
    private var highlightedId: Long? = null
    /** Lines the user switched off. Everything else is shown, including new categories. */
    private var hiddenLines: Set<Long> = emptySet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCategoriesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        granularity = Granularity.values().firstOrNull { it.name == preferences().getString("granularity", null) }
            ?: Granularity.WEEK
        hiddenLines = preferences().getStringSet("hiddenLines", emptySet()).orEmpty().map { it.toLong() }.toSet()

        for (title in intArrayOf(
            R.string.category_today, R.string.category_percentage, R.string.category_line, R.string.category_bars
        )) binding.tabs.addTab(binding.tabs.newTab().setText(title))
        binding.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = render()
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        val buttons = mapOf(binding.day.id to Granularity.DAY, binding.week.id to Granularity.WEEK, binding.month.id to Granularity.MONTH)
        binding.granularity.check(buttons.entries.first { it.value == granularity }.key)
        binding.granularity.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                granularity = buttons.getValue(id)
                preferences().edit().putString("granularity", granularity.name).apply()
                selectLatest()
                render()
            }
        }
        binding.allLines.setOnClickListener {
            hide(if (hiddenLines.isEmpty()) data?.categories.orEmpty().map { it.id }.toSet() + OTHERS else emptySet())
        }
        binding.chart.onPeriodSelected = { period = it; render() }
        binding.manage.setOnClickListener { openManage() }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            data = withContext(Dispatchers.IO) {
                val database = HistoryDatabase.get(this@CategoryActivity)
                try {
                    val today = LocalDate.now()
                    val dao = database.getCategoryDao()
                    val usage = dao.getUsage(Long.MIN_VALUE, today.toEpochDay())
                    val firstDayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek
                    Data(
                        dao.getCategories(), dao.getLimits().associate { it.categoryId to it.limitMinutes },
                        CategoryHistory.singleDay(today, usage),
                        Granularity.values().associateWith { CategoryHistory.of(usage, it, today, firstDayOfWeek) }
                    )
                } finally {
                    database.close()
                }
            }
            selectLatest()
            render()
        }
    }

    private fun selectLatest() {
        period = data?.history?.get(granularity)?.periods?.lastIndex?.coerceAtLeast(0) ?: 0
    }

    private fun hide(lines: Set<Long>) {
        hiddenLines = lines
        preferences().edit().putStringSet("hiddenLines", lines.map { it.toString() }.toSet()).apply()
        render()
    }

    private fun preferences() = getSharedPreferences("categoryCharts", MODE_PRIVATE)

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
        val history = if (isToday) data.today else data.history.getValue(granularity)
        val index = if (isToday) 0 else period

        val others = StoredCategory(
            OTHERS, getString(R.string.category_others),
            MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOutline), 0
        )
        // Others has no row in the database, so its usage is stored under null
        val entries = data.categories.map { it.id as Long? to it } + (null to others)
        val shown = if (isToday) entries else entries.filter { it.second.id !in hiddenLines }

        val series = shown.map { (id, category) -> series(mode, history, id, category.color) }
        val highlighted = if (hasHighlight) series.firstOrNull { it.id == highlightedId } else null
        // The limit only means something next to the one line it belongs to
        val limit = (highlighted ?: series.singleOrNull())?.id?.let(data.limits::get)
            ?.takeIf { mode == CategoryChartView.Mode.HOURS }?.let { it / 60f }

        val total = if (history.periods.isEmpty()) 0L else history.total(index)
        binding.chart.show(mode, series, if (isToday) CategoryChartView.Axis(listOf("")) else axis(history), index, highlighted, limit)
        binding.granularity.visibility = if (isToday) View.GONE else View.VISIBLE
        binding.allLines.visibility = if (isToday || history.periods.isEmpty()) View.GONE else View.VISIBLE
        binding.allLines.setText(if (hiddenLines.isEmpty()) R.string.category_hide_all else R.string.category_show_all)
        binding.empty.visibility = if (total == 0L) View.VISIBLE else View.GONE
        binding.manage.visibility = if (data.categories.isEmpty()) View.VISIBLE else View.GONE
        binding.total.text = if (isToday || history.periods.isEmpty()) formatTime(total)
            else getString(R.string.category_total, describe(history.periods[index]), formatTime(total))
        val showAverage = !isToday && granularity != Granularity.DAY && total > 0
        binding.average.visibility = if (showAverage) View.VISIBLE else View.GONE
        if (showAverage) binding.average.text =
            getString(R.string.category_per_day, formatTime(total / history.periods[index].days))

        binding.list.removeAllViews()
        if (history.periods.isEmpty()) return
        for ((id, category) in entries.sortedByDescending { history.times[index][it.first] ?: 0L }) {
            val time = history.times[index][id] ?: 0L
            // A line needs its row to be switched on and off even if this period has nothing for it
            if (time == 0L && (isToday || history.times.none { id in it })) continue
            val row = RowCategoryBinding.inflate(layoutInflater, binding.list, true)
            row.swatch.setBackgroundColor(category.color)
            row.name.text = category.name
            row.detail.text = getString(
                R.string.category_share, history.share(index, id) * 100, formatTime(time)
            )
            val isShown = category.id !in hiddenLines
            if (!isToday) {
                row.shown.visibility = View.VISIBLE
                row.shown.buttonTintList = ColorStateList.valueOf(category.color)
                row.shown.isChecked = isShown
                row.shown.jumpDrawablesToCurrentState() // the rows are new, not newly checked
                row.shown.contentDescription = getString(R.string.category_show_line, category.name)
                row.shown.setOnClickListener { hide(if (isShown) hiddenLines + category.id else hiddenLines - category.id) }
            }
            val selected = hasHighlight && highlightedId == id && (isToday || isShown)
            row.root.isSelected = selected
            row.name.paint.isFakeBoldText = selected
            row.root.setOnClickListener {
                hasHighlight = !selected
                highlightedId = id
                if (isToday || isShown) render() else hide(hiddenLines - category.id)
            }
        }
    }

    private fun series(mode: CategoryChartView.Mode, history: CategoryHistory, id: Long?, color: Int): CategoryChartView.Series {
        val isShare = mode == CategoryChartView.Mode.SHARE
        val value: CategoryHistory.(IntRange, Long?) -> Float =
            if (isShare) { range, category -> share(range, category) }
            else { range, category -> perDay(range, category) / 3_600_000f }
        val isLine = isShare || mode == CategoryChartView.Mode.HOURS
        return CategoryChartView.Series(
            id, color, history.periods.indices.map { history.value(it..it, id) },
            // Single days jump around too much to show a trend
            if (isLine && granularity == Granularity.DAY && history.periods.size > 2) history.smoothed(id, value) else null
        )
    }

    private fun axis(history: CategoryHistory): CategoryChartView.Axis {
        val labels = history.periods.map {
            if (granularity == Granularity.MONTH) it.start.format(DateTimeFormatter.ofPattern(if (it.start.monthValue == 1) "MMM yy" else "MMM"))
            else it.start.format(localized("MMMd"))
        }
        val visible = when (granularity) {
            Granularity.DAY -> 30
            Granularity.WEEK -> 26
            Granularity.MONTH -> 0
        }
        return CategoryChartView.Axis(labels, visible, history.periods.lastOrNull()?.complete == false)
    }

    private fun describe(period: Period): String = when (granularity) {
        Granularity.DAY -> period.start.format(localized("EEEMMMdyyyy"))
        Granularity.WEEK -> getString(
            R.string.category_range, period.start.format(localized("MMMd")), period.end.format(localized("MMMdyyyy"))
        )
        Granularity.MONTH -> period.start.format(localized("MMMMyyyy"))
    }

    private fun localized(skeleton: String) =
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton))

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
        /** Not used by any stored category, as their ids start at 1. */
        const val OTHERS = 0L
    }
}
