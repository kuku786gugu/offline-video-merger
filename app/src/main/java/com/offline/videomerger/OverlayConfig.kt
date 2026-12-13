package com.offline.videomerger

data class OverlayConfig(
    val videoItem: VideoItem,
    val logoRawPath: String?,
    val logoRawW: Int,
    val logoRawH: Int,
    val logoXFraction: Float,
    val logoYFraction: Float,
    val textRawPath: String?,
    val textRawW: Int,
    val textRawH: Int,
    val textXFraction: Float,
    val textYFraction: Float,
    val moveSpeedPxPerSec: Int
)
