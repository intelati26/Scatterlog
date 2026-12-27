// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.persistence

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import godau.fynn.usagedirectplus.R
import java.io.File
import java.io.IOException
import java.io.Reader
import java.time.LocalDate
import java.util.zip.ZipFile

/**
 * Reads the ZIP of CSV files that "App Usage - Manage/Track Usage" (com.a0soft.gphone.uninstaller)
 * exports. The format is undocumented; this was worked out from an export with version=14.
 *
 * - Days are stored as `year * 512 + zero-based day of year`, in local time.
 * - act.csv is an event log: type 7 is time in an app, 5 the screen being on and 6 it being off.
 *   Type 5 with flag 1536 is an unlock.
 */
internal object AppUsageImport {

    private const val UNLOCKED = "1536"
    private const val NONE = "-1"
    /** Marks the end of the built-in categories, not an actual category. */
    private const val END_MARKER = "1023"

    private val REQUIRED = listOf("pkgs.csv", "usage.csv", "categories.csv", "act.csv")

    /** Fills the empty database [to] with the contents of [file]. */
    fun read(context: Context, file: File, to: SupportSQLiteDatabase) {
        val palette = context.resources.getIntArray(R.array.category_palette)
        ZipFile(file).use { zip ->
            if (REQUIRED.any { zip.getEntry(it) == null }) {
                throw DatabaseImport.InvalidExportException("Not an App Usage export")
            }
            to.beginTransaction()
            try {
                fill(zip, palette, to)
                to.setTransactionSuccessful()
            } catch (e: NumberFormatException) {
                throw DatabaseImport.InvalidExportException("Unexpected value: ${e.message}")
            } catch (e: NoSuchElementException) {
                throw DatabaseImport.InvalidExportException("Missing column: ${e.message}")
            } finally {
                to.endTransaction()
            }
        }
    }

    private fun fill(zip: ZipFile, palette: IntArray, to: SupportSQLiteDatabase) {
        // Ids start at 0 there, but SQLite would take 0 literally while Room treats it as unset
        val categories = HashMap<String, Long>()
        zip.rows("categories.csv") { row ->
            val cid = row.getValue("cid")
            if (cid == NONE || cid == END_MARKER) return@rows
            val position = categories.size
            categories[cid] = position + 1L
            to.execSQL(
                "INSERT INTO categories(id, name, color, position) VALUES (?, ?, ?, ?)",
                arrayOf(position + 1L, row.getValue("name").trim(), palette[position % palette.size], position)
            )
        }

        zip.rows("pkgs.csv") { row ->
            val app = row.getValue("pid").toLong()
            to.execSQL("INSERT INTO apps(id, applicationId) VALUES (?, ?)", arrayOf(app, row.getValue("pkg_name")))

            // The category picked by the user wins over the one the app guessed
            val category = categories[row.getValue("user_category").takeIf { it != NONE } ?: row.getValue("category")]
            if (category != null) {
                to.execSQL("INSERT INTO appCategories(appId, categoryId) VALUES (?, ?)", arrayOf(app, category))
            }
            val lastUsed = row.getValue("access_time").toLong()
            if (lastUsed > 0) to.execSQL("INSERT INTO lastUsed(appId, lastUsed) VALUES (?, ?)", arrayOf(app, lastUsed))
        }

        zip.rows("usage.csv") { row ->
            val time = row.getValue("usage_time").toLong()
            if (time <= 0) return@rows
            to.execSQL(
                "INSERT OR REPLACE INTO usageStats(day, timeUsed, appId, hidden) VALUES (?, ?, ?, 0)",
                arrayOf(epochDay(row.getValue("time").toInt()), time, row.getValue("pid").toLong())
            )
        }

        var wasOff = false
        zip.rows("act.csv") { row ->
            val time = row.getValue("time").toLong()
            when (row.getValue("type")) {
                "7" -> {
                    val duration = row.getValue("duration").toLong()
                    if (duration > 0) to.execSQL(
                        "INSERT OR IGNORE INTO usageIntervals(beginTime, endTime, appId) VALUES (?, ?, ?)",
                        arrayOf(time, time + duration, row.getValue("pid").toLong())
                    )
                }
                "6" -> if (!wasOff) {
                    screenEvent(to, time, ScreenEvent.SCREEN_OFF)
                    wasOff = true
                }
                "5" -> {
                    if (row.getValue("type_flag") == UNLOCKED) screenEvent(to, time, ScreenEvent.KEYGUARD_HIDDEN)
                    else if (wasOff) screenEvent(to, time, ScreenEvent.SCREEN_ON)
                    wasOff = false
                }
            }
        }
    }

    private fun screenEvent(to: SupportSQLiteDatabase, time: Long, type: Int) =
        to.execSQL("INSERT OR IGNORE INTO screenEvents(timestamp, eventType) VALUES (?, ?)", arrayOf(time, type))

    internal fun epochDay(packed: Int): Long = try {
        LocalDate.ofYearDay(packed shr 9, (packed and 511) + 1).toEpochDay()
    } catch (e: java.time.DateTimeException) {
        throw DatabaseImport.InvalidExportException("Not a day: $packed")
    }

    private fun ZipFile.rows(name: String, action: (Map<String, String>) -> Unit) {
        val entry = getEntry(name) ?: throw IOException("Missing $name")
        getInputStream(entry).bufferedReader().use { reader ->
            var header: List<String>? = null
            parse(reader) { row ->
                val columns = header
                if (columns == null) header = row.map { it.removePrefix("\uFEFF") }
                else if (row.size >= columns.size) action(columns.zip(row).toMap())
            }
        }
    }

    /** Tab-separated and quoted. Notes and app names may contain tabs, line breaks and doubled quotes. */
    internal fun parse(reader: Reader, onRow: (List<String>) -> Unit) {
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var next = reader.read()
        while (next != -1) {
            val char = next.toChar()
            next = reader.read()
            when {
                quoted && char == '"' && next == '"'.code -> { field.append('"'); next = reader.read() }
                char == '"' -> quoted = !quoted
                quoted -> field.append(char)
                char == '\t' -> { row.add(field.toString()); field.clear() }
                char == '\n' -> {
                    row.add(field.toString()); field.clear()
                    onRow(row); row = ArrayList()
                }
                char != '\r' -> field.append(char)
            }
        }
        if (field.isNotEmpty() || row.isNotEmpty()) { row.add(field.toString()); onRow(row) }
    }
}
