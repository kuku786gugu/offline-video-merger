package com.offline.videomerger

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.min

/**
 * Inward Ring-by-Ring Harmonic Diffusion Inpainting for Photos (ZERO horizontal/vertical streaks!).
 * Progressively fills from the outer boundary inward 1 pixel ring at a time, then runs
 * 24 fast Gauss-Seidel Laplace diffusion iterations so colors blend naturally without smears.
 */
object PhotoLogoRemover {

    fun removeLogoFromBitmap(src: Bitmap, xFrac: Float, yFrac: Float, wFrac: Float, hFrac: Float): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        out.setHasAlpha(true)
        val imgW = out.width
        val imgH = out.height

        val bx = (xFrac * imgW).toInt().coerceIn(2, imgW - 4)
        val by = (yFrac * imgH).toInt().coerceIn(2, imgH - 4)
        val bw = (wFrac * imgW).toInt().coerceIn(4, imgW - bx - 2)
        val bh = (hFrac * imgH).toInt().coerceIn(4, imgH - by - 2)

        // Work on a small padded sub-array around the box for blazing speed
        val pad = 2
        val rx0 = (bx - pad).coerceAtLeast(0)
        val ry0 = (by - pad).coerceAtLeast(0)
        val rx1 = (bx + bw + pad).coerceAtMost(imgW)
        val ry1 = (by + bh + pad).coerceAtMost(imgH)
        val rw = rx1 - rx0
        val rh = ry1 - ry0

        val pixels = IntArray(rw * rh)
        out.getPixels(pixels, 0, rw, rx0, ry0, rw, rh)

        val rArr = FloatArray(rw * rh)
        val gArr = FloatArray(rw * rh)
        val bArr = FloatArray(rw * rh)
        val known = BooleanArray(rw * rh)

        val lx0 = bx - rx0
        val ly0 = by - ry0
        val lx1 = lx0 + bw
        val ly1 = ly0 + bh

        for (y in 0 until rh) {
            for (x in 0 until rw) {
                val idx = y * rw + x
                val c = pixels[idx]
                rArr[idx] = Color.red(c).toFloat()
                gArr[idx] = Color.green(c).toFloat()
                bArr[idx] = Color.blue(c).toFloat()
                known[idx] = !(x in lx0 until lx1 && y in ly0 until ly1)
            }
        }

        // Step 1: Inward ring-by-ring initialization from known neighbors (eliminates streaks!)
        val maxRings = min(bw, bh) / 2 + 2
        for (ring in 0 until maxRings) {
            val newlyKnown = mutableListOf<Int>()
            for (y in ly0 until ly1) {
                for (x in lx0 until lx1) {
                    val idx = y * rw + x
                    if (known[idx]) continue
                    var sr = 0f; var sg = 0f; var sb = 0f; var cnt = 0f
                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val nx = x + dx
                            val ny = y + dy
                            if (nx in 0 until rw && ny in 0 until rh) {
                                val nIdx = ny * rw + nx
                                if (known[nIdx]) {
                                    val w = if (dx == 0 || dy == 0) 2f else 1f
                                    sr += rArr[nIdx] * w
                                    sg += gArr[nIdx] * w
                                    sb += bArr[nIdx] * w
                                    cnt += w
                                }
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

        // Step 2: 28 iterations of harmonic Laplace diffusion (smooth seamless surface!)
        for (iter in 0 until 28) {
            for (y in ly0 until ly1) {
                for (x in lx0 until lx1) {
                    val idx = y * rw + x
                    val up = (y - 1).coerceAtLeast(0) * rw + x
                    val dn = (y + 1).coerceAtMost(rh - 1) * rw + x
                    val lt = y * rw + (x - 1).coerceAtLeast(0)
                    val rt = y * rw + (x + 1).coerceAtMost(rw - 1)
                    rArr[idx] = (rArr[up] + rArr[dn] + rArr[lt] + rArr[rt]) * 0.25f
                    gArr[idx] = (gArr[up] + gArr[dn] + gArr[lt] + gArr[rt]) * 0.25f
                    bArr[idx] = (bArr[up] + bArr[dn] + bArr[lt] + bArr[rt]) * 0.25f
                }
            }
        }

        for (y in ly0 until ly1) {
            for (x in lx0 until lx1) {
                val idx = y * rw + x
                pixels[idx] = Color.argb(
                    255,
                    rArr[idx].toInt().coerceIn(0, 255),
                    gArr[idx].toInt().coerceIn(0, 255),
                    bArr[idx].toInt().coerceIn(0, 255)
                )
            }
        }
        out.setPixels(pixels, 0, rw, rx0, ry0, rw, rh)
        return out
    }
}
