// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import com.google.android.material.chip.Chip
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.PopupLimitBinding

/** The card shown on top of the app in use. Main thread only. */
class LimitPopup(private val context: Context) {

    private val windows = context.getSystemService(WindowManager::class.java)
    private var shown: PopupLimitBinding? = null

    private class Message(val text: String, val mute: (() -> Unit)?, val snooze: ((Int) -> Unit)?)

    /** By title, what is on the screen and not dismissed yet. The newest is last. */
    private val unread = LinkedHashMap<String, Message>()

    /**
     * Reminders that are still on the screen stay there below the new one.
     *
     * @param mute Label and action of a button to not be reminded again, if any
     * @param snooze Called with the minutes that the user does not want to be reminded for
     */
    fun show(
        title: String, text: String, color: Int, mute: Pair<String, () -> Unit>? = null, snooze: ((Int) -> Unit)? = null
    ) {
        val messages = LinkedHashMap(unread)
        dismiss()
        messages.remove(title)
        val older = messages.entries.reversed().map { context.getString(R.string.category_total, it.key, it.value.text) }
        messages[title] = Message(text, mute?.second, snooze)
        val mutes = messages.values.mapNotNull { it.mute }

        val view = PopupLimitBinding.inflate(LayoutInflater.from(ContextThemeWrapper(context, R.style.AppTheme)))
        view.swatch.setBackgroundColor(color)
        view.title.text = title
        view.text.text = (listOf(text) + older).joinToString("\n")
        view.close.setOnClickListener { dismiss() }
        if (mutes.isNotEmpty()) {
            view.mute.visibility = View.VISIBLE
            view.mute.text = mute?.first ?: context.getString(R.string.limit_mute)
            view.mute.setOnClickListener {
                dismiss()
                mutes.forEach { it() }
            }
        }
        val snoozes = messages.values.mapNotNull { it.snooze }
        if (snoozes.isNotEmpty()) {
            view.snooze.visibility = View.VISIBLE
            view.snooze.setOnClickListener {
                view.silence.visibility = View.GONE
                view.durations.visibility = View.VISIBLE
            }
            for (minutes in DURATIONS) view.durations.addView(
                Chip(view.root.context, null, com.google.android.material.R.attr.chipStyle).apply {
                    setText(describeDuration(context, minutes))
                    setOnClickListener {
                        dismiss()
                        snoozes.forEach { it(minutes) }
                    }
                }
            )
        }
        view.leave.setOnClickListener {
            dismiss()
            context.startActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // The app below stays usable, and typing in it is not interrupted
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }
        try {
            windows.addView(view.root, params)
            shown = view
            unread.putAll(messages)
        } catch (e: RuntimeException) {
            Log.w("LimitPopup", "Could not show popup", e) // permission withdrawn in the meantime
        }
    }

    fun dismiss() {
        shown?.let { windows.removeView(it.root) }
        shown = null
        unread.clear()
    }

    companion object {
        /** In minutes */
        private val DURATIONS = listOf(15, 30, 60, 120, 240)

        fun describeDuration(context: Context, minutes: Int): String =
            if (minutes % 60 == 0) context.resources.getQuantityString(R.plurals.limit_hours, minutes / 60, minutes / 60)
            else context.resources.getQuantityString(R.plurals.limit_minutes, minutes, minutes)
    }
}
