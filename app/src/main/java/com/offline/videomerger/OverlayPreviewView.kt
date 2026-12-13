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
import kotlin.math.abs

class OverlayPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    private val fontCache = mutableMapOf<String, Typeface>()

    private fun loadAssetFont(assetName: String, fallbackAsset: String?, fallbackTf: Typeface): Typeface {
        fontCache[assetName]?.let { return it }
        val loaded = try {
            Typeface.createFromAsset(context.assets, "fonts/$assetName")
        } catch (_: Exception) {
            if (fallbackAsset != null) {
                try {
                    Typeface.createFromAsset(context.assets, "fonts/$fallbackAsset")
                } catch (_: Exception) {
                    fallbackTf
                }
            } else {
                fallbackTf
            }
        }
        fontCache[assetName] = loaded
        return loaded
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
        logoBitmap = if (removeLogoBg) stripOuterBackground(srcBmp) else srcBmp
        invalidate()
    }

    /**
     * 4-Corner Edge BFS Flood-Fill Background Remover with out.setHasAlpha(true)!
     * Removes solid/near-solid outer background (black, white, or colored) cleanly
     * while preserving dark hair / eyes / details inside the character or logo!
     */
    private fun stripOuterBackground(src: Bitmap): Bitmap {
        // Scale down very large logos (>1024px) for fast crisp processing
        val workSrc = if (src.width > 1024 || src.height > 1024) {
            val scale = 1024f / maxOf(src.width, src.height).toFloat()
            Bitmap.createScaledBitmap(
                src,
                (src.width * scale).toInt().coerceAtLeast(1),
                (src.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            src
        }

        val w = workSrc.width
        val h = workSrc.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setHasAlpha(true)

        val pixels = IntArray(w * h)
        workSrc.getPixels(pixels, 0, w, 0, 0, w, h)
        if (workSrc !== src) workSrc.recycle()

        // Sample average color of the 4 corners
        val c1 = pixels[0]
        val c2 = pixels[w - 1]
        val c3 = pixels[(h - 1) * w]
        val c4 = pixels[h * w - 1]
        val bgR = (Color.red(c1) + Color.red(c2) + Color.red(c3) + Color.red(c4)) / 4
        val bgG = (Color.green(c1) + Color.green(c2) + Color.green(c3) + Color.green(c4)) / 4
        val bgB = (Color.blue(c1) + Color.blue(c2) + Color.blue(c3) + Color.blue(c4)) / 4

        val visited = BooleanArray(w * h)
        val isBg = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var head = 0
        var tail = 0
        val tol = 58

        fun matchesBg(idx: Int): Boolean {
            val c = pixels[idx]
            if (Color.alpha(c) < 20) return true
            val dist = (abs(Color.red(c) - bgR) + abs(Color.green(c) - bgG) + abs(Color.blue(c) - bgB)) / 3
            return dist <= tol
        }

        fun enqueueIfBg(x: Int, y: Int) {
            val idx = y * w + x
            if (!visited[idx] && matchesBg(idx)) {
                visited[idx] = true
                isBg[idx] = true
                queue[tail++] = idx
            }
        }

        // Seed all 4 outer edges
        for (x in 0 until w) {
            enqueueIfBg(x, 0)
            enqueueIfBg(x, h - 1)
        }
        for (y in 0 until h) {
            enqueueIfBg(0, y)
            enqueueIfBg(w - 1, y)
        }

        // BFS flood-fill inward from edges
        while (head < tail) {
            val idx = queue[head++]
            val x = idx % w
            val y = idx / w
            if (x > 0) enqueueIfBg(x - 1, y)
            if (x + 1 < w) enqueueIfBg(x + 1, y)
            if (y > 0) enqueueIfBg(x, y - 1)
            if (y + 1 < h) enqueueIfBg(x, y + 1)
        }

        // Clear background pixels + soft 1px anti-alias feather on boundary
        for (i in pixels.indices) {
            if (isBg[i]) {
                pixels[i] = Color.TRANSPARENT
            }
        }

        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val idx = y * w + x
                if (isBg[idx]) continue
                if (isBg[idx - 1] || isBg[idx + 1] || isBg[idx - w] || isBg[idx + w]) {
                    val c = pixels[idx]
                    val dist = (abs(Color.red(c) - bgR) + abs(Color.green(c) - bgG) + abs(Color.blue(c) - bgB)) / 3
                    if (dist < tol + 35) {
                        val a = ((dist - tol + 10) * Color.alpha(c) / 45).coerceIn(0, 255)
                        pixels[idx] = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
                    }
                }
            }
        }

        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    fun renderLogoToRawRgba(cacheDir: File, targetVideoWidth: Int): Triple<String, Int, Int>? {
        val bmp = logoBitmap ?: return null
        val vw = targetVideoWidth.coerceAtLeast(720)
        val outW = ((vw * logoWidthFrac).toInt().coerceAtLeast(32)) and -2
        val rawH = (outW * (bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat())).toInt().coerceAtLeast(16)
        val outH = (rawH and -2).coerceAtLeast(16)

        val outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        outBmp.setHasAlpha(true)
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
    private var draggingTarget: Int = 0
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private fun resolveTypeface(): Typeface {
        return when (fontStyleIndex) {
            0 -> loadAssetFont("signature.ttf", "fallback_script.otf", Typeface.create(Typeface.SERIF, Typeface.ITALIC))
            1 -> loadAssetFont("handwriting.ttf", "fallback_script.otf", Typeface.create(Typeface.SERIF, Typeface.ITALIC))
            2 -> loadAssetFont("brush.ttf", "fallback_script.otf", Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC))
            3 -> loadAssetFont("cursive.ttf", "fallback_script.otf", Typeface.create(Typeface.SERIF, Typeface.ITALIC))
            4 -> loadAssetFont("marker.ttf", "fallback_bold.otf", Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
            5, 6, 7 -> loadAssetFont("subtitle.ttf", "fallback_bold.otf", Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
            8 -> loadAssetFont("youtube.ttf", "fallback_bold.otf", Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
            9 -> loadAssetFont("anime.ttf", "fallback_bold.otf", Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC))
            10 -> loadAssetFont("royal.ttf", "fallback_bold.otf", Typeface.create(Typeface.SERIF, Typeface.BOLD))
            11 -> loadAssetFont("scifi.ttf", "fallback_bold.otf", Typeface.create(Typeface.MONOSPACE, Typeface.BOLD))
            else -> loadAssetFont("subtitle.ttf", "fallback_bold.otf", Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
        }
    }

    private fun makeBaseFillPaint(scale: Float): Paint {
        val sizeBoost = when (fontStyleIndex) {
            0, 1, 3 -> 1.25f
            8 -> 1.18f
            else -> 1.0f
        }
        val px = textSizeSp * scale * sizeBoost
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = resolveTypeface()
            textSize = px
            color = textColor
            style = Paint.Style.FILL
            if (fontStyleIndex == 10) letterSpacing = 0.08f
            if (fontStyleIndex == 11) letterSpacing = 0.06f
        }
    }

    private fun measureStyledBox(text: String, scale: Float): Triple<Float, Float, Float> {
        val fill = makeBaseFillPaint(scale)
        val tw = fill.measureText(text).coerceAtLeast(10f)
        val fm = fill.fontMetrics
        val th = (fm.descent - fm.ascent).coerceAtLeast(10f)
        val padX = if (fontStyleIndex == 6) 24f * scale else 16f * scale
        val padY = 12f * scale
        return Triple(tw + padX * 2f, th + padY * 2f, padX)
    }

    private fun drawStyledText(canvas: Canvas, text: String, x: Float, y: Float, scale: Float) {
        val fill = makeBaseFillPaint(scale)
        val px = fill.textSize
        val fm = fill.fontMetrics
        val tw = fill.measureText(text)
        val th = fm.descent - fm.ascent

        val padX = if (fontStyleIndex == 6) 24f * scale else 16f * scale
        val padY = 12f * scale

        val box = RectF(x, y, x + tw + padX * 2f, y + th + padY * 2f)
        val baseX = x + padX
        val baseY = y + padY - fm.ascent

        when (fontStyleIndex) {
            0, 2, 3 -> {
                val sh = Paint(fill).apply {
                    color = Color.argb(210, 0, 0, 0)
                    maskFilter = BlurMaskFilter((px * 0.14f).coerceAtLeast(4f), BlurMaskFilter.Blur.NORMAL)
                }
                canvas.drawText(text, baseX + 2.5f * scale, baseY + 3f * scale, sh)
                val thinStroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.argb(170, 0, 0, 0)
                    strokeWidth = (px * 0.06f).coerceAtLeast(1.8f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, thinStroke)
                canvas.drawText(text, baseX, baseY, fill)
            }

            1, 4 -> {
                val sh = Paint(fill).apply { color = Color.argb(150, 0, 0, 0) }
                canvas.drawText(text, baseX + 2.5f * scale, baseY + 2.5f * scale, sh)
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.BLACK
                    strokeWidth = (px * 0.11f).coerceAtLeast(2.5f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, stroke)
                canvas.drawText(text, baseX, baseY, fill)
            }

            5 -> {
                val sh = Paint(fill).apply {
                    color = Color.argb(180, 0, 0, 0)
                    maskFilter = BlurMaskFilter((px * 0.12f).coerceAtLeast(3f), BlurMaskFilter.Blur.NORMAL)
                }
                canvas.drawText(text, baseX + 2f * scale, baseY + 3f * scale, sh)
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.BLACK
                    strokeWidth = (px * 0.15f).coerceAtLeast(3f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, stroke)
                canvas.drawText(text, baseX, baseY, fill)
            }

            6 -> {
                val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(190, 8, 12, 22) }
                val r = 10f * scale
                canvas.drawRoundRect(box, r, r, bg)
                canvas.drawText(text, baseX, baseY, fill)
            }

            7 -> {
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.parseColor("#111827")
                    strokeWidth = (px * 0.18f).coerceAtLeast(3.5f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, stroke)
                canvas.drawText(text, baseX, baseY, fill)
            }

            8, 9 -> {
                val sh = Paint(fill).apply { color = Color.argb(210, 0, 0, 0) }
                canvas.drawText(text, baseX + 4f * scale, baseY + 4f * scale, sh)
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.BLACK
                    strokeWidth = (px * 0.17f).coerceAtLeast(3.5f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, stroke)
                canvas.drawText(text, baseX, baseY, fill)
            }

            10 -> {
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = Color.parseColor("#3B1406")
                    strokeWidth = (px * 0.15f).coerceAtLeast(3f)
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

            else -> {
                val glow = Paint(fill).apply {
                    color = textColor
                    maskFilter = BlurMaskFilter((px * 0.30f).coerceAtLeast(7f), BlurMaskFilter.Blur.NORMAL)
                }
                canvas.drawText(text, baseX, baseY, glow)
                val stroke = Paint(fill).apply {
                    style = Paint.Style.STROKE
                    color = textColor
                    strokeWidth = (px * 0.09f).coerceAtLeast(2f)
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(text, baseX, baseY, stroke)
                val core = Paint(fill).apply { color = Color.WHITE }
                canvas.drawText(text, baseX, baseY, core)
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

    fun renderTextToRawRgba(cacheDir: File, videoWidth: Int): Triple<String, Int, Int>? {
        if (overlayText.isBlank()) return null
        val scale = (videoWidth.coerceAtLeast(720) / 720f)
        val (bw, bh, _) = measureStyledBox(overlayText, scale)
        val outW = ((bw.toInt() + 16).coerceAtLeast(16)) and -2
        val outH = ((bh.toInt() + 16).coerceAtLeast(16)) and -2

        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        bmp.setHasAlpha(true)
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
