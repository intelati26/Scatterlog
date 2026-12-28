// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.app.AppOpsManager
import android.app.Application
import android.os.Looper
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.SimpleUsageStat
import godau.fynn.usagedirectplus.persistence.CategoryDay
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.concurrent.CompletableFuture

@RunWith(RobolectricTestRunner::class)
class RangeTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val hour = 3_600_000L
    private val first = LocalDate.of(2026, 1, 1)
    private val today = LocalDate.of(2026, 12, 28)

    @After
    fun tearDown() { app.deleteDatabase(HistoryDatabase.DATABASE_NAME) }

    /** One hour a day until the middle of the year, two after that. */
    private val usage = generateSequence(first) { it.plusDays(1) }.takeWhile { it <= today }.map {
        CategoryDay(it.toEpochDay(), 1, if (it.monthValue <= 6) hour else 2 * hour)
    }.toList()

    private fun range(start: LocalDate, end: LocalDate, usage: List<CategoryDay> = this.usage) =
        RangeUsage.of(usage, start, end, today, DayOfWeek.MONDAY)

    @Test
    fun countsOnlyTheDaysOfTheRange() {
        // Both the month and the weeks reach beyond it
        val range = range(LocalDate.of(2026, 6, 29), LocalDate.of(2026, 7, 3))
        assertThat(range.total).isEqualTo(8 * hour)
        assertThat(range.days).isEqualTo(5)
        assertThat(range.history.periods).hasSize(5)
        assertThat(range.change).isEqualTo(60)
        assertThat(range.comparedDays).isEqualTo(5)

        val weeks = range(LocalDate.of(2026, 3, 4), LocalDate.of(2026, 4, 14))
        assertThat(weeks.granularity).isEqualTo(Granularity.WEEK)
        assertThat(weeks.total).isEqualTo(42 * hour)
        assertThat(weeks.history.periods.sumOf { it.days }).isEqualTo(42)
        assertThat(weeks.history.periods.indices.map { weeks.history.perDay(it, 1) }.toSet()).containsExactly(hour.toFloat())
        assertThat(range(first, today).granularity).isEqualTo(Granularity.MONTH)
    }

    @Test
    fun todayIsNotComparedAndNeitherIsWhatWasNotRecorded() {
        val unfinished = usage.dropLast(1) + CategoryDay(today.toEpochDay(), 1, 0)
        val week = range(today.minusDays(6), today, unfinished)
        assertThat(week.change).isEqualTo(0)
        assertThat(week.comparedDays).isEqualTo(6)
        assertThat(range(today, today).change).isNull()
        assertThat(range(first.plusDays(10), first.plusDays(25)).change).isNull()
        assertThat(range(first, today).change).isNull()
    }

    @Test
    fun daysWithoutUsageCountUnlessNothingWasRecordedYet() {
        val gaps = listOf(CategoryDay(first.toEpochDay(), 1, hour), CategoryDay(first.plusDays(5).toEpochDay(), null, hour))
        val range = range(first.minusDays(20), first.plusDays(9), gaps)
        assertThat(range.days).isEqualTo(10)
        assertThat(range.history.periods).hasSize(10)
        assertThat(range.times).containsExactly(1L, hour, null, hour)
        assertThat(range(first.plusDays(1), first.plusDays(3), gaps).run { days to total }).isEqualTo(3 to 0L)
        assertThat(range(first.minusDays(9), first.minusDays(2), gaps).days).isEqualTo(0)
        assertThat(range(first, today, emptyList()).total).isEqualTo(0)
    }

    @Test
    fun presetsEndToday() {
        assertThat(RangePreset.values().map { it.startOf(today, first.plusDays(3)) }).containsExactly(
            LocalDate.of(2026, 12, 22), LocalDate.of(2026, 11, 29), LocalDate.of(2026, 9, 30), first, first.plusDays(3)
        ).inOrder()
    }

    private fun text(activity: RangeActivity, id: Int) = activity.findViewById<TextView>(id).text.toString()

    private fun names(activity: RangeActivity, list: Int): List<String> = activity.findViewById<ViewGroup>(list).let { rows ->
        (0 until rows.childCount).map { rows.getChildAt(it).findViewById<TextView>(R.id.name).text.toString() }
    }

    private fun waitFor(condition: () -> Boolean) {
        repeat(100) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(30)
        }
        throw AssertionError("Not in time")
    }

    private fun inDatabase(action: (HistoryDatabase) -> Unit) {
        CompletableFuture.runAsync { HistoryDatabase.get(app).run { try { action(this) } finally { close() } } }.get()
    }

    @Test
    fun screenShowsChosenDatesAndRemembersThem() {
        shadowOf(app.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName, AppOpsManager.MODE_IGNORED
        )
        val now = LocalDate.now()
        inDatabase { database ->
            database.getUsageStatsDao().insert(listOf(
                SimpleUsageStat(now.toEpochDay(), 2 * hour, "game", false), SimpleUsageStat(now.toEpochDay() - 50, hour, "mail", false),
                SimpleUsageStat(now.toEpochDay() - 50, hour, "secret", true), SimpleUsageStat(now.toEpochDay() - 50, 3 * hour, "game", false)
            ))
            database.getCategoryDao().run {
                setApps(insert(StoredCategory(name = "Play", color = 1, position = 0)), getApps().filter { it.applicationId == "game" }.map { it.appId })
            }
        }

        val activity = Robolectric.buildActivity(RangeActivity::class.java).setup().get()
        waitFor { text(activity, R.id.total) == "2h 0m" }
        assertThat(names(activity, R.id.apps)).containsExactly("game")

        // Today is not over, so the comparison has to say that it is left out
        activity.choose(null, now.minusDays(1), now)
        waitFor { text(activity, R.id.average).endsWith("over 2 days") }
        assertThat(activity.findViewById<View>(R.id.change).visibility).isEqualTo(View.GONE)
        inDatabase { it.getUsageStatsDao().insert(listOf(1, 2).map { day -> SimpleUsageStat(now.toEpochDay() - day, day * hour, "mail", false) }) }
        val updated = Robolectric.buildActivity(RangeActivity::class.java).setup().get()
        waitFor { text(updated, R.id.change) == "50% less than the day before (up to yesterday)" }

        activity.choose(null, now.minusDays(50), now.minusDays(49))
        waitFor { text(activity, R.id.total) == "4h 0m" }
        assertThat(text(activity, R.id.average)).isEqualTo("2h 0m a day over 2 days")
        assertThat(names(activity, R.id.categories)).containsExactly("Play", "Others").inOrder()
        assertThat(names(activity, R.id.apps)).containsExactly("game", "mail").inOrder()
        activity.findViewById<ViewGroup>(R.id.categories).getChildAt(1).performClick()
        assertThat(names(activity, R.id.apps)).containsExactly("mail")

        val reopened = Robolectric.buildActivity(RangeActivity::class.java).setup().get()
        waitFor { text(reopened, R.id.total) == "4h 0m" }
        reopened.choose(null, now.minusDays(10), now.minusDays(9))
        waitFor { reopened.findViewById<View>(R.id.empty).visibility == View.VISIBLE }
        reopened.findViewById<View>(R.id.dates).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(reopened.supportFragmentManager.findFragmentByTag("dates")).isNotNull()
    }
}
