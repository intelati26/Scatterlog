// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.SimpleUsageStat
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import godau.fynn.usagedirectplus.persistence.UsageInterval
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class CategoryActivityTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() { app.deleteDatabase(HistoryDatabase.DATABASE_NAME) }

    private fun open(section: Section): CategoryActivity {
        val activity = Robolectric.buildActivity(CategoryActivity::class.java, CategoryActivity.intent(app, section)).setup().get()
        repeat(100) {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.findViewById<ViewGroup>(R.id.list).childCount > 0) return activity
            Thread.sleep(50)
        }
        throw AssertionError("Data was not loaded")
    }

    private fun boxes(activity: CategoryActivity): List<CheckBox> {
        val list = activity.findViewById<ViewGroup>(R.id.list)
        return (0 until list.childCount).map { list.getChildAt(it).findViewById(R.id.shown) }
    }

    private fun names(activity: CategoryActivity): List<String> {
        val list = activity.findViewById<ViewGroup>(R.id.list)
        return (0 until list.childCount).map { list.getChildAt(it).findViewById<TextView>(R.id.name).text.toString() }
    }

    /** Two hours and a half of scrolling today, and one minute of something without a category. */
    @Before
    fun setUp() {
        val setup = Thread {
            HistoryDatabase.get(app).apply {
                val today = LocalDate.now()
                getUsageStatsDao().insert(listOf(
                    SimpleUsageStat(today.toEpochDay(), 9_000_000, "scroll", false), SimpleUsageStat(today.toEpochDay(), 60_000, "other", false)
                ))
                val morning = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                getUsageIntervalDao().insertNonOverlapping(listOf(
                    UsageInterval(morning, morning + 60_000, "scroll"), UsageInterval(morning + 7_200_000, morning + 7_260_000, "other")
                ))
                val dao = getCategoryDao()
                val id = dao.insert(StoredCategory(name = "Doomscroll", color = 1, position = 0))
                dao.setApps(id, dao.getApps().filter { it.applicationId == "scroll" }.map { it.appId })
                close()
            }
        }
        setup.start(); setup.join()
    }

    @Test
    fun allLinesAreShownUntilSwitchedOff() {
        assertThat(boxes(open(Section.TODAY)).map { it.visibility }.toSet()).containsExactly(View.GONE)

        val activity = open(Section.WEEK)
        assertThat(boxes(activity).map { it.isChecked }).containsExactly(true, true)
        boxes(activity)[0].performClick()
        assertThat(boxes(activity).map { it.isChecked }).containsExactly(false, true).inOrder()

        // The choice is remembered, and one tap brings everything back
        val reopened = open(Section.MONTH)
        assertThat(boxes(reopened).map { it.isChecked }).containsExactly(false, true).inOrder()
        reopened.findViewById<View>(R.id.all_lines).performClick()
        assertThat(boxes(reopened).map { it.isChecked }).containsExactly(true, true)
        reopened.findViewById<View>(R.id.all_lines).performClick()
        assertThat(boxes(reopened).map { it.isChecked }).containsExactly(false, false)
    }

    @Test
    fun everySectionShowsItsOwnContent() {
        for (section in listOf(Section.TODAY, Section.DAY, Section.WEEK, Section.MONTH, Section.TIME_OF_DAY)) {
            val activity = open(section)
            assertThat(names(activity)).containsExactly("Doomscroll", "Others")
            assertThat(activity.title.toString()).isEqualTo(app.getString(section.title))
        }
        assertThat(names(open(Section.CATEGORY))).containsExactly("scroll")
    }

    @Test
    fun sidebarIsAddedAroundTheContent() {
        val activity = open(Section.TODAY)
        val drawer = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        assertThat(drawer).isInstanceOf(androidx.drawerlayout.widget.DrawerLayout::class.java)
        val menu = ((drawer as ViewGroup).getChildAt(1) as com.google.android.material.navigation.NavigationView).menu
        assertThat(menu.size()).isEqualTo(Section.values().size)
        assertThat(menu.findItem(Section.TODAY.ordinal).isChecked).isTrue()
        menu.performIdentifierAction(Section.MONTH.ordinal, 0)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(activity.title.toString()).isEqualTo(app.getString(R.string.section_month))
        assertThat(menu.findItem(Section.MONTH.ordinal).isChecked).isTrue()
    }
}
