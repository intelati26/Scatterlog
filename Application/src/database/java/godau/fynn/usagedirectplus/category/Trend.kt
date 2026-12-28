// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.Context
import godau.fynn.usagedirectplus.R
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * How the time per day changed from one period to the one before.
 *
 * @param percent Negative for less time than before
 * @param partial Whether the period is not over, so that only its finished days were compared
 */
data class Trend(val percent: Int, val partial: Boolean) {

    fun describe(context: Context, granularity: Granularity): String {
        val before = context.getString(when (granularity) {
            Granularity.DAY -> R.string.trend_before_day
            Granularity.WEEK -> if (partial) R.string.trend_before_week_partial else R.string.trend_before_week
            Granularity.MONTH -> if (partial) R.string.trend_before_month_partial else R.string.trend_before_month
        })
        return when {
            percent < 0 -> context.getString(R.string.trend_less, -percent, before)
            percent > 0 -> context.getString(R.string.trend_more, percent, before)
            else -> context.getString(R.string.trend_same, before)
        }
    }

    companion object {
        /** Percentages of next to nothing are large and say little. */
        private const val MIN_PER_DAY = 60_000.0

        /**
         * Compares a day with the same weekday a week earlier, and a week or month with the previous one.
         * An unfinished period is compared with equally many days from the start of the previous one.
         *
         * @param daily The history by [Granularity.DAY]
         * @return null if there is nothing meaningful to compare
         */
        fun of(
            daily: CategoryHistory, period: Period, granularity: Granularity, today: LocalDate, include: (Long?) -> Boolean = { true }
        ): Trend? {
            val firstDay = daily.periods.firstOrNull()?.start ?: return null
            val end = minOf(period.end, today.minusDays(1))
            if (end < period.start) return null

            val previousStart =
                if (granularity == Granularity.MONTH) period.start.minusMonths(1) else period.start.minusWeeks(1)
            // The first day is left out too, as recording rarely starts at midnight
            if (previousStart <= firstDay) return null
            val partial = end < period.end
            val previousEnd = when {
                granularity == Granularity.DAY -> previousStart
                partial -> minOf(previousStart.plusDays(ChronoUnit.DAYS.between(period.start, end)), period.start.minusDays(1))
                else -> period.start.minusDays(1)
            }

            fun perDay(from: LocalDate, to: LocalDate): Double {
                val first = ChronoUnit.DAYS.between(firstDay, from).toInt()
                val last = ChronoUnit.DAYS.between(firstDay, to).toInt()
                val sum = (first..last).sumOf { day ->
                    daily.times.getOrNull(day).orEmpty().entries.sumOf { if (include(it.key)) it.value else 0L }
                }
                return sum.toDouble() / (last - first + 1)
            }
            val before = perDay(previousStart, previousEnd)
            if (before < MIN_PER_DAY) return null
            return Trend(((perDay(period.start, end) / before - 1) * 100).roundToInt(), partial)
        }
    }
}
