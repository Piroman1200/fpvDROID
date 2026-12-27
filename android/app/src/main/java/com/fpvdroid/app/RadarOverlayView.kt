package com.fpvdroid.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Lightweight radar guidance drawn over the video SurfaceView. It never intercepts video/menu input. */
class RadarOverlayView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC107.toInt() }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        textSize = 12f * density
        textAlign = Paint.Align.CENTER
    }
    @Volatile private var guidance: RadarGuidance? = null

    fun showGuidance(value: RadarGuidance?) {
        guidance = value
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val g = guidance
        val radius = minOf(width, height) * 0.18f
        if (radius < 8f * density) return
        val cx = width - radius - 24f * density
        val cy = radius + 24f * density
        canvas.drawCircle(cx, cy, radius, ring)
        canvas.drawCircle(cx, cy, radius * 0.5f, guide)
        canvas.drawLine(cx - radius, cy, cx + radius, cy, guide)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, guide)
        if (g == null) {
            canvas.drawText("RADAR UNAVAILABLE", cx, cy + radius + 18f * density, text)
            return
        }
        dot.alpha = (g.alpha.coerceIn(0f, 1f) * 255).toInt()
        val x = cx + g.x.coerceIn(-1f, 1f) * radius
        val y = cy + g.y.coerceIn(-1f, 1f) * radius
        val dotRadius = (5f * density + (radius - 5f * density) * g.nearBlend.coerceIn(0f, 1f))
        canvas.drawCircle(x, y, dotRadius, dot)
        if (g.alpha > 0.05f) {
            text.textAlign = Paint.Align.RIGHT
            canvas.drawText(String.format(java.util.Locale.US, "%.0f m", g.distanceMeters),
                cx + radius, cy + radius + 18f * density, text)
            text.textAlign = Paint.Align.CENTER
        }
    }
}
