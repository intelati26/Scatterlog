// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import godau.fynn.usagedirectplus.persistence.StoredCategoryLimit

/**
 * Decides when a category's popup is due. Holds one day; [startDay] begins the next.
 * Not thread safe.
 */
class LimitTracker(private val limits: Map<Long, StoredCategoryLimit>) {

    data class Alert(val categoryId: Long, val usedMillis: Long, val limitMinutes: Int)

    var day = Long.MIN_VALUE
        private set
    private var used = HashMap<Long, Long>()
    /** Usage at the time of each category's last popup. */
    private var alertedAt = HashMap<Long, Long>()

    val alerted: Map<Long, Long> get() = alertedAt

    fun startDay(day: Long, used: Map<Long, Long>, alerted: Map<Long, Long> = emptyMap()) {
        this.day = day
        this.used = HashMap(used)
        alertedAt = HashMap(alerted)
    }

    /** Call while an app of [categoryId] is in front, with the time since the last call. */
    fun onUse(categoryId: Long, elapsedMillis: Long): Alert? {
        val limit = limits[categoryId] ?: return null
        val now = (used[categoryId] ?: 0L) + elapsedMillis
        used[categoryId] = now
        if (now < limit.limitMinutes * MINUTE) return null

        val last = alertedAt[categoryId]
        val due = last == null || (limit.repeatMinutes > 0 && now - last >= limit.repeatMinutes * MINUTE)
        if (!due) return null
        alertedAt[categoryId] = now
        return Alert(categoryId, now, limit.limitMinutes)
    }

    private companion object { const val MINUTE = 60_000L }
}
