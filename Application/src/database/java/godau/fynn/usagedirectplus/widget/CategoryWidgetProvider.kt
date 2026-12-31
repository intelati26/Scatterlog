// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.widget

import android.content.Context
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.category.CategoryActivity
import godau.fynn.usagedirectplus.category.Section
import godau.fynn.usagedirectplus.persistence.HistoryDatabase

/** Today's usage by category. */
class CategoryWidgetProvider : TodayWidgetProvider() {

    override fun target(context: Context) = CategoryActivity.intent(context, Section.TODAY)

    override fun rows(context: Context, database: HistoryDatabase, used: Map<String, Long>): List<Row> {
        val dao = database.getCategoryDao()
        val categoryOf = dao.getApps().associate { it.applicationId to it.categoryId }
        val byCategory = HashMap<Long?, Long>()
        for ((app, time) in used) byCategory.merge(categoryOf[app], time, Long::plus)
        val limits = dao.getLimits().associate { it.categoryId to it.limitMinutes }
        return dao.getCategories().map { Row(it.name, it.color, byCategory[it.id] ?: 0L, limits[it.id]) } +
            Row(context.getString(R.string.category_others), null, byCategory[null] ?: 0L, null)
    }
}
