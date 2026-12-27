// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import godau.fynn.usagedirectplus.R

/** Entries of the [Sidebar]. */
enum class Section(@StringRes val title: Int, @DrawableRes val icon: Int, val granularity: Granularity? = null) {
    APPS(R.string.section_apps, R.drawable.ic_section_apps),
    TODAY(R.string.category_today, R.drawable.ic_section_today),
    DAY(R.string.section_day, R.drawable.ic_section_day, Granularity.DAY),
    WEEK(R.string.section_week, R.drawable.ic_section_week, Granularity.WEEK),
    MONTH(R.string.section_month, R.drawable.ic_section_month, Granularity.MONTH),
    CATEGORY(R.string.section_category, R.drawable.ic_section_category),
    TIME_OF_DAY(R.string.section_time, R.drawable.ic_section_time),
    APP_CATEGORIES(R.string.section_app_categories, R.drawable.ic_section_app_categories),
    MANAGE(R.string.section_manage, R.drawable.ic_section_manage),
    BEDTIME(R.string.bedtime_title, R.drawable.ic_section_bedtime);

    val isSetting get() = this == APP_CATEGORIES || this == MANAGE || this == BEDTIME
}
