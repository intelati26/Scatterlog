// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * When to remind the user to go to bed, in local time.
 *
 * A night belongs to the day its evening is on: half past midnight on Monday is still Sunday night.
 * This is why days are counted from noon to noon here.
 *
 * @param repeatMinutes 0 to remind once a night
 */
data class Bedtime(val enabled: Boolean, val minuteOfDay: Int, val nights: Set<DayOfWeek>, val repeatMinutes: Int) {

    /** The night whose bedtime has passed at [now], or null if it is no time to sleep. */
    fun nightAt(now: LocalDateTime): LocalDate? {
        val sinceNoon = now.minusHours(12)
        val start = Math.floorMod(minuteOfDay - NOON, 2 * NOON)
        val minute = sinceNoon.hour * 60 + sinceNoon.minute
        return sinceNoon.toLocalDate().takeIf { enabled && it.dayOfWeek in nights && minute in start until start + WINDOW }
    }

    /** @param last The night and time of the last reminder, or [LimitTracker.MUTED] to have no more this night */
    fun isDue(now: LocalDateTime, nowMillis: Long, last: Pair<Long, Long>?, snoozedUntil: Long? = null): Boolean {
        val night = nightAt(now)?.toEpochDay() ?: return false
        if (snoozedUntil != null) return nowMillis >= snoozedUntil
        if (last == null || last.first != night) return true
        return last.second != LimitTracker.MUTED && repeatMinutes > 0 && nowMillis - last.second >= repeatMinutes * 60_000L
    }

    fun save(context: Context) = preferences(context).edit()
        .putBoolean("enabled", enabled)
        .putInt("minuteOfDay", minuteOfDay)
        .putStringSet("nights", nights.map { it.name }.toSet())
        .putInt("repeatMinutes", repeatMinutes)
        .apply()

    companion object {
        private const val NOON = 12 * 60
        /** Someone up six hours after bedtime is getting up early rather than staying up late. */
        private const val WINDOW = 6 * 60

        private val DEFAULT_NIGHTS = setOf(
            DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY
        )

        fun load(context: Context): Bedtime = preferences(context).run {
            Bedtime(
                getBoolean("enabled", false),
                getInt("minuteOfDay", 22 * 60 + 30),
                getStringSet("nights", null)?.map { DayOfWeek.valueOf(it) }?.toSet() ?: DEFAULT_NIGHTS,
                getInt("repeatMinutes", 15)
            )
        }

        internal fun lastReminder(context: Context): Pair<Long, Long>? = preferences(context).run {
            if (contains("lastNight")) getLong("lastNight", 0) to getLong("lastTime", 0) else null
        }

        internal fun setLastReminder(context: Context, night: Long, time: Long) =
            preferences(context).edit().putLong("lastNight", night).putLong("lastTime", time).apply()

        private fun preferences(context: Context) = context.getSharedPreferences("bedtime", Context.MODE_PRIVATE)
    }
}
