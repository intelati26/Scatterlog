// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.battery

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import godau.fynn.usagedirectplus.persistence.BatteryReading
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Records level, temperature and charging of the battery, which Android does not keep.
 *
 * A reading is taken every quarter of an hour, less often while the device lies still in standby. As long as
 * reminders keep the app running anyway, every change of the level is recorded too.
 */
object BatteryLog {

    private const val WORK_NAME = "battery"
    /** The temperature changes all the time, which alone is no reason to record it more often than this */
    private const val INTERVAL = 5 * 60_000L

    internal var last: BatteryReading? = null

    private fun preferences(context: Context) = context.getSharedPreferences("battery", Context.MODE_PRIVATE)

    fun isEnabled(context: Context) = preferences(context).getBoolean("enabled", true)

    fun setEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean("enabled", enabled).apply()
        refresh(context)
    }

    /** Has readings taken regularly from now on, or no longer. */
    fun refresh(context: Context) {
        val work = WorkManager.getInstance(context)
        if (isEnabled(context)) work.enqueueUniquePeriodicWork(
            WORK_NAME, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequest.Builder(BatteryWorker::class.java, 15, TimeUnit.MINUTES).build()
        ) else work.cancelUniqueWork(WORK_NAME)
    }

    /** Call off the main thread. */
    fun record(context: Context) {
        // Without a receiver this only returns the current state
        val state = ContextCompat.registerReceiver(
            context, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        ) ?: return
        record(context, state)
    }

    @Synchronized
    internal fun record(context: Context, state: Intent, now: Long = System.currentTimeMillis()) {
        if (!isEnabled(context)) return
        val reading = read(state, now) ?: return
        if (!isWorthKeeping(last, reading)) return
        val database = HistoryDatabase.get(context)
        try {
            database.getBatteryDao().insert(listOf(reading))
        } finally {
            database.close()
        }
        last = reading
    }

    internal fun read(state: Intent, now: Long): BatteryReading? {
        val level = state.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = state.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0 || !state.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) return null
        val temperature = state.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return BatteryReading(
            now, level * 100 / scale, temperature.takeIf { it != Int.MIN_VALUE },
            state.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        )
    }

    internal fun isWorthKeeping(last: BatteryReading?, reading: BatteryReading) = last == null ||
        last.level != reading.level || last.plugged != reading.plugged ||
        // In both directions, as the clock can be set back
        abs(reading.timestamp - last.timestamp) >= INTERVAL
}

class BatteryWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        BatteryLog.record(applicationContext)
        return Result.success()
    }
}
