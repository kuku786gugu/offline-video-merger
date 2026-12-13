package com.offline.videomerger

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import java.io.File
import java.nio.ByteBuffer

class OverlayPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    init {
        // Software layer ensures BlurMaskFilter & shadow styles match exported video 100%
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    private var videoBgBitmap: Bitmap? = null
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
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 215 }

    fun setVideoThumbnail(bmp: Bitmap?) {
        videoBgBitmap = bmp
        invalidate()
    }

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

    /**
     * Exports Logo as raw RGBA bytes (no PNG decoder needed in FFmpegKit!).
     * Returns Triple(filePath, width, height).
     */
    fun renderLogoToRawRgba(cacheDir: File, targetVideoWidth: Int): Triple<String, Int, Int>? {
        val bmp = logoBitmap ?: return null
        val vw = targetVideoWidth.coerceAtLeast(720)
        val outW = ((vw * logoWidthFrac).toInt().coerceAtLeast(32)) and -2
        val rawH = (outW * (bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat())).toInt().coerceAtLeast(16)
        val outH = (rawH and -2).coerceAtLeast(16)

        val outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val c = Canvas(outBmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = (logoOpacity * 255f).toInt().coerceIn(25, 255)
        }
        c.drawBitmap(bmp, null, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), p)

        val buf = ByteBuffer.allocate(outW * outH * 4)
        outBmp.copyPixelsToBuffer(buf)
        outBmp.recycle()

        val out = File(cacheDir, "logo_overlay_${System.currentTimeMillis()}.rgba")
        out.writeBytes(buf.array())
        return Triple(out.absolutePath, outW, outH)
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
        color = Color.parseColor("#64748B")
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }
    private val logoRect = RectF()
    private val textRect = RectF()
    private var draggingTarget: Int = 0 // 0=none, 1=logo, 2=text
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private fun resolveTypeface(): Typeface {
        return when (fontStyleIndex) {
            5 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            6 -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
            7 -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            8 -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            11 -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            else -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }

    private fun makeBaseFillPaint(scale: Float): Paint {
        val px = textSizeSp * scale
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = resolveTypeface()
            textSize = px
            color = textColor
            style = Paint.Style.FILL
            if (fontStyleIndex == 7) letterSpacing = 0.18f
            if (fontStyleIndex == 6) textSkewX = -0.22f
        }
    }

    private fun measureStyledBox(text: String, scale: Float): Triple<Float, Float, Float> {
        val fill = makeBaseFillPaint(scale)
        val tw = fill.measureText(text).coerceAtLeast(10f)
        val fm = fill.fontMetrics
        val th = (fm.descent - fm.ascent).coerceAtLeast(10f)
        val padX = when (fontStyleIndex) {
            3, 4, 8, 10 -> 26f * scale
            else -> 16f * scale
        }
        val padY = when (fontStyleIndex) {
            3, 4, 8, 10 -> 14f * scale
            else -> 12f * scale
        }
        return Triple(tw + padX * 2f, th + padY * 2f, padX)
    }

    private fun drawStyledText(canvas: Canvas, text: String, x: Float, y: Float, scale: Float) {
        val px = textSizeSp * scale
        val fill = makeBaseFillPaint(scale)
        val fm = fill.fontMetrics
        val tw = fill.measureText(text)
        val th = fm.descent - fm.ascent

        val padX = when (fontStyleIndex) {
            3, 4, 8, 10 -> 26f * scale
            else -> 16f * scale
        }
        val padY = when (fontStyleIndex) {
            3, 4, 8, 10 -> 14f * scale
            else -> 12f * scale
        }

        val box = RectF(x, y, x + tw + padX * 2f, y + th + padY * 2f)
        val baseX = x + padX
        val baseY = y + padY - fm.ascent

        when (fontStyleIndex) {
            0 -> {
                // YouTube Bold Outline (thick black stroke + crisp drop shadow)
                val shadow = Paint(fill).apply { color = Color.argb(190, 0, 0, 0) }
                canvas.drawText(text, baseX + 4f * scale, baseY + 4f * scale, shadow)
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.BLACK
                    strokeWidth = (px * 0.22f).coerceAtLeast(4f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, stroke)
                canvas.drawText(text, baseX, baseY, fill)
            }

            1 -> {
                // Neon Glow (bright glowing aura + white core)
                val glow = Paint(fill).apply {
                    color = textColor
                    maskFilter = BlurMaskFilter((px * 0.35f).coerceAtLeast(8f), BlurMaskFilter.Blur.NORMAL)
                }
                canvas.drawText(text, baseX, baseY, glow)
                canvas.drawText(text, baseX, baseY, glow)
                val outline = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = textColor
                    strokeWidth = (px * 0.10f).coerceAtLeast(2f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, outline)
                val core = Paint(fill).apply { color = Color.WHITE }
                canvas.drawText(text, baseX, baseY, core)
            }

            2 -> {
                // 3D Block Shadow (layered diagonal extrusion)
                val extrude = Paint(fill).apply { color = Color.parseColor("#0F172A") }
                for (step in 7 downTo 1) {
                    canvas.drawText(text, baseX + step * 1.4f * scale, baseY + step * 1.4f * scale, extrude)
                }
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.BLACK
                    strokeWidth = (px * 0.16f).coerceAtLeast(3f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, stroke)
                canvas.drawText(text, baseX, baseY, fill)
            }

            3 -> {
                // Dark Pill Banner (rounded dark capsule + colored border)
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 10, 15, 28) }
                val brd = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    color = textColor
                    strokeWidth = (3.5f * scale).coerceAtLeast(2f)
                }
                val r = box.height() * 0.45f
                canvas.drawRoundRect(box, r, r, bg)
                canvas.drawRoundRect(box, r, r, brd)
                canvas.drawText(text, baseX, baseY, fill)
            }

            4 -> {
                // Red YouTube Badge (bold red rounded box + white text)
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DC2626") }
                val r = 12f * scale
                canvas.drawRoundRect(box, r, r, bg)
                val whiteFill = Paint(fill).apply { color = Color.WHITE }
                canvas.drawText(text, baseX, baseY, whiteFill)
            }

            5 -> {
                // Gold Luxury Serif (metallic gold gradient + dark outline)
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.parseColor("#451A03")
                    strokeWidth = (px * 0.18f).coerceAtLeast(3f)
                    strokeJoin = Paint.Join.ROUND
                }
                val gold = Paint(fill).apply {
                    shader = LinearGradient(
                        baseX, y, baseX, y + th + padY,
                        intArrayOf(Color.parseColor("#FEF08A"), Color.parseColor("#F59E0B"), Color.parseColor("#B45309")),
                        null,
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawText(text, baseX, baseY, stroke)
                canvas.drawText(text, baseX, baseY, gold)
            }

            6 -> {
                // Anime Action Italic (double comic outline + slant)
                val outer = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.WHITE
                    strokeWidth = (px * 0.28f).coerceAtLeast(5f)
                    strokeJoin = Paint.Join.ROUND
                }
                val inner = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.BLACK
                    strokeWidth = (px * 0.15f).coerceAtLeast(3f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, outer)
                canvas.drawText(text, baseX, baseY, inner)
                canvas.drawText(text, baseX, baseY, fill)
            }

            7 -> {
                // Horror / Thriller Wide (red eerie glow + wide serif)
                val glow = Paint(fill).apply {
                    color = Color.parseColor("#EF4444")
                    maskFilter = BlurMaskFilter((px * 0.32f).coerceAtLeast(8f), BlurMaskFilter.Blur.NORMAL)
                }
                canvas.drawText(text, baseX, baseY, glow)
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.BLACK
                    strokeWidth = (px * 0.14f).coerceAtLeast(3f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, stroke)
                canvas.drawText(text, baseX, baseY, fill)
            }

            8 -> {
                // Cyber Tech Mono (terminal box + neon border)
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(225, 2, 6, 23) }
                val brd = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    color = Color.parseColor("#22D3EE")
                    strokeWidth = (3f * scale).coerceAtLeast(2f)
                }
                canvas.drawRect(box, bg)
                canvas.drawRect(box, brd)
                canvas.drawText(text, baseX, baseY, fill)
            }

            9 -> {
                // Sticker Pop (thick white sticker rim + black inner stroke)
                val sticker = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.WHITE
                    strokeWidth = (px * 0.34f).coerceAtLeast(6f)
                    strokeJoin = Paint.Join.ROUND
                }
                val inner = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.BLACK
                    strokeWidth = (px * 0.12f).coerceAtLeast(2f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, sticker)
                canvas.drawText(text, baseX, baseY, inner)
                canvas.drawText(text, baseX, baseY, fill)
            }

            10 -> {
                // Soft Glass Bar (semi-transparent frosted bar)
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 15, 23, 42) }
                val brd = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    color = Color.argb(140, 255, 255, 255)
                    strokeWidth = (2f * scale).coerceAtLeast(1.5f)
                }
                val r = 14f * scale
                canvas.drawRoundRect(box, r, r, bg)
                canvas.drawRoundRect(box, r, r, brd)
                canvas.drawText(text, baseX, baseY, fill)
            }

            else -> {
                // Clean Minimal Shadow
                val sh = Paint(fill).apply {
                    color = Color.argb(210, 0, 0, 0)
                    maskFilter = BlurMaskFilter((px * 0.14f).coerceAtLeast(4f), BlurMaskFilter.Blur.NORMAL)
                }
                canvas.drawText(text, baseX + 3f * scale, baseY + 3f * scale, sh)
                canvas.drawText(text, baseX, baseY, fill)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        videoBgBitmap?.let { bg ->
            val scale = minOf(w / bg.width.coerceAtLeast(1), h / bg.height.coerceAtLeast(1))
            val dw = bg.width * scale
            val dh = bg.height * scale
            val left = (w - dw) / 2f
            val top = (h - dh) / 2f
            canvas.drawBitmap(bg, null, RectF(left, top, left + dw, top + dh), bgPaint)
        }

        canvas.drawRect(2f, 2f, w - 2f, h - 2f, borderPaint)

        if (logoBitmap == null && overlayText.isBlank() && videoBgBitmap == null) {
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
            val scale = w / 720f
            val (bw, bh, _) = measureStyledBox(overlayText, scale)
            val tx = (textXFrac * w).coerceIn(0f, (w - bw).coerceAtLeast(0f))
            val ty = (textYFrac * h).coerceIn(0f, (h - bh).coerceAtLeast(0f))
            textRect.set(tx, ty, tx + bw, ty + bh)
            drawStyledText(canvas, overlayText, tx, ty, scale)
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

    /**
     * Exports styled Text as raw RGBA bytes (no PNG decoder needed in FFmpegKit!).
     * Returns Triple(filePath, width, height).
     */
    fun renderTextToRawRgba(cacheDir: File, videoWidth: Int): Triple<String, Int, Int>? {
        if (overlayText.isBlank()) return null
        val scale = (videoWidth.coerceAtLeast(720) / 720f)
        val (bw, bh, _) = measureStyledBox(overlayText, scale)
        val outW = ((bw.toInt() + 16).coerceAtLeast(16)) and -2
        val outH = ((bh.toInt() + 16).coerceAtLeast(16)) and -2

        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawStyledText(c, overlayText, 8f, 8f, scale)

        val buf = ByteBuffer.allocate(outW * outH * 4)
        bmp.copyPixelsToBuffer(buf)
        bmp.recycle()

        val out = File(cacheDir, "text_overlay_${System.currentTimeMillis()}.rgba")
        out.writeBytes(buf.array())
        return Triple(out.absolutePath, outW, outH)
    }
}
