// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

/** Something with a limit of its own, or a reminder that can be silenced like one. */
data class LimitTarget(val kind: Kind, val id: String = "") {

    enum class Kind { APP, CATEGORY, DEVICE, CHECKS, BEDTIME }

    override fun toString() = "${kind.name}:$id"

    companion object {
        val DEVICE = LimitTarget(Kind.DEVICE)
        val CHECKS = LimitTarget(Kind.CHECKS)
        val BEDTIME = LimitTarget(Kind.BEDTIME)

        fun app(applicationId: String) = LimitTarget(Kind.APP, applicationId)
        fun category(id: Long) = LimitTarget(Kind.CATEGORY, id.toString())

        fun parse(text: String): LimitTarget? {
            val kind = Kind.values().firstOrNull { it.name == text.substringBefore(':') } ?: return null
            return LimitTarget(kind, text.substringAfter(':', ""))
        }
    }
}

/** In milliseconds, or in times for [LimitTarget.CHECKS]. [repeat] is 0 to remind once a day. */
data class Limit(val amount: Long, val repeat: Long) {
    companion object {
        fun minutes(limit: Int, repeat: Int) = Limit(limit * 60_000L, repeat * 60_000L)
    }
}

/**
 * Decides when a reminder is due. Holds one day; [startDay] begins the next.
 * Not thread safe.
 */
class LimitTracker(private val limits: Map<LimitTarget, Limit>, snoozed: Map<LimitTarget, Long> = emptyMap()) {

    data class Alert(val target: LimitTarget, val used: Long, val limit: Limit)

    var day = Long.MIN_VALUE
        private set
    private var used = HashMap<LimitTarget, Long>()
    /** Usage at the time of each last reminder, or [MUTED]. */
    private var alertedAt = HashMap<LimitTarget, Long>()

    /** Until when the user does not want to be reminded. The reminder comes back once that time is over. */
    val snoozed: Map<LimitTarget, Long> get() = snoozedUntil
    private val snoozedUntil = HashMap(snoozed)

    val alerted: Map<LimitTarget, Long> get() = alertedAt

    fun startDay(day: Long, used: Map<LimitTarget, Long>, alerted: Map<LimitTarget, Long> = emptyMap()) {
        this.day = day
        this.used = HashMap(used)
        alertedAt = HashMap(alerted)
    }

    /** Call while [target] is in use, with the amount since the last call. */
    fun onUse(target: LimitTarget, amount: Long, now: Long = System.currentTimeMillis()): Alert? =
        onTotal(target, (used[target] ?: 0L) + amount, now)

    /** Call with the whole amount of the day so far. */
    fun onTotal(target: LimitTarget, total: Long, now: Long = System.currentTimeMillis()): Alert? {
        val limit = limits[target] ?: return null
        used[target] = total
        if (total < limit.amount) return null

        val until = snoozedUntil[target]
        if (until != null && now < until) return null
        val last = alertedAt[target]
        val due = last == null || (last != MUTED && (until != null || limit.repeat > 0 && total - last >= limit.repeat))
        if (!due) return null
        endSnooze(target)
        alertedAt[target] = total
        return Alert(target, total, limit)
    }

    fun endSnooze(target: LimitTarget) { snoozedUntil -= target }

    companion object {
        /** In place of the usage at the last reminder: none until the next day. */
        const val MUTED = Long.MAX_VALUE
    }
}
