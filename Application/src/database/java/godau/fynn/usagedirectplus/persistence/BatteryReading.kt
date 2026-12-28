// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.persistence

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * The state of the battery at one moment.
 *
 * @param level In percent
 * @param temperature In tenths of a degree Celsius, or null if the device does not measure it
 * @param plugged Whether it was connected to power, even if the battery was full
 */
@Entity(tableName = "batteryReadings")
data class BatteryReading(@PrimaryKey val timestamp: Long, val level: Int, val temperature: Int?, val plugged: Boolean)

@Dao
interface BatteryDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insert(readings: List<BatteryReading>)

    @Query("SELECT * FROM batteryReadings WHERE timestamp >= :from AND timestamp < :until ORDER BY timestamp")
    fun get(from: Long, until: Long): List<BatteryReading>

    @Query("SELECT MIN(timestamp) FROM batteryReadings")
    fun getStart(): Long?
}
