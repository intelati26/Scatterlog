// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.category.CategoryActivity
import godau.fynn.usagedirectplus.category.CategoryHistory
import godau.fynn.usagedirectplus.category.Granularity
import godau.fynn.usagedirectplus.category.Section
import godau.fynn.usagedirectplus.category.Trend
import godau.fynn.usagedirectplus.persistence.EventLogRunnable
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.concurrent.TimeUnit

/** What a notification says about the last finished day or week. [checks] is null if none were recorded. */
data class Digest(
    val granularity: Granularity, val usedMillis: Long, val checks: Int?, val trend: Trend?, val topApps: List<Pair<String, Long>>
) {
    companion object {
        private const val TOP = 3

        /** @return null if there was no usage. For weeks, the last one that is over on [today]. */
        fun of(database: HistoryDatabase, granularity: Granularity, today: LocalDate, firstDayOfWeek: DayOfWeek): Digest? {
            val usage = database.getCategoryDao().getUsage(Long.MIN_VALUE, today.toEpochDay())
            val history = CategoryHistory.of(usage, granularity, today, firstDayOfWeek)
            val index = history.periods.indexOfLast { it.complete }
            if (index < 0 || history.total(index) == 0L) return null
            val period = history.periods[index]
            val zone = ZoneId.systemDefault()
            val checks = database.getScreenEventDao().getUnlockCount(
                period.start.atStartOfDay(zone).toInstant().toEpochMilli(),
                period.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            )
            val daily = CategoryHistory.of(usage, Granularity.DAY, today, firstDayOfWeek)
            return Digest(
                granularity, history.total(index), checks.takeIf { it > 0 }, Trend.of(daily, period, granularity, today),
                database.getCategoryDao().getTopApps(period.start.toEpochDay(), period.end.toEpochDay(), TOP)
                    .map { it.applicationId to it.timeUsed }
            )
        }
    }
}

/** Runs every morning while a digest is switched on. */
class DigestWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        if (UsageStatsManagerWrapper.isPermissionGranted(applicationContext)) EventLogRunnable(applicationContext).run()
        notifyDue(applicationContext, LocalDate.now())
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "usage_digest"
        private const val CHANNEL = "digest"
        private const val DAILY_ID = 2
        private const val WEEKLY_ID = 3
        private val TIME = LocalTime.of(8, 0)

        private fun preferences(context: Context) = context.getSharedPreferences("digest", Context.MODE_PRIVATE)
        private fun firstDayOfWeek() = WeekFields.of(Locale.getDefault()).firstDayOfWeek
        private fun startOfWeek(today: LocalDate) = today.with(TemporalAdjusters.previousOrSame(firstDayOfWeek())).toEpochDay()

        fun isEnabled(context: Context, granularity: Granularity) = preferences(context).getBoolean(granularity.name, false)

        fun setEnabled(context: Context, granularity: Granularity, enabled: Boolean) {
            preferences(context).edit().putBoolean(granularity.name, enabled)
                // The first one comes when the current week is over
                .putLong("week", startOfWeek(LocalDate.now())).apply()
            val work = WorkManager.getInstance(context)
            if (!isEnabled(context, Granularity.DAY) && !isEnabled(context, Granularity.WEEK)) {
                work.cancelUniqueWork(WORK_NAME)
            } else {
                val request = PeriodicWorkRequest.Builder(DigestWorker::class.java, 24, TimeUnit.HOURS)
                    .setInitialDelay(delay(LocalDateTime.now()).toMinutes(), TimeUnit.MINUTES).build()
                work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, request)
            }
        }

        internal fun delay(now: LocalDateTime): Duration {
            val today = now.toLocalDate().atTime(TIME)
            return Duration.between(now, if (now < today) today else today.plusDays(1))
        }

        internal fun notifyDue(context: Context, today: LocalDate) {
            val preferences = preferences(context)
            // Compared with the last one sent, as the phone may have been off on the first day of the week
            val week = startOfWeek(today)
            val isWeekDue = isEnabled(context, Granularity.WEEK) && preferences.getLong("week", Long.MIN_VALUE) < week
            val due = listOfNotNull(
                Granularity.DAY.takeIf { isEnabled(context, it) }, Granularity.WEEK.takeIf { isWeekDue }
            )
            if (due.isEmpty()) return
            val database = HistoryDatabase.get(context)
            val digests = try {
                due.mapNotNull { Digest.of(database, it, today, firstDayOfWeek()) }
            } finally {
                database.close()
            }
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.digest_channel), NotificationManager.IMPORTANCE_LOW)
            )
            for (digest in digests) {
                manager.notify(if (digest.granularity == Granularity.DAY) DAILY_ID else WEEKLY_ID, notification(context, digest))
            }
            if (isWeekDue) preferences.edit().putLong("week", week).apply()
        }

        private fun notification(context: Context, digest: Digest): Notification {
            val isDay = digest.granularity == Granularity.DAY
            val lines = listOfNotNull(
                digest.trend?.describe(context, digest.granularity),
                digest.checks?.let { context.resources.getQuantityString(R.plurals.summary_checks, it, it) }
            ) + digest.topApps.map { (app, time) ->
                context.getString(R.string.category_total, label(context, app), LimitService.formatMinutes(context, time / 60_000))
            }
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_chart)
                .setContentTitle(context.getString(
                    if (isDay) R.string.digest_day else R.string.digest_week,
                    LimitService.formatMinutes(context, digest.usedMillis / 60_000)
                ))
                .setContentText(lines.firstOrNull())
                .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
                .setPriority(NotificationCompat.PRIORITY_LOW).setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(
                    context, if (isDay) DAILY_ID else WEEKLY_ID,
                    CategoryActivity.intent(context, if (isDay) Section.DAY else Section.WEEK), PendingIntent.FLAG_IMMUTABLE
                ))
                .build()
        }

        private fun label(context: Context, applicationId: String): String = try {
            context.packageManager.run { getApplicationLabel(getApplicationInfo(applicationId, 0)).toString() }
        } catch (e: PackageManager.NameNotFoundException) {
            applicationId
        }
    }
}
