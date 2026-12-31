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
import android.content.pm.PackageManager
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
import godau.fynn.usagedirectplus.battery.BatteryLog
import godau.fynn.usagedirectplus.category.CategoryActivity
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.persistence.StoredCategory
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import godau.fynn.usagedirectplus.widget.TodayWidgetProvider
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
 * Watches which app is in front while the screen is on, and shows a popup over it once the app, its
 * category or the device as a whole is over the daily limit. Also shows the bedtime reminder. Runs only while a
 * limit or a bedtime is set or the user wants today's usage as a notification, which is what its permanent notification shows,
 * or a timer on top of the app in use.
 */
class LimitService : Service() {

    private class Setup(
        val tracker: LimitTracker,
        val categories: Map<Long, StoredCategory>,
        val categoryOfApp: Map<String, Long>,
        val hiddenApps: Set<String>,
        val bedtime: Bedtime,
        /** Today's time per app, for the timer */
        val usedByApp: MutableMap<String, Long>,
        /** Hidden apps and home screens, which nobody means to spend time in */
        val withoutTimer: Set<String>
    ) {
        /** What the time in an app counts towards, the most specific first. */
        fun targetsOf(applicationId: String): List<LimitTarget> = listOfNotNull(
            LimitTarget.app(applicationId),
            categoryOfApp[applicationId]?.let(LimitTarget::category),
            LimitTarget.DEVICE.takeIf { applicationId !in hiddenApps }
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watching: Job? = null
    private lateinit var popup: LimitPopup
    private lateinit var timer: FloatingTimer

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
                    timer.hide()
                }
            }
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            scope.launch(Dispatchers.IO) { BatteryLog.record(applicationContext, intent) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        popup = LimitPopup(this)
        timer = FloatingTimer(this)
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
        ContextCompat.registerReceiver(
            this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringArrayExtra(EXTRA_MUTE)?.let { targets ->
            getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra(EXTRA_NOTIFICATION, 0))
            watching?.cancel()
            val minutes = intent.getIntExtra(EXTRA_MINUTES, 0)
            targets.mapNotNull(LimitTarget::parse).let { if (minutes > 0) snooze(this, it, minutes) else mute(this, it) }
        }
        // Also how changed limits arrive: watching starts over with the new ones
        if (getSystemService(PowerManager::class.java).isInteractive) watch()
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(screenReceiver)
        unregisterReceiver(batteryReceiver)
        scope.cancel()
        popup.dismiss()
        timer.hide()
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
            val timerEnabled = isTimerEnabled(this@LimitService)
            if (!timerEnabled) withContext(Dispatchers.Main) { timer.hide() }

            while (isActive) {
                val today = LocalDate.now().toEpochDay()
                if (today != setup.tracker.day) {
                    setup.tracker.startDay(today, emptyMap())
                    setup.usedByApp.clear()
                    summaryDue = 0
                }

                val now = System.currentTimeMillis()
                // A little overlap, as events can be logged late
                front = frontApp(events, since - 2_000, now, front)
                since = now

                val tick = SystemClock.elapsedRealtime()
                val alerts = ArrayList<LimitTracker.Alert?>()
                // A screen that lights up for a notification does not mean the last app is in use again
                val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
                if (!locked) {
                    front?.let { setup.usedByApp.merge(it, tick - lastTick, Long::plus) }
                    for (target in front?.let(setup::targetsOf).orEmpty()) alerts += setup.tracker.onUse(target, tick - lastTick)
                }
                lastTick = tick
                if (timerEnabled) {
                    val app = front?.takeIf { !locked && it !in setup.withoutTimer }
                    val used = app?.let(setup.usedByApp::get)
                    withContext(Dispatchers.Main) {
                        if (used != null && Settings.canDrawOverlays(this@LimitService)) timer.show(app, used) else timer.hide()
                    }
                }
                remindOfBedtime(setup.bedtime, now, setup.tracker)
                if (tick >= summaryDue) {
                    summaryDue = tick + SUMMARY_INTERVAL
                    val summary = TodaySummary.read(this@LimitService, setup.hiddenApps)
                    getSystemService(NotificationManager::class.java).notify(ONGOING_ID, ongoingNotification(summary))
                    TodayWidgetProvider.updateAll(this@LimitService)
                    summary.checks?.let { alerts += setup.tracker.onTotal(LimitTarget.CHECKS, it.toLong()) }
                }
                val due = alerts.filterNotNull()
                if (due.isNotEmpty()) {
                    saveAlerts(setup.tracker)
                    withContext(Dispatchers.Main) { show(due, setup) }
                }
                // The timer has to notice sooner that another app is in front
                delay(if (timerEnabled) TIMER_INTERVAL else INTERVAL)
            }
        }
    }

    private fun load(): Setup? {
        if (!UsageStatsManagerWrapper.isPermissionGranted(this)) return null
        val database = HistoryDatabase.get(this)
        try {
            val dao = database.getCategoryDao()
            val apps = dao.getApps()
            val names = apps.associate { it.appId to it.applicationId }
            val limits = DeviceLimits.load(this).toMap().toMutableMap()
            for (it in dao.getLimits()) limits[LimitTarget.category(it.categoryId)] = Limit.minutes(it.limitMinutes, it.repeatMinutes)
            for (it in dao.getAppLimits()) names[it.appId]?.let { app ->
                limits[LimitTarget.app(app)] = Limit.minutes(it.limitMinutes, it.repeatMinutes)
            }
            if (limits.isEmpty() && !isNeededWithoutLimits(this)) return null
            val categoryOfApp = HashMap<String, Long>()
            for (app in apps) app.categoryId?.let { categoryOfApp[app.applicationId] = it }

            val tracker = LimitTracker(limits, loadSnoozed(this))
            val hidden = database.getUsageStatsDao().getHiddenApps().toSet()
            val setup = Setup(tracker, dao.getCategories().associateBy { it.id }, categoryOfApp,
                hidden, Bedtime.load(this), HashMap(), hidden + homeScreens())
            val used = HashMap<LimitTarget, Long>()
            for (session in TodaySummary.sessions(this, System.currentTimeMillis())) {
                setup.usedByApp.merge(session.packageName, session.endTime - session.beginTime, Long::plus)
                for (target in setup.targetsOf(session.packageName)) {
                    used.merge(target, session.endTime - session.beginTime, Long::plus)
                }
            }
            val today = LocalDate.now().toEpochDay()
            tracker.startDay(today, used, loadAlerts(this, today))
            return setup
        } catch (e: RuntimeException) {
            Log.e("LimitService", "Could not load limits", e)
            return null
        } finally {
            database.close()
        }
    }

    private fun homeScreens(): Set<String> = packageManager
        .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
        // Settings has one as well, for when there is no other yet
        .filter { it.priority >= 0 }.map { it.activityInfo.packageName }.toSet()

    /** Several limits can be reached at once, but only one popup fits on the screen. */
    private fun show(alerts: List<LimitTracker.Alert>, setup: Setup) {
        val first = alerts.first()
        val texts = alerts.map { alert ->
            val text = describe(alert)
            if (alert == first) text else getString(R.string.category_total, name(alert.target, setup), text)
        }
        val category = when (first.target.kind) {
            LimitTarget.Kind.APP -> setup.categoryOfApp[first.target.id]
            LimitTarget.Kind.CATEGORY -> first.target.id.toLong()
            else -> null
        }
        show(
            first.target, name(first.target, setup), texts.joinToString("\n"), setup.categories[category]?.color ?: DEFAULT_COLOR,
            alerts.map { it.target }, alerts.filter { it.limit.repeat > 0 }.map { it.target }
        )
    }

    private fun describe(alert: LimitTracker.Alert): String =
        if (alert.target == LimitTarget.CHECKS) resources.getQuantityString(
            R.plurals.limit_checks_text, alert.used.toInt(), alert.used.toInt(), alert.limit.amount.toInt()
        ) else getString(
            R.string.limit_popup_text, formatMinutes(this, alert.used / 60_000), formatMinutes(this, alert.limit.amount / 60_000)
        )

    private fun name(target: LimitTarget, setup: Setup): String = when (target.kind) {
        LimitTarget.Kind.APP -> try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(target.id, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            target.id
        }
        LimitTarget.Kind.CATEGORY -> setup.categories[target.id.toLong()]?.name.orEmpty()
        LimitTarget.Kind.DEVICE -> getString(R.string.limit_device)
        LimitTarget.Kind.CHECKS -> getString(R.string.limit_checks)
        LimitTarget.Kind.BEDTIME -> getString(R.string.bedtime_popup)
    }

    private suspend fun remindOfBedtime(bedtime: Bedtime, now: Long, tracker: LimitTracker) {
        val time = LocalDateTime.now()
        if (!bedtime.isDue(time, now, Bedtime.lastReminder(this), tracker.snoozed[LimitTarget.BEDTIME])) return
        // A screen that only lights up for a notification is not someone staying up
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        Bedtime.setLastReminder(this, bedtime.nightAt(time)!!.toEpochDay(), now)
        tracker.endSnooze(LimitTarget.BEDTIME)
        saveAlerts(tracker)
        val text = getString(
            R.string.bedtime_text,
            BedtimeDialog.format(this, time.hour * 60 + time.minute), BedtimeDialog.format(this, bedtime.minuteOfDay)
        )
        val muted = if (bedtime.repeatMinutes > 0) listOf(LimitTarget.BEDTIME) else emptyList()
        withContext(Dispatchers.Main) {
            show(LimitTarget.BEDTIME, getString(R.string.bedtime_popup), text, DEFAULT_COLOR, listOf(LimitTarget.BEDTIME), muted)
        }
    }

    /**
     * @param all What this reminds of, all of which can be snoozed
     * @param repeating Those that would come again today, so that this can be prevented
     */
    private fun show(target: LimitTarget, title: String, text: String, color: Int, all: List<LimitTarget>, repeating: List<LimitTarget>) {
        val muteLabel = getString(if (target == LimitTarget.BEDTIME) R.string.bedtime_mute else R.string.limit_mute)
        // Set apart by target, so that a notification only replaces an older one about the same thing
        val id = ALERT_ID + (target.toString().hashCode() and 0xFFFFFF)
        fun silence(targets: List<LimitTarget>, minutes: Int) = Intent(this, LimitService::class.java)
            // Extras alone would not make it another PendingIntent
            .setAction("silence:$minutes")
            .putExtra(EXTRA_MUTE, targets.map { it.toString() }.toTypedArray())
            .putExtra(EXTRA_MINUTES, minutes).putExtra(EXTRA_NOTIFICATION, id)
        if (Settings.canDrawOverlays(this)) {
            popup.show(
                title, text, color, if (repeating.isEmpty()) null else muteLabel to { startService(silence(repeating, 0)); Unit }
            ) { minutes -> startService(silence(all, minutes)) }
        } else {
            // Without that permission a heads-up notification is the closest thing
            val notification = NotificationCompat.Builder(this, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_chart).setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true).setContentIntent(openCategories())
            fun action(label: String, intent: Intent) = notification.addAction(0, label, PendingIntent.getService(
                this, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            ))
            // There is only room for three
            for (minutes in listOf(15, 60)) {
                action(getString(R.string.limit_snooze_for, LimitPopup.describeDuration(this, minutes)), silence(all, minutes))
            }
            if (repeating.isNotEmpty()) action(muteLabel, silence(repeating, 0))
            getSystemService(NotificationManager::class.java).notify(id, notification.build())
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

    private fun saveAlerts(tracker: LimitTracker) = saveAlerts(this, tracker.day, tracker.alerted, tracker.snoozed)

    companion object {
        private const val INTERVAL = 3_000L
        private const val TIMER_INTERVAL = 1_000L
        private const val SUMMARY_INTERVAL = 60_000L
        private const val ONGOING_ID = 1
        private const val ALERT_ID = 1000
        private const val EXTRA_MUTE = "mute"
        private const val EXTRA_MINUTES = "minutes"
        private const val EXTRA_NOTIFICATION = "notification"
        private const val DEFAULT_COLOR = 0xFF7986CB.toInt()
        private const val CHANNEL_ONGOING = "today"
        private const val CHANNEL_ALERT = "limit_alert"

        private fun preferences(context: Context) = context.getSharedPreferences("limits", Context.MODE_PRIVATE)

        // Kept across restarts, so that turning the screen on does not repeat a popup
        private fun saveAlerts(
            context: Context, day: Long, alerts: Map<LimitTarget, Long>, snoozed: Map<LimitTarget, Long>
        ) = preferences(context).edit()
            .putString("alerts", "$day;" + format(alerts))
            .putString("snoozed", format(snoozed))
            .apply()

        private fun format(values: Map<LimitTarget, Long>) = values.entries.joinToString(";") { "${it.key}=${it.value}" }

        private fun parse(parts: List<String>): Map<LimitTarget, Long> {
            val values = HashMap<LimitTarget, Long>()
            for (part in parts) {
                val target = LimitTarget.parse(part.substringBefore('=')) ?: continue
                values[target] = part.substringAfter('=').toLongOrNull() ?: continue
            }
            return values
        }

        internal fun loadAlerts(context: Context, today: Long): Map<LimitTarget, Long> {
            val parts = preferences(context).getString("alerts", null)?.split(";").orEmpty()
            return if (parts.firstOrNull() == today.toString()) parse(parts.drop(1)) else emptyMap()
        }

        /** Not bound to a day, as it can last beyond midnight. */
        internal fun loadSnoozed(context: Context): Map<LimitTarget, Long> =
            parse(preferences(context).getString("snoozed", null)?.split(";").orEmpty())

        /** No more reminders about these for the rest of the day, or of the night. */
        internal fun mute(context: Context, targets: List<LimitTarget>) {
            if (LimitTarget.BEDTIME in targets) Bedtime.load(context).nightAt(LocalDateTime.now())?.let {
                Bedtime.setLastReminder(context, it.toEpochDay(), LimitTracker.MUTED)
            }
            val today = LocalDate.now().toEpochDay()
            val limits = targets - LimitTarget.BEDTIME
            saveAlerts(
                context, today, loadAlerts(context, today) + limits.associateWith { LimitTracker.MUTED },
                loadSnoozed(context) - targets.toSet()
            )
        }

        /** No reminders about these for that long, and then the next one. */
        internal fun snooze(context: Context, targets: List<LimitTarget>, minutes: Int, now: Long = System.currentTimeMillis()) {
            val today = LocalDate.now().toEpochDay()
            saveAlerts(
                context, today, loadAlerts(context, today),
                loadSnoozed(context) + targets.associateWith { now + minutes * 60_000L }
            )
        }

        fun isSummaryEnabled(context: Context) = preferences(context).getBoolean("summary", false)

        fun setSummaryEnabled(context: Context, enabled: Boolean) =
            preferences(context).edit().putBoolean("summary", enabled).apply()

        fun isTimerEnabled(context: Context) = preferences(context).getBoolean("timer", false)

        fun setTimerEnabled(context: Context, enabled: Boolean) =
            preferences(context).edit().putBoolean("timer", enabled).apply()

        private fun isNeededWithoutLimits(context: Context) =
            isSummaryEnabled(context) || isTimerEnabled(context) || Bedtime.load(context).enabled || DeviceLimits.load(context).enabled

        /** Starts or refreshes the service. Stops it once nothing needs it. Call off the main thread. */
        fun refresh(context: Context) {
            val needed = isNeededWithoutLimits(context) || HistoryDatabase.get(context).let { database ->
                try { database.getCategoryDao().run { getLimits().isNotEmpty() || getAppLimits().isNotEmpty() } } finally { database.close() }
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
            try {
                BatteryLog.refresh(context.applicationContext)
                LimitService.refresh(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
