// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import godau.fynn.usagedirectplus.persistence.CategoryDay
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** Days that are easier to choose by name than by date. All of them end today. */
enum class RangePreset {
    LAST_7, LAST_30, LAST_90, THIS_YEAR, ALL;

    fun startOf(today: LocalDate, firstDay: LocalDate): LocalDate = when (this) {
        LAST_7 -> today.minusDays(6)
        LAST_30 -> today.minusDays(29)
        LAST_90 -> today.minusDays(89)
        THIS_YEAR -> today.withDayOfYear(1)
        ALL -> firstDay
    }
}

/**
 * Usage from one day to another.
 *
 * @param history In days, weeks or months, whichever makes for a readable chart
 * @param days How many days of the range can have data
 * @param change In time per day, compared with equally many days right before, in percent. Null if there are no such days.
 * @param comparedDays How many days that comparison is about, which today is not part of
 */
data class RangeUsage(
    val history: CategoryHistory, val granularity: Granularity, val days: Int, val change: Int?, val comparedDays: Int
) {
    val times = history.times.sumUp()
    val total = times.values.sum()

    companion object {
        private const val MIN_PER_DAY = 60_000.0

        /** @param usage All there is, so that the days before the range can be looked at too */
        fun of(usage: List<CategoryDay>, start: LocalDate, end: LocalDate, today: LocalDate, firstDayOfWeek: DayOfWeek): RangeUsage {
            val firstDay = usage.minOfOrNull { it.day }?.let(LocalDate::ofEpochDay)
            val from = maxOf(start, firstDay ?: start)
            val to = minOf(end, today)
            val days = (ChronoUnit.DAYS.between(from, to) + 1).toInt()
            val granularity = when {
                days <= 31 -> Granularity.DAY
                days <= 26 * 7 -> Granularity.WEEK
                else -> Granularity.MONTH
            }
            if (firstDay == null || days <= 0) {
                return RangeUsage(CategoryHistory(emptyList(), emptyList()), granularity, 0, null, 0)
            }
            fun within(first: LocalDate, last: LocalDate) = usage.filter { it.day in first.toEpochDay()..last.toEpochDay() }

            // Days without usage at either end still belong to the range
            val padded = within(from, to) + CategoryDay(from.toEpochDay(), null, 0)
            val history = CategoryHistory.of(padded, granularity, to, firstDayOfWeek)

            val lastFinished = minOf(to, today.minusDays(1))
            val compared = (ChronoUnit.DAYS.between(from, lastFinished) + 1).toInt()
            // The first day is left out, as recording rarely starts at midnight
            val change = if (compared <= 0 || from.minusDays(compared.toLong()) <= firstDay) null else {
                fun perDay(first: LocalDate, last: LocalDate) = within(first, last).sumOf { it.timeUsed }.toDouble() / compared
                val before = perDay(from.minusDays(compared.toLong()), from.minusDays(1))
                if (before < MIN_PER_DAY) null else ((perDay(from, lastFinished) / before - 1) * 100).roundToInt()
            }
            return RangeUsage(history, granularity, days, change, compared)
        }
    }
}
