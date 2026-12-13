package com.offline.videomerger

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import java.io.File
import java.io.FileOutputStream

class OverlayPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var rawLogoBitmap: Bitmap? = null
    var logoBitmap: Bitmap? = null
        private set

    var removeLogoBg: Boolean = false
        set(value) {
            field = value
            rebuildProcessedLogo()
        }

    var logoOpacity: Float = 1.0f
        set(value) {
            field = value.coerceIn(0.10f, 1.0f)
            invalidate()
        }

    var logoXFrac: Float = 0.06f
    var logoYFrac: Float = 0.08f
    var logoWidthFrac: Float = 0.18f
        set(value) {
            field = value.coerceIn(0.05f, 0.50f)
            invalidate()
        }

    private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setSourceLogo(bmp: Bitmap?) {
        rawLogoBitmap = bmp
        rebuildProcessedLogo()
    }

    private fun rebuildProcessedLogo() {
        val srcBmp = rawLogoBitmap
        if (srcBmp == null) {
            logoBitmap = null
            invalidate()
            return
        }
        logoBitmap = if (removeLogoBg) stripSolidBackground(srcBmp) else srcBmp
        invalidate()
    }

    private fun stripSolidBackground(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val pixels = IntArray(w * h)
        out.getPixels(pixels, 0, w, 0, 0, w, h)
        // Sample top-left corner color as background color
        val bg = pixels[0]
        val bgR = Color.red(bg)
        val bgG = Color.green(bg)
        val bgB = Color.blue(bg)
        val tol = 48
        for (i in pixels.indices) {
            val c = pixels[i]
            val a = Color.alpha(c)
            if (a == 0) continue
            val dr = kotlin.math.abs(Color.red(c) - bgR)
            val dg = kotlin.math.abs(Color.green(c) - bgG)
            val db = kotlin.math.abs(Color.blue(c) - bgB)
            val dist = (dr + dg + db) / 3
            if (dist < tol) {
                pixels[i] = Color.argb(0, Color.red(c), Color.green(c), Color.blue(c))
            } else if (dist < tol + 24) {
                val newA = ((dist - tol) * a) / 24
                pixels[i] = Color.argb(newA.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
            }
        }
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    fun renderLogoToPng(cacheDir: File): String? {
        val bmp = logoBitmap ?: return null
        val outBmp = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(outBmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = (logoOpacity * 255f).toInt().coerceIn(25, 255) }
        c.drawBitmap(bmp, 0f, 0f, p)
        val out = File(cacheDir, "logo_overlay_${System.currentTimeMillis()}.png")
        FileOutputStream(out).use { fos -> outBmp.compress(Bitmap.CompressFormat.PNG, 100, fos) }
        outBmp.recycle()
        return out.absolutePath
    }

    var overlayText: String = ""
        set(value) {
            field = value
            invalidate()
        }

    var textXFrac: Float = 0.10f
    var textYFrac: Float = 0.72f
    var textSizeSp: Float = 42f
        set(value) {
            field = value.coerceIn(18f, 100f)
            invalidate()
        }
    var textColor: Int = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }
    var fontStyleIndex: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#475569")
        textSize = 28f
        textAlign = Paint.Align.CENTER
    }
    private val logoRect = RectF()
    private val textRect = RectF()
    private var draggingTarget: Int = 0 // 0=none, 1=logo, 2=text
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private fun resolveTypeface(): Typeface {
        return when (fontStyleIndex) {
            1 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            2 -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            3 -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
            4 -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            else -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }

    private fun makeTextPaints(scaleFactor: Float): Pair<Paint, Paint> {
        val tf = resolveTypeface()
        val px = textSizeSp * scaleFactor
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            textSize = px
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = (px * 0.14f).coerceAtLeast(3f)
            strokeJoin = Paint.Join.ROUND
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            textSize = px
            color = textColor
            style = Paint.Style.FILL
        }
        return stroke to fill
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(2f, 2f, w - 2f, h - 2f, borderPaint)

        if (logoBitmap == null && overlayText.isBlank()) {
            canvas.drawText("Video Screen Preview (Drag Logo / Text)", w / 2f, h / 2f, hintPaint)
            return
        }

        logoBitmap?.let { bmp ->
            val lw = w * logoWidthFrac
            val lh = lw * (bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat())
            val lx = (logoXFrac * w).coerceIn(0f, (w - lw).coerceAtLeast(0f))
            val ly = (logoYFrac * h).coerceIn(0f, (h - lh).coerceAtLeast(0f))
            logoRect.set(lx, ly, lx + lw, ly + lh)
            logoPaint.alpha = (logoOpacity * 255f).toInt().coerceIn(25, 255)
            canvas.drawBitmap(bmp, null, logoRect, logoPaint)
        } ?: logoRect.setEmpty()

        if (overlayText.isNotBlank()) {
            val (stroke, fill) = makeTextPaints(w / 720f)
            val tw = fill.measureText(overlayText)
            val fm = fill.fontMetrics
            val th = fm.descent - fm.ascent
            val tx = (textXFrac * w).coerceIn(0f, (w - tw).coerceAtLeast(0f))
            val ty = (textYFrac * h).coerceIn(0f, (h - th).coerceAtLeast(0f))
            textRect.set(tx, ty, tx + tw, ty + th)
            canvas.drawText(overlayText, tx, ty - fm.ascent, stroke)
            canvas.drawText(overlayText, tx, ty - fm.ascent, fill)
        } else {
            textRect.setEmpty()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.x
                lastTouchY = event.y
                draggingTarget = when {
                    !textRect.isEmpty && textRect.contains(event.x, event.y) -> 2
                    !logoRect.isEmpty && logoRect.contains(event.x, event.y) -> 1
                    !textRect.isEmpty -> 2
                    !logoRect.isEmpty -> 1
                    else -> 0
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = (event.x - lastTouchX) / w
                val dy = (event.y - lastTouchY) / h
                lastTouchX = event.x
                lastTouchY = event.y
                if (draggingTarget == 1) {
                    logoXFrac = (logoXFrac + dx).coerceIn(0f, 0.92f)
                    logoYFrac = (logoYFrac + dy).coerceIn(0f, 0.92f)
                    invalidate()
                } else if (draggingTarget == 2) {
                    textXFrac = (textXFrac + dx).coerceIn(0f, 0.92f)
                    textYFrac = (textYFrac + dy).coerceIn(0f, 0.92f)
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggingTarget = 0
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    fun renderTextToPng(cacheDir: File, videoWidth: Int): String? {
        if (overlayText.isBlank()) return null
        val scale = (videoWidth.coerceAtLeast(720) / 720f)
        val (stroke, fill) = makeTextPaints(scale)
        val pad = (16f * scale).toInt()
        val tw = fill.measureText(overlayText).toInt().coerceAtLeast(10)
        val fm = fill.fontMetrics
        val th = (fm.descent - fm.ascent).toInt().coerceAtLeast(10)

        val bmp = Bitmap.createBitmap(tw + pad * 2, th + pad * 2, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawText(overlayText, pad.toFloat(), pad - fm.ascent, stroke)
        c.drawText(overlayText, pad.toFloat(), pad - fm.ascent, fill)

        val out = File(cacheDir, "text_overlay_${System.currentTimeMillis()}.png")
        FileOutputStream(out).use { fos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bmp.recycle()
        return out.absolutePath
    }
}
