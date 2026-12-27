// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import godau.fynn.usagedirectplus.persistence.CategoryDay
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

enum class Granularity { DAY, WEEK, MONTH }

/**
 * @param days How many days of the period can have data, which is less than its length at both ends of the history
 * @param complete Whether the period is over
 */
data class Period(val start: LocalDate, val end: LocalDate, val days: Int, val complete: Boolean)

/** Time per category for a run of consecutive periods. A null category is "Others". */
data class CategoryHistory(val periods: List<Period>, val times: List<Map<Long?, Long>>) {

    fun total(index: Int): Long = times[index].values.sum()

    fun share(index: Int, categoryId: Long?): Float = share(index..index, categoryId)

    /** Average time per day, so that periods of different length can be compared. */
    fun perDay(index: Int, categoryId: Long?): Float = perDay(index..index, categoryId)

    /**
     * [value] over the last [WINDOW] periods up to each one. Unfinished periods have none, as they
     * would pull the average down.
     */
    fun smoothed(categoryId: Long?, value: CategoryHistory.(IntRange, Long?) -> Float): List<Float?> =
        periods.indices.map { i ->
            if (periods[i].complete) value(maxOf(0, i - WINDOW + 1)..i, categoryId) else null
        }

    fun share(range: IntRange, categoryId: Long?): Float {
        val total = range.sumOf { total(it) }
        return if (total == 0L) 0f else sum(range, categoryId).toFloat() / total
    }

    fun perDay(range: IntRange, categoryId: Long?): Float =
        sum(range, categoryId).toFloat() / range.sumOf { periods[it].days }

    private fun sum(range: IntRange, categoryId: Long?) = range.sumOf { times[it][categoryId] ?: 0L }

    companion object {
        const val WINDOW = 7

        /** Periods without any usage are kept, so that gaps in the data look like gaps. */
        fun of(
            days: List<CategoryDay>, granularity: Granularity, today: LocalDate, firstDayOfWeek: DayOfWeek,
            /** To keep the same periods when [days] is only a part of the data */
            firstDay: Long = days.minOfOrNull { it.day } ?: 0
        ): CategoryHistory {
            if (days.isEmpty()) return CategoryHistory(emptyList(), emptyList())
            fun startOf(date: LocalDate) = when (granularity) {
                Granularity.DAY -> date
                Granularity.WEEK -> date.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
                Granularity.MONTH -> date.withDayOfMonth(1)
            }
            fun next(start: LocalDate) = when (granularity) {
                Granularity.DAY -> start.plusDays(1)
                Granularity.WEEK -> start.plusWeeks(1)
                Granularity.MONTH -> start.plusMonths(1)
            }
            val byStart = days.groupBy { startOf(LocalDate.ofEpochDay(it.day)) }
            val first = LocalDate.ofEpochDay(firstDay)
            val last = maxOf(today, LocalDate.ofEpochDay(days.maxOf { it.day }))

            val periods = generateSequence(startOf(first)) { next(it) }.takeWhile { it <= last }.map { start ->
                val end = next(start).minusDays(1)
                val covered = ChronoUnit.DAYS.between(maxOf(start, first), minOf(end, last)) + 1
                Period(start, end, covered.toInt(), end < today)
            }.toList()
            return CategoryHistory(periods, periods.map { sum(byStart[it.start].orEmpty()) })
        }

        fun singleDay(date: LocalDate, days: List<CategoryDay>) = CategoryHistory(
            listOf(Period(date, date, 1, false)), listOf(sum(days.filter { it.day == date.toEpochDay() }))
        )

        private fun sum(days: List<CategoryDay>): Map<Long?, Long> =
            days.groupingBy { it.categoryId }.fold(0L) { total, day -> total + day.timeUsed }
    }
}
