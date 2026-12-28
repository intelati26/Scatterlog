// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.battery

import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.ActivityBatteryHistoryBinding
import godau.fynn.usagedirectplus.limit.LimitService
import godau.fynn.usagedirectplus.persistence.BatteryReading
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** Charge and temperature of the battery over a day or seven days. */
class BatteryHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBatteryHistoryBinding
    private val zone = ZoneId.systemDefault()
    private var end = LocalDate.now()
    private val days get() = if (binding.range.checkedButtonId == R.id.week) 7L else 1L
    private var readings: List<BatteryReading> = emptyList()
    private var loading: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBatteryHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.range.addOnButtonCheckedListener { _, _, checked -> if (checked) load() }
        binding.previous.setOnClickListener {
            end = end.minusDays(days)
            load()
        }
        binding.next.setOnClickListener {
            end = minOf(end.plusDays(days), LocalDate.now())
            load()
        }
        binding.record.isChecked = BatteryLog.isEnabled(this)
        binding.record.setOnCheckedChangeListener { _, checked -> BatteryLog.setEnabled(this, checked) }
        binding.level.onSelected = ::select
        binding.temperature.onSelected = ::select
    }

    override fun onStart() {
        super.onStart()
        load()
    }

    private fun startOf(day: LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun load() {
        val (from, until) = startOf(end.minusDays(days - 1)) to startOf(end.plusDays(1))
        loading?.cancel()
        loading = lifecycleScope.launch {
            val (loaded, first) = withContext(Dispatchers.IO) {
                BatteryLog.record(applicationContext)
                val database = HistoryDatabase.get(this@BatteryHistoryActivity)
                try {
                    database.getBatteryDao().run { get(from, until) to getStart() }
                } finally {
                    database.close()
                }
            }
            readings = loaded
            binding.previous.isEnabled = first != null && first < from
            binding.next.isEnabled = end < LocalDate.now()
            render(from, until)
        }
    }

    private fun render(from: Long, until: Long) {
        val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or
            if (days == 1L) DateUtils.FORMAT_SHOW_WEEKDAY else 0
        binding.period.text = DateUtils.formatDateRange(this, from, until - 1, flags)

        val times = if (days == 1L) listOf(0L, 6L, 12L, 18L).map {
            val time = end.atTime(it.toInt(), 0).atZone(zone)
            time.toInstant().toEpochMilli() to time.format(
                java.time.format.DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(
                    Locale.getDefault(), if (DateFormat.is24HourFormat(this)) "Hm" else "ha"
                ))
            )
        } else (0 until days).map {
            val day = end.minusDays(days - 1 - it)
            day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli() to day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
        }
        binding.level.show(
            readings.map { BatteryChartView.Point(it.timestamp, it.level.toFloat(), it.plugged) },
            BatteryChartView.Axis(from, until, times, listOf(0f, 25f, 50f, 75f, 100f))
        ) { getString(R.string.battery_percent, it.toInt()) }

        val temperatures = readings.mapNotNull { reading ->
            reading.temperature?.let { BatteryChartView.Point(reading.timestamp, toUnit(it / 10f), reading.plugged) }
        }
        if (temperatures.isNotEmpty()) binding.temperature.show(
            temperatures, BatteryChartView.Axis(from, until, times, scale(temperatures.map { it.value }))
        ) { getString(R.string.battery_degrees, it.roundToInt().toString()) }

        val summary = BatterySummary.of(readings)
        binding.levelText.text = listOfNotNull(
            getString(R.string.battery_used, summary.used),
            getString(R.string.battery_charged, summary.charged).takeIf { summary.charged > 0 },
            getString(R.string.battery_plugged, LimitService.formatMinutes(this, summary.pluggedMillis / 60_000))
                .takeIf { summary.pluggedMillis >= 60_000 }
        ).joinToString(SEPARATOR)
        binding.temperatureText.text = summary.temperature?.let { (low, average, high) ->
            getString(R.string.battery_temperature_summary, degrees(low), degrees(high), degrees(average))
        }
        binding.level.contentDescription = binding.levelText.text
        binding.temperature.contentDescription = binding.temperatureText.text

        fun View.showIf(visible: Boolean) { visibility = if (visible) View.VISIBLE else View.GONE }
        binding.charts.showIf(readings.isNotEmpty())
        binding.temperatureCharts.showIf(temperatures.isNotEmpty())
        binding.empty.showIf(readings.isEmpty())
        // The newest one, which today is how the battery is doing now
        readings.lastOrNull()?.let { describe(it) }
    }

    private fun select(time: Long) {
        val reading = readings.firstOrNull { it.timestamp == time } ?: return
        binding.level.mark(time)
        binding.temperature.mark(time)
        describe(reading)
    }

    private fun describe(reading: BatteryReading) {
        val flags = DateUtils.FORMAT_SHOW_TIME or
            if (days == 1L) 0 else DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
        binding.selected.text = listOfNotNull(
            DateUtils.formatDateTime(this, reading.timestamp, flags),
            getString(R.string.battery_percent, reading.level),
            reading.temperature?.let { degrees(it / 10f) },
            getString(R.string.battery_is_plugged).takeIf { reading.plugged }
        ).joinToString(SEPARATOR)
    }

    private val isFahrenheit = usesFahrenheit(Locale.getDefault())

    private fun toUnit(celsius: Float) = if (isFahrenheit) celsius * 1.8f + 32 else celsius

    private fun degrees(celsius: Float) = getString(
        if (isFahrenheit) R.string.battery_fahrenheit else R.string.battery_celsius, toUnit(celsius)
    )

    companion object {
        private const val SEPARATOR = " · "

        private val FAHRENHEIT_COUNTRIES = setOf("US", "PR", "GU", "VI", "AS", "MP", "BS", "BZ", "KY", "PW", "FM", "MH", "LR")

        /** Since Android 14, the unit can be chosen in the settings, which then adds it to the locale. */
        internal fun usesFahrenheit(locale: Locale) = when (locale.getUnicodeLocaleType("mu")) {
            "fahrenhe" -> true
            "celsius", "kelvin" -> false
            else -> locale.country in FAHRENHEIT_COUNTRIES
        }

        /** Round values around all of [values], not so close that small changes look dramatic. */
        internal fun scale(values: List<Float>): List<Float> {
            var step = 5
            while (values.max() - values.min() > 5 * step) step *= 2
            val low = floor(values.min() / step).toInt()
            val high = max(ceil(values.max() / step).toInt(), low + 2)
            return (low..high).map { (it * step).toFloat() }
        }
    }
}
