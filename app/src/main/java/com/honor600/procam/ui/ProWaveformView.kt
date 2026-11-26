package com.honor600.procam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.honor600.procam.color.LogProfileEngine
import kotlin.math.max

/**
 * Real-time Cinema Waveform / Luma Histogram & Log Transfer Curve Monitor View.
 *
 * Displays:
 * 1. Live 32-bin Luma IRE Histogram sampled from the OpenGL ES 3.0 output buffer.
 * 2. Exact mathematical transfer curve `y = f(x)` of the active Log profile
 *    (Honor Magic-Log, S-Log3, ARRI LogC3/C4, C-Log3, V-Log, Apple Log, etc.)
 * 3. Middle-Grey IRE reference line (e.g. 38% IRE for Magic-Log, 41% IRE for S-Log3).
 */
class ProWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var histogramBins = IntArray(32)
    private var activeLogProfile = LogProfileEngine.LogProfile.HONOR_MAGIC_LOG

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 14, 17, 23)
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 255, 193, 7)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(55, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }

    private val midGreyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 76, 175, 80)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val histPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 100, 181, 246)
        style = Paint.Style.FILL
    }

    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 193, 7)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 22f
        isFakeBoldText = true
    }

    private val curvePath = Path()

    fun updateTelemetry(bins: IntArray, profile: LogProfileEngine.LogProfile) {
        if (bins.size == 32) {
            histogramBins = bins
        }
        activeLogProfile = profile
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        // Background card
        canvas.drawRoundRect(0f, 0f, w, h, 14f, 14f, bgPaint)
        canvas.drawRoundRect(1f, 1f, w - 1f, h - 1f, 14f, 14f, borderPaint)

        val pad = 12f
        val plotW = w - pad * 2
        val plotH = h - pad * 2 - 22f
        val topY = pad + 22f

        // 25%, 50%, 75% IRE grid lines
        for (pct in listOf(0.25f, 0.50f, 0.75f)) {
            val y = topY + plotH * (1f - pct)
            canvas.drawLine(pad, y, pad + plotW, y, gridPaint)
        }

        // Middle Grey IRE reference line for active Log profile
        val midGreyY = topY + plotH * (1f - activeLogProfile.midGreyIre / 100f)
        canvas.drawLine(pad, midGreyY, pad + plotW, midGreyY, midGreyPaint)

        // Draw 32-bin Luma Histogram bars
        val maxCount = max(1, histogramBins.maxOrNull() ?: 1)
        val barW = plotW / 32f
        for (i in 0 until 32) {
            val norm = (histogramBins[i].toFloat() / maxCount.toFloat()).coerceIn(0f, 1f)
            val barH = norm * plotH
            val left = pad + i * barW
            val top = topY + plotH - barH
            canvas.drawRect(left, top, left + barW * 0.85f, topY + plotH, histPaint)
        }

        // Draw active Log transfer curve y = f(x)
        curvePath.reset()
        val steps = 48
        for (i in 0..steps) {
            val xNorm = i.toFloat() / steps.toFloat()
            val yNorm = LogProfileEngine.evaluateForward(activeLogProfile, xNorm)
            val px = pad + xNorm * plotW
            val py = topY + (1f - yNorm) * plotH
            if (i == 0) curvePath.moveTo(px, py) else curvePath.lineTo(px, py)
        }
        canvas.drawPath(curvePath, curvePaint)

        // Header telemetry text
        val title = "${activeLogProfile.shortTag} • ${activeLogProfile.dynamicRangeStops} Stops • Mid ${activeLogProfile.midGreyIre}% IRE"
        canvas.drawText(title, pad, pad + 16f, labelPaint)
    }
}
