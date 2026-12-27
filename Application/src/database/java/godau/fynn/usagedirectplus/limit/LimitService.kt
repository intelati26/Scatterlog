// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.category.CategoryActivity
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import godau.fynn.usagedirectplus.wrapper.EventLogWrapper
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Watches which app is in front while the screen is on, and shows a popup over it once its
 * category is over the daily limit. Also shows the bedtime reminder. Runs only while a
 * limit or a bedtime is set or the user wants today's usage as a notification, which is what its permanent notification shows.
 */
class LimitService : Service() {

    private class Setup(
        val tracker: LimitTracker,
        val categories: Map<Long, StoredCategory>,
        val categoryOfApp: Map<String, Long>,
        val hiddenApps: Set<String>,
        val bedtime: Bedtime
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watching: Job? = null
    private lateinit var popup: LimitPopup

    @Volatile
    private var summaryDue = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> watch()
                // Another check of the device to count
                Intent.ACTION_USER_PRESENT -> summaryDue = 0
                else -> {
                    watching?.cancel()
                    popup.dismiss()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        popup = LimitPopup(this)
        createChannels(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(ONGOING_ID, ongoingNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ONGOING_ID, ongoingNotification())
        }
        ContextCompat.registerReceiver(
            this, screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON).apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Also how changed limits arrive: watching starts over with the new ones
        if (getSystemService(PowerManager::class.java).isInteractive) watch()
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(screenReceiver)
        scope.cancel()
        popup.dismiss()
        super.onDestroy()
    }

    private fun watch() {
        watching?.cancel()
        watching = scope.launch {
            val setup = load()
            if (setup == null) {
                stopSelf()
                return@launch
            }
            summaryDue = 0
            val events = getSystemService(UsageStatsManager::class.java)
            // An app opened long ago has its event far back, so the first look goes further
            var since = System.currentTimeMillis() - 6 * 60 * 60_000L
            var front: String? = null
            var lastTick = SystemClock.elapsedRealtime()

            while (isActive) {
                val today = LocalDate.now().toEpochDay()
                if (today != setup.tracker.day) setup.tracker.startDay(today, emptyMap())

                val now = System.currentTimeMillis()
                // A little overlap, as events can be logged late
                front = frontApp(events, since - 2_000, now, front)
                since = now

                val tick = SystemClock.elapsedRealtime()
                val category = front?.let(setup.categoryOfApp::get)
                val alert = category?.let { setup.tracker.onUse(it, tick - lastTick) }
                lastTick = tick
                if (alert != null) {
                    saveAlerts(setup.tracker)
                    withContext(Dispatchers.Main) { show(alert, setup.categories.getValue(alert.categoryId)) }
                }
                remindOfBedtime(setup.bedtime, now)
                if (tick >= summaryDue) {
                    summaryDue = tick + SUMMARY_INTERVAL
                    getSystemService(NotificationManager::class.java)
                        .notify(ONGOING_ID, ongoingNotification(TodaySummary.read(this@LimitService, setup.hiddenApps)))
                }
                delay(INTERVAL)
            }
        }
    }

    private fun load(): Setup? {
        if (!UsageStatsManagerWrapper.isPermissionGranted(this)) return null
        val database = HistoryDatabase.get(this)
        try {
            val dao = database.getCategoryDao()
            val limits = dao.getLimits().associateBy { it.categoryId }
            if (limits.isEmpty() && !isNeededWithoutLimits(this)) return null
            val categoryOfApp = HashMap<String, Long>()
            for (app in dao.getApps()) app.categoryId?.let { categoryOfApp[app.applicationId] = it }

            val today = LocalDate.now().toEpochDay()
            val used = HashMap<Long, Long>()
            for (stat in EventLogWrapper(this).getForegroundStatsByDay(today)) {
                val category = categoryOfApp[stat.packageName] ?: continue
                used[category] = (used[category] ?: 0L) + stat.endTime - stat.beginTime
            }
            val tracker = LimitTracker(limits)
            tracker.startDay(today, used, loadAlerts(today))
            return Setup(tracker, dao.getCategories().associateBy { it.id }, categoryOfApp,
                database.getUsageStatsDao().getHiddenApps().toSet(), Bedtime.load(this))
        } catch (e: RuntimeException) {
            Log.e("LimitService", "Could not load limits", e)
            return null
        } finally {
            database.close()
        }
    }

    private fun show(alert: LimitTracker.Alert, category: StoredCategory) {
        val minutes = alert.usedMillis / 60_000
        val title = category.name
        val text = getString(
            R.string.limit_popup_text, formatMinutes(this, minutes), formatMinutes(this, alert.limitMinutes.toLong())
        )
        show(category.id.toInt(), title, text, category.color)
    }

    private suspend fun remindOfBedtime(bedtime: Bedtime, now: Long) {
        val time = LocalDateTime.now()
        if (!bedtime.isDue(time, now, Bedtime.lastReminder(this))) return
        // A screen that only lights up for a notification is not someone staying up
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        Bedtime.setLastReminder(this, bedtime.nightAt(time)!!.toEpochDay(), now)
        val text = getString(
            R.string.bedtime_text,
            BedtimeDialog.format(this, time.hour * 60 + time.minute), BedtimeDialog.format(this, bedtime.minuteOfDay)
        )
        withContext(Dispatchers.Main) { show(BEDTIME, getString(R.string.bedtime_popup), text, BEDTIME_COLOR) }
    }

    /** @param id Set apart from others, so that a notification only replaces an older one about the same thing */
    private fun show(id: Int, title: String, text: String, color: Int) {
        if (Settings.canDrawOverlays(this)) {
            popup.show(title, text, color)
        } else {
            // Without that permission a heads-up notification is the closest thing
            val notification = NotificationCompat.Builder(this, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_chart).setContentTitle(title).setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true).setContentIntent(openCategories()).build()
            getSystemService(NotificationManager::class.java).notify(ALERT_ID + id, notification)
        }
    }

