// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.install

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.util.Log
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Keeps the history of installed and removed apps. Apps that came with the device are left out.
 *
 * Android remembers when an app was installed, but only tells about a removal while it happens. In
 * case that was missed, the apps are also compared with those of the last time.
 */
object InstallLog {

    data class Installed(val applicationId: String, val installedAt: Long, val label: String)

    private const val KNOWN = "known"
    /** How long the message about a removal may take when the comparison has noticed it before */
    private const val DELAY = 10 * 60_000L

    private fun preferences(context: Context) = context.getSharedPreferences("installs", Context.MODE_PRIVATE)

    /** Call off the main thread. */
    fun sync(context: Context, database: HistoryDatabase) {
        val packages = context.packageManager
        val installed = packages.getInstalledPackages(0).mapNotNull { info ->
            val app = info.applicationInfo?.takeIf { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 } ?: return@mapNotNull null
            Installed(info.packageName, info.firstInstallTime, packages.getApplicationLabel(app).toString())
        }
        update(context, database, installed, System.currentTimeMillis())
    }

    @Synchronized
    internal fun update(context: Context, database: HistoryDatabase, installed: List<Installed>, now: Long) {
        // This app is one of them, so an empty list is a failure and not everything being removed
        if (installed.isEmpty()) return
        val dao = database.getInstallEventDao()
        val current = installed.map { it.applicationId }.toSet()
        val missing = preferences(context).getStringSet(KNOWN, null).orEmpty() - current
        database.runInTransaction {
            for (app in missing) dao.insert(app, now, true, dao.getLatest(app)?.label, approximate = true)
            for (app in installed) dao.insert(app.applicationId, app.installedAt, false, app.label)
        }
        preferences(context).edit().putStringSet(KNOWN, current).commit()
    }

    @Synchronized
    internal fun onRemoved(context: Context, database: HistoryDatabase, applicationId: String, now: Long) {
        val dao = database.getInstallEventDao()
        val latest = dao.getLatest(applicationId)
        val isKnown = latest != null && latest.removed && latest.approximate && now - latest.timestamp < DELAY
        if (!isKnown) dao.insert(applicationId, now, true, latest?.label)
        val known = preferences(context).getStringSet(KNOWN, null) ?: return
        preferences(context).edit().putStringSet(KNOWN, known - applicationId).commit()
    }
}

/** One of the few messages that Android still delivers to an app that is not running. */
class RemovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_PACKAGE_FULLY_REMOVED) return
        val applicationId = intent.data?.schemeSpecificPart ?: return
        val now = System.currentTimeMillis()
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val database = HistoryDatabase.get(context)
            try {
                InstallLog.onRemoved(context.applicationContext, database, applicationId, now)
            } catch (e: RuntimeException) {
                Log.e("RemovalReceiver", "Could not record removal", e) // the next comparison will notice it
            } finally {
                database.close()
                pending?.finish()
            }
        }
    }
}
