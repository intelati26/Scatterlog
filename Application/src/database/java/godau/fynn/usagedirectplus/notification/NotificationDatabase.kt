// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.notification

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

/**
 * @param key What Android tells notifications apart by. An update has the same key.
 * @param label Name of the app, as Android forgets it once the app is gone
 */
@Entity(tableName = "notifications", indices = [Index("key", "timestamp"), Index("timestamp")])
data class StoredNotification(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long, val applicationId: String, val label: String, val key: String, val title: String, val text: String
)

@Dao
abstract class NotificationDao {

    /** Newest first. An empty [query] finds everything. */
    @Query(
        "SELECT * FROM notifications WHERE :query = '' OR instr(lower(title), lower(:query)) OR instr(lower(text), lower(:query)) " +
            "OR instr(lower(label), lower(:query)) ORDER BY timestamp DESC, id DESC LIMIT :limit"
    )
    abstract fun find(query: String, limit: Int): List<StoredNotification>

    @Query("SELECT * FROM notifications WHERE `key` = :key ORDER BY timestamp DESC, id DESC LIMIT 1")
    protected abstract fun getLatest(key: String): StoredNotification?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract fun insert(notification: StoredNotification)

    /** Leaves out what is already there, as apps often post the same thing again to update it. */
    @Transaction
    open fun add(notification: StoredNotification) {
        val latest = getLatest(notification.key)
        val isSame = latest != null && latest.title == notification.title && latest.text == notification.text &&
            notification.timestamp - latest.timestamp < REPEATED
        if (!isSame) insert(notification)
    }

    @Query("DELETE FROM notifications WHERE id = :id")
    abstract fun delete(id: Long)

    @Query("DELETE FROM notifications WHERE applicationId = :applicationId")
    abstract fun deleteApp(applicationId: String)

    @Query("DELETE FROM notifications")
    abstract fun deleteAll()

    private companion object {
        /** After that long it is not an update but, for example, the reminder of another day */
        const val REPEATED = 5 * 60_000L
    }
}

/**
 * Deliberately apart from [godau.fynn.usagedirectplus.persistence.HistoryDatabase], which is exported, shared and
 * backed up by Android. What notifications say must never leave the device, so do not add this to any of that.
 */
@Database(version = 1, entities = [StoredNotification::class])
abstract class NotificationDatabase : RoomDatabase() {

    abstract fun getDao(): NotificationDao

    companion object {
        private var instance: NotificationDatabase? = null

        /** Android leaves this directory out of cloud backups and of transfers to another device. */
        internal fun file(context: Context) = File(context.noBackupFilesDir, "notifications.db")

        /** Stays open, as the listener uses it all the time. */
        @Synchronized
        fun get(context: Context): NotificationDatabase = instance ?: Room.databaseBuilder(
            context.applicationContext, NotificationDatabase::class.java, file(context).path
        )
            // Without a second file, and with a single connection for the setting below
            .setJournalMode(JournalMode.TRUNCATE)
            .addCallback(object : Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    // Overwrite what is deleted instead of only forgetting where it was
                    db.query("PRAGMA secure_delete = ON").use { it.moveToFirst() }
                }
            })
            .build().also { instance = it }

        @Synchronized
        internal fun closeForTest() {
            instance?.close()
            instance = null
        }
    }
}
