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

/**
 * 100% Native Android MediaExtractor + MediaMuxer lossless MP4 merger.
 * Supports BOTH direct file paths AND MediaStore FileDescriptor so output
 * ALWAYS appears in public Gallery / Movies/MergedVideos even without All Files Access.
 */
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

                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = baseOffsetUs + relPts
                        @Suppress("DEPRECATION")
                        info.flags = extractor.sampleFlags

                        val targetTrack = if (trackIdx == inVideoTrack) outVideoTrack else outAudioTrack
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
