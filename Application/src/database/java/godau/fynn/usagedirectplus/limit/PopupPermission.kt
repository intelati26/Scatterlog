// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import godau.fynn.usagedirectplus.R

/** Asks for what reminders need. Has to be created together with the activity. */
class PopupPermission(private val activity: AppCompatActivity) {

    private val notifications =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /**
     * @param message What the permission is for
     * @param onDeclined Called if the user does not want to allow it
     */
    fun request(message: Int = R.string.limit_permission_message, onDeclined: () -> Unit = {}) {
        if (Settings.canDrawOverlays(activity)) return requestNotifications()
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.limit_permission)
            .setMessage(message)
            .setNegativeButton(R.string.cancel) { _, _ ->
                onDeclined()
                requestNotifications()
            }
            .setOnCancelListener { onDeclined() }
            .setPositiveButton(R.string.limit_open_settings) { _, _ ->
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}"))
                )
            }
            .show()
    }

    /** Today's usage is shown as a notification, and so are reminders if popups are not allowed. */
    fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
