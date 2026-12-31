// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.widget

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.graphics.drawable.toBitmap
import godau.fynn.usagedirectplus.activity.SourceAppUsageStatisticsActivity
import godau.fynn.usagedirectplus.persistence.HistoryDatabase

/** The apps used most today. */
class AppsWidgetProvider : TodayWidgetProvider() {

    override fun target(context: Context) = Intent(context, SourceAppUsageStatisticsActivity::class.java)

    override fun rows(context: Context, database: HistoryDatabase, used: Map<String, Long>): List<Row> {
        val dao = database.getCategoryDao()
        val names = dao.getApps().associate { it.appId to it.applicationId }
        val limits = dao.getAppLimits().associate { names[it.appId] to it.limitMinutes }
        val size = (ICON_SIZE * context.resources.displayMetrics.density).toInt()
        val packages = context.packageManager
        return used.entries.sortedByDescending { it.value }.mapIndexed { index, (app, time) ->
            // The others are only there for the total
            if (index >= MAX_ROWS) return@mapIndexed Row(app, null, time, null)
            val (name, icon) = try {
                val info = packages.getApplicationInfo(app, 0)
                packages.getApplicationLabel(info).toString() to packages.getApplicationIcon(info)
            } catch (e: PackageManager.NameNotFoundException) {
                app to packages.defaultActivityIcon
            }
            Row(name, null, time, limits[app], icon.toBitmap(size, size))
        }
    }

    private companion object {
        /** In dp, as in the layout */
        const val ICON_SIZE = 22
    }
}
