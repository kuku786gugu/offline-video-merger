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
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

class MergeService : Service() {

    companion object {
        const val CHANNEL_ID = "offline_video_merger_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START = "ACTION_START"
        const val ACTION_CUT = "ACTION_CUT"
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
                MergeState.update(
                    MergeStatus(
                        running = false,
                        progress = 0,
                        message = "Process cancel kar diya gaya."
                    )
                )
                stopSelf()
            }

            ACTION_START -> {
                cancelled = false
                val outName = FormatUtils.sanitizeFileName(
                    intent.getStringExtra(EXTRA_OUTPUT_NAME) ?: "Merged_Video.mp4"
                )
                val mode = intent.getStringExtra(EXTRA_MODE) ?: "auto"
                val resolution = intent.getStringExtra(EXTRA_RESOLUTION) ?: "match"
                val items = MergeState.pendingItems.toList()

                startForeground(NOTIF_ID, buildNotification("Videos merge ho rahi hain...", 0))
                acquireWakeLock()

                executor.execute {
                    runMerge(items, outName, mode, resolution)
                }
            }

            ACTION_CUT -> {
                cancelled = false
                val outName = FormatUtils.sanitizeFileName(
                    intent.getStringExtra(EXTRA_OUTPUT_NAME) ?: "Cut_Video.mp4"
                )
                val startSec = intent.getDoubleExtra(EXTRA_START_SEC, 0.0)
                val endSec = intent.getDoubleExtra(EXTRA_END_SEC, 0.0)
                val fastCut = intent.getBooleanExtra(EXTRA_CUT_FAST, true)
                val item = MergeState.pendingCutItem

                startForeground(NOTIF_ID, buildNotification("Video cut ho rahi hai...", 0))
                acquireWakeLock()

                executor.execute {
                    runCut(item, outName, startSec, endSec, fastCut)
                }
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

    private fun canFastCopy(items: List<VideoItem>): Boolean {
        if (items.size < 2) return true
        val ref = items[0]
        return items.drop(1).all {
            it.vCodec == ref.vCodec &&
                it.width == ref.width &&
                it.height == ref.height &&
                it.hasAudio == ref.hasAudio &&
                (!it.hasAudio || (it.aCodec == ref.aCodec && it.aRate == ref.aRate))
        }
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

    private fun createOutputDestination(fileName: String): Triple<Uri?, File?, String> {
        if (hasAllFilesAccess()) {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "MergedVideos"
            )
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
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "MergedVideos"
            )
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

    private fun executeFfmpeg(
        args: List<String>,
        modeLabel: String,
        totalDurationMs: Long,
        outName: String,
        outUri: Uri?,
        outFile: File?,
        listFile: File?,
        hintOnFail: String
    ) {
        val startTimeMs = System.currentTimeMillis()
        MergeState.update(
            MergeStatus(
                running = true,
                progress = 0,
                message = "Start ho gaya ($modeLabel)..."
            )
        )

        val session = FFmpegKit.executeWithArgumentsAsync(
            args.toTypedArray(),
            { completedSession ->
                val rc = completedSession.returnCode
                listFile?.delete()
                releaseWakeLock()

                if (cancelled || ReturnCode.isCancel(rc)) {
                    finalizeOutput(outUri, outFile, failed = true)
                    MergeState.update(
                        MergeStatus(
                            running = false,
                            progress = 0,
                            message = "Process cancel kar diya gaya."
                        )
                    )
                } else if (ReturnCode.isSuccess(rc)) {
                    finalizeOutput(outUri, outFile, failed = false)
                    val secs = (System.currentTimeMillis() - startTimeMs) / 1000
                    val savedName = outFile?.name ?: outName
                    MergeState.update(
                        MergeStatus(
                            running = false,
                            progress = 100,
                            isDone = true,
                            message = "Complete! Movies/MergedVideos/$savedName me save ho gaya (${secs}s)."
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
            com.arthenica.ffmpegkit.StatisticsCallback { stats ->
                val now = System.currentTimeMillis()
                if (now - lastUiUpdateMs < 900L) return@StatisticsCallback
                lastUiUpdateMs = now
                val curMs = stats.time.toLong().coerceAtLeast(0L)
                val pct = if (totalDurationMs > 0) {
                    ((curMs * 100) / totalDurationMs).toInt().coerceIn(0, 99)
                } else {
                    0
                }
                val msg =
                    "$modeLabel: $pct% • ${FormatUtils.formatDuration(curMs / 1000.0)} / ${FormatUtils.formatDuration(totalDurationMs / 1000.0)}"
                MergeState.update(MergeStatus(running = true, progress = pct, message = msg))
                try {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(msg, pct))
                } catch (_: Exception) {
                }
            }
        )
        session.sessionId
    }

    private fun runCut(item: VideoItem?, outName: String, startSec: Double, endSec: Double, fastCut: Boolean) {
        if (item == null) {
            MergeState.update(MergeStatus(running = false, isError = true, message = "Pehle cut karne ke liye video select karo."))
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
                listOf(
                    "-y",
                    "-loglevel", "error",
                    "-ss", startStr,
                    "-i", inputPath,
                    "-t", durStr,
                    "-c", "copy",
                    "-avoid_negative_ts", "make_zero",
                    "-f", "mp4",
                    outTarget
                )
            } else {
                listOf(
                    "-y",
                    "-loglevel", "error",
                    "-ss", startStr,
                    "-i", inputPath,
                    "-t", durStr,
                    "-c:v", "mpeg4",
                    "-q:v", "4",
                    "-threads", "0",
                    "-c:a", "aac",
                    "-b:a", "192k",
                    "-f", "mp4",
                    outTarget
                )
            }

            val label = if (fastCut) "Fast Cut (0% Quality Loss)" else "Safe Cut (Re-encode)"
            executeFfmpeg(
                args = args,
                modeLabel = label,
                totalDurationMs = (durationSec * 1000.0).toLong(),
                outName = outName,
                outUri = outUri,
                outFile = outFile,
                listFile = null,
                hintOnFail = if (fastCut) " (Safe Cut try karein)" else ""
            )
        } catch (e: Exception) {
            finalizeOutput(outUri, outFile, failed = true)
            releaseWakeLock()
            MergeState.update(MergeStatus(running = false, isError = true, message = "Error: ${e.message}"))
            stopSelf()
        }
    }

    private fun runMerge(items: List<VideoItem>, outName: String, mode: String, resolution: String) {
        if (items.isEmpty()) {
            MergeState.update(MergeStatus(running = false, isError = true, message = "Kam se kam 1 video add karo."))
            stopSelf()
            return
        }

        val totalDurationMs = (items.sumOf { it.durationSec.coerceAtLeast(0.0) } * 1000.0).toLong()
        var outUri: Uri? = null
        var outFile: File? = null
        var listFile: File? = null

        try {
            val chosenFast = when (mode) {
                "fast" -> true
                "universal" -> false
                else -> canFastCopy(items)
            }

            val (createdUri, createdFile, outTarget) = createOutputDestination(outName)
            outUri = createdUri
            outFile = createdFile

            val inputs = items.map { resolveInput(it) }
            val args = mutableListOf<String>()
            val modeLabel: String

            if (chosenFast) {
                val pathType = if (inputs.all { !it.startsWith("saf:") }) "Direct" else "SAF"
                modeLabel = "Fast Copy ($pathType)"
                listFile = File(cacheDir, "concat_${System.currentTimeMillis()}.txt")
                listFile.writeText(
                    inputs.joinToString("\n") { path ->
                        "file '${path.replace("'", "'\\''")}'"
                    }
                )
                args.addAll(
                    listOf(
                        "-y",
                        "-loglevel", "error",
                        "-f", "concat",
                        "-safe", "0",
                        "-protocol_whitelist", "file,saf,pipe,crypto,data",
                        "-i", listFile.absolutePath,
                        "-c", "copy",
                        "-f", "mp4",
                        outTarget
                    )
                )
            } else {
                val (tw, th) = resolveTargetRes(resolution, items[0])
                modeLabel = "Universal Mode (${tw}x${th})"
                args.add("-y")
                args.addAll(listOf("-loglevel", "error", "-threads", "0"))
                for (inp in inputs) {
                    args.add("-i")
                    args.add(inp)
                }

                val filterParts = mutableListOf<String>()
                val concatInputs = StringBuilder()

                items.forEachIndexed { idx, item ->
                    filterParts.add(
                        "[$idx:v]scale=$tw:$th:flags=fast_bilinear:force_original_aspect_ratio=decrease," +
                            "pad=$tw:$th:(ow-iw)/2:(oh-ih)/2:black,setsar=1,fps=30,format=yuv420p[v$idx]"
                    )
                    if (item.hasAudio) {
                        filterParts.add(
                            "[$idx:a]aresample=44100,aformat=sample_fmts=fltp:channel_layouts=stereo[a$idx]"
                        )
                    } else {
                        val dur = item.durationSec.coerceAtLeast(0.1)
                        filterParts.add(
                            "anullsrc=channel_layout=stereo:sample_rate=44100,atrim=duration=${String.format(Locale.US, "%.3f", dur)}[a$idx]"
                        )
                    }
                    concatInputs.append("[v$idx][a$idx]")
                }

                filterParts.add("${concatInputs}concat=n=${items.size}:v=1:a=1[outv][outa]")
                args.addAll(
                    listOf(
                        "-filter_complex", filterParts.joinToString(";"),
                        "-map", "[outv]",
                        "-map", "[outa]",
                        "-c:v", "mpeg4",
                        "-q:v", "4",
                        "-threads", "0",
                        "-c:a", "aac",
                        "-b:a", "192k",
                        "-f", "mp4",
                        outTarget
                    )
                )
            }

            executeFfmpeg(
                args = args,
                modeLabel = modeLabel,
                totalDurationMs = totalDurationMs,
                outName = outName,
                outUri = outUri,
                outFile = outFile,
                listFile = listFile,
                hintOnFail = if (chosenFast) " (Universal Mode try karein)" else ""
            )
        } catch (e: Exception) {
            listFile?.delete()
            finalizeOutput(outUri, outFile, failed = true)
            releaseWakeLock()
            MergeState.update(MergeStatus(running = false, isError = true, message = "Error: ${e.message}"))
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Video Processing Progress",
                NotificationManager.IMPORTANCE_LOW
            )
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
