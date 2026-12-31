// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.limit

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.SystemClock
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Chronometer
import godau.fynn.usagedirectplus.R
import godau.fynn.usagedirectplus.category.CategoryActivity
import godau.fynn.usagedirectplus.category.Section
import kotlin.math.abs

/** Today's time in the app in use, counting on top of it. Can be dragged elsewhere. Main thread only. */
class FloatingTimer(private val context: Context) {

    private val windows = context.getSystemService(WindowManager::class.java)
    private val preferences = context.getSharedPreferences("limits", Context.MODE_PRIVATE)
    private var shown: Chronometer? = null
    private var shownApp: String? = null

    /** @param usedMillis How long [app], which is in front, was used today. Counts on by itself until the next call. */
    fun show(app: String, usedMillis: Long) {
        val timer = shown ?: add() ?: return
        val base = SystemClock.elapsedRealtime() - usedMillis
        // Small differences would only make the seconds jump
        if (app != shownApp || abs(timer.base - base) > TOLERANCE) timer.base = base
        shownApp = app
    }

    fun hide() {
        shown?.let {
            it.stop()
            windows.removeView(it)
        }
        shown = null
        shownApp = null
    }

    private fun add(): Chronometer? {
        val view = LayoutInflater.from(ContextThemeWrapper(context, R.style.AppTheme))
            .inflate(R.layout.floating_timer, null) as Chronometer
        val metrics = context.resources.displayMetrics
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Android moves windows that would be off the screen to its edge, here the right one
            x = preferences.getInt(KEY_X, metrics.widthPixels)
            y = preferences.getInt(KEY_Y, (DEFAULT_Y * metrics.density).toInt())
        }
        makeMovable(view, params)
        return try {
            windows.addView(view, params)
            view.start()
            shown = view
            view
        } catch (e: RuntimeException) {
            Log.w("FloatingTimer", "Could not show timer", e) // permission withdrawn in the meantime
            null
        }
    }

    @SuppressLint("ClickableViewAccessibility") // performClick() is called for taps
    private fun makeMovable(view: View, params: WindowManager.LayoutParams) {
        view.setOnClickListener {
            context.startActivity(CategoryActivity.intent(context, Section.TODAY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var touchX = 0f
        var touchY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { _, event ->
            val metrics = context.resources.displayMetrics
            val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0)
            val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchX = event.rawX
                    touchY = event.rawY
                    startX = params.x.coerceIn(0, maxX)
                    startY = params.y.coerceIn(0, maxY)
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val x = event.rawX - touchX
                    val y = event.rawY - touchY
                    if (abs(x) > slop || abs(y) > slop) moved = true
                    if (moved) {
                        params.x = (startX + x.toInt()).coerceIn(0, maxX)
                        params.y = (startY + y.toInt()).coerceIn(0, maxY)
                        windows.updateViewLayout(view, params)
                    }
                }
                MotionEvent.ACTION_UP ->
                    if (moved) preferences.edit().putInt(KEY_X, params.x).putInt(KEY_Y, params.y).apply()
                    else view.performClick()
            }
            true
        }
    }

    private companion object {
        const val KEY_X = "timerX"
        const val KEY_Y = "timerY"
        /** In dp, below the title bar of most apps */
        const val DEFAULT_Y = 96
        const val TOLERANCE = 2_000L
    }
}
