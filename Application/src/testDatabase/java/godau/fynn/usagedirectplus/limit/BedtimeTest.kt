// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.LocalDateTime

class BedtimeTest {

    private val nights = setOf(SUNDAY, MONDAY, TUESDAY, WEDNESDAY, THURSDAY)
    private val bedtime = Bedtime(true, 22 * 60 + 30, nights, 15)

    // The 27th of December 2026 is a Sunday
    private fun night(time: String, of: Bedtime = bedtime) = of.nightAt(LocalDateTime.parse(time))?.dayOfWeek

    @Test
    fun `nights last past midnight`() {
        assertThat(night("2026-12-27T22:29")).isNull()
        assertThat(night("2026-12-27T22:30")).isEqualTo(SUNDAY)
        assertThat(night("2026-12-28T01:00")).isEqualTo(SUNDAY)
        assertThat(night("2026-12-28T04:30")).isNull()
        assertThat(night("2026-12-28T12:00")).isNull()
    }

    @Test
    fun `only chosen evenings count`() {
        assertThat(night("2026-12-31T23:00")).isEqualTo(THURSDAY)
        assertThat(night("2027-01-01T00:30")).isEqualTo(THURSDAY)
        assertThat(night("2027-01-01T23:00")).isNull() // Friday
        assertThat(night("2027-01-02T00:30")).isNull()
        assertThat(night("2026-12-27T00:30")).isNull() // still Saturday night
        assertThat(night("2026-12-27T23:00", bedtime.copy(enabled = false))).isNull()
    }

    @Test
    fun `bedtime after midnight belongs to the evening before`() {
        val late = bedtime.copy(minuteOfDay = 30)
        assertThat(night("2026-12-27T23:59", late)).isNull()
        assertThat(night("2026-12-28T00:30", late)).isEqualTo(SUNDAY)
        assertThat(night("2027-01-02T00:30", late)).isNull()
        assertThat(night("2027-01-02T00:30", late.copy(nights = setOf(FRIDAY)))).isEqualTo(FRIDAY)
    }

    @Test
    fun `reminds again after the chosen time and every night`() {
        val now = LocalDateTime.parse("2026-12-28T23:00")
        val tonight = now.toLocalDate().toEpochDay()
        val minute = 60_000L
        assertThat(bedtime.isDue(now, 100 * minute, null)).isTrue()
        assertThat(bedtime.isDue(now, 100 * minute, tonight to 90 * minute)).isFalse()
        assertThat(bedtime.isDue(now, 105 * minute, tonight to 90 * minute)).isTrue()
        assertThat(bedtime.copy(repeatMinutes = 0).isDue(now, 105 * minute, tonight to 90 * minute)).isFalse()
        assertThat(bedtime.isDue(now, 500 * minute, tonight to LimitTracker.MUTED)).isFalse()
        assertThat(bedtime.isDue(now, 500 * minute, tonight - 1 to LimitTracker.MUTED)).isTrue()
        // Snoozed, which also brings back a reminder that comes only once
        assertThat(bedtime.isDue(now, 149 * minute, tonight to 90 * minute, 150 * minute)).isFalse()
        assertThat(bedtime.copy(repeatMinutes = 0).isDue(now, 150 * minute, tonight to 90 * minute, 150 * minute)).isTrue()
        assertThat(bedtime.copy(repeatMinutes = 0).isDue(now, 105 * minute, tonight - 1 to 90 * minute)).isTrue()
    }
}
