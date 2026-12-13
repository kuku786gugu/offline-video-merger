package com.offline.videomerger

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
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
import java.io.File
import java.util.Collections

class MainActivity : AppCompatActivity() {

    private val queue = mutableListOf<VideoItem>()
    private lateinit var adapter: QueueAdapter
    private var selectedCutVideo: VideoItem? = null

    private lateinit var btnStoragePerm: Button
    private lateinit var btnTabMerge: Button
    private lateinit var btnTabCut: Button
    private lateinit var sectionMerge: View
    private lateinit var sectionCut: View

    private lateinit var tvStats: TextView
    private lateinit var tvStatus: TextView
    private lateinit var etOutputName: EditText
    private lateinit var spMode: Spinner
    private lateinit var spResolution: Spinner
    private lateinit var btnMerge: Button

    private lateinit var tvCutInfo: TextView
    private lateinit var etStartTime: EditText
    private lateinit var etEndTime: EditText
    private lateinit var etCutOutputName: EditText
    private lateinit var spCutMode: Spinner
    private lateinit var btnStartCut: Button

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
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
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

    private val pickCutVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        tvStatus.text = "Cut video scan ho rahi hai..."
        lifecycleScope.launch {
            val item = withContext(Dispatchers.IO) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
                probeUri(uri)
            }
            if (item != null) {
                selectedCutVideo = item
                tvCutInfo.text =
                    "${item.name}\nTotal Time: ${FormatUtils.formatHms(item.durationSec)} (${FormatUtils.formatDuration(item.durationSec)})\nResolution: ${item.resolution}  •  Size: ${FormatUtils.formatSize(item.sizeBytes)}"
                etStartTime.setText("00:00:00")
                val defaultEnd = item.durationSec.coerceAtMost(5 * 3600.0)
                etEndTime.setText(FormatUtils.formatHms(defaultEnd))
                tvStatus.text = "Video ready hai! Start aur End time daal kar Cut & Save dabao."
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "merger_crash.txt")
                f.writeText("Crash: ${throwable}
${throwable.stackTraceToString()}")
            } catch (_: Exception) {
            }
            prevHandler?.uncaughtException(thread, throwable)
        }
        setContentView(R.layout.activity_main)

        btnStoragePerm = findViewById(R.id.btnStoragePerm)
        btnTabMerge = findViewById(R.id.btnTabMerge)
        btnTabCut = findViewById(R.id.btnTabCut)
        sectionMerge = findViewById(R.id.sectionMerge)
        sectionCut = findViewById(R.id.sectionCut)

        tvStats = findViewById(R.id.tvStats)
        tvStatus = findViewById(R.id.tvStatus)
        etOutputName = findViewById(R.id.etOutputName)
        spMode = findViewById(R.id.spMode)
        spResolution = findViewById(R.id.spResolution)
        btnMerge = findViewById(R.id.btnMerge)

        tvCutInfo = findViewById(R.id.tvCutInfo)
        etStartTime = findViewById(R.id.etStartTime)
        etEndTime = findViewById(R.id.etEndTime)
        etCutOutputName = findViewById(R.id.etCutOutputName)
        spCutMode = findViewById(R.id.spCutMode)
        btnStartCut = findViewById(R.id.btnStartCut)

        btnCancel = findViewById(R.id.btnCancel)
        progressBar = findViewById(R.id.progressBar)

        btnStoragePerm.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        }

        btnTabMerge.setOnClickListener { switchTab(showMerge = true) }
        btnTabCut.setOnClickListener { switchTab(showMerge = false) }
        switchTab(showMerge = true)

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
        spCutMode.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("Fast Cut (Instant, 0% Quality Loss)", "Safe Cut (Re-encode, Exact Frame)")
        )

        findViewById<Button>(R.id.btnAddVideos).setOnClickListener {
            pickVideosLauncher.launch(arrayOf("video/*", "application/octet-stream"))
        }
        findViewById<Button>(R.id.btnClearAll).setOnClickListener {
            queue.clear()
            adapter.notifyDataSetChanged()
            updateStats()
        }
        findViewById<Button>(R.id.btnPickCutVideo).setOnClickListener {
            pickCutVideoLauncher.launch(arrayOf("video/*", "application/octet-stream"))
        }

        btnMerge.setOnClickListener { startMergeService() }
        btnStartCut.setOnClickListener { startCutService() }
        btnCancel.setOnClickListener {
            val stopIntent = Intent(this, MergeService::class.java).apply {
                action = MergeService.ACTION_CANCEL
            }
            startService(stopIntent)
        }

        requestNotificationPermissionIfNeeded()
        observeMergeStatus()
    }

    private fun switchTab(showMerge: Boolean) {
        sectionMerge.visibility = if (showMerge) View.VISIBLE else View.GONE
        sectionCut.visibility = if (showMerge) View.GONE else View.VISIBLE
        btnTabMerge.setBackgroundColor(if (showMerge) Color.parseColor("#38BDF8") else Color.parseColor("#1E293B"))
        btnTabMerge.setTextColor(if (showMerge) Color.parseColor("#0F172A") else Color.parseColor("#CBD5E1"))
        btnTabCut.setBackgroundColor(if (!showMerge) Color.parseColor("#38BDF8") else Color.parseColor("#1E293B"))
        btnTabCut.setTextColor(if (!showMerge) Color.parseColor("#0F172A") else Color.parseColor("#CBD5E1"))
    }

    override fun onResume() {
        super.onResume()
        val needsPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()
        btnStoragePerm.visibility = if (needsPerm) View.VISIBLE else View.GONE
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun observeMergeStatus() {
        lifecycleScope.launch {
            MergeState.status.collect { st ->
                btnMerge.isEnabled = !st.running
                btnStartCut.isEnabled = !st.running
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

    private fun startCutService() {
        val item = selectedCutVideo
        if (item == null) {
            Toast.makeText(this, "Pehle cut karne ke liye video select karo!", Toast.LENGTH_SHORT).show()
            return
        }
        val startSec = FormatUtils.parseHmsToSeconds(etStartTime.text.toString())
        val endSec = FormatUtils.parseHmsToSeconds(etEndTime.text.toString())
        if (startSec == null || endSec == null || endSec <= startSec) {
            Toast.makeText(this, "Time sahi format me daalo (HH:MM:SS), End > Start!", Toast.LENGTH_LONG).show()
            return
        }
        MergeState.pendingCutItem = item
        val intent = Intent(this, MergeService::class.java).apply {
            action = MergeService.ACTION_CUT
            putExtra(MergeService.EXTRA_OUTPUT_NAME, etCutOutputName.text.toString())
            putExtra(MergeService.EXTRA_START_SEC, startSec)
            putExtra(MergeService.EXTRA_END_SEC, endSec)
            putExtra(MergeService.EXTRA_CUT_FAST, spCutMode.selectedItemPosition == 0)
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

        val realPath = PathResolver.resolveRealPath(this, uri)
        val probeTarget = if (realPath != null && File(realPath).canRead()) {
            realPath
        } else {
            FFmpegKitConfig.getSafParameterForRead(this, uri)
        }

        val infoSession = FFprobeKit.getMediaInformation(probeTarget)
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
            realPath = realPath,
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
