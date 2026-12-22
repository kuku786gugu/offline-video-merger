package com.offline.videomerger

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.TextureView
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
import java.io.FileOutputStream
import java.util.Collections

class MainActivity : AppCompatActivity() {

    private val queue = mutableListOf<VideoItem>()
    private lateinit var adapter: QueueAdapter
    private var selectedCutVideo: VideoItem? = null
    private var selectedOverlayVideo: VideoItem? = null
    private var selectedRmVideo: VideoItem? = null
    private var originalRmPhoto: Bitmap? = null
    private var currentRmPhoto: Bitmap? = null
    private val rmPhotoHistory = ArrayDeque<Bitmap>()

    private var lastSavedUri: Uri? = null
    private var lastSavedPath: String? = null
    private var lastSavedName: String = "Saved Video"

    private var lastCutUri: Uri? = null
    private var lastCutPath: String? = null
    private var lastCutName: String = "Cut Video"

    private var activeTab = 0
    private var userSeekingPlayer = false
    private lateinit var inlinePlayer: InlineVideoPlayer
    private val playerHandler = Handler(Looper.getMainLooper())
    private val playerTick = object : Runnable {
        override fun run() {
            if (inlinePlayerCard.visibility == View.VISIBLE) {
                val dur = inlinePlayer.durationMs()
                val pos = inlinePlayer.currentPosMs()
                if (dur > 0) {
                    if (!userSeekingPlayer) {
                        seekPlayer.progress = ((pos.toLong() * 1000L) / dur).toInt().coerceIn(0, 1000)
                    }
                    tvPlayerTime.text = "${FormatUtils.formatHms(pos / 1000.0)} / ${FormatUtils.formatHms(dur / 1000.0)}"
                }
                btnPlayerToggle.text = if (inlinePlayer.isPlaying()) "⏸" else "▶"
                playerHandler.postDelayed(this, 300L)
            }
        }
    }

    private lateinit var btnStoragePerm: Button
    private lateinit var btnTabMerge: Button
    private lateinit var btnTabCut: Button
    private lateinit var btnTabOverlay: Button
    private lateinit var btnTabRemoveLogo: Button
    private lateinit var sectionMerge: View
    private lateinit var sectionCut: View
    private lateinit var sectionOverlay: View
    private lateinit var sectionRemoveLogo: View

    // Inline Player Views
    private lateinit var inlinePlayerCard: View
    private lateinit var tvPlayerTitle: TextView
    private lateinit var tvPlayerTime: TextView
    private lateinit var btnClosePlayer: Button
    private lateinit var inlineTextureView: TextureView
    private lateinit var btnPlayerToggle: Button
    private lateinit var seekPlayer: SeekBar
    private lateinit var btnSetCutStart: Button
    private lateinit var btnSetCutEnd: Button

    // Merge Tab
    private lateinit var tvStats: TextView
    private lateinit var tvEmptyQueueHint: TextView
    private lateinit var tvFastBadge: TextView
    private lateinit var btnToggleMergeSettings: Button
    private lateinit var panelMergeAdvanced: View
    private lateinit var tvStatus: TextView
    private lateinit var etOutputName: EditText
    private lateinit var spMode: Spinner
    private lateinit var spResolution: Spinner
    private lateinit var btnMerge: Button

    // Cut Tab
    private lateinit var btnPlayCutVideo: Button
    private lateinit var btnPlayCutOutput: Button
    private lateinit var tvCutInfo: TextView
    private lateinit var etStartTime: EditText
    private lateinit var etEndTime: EditText
    private lateinit var etCutOutputName: EditText
    private lateinit var spCutMode: Spinner
    private lateinit var btnStartCut: Button

    // Logo & Text Tab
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

