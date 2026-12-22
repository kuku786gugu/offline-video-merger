package com.offline.videomerger

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.arthenica.ffmpegkit.StatisticsCallback
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

class MergeService : Service() {

    companion object {
        const val CHANNEL_ID = "offline_video_merger_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START = "ACTION_START"
        const val ACTION_CUT = "ACTION_CUT"
        const val ACTION_OVERLAY = "ACTION_OVERLAY"
        const val ACTION_REMOVE_LOGO = "ACTION_REMOVE_LOGO"
        const val ACTION_CANCEL = "ACTION_CANCEL"
        const val EXTRA_OUTPUT_NAME = "EXTRA_OUTPUT_NAME"
        const val EXTRA_MODE = "EXTRA_MODE"
        const val EXTRA_RESOLUTION = "EXTRA_RESOLUTION"
        const val EXTRA_START_SEC = "EXTRA_START_SEC"
        const val EXTRA_END_SEC = "EXTRA_END_SEC"
        const val EXTRA_CUT_FAST = "EXTRA_CUT_FAST"
    }

    private val executor = Executors.newSingleThreadExecutor()
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var cancelled = false
    @Volatile
    private var lastUiUpdateMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelled = true
                FFmpegKit.cancel()
                MergeState.update(MergeStatus(running = false, progress = 0, message = "Process cancel kar diya gaya."))
                stopSelf()
            }

            ACTION_START -> {
                cancelled = false
                val outName = FormatUtils.sanitizeFileName(intent.getStringExtra(EXTRA_OUTPUT_NAME) ?: "Merged_Video.mp4")
                val mode = intent.getStringExtra(EXTRA_MODE) ?: "auto"
                val resolution = intent.getStringExtra(EXTRA_RESOLUTION) ?: "match"
                val items = MergeState.pendingItems.toList()

                startForeground(NOTIF_ID, buildNotification("Videos merge ho rahi hain...", 0))
                acquireWakeLock()
                executor.execute { runMerge(items, outName, mode, resolution) }
            }

            ACTION_CUT -> {
                cancelled = false
                val outName = FormatUtils.sanitizeFileName(intent.getStringExtra(EXTRA_OUTPUT_NAME) ?: "Cut_Video.mp4")
                val startSec = intent.getDoubleExtra(EXTRA_START_SEC, 0.0)
                val endSec = intent.getDoubleExtra(EXTRA_END_SEC, 0.0)
                val fastCut = intent.getBooleanExtra(EXTRA_CUT_FAST, true)
                val item = MergeState.pendingCutItem

                startForeground(NOTIF_ID, buildNotification("Video cut ho rahi hai...", 0))
                acquireWakeLock()
                executor.execute { runCut(item, outName, startSec, endSec, fastCut) }
            }

            ACTION_OVERLAY -> {
                cancelled = false
                val outName = FormatUtils.sanitizeFileName(intent.getStringExtra(EXTRA_OUTPUT_NAME) ?: "Branded_Video.mp4")
                val cfg = MergeState.pendingOverlay

                startForeground(NOTIF_ID, buildNotification("Logo/Text apply ho raha hai...", 0))
                acquireWakeLock()
                executor.execute { runOverlay(cfg, outName) }
            }

            ACTION_REMOVE_LOGO -> {
                cancelled = false
                val outName = FormatUtils.sanitizeFileName(intent.getStringExtra(EXTRA_OUTPUT_NAME) ?: "Clean_NoLogo.mp4")
                val cfg = MergeState.pendingRemoveLogo

                startForeground(NOTIF_ID, buildNotification("Logo remove ho raha hai...", 0))
                acquireWakeLock()
                executor.execute { runRemoveLogo(cfg, outName) }
            }
        }
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OfflineVideoMerger::WakeLock")
        wakeLock?.acquire(12 * 60 * 60 * 1000L)
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun normVideoCodec(c: String): String {
        return when (c.lowercase(Locale.US).trim()) {
            "h264", "avc", "avc1", "avc3" -> "h264"
            "hevc", "h265", "hev1", "hvc1" -> "hevc"
            "vp9", "vp09" -> "vp9"
            "mpeg4", "mp4v" -> "mpeg4"
            else -> c.lowercase(Locale.US).trim()
        }
    }

    private fun normAudioCodec(c: String): String {
        return when (c.lowercase(Locale.US).trim()) {
            "aac", "mp4a" -> "aac"
            "mp3", "mp4a.69" -> "mp3"
            else -> c.lowercase(Locale.US).trim()
        }
    }

    private fun canFastCopy(items: List<VideoItem>): Boolean {
        if (items.size < 2) return true
        val ref = items[0]
        val refV = normVideoCodec(ref.vCodec)
        val refA = normAudioCodec(ref.aCodec)
        return items.drop(1).all {
            val sameRes = (it.width == ref.width && it.height == ref.height)
            val sameV = (refV.isEmpty() && normVideoCodec(it.vCodec).isEmpty()) || (normVideoCodec(it.vCodec) == refV)
            val sameAudioFlag = (it.hasAudio == ref.hasAudio)
            val sameAudioSpec = !it.hasAudio || (normAudioCodec(it.aCodec) == refA && (it.aRate == ref.aRate || it.aRate.isEmpty() || ref.aRate.isEmpty()))
            sameRes && sameV && sameAudioFlag && sameAudioSpec
        }
    }

    private fun canVideoCopyAudioFix(items: List<VideoItem>): Boolean {
        if (items.size < 2) return false
        val ref = items[0]
        val refV = normVideoCodec(ref.vCodec)
        if (refV.isEmpty() || ref.width <= 0 || ref.height <= 0) return false
        val sameVideo = items.drop(1).all {
            normVideoCodec(it.vCodec) == refV && it.width == ref.width && it.height == ref.height
        }
        val uniformAudioPresence = items.all { it.hasAudio } || items.none { it.hasAudio }
        val allHaveRealPath = items.all {
            val rp = it.realPath ?: PathResolver.resolveRealPath(this, it.uri)
            rp != null && File(rp).canRead()
        }
        return sameVideo && uniformAudioPresence && allHaveRealPath
    }

    private fun resolveTargetRes(preset: String, first: VideoItem): Pair<Int, Int> {
        return when (preset) {
            "1080p" -> 1920 to 1080
            "720p" -> 1280 to 720
            "1080p_v" -> 1080 to 1920
            "720p_v" -> 720 to 1280
            else -> {
                val w = (if (first.width > 0) first.width else 1280) and -2
                val h = (if (first.height > 0) first.height else 720) and -2
                w to h
            }
        }
    }

    private fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        dir.mkdirs()
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ".mp4"
        var candidate = File(dir, fileName)
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_${counter}$ext")
            counter++
        }
        return candidate
    }

    private fun createMuxerPublicTarget(fileName: String): Triple<Uri?, File?, ParcelFileDescriptor?> {
        if (hasAllFilesAccess() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MergedVideos")
            val outFile = uniqueFile(dir, fileName)
            return Triple(null, outFile, null)
        }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MergedVideos")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Public Movies/MergedVideos me file create nahi ho payi.")
        val pfd = contentResolver.openFileDescriptor(uri, "rw")
            ?: throw IllegalStateException("MediaStore file descriptor open nahi hua.")
        return Triple(uri, null, pfd)
    }

    private fun createOutputDestination(fileName: String): Triple<Uri?, File?, String> {
        if (hasAllFilesAccess()) {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MergedVideos")
            val outFile = uniqueFile(dir, fileName)
            return Triple(null, outFile, outFile.absolutePath)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MergedVideos")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Output file create nahi ho payi.")
            val safOut = FFmpegKitConfig.getSafParameterForWrite(this, uri)
            Triple(uri, null, safOut)
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MergedVideos")
            val outFile = uniqueFile(dir, fileName)
            Triple(null, outFile, outFile.absolutePath)
        }
    }

    private fun finalizeOutput(uri: Uri?, file: File?, failed: Boolean) {
        if (file != null) {
            if (failed) {
                file.delete()
            } else {
                MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), arrayOf("video/mp4"), null)
            }
            return
        }
        if (uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (failed) {
                contentResolver.delete(uri, null, null)
            } else {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                contentResolver.update(uri, values, null, null)
            }
        }
    }

    private fun resolveInput(item: VideoItem): String {
        val rp = item.realPath ?: PathResolver.resolveRealPath(this, item.uri)
        return if (rp != null && File(rp).canRead()) {
            rp
        } else {
            FFmpegKitConfig.getSafParameterForRead(this, item.uri)
        }
    }

    private fun updateNotifSafely(msg: String, pct: Int) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(msg, pct))
        } catch (_: Exception) {
        }
    }

    private fun executeFfmpeg(
        args: List<String>,
        modeLabel: String,
        jobType: String,
        totalDurationMs: Long,
        outName: String,
        outUri: Uri?,
        outFile: File?,
        tempFiles: List<File>,
        hintOnFail: String
    ) {
        val startTimeMs = System.currentTimeMillis()
        lastUiUpdateMs = 0L
        MergeState.update(MergeStatus(running = true, progress = 0, jobType = jobType, message = "Start ho gaya ($modeLabel)..."))

        val session = FFmpegKit.executeWithArgumentsAsync(
            args.toTypedArray(),
            { completedSession ->
                val rc = completedSession.returnCode
                tempFiles.forEach { it.delete() }
                releaseWakeLock()

                if (cancelled || ReturnCode.isCancel(rc)) {
                    finalizeOutput(outUri, outFile, failed = true)
                    MergeState.update(MergeStatus(running = false, progress = 0, message = "Process cancel kar diya gaya."))
                } else if (ReturnCode.isSuccess(rc)) {
                    finalizeOutput(outUri, outFile, failed = false)
                    val secs = (System.currentTimeMillis() - startTimeMs) / 1000
                    val savedName = outFile?.name ?: outName
                    MergeState.update(
                        MergeStatus(
                            running = false,
                            progress = 100,
                            isDone = true,
                            jobType = jobType,
                            outputUri = outUri?.toString(),
                            outputPath = outFile?.absolutePath,
                            outputName = savedName,
                            message = "Saved! Gallery & Movies/MergedVideos/$savedName (${secs}s)."
                        )
                    )
                } else {
                    finalizeOutput(outUri, outFile, failed = true)
                    val errTail = completedSession.allLogsAsString?.trim()?.lines()?.takeLast(2)?.joinToString(" | ") ?: rc.toString()
                    MergeState.update(
                        MergeStatus(
                            running = false,
                            progress = 0,
                            isError = true,
                            message = "Fail ho gaya$hintOnFail. Log: $errTail"
                        )
                    )
                }
                stopSelf()
            },
            { /* log callback */ },
            StatisticsCallback { stats ->
                val now = System.currentTimeMillis()
                if (now - lastUiUpdateMs < 900L) return@StatisticsCallback
                lastUiUpdateMs = now
                val curMs = stats.time.toLong().coerceAtLeast(0L)
                val pct = if (totalDurationMs > 0) ((curMs * 100) / totalDurationMs).toInt().coerceIn(0, 99) else 0
                val msg = "$modeLabel: $pct% • ${FormatUtils.formatDuration(curMs / 1000.0)} / ${FormatUtils.formatDuration(totalDurationMs / 1000.0)}"
                MergeState.update(MergeStatus(running = true, progress = pct, jobType = jobType, message = msg))
                updateNotifSafely(msg, pct)
            }
        )
        session.sessionId
    }

    private fun runMerge(items: List<VideoItem>, outName: String, mode: String, resolution: String) {
        if (items.isEmpty()) {
            MergeState.update(MergeStatus(running = false, isError = true, message = "Kam se kam 1 video chuno."))
            stopSelf()
            return
        }

        val tryTier1Fast = when (mode) {
            "fast" -> true
            "universal" -> false
            else -> resolution == "match" && canFastCopy(items)
        }

        // TIER 1: Instant Native Fast Copy (5-15 seconds, 0% quality loss!)
        if (tryTier1Fast) {
            val startTimeMs = System.currentTimeMillis()
            var outUri: Uri? = null
            var outFile: File? = null
            var pfd: ParcelFileDescriptor? = null
            var tier1Succeeded = false
            try {
                val target = createMuxerPublicTarget(outName)
                outUri = target.first
                outFile = target.second
                pfd = target.third

                MergeState.update(MergeStatus(running = true, progress = 0, jobType = "merge", message = "⚡ Instant Fast Merge start..."))
                FastMp4Merger.merge(
                    context = this,
                    items = items,
                    outputPath = outFile?.absolutePath,
                    outputFd = pfd?.fileDescriptor,
                    isCancelled = { cancelled },
                    onProgress = { pct, curMs, totMs ->
                        val msg = "⚡ Fast Merge: $pct% • ${FormatUtils.formatDuration(curMs / 1000.0)} / ${FormatUtils.formatDuration(totMs / 1000.0)}"
                        MergeState.update(MergeStatus(running = true, progress = pct, jobType = "merge", message = msg))
                        updateNotifSafely(msg, pct)
                    }
                )
                try { pfd?.close() } catch (_: Exception) {}
                pfd = null
                finalizeOutput(outUri, outFile, failed = false)
                releaseWakeLock()
                val secs = (System.currentTimeMillis() - startTimeMs) / 1000
                val savedName = outFile?.name ?: outName
                MergeState.update(
                    MergeStatus(
                        running = false,
                        progress = 100,
                        isDone = true,
                        jobType = "merge",
                        outputUri = outUri?.toString(),
                        outputPath = outFile?.absolutePath,
                        outputName = savedName,
                        message = "✅ Saved! Gallery & Movies/MergedVideos/$savedName (${secs}s me complete!)"
                    )
                )
                tier1Succeeded = true
            } catch (e: InterruptedException) {
                try { pfd?.close() } catch (_: Exception) {}
                finalizeOutput(outUri, outFile, failed = true)
                releaseWakeLock()
                MergeState.update(MergeStatus(running = false, progress = 0, message = "Merge cancel kar diya gaya."))
                stopSelf()
                return
            } catch (e: Exception) {
                try { pfd?.close() } catch (_: Exception) {}
                finalizeOutput(outUri, outFile, failed = true)
                MergeState.update(
                    MergeStatus(
                        running = true,
                        progress = 2,
                        jobType = "merge",
                        message = "Alag size/format mila (${e.message}) — Fast Universal auto start..."
                    )
                )
                // In Auto mode: silently cascade to Tier 2 or Tier 3 instead of failing!
            }
            if (tier1Succeeded) {
                stopSelf()
                return
            }
        }

        // TIER 1.5: HARDWARE GPU SMART PATCH MERGE!
        // When merging a long H.264 video (e.g. 35m 1080p) + short mismatched clip (e.g. 10s 720p),
        // ONLY transcodes the short mismatched clip on Samsung's Hardware GPU (2-3 sec), then Fast-Copy merges!
        if (mode != "universal" && resolution == "match" && items.size >= 2) {
            val dominant = items.maxByOrNull { it.durationSec }
            if (dominant != null && normVideoCodec(dominant.vCodec) == "h264" && dominant.width > 0 && dominant.height > 0) {
                val targetW = dominant.width and -2
                val targetH = dominant.height and -2
                val mismatchedIndices = items.indices.filter { i ->
                    val it = items[i]
                    normVideoCodec(it.vCodec) != "h264" || it.width != targetW || it.height != targetH
                }
                val mismatchedDur = mismatchedIndices.sumOf { items[it].durationSec.coerceAtLeast(1.0) }
                val totalDurSec = items.sumOf { it.durationSec.coerceAtLeast(1.0) }
                // Run Smart Patch if at least 1 clip matches dominant AND mismatched clips are <= 60% of total
                if (mismatchedIndices.isNotEmpty() && mismatchedIndices.size < items.size && mismatchedDur <= totalDurSec * 0.65) {
                    val startTimeMs = System.currentTimeMillis()
                    val tempPatchedFiles = mutableListOf<File>()
                    var outUri: Uri? = null
                    var outFile: File? = null
                    var pfd: ParcelFileDescriptor? = null
                    var patchSuccess = false
                    val patchedItems = items.toMutableList()
                    try {
                        for ((stepIdx, clipIdx) in mismatchedIndices.withIndex()) {
                            if (cancelled) throw InterruptedException("Cancelled")
                            val clip = items[clipIdx]
                            val tempOut = File(cacheDir, "gpu_patch_${System.currentTimeMillis()}_$clipIdx.mp4")
                            tempPatchedFiles.add(tempOut)
                            MergeState.update(
                                MergeStatus(
                                    running = true,
                                    progress = 5,
                                    jobType = "merge",
                                    message = "GPU Smart Patch (${stepIdx + 1}/${mismatchedIndices.size}): ${clip.name} -> ${targetW}x${targetH}..."
                                )
                            )
                            HardwareGpuTranscoder.transcodeToMatch(
                                context = this,
                                inputUri = clip.uri,
                                targetW = targetW,
                                targetH = targetH,
                                outputFile = tempOut,
                                isCancelled = { cancelled },
                                onProgress = { pct ->
                                    val uiPct = (5 + (pct * 35) / 100).coerceIn(5, 40)
                                    MergeState.update(
                                        MergeStatus(
                                            running = true,
                                            progress = uiPct,
                                            jobType = "merge",
                                            message = "GPU Smart Patch: $pct% (${clip.name})..."
                                        )
                                    )
                                }
                            )
                            patchedItems[clipIdx] = clip.copy(
                                uriString = Uri.fromFile(tempOut).toString(),
                                realPath = tempOut.absolutePath,
                                width = targetW,
                                height = targetH,
                                vCodec = "h264",
                                aCodec = "aac"
                            )
                        }

                        // Now Fast-Copy merge the untouched long video + GPU-patched short clip!
                        val target = createMuxerPublicTarget(outName)
                        outUri = target.first
                        outFile = target.second
                        pfd = target.third

                        MergeState.update(
                            MergeStatus(
                                running = true,
                                progress = 42,
                                jobType = "merge",
                                message = "Fast Copy joda ja raha hai (0% Loss)..."
                            )
                        )
                        FastMp4Merger.merge(
                            context = this,
                            items = patchedItems,
                            outputPath = outFile?.absolutePath,
                            outputFd = pfd?.fileDescriptor,
                            isCancelled = { cancelled },
                            onProgress = { pct, curMs, totMs ->
                                val uiPct = (42 + (pct * 57) / 100).coerceIn(42, 99)
                                val msg = "GPU Smart Merge: $uiPct% • ${FormatUtils.formatDuration(curMs / 1000.0)} / ${FormatUtils.formatDuration(totMs / 1000.0)}"
                                MergeState.update(MergeStatus(running = true, progress = uiPct, jobType = "merge", message = msg))
                                updateNotifSafely(msg, uiPct)
                            }
                        )
                        try { pfd?.close() } catch (_: Exception) {}
                        pfd = null
                        finalizeOutput(outUri, outFile, failed = false)
                        releaseWakeLock()
                        val secs = (System.currentTimeMillis() - startTimeMs) / 1000
                        val savedName = outFile?.name ?: outName
                        MergeState.update(
                            MergeStatus(
                                running = false,
                                progress = 100,
                                isDone = true,
                                jobType = "merge",
                                outputUri = outUri?.toString(),
                                outputPath = outFile?.absolutePath,
                                outputName = savedName,
                                message = "Saved! Gallery & Movies/MergedVideos/$savedName (${secs}s GPU Smart Merge!)"
                            )
                        )
                        patchSuccess = true
                    } catch (e: InterruptedException) {
                        try { pfd?.close() } catch (_: Exception) {}
                        finalizeOutput(outUri, outFile, failed = true)
                        releaseWakeLock()
                        MergeState.update(MergeStatus(running = false, progress = 0, message = "Merge cancel kar diya gaya."))
                        tempPatchedFiles.forEach { it.delete() }
                        stopSelf()
                        return
                    } catch (_: Exception) {
                        try { pfd?.close() } catch (_: Exception) {}
                        finalizeOutput(outUri, outFile, failed = true)
                        // If FastMp4Merger rejected only due to audio rate mismatch, try FFmpeg Video-Copy (-c:v copy)!
                        val allReadable = patchedItems.all {
                            val rp = it.realPath ?: PathResolver.resolveRealPath(this, it.uri)
                            rp != null && File(rp).canRead()
                        }
                        if (allReadable && !cancelled) {
                            val listFile = File(cacheDir, "smart_concat_${System.currentTimeMillis()}.txt")
                            try {
                                val sb = StringBuilder()
                                for (pi in patchedItems) {
                                    val rp = pi.realPath ?: PathResolver.resolveRealPath(this, pi.uri)!!
                                    sb.append("file '").append(rp.replace("'", "'\\''")).append("'\n")
                                }
                                listFile.writeText(sb.toString())
                                val (cUri, cFile, outTarget) = createOutputDestination(outName)
                                val totMs = (patchedItems.sumOf { it.durationSec.coerceAtLeast(0.0) } * 1000.0).toLong()
                                val vCopyArgs = listOf(
                                    "-y", "-loglevel", "error",
                                    "-f", "concat", "-safe", "0", "-i", listFile.absolutePath,
                                    "-c:v", "copy", "-c:a", "aac", "-ar", "48000", "-ac", "2", "-b:a", "128k",
                                    "-movflags", "+faststart", "-f", "mp4", outTarget
                                )
                                executeFfmpeg(
                                    args = vCopyArgs,
                                    modeLabel = "GPU Smart Video-Copy",
                                    jobType = "merge",
                                    totalDurationMs = totMs,
                                    outName = outName,
                                    outUri = cUri,
                                    outFile = cFile,
                                    tempFiles = tempPatchedFiles + listFile,
                                    hintOnFail = ""
                                )
                                return
                            } catch (_: Exception) {
                                listFile.delete()
                            }
                        }
                    } finally {
                        tempPatchedFiles.forEach { it.delete() }
                    }
                    if (patchSuccess) {
                        stopSelf()
                        return
                    }
                }
            }
        }

        val totalDurationMs = (items.sumOf { it.durationSec.coerceAtLeast(0.0) } * 1000.0).toLong()

        // TIER 2: Turbo Video-Copy + Audio-Fix (10x-20x faster than Universal, 0% video loss!)
        if (mode != "universal" && resolution == "match" && canVideoCopyAudioFix(items)) {
            var outUri: Uri? = null
            var outFile: File? = null
            val listFile = File(cacheDir, "concat_${System.currentTimeMillis()}.txt")
            try {
                val sb = StringBuilder()
                for (item in items) {
                    val rp = item.realPath ?: PathResolver.resolveRealPath(this, item.uri)!!
                    val escaped = rp.replace("'", "'\\''")
                    sb.append("file '").append(escaped).append("'\n")
                }
                listFile.writeText(sb.toString())

                val (createdUri, createdFile, outTarget) = createOutputDestination(outName)
                outUri = createdUri
                outFile = createdFile

                val args = mutableListOf(
                    "-y", "-loglevel", "error",
                    "-f", "concat", "-safe", "0", "-i", listFile.absolutePath,
                    "-c:v", "copy"
                )
                if (items.all { it.hasAudio }) {
                    args.addAll(listOf("-c:a", "aac", "-ar", "48000", "-ac", "2", "-b:a", "128k"))
                } else {
                    args.add("-an")
                }
                args.addAll(listOf("-movflags", "+faststart", "-f", "mp4", outTarget))

                executeFfmpeg(
                    args = args,
                    modeLabel = "⚡ Turbo Video-Copy",
                    jobType = "merge",
                    totalDurationMs = totalDurationMs,
                    outName = outName,
                    outUri = outUri,
                    outFile = outFile,
                    tempFiles = listOf(listFile),
                    hintOnFail = " (Settings me Universal try karo)"
                )
                return
            } catch (_: Exception) {
                listFile.delete()
                finalizeOutput(outUri, outFile, failed = true)
                // Fall through to Tier 3 Fast Universal
            }
        }

        // TIER 3: Optimized Fast Universal Mode (skips scale/pad when size matches + fast mpeg4 flags)
        var outUri: Uri? = null
        var outFile: File? = null

        try {
            val (createdUri, createdFile, outTarget) = createOutputDestination(outName)
            outUri = createdUri
            outFile = createdFile

            val inputs = items.map { resolveInput(it) }
            val (tw, th) = resolveTargetRes(resolution, items[0])
            val args = mutableListOf("-y", "-loglevel", "error", "-threads", "0")
            for (inp in inputs) {
                args.add("-i")
                args.add(inp)
            }

            val filterParts = mutableListOf<String>()
            val concatInputs = StringBuilder()

            items.forEachIndexed { idx, item ->
                if (item.width == tw && item.height == th) {
                    filterParts.add("[$idx:v]fps=30,setsar=1,format=yuv420p[v$idx]")
                } else {
                    filterParts.add(
                        "[$idx:v]scale=$tw:$th:flags=fast_bilinear:force_original_aspect_ratio=decrease," +
                            "pad=$tw:$th:(ow-iw)/2:(oh-ih)/2:black,fps=30,setsar=1,format=yuv420p[v$idx]"
                    )
                }
                if (item.hasAudio) {
                    filterParts.add("[$idx:a]aresample=44100,aformat=sample_fmts=fltp:channel_layouts=stereo[a$idx]")
                } else {
                    val dur = item.durationSec.coerceAtLeast(0.1)
                    filterParts.add("anullsrc=channel_layout=stereo:sample_rate=44100,atrim=duration=${String.format(Locale.US, "%.3f", dur)}[a$idx]")
                }
                concatInputs.append("[v$idx][a$idx]")
            }

            filterParts.add("${concatInputs}concat=n=${items.size}:v=1:a=1[outv][outa]")
            args.addAll(
                listOf(
                    "-filter_complex", filterParts.joinToString(";"),
                    "-map", "[outv]",
                    "-map", "[outa]",
                    "-r", "30",
                    "-c:v", "mpeg4",
                    "-q:v", "6",
                    "-bf", "0",
                    "-mbd", "0",
                    "-cmp", "0",
                    "-subcmp", "0",
                    "-threads", "0",
                    "-c:a", "aac",
                    "-b:a", "128k",
                    "-f", "mp4",
                    outTarget
                )
            )

            executeFfmpeg(
                args = args,
                modeLabel = "Fast Universal (${tw}x${th})",
                jobType = "merge",
                totalDurationMs = totalDurationMs,
                outName = outName,
                outUri = outUri,
                outFile = outFile,
                tempFiles = emptyList(),
                hintOnFail = ""
            )
        } catch (e: Exception) {
            finalizeOutput(outUri, outFile, failed = true)
            releaseWakeLock()
            MergeState.update(MergeStatus(running = false, isError = true, message = "Error: ${e.message}"))
            stopSelf()
        }
    }

    private fun runCut(item: VideoItem?, outName: String, startSec: Double, endSec: Double, fastCut: Boolean) {
        if (item == null) {
            MergeState.update(MergeStatus(running = false, isError = true, message = "Pehle video select karo."))
            stopSelf()
            return
        }
        val durationSec = endSec - startSec
        if (durationSec <= 0.0) {
            MergeState.update(MergeStatus(running = false, isError = true, message = "End Time, Start Time se zyada hona chahiye!"))
            stopSelf()
            return
        }

        var outUri: Uri? = null
        var outFile: File? = null
        try {
            val (createdUri, createdFile, outTarget) = createOutputDestination(outName)
            outUri = createdUri
            outFile = createdFile

            val inputPath = resolveInput(item)
            val startStr = String.format(Locale.US, "%.3f", startSec)
            val durStr = String.format(Locale.US, "%.3f", durationSec)

            val args = if (fastCut) {
                listOf("-y", "-loglevel", "error", "-ss", startStr, "-i", inputPath, "-t", durStr, "-c", "copy", "-avoid_negative_ts", "make_zero", "-f", "mp4", outTarget)
            } else {
                listOf("-y", "-loglevel", "error", "-ss", startStr, "-i", inputPath, "-t", durStr, "-r", "30", "-c:v", "mpeg4", "-q:v", "5", "-bf", "0", "-mbd", "0", "-threads", "0", "-c:a", "aac", "-b:a", "192k", "-f", "mp4", outTarget)
            }

            executeFfmpeg(
                args = args,
                modeLabel = if (fastCut) "Fast Cut (0% Loss)" else "Safe Cut",
                jobType = "cut",
                totalDurationMs = (durationSec * 1000.0).toLong(),
                outName = outName,
                outUri = outUri,
                outFile = outFile,
                tempFiles = emptyList(),
                hintOnFail = if (fastCut) " (Safe Cut try karein)" else ""
            )
        } catch (e: Exception) {
            finalizeOutput(outUri, outFile, failed = true)
            releaseWakeLock()
            MergeState.update(MergeStatus(running = false, isError = true, message = "Error: ${e.message}"))
            stopSelf()
        }
    }

    private fun bounceExpr(speed: Int, axisMax: String, offsetPhase: Double): String {
        val p = String.format(Locale.US, "%.2f", offsetPhase)
        return "if(gt($axisMax,0),abs(mod(t*$speed+$p*($axisMax),2*($axisMax))-($axisMax)),0)"
    }

    private fun runOverlay(cfg: OverlayConfig?, outName: String) {
        if (cfg == null) {
            MergeState.update(MergeStatus(running = false, isError = true, message = "Video select karo."))
            stopSelf()
            return
        }
        if (cfg.logoRawPath == null && cfg.textRawPath == null) {
            MergeState.update(MergeStatus(running = false, isError = true, message = "Kam se kam Logo ya Text add karo."))
            stopSelf()
            return
        }

        var outUri: Uri? = null
        var outFile: File? = null
        val tempFiles = mutableListOf<File>()
        cfg.logoRawPath?.let { tempFiles.add(File(it)) }
        cfg.textRawPath?.let { tempFiles.add(File(it)) }

        try {
            val (createdUri, createdFile, outTarget) = createOutputDestination(outName)
            outUri = createdUri
            outFile = createdFile

            val videoPath = resolveInput(cfg.videoItem)
            val args = mutableListOf("-y", "-loglevel", "error", "-threads", "0", "-i", videoPath)

            var nextIdx = 1
            val logoIdx = if (cfg.logoRawPath != null && cfg.logoRawW > 0 && cfg.logoRawH > 0) {
                args.addAll(
                    listOf(
                        "-stream_loop", "-1",
                        "-f", "rawvideo",
                        "-pix_fmt", "rgba",
                        "-s", "${cfg.logoRawW}x${cfg.logoRawH}",
                        "-r", "30",
                        "-i", cfg.logoRawPath
                    )
                )
                nextIdx++
            } else -1

            val textIdx = if (cfg.textRawPath != null && cfg.textRawW > 0 && cfg.textRawH > 0) {
                args.addAll(
                    listOf(
                        "-stream_loop", "-1",
                        "-f", "rawvideo",
                        "-pix_fmt", "rgba",
                        "-s", "${cfg.textRawW}x${cfg.textRawH}",
                        "-r", "30",
                        "-i", cfg.textRawPath
                    )
                )
                nextIdx++
            } else -1

            val filters = mutableListOf<String>()
            var curStream = "[0:v]"

            if (logoIdx != -1) {
                val xExpr = String.format(Locale.US, "W*%.4f", cfg.logoXFraction)
                val yExpr = String.format(Locale.US, "H*%.4f", cfg.logoYFraction)
                val nextLabel = if (textIdx != -1) "[vlg]" else "[outv]"
                filters.add("${curStream}[$logoIdx:v]overlay=x='$xExpr':y='$yExpr':shortest=1$nextLabel")
                curStream = nextLabel
            }

            if (textIdx != -1) {
                val xExpr = if (cfg.moveSpeedPxPerSec > 0) {
                    bounceExpr((cfg.moveSpeedPxPerSec * 0.92).toInt().coerceAtLeast(15), "W-w", cfg.textXFraction.toDouble())
                } else {
                    String.format(Locale.US, "W*%.4f", cfg.textXFraction)
                }
                val yExpr = if (cfg.moveSpeedPxPerSec > 0) {
                    bounceExpr((cfg.moveSpeedPxPerSec * 0.68).toInt().coerceAtLeast(15), "H-h", cfg.textYFraction.toDouble())
                } else {
                    String.format(Locale.US, "H*%.4f", cfg.textYFraction)
                }
                filters.add("${curStream}[$textIdx:v]overlay=x='$xExpr':y='$yExpr':shortest=1[outv]")
            }

            args.addAll(
                listOf(
                    "-filter_complex", filters.joinToString(";"),
                    "-map", "[outv]",
                    "-map", "0:a?",
                    "-c:v", "mpeg4",
                    "-q:v", "4",
                    "-threads", "0",
                    "-c:a", "copy",
                    "-f", "mp4",
                    outTarget
                )
            )

            executeFfmpeg(
                args = args,
                modeLabel = if (cfg.moveSpeedPxPerSec > 0) "Carrom Overlay" else "Logo/Text Overlay",
                jobType = "overlay",
                totalDurationMs = (cfg.videoItem.durationSec * 1000.0).toLong(),
                outName = outName,
                outUri = outUri,
                outFile = outFile,
                tempFiles = tempFiles,
                hintOnFail = ""
            )
        } catch (e: Exception) {
            tempFiles.forEach { it.delete() }
            finalizeOutput(outUri, outFile, failed = true)
            releaseWakeLock()
            MergeState.update(MergeStatus(running = false, isError = true, message = "Error: ${e.message}"))
            stopSelf()
        }
    }

    private fun runRemoveLogo(cfg: RemoveLogoConfig?, outName: String) {
        if (cfg == null) {
            MergeState.update(MergeStatus(running = false, isError = true, message = "Video select karo."))
            stopSelf()
            return
        }

        var outUri: Uri? = null
        var outFile: File? = null
        try {
            val (createdUri, createdFile, outTarget) = createOutputDestination(outName)
            outUri = createdUri
            outFile = createdFile

            val videoPath = resolveInput(cfg.videoItem)
            val vw = if (cfg.videoItem.width > 0) cfg.videoItem.width else 1280
            val vh = if (cfg.videoItem.height > 0) cfg.videoItem.height else 720

            val bw = ((cfg.wFrac * vw).toInt().coerceIn(16, vw - 16)) and -2
            val bh = ((cfg.hFrac * vh).toInt().coerceIn(16, vh - 16)) and -2
            val bx = ((cfg.xFrac * vw).toInt().coerceIn(0, vw - bw)) and -2
            val by = ((cfg.yFrac * vh).toInt().coerceIn(0, vh - bh)) and -2

            val strip = 8
            val hasTop = by >= strip
            val hasBot = by + bh + strip <= vh
            val hasLeft = bx >= strip
            val hasRight = bx + bw + strip <= vw

            val filterComplex = when {
                hasTop && hasBot -> {
                    val topY = by - strip
                    val botY = by + bh
                    "[0:v]split=3[base][s1][s2];" +
                        "[s1]crop=$bw:$strip:$bx:$topY,scale=$bw:$bh:flags=bilinear[p1];" +
                        "[s2]crop=$bw:$strip:$bx:$botY,scale=$bw:$bh:flags=bilinear[p2];" +
                        "[p1][p2]blend=all_expr='A*(1-Y/H)+B*(Y/H)',gblur=sigma=4[patch];" +
                        "[base][patch]overlay=$bx:$by[outv]"
                }
                hasTop && hasLeft -> {
                    val topY = by - strip
                    val leftX = bx - strip
                    "[0:v]split=3[base][s1][s2];" +
                        "[s1]crop=$bw:$strip:$bx:$topY,scale=$bw:$bh:flags=bilinear[p1];" +
                        "[s2]crop=$strip:$bh:$leftX:$by,scale=$bw:$bh:flags=bilinear[p2];" +
                        "[p1][p2]blend=all_expr='(A+B)/2',gblur=sigma=4[patch];" +
                        "[base][patch]overlay=$bx:$by[outv]"
                }
                hasTop && hasRight -> {
                    val topY = by - strip
                    val rightX = bx + bw
                    "[0:v]split=3[base][s1][s2];" +
                        "[s1]crop=$bw:$strip:$bx:$topY,scale=$bw:$bh:flags=bilinear[p1];" +
                        "[s2]crop=$strip:$bh:$rightX:$by,scale=$bw:$bh:flags=bilinear[p2];" +
                        "[p1][p2]blend=all_expr='(A+B)/2',gblur=sigma=4[patch];" +
                        "[base][patch]overlay=$bx:$by[outv]"
                }
                hasBot && hasLeft -> {
                    val botY = by + bh
                    val leftX = bx - strip
                    "[0:v]split=3[base][s1][s2];" +
                        "[s1]crop=$bw:$strip:$bx:$botY,scale=$bw:$bh:flags=bilinear[p1];" +
                        "[s2]crop=$strip:$bh:$leftX:$by,scale=$bw:$bh:flags=bilinear[p2];" +
                        "[p1][p2]blend=all_expr='(A+B)/2',gblur=sigma=4[patch];" +
                        "[base][patch]overlay=$bx:$by[outv]"
                }
                hasBot && hasRight -> {
                    val botY = by + bh
                    val rightX = bx + bw
                    "[0:v]split=3[base][s1][s2];" +
                        "[s1]crop=$bw:$strip:$bx:$botY,scale=$bw:$bh:flags=bilinear[p1];" +
                        "[s2]crop=$strip:$bh:$rightX:$by,scale=$bw:$bh:flags=bilinear[p2];" +
                        "[p1][p2]blend=all_expr='(A+B)/2',gblur=sigma=4[patch];" +
                        "[base][patch]overlay=$bx:$by[outv]"
                }
                else -> {
                    "[0:v]split=2[base][s1];" +
                        "[s1]crop=$bw:$bh:$bx:$by,gblur=sigma=12[patch];" +
                        "[base][patch]overlay=$bx:$by[outv]"
                }
            }

            val args = listOf(
                "-y", "-loglevel", "error", "-threads", "0",
                "-i", videoPath,
                "-filter_complex", filterComplex,
                "-map", "[outv]",
                "-map", "0:a?",
                "-c:v", "mpeg4",
                "-q:v", "4",
                "-threads", "0",
                "-c:a", "copy",
                "-f", "mp4",
                outTarget
            )

            executeFfmpeg(
                args = args,
                modeLabel = "Smart Logo Removal",
                jobType = "rmlogo",
                totalDurationMs = (cfg.videoItem.durationSec * 1000.0).toLong(),
                outName = outName,
                outUri = outUri,
                outFile = outFile,
                tempFiles = emptyList(),
                hintOnFail = ""
            )
        } catch (e: Exception) {
            finalizeOutput(outUri, outFile, failed = true)
            releaseWakeLock()
            MergeState.update(MergeStatus(running = false, isError = true, message = "Error: ${e.message}"))
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Video Processing Progress", NotificationManager.IMPORTANCE_LOW)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String, progress: Int): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Offline Video Studio")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress, progress == 0)
            .build()
    }
}
