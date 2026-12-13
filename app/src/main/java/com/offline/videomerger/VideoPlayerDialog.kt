package com.offline.videomerger

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import java.io.File

object VideoPlayerDialog {

    fun show(context: Context, title: String, uri: Uri?, filePath: String?) {
        val playUri = when {
            filePath != null && File(filePath).canRead() -> Uri.fromFile(File(filePath))
            uri != null -> uri
            else -> {
                Toast.makeText(context, "Video file open nahi ho payi.", Toast.LENGTH_SHORT).show()
                return
            }
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1220"))
            setPadding(16, 16, 16, 16)
        }

        val tvTitle = TextView(context).apply {
            text = title
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 14f
            maxLines = 2
            setPadding(0, 0, 0, 10)
        }
        container.addView(tvTitle)

        val videoHolder = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (context.resources.displayMetrics.heightPixels * 0.42f).toInt().coerceAtLeast(480)
            )
        }

        val videoView = VideoView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }

        val controller = MediaController(context)
        controller.setAnchorView(videoHolder)
        videoView.setMediaController(controller)
        videoView.setVideoURI(playUri)
        videoView.setOnPreparedListener { mp ->
            mp.isLooping = false
            videoView.start()
            controller.show(3000)
        }
        videoView.setOnErrorListener { _, _, _ ->
            Toast.makeText(context, "Is format ka preview phone player me support nahi hua.", Toast.LENGTH_SHORT).show()
            true
        }

        videoHolder.addView(videoView)
        container.addView(videoHolder)

        val dialog = AlertDialog.Builder(context)
            .setView(container)
            .setPositiveButton("Close") { d, _ ->
                try {
                    videoView.stopPlayback()
                } catch (_: Exception) {
                }
                d.dismiss()
            }
            .create()

        dialog.setOnDismissListener {
            try {
                videoView.stopPlayback()
            } catch (_: Exception) {
            }
        }
        dialog.show()
    }
}
