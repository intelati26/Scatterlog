// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.SimpleUsageStat
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredAppLimit
import godau.fynn.usagedirectplus.persistence.StoredCategory
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AppCategoriesActivityTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() { app.deleteDatabase(HistoryDatabase.DATABASE_NAME) }

    private fun <T> database(action: HistoryDatabase.() -> T): T {
        var result: Result<T>? = null
        Thread {
            val database = HistoryDatabase.get(app)
            result = runCatching { database.action() }
            database.close()
        }.apply { start(); join() }
        return result!!.getOrThrow()
    }

    private fun rows(activity: AppCategoriesActivity): List<View> {
        shadowOf(Looper.getMainLooper()).idle()
        val list = activity.findViewById<RecyclerView>(R.id.list)
        list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY))
        list.layout(0, 0, 1000, 2000)
        return (0 until list.childCount).map { list.getChildAt(it) }
    }

    private fun texts(activity: AppCategoriesActivity) = rows(activity).map {
        "${it.findViewById<TextView>(R.id.name).text}: ${it.findViewById<TextView>(R.id.category).text}"
    }

    private fun waitFor(activity: AppCategoriesActivity, vararg expected: String) {
        for (attempt in 0..100) {
            if (texts(activity) == expected.toList()) return
            Thread.sleep(50)
        }
        assertThat(texts(activity)).isEqualTo(expected.toList())
    }

    @Test
    fun anAppCanHaveItsOwnLimit() {
        database { getUsageStatsDao().insert(listOf(SimpleUsageStat(1, 1000, "a", false))) }
        val activity = Robolectric.buildActivity(AppCategoriesActivity::class.java).setup().get()
        waitFor(activity, "a: Others")
        val id = database { getCategoryDao().getApps() }.single { it.applicationId == "a" }.appId
        activity.setLimit(id, 30, 5)
        waitFor(activity, "a: Others, limit 30 minutes a day")
        assertThat(database { getCategoryDao().getAppLimits() }).containsExactly(StoredAppLimit(id, 30, 5))
        activity.setLimit(id, 0, 0)
        waitFor(activity, "a: Others")
    }

    @Test
    fun severalAppsCanBeMovedAtOnce() {
        val (first, second) = database {
            getUsageStatsDao().insert(listOf("a", "b", "c").map { SimpleUsageStat(1, 1000, it, false) } + SimpleUsageStat(1, 0, "never.used", false))
            val dao = getCategoryDao()
            val first = dao.insert(StoredCategory(name = "First", color = 1, position = 0))
            val second = dao.insert(StoredCategory(name = "Second", color = 2, position = 1))
            dao.setApps(first, dao.getApps().filter { it.applicationId != "c" }.map { it.appId })
            first to second
        }
        val activity = Robolectric.buildActivity(AppCategoriesActivity::class.java).setup().get()
        waitFor(activity, "a: First", "b: First", "c: Others")

        val move = activity.findViewById<TextView>(R.id.move)
        assertThat(move.visibility).isEqualTo(View.GONE)
        rows(activity)[0].findViewById<CheckBox>(R.id.selected).performClick()
        rows(activity)[2].findViewById<CheckBox>(R.id.selected).performClick()
        assertThat(move.visibility).isEqualTo(View.VISIBLE)
        assertThat(move.text.toString()).isEqualTo("Move 2 apps…")

        val ids = database { getCategoryDao().getApps() }.associate { it.applicationId to it.appId }
        activity.move(listOf(ids.getValue("a"), ids.getValue("c")), second)
        waitFor(activity, "a: Second", "b: First", "c: Second")
        assertThat(move.visibility).isEqualTo(View.GONE)
        activity.move(listOf(ids.getValue("b")), null)
        waitFor(activity, "a: Second", "b: Others", "c: Second")
        assertThat(database { getCategoryDao().getCategories() }.map { it.id }).containsExactly(first, second)

        activity.findViewById<EditText>(R.id.search).setText("B")
        waitFor(activity, "b: Others")
    }
}
