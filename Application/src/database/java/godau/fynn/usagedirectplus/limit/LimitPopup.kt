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
import android.view.WindowManager
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.databinding.PopupLimitBinding

/** The card shown on top of the app in use. Main thread only. */
class LimitPopup(private val context: Context) {

    private val windows = context.getSystemService(WindowManager::class.java)
    private var shown: PopupLimitBinding? = null

    fun show(title: String, text: String, color: Int) {
        dismiss()
        val view = PopupLimitBinding.inflate(LayoutInflater.from(ContextThemeWrapper(context, R.style.AppTheme)))
        view.swatch.setBackgroundColor(color)
        view.title.text = title
        view.text.text = text
        view.close.setOnClickListener { dismiss() }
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
        } catch (e: RuntimeException) {
            Log.w("LimitPopup", "Could not show popup", e) // permission withdrawn in the meantime
        }
    }

    fun dismiss() {
        shown?.let { windows.removeView(it.root) }
        shown = null
    }
}
