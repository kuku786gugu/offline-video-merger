package com.offline.videomerger

import kotlin.math.roundToLong

object FormatUtils {
    fun formatSize(bytes: Long): String {
        var size = bytes.toDouble()
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var idx = 0
        while (size >= 1024.0 && idx < units.lastIndex) {
            size /= 1024.0
            idx++
        }
        return if (idx == 0) "${size.toLong()} B" else String.format("%.1f %s", size, units[idx])
    }

    fun formatDuration(seconds: Double): String {
        val total = seconds.roundToLong().coerceAtLeast(0L)
        val hrs = total / 3600
        val mins = (total % 3600) / 60
        val secs = total % 60
        return if (hrs > 0) {
            String.format("%dh %02dm %02ds", hrs, mins, secs)
        } else {
            String.format("%dm %02ds", mins, secs)
        }
    }

    fun sanitizeFileName(raw: String): String {
        var clean = raw.trim().replace(Regex("[^A-Za-z0-9._ -]+"), "_").trim('.', ' ')
        if (clean.isEmpty()) {
            clean = "Merged_${System.currentTimeMillis() / 1000}"
        }
        if (!clean.lowercase().endsWith(".mp4")) {
            clean += ".mp4"
        }
        return clean
    }
}
