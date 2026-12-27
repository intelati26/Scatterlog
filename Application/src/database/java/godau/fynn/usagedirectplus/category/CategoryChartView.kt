// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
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

    /** With [average], that is the line drawn, and the [values] only appear faintly behind few lines. */
    data class Series(val id: Long?, val color: Int, val values: List<Float>, val average: List<Float?>? = null)

    /**
     * @param visible How many periods fit on screen, or 0 to give each room for its label
     * @param allLabels Whether the labels are known to fit, so that none need to be left out
     */
    data class Axis(
        val labels: List<String>, val visible: Int = 0, val lastIncomplete: Boolean = false, val allLabels: Boolean = false
    )

    var onPeriodSelected: ((Int) -> Unit)? = null

    private var mode = Mode.PIE
    private var series: List<Series> = emptyList()
    private var axis = Axis(emptyList())
    private val labels get() = axis.labels
    private var limit: Float? = null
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
    private val dashes = DashPathEffect(floatArrayOf(5 * resources.displayMetrics.density, 4 * resources.displayMetrics.density), 0f)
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
    private val step: Float
        get() = when {
            labels.isEmpty() -> 48 * density
            axis.visible > 0 -> plotWidth / min(axis.visible, labels.size)
            else -> max(48 * density, plotWidth / labels.size)
        }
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

    /**
     * [scroll] counts back from the newest period, so the latest data is what you see first.
     *
     * @param highlighted One of [series], or null
     * @param limit Drawn across the chart, in the unit of the values
     */
    fun show(mode: Mode, series: List<Series>, axis: Axis, selectedPeriod: Int, highlighted: Series?, limit: Float? = null) {
        if (axis.labels.size != labels.size || mode != this.mode) scroll = 0f
        this.mode = mode
        this.series = series
        this.axis = axis
        this.limit = limit
        if (selectedPeriod != this.selectedPeriod && width > 0 && selectedPeriod >= 0) {
            val position = step * (selectedPeriod + 0.5f)
            scroll = scroll.coerceIn(
                (maxScroll - position + step / 2).coerceIn(0f, maxScroll),
                (maxScroll - position + plotWidth - step / 2).coerceIn(0f, maxScroll)
            )
        }
        this.selectedPeriod = selectedPeriod
        this.highlighted = highlighted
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
        // Scaled to what is on screen, so that one extreme day long ago does not flatten everything else
        val firstVisible = ((maxScroll - scroll) / step).toInt().coerceIn(labels.indices)
        val visible = firstVisible..(firstVisible + ceil(plotWidth / step).toInt()).coerceAtMost(labels.lastIndex)
        val peak = when (mode) {
            Mode.BARS -> visible.maxOf { p -> series.sumOf { it.values[p].toDouble() } }.toFloat()
            else -> series.maxOf { s ->
                max(if (showsValues(s)) visible.maxOf { s.values[it] } else 0f, visible.maxOf { s.average?.get(it) ?: 0f })
            }
        }.let { max(it, limit ?: 0f) }
        val tick = if (mode == Mode.SHARE) niceTick(peak, 0.05f) else timeTick(peak)
        val top = tick * max(1, ceil(peak / tick).toInt())
        fun y(value: Float) = plotBottom - (plotBottom - plotTop) * value / top
        fun x(index: Int) = plotLeft + step * (index + 0.5f) - (maxScroll - scroll)

        text.textAlign = Paint.Align.RIGHT
        for (i in 0..Math.round(top / tick)) {
            val value = tick * i
            canvas.drawLine(plotLeft, y(value), plotLeft + plotWidth, y(value), grid)
            val label = if (mode == Mode.SHARE) "${Math.round(value * 100)}%" else timeLabel(value)
            canvas.drawText(label, plotLeft - 6 * density, y(value) + 4 * density, text)
        }

        canvas.save()
        canvas.clipRect(if (axis.allLabels) 0f else plotLeft, 0f, width.toFloat(), height.toFloat()) // the newest label may use the margin
        text.textAlign = Paint.Align.CENTER
        // Counted from the newest one, which therefore always has its label
        val every = if (axis.allLabels) 1 else ceil(48 * density / step - 0.01f).toInt().coerceAtLeast(1)
        for (i in labels.indices.reversed() step every) canvas.drawText(labels[i], x(i), height - 10 * density, text)
        canvas.clipRect(plotLeft, 0f, plotLeft + plotWidth, height.toFloat())
        canvas.drawLine(x(selectedPeriod), plotTop, x(selectedPeriod), plotBottom, grid)

        if (mode == Mode.BARS) {
            for (i in labels.indices) {
                var base = 0f
                for (item in series) {
                    fill.color = item.color
                    fill.alpha = (if (highlighted == null || highlighted == item) 255 else 70) /
                        (if (axis.lastIncomplete && i == labels.lastIndex) 2 else 1)
                    val next = base + item.values[i]
                    canvas.drawRect(x(i) - step * 0.3f, y(next), x(i) + step * 0.3f, y(base), fill)
                    base = next
                }
            }
        } else {
            series.filter { it != highlighted }.forEach { drawLine(canvas, it, ::x, ::y) }
            highlighted?.let { drawLine(canvas, it, ::x, ::y) }
        }
        limit?.let {
            line.color = textColor
            line.alpha = 180
            line.strokeWidth = 1.5f * density
            line.pathEffect = dashes
            path.reset()
            path.moveTo(plotLeft, y(it))
            path.lineTo(plotLeft + plotWidth, y(it))
            canvas.drawPath(path, line)
            line.pathEffect = null
        }
        canvas.restore()
    }

    /** Daily values of many categories at once would hide the lines that matter. */
    private fun showsValues(item: Series) = item.average == null || item == highlighted || series.size <= 3

    private fun drawLine(canvas: Canvas, item: Series, x: (Int) -> Float, y: (Float) -> Float) {
        val strong = highlighted == item
        val alpha = if (highlighted == null || strong) 255 else 80
        val width = (if (strong) 4 else 2) * density
        val average = item.average
        if (average != null) {
            if (showsValues(item)) drawValues(canvas, item.color, item.values, alpha * 2 / 5, density, x, y)
            drawValues(canvas, item.color, average, alpha, width, x, y)
            return
        }
        drawValues(canvas, item.color, item.values, alpha, width, x, y)
        // A single period has no line to draw, so dots are what makes it visible
        if (strong && step > 12 * density || item.values.size == 1) {
            fill.color = item.color
            item.values.forEachIndexed { i, v -> canvas.drawCircle(x(i), y(v), 4 * density, fill) }
        }
    }

    /** The way to an unfinished period is dashed, as its value is going to change. */
    private fun drawValues(
        canvas: Canvas, color: Int, values: List<Float?>, alpha: Int, width: Float, x: (Int) -> Float, y: (Float) -> Float
    ) {
        line.color = color
        line.alpha = alpha
        line.strokeWidth = width
        path.reset()
        val last = values.lastIndex
        for (i in values.indices) {
            val value = values[i] ?: continue
            if (i == last && i > 0 && axis.lastIncomplete) {
                canvas.drawPath(path, line)
                path.reset()
                path.moveTo(x(i - 1), y(values[i - 1] ?: value))
                path.lineTo(x(i), y(value))
                line.pathEffect = dashes
            } else if (path.isEmpty) path.moveTo(x(i), y(value)) else path.lineTo(x(i), y(value))
        }
        canvas.drawPath(path, line)
        line.pathEffect = null
    }

    companion object {
        /** Hours between grid lines, at most six of them, on steps that make sense for time. */
        internal fun timeTick(peak: Float): Float =
            intArrayOf(5, 10, 15, 30).map { it / 60f }.firstOrNull { peak <= it * 6 } ?: niceTick(peak, 1f)

        internal fun timeLabel(hours: Float): String {
            val minutes = Math.round(hours * 60)
            return when {
                minutes % 60 == 0 -> "${minutes / 60}h"
                minutes < 60 -> "${minutes}m"
                else -> "%dh%02d".format(minutes / 60, minutes % 60)
            }
        }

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
