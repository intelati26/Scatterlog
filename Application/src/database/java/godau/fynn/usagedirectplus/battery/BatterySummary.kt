// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.battery

import godau.fynn.usagedirectplus.persistence.BatteryReading

/**
 * What happened to the battery between the first and the last of some readings.
 *
 * @param used Percent lost, all drops added up, so this can be more than 100
 * @param pluggedMillis Time connected to power
 * @param temperature Lowest, average and highest in degrees Celsius
 */
data class BatterySummary(val used: Int, val charged: Int, val pluggedMillis: Long, val temperature: Triple<Float, Float, Float>?) {
    companion object {
        /** @param readings In order of time */
        fun of(readings: List<BatteryReading>): BatterySummary {
            val steps = readings.zipWithNext()
            val changes = steps.map { (a, b) -> b.level - a.level }
            return BatterySummary(
                -changes.filter { it < 0 }.sum(), changes.filter { it > 0 }.sum(),
                steps.filter { (a, b) -> a.plugged && b.plugged }.sumOf { (a, b) -> b.timestamp - a.timestamp },
                temperature(readings.mapNotNull { reading -> reading.temperature?.let { reading.timestamp to it / 10f } })
            )
        }

        private fun temperature(values: List<Pair<Long, Float>>): Triple<Float, Float, Float>? {
            if (values.isEmpty()) return null
            // Readings are closer together while the phone is in use and warm, so each counts for the time around it
            val time = values.last().first - values.first().first
            val average = if (time == 0L) values.first().second.toDouble() else values.zipWithNext().sumOf { (a, b) ->
                (a.second + b.second) / 2.0 * (b.first - a.first)
            } / time
            return Triple(values.minOf { it.second }, average.toFloat(), values.maxOf { it.second })
        }
    }
}
