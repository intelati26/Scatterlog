// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.content.Context

/** Daily limits for the device as a whole. 0 stands for no limit, or for no repeated reminder. */
data class DeviceLimits(val minutes: Int, val repeatMinutes: Int, val checks: Int, val repeatChecks: Int) {

    val enabled get() = minutes > 0 || checks > 0

    fun toMap(): Map<LimitTarget, Limit> = buildMap {
        if (minutes > 0) put(LimitTarget.DEVICE, Limit.minutes(minutes, repeatMinutes))
        if (checks > 0) put(LimitTarget.CHECKS, Limit(checks.toLong(), repeatChecks.toLong()))
    }

    fun save(context: Context) = preferences(context).edit()
        .putInt("minutes", minutes).putInt("repeatMinutes", repeatMinutes)
        .putInt("checks", checks).putInt("repeatChecks", repeatChecks)
        .apply()

    companion object {
        fun load(context: Context) = preferences(context).run {
            DeviceLimits(getInt("minutes", 0), getInt("repeatMinutes", 0), getInt("checks", 0), getInt("repeatChecks", 0))
        }

        private fun preferences(context: Context) = context.getSharedPreferences("deviceLimits", Context.MODE_PRIVATE)
    }
}
