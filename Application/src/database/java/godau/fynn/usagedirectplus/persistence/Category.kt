// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.persistence

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A user-defined group of apps. Apps without one are shown as "Others". */
@Entity(tableName = "categories")
data class StoredCategory(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val color: Int,
    val position: Int
)

/** An app belongs to at most one category, so [appId] is the whole key. */
@Entity(tableName = "appCategories", indices = [Index("categoryId")])
data class StoredAppCategory(
    @PrimaryKey
    val appId: Long,
    val categoryId: Long
)

/** Popup once [limitMinutes] a day are reached, then after every [repeatMinutes] more, or once if 0. */
@Entity(tableName = "categoryLimits")
data class StoredCategoryLimit(
    @PrimaryKey
    val categoryId: Long,
    val limitMinutes: Int,
    val repeatMinutes: Int
)

/** The same as [StoredCategoryLimit] for a single app. */
@Entity(tableName = "appLimits")
data class StoredAppLimit(
    @PrimaryKey
    val appId: Long,
    val limitMinutes: Int,
    val repeatMinutes: Int
)

/** Time spent in one category on one day. [categoryId] is null for apps without a category. */
data class CategoryDay(val day: Long, val categoryId: Long?, val timeUsed: Long)

data class CategorizedApp(
    val appId: Long,
    val applicationId: String,
    val categoryId: Long?,
    val timeUsed: Long
)
