// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.util.Pair
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointBackward
import com.google.android.material.datepicker.MaterialDatePicker
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityRangeBinding
import godau.fynn.usagedirectplus.databinding.RowAppCategoryBinding
import godau.fynn.usagedirectplus.databinding.RowCategoryBinding
import godau.fynn.usagedirectplus.persistence.CategorizedApp
import godau.fynn.usagedirectplus.persistence.CategoryDay
import godau.fynn.usagedirectplus.persistence.EventLogRunnable
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Usage between any two dates: in total, by category and by app. */
class RangeActivity : AppCompatActivity() {

    private class App(val id: String, val name: String, val icon: Drawable, val categoryId: Long?, val time: Long)
    private class Data(val categories: List<StoredCategory>, val usage: List<CategoryDay>, val firstDay: LocalDate)

    private lateinit var binding: ActivityRangeBinding
    private val firstDayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek
    private var data: Data? = null
    private var apps: List<App> = emptyList()
    private var loading: Job? = null

    /** Either a preset, which moves along with the days, or fixed dates. */
    private var preset: RangePreset? = RangePreset.LAST_30
    private var start = LocalDate.now()
    private var end = LocalDate.now()

    private var hasSelection = false
    private var selectedId: Long? = null
    private var showsAllApps = false
    private var bar = NO_BAR

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRangeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val preferences = getSharedPreferences("categoryCharts", MODE_PRIVATE)
        preset = RangePreset.values().firstOrNull { it.name == preferences.getString("range", RangePreset.LAST_30.name) }
        if (preset == null) {
            start = LocalDate.ofEpochDay(preferences.getLong("rangeStart", start.toEpochDay()))
            end = LocalDate.ofEpochDay(preferences.getLong("rangeEnd", end.toEpochDay()))
        }
        val names = mapOf(
            RangePreset.LAST_7 to R.string.range_7, RangePreset.LAST_30 to R.string.range_30,
            RangePreset.LAST_90 to R.string.range_90, RangePreset.THIS_YEAR to R.string.range_year, RangePreset.ALL to R.string.range_all
        )
        for (preset in RangePreset.values()) binding.presets.addView(
            Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
                setText(names.getValue(preset))
                tag = preset
                isCheckable = true
                setOnClickListener { choose(preset, start, end) }
            }
        )
        binding.dates.setOnClickListener { pickDates() }
        binding.chart.onPeriodSelected = {
            bar = if (bar == it) NO_BAR else it
            render()
        }
        binding.moreApps.setOnClickListener {
            showsAllApps = true
            render()
        }
        // Still open from before Android closed the app
        @Suppress("UNCHECKED_CAST")
        (supportFragmentManager.findFragmentByTag(PICKER) as? MaterialDatePicker<Pair<Long, Long>>)?.let(::listenTo)
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            data = withContext(Dispatchers.IO) {
                if (UsageStatsManagerWrapper.isPermissionGranted(this@RangeActivity)) EventLogRunnable(applicationContext).run()
                withDatabase { database ->
                    val dao = database.getCategoryDao()
                    val usage = dao.getUsage(Long.MIN_VALUE, LocalDate.now().toEpochDay())
                    val firstDay = usage.minOfOrNull { it.day }?.let(LocalDate::ofEpochDay) ?: LocalDate.now()
                    Data(dao.getCategories(), usage, firstDay)
                }
            }
            load()
        }
    }

    internal fun choose(preset: RangePreset?, start: LocalDate, end: LocalDate) {
        this.preset = preset
        this.start = start
        this.end = end
        getSharedPreferences("categoryCharts", MODE_PRIVATE).edit().putString("range", preset?.name.orEmpty())
            .putLong("rangeStart", start.toEpochDay()).putLong("rangeEnd", end.toEpochDay()).apply()
        load()
    }

    private fun pickDates() {
        val data = data ?: return
        fun millis(day: LocalDate) = TimeUnit.DAYS.toMillis(day.toEpochDay()) // the picker counts in UTC
        val (first, today) = millis(data.firstDay) to millis(LocalDate.now())
        val picker = MaterialDatePicker.Builder.dateRangePicker()
            .setTitleText(R.string.range_choose)
            .setSelection(Pair(millis(maxOf(start, data.firstDay)), millis(end)))
            .setCalendarConstraints(
                CalendarConstraints.Builder().setStart(first).setEnd(today).setOpenAt(millis(end))
                    .setValidator(DateValidatorPointBackward.before(today)).build()
            ).build()
        listenTo(picker)
        picker.show(supportFragmentManager, PICKER)
    }

    private fun listenTo(picker: MaterialDatePicker<Pair<Long, Long>>) {
        picker.addOnPositiveButtonClickListener {
            fun day(millis: Long) = LocalDate.ofEpochDay(TimeUnit.MILLISECONDS.toDays(millis))
            choose(null, day(it.first), day(it.second))
        }
    }

    private fun load() {
        val data = data ?: return
        val today = LocalDate.now()
        preset?.let {
            start = it.startOf(today, data.firstDay)
            end = today
        }
        hasSelection = false
        showsAllApps = false
        bar = NO_BAR
        loading?.cancel()
        loading = lifecycleScope.launch {
            apps = withContext(Dispatchers.IO) {
                withDatabase { it.getCategoryDao().getAppsBetween(start.toEpochDay(), end.toEpochDay()) }.map(::describe)
            }
            render()
        }
    }

    private fun describe(app: CategorizedApp): App {
        val (name, icon) = try {
            val info = packageManager.getApplicationInfo(app.applicationId, 0)
            packageManager.getApplicationLabel(info).toString() to packageManager.getApplicationIcon(info)
        } catch (e: PackageManager.NameNotFoundException) {
            app.applicationId to packageManager.defaultActivityIcon
        }
        return App(app.applicationId, name, icon, app.categoryId, app.timeUsed)
    }

    private fun <T> withDatabase(action: (HistoryDatabase) -> T): T {
        val database = HistoryDatabase.get(this)
        try {
            return action(database)
        } finally {
            database.close()
        }
    }

    private fun render() {
        val data = data ?: return
        val usage = RangeUsage.of(data.usage, start, end, LocalDate.now(), firstDayOfWeek)
        for (i in 0 until binding.presets.childCount) (binding.presets.getChildAt(i) as Chip).run { isChecked = tag == preset }
        binding.dates.text = format(start, end)
        binding.total.text = formatDuration(this, usage.total)
        fun show(view: View, visible: Boolean) { view.visibility = if (visible) View.VISIBLE else View.GONE }
        val hasUsage = usage.total > 0
        binding.average.text = if (hasUsage) resources.getQuantityString(
            R.plurals.range_average, usage.days, formatDuration(this, usage.total / usage.days), usage.days
        ) else ""
        binding.change.text = usage.change?.let {
            val text = if (usage.comparedDays < usage.days) R.plurals.range_before_partial else R.plurals.range_before
            val before = resources.getQuantityString(text, usage.comparedDays, usage.comparedDays)
            when {
                it < 0 -> getString(R.string.trend_less, -it, before)
                it > 0 -> getString(R.string.trend_more, it, before)
                else -> getString(R.string.trend_same, before)
            }
        }
        show(binding.average, hasUsage)
        show(binding.change, hasUsage && usage.change != null)
        show(binding.empty, !hasUsage)
        show(binding.chart, hasUsage)
        show(binding.appsTitle, hasUsage)

        val outline = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOutline)
        val entries = data.categories.map { Triple(it.id as Long?, it.name, it.color) } +
            Triple(null, getString(R.string.category_others), outline)
        val periods = usage.history.periods
        val series = entries.map { (id, _, color) ->
            CategoryChartView.Series(id, color, periods.indices.map { usage.history.perDay(it, id) / 3_600_000f })
        }
        val labels = periods.map {
            it.start.format(localized(if (usage.granularity != Granularity.MONTH) "MMMd" else if (it.start.monthValue == 1) "MMMyy" else "MMM"))
        }
        binding.chart.show(
            CategoryChartView.Mode.BARS, series, CategoryChartView.Axis(labels, minOf(labels.size, 31), end >= LocalDate.now()), bar,
            if (hasSelection) series.firstOrNull { it.id == selectedId } else null
        )
        val period = periods.getOrNull(bar)
        show(binding.bar, hasUsage)
        binding.bar.text = if (period != null) getString(
            R.string.category_total, format(maxOf(period.start, start), minOf(period.end, end)), formatDuration(this, usage.history.total(bar))
        ) else getString(when (usage.granularity) {
            Granularity.DAY -> R.string.range_bars_day
            Granularity.WEEK -> R.string.range_bars_week
            Granularity.MONTH -> R.string.range_bars_month
        })

        binding.categories.removeAllViews()
        for ((id, name, color) in entries.sortedByDescending { usage.times[it.first] ?: 0L }) {
            val time = usage.times[id] ?: 0L
            if (time == 0L) continue
            val selected = hasSelection && selectedId == id
            RowCategoryBinding.inflate(layoutInflater, binding.categories, true).apply {
                swatch.setBackgroundColor(color)
                this.name.text = name
                this.name.paint.isFakeBoldText = selected
                detail.text = share(time, usage.total)
                root.isSelected = selected
                root.setOnClickListener {
                    hasSelection = !selected
                    selectedId = id
                    showsAllApps = false
                    render()
                }
            }
        }
        showApps(usage.total, entries.firstOrNull { it.first == selectedId }?.second)
    }

    private fun showApps(total: Long, categoryName: String?) {
        val matching = if (hasSelection) apps.filter { it.categoryId == selectedId } else apps
        val shown = if (showsAllApps) matching else matching.take(FEW_APPS)
        binding.appsTitle.text = if (hasSelection && categoryName != null) getString(R.string.range_apps_in, categoryName)
            else getString(R.string.section_apps)
        binding.apps.removeAllViews()
        for (app in shown) RowAppCategoryBinding.inflate(layoutInflater, binding.apps, true).apply {
            selected.visibility = View.GONE
            root.background = null
            icon.setImageDrawable(app.icon)
            name.text = app.name
            category.text = share(app.time, total)
        }
        binding.moreApps.visibility = if (matching.size > shown.size) View.VISIBLE else View.GONE
        binding.moreApps.text = getString(R.string.range_more_apps, matching.size)
    }

    private fun share(time: Long, total: Long) =
        getString(R.string.category_share, if (total == 0L) 0f else time * 100f / total, formatDuration(this, time))

    private fun format(from: LocalDate, to: LocalDate): String {
        val last = to.format(localized("MMMdyyyy"))
        if (from == to) return last
        return getString(R.string.category_range, from.format(localized(if (from.year == to.year) "MMMd" else "MMMdyyyy")), last)
    }

    private fun localized(skeleton: String) =
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton))

    private companion object {
        const val NO_BAR = -1
        const val FEW_APPS = 15
        const val PICKER = "dates"
    }
}
