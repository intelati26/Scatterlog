// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.battery

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.abs

/** A line over time. Times without readings are bridged by a dashed line, and charging is shaded. */
class BatteryChartView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    data class Point(val time: Long, val value: Float, val shaded: Boolean)

    /** @param times Where to put which label below the chart */
    data class Axis(val start: Long, val end: Long, val times: List<Pair<Long, String>>, val values: List<Float>)

    /** Called with the time of the reading that is touched */
    var onSelected: ((Long) -> Unit)? = null

    private var points: List<Point> = emptyList()
    private var axis = Axis(0, 1, emptyList(), listOf(0f, 1f))
    private var format: (Float) -> String = { it.toString() }
    private var marked: Long? = null

    private val density = resources.displayMetrics.density
    private val textColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    private val color = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@BatteryChartView.color
        strokeWidth = 2 * density
        strokeCap = Paint.Cap.ROUND
    }
    private val gap = Paint(line).apply {
        style = Paint.Style.STROKE
        alpha = 130
        pathEffect = DashPathEffect(floatArrayOf(4 * density, 5 * density), 0f)
    }
    private val shade = Paint().apply { color = this@BatteryChartView.color; alpha = 40 }
    private val grid = Paint().apply { color = textColor; alpha = 50; strokeWidth = density }
    private val marker = Paint().apply { color = textColor; strokeWidth = density }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textSize = 11 * resources.displayMetrics.scaledDensity
    }

    private val left = 44 * density
    private val top = 10 * density
    private val right get() = width - 16 * density
    private val bottom get() = height - 24 * density

    private fun x(time: Long) = left + (right - left) * ((time - axis.start).toDouble() / (axis.end - axis.start)).toFloat()
    private fun y(value: Float) = bottom - (bottom - top) * (value - axis.values.first()) / (axis.values.last() - axis.values.first())

    fun show(points: List<Point>, axis: Axis, format: (Float) -> String) {
        this.points = points
        this.axis = axis
        this.format = format
        marked = null
        invalidate()
    }

    fun mark(time: Long) {
        marked = time
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for ((a, b) in points.zipWithNext()) {
            if (a.shaded && b.shaded) canvas.drawRect(x(a.time), top, x(b.time), bottom, shade)
        }
        text.textAlign = Paint.Align.RIGHT
        for (value in axis.values) {
            canvas.drawLine(left, y(value), right, y(value), grid)
            canvas.drawText(format(value), left - 6 * density, y(value) + text.textSize / 3, text)
        }
        text.textAlign = Paint.Align.CENTER
        for ((time, label) in axis.times) canvas.drawText(label, x(time), height - 8 * density, text)
        for ((a, b) in points.zipWithNext()) {
            canvas.drawLine(x(a.time), y(a.value), x(b.time), y(b.value), if (b.time - a.time > MAX_GAP) gap else line)
        }
        points.singleOrNull()?.let { canvas.drawCircle(x(it.time), y(it.value), 3 * density, line) }
        val point = points.firstOrNull { it.time == marked } ?: return
        canvas.drawLine(x(point.time), top, x(point.time), bottom, marker)
        canvas.drawCircle(x(point.time), y(point.value), 4 * density, line)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (points.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                onSelected?.invoke(points.minBy { abs(x(it.time) - event.x) }.time)
            MotionEvent.ACTION_UP -> performClick()
        }
        return true
    }

    companion object {
        /** Readings are due every 15 minutes, but Android may put them off a little */
        private const val MAX_GAP = 45 * 60_000L
    }
}