    private fun ongoingNotification(summary: TodaySummary? = null): Notification =
        NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_chart)
            .setContentTitle(
                summary?.let { getString(R.string.summary_used, formatMinutes(this, it.usedMillis / 60_000)) }
                    ?: getString(R.string.summary_title)
            )
            .setContentText(summary?.checks?.let { resources.getQuantityString(R.plurals.summary_checks, it, it) })
            .setPriority(NotificationCompat.PRIORITY_LOW).setShowWhen(false).setOnlyAlertOnce(true)
            .setOngoing(true).setContentIntent(openCategories()).build()

    private fun openCategories() = PendingIntent.getActivity(
        this, 0, Intent(this, CategoryActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    // Kept across restarts, so that turning the screen on does not repeat a popup
    private fun saveAlerts(tracker: LimitTracker) = preferences().edit()
        .putString("alerts", tracker.alerted.entries.joinToString(";", "${tracker.day};") { "${it.key}=${it.value}" })
        .apply()

    private fun loadAlerts(today: Long): Map<Long, Long> {
        val parts = preferences().getString("alerts", null)?.split(";").orEmpty()
        if (parts.firstOrNull() != today.toString()) return emptyMap()
        return parts.drop(1).filter { '=' in it }.associate { it.substringBefore('=').toLong() to it.substringAfter('=').toLong() }
    }

    private fun preferences() = preferences(this)

    companion object {
        private const val INTERVAL = 3_000L
        private const val SUMMARY_INTERVAL = 60_000L
        private const val ONGOING_ID = 1
        private const val ALERT_ID = 1000
        private const val BEDTIME = 0 // stored categories start at 1
        private const val BEDTIME_COLOR = 0xFF7986CB.toInt()
        private const val CHANNEL_ONGOING = "today"
        private const val CHANNEL_ALERT = "limit_alert"

        private fun preferences(context: Context) = context.getSharedPreferences("limits", Context.MODE_PRIVATE)

        fun isSummaryEnabled(context: Context) = preferences(context).getBoolean("summary", false)

        fun setSummaryEnabled(context: Context, enabled: Boolean) =
            preferences(context).edit().putBoolean("summary", enabled).apply()

        private fun isNeededWithoutLimits(context: Context) =
            isSummaryEnabled(context) || Bedtime.load(context).enabled

        /** Starts or refreshes the service. Stops it once nothing needs it. Call off the main thread. */
        fun refresh(context: Context) {
            val needed = isNeededWithoutLimits(context) || HistoryDatabase.get(context).let { database ->
                try { database.getCategoryDao().getLimits().isNotEmpty() } finally { database.close() }
            }
            val intent = Intent(context, LimitService::class.java)
            if (!needed) context.stopService(intent)
            else try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: IllegalStateException) {
                Log.w("LimitService", "Not allowed to start from the background", e)
            }
        }

        internal fun frontApp(manager: UsageStatsManager, from: Long, to: Long, previous: String?): String? {
            val events = manager.queryEvents(from, to) ?: return previous
            val event = UsageEvents.Event()
            var front = previous
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) front = event.packageName
            }
            return front
        }

        internal fun formatMinutes(context: Context, minutes: Long): String =
            if (minutes >= 60) context.getString(R.string.category_hours_minutes, minutes / 60, minutes % 60)
            else context.resources.getQuantityString(R.plurals.limit_minutes, minutes.toInt(), minutes.toInt())

        private fun createChannels(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
                NotificationChannel(CHANNEL_ONGOING, context.getString(R.string.summary_title), NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CHANNEL_ALERT, context.getString(R.string.limit_title), NotificationManager.IMPORTANCE_HIGH)
            ))
        }
    }
}

/** Limits have to keep working after a restart or an update without the app being opened. */
class LimitBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { LimitService.refresh(context.applicationContext) } finally { pending.finish() }
        }
    }
}
