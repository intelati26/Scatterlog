// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.content.Context
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.DialogDeviceLimitsBinding
import godau.fynn.usagedirectplus.databinding.DialogLimitBinding

object LimitDialog {

    /** For one app or category. [onSaved] gets 0 minutes for no limit, and 0 to not repeat the reminder. */
    fun show(context: Context, title: String, minutes: Int, repeatMinutes: Int, onSaved: (Int, Int) -> Unit) {
        val view = DialogLimitBinding.inflate(LayoutInflater.from(context))
        view.limit.number = minutes
        view.repeat.number = repeatMinutes
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(view.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm) { _, _ -> onSaved(view.limit.number, view.repeat.number) }
            .show()
    }

    fun showForDevice(context: Context, onSaved: (DeviceLimits) -> Unit) {
        val current = DeviceLimits.load(context)
        val view = DialogDeviceLimitsBinding.inflate(LayoutInflater.from(context))
        view.time.number = current.minutes
        view.timeRepeat.number = current.repeatMinutes
        view.checks.number = current.checks
        view.checksRepeat.number = current.repeatChecks
        // Android does not log unlocking before that
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) view.checksGroup.visibility = View.GONE
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.section_device_limits)
            .setView(view.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm) { _, _ ->
                val limits = DeviceLimits(view.time.number, view.timeRepeat.number, view.checks.number, view.checksRepeat.number)
                limits.save(context)
                onSaved(limits)
            }
            .show()
    }

    /** An empty field stands for 0, which its hint explains. */
    private var EditText.number: Int
        get() = text.toString().toIntOrNull() ?: 0
        set(value) = setText(if (value > 0) value.toString() else "")
}
