// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import godau.fynn.usagedirectplus.persistence.CategoryDay
import java.time.LocalDate
import java.time.YearMonth

/** Time per category for a run of consecutive periods. A null category is "Others". */
data class CategoryHistory<P>(val periods: List<P>, val times: List<Map<Long?, Long>>) {

    fun total(index: Int): Long = times[index].values.sum()

    fun share(index: Int, categoryId: Long?): Float {
        val total = total(index)
        return if (total == 0L) 0f else (times[index][categoryId] ?: 0L).toFloat() / total
    }

    companion object {
        /** Months without any usage are kept, so that gaps in the data look like gaps. */
        fun monthly(days: List<CategoryDay>): CategoryHistory<YearMonth> {
            if (days.isEmpty()) return CategoryHistory(emptyList(), emptyList())
            val byMonth = days.groupBy { YearMonth.from(LocalDate.ofEpochDay(it.day)) }
            val last = byMonth.keys.max()
            val months = generateSequence(byMonth.keys.min()) { it.plusMonths(1) }
                .takeWhile { it <= last }.toList()
            return CategoryHistory(months, months.map { sum(byMonth[it].orEmpty()) })
        }

        fun singleDay(date: LocalDate, days: List<CategoryDay>) =
            CategoryHistory(listOf(date), listOf(sum(days.filter { it.day == date.toEpochDay() })))

        private fun sum(days: List<CategoryDay>): Map<Long?, Long> =
            days.groupingBy { it.categoryId }.fold(0L) { total, day -> total + day.timeUsed }
    }
}
