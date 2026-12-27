// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import android.view.LayoutInflater
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.DialogBedtimeBinding
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

object BedtimeDialog {

    fun show(context: Context, onSaved: (Bedtime) -> Unit) {
        val current = Bedtime.load(context)
        val view = DialogBedtimeBinding.inflate(LayoutInflater.from(context))
        var minuteOfDay = current.minuteOfDay
        val nights = current.nights.toMutableSet()

        view.enabled.isChecked = current.enabled
        view.time.text = format(context, minuteOfDay)
        view.time.setOnClickListener {
            TimePickerDialog(context, { _, hour, minute ->
                minuteOfDay = hour * 60 + minute
                view.time.text = format(context, minuteOfDay)
                view.enabled.isChecked = true
            }, minuteOfDay / 60, minuteOfDay % 60, DateFormat.is24HourFormat(context)).show()
        }
        val firstDay = WeekFields.of(Locale.getDefault()).firstDayOfWeek
        for (day in (0L..6L).map { firstDay.plus(it) }) {
            view.nights.addView(Chip(context, null, com.google.android.material.R.attr.chipStyle).apply {
                text = day.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                tag = day
                isCheckable = true
                isChecked = day in nights
                setOnCheckedChangeListener { _, checked -> if (checked) nights += day else nights -= day }
            })
        }
        if (current.repeatMinutes > 0) view.repeat.setText(current.repeatMinutes.toString())

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.bedtime_title)
            .setView(view.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm) { _, _ ->
                val saved = Bedtime(
                    view.enabled.isChecked, minuteOfDay, nights, view.repeat.text.toString().toIntOrNull() ?: 0
                )
                saved.save(context)
                onSaved(saved)
            }
            .show()
    }

    internal fun format(context: Context, minuteOfDay: Int): String = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
        .format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a"))
}
