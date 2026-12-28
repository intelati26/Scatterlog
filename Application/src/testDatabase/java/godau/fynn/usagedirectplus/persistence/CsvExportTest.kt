// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.persistence

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.SimpleUsageStat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.io.IOException
import java.time.ZoneOffset
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
class CsvExportTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun <T> withDatabase(action: (HistoryDatabase) -> T): T {
        val database = Room.inMemoryDatabaseBuilder(context, HistoryDatabase::class.java).allowMainThreadQueries().build()
        try { return action(database) } finally { database.close() }
    }

    private fun export(database: HistoryDatabase): ByteArray = ByteArrayOutputStream().also { output ->
        CsvExport.write(database, output, ZoneOffset.ofHours(2)) { if (it == "com.a") "Chat, \"fast\"" else it }
    }.toByteArray()

    private fun tables(zip: ByteArray): Map<String, List<String>> = ZipInputStream(zip.inputStream()).use { input ->
        generateSequence { input.nextEntry }.associate {
            val text = input.readBytes().toString(Charsets.UTF_8)
            assertThat(text).startsWith("\uFEFF")
            it.name to text.drop(1).split("\r\n").dropLast(1)
        }
    }

    @Test
    fun tablesHaveNamesAndLocalTimesButNoHiddenApps(): Unit = withDatabase { database ->
        database.getUsageStatsDao().insert(listOf(
            SimpleUsageStat(0, 61_000, "com.a", false), SimpleUsageStat(1, 5_000, "com.b", false),
            SimpleUsageStat(1, 9_000, "secret", true), SimpleUsageStat(2, 0, "com.a", false)
        ))
        database.getUsageIntervalDao().insertNonOverlapping(
            listOf(UsageInterval(0, 61_000, "com.a"), UsageInterval(100_000, 109_000, "secret"))
        )
        database.getScreenEventDao().insert(
            listOf(ScreenEvent(1_000, ScreenEvent.KEYGUARD_HIDDEN), ScreenEvent(2_000, ScreenEvent.SCREEN_OFF))
        )
        database.getInstallEventDao().run {
            insert("com.a", 0, false, "Chat")
            insert("com.a", 3_000, true, null)
            insert("secret", 0, false, "Secret")
        }
        database.getBatteryDao().insert(listOf(BatteryReading(1_000, 80, -55, false), BatteryReading(2_000, 81, null, true)))
        database.getCategoryDao().run {
            val id = insert(StoredCategory(name = "=Social", color = 1, position = 0))
            setApps(id, getApps().filter { it.applicationId == "com.a" }.map { it.appId })
        }
        val app = "\"Chat, \"\"fast\"\"\",com.a,'=Social"
        assertThat(tables(export(database))).containsExactly(
            "usage_by_day.csv", listOf("date,app,package,category,seconds", "1970-01-01,$app,61", "1970-01-02,com.b,com.b,,5"),
            "sessions.csv", listOf(
                "start,end,app,package,category,seconds", "1970-01-01 02:00:00,1970-01-01 02:01:01,$app,61"
            ),
            "device_checks.csv", listOf("time", "1970-01-01 02:00:01"),
            "installs.csv", listOf(
                "time,event,app,package", "1970-01-01 02:00:00,installed,Chat,com.a", "1970-01-01 02:00:03,removed,com.a,com.a"
            ),
            // A number, unlike a name, may start with a minus
            "battery.csv", listOf("time,percent,celsius,plugged_in", "1970-01-01 02:00:01,80,-5.5,no", "1970-01-01 02:00:02,81,,yes")
        )
    }

    @Test
    fun emptyHistoryStillHasHeaders(): Unit = withDatabase { database ->
        assertThat(tables(export(database)).values.map { it.size }).containsExactly(1, 1, 1, 1, 1)
    }

    /** Off the main thread, where the database may not be used. Failures are passed on. */
    private fun export(folder: File, fixed: Boolean, removeOld: Boolean) {
        CompletableFuture.supplyAsync {
            CsvExport.exportToDirectory(context, DocumentFile.fromFile(folder), fixed, removeOld)
        }.get()
    }

    @Test
    fun automaticExportsReplaceOnlyTheirOwnFiles() {
        val folder = File(context.cacheDir, "exports").apply { mkdirs() }
        val old = "ScatterLog-2026-01-02_030405.zip"
        val others = listOf("ScatterLog-notes.zip", "usageDirectPlus-2026-01-02_030405.sqlite3", "ScatterLog.zip")
        (others + old).forEach { File(folder, it).writeText("x".repeat(100_000)) }

        export(folder, fixed = false, removeOld = false)
        assertThat(folder.list()).hasLength(5)
        assertThat(folder.list()!!.toList()).contains(old)

        export(folder, fixed = true, removeOld = true)
        assertThat(folder.list()).hasLength(5)
        // Shorter than what was there before, of which nothing may be left
        assertThat(tables(File(folder, "ScatterLog.zip").readBytes())).hasSize(5)
        assertThat(File(folder, "ScatterLog.zip").length()).isLessThan(100_000L)

        export(folder, fixed = false, removeOld = true)
        assertThat(folder.list()!!.toList()).containsAtLeastElementsIn(others)
        assertThat(folder.list()!!.toList()).doesNotContain(old)
        assertThat(folder.list()).hasLength(4)
    }

    /** It is also a ZIP with CSV files, like the exports of App Usage that can be imported. */
    @Test
    fun cannotBeMistakenForAnImport(): Unit = withDatabase { database ->
        val zip = export(database)
        assertThrows(IOException::class.java) { DatabaseImport.import(context, zip.inputStream(), database) }.let { }
    }
}
