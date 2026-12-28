// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.format.DateFormat
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityCategoriesBinding
import godau.fynn.usagedirectplus.databinding.RowCategoryBinding
import godau.fynn.usagedirectplus.limit.DeviceLimits
import godau.fynn.usagedirectplus.limit.LimitService
import godau.fynn.usagedirectplus.limit.PopupPermission
import godau.fynn.usagedirectplus.persistence.CategorizedApp
import godau.fynn.usagedirectplus.persistence.EventLogRunnable
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

/** Shows the [Section]s of the sidebar that chart usage: by period, by category and by time of day. */
class CategoryActivity : AppCompatActivity() {

    private class Data(
        val categories: List<StoredCategory>,
        val limits: Map<Long, Int>,
        val apps: List<CategorizedApp>,
        val hiddenApps: Set<String>,
        val firstDay: Long,
        val today: CategoryHistory,
        val history: Map<Granularity, CategoryHistory>
    )

    /** One line or bar, which is a category or, in [Section.CATEGORY], an app. */
    private class Entry(val id: Long?, val name: String, val color: Int) {
        val key get() = id ?: OTHERS
    }

    /** What has to be loaded for the category or period on display. */
    private class AppData(val entries: List<Entry>, val history: Map<Granularity, CategoryHistory>)

    private lateinit var binding: ActivityCategoriesBinding
    private lateinit var sidebar: Sidebar
    private val popupPermission = PopupPermission(this)
    private val firstDayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek

    private var data: Data? = null
    private var appData: AppData? = null
    private var hourly: HourlyUsage? = null
    private var loading: Job? = null

    private var section = Section.TODAY
    /** For the sections that do not come with their own. */
    private var chosenGranularity = Granularity.WEEK
    private val granularity get() = section.granularity ?: chosenGranularity
    private var period = 0
    private var hour = ALL_HOURS
    private var categoryId: Long? = null
    private var hasHighlight = false
    private var highlightedId: Long? = null
    /** Categories the user switched off. Everything else is shown, including new categories. */
    private var hiddenCategories: Set<Long> = emptySet()
    private var hiddenApps: Set<Long> = emptySet()
    private val hiddenLines get() = if (section == Section.CATEGORY) hiddenApps else hiddenCategories

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCategoriesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        sidebar = Sidebar(this, popupPermission) {
            if (!it.isChart) false
            else {
                open(it)
                true
            }
        }

        val preferences = preferences()
        chosenGranularity = Granularity.values().firstOrNull { it.name == preferences.getString("granularity", null) }
            ?: Granularity.WEEK
        hiddenCategories = preferences.getStringSet("hiddenLines", emptySet()).orEmpty().map { it.toLong() }.toSet()

