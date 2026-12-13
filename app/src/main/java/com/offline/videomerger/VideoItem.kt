package com.offline.videomerger

import android.net.Uri

data class VideoItem(
    val uriString: String,
    val realPath: String?,
    val name: String,
    val sizeBytes: Long,
    val durationSec: Double,
    val width: Int,
    val height: Int,
    val vCodec: String,
    val aCodec: String,
    val aRate: String,
    val hasAudio: Boolean
) {
    val uri: Uri get() = Uri.parse(uriString)
    val resolution: String get() = if (width > 0 && height > 0) "${width}x${height}" else "Unknown"
}
