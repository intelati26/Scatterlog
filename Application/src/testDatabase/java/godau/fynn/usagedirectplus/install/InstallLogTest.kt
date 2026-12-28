// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.install

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.InstallEvent
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class InstallLogTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val database = Room.inMemoryDatabaseBuilder(app, HistoryDatabase::class.java).allowMainThreadQueries().build()

    @After
    fun tearDown() {
        database.close()
        app.deleteDatabase(HistoryDatabase.DATABASE_NAME)
    }

    private val self = InstallLog.Installed("self", 1, "Self")
    private val game = InstallLog.Installed("game", 100, "Game")
    private fun update(now: Long, vararg installed: InstallLog.Installed) =
        InstallLog.update(app, database, installed.toList(), now)

    private fun events() = database.getInstallEventDao().getAll().filter { it.applicationId != "self" }
    private fun event(time: Long, removed: Boolean, approximate: Boolean = false) =
        InstallEvent("game", time, removed, "Game", approximate, 0)

    @Test
    fun installsAreRecordedOnceWithTheirOwnTime() {
        update(5_000, self, game)
        update(6_000, self, game)
        assertThat(events()).containsExactly(event(100, false))
    }

    @Test
    fun missedRemovalAndReinstallAreNoticed() {
        update(5_000, self, game)
        update(6_000, self)
        update(7_000, self)
        update(9_000, self, game.copy(installedAt = 8_000))
        assertThat(events()).containsExactly(event(8_000, false), event(6_000, true, true), event(100, false)).inOrder()
        // Not a sign that everything has been removed
        update(10_000)
        assertThat(events()).hasSize(3)
    }

    @Test
    fun removalIsRecordedOnlyOnceWhoeverNoticesFirst() {
        update(5_000, self, game)
        InstallLog.onRemoved(app, database, "game", 5_500)
        update(6_000, self)
        assertThat(events()).containsExactly(event(5_500, true), event(100, false)).inOrder()

        update(9_000, self, game.copy(installedAt = 8_000))
        update(10_000, self)
        InstallLog.onRemoved(app, database, "game", 10_100)
        assertThat(events().filter { it.removed }).containsExactly(event(10_000, true, true), event(5_500, true)).inOrder()
    }

    /** It never was on this device, so it cannot be missing from it. */
    @Test
    fun importedInstallsDoNotCountAsRemoved() {
        database.getInstallEventDao().insert("game", 100, false, "Game")
        update(5_000, self)
        update(6_000, self)
        assertThat(events()).containsExactly(event(100, false))
    }

    private fun install(name: String, flags: Int) = shadowOf(app.packageManager).installPackage(PackageInfo().apply {
        packageName = name
        firstInstallTime = 1_000_000
        applicationInfo = ApplicationInfo().apply { packageName = name; this.flags = flags; nonLocalizedLabel = "Name of $name" }
    })

    @Test
    fun appsOfTheSystemAreLeftOut() {
        install("game", 0)
        install("phone", ApplicationInfo.FLAG_SYSTEM)
        InstallLog.sync(app, database)
        assertThat(database.getInstallEventDao().getAll().map { it.applicationId to it.label }).contains("game" to "Name of game")
        assertThat(database.getInstallEventDao().getAll().map { it.applicationId }).doesNotContain("phone")
    }

    private fun rows(activity: InstallHistoryActivity): List<String> {
        shadowOf(Looper.getMainLooper()).idle()
        val list = activity.findViewById<RecyclerView>(R.id.list)
        list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(3000, View.MeasureSpec.EXACTLY))
        list.layout(0, 0, 1000, 3000)
        return (0 until list.childCount).map { list.getChildAt(it) }.map {
            "${it.findViewById<TextView>(R.id.name).text}: ${it.findViewById<TextView>(R.id.category).text.split(" ").first()}"
        }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        repeat(100) {
            if (condition()) return
            Thread.sleep(50)
        }
        throw AssertionError("Not in time: $what")
    }

    @Test
    fun screenShowsRemovalsReportedBySystem() {
        install("game", 0)
        val activity = Robolectric.buildActivity(InstallHistoryActivity::class.java).setup().get()
        waitFor("install") { "Name of game: Installed" in rows(activity) }

        shadowOf(app.packageManager).removePackage("game")
        RemovalReceiver().onReceive(app, Intent(Intent.ACTION_PACKAGE_FULLY_REMOVED, Uri.parse("package:game")))
        val known = app.getSharedPreferences("installs", Application.MODE_PRIVATE)
        waitFor("removal") { "game" !in known.getStringSet("known", null).orEmpty() }

        val reopened = Robolectric.buildActivity(InstallHistoryActivity::class.java).setup().get()
        waitFor("both") { rows(reopened).containsAll(listOf("Name of game: Removed", "Name of game: Installed")) }
        reopened.findViewById<View>(R.id.removed).performClick()
        assertThat(rows(reopened)).containsExactly("Name of game: Removed")
    }
}
