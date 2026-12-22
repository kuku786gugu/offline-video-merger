package com.offline.videomerger

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

/**
 * Texture-Aware Magic Eraser Inpainting (v14):
 * - Modifies ONLY masked pixels (0% damage to unpainted pixels).
 * - Step 1: Inward ring-by-ring weighted boundary fill.
 * - Step 2: Adjustable Harmonic Laplace Diffusion (controlled by blendPercent 0..100).
 * - Step 3: Micro-Texture / Grain synthesis sampled from the surrounding clean ring so the erased
 *   region matches real surrounding photo texture instead of leaving a flat blurry smudge ("daag").
 */
object PhotoLogoRemover {

    fun removeMaskedPixels(
        src: Bitmap,
        maskBitmap: Bitmap,
        minX: Int,
        minY: Int,
        maxX: Int,
        maxY: Int,
        blendPercent: Int = 50
    ): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        out.setHasAlpha(true)
        val imgW = out.width
        val imgH = out.height

        val pad = 5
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

        // Collect clean boundary micro-texture (high-frequency grain) from pixels just outside mask
        val grainSamples = ArrayList<Float>(512)
        for (y in 1 until rh - 1) {
            val rowOff = y * rw
            for (x in 1 until rw - 1) {
                val idx = rowOff + x
                if (inMask[idx]) continue
                if (inMask[idx - 1] || inMask[idx + 1] || inMask[idx - rw] || inMask[idx + rw]) {
                    val luma = 0.299f * rArr[idx] + 0.587f * gArr[idx] + 0.114f * bArr[idx]
                    val avgNeighbors = (
                        (0.299f * rArr[idx - 1] + 0.587f * gArr[idx - 1] + 0.114f * bArr[idx - 1]) +
                            (0.299f * rArr[idx + 1] + 0.587f * gArr[idx + 1] + 0.114f * bArr[idx + 1]) +
                            (0.299f * rArr[idx - rw] + 0.587f * gArr[idx - rw] + 0.114f * bArr[idx - rw]) +
                            (0.299f * rArr[idx + rw] + 0.587f * gArr[idx + rw] + 0.114f * bArr[idx + rw])
                        ) * 0.25f
                    grainSamples.add((luma - avgNeighbors).coerceIn(-18f, 18f))
                }
            }
        }

        // Step 1: Inward ring-by-ring 8-neighbor weighted boundary fill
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

        // Step 2: Adjustable Harmonic Laplace Diffusion (14..64 iterations based on blendPercent)
        val clampedBlend = blendPercent.coerceIn(0, 100)
        val iters = 14 + (clampedBlend * 50) / 100
        for (iter in 0 until iters) {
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

        // Step 3: Subtle Micro-Texture Transfer (eliminates flat blurry 'daag' look!)
        val grainWeight = ((100 - clampedBlend * 0.55f) / 100f).coerceIn(0.25f, 0.85f)
        val hasGrain = grainSamples.size >= 8
        var hash = 1337
        for (i in 0 until rw * rh) {
            if (!inMask[i]) continue
            var delta = 0f
            if (hasGrain) {
                hash = (hash * 1103515245 + 12345) and 0x7FFFFFFF
                delta = grainSamples[hash % grainSamples.size] * grainWeight * 0.65f
            }
            pixels[i] = Color.argb(
                origAlpha[i].coerceAtLeast(255),
                (rArr[i] + delta).toInt().coerceIn(0, 255),
                (gArr[i] + delta).toInt().coerceIn(0, 255),
                (bArr[i] + delta).toInt().coerceIn(0, 255)
            )
        }

        out.setPixels(pixels, 0, rw, rx0, ry0, rw, rh)
        return out
    }
}
