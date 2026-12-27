// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import godau.fynn.usagedirectplus.persistence.ScreenEvent
import godau.fynn.usagedirectplus.wrapper.EventLogWrapper
import java.time.LocalDate
import java.time.ZoneId

/** [checks] is how often the device was unlocked, or null where Android does not log it. */
data class TodaySummary(val usedMillis: Long, val checks: Int?) {

    companion object {
        fun read(context: Context, hiddenApps: Set<String>): TodaySummary {
            val today = LocalDate.now()
            val used = EventLogWrapper(context).getForegroundStatsByDay(today.toEpochDay())
                .filter { it.packageName !in hiddenApps }.sumOf { it.endTime - it.beginTime }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return TodaySummary(used, null)
            val start = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val events = context.getSystemService(UsageStatsManager::class.java)
                .queryEvents(start, System.currentTimeMillis())
            var checks = 0
            val event = UsageEvents.Event()
            while (events != null && events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == ScreenEvent.KEYGUARD_HIDDEN) checks++
            }
            return TodaySummary(used, checks)
        }
    }
}
