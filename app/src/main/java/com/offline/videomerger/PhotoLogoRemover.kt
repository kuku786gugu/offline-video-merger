package com.offline.videomerger

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs

/**
 * Fast, 100% offline 2D Logo / Watermark remover for Photos & preview frame auto-detection.
 * Uses smart edge-distance-weighted bilinear interpolation from clean surrounding pixels
 * + soft edge feathering so the logo disappears cleanly without distorting the image.
 */
object PhotoLogoRemover {

    /**
     * Auto-detects the tight bounding box of a high-contrast watermark/logo inside the user's dragged region
     * (e.g. Google Gemini star in corner) by comparing against the box's outer border median color.
     */
    fun refineLogoRect(src: Bitmap, userRect: Rect): Rect {
        val w = src.width
        val h = src.height
        val x0 = userRect.left.coerceIn(0, w - 2)
        val y0 = userRect.top.coerceIn(0, h - 2)
        val x1 = userRect.right.coerceIn(x0 + 2, w)
        val y1 = userRect.bottom.coerceIn(y0 + 2, h)

        val borderR = mutableListOf<Int>()
        val borderG = mutableListOf<Int>()
        val borderB = mutableListOf<Int>()

        for (x in x0 until x1) {
            val topC = src.getPixel(x, (y0 - 2).coerceAtLeast(0))
            val botC = src.getPixel(x, (y1 + 1).coerceAtMost(h - 1))
            borderR.add(Color.red(topC)); borderG.add(Color.green(topC)); borderB.add(Color.blue(topC))
            borderR.add(Color.red(botC)); borderG.add(Color.green(botC)); borderB.add(Color.blue(botC))
        }
        if (borderR.isEmpty()) return Rect(x0, y0, x1, y1)
        borderR.sort(); borderG.sort(); borderB.sort()
        val medR = borderR[borderR.size / 2]
        val medG = borderG[borderG.size / 2]
        val medB = borderB[borderB.size / 2]

        var minX = x1
        var minY = y1
        var maxX = x0
        var maxY = y0
        var found = 0

        for (y in y0 until y1) {
            for (x in x0 until x1) {
                val c = src.getPixel(x, y)
                val diff = (abs(Color.red(c) - medR) + abs(Color.green(c) - medG) + abs(Color.blue(c) - medB)) / 3
                if (diff > 28) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    found++
                }
            }
        }

        val boxArea = (x1 - x0) * (y1 - y0)
        if (found < 12 || found > boxArea * 0.90) {
            return Rect(x0, y0, x1, y1)
        }
        val pad = ((x1 - x0) * 0.08f).toInt().coerceIn(4, 14)
        return Rect(
            (minX - pad).coerceIn(0, w - 2),
            (minY - pad).coerceIn(0, h - 2),
            (maxX + pad).coerceIn(2, w),
            (maxY + pad).coerceIn(2, h)
        )
    }

    fun removeLogoFromBitmap(src: Bitmap, xFrac: Float, yFrac: Float, wFrac: Float, hFrac: Float, autoDetect: Boolean): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val imgW = out.width
        val imgH = out.height

        val rawRect = Rect(
            (xFrac * imgW).toInt().coerceIn(0, imgW - 4),
            (yFrac * imgH).toInt().coerceIn(0, imgH - 4),
            ((xFrac + wFrac) * imgW).toInt().coerceIn(4, imgW),
            ((yFrac + hFrac) * imgH).toInt().coerceIn(4, imgH)
        )
        val r = if (autoDetect) refineLogoRect(out, rawRect) else rawRect

        val bx = r.left.coerceIn(1, imgW - 3)
        val by = r.top.coerceIn(1, imgH - 3)
        val bw = (r.width()).coerceIn(2, imgW - bx - 1)
        val bh = (r.height()).coerceIn(2, imgH - by - 1)

        val hasTop = by >= 3
        val hasBot = by + bh + 3 < imgH
        val hasLeft = bx >= 3
        val hasRight = bx + bw + 3 < imgW

        // 2D inverse-distance-weighted boundary interpolation (clean delogo math)
        for (dy in 0 until bh) {
            val y = by + dy
            val vFrac = (dy + 0.5f) / bh.toFloat()
            val wTop = if (hasTop) 1f / (vFrac + 0.05f) else 0f
            val wBot = if (hasBot) 1f / (1f - vFrac + 0.05f) else 0f

            for (dx in 0 until bw) {
                val x = bx + dx
                val hFrac = (dx + 0.5f) / bw.toFloat()
                val wLeft = if (hasLeft) 1f / (hFrac + 0.05f) else 0f
                val wRight = if (hasRight) 1f / (1f - hFrac + 0.05f) else 0f

                var sumR = 0f
                var sumG = 0f
                var sumB = 0f
                var sumW = 0f

                if (hasTop) {
                    val c = src.getPixel(x, (by - 2).coerceAtLeast(0))
                    sumR += Color.red(c) * wTop; sumG += Color.green(c) * wTop; sumB += Color.blue(c) * wTop; sumW += wTop
                }
                if (hasBot) {
                    val c = src.getPixel(x, (by + bh + 1).coerceAtMost(imgH - 1))
                    sumR += Color.red(c) * wBot; sumG += Color.green(c) * wBot; sumB += Color.blue(c) * wBot; sumW += wBot
                }
                if (hasLeft) {
                    val c = src.getPixel((bx - 2).coerceAtLeast(0), y)
                    sumR += Color.red(c) * wLeft; sumG += Color.green(c) * wLeft; sumB += Color.blue(c) * wLeft; sumW += wLeft
                }
                if (hasRight) {
                    val c = src.getPixel((bx + bw + 1).coerceAtMost(imgW - 1), y)
                    sumR += Color.red(c) * wRight; sumG += Color.green(c) * wRight; sumB += Color.blue(c) * wRight; sumW += wRight
                }

                if (sumW > 0f) {
                    val nr = (sumR / sumW).toInt().coerceIn(0, 255)
                    val ng = (sumG / sumW).toInt().coerceIn(0, 255)
                    val nb = (sumB / sumW).toInt().coerceIn(0, 255)
                    out.setPixel(x, y, Color.argb(255, nr, ng, nb))
                }
            }
        }

        // Light 3x3 smoothing pass inside the patch + 2px border for seamless blend
        val copy = out.copy(Bitmap.Config.ARGB_8888, false)
        val sx0 = (bx - 2).coerceAtLeast(1)
        val sy0 = (by - 2).coerceAtLeast(1)
        val sx1 = (bx + bw + 2).coerceAtMost(imgW - 2)
        val sy1 = (by + bh + 2).coerceAtMost(imgH - 2)
        for (y in sy0..sy1) {
            for (x in sx0..sx1) {
                var rr = 0; var gg = 0; var bb = 0
                for (ky in -1..1) {
                    for (kx in -1..1) {
                        val c = copy.getPixel(x + kx, y + ky)
                        rr += Color.red(c); gg += Color.green(c); bb += Color.blue(c)
                    }
                }
                out.setPixel(x, y, Color.argb(255, rr / 9, gg / 9, bb / 9))
            }
        }
        copy.recycle()
        return out
    }
}
