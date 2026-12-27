// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.persistence.CategoryDay
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.YearMonth

class CategoryHistoryTest {

    private fun day(date: String, category: Long?, time: Long) =
        CategoryDay(LocalDate.parse(date).toEpochDay(), category, time)

    @Test
    fun `months are summed and gaps kept`() {
        val history = CategoryHistory.monthly(
            listOf(day("2026-10-01", 1, 10), day("2026-10-31", 1, 20), day("2026-10-31", null, 10), day("2026-12-01", 2, 5))
        )
        assertThat(history.periods).containsExactly(YearMonth.of(2026, 10), YearMonth.of(2026, 11), YearMonth.of(2026, 12)).inOrder()
        assertThat(history.share(0, 1)).isEqualTo(0.75f)
        assertThat(history.share(1, 1)).isEqualTo(0f)
        assertThat(history.total(2)).isEqualTo(5)
    }

    @Test
    fun `no data gives no months`() {
        assertThat(CategoryHistory.monthly(emptyList()).periods).isEmpty()
    }

    @Test
    fun `grid stays readable`() {
        assertThat(CategoryChartView.niceTick(0.16f, 0.05f)).isEqualTo(0.05f)
        assertThat(CategoryChartView.niceTick(55f, 1f)).isEqualTo(10f)
        assertThat(CategoryChartView.niceTick(0f, 1f)).isEqualTo(1f)
    }
}
