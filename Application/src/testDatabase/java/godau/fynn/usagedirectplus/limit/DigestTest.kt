// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.app.Application
import android.app.NotificationManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.SimpleUsageStat
import godau.fynn.usagedirectplus.category.Granularity
import godau.fynn.usagedirectplus.category.Trend
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.ScreenEvent
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class DigestTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val minute = 60_000L
    /** A Wednesday */
    private val today = LocalDate.parse("2026-12-23")

    @After
    fun tearDown() { app.deleteDatabase(HistoryDatabase.DATABASE_NAME) }

    /** Ten minutes of "a" every day since the start of the month, more of "b" yesterday, and a lot of a hidden app. */
    private fun fill(database: HistoryDatabase) {
        val yesterday = today.toEpochDay() - 1
        val days = LocalDate.parse("2026-12-01").toEpochDay()..today.toEpochDay()
        database.getUsageStatsDao().insert(
            days.map { SimpleUsageStat(it, 10 * minute, "a", false) } +
                SimpleUsageStat(yesterday, 20 * minute, "b", false) + SimpleUsageStat(yesterday, 900 * minute, "secret", true)
        )
        val midnight = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        database.getScreenEventDao().insert(
            listOf(midnight - 2, midnight - 1, midnight).map { ScreenEvent(it, ScreenEvent.KEYGUARD_HIDDEN) }
        )
    }

    @Test
    fun coversTheLastFinishedDayAndWeek() {
        val database = Room.inMemoryDatabaseBuilder(app, HistoryDatabase::class.java).allowMainThreadQueries().build()
        try {
            assertThat(Digest.of(database, Granularity.DAY, today, DayOfWeek.MONDAY)).isNull()
            fill(database)
            assertThat(Digest.of(database, Granularity.DAY, today, DayOfWeek.MONDAY)).isEqualTo(
                Digest(Granularity.DAY, 30 * minute, 2, Trend(200, false), listOf("b" to 20 * minute, "a" to 10 * minute))
            )
            // Monday the 14th to Sunday the 20th, with no checks recorded
            assertThat(Digest.of(database, Granularity.WEEK, today, DayOfWeek.MONDAY)).isEqualTo(
                Digest(Granularity.WEEK, 70 * minute, null, Trend(0, false), listOf("a" to 70 * minute))
            )
        } finally {
            database.close()
        }
    }

    private fun notifications(day: LocalDate): List<String> {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        Thread { DigestWorker.notifyDue(app, day) }.apply { start(); join() }
        return shadowOf(manager).allNotifications.map { it.extras.getCharSequence("android.title").toString() }
    }

    @Test
    fun weekIsSentOnceAndOnlyWhatIsSwitchedOn() {
        Thread { HistoryDatabase.get(app).apply { fill(this); close() } }.apply { start(); join() }
        val preferences = app.getSharedPreferences("digest", Application.MODE_PRIVATE)
        assertThat(notifications(today)).isEmpty()
        preferences.edit().putBoolean("WEEK", true).putLong("week", today.toEpochDay() - 14).commit()
        assertThat(notifications(today)).containsExactly("Last week: 1h 10m")
        assertThat(notifications(today.plusDays(1))).isEmpty()
        preferences.edit().putBoolean("DAY", true).commit()
        assertThat(notifications(today)).containsExactly("Yesterday: 30 minutes")
    }

    @Test
    fun comesAtEightInTheMorning() {
        fun delay(time: String) = DigestWorker.delay(LocalDateTime.parse("2026-12-23T$time")).toMinutes()
        assertThat(delay("07:30")).isEqualTo(30)
        assertThat(delay("08:00")).isEqualTo(24 * 60)
        assertThat(delay("20:00")).isEqualTo(12 * 60)
    }
}
