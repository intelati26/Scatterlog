// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.persistence

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.SimpleUsageStat
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
class CategoryAndImportTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var target: HistoryDatabase

    @Before
    fun setUp() {
        target = Room.inMemoryDatabaseBuilder(context, HistoryDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        target.close()
        context.deleteDatabase(HistoryDatabase.DATABASE_NAME)
        context.deleteDatabase(SOURCE)
    }

    private fun source(name: String = SOURCE) = Room.databaseBuilder(context, HistoryDatabase::class.java, name)
        .addMigrations(*HistoryDatabase.ALL_MIGRATIONS).allowMainThreadQueries().build()

    private fun fill(db: HistoryDatabase) {
        db.getUsageStatsDao().insert(
            listOf(SimpleUsageStat(1, 100, "a", false), SimpleUsageStat(1, 50, "b", false), SimpleUsageStat(2, 7, "a", false))
        )
        db.getUsageIntervalDao().insertNonOverlapping(listOf(UsageInterval(1000, 2000, "a")))
        val id = db.getCategoryDao().insert(StoredCategory(name = "🗾 Hobbies", color = 5, position = 0))
        db.getCategoryDao().setLimit(StoredCategoryLimit(id, 60, 15))
        db.getCategoryDao().run { setAppLimit(StoredAppLimit(getApps().first { it.applicationId == "a" }.appId, 20, 5)) }
        db.getInstallEventDao().insert("a", 500, false, "App A")
        db.getInstallEventDao().insert("gone", 900, true, null, approximate = true)
        db.getBatteryDao().insert(listOf(
            BatteryReading(1_000, 80, -55, false), BatteryReading(61_000, 81, null, true), BatteryReading(9_000_000, 90, 250, true)
        ))
        db.getCategoryDao().setApps(id, db.getCategoryDao().getApps().filter { it.applicationId == "a" }.map { it.appId })
    }

    private fun exportBytes(): ByteArray {
        source().apply { fill(this); close() }
        return context.getDatabasePath(SOURCE).readBytes()
    }

    @Test
    fun uncategorizedUsageIsGroupedAsNull() {
        fill(target)
        val id = target.getCategoryDao().getCategories().single().id
        assertThat(target.getCategoryDao().getUsage(1, 1))
            .containsExactly(CategoryDay(1, id, 100), CategoryDay(1, null, 50))
        target.getCategoryDao().delete(id)
        assertThat(target.getCategoryDao().getLimits()).isEmpty()
        assertThat(target.getCategoryDao().getUsage(1, 1)).containsExactly(CategoryDay(1, null, 150))
    }

    @Test
    fun appMovesBetweenCategories() {
        fill(target)
        val dao = target.getCategoryDao()
        val second = dao.insert(StoredCategory(name = "Web", color = 1, position = 1))
        dao.setApps(second, dao.getApps().map { it.appId })
        assertThat(dao.getApps().map { it.categoryId }.toSet()).containsExactly(second)
    }

    @Test
    fun exportRoundTripsAndMergesWithoutLosingNewerData() {
        val bytes = exportBytes()
        // Different insertion order, so ids differ from the export
        target.getUsageStatsDao().insert(
            listOf(SimpleUsageStat(1, 80, "b", false), SimpleUsageStat(1, 30, "a", false), SimpleUsageStat(3, 9, "c", false))
        )
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
        for (file in listOf(bytes, zipped, bytes)) DatabaseImport.import(context, file.inputStream(), target)

        val stats = target.getUsageStatsDao().getUsageStats().associate { (it.day to it.applicationId) to it.timeUsed }
        assertThat(stats).containsExactly(1L to "a", 100L, 1L to "b", 80L, 2L to "a", 7L, 3L to "c", 9L)
        assertThat(target.getUsageIntervalDao().getByApp("a")).hasSize(1)
        val category = target.getCategoryDao().getCategories().single()
        assertThat(category.name).isEqualTo("🗾 Hobbies")
        assertThat(target.getCategoryDao().getLimits()).containsExactly(StoredCategoryLimit(category.id, 60, 15))
        assertThat(target.getInstallEventDao().getAll()).containsExactly(
            InstallEvent("gone", 900, true, null, true, 0), InstallEvent("a", 500, false, "App A", false, 107)
        ).inOrder()
        val app = target.getCategoryDao().getApps().first { it.applicationId == "a" }.appId
        assertThat(target.getCategoryDao().getAppLimits()).containsExactly(StoredAppLimit(app, 20, 5))
        assertThat(target.getCategoryDao().getApps().filter { it.categoryId == category.id }.map { it.applicationId })
            .containsExactly("a")
    }

    @Test
    fun exportFromBeforeCategoriesCanBeImported() {
        exportBytes()
        val file = context.getDatabasePath(SOURCE)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE categories")
            it.execSQL("DROP TABLE appCategories")
            it.execSQL("DROP TABLE categoryLimits")
            it.execSQL("DROP TABLE appLimits")
            it.version = 9
        }
        DatabaseImport.import(context, file.inputStream(), target)
        assertThat(target.getUsageStatsDao().getTotalTimeUsed()).isEqualTo(157)
        assertThat(target.getCategoryDao().getCategories()).isEmpty()
    }

    @Test
    fun firstTestBuildCanBeUpgraded() {
        exportBytes()
        val file = context.getDatabasePath(SOURCE)
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE categoryLimits")
            it.execSQL("DROP TABLE appLimits")
            it.version = 10
        }
        source().apply {
            assertThat(getCategoryDao().getCategories()).hasSize(1)
            assertThat(getCategoryDao().getLimits()).isEmpty()
            close()
        }
    }

    @Test
    fun appLimitsAreAddedToAnExistingDatabase() {
        exportBytes()
        SQLiteDatabase.openDatabase(context.getDatabasePath(SOURCE).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE appLimits")
            it.version = 11
        }
        source().apply {
            assertThat(getCategoryDao().getLimits()).hasSize(1)
            assertThat(getCategoryDao().getAppLimits()).isEmpty()
            assertThat(getUsageStatsDao().getTotalTimeUsed()).isEqualTo(157)
            close()
        }
    }

    @Test
    fun batteryOfAnotherPhoneOnlyFillsTheGaps() {
        val own = BatteryReading(9_600_000, 20, 300, false)
        target.getBatteryDao().insert(listOf(own))
        val bytes = exportBytes()
        repeat(2) { DatabaseImport.import(context, bytes.inputStream(), target) }
        assertThat(target.getBatteryDao().get(0, Long.MAX_VALUE))
            .containsExactly(BatteryReading(1_000, 80, -55, false), BatteryReading(61_000, 81, null, true), own).inOrder()
    }

    @Test
    fun installEventsAreAddedToAnExistingDatabase() {
        exportBytes()
        SQLiteDatabase.openDatabase(context.getDatabasePath(SOURCE).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE installEvents")
            it.execSQL("DROP TABLE batteryReadings")
            it.version = 12
        }
        source().apply {
            assertThat(getInstallEventDao().getAll()).isEmpty()
            assertThat(getBatteryDao().getStart()).isNull()
            assertThat(getCategoryDao().getAppLimits()).hasSize(1)
            close()
        }
    }

    @Test
    fun invalidFilesAreRejectedAndChangeNothing() {
        fill(target)
        val newer = exportBytes().let {
            val file = context.getDatabasePath(SOURCE)
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db -> db.version = 99 }
            file.readBytes()
        }
        for (bytes in listOf(ByteArray(0), "not a database at all".toByteArray(), newer)) {
            assertThrows(IOException::class.java) { DatabaseImport.import(context, bytes.inputStream(), target) }
        }
        assertThat(target.getUsageStatsDao().getTotalTimeUsed()).isEqualTo(157)
    }

    private fun appUsageZip(usage: String): ByteArray {
        val files = mapOf(
            "categories.csv" to "\"cid\"\t\"name\"\t\"sys\"\n\"-1\"\t\"Others\"\t\"1\"\n\"1023\"\t\"SYS_DEFINED_END\"\t\"1\"\n" +
                "\"0\"\t\"🗾 Hobbies\"\t\"1\"\n\"1024\"\t\"Web\"\t\"0\"\n",
            "pkgs.csv" to "\"pid\"\t\"pkg_name\"\t\"note\"\t\"access_time\"\t\"category\"\t\"user_category\"\n" +
                "\"1\"\t\"a\"\t\"two\nlines, \"\"quoted\"\"\"\t\"5\"\t\"0\"\t\"1024\"\n" +
                "\"2\"\t\"b\"\t\"\"\t\"0\"\t\"0\"\t\"-1\"\n\"3\"\t\"c\"\t\"\"\t\"0\"\t\"-1\"\t\"-1\"\n",
            "usage.csv" to usage,
            "act.csv" to "\"time\"\t\"type\"\t\"pid\"\t\"duration\"\t\"type_flag\"\n" +
                "\"1000\"\t\"7\"\t\"1\"\t\"500\"\t\"0\"\n\"1500\"\t\"6\"\t\"-1\"\t\"100\"\t\"256\"\n" +
                "\"1600\"\t\"5\"\t\"-1\"\t\"50\"\t\"2304\"\n\"1650\"\t\"5\"\t\"-1\"\t\"9\"\t\"1536\"\n"
        )
        return ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                for ((name, text) in files) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name)); zip.write(text.toByteArray())
                }
            }
        }.toByteArray()
    }

    @Test
    fun appUsageExportIsImported() {
        // 1037672 is what App Usage wrote for 2026-12-27
        val zip = appUsageZip(
            "\"pid\"\t\"time\"\t\"usage_time\"\n\"1\"\t\"1037672\"\t\"700\"\n\"2\"\t\"1037672\"\t\"40\"\n\"3\"\t\"1037672\"\t\"3\"\n"
        )
        repeat(2) { DatabaseImport.import(context, zip.inputStream(), target) }

        val dao = target.getCategoryDao()
        val names = dao.getCategories().associate { it.id to it.name }
        assertThat(names.values).containsExactly("🗾 Hobbies", "Web").inOrder()
        assertThat(dao.getApps().associate { it.applicationId to names[it.categoryId] })
            .containsExactly("a", "Web", "b", "🗾 Hobbies", "c", null)
        val day = java.time.LocalDate.of(2026, 12, 27).toEpochDay()
        assertThat(dao.getUsage(day, day).sumOf { it.timeUsed }).isEqualTo(743)
        assertThat(target.getUsageIntervalDao().getByApp("a")).containsExactly(UsageInterval(1000, 1500, "a"))
        target.query("SELECT eventType FROM screenEvents ORDER BY timestamp", null).use {
            val types = generateSequence { if (it.moveToNext()) it.getInt(0) else null }.toList()
            assertThat(types).containsExactly(16, 15, 18).inOrder()
        }
    }

    @Test
    fun damagedAppUsageExportChangesNothing() {
        val zip = appUsageZip("\"pid\"\t\"time\"\t\"usage_time\"\n\"1\"\t\"1037672\"\t\"700\"\n\"2\"\t\"x\"\t\"40\"\n")
        assertThrows(IOException::class.java) { DatabaseImport.import(context, zip.inputStream(), target) }
        assertThat(target.getCategoryDao().getCategories()).isEmpty()
        assertThat(target.getUsageStatsDao().getUsageStats()).isEmpty()
    }

    /** Runs only when pointed at a real export, which is private and so never part of the project. */
    @Test
    fun realAppUsageExport() {
        val path = System.getenv("APP_USAGE_EXPORT")
        org.junit.Assume.assumeTrue(path != null)
        val start = System.nanoTime()
        DatabaseImport.import(context, java.io.File(path!!).inputStream(), target)
        val dao = target.getCategoryDao()
        val usage = dao.getUsage(0, Long.MAX_VALUE)
        val history = godau.fynn.usagedirectplus.category.CategoryHistory.of(usage, godau.fynn.usagedirectplus.category.Granularity.MONTH, java.time.LocalDate.ofEpochDay(0), java.time.DayOfWeek.SUNDAY)
        println("REAL seconds=${(System.nanoTime() - start) / 1_000_000_000} days=${usage.map { it.day }.distinct().size} months=${history.periods.size} hours=${usage.sumOf { it.timeUsed } / 3.6e6}")
        val last = history.periods.lastIndex
        for (c in dao.getCategories()) println("REAL ${c.name} ${"%.1f".format(history.share(last, c.id) * 100)}%")
        println("REAL Others ${"%.1f".format(history.share(last, null) * 100)}% total=${history.total(last) / 3.6e6}")
        target.query("SELECT (SELECT count(*) FROM usageIntervals), (SELECT count(*) FROM screenEvents WHERE eventType = 18)", null)
            .use { it.moveToFirst(); println("REAL sessions=${it.getInt(0)} unlocks=${it.getInt(1)}") }
    }

    @Test
    fun flushMovesRecentWritesIntoTheExportedFile() {
        val live = Room.databaseBuilder(context, HistoryDatabase::class.java, HistoryDatabase.DATABASE_NAME)
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).allowMainThreadQueries().build()
        try {
            fill(live)
            HistoryDatabase.flushForExport(context)
            // Only the main file is handed over, exactly as the export does
            val bytes = context.getDatabasePath(HistoryDatabase.DATABASE_NAME).readBytes()
            DatabaseImport.import(context, bytes.inputStream(), target)
            assertThat(target.getUsageStatsDao().getTotalTimeUsed()).isEqualTo(157)
        } finally {
            live.close()
        }
    }

    private companion object { const val SOURCE = "test-export" }
}
