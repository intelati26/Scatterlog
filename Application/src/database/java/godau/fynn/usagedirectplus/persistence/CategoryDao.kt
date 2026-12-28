// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.persistence

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update

@Dao
abstract class CategoryDao {

    @Query("SELECT * FROM categories ORDER BY position, id")
    abstract fun getCategories(): List<StoredCategory>

    @Insert
    abstract fun insert(category: StoredCategory): Long

    @Update
    abstract fun update(category: StoredCategory)

    @Query(
        "SELECT usageStats.day AS day, appCategories.categoryId AS categoryId, SUM(usageStats.timeUsed) AS timeUsed " +
            "FROM usageStats " +
            "LEFT JOIN appCategories ON appCategories.appId = usageStats.appId " +
            "WHERE usageStats.hidden = 0 AND usageStats.day BETWEEN :firstDay AND :lastDay " +
            "GROUP BY usageStats.day, appCategories.categoryId " +
            "ORDER BY usageStats.day"
    )
    abstract fun getUsage(firstDay: Long, lastDay: Long): List<CategoryDay>

    @Query(
        "SELECT apps.id AS appId, apps.applicationId AS applicationId, appCategories.categoryId AS categoryId, " +
            "COALESCE(SUM(usageStats.timeUsed), 0) AS timeUsed " +
            "FROM apps " +
            "LEFT JOIN appCategories ON appCategories.appId = apps.id " +
            "LEFT JOIN usageStats ON usageStats.appId = apps.id AND usageStats.hidden = 0 " +
            "GROUP BY apps.id " +
            "ORDER BY timeUsed DESC, applicationId"
    )
    abstract fun getApps(): List<CategorizedApp>

    /** Usage of the apps in one category, or in none if null. The category of the result is the id of the app. */
    @Query(
        "SELECT usageStats.day AS day, usageStats.appId AS categoryId, SUM(usageStats.timeUsed) AS timeUsed " +
            "FROM usageStats " +
            "LEFT JOIN appCategories ON appCategories.appId = usageStats.appId " +
            "WHERE usageStats.hidden = 0 AND appCategories.categoryId IS :categoryId " +
            "GROUP BY usageStats.day, usageStats.appId " +
            "ORDER BY usageStats.day"
    )
    abstract fun getAppUsage(categoryId: Long?): List<CategoryDay>

    @Query("SELECT * FROM categoryLimits")
    abstract fun getLimits(): List<StoredCategoryLimit>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract fun setLimit(limit: StoredCategoryLimit)

    @Query("DELETE FROM categoryLimits WHERE categoryId = :categoryId")
    abstract fun clearLimit(categoryId: Long)

    @Query("SELECT * FROM appLimits")
    abstract fun getAppLimits(): List<StoredAppLimit>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract fun setAppLimit(limit: StoredAppLimit)

    @Query("DELETE FROM appLimits WHERE appId = :appId")
    abstract fun clearAppLimit(appId: Long)

    @Query(
        "SELECT apps.id AS appId, apps.applicationId AS applicationId, NULL AS categoryId, SUM(usageStats.timeUsed) AS timeUsed " +
            "FROM usageStats JOIN apps ON apps.id = usageStats.appId " +
            "WHERE usageStats.hidden = 0 AND usageStats.timeUsed > 0 AND usageStats.day BETWEEN :firstDay AND :lastDay " +
            "GROUP BY apps.id ORDER BY timeUsed DESC, applicationId LIMIT :count"
    )
    abstract fun getTopApps(firstDay: Long, lastDay: Long, count: Int): List<CategorizedApp>

    /** All apps that were used on these days, the most used first. */
    @Query(
        "SELECT apps.id AS appId, apps.applicationId AS applicationId, appCategories.categoryId AS categoryId, " +
            "SUM(usageStats.timeUsed) AS timeUsed FROM usageStats JOIN apps ON apps.id = usageStats.appId " +
            "LEFT JOIN appCategories ON appCategories.appId = apps.id " +
            "WHERE usageStats.hidden = 0 AND usageStats.timeUsed > 0 AND usageStats.day BETWEEN :firstDay AND :lastDay " +
            "GROUP BY apps.id ORDER BY timeUsed DESC, applicationId"
    )
    abstract fun getAppsBetween(firstDay: Long, lastDay: Long): List<CategorizedApp>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract fun assign(assignments: List<StoredAppCategory>)

    @Query("DELETE FROM appCategories WHERE categoryId = :categoryId")
    protected abstract fun clearAssignments(categoryId: Long)

    @Query("DELETE FROM categories WHERE id = :categoryId")
    protected abstract fun deleteCategory(categoryId: Long)

    /** Makes [appIds] exactly the apps of this category, taking them from other categories if needed. */
    @Transaction
    open fun setApps(categoryId: Long, appIds: Collection<Long>) {
        clearAssignments(categoryId)
        assign(appIds.map { StoredAppCategory(it, categoryId) })
    }

    /** Puts these apps into one category, or into none if null, leaving all others where they are. */
    @Transaction
    open fun moveApps(appIds: List<Long>, categoryId: Long?) {
        // SQLite limits how many values one statement can take
        for (part in appIds.chunked(500)) unassign(part)
        if (categoryId != null) assign(appIds.map { StoredAppCategory(it, categoryId) })
    }

    @Query("DELETE FROM appCategories WHERE appId IN (:appIds)")
    protected abstract fun unassign(appIds: List<Long>)

    /** Deletes only the grouping. Usage history is untouched and falls back to "Others". */
    @Transaction
    open fun delete(categoryId: Long) {
        clearAssignments(categoryId)
        clearLimit(categoryId)
        deleteCategory(categoryId)
    }
}
