// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.persistence

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Transaction

/**
 * An app being installed or removed.
 *
 * @param label Name of the app at that time, as Android forgets it once the app is gone
 * @param approximate Whether [timestamp] is only when the app was found to be missing
 */
@Entity(tableName = "installEvents", primaryKeys = ["appId", "timestamp", "removed"])
data class StoredInstallEvent(
    val appId: Long, val timestamp: Long, val removed: Boolean, val label: String?, val approximate: Boolean
)

/** @param timeUsed Total usage of the app in the whole history */
data class InstallEvent(
    val applicationId: String, val timestamp: Long, val removed: Boolean, val label: String?, val approximate: Boolean,
    val timeUsed: Long
)

@Dao
abstract class InstallEventDao {

    /** Newest first. Hidden apps are left out. */
    @Query(
        "SELECT apps.applicationId AS applicationId, timestamp, removed, label, approximate, " +
            "(SELECT COALESCE(SUM(timeUsed), 0) FROM usageStats WHERE usageStats.appId = apps.id) AS timeUsed " +
            "FROM installEvents JOIN apps ON apps.id = installEvents.appId " +
            "WHERE NOT EXISTS (SELECT 1 FROM usageStats WHERE usageStats.appId = apps.id AND usageStats.hidden = 1) " +
            "ORDER BY timestamp DESC, applicationId"
    )
    abstract fun getAll(): List<InstallEvent>

    @Query(
        "SELECT installEvents.* FROM installEvents JOIN apps ON apps.id = installEvents.appId " +
            "WHERE apps.applicationId = :applicationId ORDER BY timestamp DESC, removed DESC LIMIT 1"
    )
    abstract fun getLatest(applicationId: String): StoredInstallEvent?

    @Query("INSERT OR IGNORE INTO apps(applicationId) VALUES (:applicationId)")
    protected abstract fun insertApp(applicationId: String)

    @Query(
        "INSERT OR IGNORE INTO installEvents(appId, timestamp, removed, label, approximate) " +
            "SELECT id, :timestamp, :removed, :label, :approximate FROM apps WHERE applicationId = :applicationId"
    )
    protected abstract fun insertEvent(applicationId: String, timestamp: Long, removed: Boolean, label: String?, approximate: Boolean)

    /** Does nothing for an event that is already known. */
    @Transaction
    open fun insert(applicationId: String, timestamp: Long, removed: Boolean, label: String?, approximate: Boolean = false) {
        insertApp(applicationId)
        insertEvent(applicationId, timestamp, removed, label, approximate)
    }
}
