// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Draws category usage as a pie, as lines (share or hours) or as stacked bars. */
class CategoryChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mode { PIE, SHARE, HOURS, BARS }

    data class Series(val id: Long?, val color: Int, val values: List<Float>)

    var onPeriodSelected: ((Int) -> Unit)? = null

    private var mode = Mode.PIE
    private var series: List<Series> = emptyList()
    private var labels: List<String> = emptyList()
    private var selectedPeriod = 0
    private var highlighted: Series? = null
    private var scroll = 0f

    private val density = resources.displayMetrics.density
    private val textColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val grid = Paint().apply { color = textColor; alpha = 50; strokeWidth = density }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textSize = 11 * resources.displayMetrics.scaledDensity
    }
    private val path = Path()
    private val rect = RectF()

    private val plotLeft = 44 * density
    private val plotTop = 12 * density
    private val plotBottom get() = height - 28 * density
    private val plotWidth get() = width - plotLeft - 12 * density
    private val step get() = max(48 * density, if (labels.isEmpty()) 0f else plotWidth / labels.size)
    private val maxScroll get() = max(0f, step * labels.size - plotWidth)

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (mode == Mode.PIE || maxScroll == 0f) return false
            parent.requestDisallowInterceptTouchEvent(true)
            scroll = (scroll - distanceX).coerceIn(0f, maxScroll)
            invalidate()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (mode == Mode.PIE || labels.isEmpty() || e.x < plotLeft) return false
            val index = ((e.x - plotLeft + maxScroll - scroll) / step).toInt()
            if (index in labels.indices) onPeriodSelected?.invoke(index)
            performClick()
            return true
        }
    })

    /** [scroll] counts back from the newest period, so the latest data is what you see first. */
    fun show(mode: Mode, series: List<Series>, labels: List<String>, selectedPeriod: Int, highlightedId: Long?, highlight: Boolean) {
        if (labels.size != this.labels.size || mode != this.mode) scroll = 0f
        this.mode = mode
        this.series = series
        this.labels = labels
        this.selectedPeriod = selectedPeriod
        highlighted = if (highlight) series.firstOrNull { it.id == highlightedId } else null
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent) = gestures.onTouchEvent(event) || super.onTouchEvent(event)

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (series.isEmpty() || labels.isEmpty()) return
        if (mode == Mode.PIE) drawPie(canvas) else drawPlot(canvas)
    }

    private fun drawPie(canvas: Canvas) {
        val values = series.map { it.values.getOrElse(selectedPeriod) { 0f } }
        val total = values.sum()
        if (total <= 0f) return
        val radius = min(width, height) / 2f - 12 * density
        rect.set(width / 2f - radius, height / 2f - radius, width / 2f + radius, height / 2f + radius)
        var start = -90f
        series.forEachIndexed { i, item ->
            val sweep = 360 * values[i] / total
            fill.color = item.color
            fill.alpha = if (highlighted == null || highlighted == item) 255 else 90
            canvas.drawArc(rect, start, sweep, true, fill)
            start += sweep
        }
    }

    private fun drawPlot(canvas: Canvas) {
        val peak = when (mode) {
            Mode.BARS -> labels.indices.maxOf { p -> series.sumOf { it.values[p].toDouble() } }.toFloat()
            else -> series.maxOf { s -> s.values.maxOrNull() ?: 0f }
        }
        val tick = niceTick(peak, if (mode == Mode.SHARE) 0.05f else 1f)
        val top = tick * max(1, ceil(peak / tick).toInt())
        fun y(value: Float) = plotBottom - (plotBottom - plotTop) * value / top
        fun x(index: Int) = plotLeft + step * (index + 0.5f) - (maxScroll - scroll)

        text.textAlign = Paint.Align.RIGHT
        for (i in 0..Math.round(top / tick)) {
            val value = tick * i
            canvas.drawLine(plotLeft, y(value), plotLeft + plotWidth, y(value), grid)
            val label = if (mode == Mode.SHARE) "${Math.round(value * 100)}%" else "${Math.round(value)}h"
            canvas.drawText(label, plotLeft - 6 * density, y(value) + 4 * density, text)
        }

        canvas.save()
        canvas.clipRect(plotLeft, 0f, plotLeft + plotWidth, height.toFloat())
        canvas.drawLine(x(selectedPeriod), plotTop, x(selectedPeriod), plotBottom, grid)
        text.textAlign = Paint.Align.CENTER
        labels.forEachIndexed { i, label -> canvas.drawText(label, x(i), height - 10 * density, text) }

        if (mode == Mode.BARS) {
            for (i in labels.indices) {
                var base = 0f
                for (item in series) {
                    fill.color = item.color
                    fill.alpha = if (highlighted == null || highlighted == item) 255 else 70
                    val next = base + item.values[i]
                    canvas.drawRect(x(i) - step * 0.3f, y(next), x(i) + step * 0.3f, y(base), fill)
                    base = next
                }
            }
        } else {
            series.filter { it != highlighted }.forEach { drawLine(canvas, it, ::x, ::y) }
            highlighted?.let { drawLine(canvas, it, ::x, ::y) }
        }
        canvas.restore()
    }

    private fun drawLine(canvas: Canvas, item: Series, x: (Int) -> Float, y: (Float) -> Float) {
        val strong = highlighted == item
        line.color = item.color
        line.alpha = if (highlighted == null || strong) 255 else 80
        line.strokeWidth = (if (strong) 4 else 2) * density
        path.reset()
        item.values.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v)) }
        canvas.drawPath(path, line)
        // A single period has no line to draw, so dots are what makes it visible
        if (strong || item.values.size == 1) {
            fill.color = item.color
            item.values.forEachIndexed { i, v -> canvas.drawCircle(x(i), y(v), 4 * density, fill) }
        }
    }

    companion object {
        /** Smallest of 1, 2, 5, 10, 20… times [unit] that needs at most six grid lines. */
        internal fun niceTick(peak: Float, unit: Float): Float {
            var scale = unit
            while (true) {
                for (factor in intArrayOf(1, 2, 5)) if (peak <= scale * factor * 6) return scale * factor
                scale *= 10
            }
        }
    }
}
