// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.limit.LimitService
import godau.fynn.usagedirectplus.limit.TodaySummary
import godau.fynn.usagedirectplus.persistence.HistoryDatabase
import godau.fynn.usagedirectplus.wrapper.UsageStatsManagerWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Today's usage in total and split into rows. As many rows as fit, the most used first. */
abstract class TodayWidgetProvider : AppWidgetProvider() {

    /** Has either an icon or a color, or neither for apps without a category */
    internal data class Row(
        val name: String, val color: Int?, val usedMillis: Long, val limitMinutes: Int?, val icon: Bitmap? = null
    )

    /** What a tap on the widget opens */
    protected abstract fun target(context: Context): Intent

    /** @param used Time per app, without hidden ones */
    internal abstract fun rows(context: Context, database: HistoryDatabase, used: Map<String, Long>): List<Row>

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

    private fun ids(context: Context) =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, javaClass))

    private fun update(context: Context, ids: IntArray) {
        try {
            val rows = load(context)
            val manager = AppWidgetManager.getInstance(context)
            for (id in ids) {
                val height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                manager.updateAppWidget(id, views(context, rows, rowCount(height)))
            }
        } catch (e: RuntimeException) {
            Log.e("TodayWidget", "Could not update", e)
        }
    }

    /** Read from the event log, as the database is only brought up to date every few hours. */
    internal fun load(context: Context, now: Long = System.currentTimeMillis()): List<Row> {
        if (!UsageStatsManagerWrapper.isPermissionGranted(context)) return emptyList()
        val database = HistoryDatabase.get(context)
        try {
            val hidden = database.getUsageStatsDao().getHiddenApps().toSet()
            val used = TodaySummary.sessions(context, now).filter { it.packageName !in hidden }
                .groupingBy { it.packageName }.fold(0L) { sum, session -> sum + session.endTime - session.beginTime }
            return rows(context, database, used).filter { it.usedMillis > 0 }.sortedByDescending { it.usedMillis }
        } finally {
            database.close()
        }
    }

    internal fun views(context: Context, rows: List<Row>, count: Int): RemoteViews {
        fun format(millis: Long) = if (millis in 1 until 60_000) context.getString(R.string.widget_under_a_minute)
            else LimitService.formatMinutes(context, millis / 60_000)
        val views = RemoteViews(context.packageName, R.layout.widget_categories)
        views.setTextViewText(R.id.widget_total, context.getString(R.string.summary_used, format(rows.sumOf { it.usedMillis })))
        views.removeAllViews(R.id.widget_rows)
        views.setViewVisibility(R.id.widget_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
        for (row in rows.take(count)) {
            val view = RemoteViews(context.packageName, R.layout.widget_category_row)
            if (row.icon != null) {
                view.setImageViewBitmap(R.id.widget_icon, row.icon)
                view.setViewVisibility(R.id.widget_icon, View.VISIBLE)
                view.setViewVisibility(R.id.widget_swatch, View.GONE)
            } else view.setInt(R.id.widget_swatch, "setBackgroundColor", row.color ?: DEFAULT_COLOR)
            view.setTextViewText(R.id.widget_name, row.name)
            view.setTextViewText(R.id.widget_time, row.limitMinutes?.let {
                context.getString(R.string.widget_time_of_limit, format(row.usedMillis), format(it * 60_000L))
            } ?: format(row.usedMillis))
            views.addView(R.id.widget_rows, view)
        }
        views.setOnClickPendingIntent(
            R.id.widget_layout, PendingIntent.getActivity(context, 10, target(context), PendingIntent.FLAG_IMMUTABLE)
        )
        views.setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(
            context, 0,
            Intent(context, javaClass).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids(context)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        ))
        return views
    }

    companion object {
        private const val DEFAULT_COLOR = 0xFF9E9E9E.toInt()
        private const val HEADER_HEIGHT = 64
        private const val ROW_HEIGHT = 28
        internal const val MAX_ROWS = 10

        /** Brings all of these widgets up to date. Costs nothing if there are none. Call off the main thread. */
        fun updateAll(context: Context) {
            for (provider in listOf(CategoryWidgetProvider(), AppsWidgetProvider())) {
                val ids = provider.ids(context)
                if (ids.isNotEmpty()) provider.update(context, ids)
            }
        }

        /** @param height In dp, or 0 if the launcher does not tell */
        internal fun rowCount(height: Int) =
            if (height == 0) 3 else ((height - HEADER_HEIGHT) / ROW_HEIGHT).coerceIn(1, MAX_ROWS)
    }
}