    // Remove Logo Tab
    private lateinit var btnPlayRmVideo: Button
    private lateinit var tvRmInfo: TextView
    private lateinit var logoRemoverPreview: LogoRemoverView
    private lateinit var panelVideoBoxControls: View
    private lateinit var tvRmWidthLabel: TextView
    private lateinit var seekRmWidth: SeekBar
    private lateinit var tvRmHeightLabel: TextView
    private lateinit var seekRmHeight: SeekBar
    private lateinit var panelPhotoBrushControls: View
    private lateinit var tvBrushSizeLabel: TextView
    private lateinit var seekBrushSize: SeekBar
    private lateinit var btnPreviewRmPhoto: Button
    private lateinit var btnClearMask: Button
    private lateinit var btnUndoRmPhoto: Button
    private lateinit var btnResetZoom: Button
    private lateinit var btnModeWand: Button
    private lateinit var btnModeBrush: Button
    private lateinit var tvBlurStrengthLabel: TextView
    private lateinit var seekBlurStrength: SeekBar
    private lateinit var etRmOutputName: EditText
    private lateinit var btnStartRemoveLogo: Button

    private lateinit var btnCancel: Button
    private lateinit var btnPlayOutput: Button
    private lateinit var progressBar: ProgressBar

    private val modeValues = arrayOf("auto", "fast", "universal")
    private val resValues = arrayOf("match", "1080p", "720p", "1080p_v", "720p_v")
    private val colorValues = intArrayOf(
        Color.WHITE,
        Color.parseColor("#FFE135"),
        Color.parseColor("#FFF8DC"),
        Color.parseColor("#FBBF24"),
        Color.parseColor("#38BDF8"),
        Color.parseColor("#2DD4BF"),
        Color.parseColor("#84CC16"),
        Color.parseColor("#F87171"),
        Color.parseColor("#EF4444"),
        Color.parseColor("#FB923C"),
        Color.parseColor("#F472B6"),
        Color.parseColor("#C084FC"),
        Color.parseColor("#CBD5E1"),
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
            tvStatus.text = "${probed.size} video(s) add ho gayi. ▶ dabakar yahi par play karo."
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
                    "${item.name}\nTotal Time: ${FormatUtils.formatHms(item.durationSec)} • ${item.resolution} • ${FormatUtils.formatSize(item.sizeBytes)}"
                etStartTime.setText("00:00:00")
                val defaultEnd = item.durationSec.coerceAtMost(5 * 3600.0)
                etEndTime.setText(FormatUtils.formatHms(defaultEnd))
                playInlineVideo(item.name, item.uri, item.realPath)
                tvStatus.text = "Video inline player me chal rahi hai — Set Start / Set End dabakar Cut karo."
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
                tvOverlayInfo.text = "Selected: ${item.name} (${FormatUtils.formatDuration(item.durationSec)} • ${item.resolution})"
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
                tvStatus.text = "Logo load ho gaya! Remove Logo BG tick karo ya drag karke set karo."
            } else {
                Toast.makeText(this@MainActivity, "Logo image read nahi ho payi.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val pickRmVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        tvStatus.text = "Video scan ho rahi hai..."
        lifecycleScope.launch {
            val (item, frame) = withContext(Dispatchers.IO) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
                val probed = probeUri(uri)
                val thumb = probed?.let { extractPreviewFrame(it) }
                probed to thumb
            }
            if (item != null) {
                originalRmPhoto = null
                currentRmPhoto = null
                rmPhotoHistory.clear()
                panelPhotoBrushControls.visibility = View.GONE
                btnResetZoom.visibility = View.GONE
                panelVideoBoxControls.visibility = View.VISIBLE
                logoRemoverPreview.brushMode = false
                selectedRmVideo = item
                btnPlayRmVideo.visibility = View.VISIBLE
                btnStartRemoveLogo.text = "Save Clean Video"
                logoRemoverPreview.previewBitmap = frame
                tvRmInfo.text = "Video: ${item.name} (${item.resolution}) — Red box sirf corner logo par fit karo."
                tvStatus.text = "Red box set karke Save Clean Video dabao."
            }
        }
    }

