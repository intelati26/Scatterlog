// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.battery

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.persistence.BatteryReading
import godau.fynn.usagedirectplus.persistence.EventLogRunnable
import godau.fynn.usagedirectplus.persistence.EventLogService
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CompletableFuture

@RunWith(RobolectricTestRunner::class)
class BatteryLogTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val minute = 60_000L

    @Before
    fun setUp() { BatteryLog.last = null }

    @After
    fun tearDown() {
        app.deleteDatabase(HistoryDatabase.DATABASE_NAME)
    }

    private fun state(level: Int, temperature: Int? = 250, plugged: Int = 0, scale: Int = 100) =
        Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, level)
            .putExtra(BatteryManager.EXTRA_SCALE, scale).putExtra(BatteryManager.EXTRA_PLUGGED, plugged)
            .apply { temperature?.let { putExtra(BatteryManager.EXTRA_TEMPERATURE, it) } }

    private fun <T> background(action: () -> T): T = CompletableFuture.supplyAsync { action() }.get()

    private fun stored() = background {
        val database = HistoryDatabase.get(app)
        try { database.getBatteryDao().get(0, Long.MAX_VALUE) } finally { database.close() }
    }

    @Test
    fun readsWhatTheDeviceReports() {
        assertThat(BatteryLog.read(state(100, 312, BatteryManager.BATTERY_PLUGGED_USB, 200), 5))
            .isEqualTo(BatteryReading(5, 50, 312, true))
        assertThat(BatteryLog.read(state(80, null), 5)).isEqualTo(BatteryReading(5, 80, null, false))
        assertThat(BatteryLog.read(Intent(Intent.ACTION_BATTERY_CHANGED), 5)).isNull()
        assertThat(BatteryLog.read(state(80).putExtra(BatteryManager.EXTRA_PRESENT, false), 5)).isNull()
    }

    @Test
    fun keepsChangesOfTheLevelAndOtherwiseOneReadingInFiveMinutes() {
        background {
            BatteryLog.record(app, state(80, 250), minute)
            BatteryLog.record(app, state(80, 260), 2 * minute) // only warmer
            BatteryLog.record(app, state(79, 260), 3 * minute)
            BatteryLog.record(app, state(79, 260, 1), 4 * minute)
            BatteryLog.record(app, state(79, 280, 1), 9 * minute)
        }
        assertThat(stored().map { it.timestamp / minute }).containsExactly(1L, 3L, 4L, 9L).inOrder()
    }

    @Test
    fun recordsNothingWhileSwitchedOff() {
        app.getSharedPreferences("battery", 0).edit().putBoolean("enabled", false).commit()
        background { BatteryLog.record(app, state(80), minute) }
        assertThat(BatteryLog.last).isNull()
    }

    @Test
    fun summaryAddsUpChangesAndWeighsTemperatureByTime() {
        val summary = BatterySummary.of(listOf(
            BatteryReading(0, 50, 200, false), BatteryReading(9 * minute, 40, 200, true),
            BatteryReading(10 * minute, 45, 400, true), BatteryReading(20 * minute, 42, null, false)
        ))
        assertThat(summary.used).isEqualTo(13)
        assertThat(summary.charged).isEqualTo(5)
        assertThat(summary.pluggedMillis).isEqualTo(minute)
        val (low, average, high) = summary.temperature!!
        assertThat(listOf(low, high)).containsExactly(20f, 40f).inOrder()
        assertThat(average).isWithin(0.01f).of(21f)
        assertThat(BatterySummary.of(emptyList())).isEqualTo(BatterySummary(0, 0, 0, null))
        assertThat(BatterySummary.of(listOf(BatteryReading(5, 50, -10, true))).temperature).isEqualTo(Triple(-1f, -1f, -1f))
    }

    @Test
    fun scaleSurroundsAllValues() {
        assertThat(BatteryHistoryActivity.scale(listOf(21f, 34f))).containsExactly(20f, 25f, 30f, 35f).inOrder()
        assertThat(BatteryHistoryActivity.scale(listOf(25f, 25f))).containsExactly(25f, 30f, 35f).inOrder()
        assertThat(BatteryHistoryActivity.scale(listOf(-7f, 40f))).containsExactly(-10f, 0f, 10f, 20f, 30f, 40f).inOrder()
    }

    /** Any other job, such as an automatic export, used to prevent it. */
    @Test
    fun usageIsStillCollectedWhenThereAreOtherJobs() {
        val scheduler = app.getSystemService(JobScheduler::class.java)
        scheduler.schedule(JobInfo.Builder(1, ComponentName(app, "Other")).setMinimumLatency(1).build())
        background { EventLogRunnable(app).run() }
        assertThat(scheduler.getPendingJob(EventLogService.JOB_ID)).isNotNull()
    }

    private fun show(): BatteryHistoryActivity {
        val activity = Robolectric.buildActivity(BatteryHistoryActivity::class.java).setup().get()
        waitFor { text(activity, R.id.period).isNotEmpty() }
        return activity
    }

    private fun text(activity: BatteryHistoryActivity, id: Int) = activity.findViewById<TextView>(id).text.toString()

    private fun waitFor(condition: () -> Boolean) {
        repeat(100) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(30)
        }
        throw AssertionError("Not in time")
    }

    private fun fill() {
        // Only what is stored here is to be shown
        app.getSharedPreferences("battery", 0).edit().putBoolean("enabled", false).commit()
        val start = LocalDate.now().minusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        background {
            val database = HistoryDatabase.get(app)
            database.getBatteryDao().insert(listOf(
                BatteryReading(start + 60 * minute, 90, 200, false), BatteryReading(start + 120 * minute, 60, 300, true),
                BatteryReading(start + 180 * minute, 80, 300, true)
            ))
            database.close()
        }
    }

    @Test
    fun screenShowsEarlierDaysAndTheWeek() {
        fill()
        val activity = show()
        assertThat(activity.findViewById<View>(R.id.empty).visibility).isEqualTo(View.VISIBLE)
        assertThat(activity.findViewById<View>(R.id.next).isEnabled).isFalse()

        activity.findViewById<View>(R.id.previous).performClick()
        waitFor { text(activity, R.id.level_text).startsWith("Used 30%") }
        assertThat(text(activity, R.id.level_text)).isEqualTo("Used 30% · Charged 20% · Plugged in for 1h 0m")
        assertThat(text(activity, R.id.temperature_text)).isEqualTo("68.0 °F to 86.0 °F, 81.5 °F on average")
        assertThat(text(activity, R.id.selected)).endsWith("80% · 86.0 °F · plugged in")
        assertThat(activity.findViewById<View>(R.id.previous).isEnabled).isFalse()

        val chart = activity.findViewById<View>(R.id.level)
        chart.layout(0, 0, 1000, 500)
        chart.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 0f, 10f, 0))
        assertThat(text(activity, R.id.selected)).endsWith("90% · 68.0 °F")

        activity.findViewById<View>(R.id.next).performClick()
        waitFor { activity.findViewById<View>(R.id.empty).visibility == View.VISIBLE }
        activity.findViewById<View>(R.id.week).performClick()
        waitFor { activity.findViewById<View>(R.id.empty).visibility == View.GONE }
    }

    @Test
    fun unitFollowsTheRegionUnlessChosenInTheSettings() {
        assertThat(listOf("en-US", "en-GB", "de-DE", "en-US-u-mu-celsius", "de-DE-u-mu-fahrenhe").filter {
            BatteryHistoryActivity.usesFahrenheit(Locale.forLanguageTag(it))
        }).containsExactly("en-US", "de-DE-u-mu-fahrenhe")
    }

    @Test
    @Config(qualifiers = "de-rDE")
    fun degreesFollowTheRegion() {
        fill()
        val activity = show()
        activity.findViewById<View>(R.id.week).performClick()
        waitFor { text(activity, R.id.temperature_text).isNotEmpty() }
        assertThat(text(activity, R.id.temperature_text)).contains("°C")
    }
}
