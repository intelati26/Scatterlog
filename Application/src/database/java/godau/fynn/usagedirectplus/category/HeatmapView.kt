// SPDX-License-Identifier: GPL-3.0-or-later
// Part of ScatterLog, a modified version of UsageDirectPlus (2026)

package godau.fynn.usagedirectplus.category

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors

/** Weekdays as rows and hours as columns, the more color the more use. */
class HeatmapView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    class Row(val label: String, val values: List<Float?>)

    private var rows: List<Row> = emptyList()
    private var hourLabels: List<String> = emptyList()
    private var color = 0

    private val density = resources.displayMetrics.density
    private val textColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textSize = 11 * resources.displayMetrics.scaledDensity
    }

    fun show(rows: List<Row>, hourLabels: List<String>, color: Int) {
        this.rows = rows
        this.hourLabels = hourLabels
        this.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (rows.isEmpty()) return
        val left = 44 * density
        val cellWidth = (width - left - 12 * density) / 24
        val cellHeight = (height - 24 * density) / rows.size
        val gap = density
        // Relative to the busiest hour, as few people use their phone for entire hours
        val peak = rows.maxOf { row -> row.values.maxOf { it ?: 0f } }.coerceAtLeast(0.01f)
        rows.forEachIndexed { r, row ->
            val top = r * cellHeight
            text.textAlign = Paint.Align.RIGHT
            canvas.drawText(row.label, left - 6 * density, top + cellHeight / 2 + 4 * density, text)
            row.values.forEachIndexed { hour, value ->
                if (value != null) {
                    fill.color = textColor
                    fill.alpha = 16
                    val x = left + hour * cellWidth
                    canvas.drawRect(x + gap, top + gap, x + cellWidth - gap, top + cellHeight - gap, fill)
                    fill.color = color
                    fill.alpha = (255 * value / peak).toInt()
                    canvas.drawRect(x + gap, top + gap, x + cellWidth - gap, top + cellHeight - gap, fill)
                }
            }
        }
        text.textAlign = Paint.Align.CENTER
        hourLabels.forEachIndexed { hour, label ->
            canvas.drawText(label, left + (hour + 0.5f) * cellWidth, height - 8 * density, text)
        }
    }
}
