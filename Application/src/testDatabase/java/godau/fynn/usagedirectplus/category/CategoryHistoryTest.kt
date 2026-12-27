// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.persistence.CategoryDay
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate

class CategoryHistoryTest {

    private fun day(date: String, category: Long?, time: Long) =
        CategoryDay(LocalDate.parse(date).toEpochDay(), category, time)

    private fun history(granularity: Granularity, today: String, vararg days: CategoryDay) =
        CategoryHistory.of(days.toList(), granularity, LocalDate.parse(today), DayOfWeek.SUNDAY)

    @Test
    fun `months are summed and gaps kept`() {
        val history = history(
            Granularity.MONTH, "2026-12-01",
            day("2026-10-01", 1, 10), day("2026-10-31", 1, 20), day("2026-10-31", null, 10), day("2026-12-01", 2, 5)
        )
        assertThat(history.periods.map { it.start.monthValue }).containsExactly(10, 11, 12).inOrder()
        assertThat(history.share(0, 1)).isEqualTo(0.75f)
        assertThat(history.share(1, 1)).isEqualTo(0f)
        assertThat(history.total(2)).isEqualTo(5)
    }

    @Test
    fun `weeks average only over days that can have data`() {
        // Friday to the Monday after next, with weeks starting on Sunday
        val history = history(
            Granularity.WEEK, "2026-12-21", day("2026-12-11", 1, 20), day("2026-12-14", 1, 70), day("2026-12-21", 1, 10)
        )
        assertThat(history.periods.map { it.start.toString() }).containsExactly("2026-12-06", "2026-12-13", "2026-12-20").inOrder()
        assertThat(history.periods.map { it.days }).containsExactly(2, 7, 2).inOrder()
        assertThat(history.periods.map { it.complete }).containsExactly(true, true, false).inOrder()
        assertThat((0..2).map { history.perDay(it, 1) }).containsExactly(10f, 10f, 5f).inOrder()
    }

    @Test
    fun `smoothing covers seven days and leaves today out`() {
        val days = (1..9).map { day("2026-12-0$it", 1, it * 10L) }.toTypedArray()
        val smoothed = history(Granularity.DAY, "2026-12-09", *days).smoothed(1) { range, id -> perDay(range, id) }
        assertThat(smoothed.first()).isEqualTo(10f)
        assertThat(smoothed[7]).isEqualTo(50f) // the 2nd to the 8th
        assertThat(smoothed.last()).isNull()
    }

    @Test
    fun `no data gives no periods`() {
        for (granularity in Granularity.values()) assertThat(history(granularity, "2026-12-01").periods).isEmpty()
    }

    @Test
    fun `time axis uses round steps`() {
        assertThat(CategoryChartView.timeLabel(CategoryChartView.timeTick(0.4f))).isEqualTo("5m")
        assertThat(CategoryChartView.timeLabel(CategoryChartView.timeTick(2.4f))).isEqualTo("30m")
        assertThat(CategoryChartView.timeLabel(CategoryChartView.timeTick(5f))).isEqualTo("1h")
        assertThat(CategoryChartView.timeLabel(1.5f)).isEqualTo("1h30")
    }

    @Test
    fun `grid stays readable`() {
        assertThat(CategoryChartView.niceTick(0.16f, 0.05f)).isEqualTo(0.05f)
        assertThat(CategoryChartView.niceTick(55f, 1f)).isEqualTo(10f)
        assertThat(CategoryChartView.niceTick(0f, 1f)).isEqualTo(1f)
    }
}
