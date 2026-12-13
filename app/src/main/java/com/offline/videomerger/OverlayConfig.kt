package com.offline.videomerger

data class OverlayConfig(
    val videoItem: VideoItem,
    val logoPngPath: String?,
    val logoXFraction: Float,
    val logoYFraction: Float,
    val logoWidthFraction: Float,
    val textPngPath: String?,
    val textXFraction: Float,
    val textYFraction: Float,
    val moveSpeedPxPerSec: Int
)
