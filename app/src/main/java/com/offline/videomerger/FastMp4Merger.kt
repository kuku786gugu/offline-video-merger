package com.offline.videomerger

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer

object FastMp4Merger {

    fun merge(
        context: Context,
        items: List<VideoItem>,
        outputPath: String?,
        outputFd: FileDescriptor?,
        isCancelled: () -> Boolean,
        onProgress: (Int, Long, Long) -> Unit
    ) {
        val totalDurationUs = (items.sumOf { it.durationSec.coerceAtLeast(0.0) } * 1_000_000.0).toLong()

        // PRE-FLIGHT CHECK: Verify ALL clips have matching video MIME & resolution BEFORE starting muxer
        // so Samsung MPEG4Writer NEVER crashes natively at 99-100%!
        var refVideoMime: String? = null
        var refWidth = -1
        var refHeight = -1
        var refAudioMime: String? = null
        var refAudioRate = -1

        for ((clipIdx, item) in items.withIndex()) {
            val checkExt = openExtractor(context, item)
            try {
                var vMime: String? = null
                var vW = -1
                var vH = -1
                var aMime: String? = null
                var aRate = -1
                for (i in 0 until checkExt.trackCount) {
                    val fmt = checkExt.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") && vMime == null) {
                        vMime = mime
                        vW = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else -1
                        vH = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else -1
                    } else if (mime.startsWith("audio/") && aMime == null) {
                        aMime = mime
                        aRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else -1
                    }
                }
                if (clipIdx == 0) {
                    refVideoMime = vMime
                    refWidth = vW
                    refHeight = vH
                    refAudioMime = aMime
                    refAudioRate = aRate
                } else {
                    if (vMime != refVideoMime || vW != refWidth || vH != refHeight) {
                        throw IllegalStateException("Video ${clipIdx + 1} ka size/codec alag hai (${vW}x${vH} vs ${refWidth}x${refHeight})")
                    }
                    if (aMime != refAudioMime || (aRate != -1 && refAudioRate != -1 && aRate != refAudioRate)) {
                        throw IllegalStateException("Video ${clipIdx + 1} ka audio alag hai (${aRate}Hz vs ${refAudioRate}Hz)")
                    }
                }
            } finally {
                checkExt.release()
            }
        }

        val muxer = when {
            outputFd != null -> MediaMuxer(outputFd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            outputPath != null -> MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            else -> throw IllegalArgumentException("Output destination missing.")
        }

        var outVideoTrack = -1
        var outAudioTrack = -1
        var muxerStarted = false

        try {
            val firstExtractor = openExtractor(context, items[0])
            try {
                for (i in 0 until firstExtractor.trackCount) {
                    val fmt = firstExtractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") && outVideoTrack == -1) {
                        outVideoTrack = muxer.addTrack(fmt)
                    } else if (mime.startsWith("audio/") && outAudioTrack == -1) {
                        outAudioTrack = muxer.addTrack(fmt)
                    }
                }
            } finally {
                firstExtractor.release()
            }

            if (outVideoTrack == -1 && outAudioTrack == -1) {
                throw IllegalStateException("Video/Audio track nahi mila.")
            }

            try {
                val retriever = MediaMetadataRetriever()
                val rp = items[0].realPath
                if (rp != null && File(rp).canRead()) {
                    retriever.setDataSource(rp)
                } else {
                    retriever.setDataSource(context, items[0].uri)
                }
                val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (rot in listOf(0, 90, 180, 270)) {
                    muxer.setOrientationHint(rot)
                }
                retriever.release()
            } catch (_: Exception) {
            }

            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var baseOffsetUs = 0L
            var lastVideoPtsUs = -1L
            var lastAudioPtsUs = -1L
            var lastProgressMs = 0L

            for (item in items) {
                if (isCancelled()) throw InterruptedException("Cancelled")

                val extractor = openExtractor(context, item)
                var inVideoTrack = -1
                var inAudioTrack = -1
                try {
                    for (i in 0 until extractor.trackCount) {
                        val fmt = extractor.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                        if (mime.startsWith("video/") && inVideoTrack == -1 && outVideoTrack != -1) {
                            inVideoTrack = i
                        } else if (mime.startsWith("audio/") && inAudioTrack == -1 && outAudioTrack != -1) {
                            inAudioTrack = i
                        }
                    }

                    if (inVideoTrack != -1) extractor.selectTrack(inVideoTrack)
                    if (inAudioTrack != -1) extractor.selectTrack(inAudioTrack)

                    var firstSampleUs = -1L
                    var maxClipPtsUs = 0L

                    while (true) {
                        if (isCancelled()) throw InterruptedException("Cancelled")
                        val trackIdx = extractor.sampleTrackIndex
                        if (trackIdx < 0) break

                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) break

                        val rawPts = extractor.sampleTime.coerceAtLeast(0L)
                        if (firstSampleUs < 0L) firstSampleUs = rawPts
                        val relPts = (rawPts - firstSampleUs).coerceAtLeast(0L)
                        if (relPts > maxClipPtsUs) maxClipPtsUs = relPts

                        var finalPts = baseOffsetUs + relPts
                        val targetTrack = if (trackIdx == inVideoTrack) outVideoTrack else outAudioTrack
                        if (targetTrack == outVideoTrack) {
                            if (finalPts <= lastVideoPtsUs) finalPts = lastVideoPtsUs + 1_000L
                            lastVideoPtsUs = finalPts
                        } else if (targetTrack == outAudioTrack) {
                            if (finalPts <= lastAudioPtsUs) finalPts = lastAudioPtsUs + 1_000L
                            lastAudioPtsUs = finalPts
                        }

                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = finalPts
                        @Suppress("DEPRECATION")
                        info.flags = extractor.sampleFlags

                        if (targetTrack != -1) {
                            muxer.writeSampleData(targetTrack, buffer, info)
                        }

                        val now = System.currentTimeMillis()
                        if (now - lastProgressMs >= 700L && totalDurationUs > 0L) {
                            lastProgressMs = now
                            val curUs = baseOffsetUs + relPts
                            val pct = ((curUs * 100L) / totalDurationUs).toInt().coerceIn(0, 99)
                            onProgress(pct, curUs / 1000L, totalDurationUs / 1000L)
                        }

                        extractor.advance()
                    }

                    val clipDurUs = maxOf(maxClipPtsUs + 33_333L, (item.durationSec * 1_000_000.0).toLong())
                    baseOffsetUs += clipDurUs
                } finally {
                    extractor.release()
                }
            }
        } finally {
            try {
                if (muxerStarted) muxer.stop()
            } catch (_: Exception) {
            }
            try {
                muxer.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun openExtractor(context: Context, item: VideoItem): MediaExtractor {
        val extractor = MediaExtractor()
        val rp = item.realPath ?: PathResolver.resolveRealPath(context, item.uri)
        if (rp != null && File(rp).canRead()) {
            extractor.setDataSource(rp)
        } else {
            extractor.setDataSource(context, item.uri, null)
        }
        return extractor
    }
}
