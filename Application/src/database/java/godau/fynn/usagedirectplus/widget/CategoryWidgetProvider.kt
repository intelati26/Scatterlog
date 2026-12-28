// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.category.CategoryActivity
import godau.fynn.usagedirectplus.category.Section
import godau.fynn.usagedirectplus.limit.LimitService
import godau.fynn.usagedirectplus.limit.TodaySummary
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Today's usage by category. As many categories as fit, the most used first. */
class CategoryWidgetProvider : AppWidgetProvider() {

    /** @param color null for apps without a category */
    internal data class Row(val name: String, val color: Int?, val usedMillis: Long, val limitMinutes: Int?)

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        updateInBackground(context, appWidgetIds)

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) =
        updateInBackground(context, intArrayOf(appWidgetId))

    private fun updateInBackground(context: Context, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { update(context, ids) } finally { pending?.finish() }
        }
    }

    companion object {
        private const val DEFAULT_COLOR = 0xFF9E9E9E.toInt()
        private const val HEADER_HEIGHT = 64
        private const val ROW_HEIGHT = 28
        private const val MAX_ROWS = 10

        /** Brings all of these widgets up to date. Costs nothing if there are none. Call off the main thread. */
        fun updateAll(context: Context) {
            val ids = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, CategoryWidgetProvider::class.java))
            if (ids.isNotEmpty()) update(context, ids)
        }

        private fun update(context: Context, ids: IntArray) {
            try {
                val rows = load(context)
                val manager = AppWidgetManager.getInstance(context)
                for (id in ids) {
                    val height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                    manager.updateAppWidget(id, views(context, rows, rowCount(height)))
                }
            } catch (e: RuntimeException) {
                Log.e("CategoryWidget", "Could not update", e)
            }
        }

        /** @param height In dp, or 0 if the launcher does not tell */
        internal fun rowCount(height: Int) =
            if (height == 0) 3 else ((height - HEADER_HEIGHT) / ROW_HEIGHT).coerceIn(1, MAX_ROWS)

        /** Read from the event log, as the database is only brought up to date every few hours. */
        internal fun load(context: Context, now: Long = System.currentTimeMillis()): List<Row> {
            if (!UsageStatsManagerWrapper.isPermissionGranted(context)) return emptyList()
            val database = HistoryDatabase.get(context)
            try {
                val dao = database.getCategoryDao()
                val categoryOf = dao.getApps().associate { it.applicationId to it.categoryId }
                val hidden = database.getUsageStatsDao().getHiddenApps().toSet()
                val used = HashMap<Long?, Long>()
                for (session in TodaySummary.sessions(context, now)) {
                    if (session.packageName in hidden) continue
                    used.merge(categoryOf[session.packageName], session.endTime - session.beginTime, Long::plus)
                }
                val limits = dao.getLimits().associate { it.categoryId to it.limitMinutes }
                val rows = dao.getCategories().map { Row(it.name, it.color, used[it.id] ?: 0L, limits[it.id]) } +
                    Row(context.getString(R.string.category_others), null, used[null] ?: 0L, null)
                return rows.filter { it.usedMillis > 0 }.sortedByDescending { it.usedMillis }
            } finally {
                database.close()
            }
        }

        internal fun views(context: Context, rows: List<Row>, count: Int): RemoteViews {
            fun format(millis: Long) = LimitService.formatMinutes(context, millis / 60_000)
            val views = RemoteViews(context.packageName, R.layout.widget_categories)
            views.setTextViewText(R.id.widget_total, context.getString(R.string.summary_used, format(rows.sumOf { it.usedMillis })))
            views.removeAllViews(R.id.widget_rows)
            views.setViewVisibility(R.id.widget_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
            for (row in rows.take(count)) {
                val view = RemoteViews(context.packageName, R.layout.widget_category_row)
                view.setInt(R.id.widget_swatch, "setBackgroundColor", row.color ?: DEFAULT_COLOR)
                view.setTextViewText(R.id.widget_name, row.name)
                view.setTextViewText(R.id.widget_time, row.limitMinutes?.let {
                    context.getString(R.string.widget_time_of_limit, format(row.usedMillis), format(it * 60_000L))
                } ?: format(row.usedMillis))
                views.addView(R.id.widget_rows, view)
            }
            views.setOnClickPendingIntent(R.id.widget_layout, PendingIntent.getActivity(
                context, 10, CategoryActivity.intent(context, Section.TODAY), PendingIntent.FLAG_IMMUTABLE
            ))
            val ids = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, CategoryWidgetProvider::class.java))
            views.setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(
                context, 0,
                Intent(context, CategoryWidgetProvider::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            ))
            return views
        }
    }
}
