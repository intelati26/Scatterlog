// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.notification

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Keeps the notifications of other apps, on this device only. See [NotificationDatabase]. */
object NotificationLog {

    private const val EXCLUDED = "excluded"

    private fun preferences(context: Context) = context.getSharedPreferences("notifications", Context.MODE_PRIVATE)

    fun isAllowed(context: Context) = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    fun settings(context: Context): Intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
            ComponentName(context, NotificationLogService::class.java).flattenToString()
        )
    } else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    /** Apps the user does not want to have recorded */
    fun getExcluded(context: Context): Set<String> = preferences(context).getStringSet(EXCLUDED, null).orEmpty().toSet()

    fun setExcluded(context: Context, applicationIds: Set<String>) =
        preferences(context).edit().putStringSet(EXCLUDED, applicationIds).apply()

    /** Call off the main thread. */
    internal fun record(context: Context, posted: StatusBarNotification) {
        if (posted.packageName == context.packageName || posted.packageName in getExcluded(context)) return
        val notification = read(posted, label(context, posted.packageName)) ?: return
        NotificationDatabase.get(context).getDao().add(notification)
    }

    /** @return null for those that only show that something is going on, such as music, navigation or a download */
    internal fun read(posted: StatusBarNotification, label: String): StoredNotification? {
        val notification = posted.notification
        val extras = notification.extras
        val status = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_GROUP_SUMMARY
        if (notification.flags and status != 0 || notification.category == Notification.CATEGORY_TRANSPORT) return null
        if (extras.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 || extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) return null
        fun text(name: String) = extras.getCharSequence(name)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val title = text(Notification.EXTRA_TITLE).orEmpty()
        val text = text(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n")?.takeIf { it.isNotBlank() }
            ?: text(Notification.EXTRA_TEXT).orEmpty()
        if (title.isEmpty() && text.isEmpty()) return null
        return StoredNotification(0, posted.postTime, posted.packageName, label, posted.key, title, text)
    }

    fun label(context: Context, applicationId: String): String = try {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(applicationId, 0)).toString() }
    } catch (e: PackageManager.NameNotFoundException) {
        applicationId
    }
}

/** Android runs this for as long as the user allows access to notifications. */
class NotificationLogService : NotificationListenerService() {

    // One after the other, to notice what is already there
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    override fun onListenerConnected() {
        // Those that arrived before, or while this was not running
        val active = try { activeNotifications } catch (e: RuntimeException) { null }
        active.orEmpty().sortedBy { it.postTime }.forEach(::record)
    }

    override fun onNotificationPosted(posted: StatusBarNotification) = record(posted)

    private fun record(posted: StatusBarNotification) {
        scope.launch {
            try {
                NotificationLog.record(applicationContext, posted)
            } catch (e: RuntimeException) {
                // Only the kind of error, as the system log is not the place for what notifications say
                Log.e("NotificationLogService", "Could not record a notification: ${e.javaClass.simpleName}")
            }
        }
    }
}
