package com.offline.videomerger

import java.util.Locale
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
        return if (idx == 0) "${size.toLong()} B" else String.format(Locale.US, "%.1f %s", size, units[idx])
    }

    fun formatDuration(seconds: Double): String {
        val total = seconds.roundToLong().coerceAtLeast(0L)
        val hrs = total / 3600
        val mins = (total % 3600) / 60
        val secs = total % 60
        return if (hrs > 0) {
            String.format(Locale.US, "%dh %02dm %02ds", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%dm %02ds", mins, secs)
        }
    }

    fun formatHms(seconds: Double): String {
        val total = seconds.roundToLong().coerceAtLeast(0L)
        val hrs = total / 3600
        val mins = (total % 3600) / 60
        val secs = total % 60
        return String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
    }

    fun parseHmsToSeconds(raw: String): Double? {
        val parts = raw.trim().split(":")
        return when (parts.size) {
            3 -> {
                val h = parts[0].toLongOrNull() ?: return null
                val m = parts[1].toLongOrNull() ?: return null
                val s = parts[2].toDoubleOrNull() ?: return null
                if (h < 0 || m < 0 || s < 0) return null
                h * 3600.0 + m * 60.0 + s
            }
            2 -> {
                val m = parts[0].toLongOrNull() ?: return null
                val s = parts[1].toDoubleOrNull() ?: return null
                if (m < 0 || s < 0) return null
                m * 60.0 + s
            }
            1 -> parts[0].toDoubleOrNull()?.takeIf { it >= 0.0 }
            else -> null
        }
    }

    fun sanitizeFileName(raw: String, ext: String = ".mp4"): String {
        var clean = raw.trim().replace(Regex("[^A-Za-z0-9._ -]+"), "_").trim('.', ' ')
        if (clean.isEmpty()) {
            clean = "Media_${System.currentTimeMillis() / 1000}"
        }
        if (!clean.lowercase().endsWith(ext.lowercase())) {
            clean += ext
        }
        return clean
    }
}
