package com.example.documentanalyzer

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View

class DocumentOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f
        pathEffect = DashPathEffect(floatArrayOf(20f, 10f), 0f)
    }

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GREEN
        style = Paint.Style.STROKE
        strokeWidth = 10f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val path = Path()
    private var corners: List<PointF>? = null
    var isReady: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                guidePaint.color = if (value) Color.GREEN else Color.WHITE
                guidePaint.strokeWidth = if (value) 10f else 4f
                invalidate()
            }
        }

    val guideRect = RectF()

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = (right - left).toFloat()
        val h = (bottom - top).toFloat()
        
        var rectWidth = w * 0.8f
        var rectHeight = rectWidth * 1.414f // A4 aspect ratio
        
        if (rectHeight > h * 0.8f) {
            rectHeight = h * 0.8f
            rectWidth = rectHeight / 1.414f
        }
        
        val leftPos = (w - rectWidth) / 2f
        val topPos = (h - rectHeight) / 2f
        
        guideRect.set(leftPos, topPos, leftPos + rectWidth, topPos + rectHeight)
    }

    fun updateCorners(newCorners: List<PointF>?) {
        corners = newCorners
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        
        // Draw static guide frame only
        canvas.drawRect(guideRect, guidePaint)
    }
}