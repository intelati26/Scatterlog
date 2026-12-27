// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.tabs.TabLayout
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.SimpleUsageStat
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class CategoryActivityTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() { app.deleteDatabase(HistoryDatabase.DATABASE_NAME) }

    private fun open(): CategoryActivity {
        val activity = Robolectric.buildActivity(CategoryActivity::class.java).setup().get()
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

    @Test
    fun allLinesAreShownUntilSwitchedOff() {
        val setup = Thread {
            HistoryDatabase.get(app).apply {
                val today = LocalDate.now().toEpochDay()
                getUsageStatsDao().insert(listOf(SimpleUsageStat(today, 9_000_000, "scroll", false), SimpleUsageStat(today, 60_000, "other", false)))
                val dao = getCategoryDao()
                val id = dao.insert(StoredCategory(name = "Doomscroll", color = 1, position = 0))
                dao.setApps(id, dao.getApps().filter { it.applicationId == "scroll" }.map { it.appId })
                close()
            }
        }
        setup.start(); setup.join()

        val activity = open()
        assertThat(boxes(activity).map { it.visibility }.toSet()).containsExactly(View.GONE) // Today
        activity.findViewById<TabLayout>(R.id.tabs).getTabAt(2)!!.select()
        assertThat(boxes(activity).map { it.isChecked }).containsExactly(true, true)

        boxes(activity)[0].performClick()
        assertThat(boxes(activity).map { it.isChecked }).containsExactly(false, true).inOrder()

        // The choice is remembered, and one tap brings everything back
        val reopened = open()
        reopened.findViewById<TabLayout>(R.id.tabs).getTabAt(1)!!.select()
        assertThat(boxes(reopened).map { it.isChecked }).containsExactly(false, true).inOrder()
        reopened.findViewById<View>(R.id.all_lines).performClick()
        assertThat(boxes(reopened).map { it.isChecked }).containsExactly(true, true)
        reopened.findViewById<View>(R.id.all_lines).performClick()
        assertThat(boxes(reopened).map { it.isChecked }).containsExactly(false, false)
    }
}
