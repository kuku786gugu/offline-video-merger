package com.offline.videomerger

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Precision Magic Eraser Inpainting for Photos (v9):
 * - Supports arbitrary finger-painted masks so ONLY painted pixels are modified (0% damage to rest of photo).
 * - Uses Inward Ring-by-Ring 8-Neighbor Weighted Boundary Fill followed by 36 iterations of
 *   Harmonic Laplace Diffusion strictly inside the painted mask.
 */
object PhotoLogoRemover {

    fun removeMaskedPixels(src: Bitmap, maskBitmap: Bitmap, minX: Int, minY: Int, maxX: Int, maxY: Int): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        out.setHasAlpha(true)
        val imgW = out.width
        val imgH = out.height

        val pad = 3
        val rx0 = (minX - pad).coerceAtLeast(0)
        val ry0 = (minY - pad).coerceAtLeast(0)
        val rx1 = (maxX + pad + 1).coerceAtMost(imgW)
        val ry1 = (maxY + pad + 1).coerceAtMost(imgH)
        val rw = rx1 - rx0
        val rh = ry1 - ry0
        if (rw <= 2 || rh <= 2) return out

        val pixels = IntArray(rw * rh)
        out.getPixels(pixels, 0, rw, rx0, ry0, rw, rh)

        val maskPixels = IntArray(rw * rh)
        maskBitmap.getPixels(maskPixels, 0, rw, rx0, ry0, rw, rh)

        val rArr = FloatArray(rw * rh)
        val gArr = FloatArray(rw * rh)
        val bArr = FloatArray(rw * rh)
        val origAlpha = IntArray(rw * rh)
        val inMask = BooleanArray(rw * rh)
        val known = BooleanArray(rw * rh)

        var maskedCount = 0
        for (i in 0 until rw * rh) {
            val c = pixels[i]
            origAlpha[i] = Color.alpha(c)
            rArr[i] = Color.red(c).toFloat()
            gArr[i] = Color.green(c).toFloat()
            bArr[i] = Color.blue(c).toFloat()
            val painted = Color.alpha(maskPixels[i]) > 30
            inMask[i] = painted
            known[i] = !painted
            if (painted) maskedCount++
        }

        if (maskedCount == 0) return out

        // Step 1: Inward ring-by-ring boundary fill strictly along the organic painted shape
        val maxRings = (rw + rh)
        for (ring in 0 until maxRings) {
            val newlyKnown = mutableListOf<Int>()
            for (y in 0 until rh) {
                val rowOff = y * rw
                for (x in 0 until rw) {
                    val idx = rowOff + x
                    if (known[idx]) continue
                    var sr = 0f; var sg = 0f; var sb = 0f; var cnt = 0f
                    for (dy in -1..1) {
                        val ny = y + dy
                        if (ny < 0 || ny >= rh) continue
                        val nRow = ny * rw
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val nx = x + dx
                            if (nx < 0 || nx >= rw) continue
                            val nIdx = nRow + nx
                            if (known[nIdx]) {
                                val w = if (dx == 0 || dy == 0) 2f else 1f
                                sr += rArr[nIdx] * w
                                sg += gArr[nIdx] * w
                                sb += bArr[nIdx] * w
                                cnt += w
                            }
                        }
                    }
                    if (cnt > 0f) {
                        rArr[idx] = sr / cnt
                        gArr[idx] = sg / cnt
                        bArr[idx] = sb / cnt
                        newlyKnown.add(idx)
                    }
                }
            }
            if (newlyKnown.isEmpty()) break
            for (idx in newlyKnown) known[idx] = true
        }

        // Step 2: 36 iterations of Gauss-Seidel Harmonic Laplace diffusion strictly on painted pixels
        for (iter in 0 until 36) {
            for (y in 1 until rh - 1) {
                val rowOff = y * rw
                for (x in 1 until rw - 1) {
                    val idx = rowOff + x
                    if (!inMask[idx]) continue
                    val up = idx - rw
                    val dn = idx + rw
                    val lt = idx - 1
                    val rt = idx + 1
                    rArr[idx] = (rArr[up] + rArr[dn] + rArr[lt] + rArr[rt]) * 0.25f
                    gArr[idx] = (gArr[up] + gArr[dn] + gArr[lt] + gArr[rt]) * 0.25f
                    bArr[idx] = (bArr[up] + bArr[dn] + bArr[lt] + bArr[rt]) * 0.25f
                }
            }
        }

        // Write back ONLY masked pixels — unpainted pixels remain 100% untouched!
        for (i in 0 until rw * rh) {
            if (!inMask[i]) continue
            pixels[i] = Color.argb(
                origAlpha[i].coerceAtLeast(255),
                rArr[i].toInt().coerceIn(0, 255),
                gArr[i].toInt().coerceIn(0, 255),
                bArr[i].toInt().coerceIn(0, 255)
            )
        }

        out.setPixels(pixels, 0, rw, rx0, ry0, rw, rh)
        return out
    }
}
