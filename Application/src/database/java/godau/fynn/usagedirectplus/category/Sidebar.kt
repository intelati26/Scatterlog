// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.Intent
import android.view.Gravity
import android.view.MenuItem
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AppCompatActivity
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.navigation.NavigationView
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.activity.SourceAppUsageStatisticsActivity
import godau.fynn.usagedirectplus.battery.BatteryHistoryActivity
import godau.fynn.usagedirectplus.install.InstallHistoryActivity
import godau.fynn.usagedirectplus.limit.BedtimeDialog
import godau.fynn.usagedirectplus.limit.LimitDialog
import godau.fynn.usagedirectplus.limit.LimitService
import godau.fynn.usagedirectplus.limit.PopupPermission
import godau.fynn.usagedirectplus.notification.NotificationHistoryActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Puts the same navigation drawer around the content of any activity. Create after its content is set. */
class Sidebar(
    private val activity: AppCompatActivity,
    private val popupPermission: PopupPermission,
    /** For sections the activity shows itself. Returns false to have them opened elsewhere. */
    private val onSelected: (Section) -> Boolean
) {
    private val drawer = DrawerLayout(activity)
    private val navigation = NavigationView(activity)
    private val toggle: ActionBarDrawerToggle

    init {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        val page = content.getChildAt(0)
        content.removeView(page)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        drawer.addView(page, DrawerLayout.LayoutParams(match, match))
        val width = (280 * activity.resources.displayMetrics.density).toInt()
        drawer.addView(navigation, DrawerLayout.LayoutParams(width, match, Gravity.START))
        content.addView(drawer, match, match)

        for (section in Section.values()) navigation.menu
            .add(if (section.isSetting) 1 else 0, section.ordinal, section.ordinal, section.title)
            .setIcon(section.icon)
            .isCheckable = !section.isSetting
        navigation.menu.setGroupDividerEnabled(true)
        navigation.setNavigationItemSelectedListener {
            drawer.closeDrawers()
            select(Section.values()[it.itemId])
            // The checked entry follows from what is shown, see mark
            false
        }

        toggle = ActionBarDrawerToggle(activity, drawer, R.string.sidebar_open, R.string.sidebar_close)
        drawer.addDrawerListener(toggle)
        activity.supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toggle.syncState()

        val back = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = drawer.closeDrawers()
        }
        activity.onBackPressedDispatcher.addCallback(activity, back)
        drawer.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(drawerView: android.view.View) { back.isEnabled = true }
            override fun onDrawerClosed(drawerView: android.view.View) { back.isEnabled = false }
        })
    }

    fun mark(section: Section) {
        for (other in Section.values()) navigation.menu.findItem(other.ordinal).isChecked = other == section
    }

    fun onOptionsItemSelected(item: MenuItem) = toggle.onOptionsItemSelected(item)

    private fun onReminderSaved(enabled: Boolean) {
        if (enabled) popupPermission.request()
        activity.lifecycleScope.launch(Dispatchers.IO) { LimitService.refresh(activity.applicationContext) }
    }

    internal fun select(section: Section) {
        if (onSelected(section)) return
        when (section) {
            Section.APPS -> {
                activity.startActivity(
                    Intent(activity, SourceAppUsageStatisticsActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
                activity.finish()
            }
            Section.RANGE -> activity.startActivity(Intent(activity, RangeActivity::class.java))
            Section.INSTALLS -> activity.startActivity(Intent(activity, InstallHistoryActivity::class.java))
            Section.BATTERY -> activity.startActivity(Intent(activity, BatteryHistoryActivity::class.java))
            Section.NOTIFICATIONS -> activity.startActivity(Intent(activity, NotificationHistoryActivity::class.java))
            Section.APP_CATEGORIES -> activity.startActivity(Intent(activity, AppCategoriesActivity::class.java))
            Section.MANAGE -> activity.startActivity(Intent(activity, ManageCategoriesActivity::class.java))
            Section.BEDTIME -> BedtimeDialog.show(activity) {
                onReminderSaved(it.enabled)
            }
            Section.DEVICE_LIMITS -> LimitDialog.showForDevice(activity) {
                onReminderSaved(it.enabled)
            }
            else -> activity.startActivity(CategoryActivity.intent(activity, section))
        }
    }
}
