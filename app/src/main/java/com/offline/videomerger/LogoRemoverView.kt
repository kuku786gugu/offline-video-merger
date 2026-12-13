package com.offline.videomerger

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

class LogoRemoverView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var previewBitmap: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    // Normalized relative to the actual drawn image rect (0f..1f)
    var boxXFrac: Float = 0.80f
    var boxYFrac: Float = 0.82f
    var boxWFrac: Float = 0.14f
        set(value) {
            field = value.coerceIn(0.04f, 0.50f)
            boxXFrac = boxXFrac.coerceIn(0f, (1f - field).coerceAtLeast(0f))
            invalidate()
        }
    var boxHFrac: Float = 0.12f
        set(value) {
            field = value.coerceIn(0.04f, 0.40f)
            boxYFrac = boxYFrac.coerceIn(0f, (1f - field).coerceAtLeast(0f))
            invalidate()
        }

    private val imgRect = RectF()
    private val boxRect = RectF()
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B")
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }
    private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(65, 239, 68, 68)
        style = Paint.Style.FILL
    }
    private val boxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EF4444")
        style = Paint.Style.STROKE
        strokeWidth = 4f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 22f
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(2f, 2f, w - 2f, h - 2f, borderPaint)

        val bmp = previewBitmap
        if (bmp == null) {
            canvas.drawText("Video ya Photo select karo — Red box logo par rakho", w / 2f, h / 2f, hintPaint)
            imgRect.set(0f, 0f, w, h)
            return
        }

        val scale = minOf(w / bmp.width.coerceAtLeast(1), h / bmp.height.coerceAtLeast(1))
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = (w - dw) / 2f
        val top = (h - dh) / 2f
        imgRect.set(left, top, left + dw, top + dh)
        canvas.drawBitmap(bmp, null, imgRect, null)

        val bx = imgRect.left + boxXFrac * imgRect.width()
        val by = imgRect.top + boxYFrac * imgRect.height()
        val bw = boxWFrac * imgRect.width()
        val bh = boxHFrac * imgRect.height()
        boxRect.set(bx, by, bx + bw, by + bh)

        canvas.drawRect(boxRect, boxFillPaint)
        canvas.drawRect(boxRect, boxStrokePaint)
        canvas.drawText("LOGO", boxRect.centerX(), (boxRect.top - 6f).coerceAtLeast(24f), labelPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val iw = imgRect.width().coerceAtLeast(1f)
        val ih = imgRect.height().coerceAtLeast(1f)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                lastX = event.x
                lastY = event.y
                // If user tapped outside the box, jump box center directly to finger!
                if (!boxRect.contains(event.x, event.y) && imgRect.contains(event.x, event.y)) {
                    val nx = ((event.x - imgRect.left) / iw) - (boxWFrac / 2f)
                    val ny = ((event.y - imgRect.top) / ih) - (boxHFrac / 2f)
                    boxXFrac = nx.coerceIn(0f, (1f - boxWFrac).coerceAtLeast(0f))
                    boxYFrac = ny.coerceIn(0f, (1f - boxHFrac).coerceAtLeast(0f))
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    val dx = (event.x - lastX) / iw
                    val dy = (event.y - lastY) / ih
                    lastX = event.x
                    lastY = event.y
                    boxXFrac = (boxXFrac + dx).coerceIn(0f, (1f - boxWFrac).coerceAtLeast(0f))
                    boxYFrac = (boxYFrac + dy).coerceIn(0f, (1f - boxHFrac).coerceAtLeast(0f))
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
