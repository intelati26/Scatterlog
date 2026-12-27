// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.app.AppOpsManager
import android.app.Application
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.SimpleUsageStat
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import godau.fynn.usagedirectplus.persistence.StoredCategoryLimit
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
class LimitTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val minute = 60_000L
    private var scrolled = 0L

    @After
    fun tearDown() { app.deleteDatabase(HistoryDatabase.DATABASE_NAME) }

    @Test
    fun alertsAtTheLimitAndThenAfterEachRepeat() {
        val tracker = LimitTracker(mapOf(1L to StoredCategoryLimit(1, 60, 15)))
        tracker.startDay(1, mapOf(1L to 59 * minute))
        assertThat(tracker.onUse(1, minute / 2)).isNull()
        assertThat(tracker.onUse(1, minute / 2)).isEqualTo(LimitTracker.Alert(1, 60 * minute, 60))
        assertThat(tracker.onUse(1, 14 * minute)).isNull()
        assertThat(tracker.onUse(1, minute)?.usedMillis).isEqualTo(75 * minute)
        assertThat(tracker.onUse(2, 500 * minute)).isNull()
    }

    @Test
    fun withoutRepeatAlertsOnceAndAgainTheNextDay() {
        val tracker = LimitTracker(mapOf(1L to StoredCategoryLimit(1, 10, 0)))
        tracker.startDay(1, emptyMap())
        assertThat(tracker.onUse(1, 10 * minute)).isNotNull()
        assertThat(tracker.onUse(1, 300 * minute)).isNull()
        tracker.startDay(2, emptyMap())
        assertThat(tracker.onUse(1, 9 * minute)).isNull()
        assertThat(tracker.onUse(1, minute)).isNotNull()
    }

    private fun prepareUsage(front: String) {
        shadowOf(app.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager)
            .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), app.packageName, AppOpsManager.MODE_ALLOWED)
        val usage = shadowOf(app.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager)
        val now = System.currentTimeMillis()
        val start = maxOf(now - 5 * minute, java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
        fun event(pkg: String, time: Long, type: Int) = usage.addEvent(
            org.robolectric.shadows.ShadowUsageStatsManager.EventBuilder.buildEvent()
                .setPackage(pkg).setClass("$pkg.Main").setTimeStamp(time).setEventType(type).build()
        )
        event("scroll", start, UsageEvents.Event.ACTIVITY_RESUMED)
        event("scroll", now - 2_000, UsageEvents.Event.ACTIVITY_PAUSED)
        event(front, now - 1_000, UsageEvents.Event.ACTIVITY_RESUMED)
        event("android", start, UsageEvents.Event.KEYGUARD_HIDDEN)
        event("android", now - 3_000, UsageEvents.Event.KEYGUARD_HIDDEN)
        scrolled = now - 2_000 - start
    }

    /** Runs the service with a scrolling app in front that is already over its limit of one minute. */
    private fun runService(front: String, overlay: Boolean, check: () -> Boolean): Boolean {
        val setup = Thread {
            HistoryDatabase.get(app).apply {
                getUsageStatsDao().insert(listOf(SimpleUsageStat(1, 1, "scroll", false), SimpleUsageStat(1, 1, "other", false)))
                val dao = getCategoryDao()
                val id = dao.insert(StoredCategory(name = "Doomscroll", color = 1, position = 0))
                dao.setApps(id, dao.getApps().filter { it.applicationId == "scroll" }.map { it.appId })
                dao.setLimit(StoredCategoryLimit(id, 1, 0))
                close()
            }
        }
        setup.start(); setup.join()
        ShadowSettings.setCanDrawOverlays(overlay)
        prepareUsage(front)

        val service = Robolectric.buildService(LimitService::class.java).create().startCommand(0, 1)
        try {
            repeat(30) {
                Thread.sleep(100)
                shadowOf(Looper.getMainLooper()).idle()
                if (check()) return true
            }
            return false
        } finally {
            service.destroy()
        }
    }

    private fun popup(): View? =
        Shadow.extract<ShadowWindowManagerImpl>(app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).views.lastOrNull()

    private fun alerts() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.size - 1

    @Test
    fun popupAppearsOverAnAppOfThatCategory() {
        var title: String? = null
        assertThat(runService("scroll", true) {
            title = popup()?.findViewById<TextView>(R.id.title)?.text?.toString(); title != null
        }).isTrue()
        assertThat(title).isEqualTo("Doomscroll")
        assertThat(popup()).isNull() // gone together with the service
    }

    @Test
    fun notificationShowsUsageAndChecks() {
        LimitService.setSummaryEnabled(app, true)
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java))
        var text: String? = null
        var title: String? = null
        assertThat(runService("other", true) {
            val extras = shown.allNotifications.singleOrNull()?.extras
            title = extras?.getCharSequence("android.title")?.toString()
            text = extras?.getCharSequence("android.text")?.toString()
            text != null
        }).isTrue()
        assertThat(text).isEqualTo("Checked device 2 times")
        assertThat(title).endsWith(" today")
    }

    @Test
    fun summaryCountsUsageOfAppsThatAreNotHidden() {
        prepareUsage("other")
        val all = TodaySummary.read(app, emptySet())
        val withoutHidden = TodaySummary.read(app, setOf("scroll"))
        assertThat(all.checks).isEqualTo(2)
        assertThat(all.usedMillis - withoutHidden.usedMillis).isEqualTo(scrolled)
        assertThat(scrolled).isGreaterThan(0)
    }

    @Test
    fun bedtimePopupAppearsInAnyApp() {
        val now = java.time.LocalTime.now()
        Bedtime(true, now.hour * 60 + now.minute, java.time.DayOfWeek.values().toSet(), 15).save(app)
        var title: String? = null
        assertThat(runService("other", true) {
            title = popup()?.findViewById<TextView>(R.id.title)?.text?.toString(); title != null
        }).isTrue()
        assertThat(title).isEqualTo("Time for bed")
        assertThat(Bedtime.lastReminder(app)).isNotNull()
    }

    @Test
    fun noPopupWhileUsingSomethingElse() {
        assertThat(runService("other", true) { popup() != null }).isFalse()
    }

    @Test
    fun notificationIsUsedWithoutThePopupPermission() {
        assertThat(runService("scroll", false) { alerts() == 1 }).isTrue()
        assertThat(popup()).isNull()
    }
}
