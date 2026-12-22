package com.offline.videomerger

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs

class LogoRemoverView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class BrushStroke(
        val points: MutableList<Pair<Float, Float>> = mutableListOf(),
        val radiusPxView: Float = 16f
    )

    data class MaskResult(
        val maskBitmap: Bitmap,
        val minX: Int,
        val minY: Int,
        val maxX: Int,
        val maxY: Int
    )

    var previewBitmap: Bitmap? = null
        set(value) {
            field = value
            clearWandMask()
            invalidate()
        }

    /** True = Photo Mode (Smart Wand or Brush + Pinch-Zoom); False = Video Tight Red Box */
    var brushMode: Boolean = false
        set(value) {
            field = value
            clearMask()
            resetZoom()
            invalidate()
        }

    /** True = 1-Tap Smart Magic Wand Select; False = Manual Finger Brush */
    var smartWandMode: Boolean = true

    /** Controls Brush diameter in Brush mode, and Color Tolerance (25..95) in 1-Tap Smart mode */
    var brushSizePx: Float = 32f
        set(value) {
            field = value.coerceIn(10f, 95f)
            invalidate()
        }

    var zoomScale: Float = 1f
        private set
    private var panX: Float = 0f
    private var panY: Float = 0f
    private var wasMultiTouch = false
    private var prevMidX = 0f
    private var prevMidY = 0f

    // Video Red Box state
    var boxXFrac: Float = 0.84f
    var boxYFrac: Float = 0.84f
    var boxWFrac: Float = 0.10f
        set(value) {
            field = value.coerceIn(0.04f, 0.50f)
            boxXFrac = boxXFrac.coerceIn(0f, (1f - field).coerceAtLeast(0f))
            invalidate()
        }
    var boxHFrac: Float = 0.10f
        set(value) {
            field = value.coerceIn(0.04f, 0.40f)
            boxYFrac = boxYFrac.coerceIn(0f, (1f - field).coerceAtLeast(0f))
            invalidate()
        }

    private val strokes = mutableListOf<BrushStroke>()
    private var activeStroke: BrushStroke? = null
    private var wandMaskBmp: Bitmap? = null
    private var wandHasPixels = false
    private var wandMinX = 0
    private var wandMinY = 0
    private var wandMaxX = 0
    private var wandMaxY = 0

    private var touchX = -1f
    private var touchY = -1f
    private var isTouching = false

    private val imgRect = RectF()
    private val boxRect = RectF()
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!brushMode) return false
                val newScale = (zoomScale * detector.scaleFactor).coerceIn(1f, 6f)
                zoomScale = newScale
                if (zoomScale <= 1.02f) {
                    zoomScale = 1f
                    panX = 0f
                    panY = 0f
                } else {
                    clampPan()
                }
                invalidate()
                return true
            }
        }
    )

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#272730")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#71717A")
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }
    private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(60, 239, 68, 68)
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
    private val brushDrawPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(145, 244, 63, 94)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val brushDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(145, 244, 63, 94)
        style = Paint.Style.FILL
    }
    private val brushCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val zoomPillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 9, 9, 11)
        style = Paint.Style.FILL
    }
    private val zoomPillText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E4E4E7")
        textSize = 24f
        textAlign = Paint.Align.CENTER
    }

    private fun clampPan() {
        val maxPanX = (width * (zoomScale - 1f)) / 2f + 40f
        val maxPanY = (height * (zoomScale - 1f)) / 2f + 40f
        panX = panX.coerceIn(-maxPanX, maxPanX)
        panY = panY.coerceIn(-maxPanY, maxPanY)
    }

    fun resetZoom() {
        zoomScale = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    fun hasMask(): Boolean = strokes.isNotEmpty() || wandHasPixels

    private fun clearWandMask() {
        wandMaskBmp?.recycle()
        wandMaskBmp = null
        wandHasPixels = false
    }

    fun clearMask() {
        strokes.clear()
        activeStroke = null
        clearWandMask()
        invalidate()
    }

    /** 1-Tap Magic Wand: local BFS flood-fill from tapped pixel selecting ONLY connected logo pixels! */
    private fun performSmartWandSelect(fx: Float, fy: Float) {
        val src = previewBitmap ?: return
        val w = src.width
        val h = src.height
        if (w <= 2 || h <= 2) return

        val sx = (fx * w).toInt().coerceIn(0, w - 1)
        val sy = (fy * h).toInt().coerceIn(0, h - 1)

        // Local ROI around tap point so it runs in <30ms even on 4K photos & never leaks across whole image
        val maxRadius = (minOf(w, h) * 0.22f).toInt().coerceIn(80, 260)
        val rx0 = (sx - maxRadius).coerceAtLeast(0)
        val ry0 = (sy - maxRadius).coerceAtLeast(0)
        val rx1 = (sx + maxRadius).coerceAtMost(w - 1)
        val ry1 = (sy + maxRadius).coerceAtMost(h - 1)
        val rw = rx1 - rx0 + 1
        val rh = ry1 - ry0 + 1

        val pixels = IntArray(rw * rh)
        src.getPixels(pixels, 0, rw, rx0, ry0, rw, rh)

        val lsx = sx - rx0
        val lsy = sy - ry0
        val seedColor = pixels[lsy * rw + lsx]
        val sr = Color.red(seedColor)
        val sg = Color.green(seedColor)
        val sb = Color.blue(seedColor)

        // Color tolerance scaled from brushSizePx (10..95 -> tolerance 24..90)
        val tol = (18 + (brushSizePx * 0.78f)).toInt().coerceIn(22, 95)

        val visited = BooleanArray(rw * rh)
        val selected = BooleanArray(rw * rh)
        val queue = IntArray(rw * rh)
        var head = 0
        var tail = 0
        val startIdx = lsy * rw + lsx
        visited[startIdx] = true
        selected[startIdx] = true
        queue[tail++] = startIdx

        val dx4 = intArrayOf(1, -1, 0, 0)
        val dy4 = intArrayOf(0, 0, 1, -1)

        while (head < tail) {
            val cur = queue[head++]
            val cx = cur % rw
            val cy = cur / rw
            for (d in 0 until 4) {
                val nx = cx + dx4[d]
                val ny = cy + dy4[d]
                if (nx in 0 until rw && ny in 0 until rh) {
                    val nIdx = ny * rw + nx
                    if (!visited[nIdx]) {
                        visited[nIdx] = true
                        val c = pixels[nIdx]
                        val diff = abs(Color.red(c) - sr) + abs(Color.green(c) - sg) + abs(Color.blue(c) - sb)
                        if (diff <= tol * 3 / 2) {
                            selected[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }
            }
        }

        // Dilate selection by 2px to cleanly capture anti-aliased logo edges!
        val dilated = BooleanArray(rw * rh)
        var localMinX = rw
        var localMinY = rh
        var localMaxX = 0
        var localMaxY = 0
        for (y in 0 until rh) {
            val rowOff = y * rw
            for (x in 0 until rw) {
                if (!selected[rowOff + x]) continue
                for (dy in -2..2) {
                    val ny = y + dy
                    if (ny !in 0 until rh) continue
                    val nRow = ny * rw
                    for (dx in -2..2) {
                        val nx = x + dx
                        if (nx !in 0 until rw) continue
                        dilated[nRow + nx] = true
                        if (nx < localMinX) localMinX = nx
                        if (nx > localMaxX) localMaxX = nx
                        if (ny < localMinY) localMinY = ny
                        if (ny > localMaxY) localMaxY = ny
                    }
                }
            }
        }

        val mask = wandMaskBmp?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(true)
            wandMaskBmp = this
        }

        val outPixels = IntArray(rw * rh)
        mask.getPixels(outPixels, 0, rw, rx0, ry0, rw, rh)
        val highlightColor = Color.argb(160, 244, 63, 94)
        for (i in 0 until rw * rh) {
            if (dilated[i]) outPixels[i] = highlightColor
        }
        mask.setPixels(outPixels, 0, rw, rx0, ry0, rw, rh)

        val gx0 = rx0 + localMinX
        val gy0 = ry0 + localMinY
        val gx1 = rx0 + localMaxX
        val gy1 = ry0 + localMaxY
        if (!wandHasPixels) {
            wandMinX = gx0; wandMinY = gy0; wandMaxX = gx1; wandMaxY = gy1
            wandHasPixels = true
        } else {
            wandMinX = minOf(wandMinX, gx0)
            wandMinY = minOf(wandMinY, gy0)
            wandMaxX = maxOf(wandMaxX, gx1)
            wandMaxY = maxOf(wandMaxY, gy1)
        }
        invalidate()
    }

    fun buildMaskForBitmap(imgW: Int, imgH: Int): MaskResult? {
        if (!hasMask() || imgW <= 0 || imgH <= 0) return null
        val maskBmp = Bitmap.createBitmap(imgW, imgH, Bitmap.Config.ARGB_8888)
        maskBmp.setHasAlpha(true)
        val c = Canvas(maskBmp)

        var minX = imgW
        var minY = imgH
        var maxX = 0
        var maxY = 0

        // Include 1-Tap Magic Wand mask if present
        val wm = wandMaskBmp
        if (wandHasPixels && wm != null) {
            c.drawBitmap(wm, null, RectF(0f, 0f, imgW.toFloat(), imgH.toFloat()), null)
            minX = minOf(minX, wandMinX)
            minY = minOf(minY, wandMinY)
            maxX = maxOf(maxX, wandMaxX)
            maxY = maxOf(maxY, wandMaxY)
        }

        // Include manual Finger Brush strokes if present
        val scaleToImg = if (imgRect.width() > 1f) (imgW / imgRect.width()) else 1f
        val pStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.RED
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val pDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.RED
            style = Paint.Style.FILL
        }

        for (s in strokes) {
            if (s.points.isEmpty()) continue
            val rImg = (s.radiusPxView * scaleToImg).coerceAtLeast(2.5f)
            val radInt = rImg.toInt() + 2
            pStroke.strokeWidth = rImg * 2f

            if (s.points.size == 1) {
                val px = s.points[0].first * imgW
                val py = s.points[0].second * imgH
                c.drawCircle(px, py, rImg, pDot)
                minX = minOf(minX, (px - radInt).toInt())
                minY = minOf(minY, (py - radInt).toInt())
                maxX = maxOf(maxX, (px + radInt).toInt())
                maxY = maxOf(maxY, (py + radInt).toInt())
            } else {
                val path = Path()
                s.points.forEachIndexed { i, pt ->
                    val px = pt.first * imgW
                    val py = pt.second * imgH
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    minX = minOf(minX, (px - radInt).toInt())
                    minY = minOf(minY, (py - radInt).toInt())
                    maxX = maxOf(maxX, (px + radInt).toInt())
                    maxY = maxOf(maxY, (py + radInt).toInt())
                }
                c.drawPath(path, pStroke)
            }
        }

        minX = minX.coerceIn(0, imgW - 1)
        minY = minY.coerceIn(0, imgH - 1)
        maxX = maxX.coerceIn(minX, imgW - 1)
        maxY = maxY.coerceIn(minY, imgH - 1)
        return MaskResult(maskBmp, minX, minY, maxX, maxY)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(2f, 2f, w - 2f, h - 2f, borderPaint)

        val bmp = previewBitmap
        if (bmp == null) {
            canvas.drawText("Photo ya Video select karo", w / 2f, h / 2f, hintPaint)
            imgRect.set(0f, 0f, w, h)
            return
        }

        val scale = minOf(w / bmp.width.coerceAtLeast(1), h / bmp.height.coerceAtLeast(1))
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = (w - dw) / 2f
        val top = (h - dh) / 2f
        imgRect.set(left, top, left + dw, top + dh)

        if (brushMode) {
            canvas.save()
            canvas.translate(w / 2f + panX, h / 2f + panY)
            canvas.scale(zoomScale, zoomScale)
            canvas.translate(-w / 2f, -h / 2f)

            canvas.drawBitmap(bmp, null, imgRect, null)
            canvas.clipRect(imgRect)

            val wm = wandMaskBmp
            if (wandHasPixels && wm != null) {
                canvas.drawBitmap(wm, null, imgRect, null)
            }

            for (s in strokes) {
                if (s.points.isEmpty()) continue
                brushDrawPaint.strokeWidth = s.radiusPxView * 2f
                if (s.points.size == 1) {
                    val px = imgRect.left + s.points[0].first * imgRect.width()
                    val py = imgRect.top + s.points[0].second * imgRect.height()
                    canvas.drawCircle(px, py, s.radiusPxView, brushDotPaint)
                } else {
                    val path = Path()
                    s.points.forEachIndexed { i, pt ->
                        val px = imgRect.left + pt.first * imgRect.width()
                        val py = imgRect.top + pt.second * imgRect.height()
                        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    canvas.drawPath(path, brushDrawPaint)
                }
            }
            canvas.restore()

            if (!smartWandMode && isTouching && !wasMultiTouch && touchX >= 0f && touchY >= 0f) {
                canvas.drawCircle(touchX, touchY, brushSizePx / 2f, brushCursorPaint)
            }
            if (zoomScale > 1.05f) {
                val pill = RectF(16f, 16f, 116f, 54f)
                canvas.drawRoundRect(pill, 19f, 19f, zoomPillBg)
                canvas.drawText(String.format("%.1fx", zoomScale), pill.centerX(), pill.centerY() + 8f, zoomPillText)
            }
        } else {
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
    }

    private fun screenToImageFrac(sx: Float, sy: Float): Pair<Float, Float> {
        val w = width.toFloat()
        val h = height.toFloat()
        val ux = (sx - w / 2f - panX) / zoomScale + w / 2f
        val uy = (sy - h / 2f - panY) / zoomScale + h / 2f
        val iw = imgRect.width().coerceAtLeast(1f)
        val ih = imgRect.height().coerceAtLeast(1f)
        val fx = ((ux - imgRect.left) / iw).coerceIn(0f, 1f)
        val fy = ((uy - imgRect.top) / ih).coerceIn(0f, 1f)
        return fx to fy
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val iw = imgRect.width().coerceAtLeast(1f)
        val ih = imgRect.height().coerceAtLeast(1f)

        if (brushMode) {
            if (previewBitmap == null) return false
            parent?.requestDisallowInterceptTouchEvent(true)
            scaleDetector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    wasMultiTouch = false
                    isTouching = true
                    touchX = event.x
                    touchY = event.y
                    if (!smartWandMode) {
                        val pt = screenToImageFrac(event.x, event.y)
                        val stroke = BrushStroke(radiusPxView = (brushSizePx / 2f) / zoomScale)
                        stroke.points.add(pt)
                        strokes.add(stroke)
                        activeStroke = stroke
                        invalidate()
                    }
                    return true
                }

                MotionEvent.ACTION_POINTER_DOWN -> {
                    wasMultiTouch = true
                    val cur = activeStroke
                    if (cur != null && cur.points.size <= 3) {
                        strokes.remove(cur)
                    }
                    activeStroke = null
                    if (event.pointerCount >= 2) {
                        prevMidX = (event.getX(0) + event.getX(1)) / 2f
                        prevMidY = (event.getY(0) + event.getY(1)) / 2f
                    }
                    invalidate()
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount >= 2) {
                        wasMultiTouch = true
                        val midX = (event.getX(0) + event.getX(1)) / 2f
                        val midY = (event.getY(0) + event.getY(1)) / 2f
                        panX += (midX - prevMidX)
                        panY += (midY - prevMidY)
                        prevMidX = midX
                        prevMidY = midY
                        clampPan()
                        invalidate()
                        return true
                    }
                    if (!wasMultiTouch && !smartWandMode) {
                        touchX = event.x
                        touchY = event.y
                        val pt = screenToImageFrac(event.x, event.y)
                        activeStroke?.points?.add(pt)
                        invalidate()
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP && smartWandMode && !wasMultiTouch) {
                        val pt = screenToImageFrac(event.x, event.y)
                        performSmartWandSelect(pt.first, pt.second)
                    }
                    isTouching = false
                    activeStroke = null
                    wasMultiTouch = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
            return true
        }

        // Video Red Box drag
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                lastX = event.x
                lastY = event.y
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
