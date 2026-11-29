package com.krisn.autofarmer

import android.content.Context
import android.graphics.*
import android.view.View

class DebugOverlayView(context: Context) : View(context) {
    private var boxes: List<DetectedBox> = emptyList()
    private var refLineX: Float? = null
    private var zoneHalfWidth: Float = 450f

    private val dropPaint = Paint().apply {
        color = Color.GREEN
        style = Paint.Style.STROKE
        strokeWidth = 5f
        isAntiAlias = true
    }
    private val playerPaint = Paint().apply {
        color = Color.CYAN
        style = Paint.Style.STROKE
        strokeWidth = 4f
        isAntiAlias = true
    }
    private val ignoredPaint = Paint().apply {
        color = Color.YELLOW
        style = Paint.Style.STROKE
        strokeWidth = 3f
        isAntiAlias = true
    }
    private val centerLinePaint = Paint().apply {
        color = Color.argb(180, 0, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
    }
    private val zoneWallPaint = Paint().apply {
        color = Color.argb(140, 0, 255, 120)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(10f, 10f), 0f)
    }
    private val textBgPaint = Paint().apply {
        color = Color.argb(200, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 24f
        isAntiAlias = true
        typeface = Typeface.MONOSPACE
    }

    fun updateDetections(newBoxes: List<DetectedBox>, referenceX: Float?, halfWidth: Float) {
        boxes = newBoxes
        refLineX = referenceX
        zoneHalfWidth = halfWidth
        postInvalidate()
    }

    fun clear() {
        boxes = emptyList()
        refLineX = null
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        refLineX?.let { rx ->
            canvas.drawLine(rx, 0f, rx, height.toFloat(), centerLinePaint)
            canvas.drawLine((rx - zoneHalfWidth).coerceAtLeast(2f), 0f, (rx - zoneHalfWidth).coerceAtLeast(2f), height.toFloat(), zoneWallPaint)
            canvas.drawLine((rx + zoneHalfWidth).coerceAtMost(width - 2f), 0f, (rx + zoneHalfWidth).coerceAtMost(width - 2f), height.toFloat(), zoneWallPaint)
        }

        for (item in boxes) {
            val isPlayer = item.label.contains("player", ignoreCase = true)
            val paint = when {
                item.isCollectible -> dropPaint
                isPlayer -> playerPaint
                else -> ignoredPaint
            }

            canvas.drawRect(item.box, paint)

            val tag = "${item.label} ${(item.conf * 100).toInt()}%"
            val tw = textPaint.measureText(tag)
            val top = (item.box.top - 28f).coerceAtLeast(28f)
            canvas.drawRect(item.box.left, top - 22f, item.box.left + tw + 12f, top + 6f, textBgPaint)
            canvas.drawText(tag, item.box.left + 6f, top, textPaint)
        }
    }
}