    private val pickRmPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
            if (bmp != null) {
                selectedRmVideo = null
                originalRmPhoto = bmp
                currentRmPhoto = bmp
                rmPhotoHistory.clear()
                btnPlayRmVideo.visibility = View.GONE
                panelVideoBoxControls.visibility = View.GONE
                panelPhotoBrushControls.visibility = View.VISIBLE
                btnResetZoom.visibility = View.VISIBLE
                logoRemoverPreview.brushMode = true
                logoRemoverPreview.clearMask()
                btnStartRemoveLogo.text = "Save Clean Photo (Gallery)"
                logoRemoverPreview.previewBitmap = bmp
                tvRmInfo.text = "Photo Ready (${bmp.width}x${bmp.height}) — Ungli se sirf us item par red paint karo, phir 'Erase Painted' dabao!"
                tvStatus.text = "Brush ready! Sirf painted item hatega, baaki photo 100% safe rahegi."
            } else {
                Toast.makeText(this@MainActivity, "Photo open nahi ho payi.", Toast.LENGTH_SHORT).show()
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

    private fun playInlineVideo(title: String, uri: Uri?, filePath: String?) {
        tvPlayerTitle.text = title
        inlinePlayerCard.visibility = View.VISIBLE
        btnSetCutStart.visibility = if (activeTab == 1) View.VISIBLE else View.GONE
        btnSetCutEnd.visibility = if (activeTab == 1) View.VISIBLE else View.GONE
        inlinePlayer.play(uri, filePath)
    }

    private fun closeInlinePlayer() {
        playerHandler.removeCallbacks(playerTick)
        inlinePlayer.stop()
        inlinePlayerCard.visibility = View.GONE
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
        btnTabRemoveLogo = findViewById(R.id.btnTabRemoveLogo)
        sectionMerge = findViewById(R.id.sectionMerge)
        sectionCut = findViewById(R.id.sectionCut)
        sectionOverlay = findViewById(R.id.sectionOverlay)
        sectionRemoveLogo = findViewById(R.id.sectionRemoveLogo)

        inlinePlayerCard = findViewById(R.id.inlinePlayerCard)
        tvPlayerTitle = findViewById(R.id.tvPlayerTitle)
        tvPlayerTime = findViewById(R.id.tvPlayerTime)
        btnClosePlayer = findViewById(R.id.btnClosePlayer)
        inlineTextureView = findViewById(R.id.inlineTextureView)
        btnPlayerToggle = findViewById(R.id.btnPlayerToggle)
        seekPlayer = findViewById(R.id.seekPlayer)
        btnSetCutStart = findViewById(R.id.btnSetCutStart)
        btnSetCutEnd = findViewById(R.id.btnSetCutEnd)

        inlinePlayer = InlineVideoPlayer(
            context = this,
            textureView = inlineTextureView,
            onPreparedCb = {
                btnPlayerToggle.text = "⏸"
                playerHandler.removeCallbacks(playerTick)
                playerHandler.post(playerTick)
            },
            onErrorCb = {
                Toast.makeText(this, "Is format ka inline preview support nahi hua.", Toast.LENGTH_SHORT).show()
            }
        )

        tvStats = findViewById(R.id.tvStats)
        tvEmptyQueueHint = findViewById(R.id.tvEmptyQueueHint)
        tvFastBadge = findViewById(R.id.tvFastBadge)
        btnToggleMergeSettings = findViewById(R.id.btnToggleMergeSettings)
        panelMergeAdvanced = findViewById(R.id.panelMergeAdvanced)
        tvStatus = findViewById(R.id.tvStatus)
        etOutputName = findViewById(R.id.etOutputName)
        spMode = findViewById(R.id.spMode)
        spResolution = findViewById(R.id.spResolution)
        btnMerge = findViewById(R.id.btnMerge)

        btnPlayCutVideo = findViewById(R.id.btnPlayCutVideo)
        btnPlayCutOutput = findViewById(R.id.btnPlayCutOutput)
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

        btnPlayRmVideo = findViewById(R.id.btnPlayRmVideo)
        tvRmInfo = findViewById(R.id.tvRmInfo)
        logoRemoverPreview = findViewById(R.id.logoRemoverPreview)
        panelVideoBoxControls = findViewById(R.id.panelVideoBoxControls)
        tvRmWidthLabel = findViewById(R.id.tvRmWidthLabel)
        seekRmWidth = findViewById(R.id.seekRmWidth)
        tvRmHeightLabel = findViewById(R.id.tvRmHeightLabel)
        seekRmHeight = findViewById(R.id.seekRmHeight)
        panelPhotoBrushControls = findViewById(R.id.panelPhotoBrushControls)
        tvBrushSizeLabel = findViewById(R.id.tvBrushSizeLabel)
        seekBrushSize = findViewById(R.id.seekBrushSize)
        btnPreviewRmPhoto = findViewById(R.id.btnPreviewRmPhoto)
        btnClearMask = findViewById(R.id.btnClearMask)
        btnUndoRmPhoto = findViewById(R.id.btnUndoRmPhoto)
        btnResetZoom = findViewById(R.id.btnResetZoom)
        btnModeWand = findViewById(R.id.btnModeWand)
        btnModeBrush = findViewById(R.id.btnModeBrush)
        tvBlurStrengthLabel = findViewById(R.id.tvBlurStrengthLabel)
        seekBlurStrength = findViewById(R.id.seekBlurStrength)
        etRmOutputName = findViewById(R.id.etRmOutputName)
        btnStartRemoveLogo = findViewById(R.id.btnStartRemoveLogo)

        btnCancel = findViewById(R.id.btnCancel)
        btnPlayOutput = findViewById(R.id.btnPlayOutput)
        progressBar = findViewById(R.id.progressBar)

        btnClosePlayer.setOnClickListener { closeInlinePlayer() }
        btnPlayerToggle.setOnClickListener {
            if (inlinePlayer.isPlaying()) {
                inlinePlayer.pause()
                btnPlayerToggle.text = "▶"
            } else {
                inlinePlayer.resume()
                btnPlayerToggle.text = "⏸"
            }
        }
        seekPlayer.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = inlinePlayer.durationMs()
                    if (dur > 0) {
                        val targetMs = ((progress.toLong() * dur) / 1000L).toInt()
                        inlinePlayer.seekTo(targetMs)
                        tvPlayerTime.text = "${FormatUtils.formatHms(targetMs / 1000.0)} / ${FormatUtils.formatHms(dur / 1000.0)}"
                    }
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) { userSeekingPlayer = true }
            override fun onStopTrackingTouch(sb: SeekBar?) { userSeekingPlayer = false }
        })
        btnSetCutStart.setOnClickListener {
            val posSec = inlinePlayer.currentPosMs() / 1000.0
            etStartTime.setText(FormatUtils.formatHms(posSec))
            Toast.makeText(this, "Start Time set: ${FormatUtils.formatHms(posSec)}", Toast.LENGTH_SHORT).show()
        }
        btnSetCutEnd.setOnClickListener {
            val posSec = inlinePlayer.currentPosMs() / 1000.0
            etEndTime.setText(FormatUtils.formatHms(posSec))
            Toast.makeText(this, "End Time set: ${FormatUtils.formatHms(posSec)}", Toast.LENGTH_SHORT).show()
        }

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
        btnTabRemoveLogo.setOnClickListener { switchTab(3) }
        switchTab(0)

        val rvQueue = findViewById<RecyclerView>(R.id.rvQueue)
        adapter = QueueAdapter(
            queue,
            onPlay = { item ->
                playInlineVideo(item.name, item.uri, item.realPath)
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

        spMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, arrayOf("⚡ Super Fast Auto (Best)", "Instant Fast Copy", "Universal (Alag Formats)"))
        btnToggleMergeSettings.setOnClickListener {
            val showing = panelMergeAdvanced.visibility == View.VISIBLE
            panelMergeAdvanced.visibility = if (showing) View.GONE else View.VISIBLE
            btnToggleMergeSettings.text = if (showing) "Options" else "Hide"
        }
        spMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                tvFastBadge.text = when (pos) {
                    0 -> "GPU Smart Patch: ON"
                    1 -> "⚡ Instant Fast Copy (0% Loss)"
                    else -> "🔧 Universal Mode (Slow, All Formats)"
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        spResolution.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, arrayOf("Match 1st Video", "1080p (16:9)", "720p (16:9)", "1080p Shorts (9:16)", "720p Shorts (9:16)"))
        spCutMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, arrayOf("Fast Cut (Instant, 0% Loss)", "Safe Cut (Re-encode)"))
        spFontStyle.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf(
                "Signature Script (Cursive)",
                "Handwriting Neat (Caveat)",
                "Brush Script (Pacifico)",
                "Flowing Cursive (Dancing)",
                "Brush Marker Bold",
                "Clean Subtitle (Outline)",
                "Subtitle Dark Box",
                "Cinema Subtitle",
                "YouTube Tall (Bebas)",
                "Anime / Manhwa Comic",
                "Royal Fantasy Gold",
                "Sci-Fi Neon Glow"
            )
        )
        spTextColor.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            arrayOf(
                "Pure White",
                "Subtitle Yellow",
                "Warm Cream",
                "Rich Gold",
                "Sky Cyan",
                "Mint Aqua",
                "Lime Green",
                "Coral Red",
                "Vibrant Red",
                "Sunset Orange",
                "Rose Pink",
                "Soft Lavender",
                "Silver Grey",
                "Jet Black"
            )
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

        seekRmWidth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = progress + 4
                tvRmWidthLabel.text = "Box Width: $pct%"
                logoRemoverPreview.boxWFrac = pct / 100f
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekRmHeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = progress + 4
                tvRmHeightLabel.text = "Box Height: $pct%"
                logoRemoverPreview.boxHFrac = pct / 100f
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekBrushSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val sz = progress + 10
                tvBrushSizeLabel.text = "Brush / Smart Range: $sz"
                logoRemoverPreview.brushSizePx = sz.toFloat()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekBlurStrength.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                tvBlurStrengthLabel.text = "Auto Blend / Blur: $progress%"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnModeWand.setOnClickListener {
            logoRemoverPreview.smartWandMode = true
            btnModeWand.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#7C3AED"))
            btnModeWand.setTextColor(Color.WHITE)
            btnModeBrush.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#272730"))
            btnModeBrush.setTextColor(Color.parseColor("#A1A1AA"))
            tvStatus.text = "1-Tap Smart Select ON: Logo par 1 baar tap karo, sirf logo select hoga!"
        }

        btnModeBrush.setOnClickListener {
            logoRemoverPreview.smartWandMode = false
            btnModeBrush.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#7C3AED"))
            btnModeBrush.setTextColor(Color.WHITE)
            btnModeWand.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#272730"))
            btnModeWand.setTextColor(Color.parseColor("#A1A1AA"))
            tvStatus.text = "Finger Brush ON: 2 ungli se Zoom karo, 1 ungli se paint karo."
        }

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
            selectedCutVideo?.let { playInlineVideo(it.name, it.uri, it.realPath) }
        }
        btnPlayCutOutput.setOnClickListener {
            playInlineVideo(lastCutName, lastCutUri, lastCutPath)
        }
        findViewById<Button>(R.id.btnPickOverlayVideo).setOnClickListener {
            pickOverlayVideoLauncher.launch(arrayOf("video/*", "application/octet-stream"))
        }
        btnPlayOverlayVideo.setOnClickListener {
            selectedOverlayVideo?.let { playInlineVideo(it.name, it.uri, it.realPath) }
        }
        findViewById<Button>(R.id.btnPickLogo).setOnClickListener {
            pickLogoLauncher.launch(arrayOf("image/*"))
        }

        findViewById<Button>(R.id.btnPickRmVideo).setOnClickListener {
            pickRmVideoLauncher.launch(arrayOf("video/*", "application/octet-stream"))
        }
        findViewById<Button>(R.id.btnPickRmPhoto).setOnClickListener {
            pickRmPhotoLauncher.launch(arrayOf("image/*"))
        }
        btnPlayRmVideo.setOnClickListener {
            selectedRmVideo?.let { playInlineVideo(it.name, it.uri, it.realPath) }
        }

        // Precision Finger-Brush Photo Erase (Preview only — NO auto-save!)
        btnPreviewRmPhoto.setOnClickListener {
            val base = currentRmPhoto ?: return@setOnClickListener
            if (!logoRemoverPreview.hasMask()) {
                Toast.makeText(this, "Pehle ungli se us item par red paint karo jise hatana hai!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val maskRes = logoRemoverPreview.buildMaskForBitmap(base.width, base.height) ?: return@setOnClickListener
            tvStatus.text = "Sirf painted item remove ho raha hai (save nahi hua hai)..."
            lifecycleScope.launch {
                val cleaned = withContext(Dispatchers.IO) {
                    val res = PhotoLogoRemover.removeMaskedPixels(
                        base,
                        maskRes.maskBitmap,
                        maskRes.minX,
                        maskRes.minY,
                        maskRes.maxX,
                        maskRes.maxY,
                        seekBlurStrength.progress
                    )
                    maskRes.maskBitmap.recycle()
                    res
                }
                if (rmPhotoHistory.size >= 6) rmPhotoHistory.removeFirst()
                rmPhotoHistory.addLast(base)
                currentRmPhoto = cleaned
                logoRemoverPreview.clearMask()
                logoRemoverPreview.previewBitmap = cleaned
                tvStatus.text = "Done! Sahi lage toh 'Save Clean Photo' dabao, aur kuch hatana ho toh phir paint karo, ya 'Undo' dabao."
            }
        }

        btnResetZoom.setOnClickListener { logoRemoverPreview.resetZoom() }

        btnClearMask.setOnClickListener {
            logoRemoverPreview.clearMask()
            tvStatus.text = "Red paint clear ho gaya. Dobara ungli se paint karo."
        }

        btnUndoRmPhoto.setOnClickListener {
            if (rmPhotoHistory.isNotEmpty()) {
                val prev = rmPhotoHistory.removeLast()
                currentRmPhoto = prev
                logoRemoverPreview.clearMask()
                logoRemoverPreview.previewBitmap = prev
                tvStatus.text = "Pichla step wapas aa gaya (Undo)."
            } else {
                val orig = originalRmPhoto ?: return@setOnClickListener
                currentRmPhoto = orig
                logoRemoverPreview.clearMask()
                logoRemoverPreview.previewBitmap = orig
                tvStatus.text = "Original photo wapas aa gaya."
            }
        }

        btnMerge.setOnClickListener { startMergeService() }
        btnStartCut.setOnClickListener { startCutService() }
        btnStartOverlay.setOnClickListener { startOverlayService() }
        btnStartRemoveLogo.setOnClickListener { startRemoveLogoSave() }

        btnCancel.setOnClickListener {
            val stopIntent = Intent(this, MergeService::class.java).apply { action = MergeService.ACTION_CANCEL }
            startService(stopIntent)
        }
        btnPlayOutput.setOnClickListener {
            playInlineVideo(lastSavedName, lastSavedUri, lastSavedPath)
        }

        requestNotificationPermissionIfNeeded()
        observeMergeStatus()
    }

    override fun onPause() {
        super.onPause()
        playerHandler.removeCallbacks(playerTick)
        inlinePlayer.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        playerHandler.removeCallbacks(playerTick)
        inlinePlayer.stop()
    }

    private fun switchTab(idx: Int) {
        activeTab = idx
        val sections = listOf(sectionMerge, sectionCut, sectionOverlay, sectionRemoveLogo)
        sections.forEachIndexed { i, v ->
            if (i == idx) {
                v.alpha = 0f
                v.visibility = View.VISIBLE
                v.animate().alpha(1f).setDuration(160L).start()
            } else {
                v.visibility = View.GONE
            }
        }

        btnSetCutStart.visibility = if (idx == 1 && inlinePlayerCard.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        btnSetCutEnd.visibility = if (idx == 1 && inlinePlayerCard.visibility == View.VISIBLE) View.VISIBLE else View.GONE

        val tabs = listOf(btnTabMerge, btnTabCut, btnTabOverlay, btnTabRemoveLogo)
        tabs.forEachIndexed { i, b ->
            val active = (i == idx)
            b.backgroundTintList = android.content.res.ColorStateList.valueOf(
                if (active) Color.parseColor("#FFFFFF") else Color.parseColor("#121217")
            )
            val fg = if (active) Color.parseColor("#09090B") else Color.parseColor("#71717A")
            b.setTextColor(fg)
            if (b is com.google.android.material.button.MaterialButton) {
                b.iconTint = android.content.res.ColorStateList.valueOf(fg)
            }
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
                btnStartRemoveLogo.isEnabled = !st.running
                btnCancel.visibility = if (st.running) View.VISIBLE else View.GONE
                progressBar.visibility = if (st.running || st.isDone) View.VISIBLE else View.GONE
                progressBar.progress = st.progress
                tvStatus.text = st.message

                if (st.isDone && (st.outputUri != null || st.outputPath != null)) {
                    lastSavedUri = st.outputUri?.let { Uri.parse(it) }
                    lastSavedPath = st.outputPath
                    lastSavedName = st.outputName ?: "Saved Video"
                    btnPlayOutput.visibility = View.VISIBLE

                    if (st.jobType == "cut") {
                        lastCutUri = lastSavedUri
                        lastCutPath = lastSavedPath
                        lastCutName = lastSavedName
                        btnPlayCutOutput.visibility = View.VISIBLE
                    }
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

    private fun startRemoveLogoSave() {
        val photo = currentRmPhoto
        if (photo != null) {
            val outName = FormatUtils.sanitizeFileName(etRmOutputName.text.toString(), ".jpg")
            tvStatus.text = "Clean Photo Gallery me save ho raha hai..."
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    saveBitmapToGallery(photo, outName)
                }
                tvStatus.text = "Saved! Gallery (Pictures/CleanPhotos/$outName) me save ho gaya."
                Toast.makeText(this@MainActivity, "Photo Gallery me save ho gaya!", Toast.LENGTH_LONG).show()
            }
            return
        }

        val video = selectedRmVideo
        if (video == null) {
            Toast.makeText(this, "Pehle Video ya Photo select karo!", Toast.LENGTH_SHORT).show()
            return
        }

        MergeState.pendingRemoveLogo = RemoveLogoConfig(
            videoItem = video,
            xFrac = logoRemoverPreview.boxXFrac,
            yFrac = logoRemoverPreview.boxYFrac,
            wFrac = logoRemoverPreview.boxWFrac,
            hFrac = logoRemoverPreview.boxHFrac
        )
        val intent = Intent(this, MergeService::class.java).apply {
            action = MergeService.ACTION_REMOVE_LOGO
            putExtra(MergeService.EXTRA_OUTPUT_NAME, FormatUtils.sanitizeFileName(etRmOutputName.text.toString(), ".mp4"))
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun saveBitmapToGallery(bmp: Bitmap, fileName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CleanPhotos")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            contentResolver.openOutputStream(uri)?.use { os ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 96, os)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "CleanPhotos")
            dir.mkdirs()
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 96, fos)
            }
            MediaScannerConnection.scanFile(this, arrayOf(outFile.absolutePath), arrayOf("image/jpeg"), null)
        }
    }

    private fun updateStats() {
        val totalDur = queue.sumOf { it.durationSec }
        val totalSize = queue.sumOf { it.sizeBytes }
        tvStats.text =
            "${queue.size} Video  •  ${FormatUtils.formatDuration(totalDur)}  •  ${FormatUtils.formatSize(totalSize)}"
        tvEmptyQueueHint.visibility = if (queue.isEmpty()) View.VISIBLE else View.GONE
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
