// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import godau.fynn.usagedirectplus.persistence.UsageInterval
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Time per category for each hour of each weekday, in local time, over the days that a [period] covers. */
class HourlyUsage private constructor(
    private val period: Period,
    private val firstDay: LocalDate,
    private val times: Map<DayOfWeek, List<Map<Long?, Long>>>
) {
    /** The hours of the day in place of periods, summed over all days. */
    fun byHour() = CategoryHistory(
        List(24) { period }, List(24) { hour -> times.values.map { it[hour] }.sumUp() }
    )

    /** Average share of an hour in use, from 0 to 1, or null for a weekday that did not occur. */
    fun intensity(day: DayOfWeek, hour: Int, include: (Long?) -> Boolean): Float? {
        val count = (0L until period.days).count { firstDay.plusDays(it).dayOfWeek == day }
        if (count == 0) return null
        val time = times[day]?.get(hour).orEmpty().filterKeys(include).values.sum()
        return (time.toFloat() / count / 3_600_000).coerceAtMost(1f)
    }

    companion object {
        /** @param firstDay First day that can have data, which may be later than the start of the period */
        fun of(
            intervals: List<UsageInterval>, period: Period, firstDay: LocalDate, zone: ZoneId, categoryOf: (String) -> Long?
        ): HourlyUsage {
            val start = maxOf(period.start, firstDay)
            val from = start.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = start.plusDays(period.days.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
            val times = DayOfWeek.values().associateWith { List(24) { HashMap<Long?, Long>() } }
            for (interval in intervals) {
                val category = categoryOf(interval.applicationId)
                var time = maxOf(interval.beginTime, from)
                val end = minOf(interval.endTime, to)
                while (time < end) {
                    val local = Instant.ofEpochMilli(time).atZone(zone)
                    val nextHour = local.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
                    val next = minOf(nextHour, end)
                    times.getValue(local.dayOfWeek)[local.hour].merge(category, next - time, Long::plus)
                    time = next
                }
            }
            return HourlyUsage(period, start, times)
        }
    }
}

internal fun Iterable<Map<Long?, Long>>.sumUp(): Map<Long?, Long> {
    val sum = HashMap<Long?, Long>()
    for (times in this) for ((id, time) in times) sum.merge(id, time, Long::plus)
    return sum
}
