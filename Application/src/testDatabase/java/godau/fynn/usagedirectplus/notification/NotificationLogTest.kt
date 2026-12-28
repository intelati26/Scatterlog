// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.notification

import android.app.Application
import android.app.Notification
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.persistence.CsvExport
import godau.fynn.usagedirectplus.persistence.Export
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
class NotificationLogTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val minute = 60_000L

    @After
    fun tearDown() {
        NotificationDatabase.closeForTest()
        NotificationDatabase.file(app).delete()
        app.deleteDatabase(HistoryDatabase.DATABASE_NAME)
    }

    private fun <T> background(action: () -> T): T = CompletableFuture.supplyAsync { action() }.get()

    private fun posted(
        title: String?, text: String?, time: Long = 1_000, app: String = "chat", id: Int = 1,
        change: Notification.Builder.() -> Unit = {}
    ) = StatusBarNotification(
        app, app, id, null, 10_001, 0, 0,
        Notification.Builder(this.app, "channel").setContentTitle(title).setContentText(text).apply(change).build(),
        Process.myUserHandle(), time
    )

    private fun record(vararg notifications: StatusBarNotification) =
        background { notifications.forEach { NotificationLog.record(app, it) } }

    private fun find(query: String = "") = background { NotificationDatabase.get(app).getDao().find(query, 100) }

    @Test
    fun keepsMessagesButNotWhatOnlyShowsAStatus() {
        fun read(posted: StatusBarNotification) = NotificationLog.read(posted, "Chat")
        assertThat(read(posted(" Ada ", "Hello"))!!.run { listOf(applicationId, label, title, text) })
            .containsExactly("chat", "Chat", "Ada", "Hello").inOrder()
        assertThat(read(posted("Ada", "Hel…") { style = Notification.BigTextStyle().bigText("Hello there") })!!.text)
            .isEqualTo("Hello there")
        assertThat(read(posted("2 new", null) { style = Notification.InboxStyle().addLine("One").addLine("Two") })!!.text)
            .isEqualTo("One\nTwo")
        assertThat(listOf(
            posted(null, " "), posted("Playing", "Song") { setOngoing(true) },
            posted("Saving", "File") { setProgress(100, 5, false) }, posted("Chat", "3 chats") { setGroup("g").setGroupSummary(true) },
            posted("Song", "Band") { setCategory(Notification.CATEGORY_TRANSPORT) }
        ).mapNotNull(::read)).isEmpty()
    }

    @Test
    fun updatesWithoutAnythingNewAreLeftOutButNotTheReminderOfAnotherDay() {
        record(
            posted("Ada", "Hello", 0), posted("Ada", "Hello", minute), posted("Ada", "Bye", 2 * minute),
            posted("Ada", "Bye", 2 * minute, id = 2), posted("Ada", "Bye", 60 * minute)
        )
        assertThat(find().map { it.timestamp / minute to it.text })
            .containsExactly(60L to "Bye", 2L to "Bye", 2L to "Bye", 0L to "Hello").inOrder()
    }

    @Test
    fun ownAndExcludedAppsAreNotRecorded() {
        NotificationLog.setExcluded(app, setOf("bank"))
        record(posted("Balance", "0", app = "bank"), posted("Limit", "Reached", app = app.packageName), posted("Ada", "Hi"))
        assertThat(find().map { it.applicationId }).containsExactly("chat")
    }

    @Test
    fun searchTakesTheTextLiterally() {
        record(posted("Ada", "100% sure"), posted("Bob", "1000 things", id = 2))
        assertThat(find("100%").map { it.title }).containsExactly("Ada")
        assertThat(find("BOB").map { it.title }).containsExactly("Bob")
        assertThat(find("chat")).hasSize(2)
    }

    /** Android backs up neither to the cloud nor to another device what is in this directory. */
    @Test
    fun fileIsWhereAndroidMakesNoBackups() {
        record(posted("Ada", SECRET))
        val containing = app.dataDir.walk().filter { it.isFile && SECRET in it.readText(Charsets.ISO_8859_1) }.toList()
        assertThat(containing).containsExactly(NotificationDatabase.file(app))
        assertThat(NotificationDatabase.file(app).parentFile).isEqualTo(app.noBackupFilesDir)
    }

    @Test
    fun noExportContainsNotifications() {
        record(posted("Ada", SECRET, app = "com.secret.sender"))
        val folder = File(app.cacheDir, "exports").apply { mkdirs() }
        background {
            HistoryDatabase.get(app).apply { openHelper.writableDatabase; close() }
            val directory = DocumentFile.fromFile(folder)
            Export.exportToDirectory(app, directory, false)
            CsvExport.exportToDirectory(app, directory)
        }
        val files = folder.listFiles()!!
        assertThat(files).hasLength(2)
        for (file in files) {
            val contents = if (file.readBytes().take(2) == "PK".toByteArray().toList()) {
                ZipInputStream(file.inputStream()).use { zip -> generateSequence { zip.nextEntry }.map { zip.readBytes() }.toList() }
            } else listOf(file.readBytes())
            for (bytes in contents) {
                assertThat(bytes).isNotEmpty()
                assertThat(bytes.toString(Charsets.ISO_8859_1)).doesNotContain(SECRET)
                assertThat(bytes.toString(Charsets.ISO_8859_1)).doesNotContain("com.secret.sender")
            }
        }
    }

    @Test
    fun deletedNotificationsAreGoneFromTheFile() {
        record(posted("Ada", SECRET), posted("Bob", "Hi", app = "mail"))
        background { NotificationDatabase.get(app).getDao().deleteApp("chat") }
        assertThat(find().map { it.title }).containsExactly("Bob")
        NotificationDatabase.closeForTest()
        assertThat(NotificationDatabase.file(app).readText(Charsets.ISO_8859_1)).doesNotContain(SECRET)
    }

    private fun titles(activity: NotificationHistoryActivity): List<String> {
        shadowOf(Looper.getMainLooper()).idle()
        val list = activity.findViewById<RecyclerView>(R.id.list)
        list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(3000, View.MeasureSpec.EXACTLY))
        list.layout(0, 0, 1000, 3000)
        return (0 until list.childCount).map { list.getChildAt(it).findViewById<TextView>(R.id.title).text.toString() }
    }

    private fun waitFor(condition: () -> Boolean) {
        repeat(100) {
            if (condition()) return
            Thread.sleep(30)
        }
        throw AssertionError("Not in time")
    }

    @Test
    fun screenAsksForAccessAndSearches() {
        record(posted("Ada", "Hello"), posted("Bob", "Hi", 2_000, id = 2))
        val activity = Robolectric.buildActivity(NotificationHistoryActivity::class.java).setup().get()
        assertThat(activity.findViewById<View>(R.id.setup).visibility).isEqualTo(View.VISIBLE)
        waitFor { titles(activity) == listOf("Bob", "Ada") }
        activity.findViewById<EditText>(R.id.search).setText("hell")
        waitFor { titles(activity) == listOf("Ada") }

        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "${app.packageName}/.Service")
        val allowed = Robolectric.buildActivity(NotificationHistoryActivity::class.java).setup().get()
        assertThat(allowed.findViewById<View>(R.id.setup).visibility).isEqualTo(View.GONE)
    }

    private companion object {
        const val SECRET = "the code is 493817"
    }
}