        for (title in intArrayOf(R.string.category_percentage, R.string.category_line, R.string.category_bars)) {
            binding.tabs.addTab(binding.tabs.newTab().setText(title), false)
        }
        binding.tabs.getTabAt(preferences.getInt("chart", 1))?.select()
        binding.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                preferences().edit().putInt("chart", tab.position).apply()
                render()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })

        val buttons = mapOf(binding.day.id to Granularity.DAY, binding.week.id to Granularity.WEEK, binding.month.id to Granularity.MONTH)
        binding.granularity.check(buttons.entries.first { it.value == chosenGranularity }.key)
        binding.granularity.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                chosenGranularity = buttons.getValue(id)
                preferences().edit().putString("granularity", chosenGranularity.name).apply()
                selectLatest()
                reload()
            }
        }
        binding.category.setOnClickListener { chooseCategory() }
        binding.allLines.setOnClickListener {
            hide(if (hiddenLines.isEmpty()) entries().map { it.key }.toSet() else emptySet())
        }
        binding.chart.onPeriodSelected = {
            if (section == Section.TIME_OF_DAY) {
                hour = if (hour == it) ALL_HOURS else it
                render()
            } else moveTo(it)
        }
        binding.previous.setOnClickListener { moveTo(period - 1) }
        binding.next.setOnClickListener { moveTo(period + 1) }
        binding.manage.setOnClickListener { sidebar.select(Section.MANAGE) }

        section = sectionOf(intent)
        sidebar.mark(section)
        setTitle(section.title)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(sectionOf(intent))
    }

    private fun sectionOf(intent: Intent) =
        Section.values().firstOrNull { it.name == intent.getStringExtra(EXTRA_SECTION) } ?: Section.TODAY

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            data = withContext(Dispatchers.IO) {
                // Opened from a notification, nothing else has stored the latest usage yet
                if (UsageStatsManagerWrapper.isPermissionGranted(this@CategoryActivity)) {
                    EventLogRunnable(applicationContext).run()
                }
                withDatabase { database ->
                    val today = LocalDate.now()
                    val dao = database.getCategoryDao()
                    val usage = dao.getUsage(Long.MIN_VALUE, today.toEpochDay())
                    Data(
                        dao.getCategories(), dao.getLimits().associate { it.categoryId to it.limitMinutes },
                        dao.getApps(), database.getUsageStatsDao().getHiddenApps().toSet(),
                        usage.minOfOrNull { it.day } ?: today.toEpochDay(),
                        CategoryHistory.singleDay(today, usage),
                        Granularity.values().associateWith { CategoryHistory.of(usage, it, today, firstDayOfWeek) }
                    )
                }
            }
            val categories = data!!.categories
            if (categories.none { it.id == categoryId }) categoryId = categories.firstOrNull()?.id
            selectLatest()
            reload()
        }
    }

    override fun onOptionsItemSelected(item: MenuItem) =
        sidebar.onOptionsItemSelected(item) || super.onOptionsItemSelected(item)

    private fun open(section: Section) {
        this.section = section
        sidebar.mark(section)
        setTitle(section.title)
        hasHighlight = false
        hour = ALL_HOURS
        selectLatest()
        reload()
    }

    private fun selectLatest() {
        period = data?.history?.get(granularity)?.periods?.lastIndex?.coerceAtLeast(0) ?: 0
    }

    private fun moveTo(index: Int) {
        val periods = data?.history?.get(granularity)?.periods ?: return
        if (index !in periods.indices) return
        period = index
        if (section == Section.TIME_OF_DAY) reload() else render()
    }

    private fun chooseCategory() {
        val data = data ?: return
        val choices = data.categories.map { it.id as Long? to it.name } + (null to getString(R.string.category_others))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.section_category)
            .setItems(choices.map { it.second }.toTypedArray()) { _, which ->
                categoryId = choices[which].first
                hasHighlight = false
                hiddenApps = emptySet()
                reload()
            }
            .show()
    }

    /** Loads what the section needs beyond [data], keeping the old content until then. */
    private fun reload() {
        val data = data ?: return
        loading?.cancel()
        loading = lifecycleScope.launch {
            when (section) {
                Section.CATEGORY -> appData = withContext(Dispatchers.IO) { loadApps(data, categoryId) }
                Section.TIME_OF_DAY -> {
                    val period = data.history.getValue(granularity).periods.getOrNull(period)
                    hourly = period?.let { withContext(Dispatchers.IO) { loadHours(data, it) } }
                }
                else -> Unit
            }
            render()
        }
    }

    private fun loadApps(data: Data, categoryId: Long?): AppData {
        val usage = withDatabase { it.getCategoryDao().getAppUsage(categoryId) }
        val totals = usage.groupingBy { it.categoryId }.fold(0L) { sum, day -> sum + day.timeUsed }
        val top = totals.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(MAX_APPS).map { it.key }
        val packages = data.apps.associate { it.appId to it.applicationId }
        val palette = resources.getIntArray(R.array.category_palette)
        val entries = top.mapIndexed { i, id -> Entry(id, label(packages[id].orEmpty()), palette[i % palette.size]) }
        val others = if (totals.size > top.size) listOf(Entry(null, getString(R.string.category_other_apps), outline())) else emptyList()
        val grouped = usage.map { if (it.categoryId in top) it else it.copy(categoryId = null) }
        val today = LocalDate.now()
        return AppData(entries + others, Granularity.values().associateWith {
            if (usage.isEmpty()) CategoryHistory(emptyList(), emptyList())
            else CategoryHistory.of(grouped, it, today, firstDayOfWeek, data.firstDay)
        })
    }

    private fun loadHours(data: Data, period: Period): HourlyUsage {
        val zone = ZoneId.systemDefault()
        val categoryOf = data.apps.associate { it.applicationId to it.categoryId }
        val intervals = withDatabase {
            it.getUsageIntervalDao().getByTimeRange(
                period.start.atStartOfDay(zone).toInstant().toEpochMilli(),
                period.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            )
        }.filter { it.applicationId !in data.hiddenApps }
        return HourlyUsage.of(intervals, period, LocalDate.ofEpochDay(data.firstDay), zone) { categoryOf[it] }
    }

    private fun <T> withDatabase(action: (HistoryDatabase) -> T): T {
        val database = HistoryDatabase.get(this)
        try {
            return action(database)
        } finally {
            database.close()
        }
    }

    private fun label(applicationId: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(applicationId, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        applicationId
    }

    private fun hide(lines: Set<Long>) {
        if (section == Section.CATEGORY) hiddenApps = lines
        else {
            hiddenCategories = lines
            preferences().edit().putStringSet("hiddenLines", lines.map { it.toString() }.toSet()).apply()
        }
        render()
    }

    private fun preferences() = getSharedPreferences("categoryCharts", MODE_PRIVATE)

    private fun outline() = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOutline)

    private fun entries(): List<Entry> =
        if (section == Section.CATEGORY) appData?.entries.orEmpty()
        else data?.categories.orEmpty().map { Entry(it.id, it.name, it.color) } +
            // Others has no row in the database, so its usage is stored under null
            Entry(null, getString(R.string.category_others), outline())

    private fun render() {
        val data = data ?: return
        val isToday = section == Section.TODAY
        val isHours = section == Section.TIME_OF_DAY
        val periods = data.history.getValue(granularity).periods
        val mode = when {
            isToday -> CategoryChartView.Mode.PIE
            isHours -> CategoryChartView.Mode.BARS
            else -> CHARTS[binding.tabs.selectedTabPosition.coerceAtLeast(0)]
        }
        val history = when (section) {
            Section.TODAY -> data.today
            Section.CATEGORY -> appData?.history?.get(granularity)
            Section.TIME_OF_DAY -> hourly?.byHour()
            else -> data.history.getValue(granularity)
        } ?: CategoryHistory(emptyList(), emptyList())
        val index = if (isToday) 0 else if (isHours) hour else period
        val hasData = history.periods.isNotEmpty()

        val entries = entries()
        val shown = if (isToday) entries else entries.filter { it.key !in hiddenLines }
        val series = shown.map { series(mode, history, it) }
        val highlighted = if (hasHighlight) series.firstOrNull { it.id == highlightedId } else null
        val axis = when {
            !hasData -> CategoryChartView.Axis(emptyList())
            isToday -> CategoryChartView.Axis(listOf(""))
            isHours -> CategoryChartView.Axis(hourLabels(), 24, allLabels = true)
            else -> axis(history)
        }
        binding.chart.show(mode, series, axis, index, highlighted, limit(data, mode, series, highlighted))

        val times = when {
            !hasData -> emptyMap()
            index == ALL_HOURS -> history.times.sumUp()
            else -> history.times[index]
        }
        val total = times.values.sum()
        showControls(isToday, isHours, periods.size, hasData)
        binding.category.text = getString(
            R.string.category_choose,
            data.categories.firstOrNull { it.id == categoryId }?.name ?: getString(R.string.category_others)
        )
        binding.empty.visibility = if (total == 0L) View.VISIBLE else View.GONE
        binding.manage.visibility = if (data.categories.isEmpty()) View.VISIBLE else View.GONE
        binding.total.text = if (isToday || periods.isEmpty()) formatTime(total)
            else getString(R.string.category_total, describe(periods[period]), formatTime(total))
        val note = when {
            isToday -> DeviceLimits.load(this).minutes.takeIf { it > 0 }?.let { describeLimit(total, it) }
            isHours && hour != ALL_HOURS -> getString(R.string.category_range, formatHour(hour), formatHour((hour + 1) % 24))
            !isToday && granularity != Granularity.DAY && total > 0 ->
                getString(R.string.category_per_day, formatTime(total / periods[period].days))
            else -> null
        }
        binding.average.visibility = if (note != null) View.VISIBLE else View.GONE
        binding.average.text = note
        val trend = if (isToday || isHours) null else periods.getOrNull(period)?.let { trend(data, it, highlighted) }
        binding.trend.visibility = if (trend != null) View.VISIBLE else View.GONE
        binding.trend.text = trend

        showHeatmap(isHours && granularity != Granularity.DAY, highlighted)
        showRows(entries, history, times, total, isToday)
    }

    /** Describes the change of the selected line, or of everything if none is. */
    private fun trend(data: Data, period: Period, highlighted: CategoryChartView.Series?): String? {
        val history = (if (section == Section.CATEGORY) appData?.history else data.history)?.get(Granularity.DAY) ?: return null
        val trend = Trend.of(history, period, granularity, LocalDate.now()) { highlighted == null || it == highlighted.id }
            ?: return null
        val change = trend.describe(this, granularity)
        val name = highlighted?.let { line -> entries().firstOrNull { it.id == line.id }?.name } ?: return change
        return getString(R.string.category_total, name, change)
    }

    private fun showControls(isToday: Boolean, isHours: Boolean, periodCount: Int, hasData: Boolean) {
        fun visible(condition: Boolean) = if (condition) View.VISIBLE else View.GONE
        binding.tabs.visibility = visible(!isToday && !isHours)
        binding.category.visibility = visible(section == Section.CATEGORY)
        binding.granularity.visibility = visible(section == Section.CATEGORY || isHours)
        binding.allLines.visibility = visible(!isToday && hasData)
        binding.allLines.setText(if (hiddenLines.isEmpty()) R.string.category_hide_all else R.string.category_show_all)
        binding.previous.visibility = visible(!isToday)
        binding.next.visibility = visible(!isToday)
        binding.previous.isEnabled = period > 0
        binding.next.isEnabled = period < periodCount - 1
        binding.previous.alpha = if (binding.previous.isEnabled) 1f else 0.3f
        binding.next.alpha = if (binding.next.isEnabled) 1f else 0.3f
    }

    /** A limit is per category and day, so it only means something next to that category's time. */
    private fun limit(
        data: Data, mode: CategoryChartView.Mode, series: List<CategoryChartView.Series>, highlighted: CategoryChartView.Series?
    ): Float? {
        val id = when {
            section == Section.CATEGORY && mode == CategoryChartView.Mode.BARS -> categoryId
            section.granularity != null && mode == CategoryChartView.Mode.HOURS -> (highlighted ?: series.singleOrNull())?.id
            else -> null
        }
        return id?.let(data.limits::get)?.let { it / 60f }
    }

    private fun showHeatmap(visible: Boolean, highlighted: CategoryChartView.Series?) {
        val hourly = hourly
        binding.heatmap.visibility = if (visible && hourly != null) View.VISIBLE else View.GONE
        if (!visible || hourly == null) return
        val include: (Long?) -> Boolean =
            if (highlighted != null) { id -> id == highlighted.id } else { id -> (id ?: OTHERS) !in hiddenCategories }
        val rows = (0L..6L).map { firstDayOfWeek.plus(it) }.map { day ->
            HeatmapView.Row(
                day.getDisplayName(TextStyle.SHORT, Locale.getDefault()), (0..23).map { hourly.intensity(day, it, include) }
            )
        }
        val color = highlighted?.color ?: MaterialColors.getColor(binding.root, androidx.appcompat.R.attr.colorAccent)
        binding.heatmap.show(rows, hourLabels(), color)
    }

    private fun showRows(entries: List<Entry>, history: CategoryHistory, times: Map<Long?, Long>, total: Long, isToday: Boolean) {
        binding.list.removeAllViews()
        for (entry in entries.sortedByDescending { times[it.id] ?: 0L }) {
            val time = times[entry.id] ?: 0L
            // A line needs its row to be switched on and off even if this period has nothing for it
            if (time == 0L && (isToday || history.times.none { entry.id in it })) continue
            val row = RowCategoryBinding.inflate(layoutInflater, binding.list, true)
            row.swatch.setBackgroundColor(entry.color)
            row.name.text = entry.name
            row.detail.text = getString(
                R.string.category_share, if (total == 0L) 0f else time * 100f / total, formatTime(time)
            )
            val limit = if (isToday) entry.id?.let { data?.limits?.get(it) } else null
            if (limit != null) showLimit(row, entry, time, limit)
            val isShown = isToday || entry.key !in hiddenLines
            if (!isToday) {
                row.shown.visibility = View.VISIBLE
                row.shown.buttonTintList = ColorStateList.valueOf(entry.color)
                row.shown.isChecked = isShown
                row.shown.jumpDrawablesToCurrentState() // the rows are new, not newly checked
                row.shown.contentDescription = getString(R.string.category_show_line, entry.name)
                row.shown.setOnClickListener { hide(if (isShown) hiddenLines + entry.key else hiddenLines - entry.key) }
            }
            val selected = hasHighlight && highlightedId == entry.id && isShown
            row.root.isSelected = selected
            row.name.paint.isFakeBoldText = selected
            row.root.setOnClickListener {
                hasHighlight = !selected
                highlightedId = entry.id
                if (isShown) render() else hide(hiddenLines - entry.key)
            }
        }
    }

    private fun showLimit(row: RowCategoryBinding, entry: Entry, time: Long, limitMinutes: Int) {
        row.limit.visibility = View.VISIBLE
        row.limit.text = describeLimit(time, limitMinutes)
        row.limitProgress.visibility = View.VISIBLE
        row.limitProgress.setIndicatorColor(entry.color)
        row.limitProgress.max = limitMinutes
        row.limitProgress.progress = (time / 60_000).coerceAtMost(limitMinutes.toLong()).toInt()
    }

    private fun describeLimit(time: Long, limitMinutes: Int): String {
        val used = time / 60_000
        val limit = LimitService.formatMinutes(this, limitMinutes.toLong())
        return when {
            used < limitMinutes -> getString(R.string.limit_left, LimitService.formatMinutes(this, limitMinutes - used), limit)
            used == limitMinutes.toLong() -> getString(R.string.limit_reached, limit)
            else -> getString(R.string.limit_over, LimitService.formatMinutes(this, used - limitMinutes), limit)
        }
    }

    private fun series(mode: CategoryChartView.Mode, history: CategoryHistory, entry: Entry): CategoryChartView.Series {
        val isShare = mode == CategoryChartView.Mode.SHARE
        val value: CategoryHistory.(IntRange, Long?) -> Float =
            if (isShare) { range, id -> share(range, id) }
            else { range, id -> perDay(range, id) / 3_600_000f }
        val isLine = isShare || mode == CategoryChartView.Mode.HOURS
        return CategoryChartView.Series(
            entry.id, entry.color, history.periods.indices.map { history.value(it..it, entry.id) },
            // Single days jump around too much to show a trend
            if (isLine && granularity == Granularity.DAY && history.periods.size > 2) history.smoothed(entry.id, value) else null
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

    /** One every six hours, the rest left empty. */
    private fun hourLabels() = (0..23).map { if (it % 6 == 0) formatHour(it) else "" }

    private fun formatHour(hour: Int): String = LocalTime.of(hour, 0)
        .format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h a"))

    private fun describe(period: Period): String = when (granularity) {
        Granularity.DAY -> period.start.format(localized("EEEMMMdyyyy"))
        Granularity.WEEK -> getString(
            R.string.category_range, period.start.format(localized("MMMd")), period.end.format(localized("MMMdyyyy"))
        )
        Granularity.MONTH -> period.start.format(localized("MMMMyyyy"))
    }

    private fun localized(skeleton: String) =
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton))

    private fun formatTime(millis: Long) = formatDuration(this, millis)

    companion object {
        private const val EXTRA_SECTION = "section"
        private const val ALL_HOURS = -1
        /** More would not be told apart in one chart. */
        private const val MAX_APPS = 8
        /** Not used by any stored category or app, as their ids start at 1. */
        private const val OTHERS = 0L
        private val CHARTS = listOf(
            CategoryChartView.Mode.SHARE, CategoryChartView.Mode.HOURS, CategoryChartView.Mode.BARS
        )

        fun intent(context: Context, section: Section): Intent =
            Intent(context, CategoryActivity::class.java).putExtra(EXTRA_SECTION, section.name)
    }
}

internal fun formatDuration(context: Context, millis: Long): String {
    val minutes = millis / 60_000
    return when {
        minutes >= 24 * 60 -> context.getString(R.string.category_days_hours, minutes / 1440, minutes / 60 % 24)
        minutes >= 60 -> context.getString(R.string.category_hours_minutes, minutes / 60, minutes % 60)
        else -> context.getString(R.string.category_minutes_seconds, minutes, millis / 1000 % 60)
    }
}
