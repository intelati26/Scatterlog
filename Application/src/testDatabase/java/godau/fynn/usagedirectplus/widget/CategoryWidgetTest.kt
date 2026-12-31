// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.widget

import android.app.AppOpsManager
import android.app.Application
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.SimpleUsageStat
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredAppLimit
import godau.fynn.usagedirectplus.persistence.StoredCategory
import godau.fynn.usagedirectplus.persistence.StoredCategoryLimit
import godau.fynn.usagedirectplus.widget.TodayWidgetProvider.Companion.rowCount
import godau.fynn.usagedirectplus.widget.TodayWidgetProvider.Row
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowUsageStatsManager
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class CategoryWidgetTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val minute = 60_000L

    @After
    fun tearDown() { app.deleteDatabase(HistoryDatabase.DATABASE_NAME) }

    private fun show(rows: List<Row>, count: Int): Pair<View, List<String>> {
        val view = CategoryWidgetProvider().views(app, rows, count).apply(app, FrameLayout(app))
        val list = view.findViewById<ViewGroup>(R.id.widget_rows)
        return view to (0 until list.childCount).map { list.getChildAt(it) }.map {
            "${it.findViewById<TextView>(R.id.widget_name).text}: ${it.findViewById<TextView>(R.id.widget_time).text}"
        }
    }

    @Test
    fun totalIncludesCategoriesThatDoNotFit() {
        val rows = listOf(
            Row("Games", 1, 70 * minute, 90), Row("Web", 2, 20 * minute, null), Row("Others", null, 10 * minute, null)
        )
        val (view, shown) = show(rows, 2)
        assertThat(shown).containsExactly("Games: 1h 10m of 1h 30m", "Web: 20 minutes").inOrder()
        assertThat(view.findViewById<TextView>(R.id.widget_total).text.toString()).isEqualTo("1h 40m today")
        assertThat(view.findViewById<View>(R.id.widget_empty).visibility).isEqualTo(View.GONE)
        assertThat(show(emptyList(), 2).first.findViewById<View>(R.id.widget_empty).visibility).isEqualTo(View.VISIBLE)
    }

    @Test
    fun shortUsageIsNotShownAsNone() {
        assertThat(show(listOf(Row("Web", 2, minute, null), Row("Games", 1, 5_000, 90)), 2).second)
            .containsExactly("Web: 1 minute", "Games: < 1 minute of 1h 30m").inOrder()
    }

    /** The launcher shows nothing if a preview has a view that widgets do not support. */
    @Test
    fun previewsCanBeShownByTheLauncher() {
        for (layout in listOf(R.layout.widget_apps_preview, R.layout.widget_categories_preview)) {
            assertThat(android.widget.RemoteViews(app.packageName, layout).apply(app, FrameLayout(app))).isNotNull()
        }
    }

    @Test
    fun moreRowsOnATallerWidget() {
        assertThat(listOf(0, 40, 150, 2000).map { rowCount(it) }).containsExactly(3, 1, 3, 10).inOrder()
    }

    @Test
    fun usageIsReadFromTheEventLog() {
        val access = shadowOf(app.getSystemService(AppOpsManager::class.java))
        fun allow(mode: Int) = access.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName, mode)
        val usage = shadowOf(app.getSystemService(UsageStatsManager::class.java))
        val start = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun session(name: String, from: Long, to: Long) {
            for ((time, type) in listOf(from to UsageEvents.Event.ACTIVITY_RESUMED, to to UsageEvents.Event.ACTIVITY_PAUSED)) usage.addEvent(
                ShadowUsageStatsManager.EventBuilder.buildEvent().setPackage(name).setClass("$name.Main")
                    .setTimeStamp(start + time * minute).setEventType(type).build()
            )
        }
        session("game", 1, 6)
        session("other", 6, 8)
        session("secret", 8, 20)
        val now = start + 30 * minute
        var rows: List<Row> = emptyList()
        var apps: List<Row> = emptyList()
        var denied: List<Row>? = null
        var failure: Throwable? = null
        Thread {
            HistoryDatabase.get(app).apply {
                getUsageStatsDao().insert(listOf(SimpleUsageStat(1, 1, "game", false), SimpleUsageStat(1, 1, "secret", true)))
                val dao = getCategoryDao()
                val id = dao.insert(StoredCategory(name = "Games", color = 7, position = 0))
                dao.insert(StoredCategory(name = "Unused", color = 8, position = 1))
                dao.setApps(id, dao.getApps().filter { it.applicationId == "game" }.map { it.appId })
                dao.setLimit(StoredCategoryLimit(id, 60, 0))
                dao.setAppLimit(StoredAppLimit(dao.getApps().first { it.applicationId == "game" }.appId, 45, 0))
                close()
            }
            allow(AppOpsManager.MODE_ALLOWED)
            rows = CategoryWidgetProvider().load(app, now)
            apps = AppsWidgetProvider().load(app, now)
            allow(AppOpsManager.MODE_IGNORED)
            denied = CategoryWidgetProvider().load(app, now)
        }.apply { setUncaughtExceptionHandler { _, e -> failure = e }; start(); join() }
        assertThat(failure).isNull()
        assertThat(rows).containsExactly(Row("Games", 7, 5 * minute, 60), Row("Others", null, 2 * minute, null)).inOrder()
        assertThat(denied).isEmpty()
        assertThat(apps.map { it.copy(icon = null) })
            .containsExactly(Row("game", null, 5 * minute, 45), Row("other", null, 2 * minute, null)).inOrder()
        val row = AppsWidgetProvider().views(app, apps, 1).apply(app, FrameLayout(app)).findViewById<ViewGroup>(R.id.widget_rows)
        assertThat(row.childCount).isEqualTo(1)
        assertThat(row.findViewById<View>(R.id.widget_icon).visibility).isEqualTo(View.VISIBLE)
        assertThat(row.findViewById<View>(R.id.widget_swatch).visibility).isEqualTo(View.GONE)
    }
}
