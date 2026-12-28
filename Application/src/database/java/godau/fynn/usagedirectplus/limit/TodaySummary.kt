// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import godau.fynn.usagedirectplus.persistence.ScreenEvent
import godau.fynn.usagedirectplus.wrapper.ComponentForegroundStat
import godau.fynn.usagedirectplus.wrapper.EventLogWrapper
import java.time.Instant
import java.time.ZoneId

/** [checks] is how often the device was unlocked, or null where Android does not log it. */
data class TodaySummary(val usedMillis: Long, val checks: Int?) {

    companion object {
        fun read(context: Context, hiddenApps: Set<String>, now: Long = System.currentTimeMillis()): TodaySummary {
            val used = sessions(context, now).filter { it.packageName !in hiddenApps }.sumOf { it.endTime - it.beginTime }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return TodaySummary(used, null)
            var checks = 0
            forEachEvent(context, startOfDay(now), now) { if (it.eventType == ScreenEvent.KEYGUARD_HIDDEN) checks++ }
            return TodaySummary(used, checks)
        }

        /** Today's sessions, including the one going on right now. */
        internal fun sessions(context: Context, now: Long): List<ComponentForegroundStat> {
            val day = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
            return EventLogWrapper(context).getForegroundStatsByDay(day) + listOfNotNull(openSession(context, now))
        }

        /**
         * [EventLogWrapper] drops sessions without an end unless the app's process is known to be in front,
         * which Android only tells about our own.
         */
        private fun openSession(context: Context, now: Long): ComponentForegroundStat? {
            var activity: Pair<String, String?>? = null
            var since = 0L
            forEachEvent(context, startOfDay(now), now) {
                when (it.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        activity = it.packageName to it.className
                        since = it.timeStamp
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED ->
                        if (activity == it.packageName to it.className) activity = null
                    UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP -> activity = null
                }
            }
            val packageName = activity?.first ?: return null
            return if (packageName == context.packageName) null else ComponentForegroundStat(since, now, packageName)
        }

        private fun startOfDay(now: Long): Long {
            val zone = ZoneId.systemDefault()
            return Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        }

        private inline fun forEachEvent(context: Context, from: Long, to: Long, action: (UsageEvents.Event) -> Unit) {
            val events = context.getSystemService(UsageStatsManager::class.java).queryEvents(from, to) ?: return
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                action(event)
            }
        }
    }
}
