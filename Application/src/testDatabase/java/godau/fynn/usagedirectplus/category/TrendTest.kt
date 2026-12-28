// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.persistence.CategoryDay
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate

class TrendTest {

    private val hour = 3_600_000L

    /** Usage of category 1 in hours for every day from [first] to [today]. */
    private fun trend(
        granularity: Granularity, first: String, today: String, back: Int = 0, include: (Long?) -> Boolean = { true },
        hours: (LocalDate) -> Long
    ): Trend? {
        val now = LocalDate.parse(today)
        val days = generateSequence(LocalDate.parse(first)) { it.plusDays(1) }.takeWhile { it <= now }
            .map { CategoryDay(it.toEpochDay(), 1, hours(it) * hour) }.toList()
        fun history(by: Granularity) = CategoryHistory.of(days, by, now, DayOfWeek.MONDAY)
        val periods = history(granularity).periods
        return Trend.of(history(Granularity.DAY), periods[periods.lastIndex - back], granularity, now, include)
    }

    @Test
    fun `finished week is compared with the whole week before`() {
        // Monday the 14th to Sunday the 20th against the week from the 7th
        val trend = trend(Granularity.WEEK, "2026-12-01", "2026-12-23", back = 1) { if (it.dayOfMonth >= 14) 3 else 4 }
        assertThat(trend).isEqualTo(Trend(-25, false))
    }

    @Test
    fun `unfinished week leaves out today and the days that are still to come`() {
        // Wednesday, with a heavy weekend before that must not count
        val trend = trend(Granularity.WEEK, "2026-12-01", "2026-12-23") {
            when {
                it.dayOfMonth == 23 -> 20
                it.dayOfMonth >= 21 -> 3
                it.dayOfWeek >= DayOfWeek.WEDNESDAY -> 10
                else -> 2
            }
        }
        assertThat(trend).isEqualTo(Trend(50, true))
    }

    @Test
    fun `months of different length are compared by day`() {
        assertThat(trend(Granularity.MONTH, "2026-01-01", "2026-04-10", back = 1) { 2 }).isEqualTo(Trend(0, false))
        // The 30th of March is compared with all of February
        assertThat(trend(Granularity.MONTH, "2026-01-01", "2026-03-31") { if (it.monthValue == 3) 4 else 2 })
            .isEqualTo(Trend(100, true))
    }

    @Test
    fun `day is compared with the same weekday`() {
        val trend = trend(Granularity.DAY, "2026-12-01", "2026-12-23", back = 1) {
            when (it.dayOfMonth) { 22 -> 1L; 15 -> 2L; else -> 9L }
        }
        assertThat(trend).isEqualTo(Trend(-50, false))
    }

    @Test
    fun `nothing is compared without enough data`() {
        // Today has only begun, and so has a week on its first day
        assertThat(trend(Granularity.DAY, "2026-12-01", "2026-12-23") { 1 }).isNull()
        assertThat(trend(Granularity.WEEK, "2026-12-01", "2026-12-21") { 1 }).isNull()
        // The week before is only partly recorded
        assertThat(trend(Granularity.WEEK, "2026-12-09", "2026-12-23", back = 1) { 1 }).isNull()
        // Nothing to compare with
        assertThat(trend(Granularity.WEEK, "2026-12-01", "2026-12-23", back = 1) { if (it.dayOfMonth < 14) 0 else 1 }).isNull()
        assertThat(trend(Granularity.WEEK, "2026-12-01", "2026-12-23", back = 1, include = { it == 2L }) { 1 }).isNull()
        assertThat(Trend.of(CategoryHistory(emptyList(), emptyList()),
            Period(LocalDate.MIN, LocalDate.MAX, 1, false), Granularity.WEEK, LocalDate.now())).isNull()
    }
}
