package com.offline.videomerger

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import java.io.File

/**
 * Hardware-accelerated TextureView + MediaPlayer wrapper.
 * Fixes Samsung One UI SurfaceView/VideoView black-screen visibility bug completely!
 */
class InlineVideoPlayer(
    private val context: Context,
    private val textureView: TextureView,
    private val onPreparedCb: () -> Unit,
    private val onErrorCb: () -> Unit
) : TextureView.SurfaceTextureListener {

    private var mediaPlayer: MediaPlayer? = null
    private var surface: Surface? = null
    private var pendingUri: Uri? = null
    private var pendingPath: String? = null
    private var videoW = 0
    private var videoH = 0

    init {
        textureView.surfaceTextureListener = this
    }

    fun play(uri: Uri?, filePath: String?) {
        pendingUri = uri
        pendingPath = filePath
        if (textureView.isAvailable && textureView.surfaceTexture != null) {
            if (surface == null) {
                surface = Surface(textureView.surfaceTexture)
            }
            startMediaPlayer()
        }
    }

    private fun startMediaPlayer() {
        releasePlayerOnly()
        val s = surface ?: return
        val mp = MediaPlayer()
        mediaPlayer = mp
        try {
            val rp = pendingPath
            if (rp != null && File(rp).canRead()) {
                mp.setDataSource(rp)
            } else if (pendingUri != null) {
                mp.setDataSource(context, pendingUri!!)
            } else {
                onErrorCb()
                return
            }
            mp.setSurface(s)
            mp.setOnVideoSizeChangedListener { _, w, h ->
                videoW = w
                videoH = h
                applyAspectTransform(textureView.width, textureView.height)
            }
            mp.setOnPreparedListener { player ->
                videoW = player.videoWidth
                videoH = player.videoHeight
                applyAspectTransform(textureView.width, textureView.height)
                player.start()
                onPreparedCb()
            }
            mp.setOnErrorListener { _, _, _ ->
                onErrorCb()
                true
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            onErrorCb()
        }
    }

    private fun applyAspectTransform(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return
        val viewRatio = viewW.toFloat() / viewH.toFloat()
        val videoRatio = videoW.toFloat() / videoH.toFloat()
        var scaleX = 1f
        var scaleY = 1f
        if (videoRatio > viewRatio) {
            scaleY = viewRatio / videoRatio
        } else {
            scaleX = videoRatio / viewRatio
        }
        val m = Matrix()
        m.setScale(scaleX, scaleY, viewW / 2f, viewH / 2f)
        textureView.setTransform(m)
    }

    fun isPlaying(): Boolean = try { mediaPlayer?.isPlaying == true } catch (_: Exception) { false }
    fun durationMs(): Int = try { mediaPlayer?.duration ?: 0 } catch (_: Exception) { 0 }
    fun currentPosMs(): Int = try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }

    fun pause() {
        try {
            if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause()
        } catch (_: Exception) {
        }
    }

    fun resume() {
        try {
            mediaPlayer?.start()
        } catch (_: Exception) {
        }
    }

    fun seekTo(ms: Int) {
        try {
            mediaPlayer?.seekTo(ms.coerceAtLeast(0))
        } catch (_: Exception) {
        }
    }

    fun stop() {
        pendingUri = null
        pendingPath = null
        releasePlayerOnly()
    }

    private fun releasePlayerOnly() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        surface?.release()
        surface = Surface(st)
        if (pendingUri != null || pendingPath != null) {
            startMediaPlayer()
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        applyAspectTransform(width, height)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        releasePlayerOnly()
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
}
