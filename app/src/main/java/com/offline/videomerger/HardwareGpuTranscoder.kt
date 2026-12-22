@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.offline.videomerger

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

/**
 * Samsung Hardware GPU Video Transcoder powered by AndroidX Media3 Transformer.
 * Converts mismatched short clips to target WxH H.264/AAC in 2-3 seconds using hardware MediaCodec!
 */
object HardwareGpuTranscoder {

    fun transcodeToMatch(
        context: Context,
        inputUri: Uri,
        targetW: Int,
        targetH: Int,
        outputFile: File,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit
    ) {
        if (outputFile.exists()) outputFile.delete()

        val mainHandler = Handler(Looper.getMainLooper())
        val latch = CountDownLatch(1)
        val errRef = AtomicReference<Throwable?>(null)
        val transformerRef = AtomicReference<Transformer?>(null)

        mainHandler.post {
            try {
                val presentation = Presentation.createForWidthAndHeight(
                    targetW,
                    targetH,
                    Presentation.LAYOUT_SCALE_TO_FIT
                )
                val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(inputUri))
                    .setEffects(Effects(emptyList(), listOf(presentation)))
                    .build()

                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            onProgress(100)
                            latch.countDown()
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            errRef.set(exportException)
                            latch.countDown()
                        }
                    })
                    .build()

                transformerRef.set(transformer)
                transformer.start(editedItem, outputFile.absolutePath)

                val holder = ProgressHolder()
                val poller = object : Runnable {
                    override fun run() {
                        if (latch.count == 0L) return
                        if (isCancelled()) {
                            try { transformer.cancel() } catch (_: Exception) {}
                            errRef.set(InterruptedException("Cancelled"))
                            latch.countDown()
                            return
                        }
                        val state = transformer.getProgress(holder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress(holder.progress.coerceIn(0, 99))
                        }
                        mainHandler.postDelayed(this, 250L)
                    }
                }
                mainHandler.postDelayed(poller, 250L)
            } catch (t: Throwable) {
                errRef.set(t)
                latch.countDown()
            }
        }

        latch.await()
        val err = errRef.get()
        if (err != null) {
            outputFile.delete()
            throw err
        }
        if (!outputFile.exists() || outputFile.length() < 1024L) {
            throw IllegalStateException("GPU output empty")
        }
    }
}
