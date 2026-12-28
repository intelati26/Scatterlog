// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.persistence

import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import androidx.documentfile.provider.DocumentFile
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes the history as tables that spreadsheets can open: one ZIP file with the usage by day, the
 * sessions, the device checks, the installed and removed apps and the battery, in local time. Hidden apps are left out, as in the app itself.
 * This is for reading only. Backups are made with [Export].
 */
object CsvExport {

    private const val MIME_TYPE = "application/zip"
    private const val FIXED_FILENAME = "ScatterLog.zip"
    private val TIMESTAMPED = Regex("ScatterLog-\\d{4}-\\d{2}-\\d{2}_\\d{6}\\.zip")
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /**
     * @param useFixedFilename Whether to replace the previous export of that kind
     * @param removeOld Whether to delete earlier exports with a time in their name once this one is complete
     */
    @Throws(IOException::class)
    fun exportToDirectory(
        context: Context, directory: DocumentFile, useFixedFilename: Boolean = false, removeOld: Boolean = false
    ): ExportResult {
        // Finished first, so that a failure neither leaves half a file nor ruins the previous one
        val temporary = File.createTempFile("csv", null, context.cacheDir)
        try {
            val database = HistoryDatabase.get(context)
            try {
                temporary.outputStream().use { write(database, it) { app -> label(context, app) } }
            } finally {
                database.close()
            }
            val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss"))
            val filename = if (useFixedFilename) FIXED_FILENAME else "ScatterLog-$timestamp.zip"
            val file = (if (useFixedFilename) directory.findFile(filename) else null)
                ?: directory.createFile(MIME_TYPE, filename) ?: throw IOException("Could not create output file")
            val output = context.contentResolver.openOutputStream(file.uri, "wt") ?: throw IOException("Could not open output stream")
            output.use { to -> temporary.inputStream().use { it.copyTo(to) } }
            if (removeOld && !useFixedFilename) removeOldExports(directory, file)
            return ExportResult(filename, file.uri, MIME_TYPE)
        } finally {
            temporary.delete()
        }
    }

    internal fun removeOldExports(directory: DocumentFile, current: DocumentFile) {
        for (file in directory.listFiles()) {
            if (file.uri != current.uri && file.name?.let(TIMESTAMPED::matches) == true) file.delete()
        }
    }

    @Throws(IOException::class)
    internal fun write(
        database: HistoryDatabase, output: OutputStream, zone: ZoneId = ZoneId.systemDefault(), label: (String) -> String
    ) {
        val hidden = database.getUsageStatsDao().getHiddenApps().toSet()
        val categoryNames = database.getCategoryDao().getCategories().associate { it.id to it.name }
        val categories = database.getCategoryDao().getApps().associate { it.applicationId to categoryNames[it.categoryId].orEmpty() }
        val labels = HashMap<String, String>()
        fun time(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).format(TIME)
        fun describe(app: String) = arrayOf<Any>(labels.getOrPut(app) { label(app) }, app, categories[app].orEmpty())

        val zip = ZipOutputStream(output)
        zip.table("usage_by_day.csv", "date", "app", "package", "category", "seconds") { row ->
            database.each(
                "SELECT usageStats.day, apps.applicationId, usageStats.timeUsed FROM usageStats JOIN apps ON apps.id = usageStats.appId " +
                    "WHERE usageStats.hidden = 0 AND usageStats.timeUsed > 0 ORDER BY usageStats.day, usageStats.timeUsed DESC"
            ) {
                val app = getString(1)
                if (app !in hidden) row(arrayOf(LocalDate.ofEpochDay(getLong(0)), *describe(app), getLong(2) / 1000))
            }
        }
        zip.table("sessions.csv", "start", "end", "app", "package", "category", "seconds") { row ->
            database.each(
                "SELECT beginTime, endTime, apps.applicationId FROM usageIntervals JOIN apps ON apps.id = usageIntervals.appId " +
                    "ORDER BY beginTime"
            ) {
                val app = getString(2)
                if (app !in hidden) row(
                    arrayOf(time(getLong(0)), time(getLong(1)), *describe(app), (getLong(1) - getLong(0)) / 1000)
                )
            }
        }
        zip.table("device_checks.csv", "time") { row ->
            database.each(
                "SELECT timestamp FROM screenEvents WHERE eventType = ${ScreenEvent.KEYGUARD_HIDDEN} ORDER BY timestamp"
            ) { row(arrayOf(time(getLong(0)))) }
        }
        zip.table("installs.csv", "time", "event", "app", "package") { row ->
            for (event in database.getInstallEventDao().getAll().asReversed()) {
                val name = when {
                    !event.removed -> "installed"
                    event.approximate -> "found removed"
                    else -> "removed"
                }
                row(arrayOf(time(event.timestamp), name, event.label ?: event.applicationId, event.applicationId))
            }
        }
        zip.table("battery.csv", "time", "percent", "celsius", "plugged_in") { row ->
            for (reading in database.getBatteryDao().get(Long.MIN_VALUE, Long.MAX_VALUE)) {
                val celsius = reading.temperature?.let { it / 10.0 } ?: ""
                row(arrayOf(time(reading.timestamp), reading.level, celsius, if (reading.plugged) "yes" else "no"))
            }
        }
        zip.finish()
    }

    private fun ZipOutputStream.table(name: String, vararg columns: String, rows: ((Array<out Any>) -> Unit) -> Unit) {
        putNextEntry(ZipEntry(name))
        val writer: BufferedWriter = bufferedWriter()
        writer.write("\uFEFF") // or Excel takes it for something other than UTF-8
        val write = { values: Array<out Any> -> writer.write(values.joinToString(",", postfix = "\r\n") { if (it is Number) it.toString() else field(it.toString()) }) }
        write(columns)
        rows(write)
        writer.flush()
        closeEntry()
    }

    internal fun field(value: String): String {
        // Names come from other apps, and a spreadsheet would run one that looks like a formula
        val safe = if (value.firstOrNull() in setOf('=', '+', '-', '@', '\t', '\r')) "'$value" else value
        return if (safe.any { it in ",\"\r\n" }) "\"${safe.replace("\"", "\"\"")}\"" else safe
    }

    private inline fun HistoryDatabase.each(sql: String, action: Cursor.() -> Unit) {
        openHelper.readableDatabase.query(sql).use { while (it.moveToNext()) it.action() }
    }

    private fun label(context: Context, applicationId: String): String = try {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(applicationId, 0)).toString() }
    } catch (e: PackageManager.NameNotFoundException) {
        applicationId
    }
}
