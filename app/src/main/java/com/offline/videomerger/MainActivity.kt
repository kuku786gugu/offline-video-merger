package com.offline.videomerger

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.SeekBar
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
    private var selectedOverlayVideo: VideoItem? = null
    private var lastSavedUri: Uri? = null
    private var lastSavedPath: String? = null
    private var lastSavedName: String = "Saved Video"

    private lateinit var btnStoragePerm: Button
    private lateinit var btnTabMerge: Button
    private lateinit var btnTabCut: Button
    private lateinit var btnTabOverlay: Button
    private lateinit var sectionMerge: View
    private lateinit var sectionCut: View
    private lateinit var sectionOverlay: View

    private lateinit var tvStats: TextView
    private lateinit var tvStatus: TextView
    private lateinit var etOutputName: EditText
    private lateinit var spMode: Spinner
    private lateinit var spResolution: Spinner
    private lateinit var btnMerge: Button

    private lateinit var btnPlayCutVideo: Button
    private lateinit var tvCutInfo: TextView
    private lateinit var etStartTime: EditText
    private lateinit var etEndTime: EditText
    private lateinit var etCutOutputName: EditText
    private lateinit var spCutMode: Spinner
    private lateinit var btnStartCut: Button

    private lateinit var btnPlayOverlayVideo: Button
    private lateinit var tvOverlayInfo: TextView
    private lateinit var overlayPreview: OverlayPreviewView
    private lateinit var tvLogoSizeLabel: TextView
    private lateinit var seekLogoSize: SeekBar
    private lateinit var cbRemoveLogoBg: CheckBox
    private lateinit var tvLogoOpacityLabel: TextView
    private lateinit var seekLogoOpacity: SeekBar
    private lateinit var etOverlayText: EditText
    private lateinit var spFontStyle: Spinner
    private lateinit var spTextColor: Spinner
    private lateinit var tvTextSizeLabel: TextView
    private lateinit var seekTextSize: SeekBar
    private lateinit var spMoveSpeed: Spinner
    private lateinit var etOverlayOutputName: EditText
    private lateinit var btnStartOverlay: Button

    private lateinit var btnCancel: Button
    private lateinit var btnPlayOutput: Button
    private lateinit var progressBar: ProgressBar

    private val modeValues = arrayOf("auto", "fast", "universal")
    private val resValues = arrayOf("match", "1080p", "720p", "1080p_v", "720p_v")
    private val colorValues = intArrayOf(
        Color.WHITE,
        Color.parseColor("#FACC15"),
        Color.parseColor("#EF4444"),
        Color.parseColor("#38BDF8"),
        Color.parseColor("#22C55E"),
        Color.parseColor("#FB923C"),
        Color.parseColor("#F472B6"),
        Color.parseColor("#A855F7"),
        Color.parseColor("#00FFCC"),
        Color.BLACK
    )
    private val moveSpeeds = intArrayOf(0, 35, 80, 160, 290)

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
            tvStatus.text = "${probed.size} video(s) add ho gayi. ▶ dabakar check kar sakte ho, phir Merge dabao."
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
                btnPlayCutVideo.visibility = View.VISIBLE
                tvCutInfo.text =
                    "${item.name}\nTotal Time: ${FormatUtils.formatHms(item.durationSec)} (${FormatUtils.formatDuration(item.durationSec)})\nResolution: ${item.resolution}  •  Size: ${FormatUtils.formatSize(item.sizeBytes)}"
                etStartTime.setText("00:00:00")
                val defaultEnd = item.durationSec.coerceAtMost(5 * 3600.0)
                etEndTime.setText(FormatUtils.formatHms(defaultEnd))
                tvStatus.text = "Video ready hai! ▶ Play se time dekh lo, phir Cut & Save dabao."
            }
        }
    }

    private val pickOverlayVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        tvStatus.text = "Video scan ho rahi hai..."
        lifecycleScope.launch {
            val (item, thumb) = withContext(Dispatchers.IO) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
                val probed = probeUri(uri)
                val frame = probed?.let { extractPreviewFrame(it) }
                probed to frame
            }
            if (item != null) {
                selectedOverlayVideo = item
                btnPlayOverlayVideo.visibility = View.VISIBLE
                overlayPreview.setVideoThumbnail(thumb)
                tvOverlayInfo.text = "Selected: ${item.name} (${FormatUtils.formatDuration(item.durationSec)} • ${item.resolution}) — Preview me drag karo."
                tvStatus.text = "Logo / Text set karke Apply & Save dabao."
            }
        }
    }

    private val pickLogoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
            if (bmp != null) {
                overlayPreview.setSourceLogo(bmp)
                tvStatus.text = "Logo load ho gaya! Preview box me drag karke position set karo."
            } else {
                Toast.makeText(this@MainActivity, "Logo image read nahi ho payi.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun extractPreviewFrame(item: VideoItem): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            val rp = item.realPath
            if (rp != null && File(rp).canRead()) {
                retriever.setDataSource(rp)
            } else {
                retriever.setDataSource(this, item.uri)
            }
            val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
            if (raw != null && raw.width > 960) {
                val h = (raw.height * 960f / raw.width).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(raw, 960, h, true)
                raw.recycle()
                scaled
            } else {
                raw
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "merger_crash.txt")
                f.writeText("Crash: " + throwable.stackTraceToString())
            } catch (_: Exception) {
            }
            prevHandler?.uncaughtException(thread, throwable)
        }
        setContentView(R.layout.activity_main)

        btnStoragePerm = findViewById(R.id.btnStoragePerm)
        btnTabMerge = findViewById(R.id.btnTabMerge)
        btnTabCut = findViewById(R.id.btnTabCut)
        btnTabOverlay = findViewById(R.id.btnTabOverlay)
        sectionMerge = findViewById(R.id.sectionMerge)
        sectionCut = findViewById(R.id.sectionCut)
        sectionOverlay = findViewById(R.id.sectionOverlay)

        tvStats = findViewById(R.id.tvStats)
        tvStatus = findViewById(R.id.tvStatus)
        etOutputName = findViewById(R.id.etOutputName)
        spMode = findViewById(R.id.spMode)
        spResolution = findViewById(R.id.spResolution)
        btnMerge = findViewById(R.id.btnMerge)

        btnPlayCutVideo = findViewById(R.id.btnPlayCutVideo)
        tvCutInfo = findViewById(R.id.tvCutInfo)
        etStartTime = findViewById(R.id.etStartTime)
        etEndTime = findViewById(R.id.etEndTime)
        etCutOutputName = findViewById(R.id.etCutOutputName)
        spCutMode = findViewById(R.id.spCutMode)
        btnStartCut = findViewById(R.id.btnStartCut)

        btnPlayOverlayVideo = findViewById(R.id.btnPlayOverlayVideo)
        tvOverlayInfo = findViewById(R.id.tvOverlayInfo)
        overlayPreview = findViewById(R.id.overlayPreview)
        tvLogoSizeLabel = findViewById(R.id.tvLogoSizeLabel)
        seekLogoSize = findViewById(R.id.seekLogoSize)
        cbRemoveLogoBg = findViewById(R.id.cbRemoveLogoBg)
        tvLogoOpacityLabel = findViewById(R.id.tvLogoOpacityLabel)
        seekLogoOpacity = findViewById(R.id.seekLogoOpacity)
        etOverlayText = findViewById(R.id.etOverlayText)
        spFontStyle = findViewById(R.id.spFontStyle)
        spTextColor = findViewById(R.id.spTextColor)
        tvTextSizeLabel = findViewById(R.id.tvTextSizeLabel)
        seekTextSize = findViewById(R.id.seekTextSize)
        spMoveSpeed = findViewById(R.id.spMoveSpeed)
        etOverlayOutputName = findViewById(R.id.etOverlayOutputName)
        btnStartOverlay = findViewById(R.id.btnStartOverlay)

        btnCancel = findViewById(R.id.btnCancel)
        btnPlayOutput = findViewById(R.id.btnPlayOutput)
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

        btnTabMerge.setOnClickListener { switchTab(0) }
        btnTabCut.setOnClickListener { switchTab(1) }
        btnTabOverlay.setOnClickListener { switchTab(2) }
        switchTab(0)

        val rvQueue = findViewById<RecyclerView>(R.id.rvQueue)
        adapter = QueueAdapter(
            queue,
            onPlay = { item ->
                VideoPlayerDialog.show(this, item.name, item.uri, item.realPath)
            },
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

        spMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, arrayOf("Auto Smart (Best)", "Fast Copy (0% Loss)", "Universal Safe (All Formats)"))
        spResolution.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, arrayOf("Match 1st Video", "1080p (16:9)", "720p (16:9)", "1080p Shorts (9:16)", "720p Shorts (9:16)"))
        spCutMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, arrayOf("Fast Cut (Instant, 0% Loss)", "Safe Cut (Re-encode)"))
        spFontStyle.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf(
                "YouTube Bold Outline",
                "Neon Glow",
                "3D Block Shadow",
                "Dark Pill Banner",
                "Red YouTube Badge",
                "Gold Luxury Serif",
                "Anime Action Italic",
                "Horror Wide Glow",
                "Cyber Tech Mono",
                "Sticker Pop White",
                "Soft Glass Bar",
                "Clean Minimal Shadow"
            )
        )
        spTextColor.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf("White", "Gold / Yellow", "Red", "Cyan Blue", "Neon Green", "Orange", "Pink", "Purple", "Mint Neon", "Black")
        )
        spMoveSpeed.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, arrayOf("Off (Fixed Position)", "Ultra Slow (Carrom)", "Slow (Carrom)", "Medium (Carrom)", "Fast (Carrom)"))

        seekLogoSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = progress + 5
                tvLogoSizeLabel.text = "Logo Size: $pct%"
                overlayPreview.logoWidthFrac = pct / 100f
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        cbRemoveLogoBg.setOnCheckedChangeListener { _, isChecked ->
            overlayPreview.removeLogoBg = isChecked
        }

        seekLogoOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = progress + 10
                tvLogoOpacityLabel.text = "Logo Opacity: $pct%"
                overlayPreview.logoOpacity = pct / 100f
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekTextSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val sz = progress + 20
                tvTextSizeLabel.text = "Text Size: $sz"
                overlayPreview.textSizeSp = sz.toFloat()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        etOverlayText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                overlayPreview.overlayText = s?.toString() ?: ""
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        spFontStyle.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                overlayPreview.fontStyleIndex = pos
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spTextColor.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                overlayPreview.textColor = colorValues[pos]
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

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
        btnPlayCutVideo.setOnClickListener {
            selectedCutVideo?.let { VideoPlayerDialog.show(this, it.name, it.uri, it.realPath) }
        }
        findViewById<Button>(R.id.btnPickOverlayVideo).setOnClickListener {
            pickOverlayVideoLauncher.launch(arrayOf("video/*", "application/octet-stream"))
        }
        btnPlayOverlayVideo.setOnClickListener {
            selectedOverlayVideo?.let { VideoPlayerDialog.show(this, it.name, it.uri, it.realPath) }
        }
        findViewById<Button>(R.id.btnPickLogo).setOnClickListener {
            pickLogoLauncher.launch(arrayOf("image/*"))
        }

        btnMerge.setOnClickListener { startMergeService() }
        btnStartCut.setOnClickListener { startCutService() }
        btnStartOverlay.setOnClickListener { startOverlayService() }
        btnCancel.setOnClickListener {
            val stopIntent = Intent(this, MergeService::class.java).apply { action = MergeService.ACTION_CANCEL }
            startService(stopIntent)
        }
        btnPlayOutput.setOnClickListener {
            VideoPlayerDialog.show(this, lastSavedName, lastSavedUri, lastSavedPath)
        }

        requestNotificationPermissionIfNeeded()
        observeMergeStatus()
    }

    private fun switchTab(idx: Int) {
        sectionMerge.visibility = if (idx == 0) View.VISIBLE else View.GONE
        sectionCut.visibility = if (idx == 1) View.VISIBLE else View.GONE
        sectionOverlay.visibility = if (idx == 2) View.VISIBLE else View.GONE

        val tabs = listOf(btnTabMerge, btnTabCut, btnTabOverlay)
        tabs.forEachIndexed { i, b ->
            b.setBackgroundColor(if (i == idx) Color.parseColor("#38BDF8") else Color.parseColor("#1E293B"))
            b.setTextColor(if (i == idx) Color.parseColor("#0F172A") else Color.parseColor("#CBD5E1"))
        }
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
                btnStartOverlay.isEnabled = !st.running
                btnCancel.visibility = if (st.running) View.VISIBLE else View.GONE
                progressBar.visibility = if (st.running || st.isDone) View.VISIBLE else View.GONE
                progressBar.progress = st.progress
                tvStatus.text = st.message

                if (st.isDone && (st.outputUri != null || st.outputPath != null)) {
                    lastSavedUri = st.outputUri?.let { Uri.parse(it) }
                    lastSavedPath = st.outputPath
                    lastSavedName = st.outputName ?: "Saved Video"
                    btnPlayOutput.visibility = View.VISIBLE
                } else if (st.running) {
                    btnPlayOutput.visibility = View.GONE
                }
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

    private fun startOverlayService() {
        val video = selectedOverlayVideo
        if (video == null) {
            Toast.makeText(this, "Pehle video select karo!", Toast.LENGTH_SHORT).show()
            return
        }
        val logoBmp = overlayPreview.logoBitmap
        val hasText = overlayPreview.overlayText.isNotBlank()
        if (logoBmp == null && !hasText) {
            Toast.makeText(this, "Kam se kam Logo upload karo ya Text likho!", Toast.LENGTH_SHORT).show()
            return
        }

        tvStatus.text = "Logo / Text prepare ho raha hai..."
        lifecycleScope.launch {
            val (logoData, textData) = withContext(Dispatchers.IO) {
                val ld = overlayPreview.renderLogoToRawRgba(cacheDir, video.width)
                val td = overlayPreview.renderTextToRawRgba(cacheDir, video.width)
                ld to td
            }

            MergeState.pendingOverlay = OverlayConfig(
                videoItem = video,
                logoRawPath = logoData?.first,
                logoRawW = logoData?.second ?: 0,
                logoRawH = logoData?.third ?: 0,
                logoXFraction = overlayPreview.logoXFrac,
                logoYFraction = overlayPreview.logoYFrac,
                textRawPath = textData?.first,
                textRawW = textData?.second ?: 0,
                textRawH = textData?.third ?: 0,
                textXFraction = overlayPreview.textXFrac,
                textYFraction = overlayPreview.textYFrac,
                moveSpeedPxPerSec = moveSpeeds[spMoveSpeed.selectedItemPosition]
            )
            val intent = Intent(this@MainActivity, MergeService::class.java).apply {
                action = MergeService.ACTION_OVERLAY
                putExtra(MergeService.EXTRA_OUTPUT_NAME, etOverlayOutputName.text.toString())
            }
            ContextCompat.startForegroundService(this@MainActivity, intent)
        }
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
