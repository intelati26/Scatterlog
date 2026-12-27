// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.persistence.UsageInterval
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class HourlyUsageTest {

    private val zone = ZoneId.of("America/New_York")
    private val minute = 60_000L

    private fun interval(from: String, to: String, app: String = "a") = UsageInterval(
        LocalDateTime.parse(from).atZone(zone).toInstant().toEpochMilli(),
        LocalDateTime.parse(to).atZone(zone).toInstant().toEpochMilli(), app
    )

    private fun usage(period: Period, vararg intervals: UsageInterval) =
        HourlyUsage.of(intervals.toList(), period, LocalDate.parse("2026-01-01"), zone) { if (it == "a") 1 else null }

    // Sunday to Saturday
    private val week = Period(LocalDate.parse("2026-12-20"), LocalDate.parse("2026-12-26"), 7, true)

    @Test
    fun `sessions are split at full hours and at the end of the period`() {
        val hours = usage(
            week, interval("2026-12-21T09:50", "2026-12-21T11:10"), interval("2026-12-22T10:00", "2026-12-22T10:05", "b"),
            interval("2026-12-26T23:30", "2026-12-27T00:30")
        ).byHour()
        assertThat(hours.times[9]).containsExactly(1L, 10 * minute)
        assertThat(hours.times[10]).containsExactly(1L, 60 * minute, null, 5 * minute)
        assertThat(hours.times[11]).containsExactly(1L, 10 * minute)
        assertThat(hours.times[23]).containsExactly(1L, 30 * minute)
        assertThat(hours.times[0]).isEmpty()
        assertThat(hours.perDay(10, 1)).isEqualTo(60f * minute / 7)
    }

    @Test
    fun `weekdays are averaged over how often they occurred`() {
        // The first ten days of December 2026, which have two Tuesdays and one Friday
        val month = Period(LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-31"), 10, false)
        val usage = usage(month, interval("2026-12-01T08:00", "2026-12-01T08:30"), interval("2026-12-04T08:00", "2026-12-04T08:30"))
        assertThat(usage.intensity(DayOfWeek.TUESDAY, 8) { true }).isEqualTo(0.25f)
        assertThat(usage.intensity(DayOfWeek.FRIDAY, 8) { true }).isEqualTo(0.5f)
        assertThat(usage.intensity(DayOfWeek.FRIDAY, 8) { it == null }).isEqualTo(0f)
        val today = Period(LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-07"), 1, false)
        assertThat(usage(today).intensity(DayOfWeek.FRIDAY, 8) { true }).isNull()
    }

    @Test
    fun `skipped hour when clocks change has no usage`() {
        val day = Period(LocalDate.parse("2026-03-08"), LocalDate.parse("2026-03-08"), 1, true)
        val hours = usage(day, interval("2026-03-08T01:30", "2026-03-08T03:30")).byHour()
        assertThat(hours.times[1]).containsExactly(1L, 30 * minute)
        assertThat(hours.times[2]).isEmpty()
        assertThat(hours.times[3]).containsExactly(1L, 30 * minute)
    }
}
