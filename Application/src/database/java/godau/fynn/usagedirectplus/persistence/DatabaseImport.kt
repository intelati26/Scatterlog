// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.persistence

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.TreeMap
import java.util.TreeSet
import java.util.zip.GZIPInputStream

/**
 * Merges an exported database, plain or gzipped and of any earlier version, or an export of the
 * App Usage app (see [AppUsageImport]) into the current one.
 *
 * Nothing already recorded is removed. Where both sides know the same app and day the larger
 * time wins, so importing the same file twice changes nothing.
 */
object DatabaseImport {

    private const val TEMP_NAME = "history-import"
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4b, 0x03, 0x04)

    class InvalidExportException(message: String) : IOException(message)

    @Throws(IOException::class)
    fun import(context: Context, input: InputStream, target: HistoryDatabase) {
        context.deleteDatabase(TEMP_NAME)
        val file = context.getDatabasePath(TEMP_NAME)
        file.parentFile?.mkdirs()
        val download = File.createTempFile("import", null, context.cacheDir)
        try {
            unpack(input, download)
            val isZip = startsWith(download, ZIP_MAGIC)
            if (!isZip) {
                download.copyTo(file, overwrite = true)
                validate(file)
            }

            // Opening it through Room upgrades exports made by earlier versions
            val source = Room.databaseBuilder(context, HistoryDatabase::class.java, TEMP_NAME)
                .addMigrations(*HistoryDatabase.ALL_MIGRATIONS)
                .build()
            try {
                val from = source.openHelper.writableDatabase
                if (isZip) AppUsageImport.read(context, download, from)
                target.runInTransaction { merge(from, target.openHelper.writableDatabase) }
            } finally {
                source.close()
            }
        } catch (e: SQLiteException) {
            throw IOException("Could not read export", e)
        } catch (e: IllegalStateException) {
            // Room reports a schema that does not match this way
            throw IOException("Unexpected database structure", e)
        } finally {
            download.delete()
            context.deleteDatabase(TEMP_NAME)
        }
    }

    internal fun unpack(input: InputStream, file: File) {
        val buffered = BufferedInputStream(input)
        buffered.mark(2)
        val gzipped = buffered.read() == 0x1f && buffered.read() == 0x8b
        buffered.reset()
        (if (gzipped) GZIPInputStream(buffered) else buffered).use { source ->
            file.outputStream().use { source.copyTo(it) }
        }
    }

    private fun validate(file: File) {
        // Checked first: Android deletes, and Room then recreates empty, files that are not databases
        if (!startsWith(file, SQLITE_MAGIC)) throw InvalidExportException("Not an SQLite database")

        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            if (db.version !in 1..HistoryDatabase.VERSION) {
                throw InvalidExportException("Unsupported version ${db.version}")
            }
            val hasStats = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'usageStats'", null
            ).use { it.moveToFirst() }
            if (!hasStats) throw InvalidExportException("No usage history in file")
            val intact = db.rawQuery("PRAGMA quick_check", null)
                .use { it.moveToFirst() && it.getString(0) == "ok" }
            if (!intact) throw InvalidExportException("Damaged database")
        }
    }

    private fun startsWith(file: File, magic: ByteArray): Boolean {
        val header = ByteArray(magic.size)
        return file.inputStream().use { it.read(header) } == magic.size && header.contentEquals(magic)
    }

    private const val BATTERY_INTERVAL = 20 * 60_000L

    private fun merge(from: SupportSQLiteDatabase, to: SupportSQLiteDatabase) {
        from.each("SELECT applicationId FROM apps") {
            to.execSQL("INSERT OR IGNORE INTO apps(applicationId) VALUES (?)", arrayOf(getString(0)))
        }
        val apps = idMap(from, to, "apps", "applicationId")

        from.each("SELECT day, timeUsed, appId, hidden FROM usageStats") {
            val app = apps[getLong(2)] ?: return@each
            to.execSQL(
                "INSERT OR IGNORE INTO usageStats(day, timeUsed, appId, hidden) VALUES (?, ?, ?, ?)",
                arrayOf(getLong(0), getLong(1), app, getInt(3))
            )
            to.execSQL(
                "UPDATE usageStats SET timeUsed = ? WHERE day = ? AND appId = ? AND timeUsed < ?",
                arrayOf(getLong(1), getLong(0), app, getLong(1))
            )
        }

        // Kept in memory because looking for overlaps in SQL gets slow with years of sessions
        val known = HashMap<Long, TreeMap<Long, Long>>()
        to.each("SELECT appId, beginTime, endTime FROM usageIntervals") {
            known.getOrPut(getLong(0)) { TreeMap() }[getLong(1)] = getLong(2)
        }
        from.each("SELECT beginTime, endTime, appId FROM usageIntervals") {
            val app = apps[getLong(2)] ?: return@each
            val (begin, end) = getLong(0) to getLong(1)
            val sessions = known.getOrPut(app) { TreeMap() }
            val previous = sessions.lowerEntry(end)
            if (end > begin && (previous == null || previous.value <= begin)) {
                sessions[begin] = end
                to.execSQL(
                    "INSERT INTO usageIntervals(beginTime, endTime, appId) VALUES (?, ?, ?)", arrayOf(begin, end, app)
                )
            }
        }

        from.each("SELECT timestamp, eventType FROM screenEvents") {
            to.execSQL(
                "INSERT OR IGNORE INTO screenEvents(timestamp, eventType) VALUES (?, ?)",
                arrayOf(getLong(0), getInt(1))
            )
        }

        from.each("SELECT appId, lastUsed FROM lastUsed") {
            val app = apps[getLong(0)] ?: return@each
            to.execSQL("INSERT OR IGNORE INTO lastUsed(appId, lastUsed) VALUES (?, ?)", arrayOf(app, getLong(1)))
            to.execSQL(
                "UPDATE lastUsed SET lastUsed = ? WHERE appId = ? AND lastUsed < ?",
                arrayOf(getLong(1), app, getLong(1))
            )
        }

        from.each("SELECT appId, color, priority FROM colors") {
            val app = apps[getLong(0)] ?: return@each
            to.execSQL(
                "INSERT OR IGNORE INTO colors(appId, color, priority) VALUES (?, ?, ?)",
                arrayOf(app, getInt(1), getInt(2))
            )
        }

        from.each("SELECT name, color, position FROM categories ORDER BY position, id") {
            to.execSQL(
                "INSERT INTO categories(name, color, position) SELECT ?, ?, ? " +
                    "WHERE NOT EXISTS (SELECT 1 FROM categories WHERE name = ?)",
                arrayOf(getString(0), getInt(1), getInt(2), getString(0))
            )
        }
        val categories = idMap(from, to, "categories", "name")
        from.each("SELECT appId, categoryId FROM appCategories") {
            val app = apps[getLong(0)] ?: return@each
            val category = categories[getLong(1)] ?: return@each
            to.execSQL(
                "INSERT OR IGNORE INTO appCategories(appId, categoryId) VALUES (?, ?)", arrayOf(app, category)
            )
        }

        from.each("SELECT categoryId, limitMinutes, repeatMinutes FROM categoryLimits") {
            val category = categories[getLong(0)] ?: return@each
            to.execSQL(
                "INSERT OR IGNORE INTO categoryLimits(categoryId, limitMinutes, repeatMinutes) VALUES (?, ?, ?)",
                arrayOf(category, getInt(1), getInt(2))
            )
        }

        from.each("SELECT appId, limitMinutes, repeatMinutes FROM appLimits") {
            val app = apps[getLong(0)] ?: return@each
            to.execSQL(
                "INSERT OR IGNORE INTO appLimits(appId, limitMinutes, repeatMinutes) VALUES (?, ?, ?)",
                arrayOf(app, getInt(1), getInt(2))
            )
        }

        from.each("SELECT appId, timestamp, removed, label, approximate FROM installEvents") {
            val app = apps[getLong(0)] ?: return@each
            to.execSQL(
                "INSERT OR IGNORE INTO installEvents(appId, timestamp, removed, label, approximate) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any?>(app, getLong(1), getInt(2), getString(3), getInt(4))
            )
        }

        // Those of two phones at the same time would only make a zigzag
        val readings = TreeSet<Long>()
        to.each("SELECT timestamp FROM batteryReadings") { readings += getLong(0) }
        from.each("SELECT timestamp, level, temperature, plugged FROM batteryReadings") {
            val time = getLong(0)
            if (readings.subSet(time - BATTERY_INTERVAL, time + BATTERY_INTERVAL).isEmpty()) to.execSQL(
                "INSERT INTO batteryReadings(timestamp, level, temperature, plugged) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(time, getInt(1), if (isNull(2)) null else getInt(2), getInt(3))
            )
        }

        from.each("SELECT hostname FROM hostnames") {
            to.execSQL("INSERT OR IGNORE INTO hostnames(hostname) VALUES (?)", arrayOf(getString(0)))
        }
        val hostnames = idMap(from, to, "hostnames", "hostname")
        from.each(
            "SELECT appId, hostnameId, openedAt, closedAt, privacyMode, urlConfidence, closeReason FROM browserTabSessions"
        ) {
            val app = apps[getLong(0)] ?: return@each
            val host = hostnames[getLong(1)] ?: return@each
            to.execSQL(
                "INSERT INTO browserTabSessions(appId, hostnameId, openedAt, closedAt, privacyMode, urlConfidence, closeReason) " +
                    "SELECT ?, ?, ?, ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM browserTabSessions " +
                    "WHERE appId = ? AND hostnameId = ? AND openedAt = ?)",
                arrayOf<Any?>(
                    app, host, getLong(2), if (isNull(3)) null else getLong(3), getInt(4), getInt(5),
                    if (isNull(6)) null else getInt(6), app, host, getLong(2)
                )
            )
        }
    }

    /** Row ids differ between databases, so rows are matched by their unique [key] instead. */
    private fun idMap(
        from: SupportSQLiteDatabase, to: SupportSQLiteDatabase, table: String, key: String
    ): Map<Long, Long> {
        val target = HashMap<String, Long>()
        to.each("SELECT $key, id FROM $table") { target.putIfAbsent(getString(0), getLong(1)) }
        val ids = HashMap<Long, Long>()
        from.each("SELECT id, $key FROM $table") { target[getString(1)]?.let { ids[getLong(0)] = it } }
        return ids
    }

    private inline fun SupportSQLiteDatabase.each(sql: String, action: Cursor.() -> Unit) {
        query(sql).use { while (it.moveToNext()) it.action() }
    }
}
