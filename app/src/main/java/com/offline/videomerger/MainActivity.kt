package com.offline.videomerger

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFprobeKit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections

class MainActivity : AppCompatActivity() {

    private val queue = mutableListOf<VideoItem>()
    private lateinit var adapter: QueueAdapter

    private lateinit var tvStats: TextView
    private lateinit var tvStatus: TextView
    private lateinit var etOutputName: EditText
    private lateinit var spMode: Spinner
    private lateinit var spResolution: Spinner
    private lateinit var btnMerge: Button
    private lateinit var btnCancel: Button
    private lateinit var progressBar: ProgressBar

    private val modeValues = arrayOf("auto", "fast", "universal")
    private val resValues = arrayOf("match", "1080p", "720p", "1080p_v", "720p_v")

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional */ }

    private val pickVideosLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@registerForActivityResult
        tvStatus.text = "${uris.size} video(s) scan ho rahi hain..."
        lifecycleScope.launch {
            val probed = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    try {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: Exception) {
                    }
                    probeUri(uri)
                }
            }
            queue.addAll(probed)
            adapter.notifyDataSetChanged()
            updateStats()
            tvStatus.text = "${probed.size} video(s) add ho gayi. Order set karke Merge dabao."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStats = findViewById(R.id.tvStats)
        tvStatus = findViewById(R.id.tvStatus)
        etOutputName = findViewById(R.id.etOutputName)
        spMode = findViewById(R.id.spMode)
        spResolution = findViewById(R.id.spResolution)
        btnMerge = findViewById(R.id.btnMerge)
        btnCancel = findViewById(R.id.btnCancel)
        progressBar = findViewById(R.id.progressBar)

        val rvQueue = findViewById<RecyclerView>(R.id.rvQueue)
        adapter = QueueAdapter(
            queue,
            onMove = { from, to ->
                Collections.swap(queue, from, to)
                adapter.notifyItemMoved(from, to)
                adapter.notifyDataSetChanged()
            },
            onRemove = { idx ->
                queue.removeAt(idx)
                adapter.notifyDataSetChanged()
                updateStats()
            }
        )
        rvQueue.layoutManager = LinearLayoutManager(this)
        rvQueue.adapter = adapter

        spMode.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Auto Smart (Best)", "Fast Copy (Instant)", "Universal Safe (All Formats)")
        )
        spResolution.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Match 1st Video", "1080p (16:9)", "720p (16:9)", "1080p Shorts (9:16)", "720p Shorts (9:16)")
        )

        findViewById<Button>(R.id.btnAddVideos).setOnClickListener {
            pickVideosLauncher.launch(
                arrayOf(
                    "video/*",
                    "application/octet-stream"
                )
            )
        }

        findViewById<Button>(R.id.btnClearAll).setOnClickListener {
            queue.clear()
            adapter.notifyDataSetChanged()
            updateStats()
        }

        btnMerge.setOnClickListener { startMergeService() }
        btnCancel.setOnClickListener {
            val stopIntent = Intent(this, MergeService::class.java).apply {
                action = MergeService.ACTION_CANCEL
            }
            startService(stopIntent)
        }

        requestNotificationPermissionIfNeeded()
        observeMergeStatus()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun observeMergeStatus() {
        lifecycleScope.launch {
            MergeState.status.collect { st ->
                btnMerge.isEnabled = !st.running
                btnCancel.visibility = if (st.running) View.VISIBLE else View.GONE
                progressBar.visibility = if (st.running || st.isDone) View.VISIBLE else View.GONE
                progressBar.progress = st.progress
                tvStatus.text = st.message
            }
        }
    }

    private fun startMergeService() {
        if (queue.isEmpty()) {
            Toast.makeText(this, "Pehle kam se kam 1 video add karo!", Toast.LENGTH_SHORT).show()
            return
        }
        MergeState.pendingItems = queue.toList()
        val intent = Intent(this, MergeService::class.java).apply {
            action = MergeService.ACTION_START
            putExtra(MergeService.EXTRA_OUTPUT_NAME, etOutputName.text.toString())
            putExtra(MergeService.EXTRA_MODE, modeValues[spMode.selectedItemPosition])
            putExtra(MergeService.EXTRA_RESOLUTION, resValues[spResolution.selectedItemPosition])
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun updateStats() {
        val totalDur = queue.sumOf { it.durationSec }
        val totalSize = queue.sumOf { it.sizeBytes }
        tvStats.text =
            "Videos: ${queue.size}  |  Total Time: ${FormatUtils.formatDuration(totalDur)}  |  Size: ${FormatUtils.formatSize(totalSize)}"
    }

    private fun probeUri(uri: Uri): VideoItem? {
        var name = "video.mp4"
        var size = 0L
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }

        val safPath = FFmpegKitConfig.getSafParameterForRead(this, uri)
        val infoSession = FFprobeKit.getMediaInformation(safPath)
        val info = infoSession.mediaInformation

        val duration = info?.duration?.toDoubleOrNull() ?: 0.0
        var width = 0
        var height = 0
        var vCodec = ""
        var aCodec = ""
        var aRate = ""
        var hasAudio = false

        info?.streams?.forEach { stream ->
            when (stream.type) {
                "video" -> if (vCodec.isEmpty()) {
                    vCodec = stream.codec ?: ""
                    width = stream.width?.toInt() ?: 0
                    height = stream.height?.toInt() ?: 0
                }

                "audio" -> if (!hasAudio) {
                    hasAudio = true
                    aCodec = stream.codec ?: ""
                    aRate = stream.sampleRate ?: ""
                }
            }
        }

        return VideoItem(
            uriString = uri.toString(),
            name = name,
            sizeBytes = size,
            durationSec = duration,
            width = width,
            height = height,
            vCodec = vCodec,
            aCodec = aCodec,
            aRate = aRate,
            hasAudio = hasAudio
        )
    }
}
