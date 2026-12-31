// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.app.AppOpsManager
import android.app.Application
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Chronometer
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.SimpleUsageStat
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredAppLimit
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
    private val one = LimitTarget.category(1)

    @After
    fun tearDown() { app.deleteDatabase(HistoryDatabase.DATABASE_NAME) }

    @Test
    fun alertsAtTheLimitAndThenAfterEachRepeat() {
        val tracker = LimitTracker(mapOf(one to Limit.minutes(60, 15)))
        tracker.startDay(1, mapOf(one to 59 * minute))
        assertThat(tracker.onUse(one, minute / 2)).isNull()
        assertThat(tracker.onUse(one, minute / 2)).isEqualTo(LimitTracker.Alert(one, 60 * minute, Limit.minutes(60, 15)))
        assertThat(tracker.onUse(one, 14 * minute)).isNull()
        assertThat(tracker.onUse(one, minute)?.used).isEqualTo(75 * minute)
        assertThat(tracker.onUse(LimitTarget.category(2), 500 * minute)).isNull()
    }

    @Test
    fun withoutRepeatAlertsOnceAndAgainTheNextDay() {
        val tracker = LimitTracker(mapOf(one to Limit.minutes(10, 0)))
        tracker.startDay(1, emptyMap())
        assertThat(tracker.onUse(one, 10 * minute)).isNotNull()
        assertThat(tracker.onUse(one, 300 * minute)).isNull()
        tracker.startDay(2, emptyMap())
        assertThat(tracker.onUse(one, 9 * minute)).isNull()
        assertThat(tracker.onUse(one, minute)).isNotNull()
    }

    @Test
    fun checksAreCountedAndMutedTargetsStaySilent() {
        val tracker = LimitTracker(DeviceLimits(60, 5, 3, 2).toMap())
        tracker.startDay(1, emptyMap(), mapOf(LimitTarget.DEVICE to LimitTracker.MUTED))
        assertThat((1L..7L).filter { tracker.onTotal(LimitTarget.CHECKS, it) != null }).containsExactly(3L, 5L, 7L)
        assertThat(tracker.onUse(LimitTarget.DEVICE, 300 * minute)).isNull()
        tracker.startDay(2, emptyMap())
        assertThat(tracker.onUse(LimitTarget.DEVICE, 60 * minute)).isNotNull()
    }

    @Test
    fun mutingIsRememberedForTheDay() {
        val today = java.time.LocalDate.now().toEpochDay()
        val target = LimitTarget.app("com.example.scroll")
        LimitService.mute(app, listOf(target))
        LimitService.mute(app, listOf(LimitTarget.DEVICE))
        assertThat(LimitService.loadAlerts(app, today))
            .containsExactly(target, LimitTracker.MUTED, LimitTarget.DEVICE, LimitTracker.MUTED)
        assertThat(LimitService.loadAlerts(app, today + 1)).isEmpty()
    }

    @Test
    fun snoozedReminderComesBackWhenTheTimeIsOver() {
        // Once a day, but snoozing it means wanting another one
        val tracker = LimitTracker(mapOf(one to Limit.minutes(10, 0)), mapOf(one to 50 * minute))
        tracker.startDay(1, mapOf(one to 12 * minute), mapOf(one to 10 * minute))
        assertThat(tracker.onUse(one, minute, 49 * minute)).isNull()
        assertThat(tracker.onUse(one, minute, 50 * minute)?.used).isEqualTo(14 * minute)
        assertThat(tracker.snoozed).isEmpty()
        assertThat(tracker.onUse(one, 100 * minute, 200 * minute)).isNull()
    }

    @Test
    fun silencingForTheDayReplacesSnoozing() {
        val today = java.time.LocalDate.now().toEpochDay()
        LimitService.snooze(app, listOf(one, LimitTarget.DEVICE, LimitTarget.BEDTIME), 15, now = 1_000)
        assertThat(LimitService.loadSnoozed(app).values.toSet()).containsExactly(1_000 + 15 * minute)
        LimitService.mute(app, listOf(one))
        assertThat(LimitService.loadSnoozed(app).keys).containsExactly(LimitTarget.DEVICE, LimitTarget.BEDTIME)
        assertThat(LimitService.loadAlerts(app, today)).containsExactly(one, LimitTracker.MUTED)
    }

    /** It has no end yet, and Android does not tell whose process is in front. */
    @Test
    fun sessionInProgressCounts() {
        prepareUsage("other")
        val now = System.currentTimeMillis() + 10 * minute
        assertThat(TodaySummary.sessions(app, now).filter { it.packageName == "other" }.sumOf { it.endTime - it.beginTime })
            .isAtLeast(10 * minute)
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
    private fun runService(
        front: String, overlay: Boolean, repeatMinutes: Int = 0, more: HistoryDatabase.() -> Unit = {}, check: () -> Boolean
    ): Boolean {
        val setup = Thread {
            HistoryDatabase.get(app).apply {
                getUsageStatsDao().insert(listOf(SimpleUsageStat(1, 1, "scroll", false), SimpleUsageStat(1, 1, "other", false)))
                val dao = getCategoryDao()
                val id = dao.insert(StoredCategory(name = "Doomscroll", color = 1, position = 0))
                dao.setApps(id, dao.getApps().filter { it.applicationId == "scroll" }.map { it.appId })
                dao.setLimit(StoredCategoryLimit(id, 1, repeatMinutes))
                more()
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

    private fun text(id: Int) = popup()?.findViewById<TextView>(id)?.takeIf { it.visibility == View.VISIBLE }?.text?.toString()

    @Test
    fun appAndDeviceShareOnePopup() {
        DeviceLimits(1, 0, 2, 0).save(app)
        var title: String? = null
        var lines: List<String> = emptyList()
        var mute: String? = null
        assertThat(runService("scroll", true, more = {
            getCategoryDao().run { setAppLimit(StoredAppLimit(getApps().first { it.applicationId == "scroll" }.appId, 1, 0)) }
        }) {
            title = text(R.id.title)
            lines = text(R.id.text)?.split("\n").orEmpty()
            mute = text(R.id.mute)
            title != null
        }).isTrue()
        assertThat(title).isEqualTo("scroll")
        assertThat(lines).hasSize(4)
        assertThat(lines[1]).startsWith("Doomscroll: ")
        assertThat(lines[2]).startsWith("Time on this device: ")
        assertThat(lines[3]).isEqualTo("Device checks: Checked 2 times today. Your limit is 2.")
        assertThat(mute).isNull() // none of them would come again anyway
    }

    /** The second one used to replace the first, even if that had come only a second before. */
    @Test
    fun unreadReminderStaysWhenAnotherOneComes() {
        ShadowSettings.setCanDrawOverlays(true)
        val muted = ArrayList<String>()
        val popup = LimitPopup(app)
        popup.show("Device", "one hour", 1, "Mute" to { muted += "Device"; Unit })
        popup.show("Game", "ten minutes", 2)
        assertThat(text(R.id.title)).isEqualTo("Game")
        assertThat(text(R.id.text)).isEqualTo("ten minutes\nDevice: one hour")
        popup.show("Device", "two hours", 1, "Mute" to { muted += "Device"; Unit })
        assertThat(text(R.id.text)).isEqualTo("two hours\nGame: ten minutes")
        popup()!!.findViewById<View>(R.id.mute).performClick()
        assertThat(muted).containsExactly("Device")
        assertThat(popup()).isNull()

        popup.show("Game", "an hour", 2)
        assertThat(text(R.id.text)).isEqualTo("an hour")
        popup.dismiss()
    }

    @Test
    fun repeatedReminderCanBeSilenced() {
        assertThat(runService("scroll", true, repeatMinutes = 5) {
            val shown = text(R.id.mute) == "Not again today"
            if (shown) popup()!!.findViewById<View>(R.id.mute).performClick()
            shown
        }).isTrue()
        val sent = generateSequence { shadowOf(app).nextStartedService }.first { it.hasExtra("mute") }
        Robolectric.buildService(LimitService::class.java, sent).create().startCommand(0, 2).destroy()
        assertThat(LimitService.loadAlerts(app, java.time.LocalDate.now().toEpochDay()).values).containsExactly(LimitTracker.MUTED)
    }

    @Test
    fun reminderCanBeSnoozedForAChosenTime() {
        assertThat(runService("scroll", true) { text(R.id.snooze) != null }).isTrue()
        val popup = LimitPopup(app)
        val chosen = ArrayList<Int>()
        popup.show("Game", "an hour", 1) { chosen += it }
        val view = popup()!!
        view.findViewById<View>(R.id.snooze).performClick()
        assertThat(view.findViewById<View>(R.id.silence).visibility).isEqualTo(View.GONE)
        val durations = view.findViewById<ViewGroup>(R.id.durations)
        assertThat((0 until durations.childCount).map { (durations.getChildAt(it) as TextView).text.toString() })
            .containsExactly("15 minutes", "30 minutes", "1 hour", "2 hours", "4 hours").inOrder()
        durations.getChildAt(2).performClick()
        assertThat(chosen).containsExactly(60)
        assertThat(popup()).isNull()
    }

    @Test
    fun notificationHasButtonsForEachChoice() {
        val manager = app.getSystemService(NotificationManager::class.java)
        var actions: List<android.app.Notification.Action> = emptyList()
        assertThat(runService("scroll", false, repeatMinutes = 5) {
            actions = shadowOf(manager).allNotifications.flatMap { it.actions?.toList().orEmpty() }
            actions.isNotEmpty()
        }).isTrue()
        assertThat(actions.map { it.title.toString() }).containsExactly("Not for 15 minutes", "Not for 1 hour", "Not again today").inOrder()
        assertThat(actions.map { shadowOf(it.actionIntent).savedIntent.getIntExtra("minutes", -1) }).containsExactly(15, 60, 0).inOrder()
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
        val now = System.currentTimeMillis()
        val all = TodaySummary.read(app, emptySet(), now)
        val withoutHidden = TodaySummary.read(app, setOf("scroll"), now)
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

    private fun timer() = popup() as? Chronometer

    @Test
    fun timerShowsTodaysTimeInTheAppInUse() {
        LimitService.setTimerEnabled(app, true)
        var used = 0L
        assertThat(runService("other", true) {
            timer()?.let { used = SystemClock.elapsedRealtime() - it.base }; timer() != null
        }).isTrue()
        assertThat(used).isIn(Range.closed(1_000L, 30_000L)) // not the five minutes of the other app
        assertThat(timer()).isNull() // gone together with the service
    }

    /** The service keeps running for the notification, so its end does not take the timer away. */
    @Test
    fun timerDisappearsWhenTurnedOff() {
        LimitService.setSummaryEnabled(app, true)
        LimitService.setTimerEnabled(app, true)
        assertThat(runService("other", true) { timer() != null }).isTrue()
        ShadowSettings.setCanDrawOverlays(true)
        val service = Robolectric.buildService(LimitService::class.java).create().startCommand(0, 1)
        fun waitFor(condition: () -> Boolean) = (1..50).any {
            Thread.sleep(100)
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        try {
            assertThat(waitFor { timer() != null }).isTrue()
            LimitService.setTimerEnabled(app, false)
            service.startCommand(0, 2)
            assertThat(waitFor { timer() == null }).isTrue()
            assertThat(shadowOf(service.get()).isStoppedBySelf).isFalse()
        } finally {
            service.destroy()
        }
    }

    @Test
    fun noTimerForHiddenAppsOrWithoutThePermission() {
        LimitService.setTimerEnabled(app, true)
        assertThat(runService("other", false) { popup() != null }).isFalse()
        assertThat(runService("other", true, more = {
            getUsageStatsDao().markHidden(SimpleUsageStat(1, 1, "other", false))
        }) { popup() != null }).isFalse()
    }

    @Test
    fun noTimerOnTheHomeScreen() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        shadowOf(app.packageManager).addResolveInfoForIntent(home, ResolveInfo().apply {
            activityInfo = ActivityInfo().apply { packageName = "other"; name = "other.Main" }
        })
        LimitService.setTimerEnabled(app, true)
        assertThat(runService("other", true) { popup() != null }).isFalse()
    }

    @Test
    fun timerStaysWhereItWasDraggedTo() {
        ShadowSettings.setCanDrawOverlays(true)
        val timer = FloatingTimer(app)
        timer.show("game", 65_000)
        val view = timer()!!
        assertThat(view.text.toString()).isEqualTo("01:05")
        val base = view.base
        timer.show("game", 66_000) // rounding, not another app
        assertThat(view.base).isEqualTo(base)
        timer.show("web", 66_000)
        assertThat(view.text.toString()).isEqualTo("01:06")
        timer.show("web", 3_600_000)
        assertThat(view.text.toString()).isEqualTo("1:00:00")

        fun touch(action: Int, x: Float, y: Float) = view.dispatchTouchEvent(MotionEvent.obtain(0, 0, action, x, y, 0))
        fun position() = (timer()!!.layoutParams as WindowManager.LayoutParams).let { it.x to it.y }
        touch(MotionEvent.ACTION_DOWN, 300f, 100f)
        touch(MotionEvent.ACTION_MOVE, 200f, 180f)
        touch(MotionEvent.ACTION_UP, 200f, 180f)
        val moved = position()
        assertThat(shadowOf(app).nextStartedActivity).isNull()
        timer.hide()
        assertThat(timer()).isNull()
        timer.show("web", 0)
        assertThat(position()).isEqualTo(moved)
        assertThat(moved.first).isEqualTo(app.resources.displayMetrics.widthPixels - view.width - 100)

        timer()!!.performClick()
        assertThat(shadowOf(app).nextStartedActivity).isNotNull()
        timer.hide()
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
