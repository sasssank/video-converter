package com.sasank.videoconverter

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.*
import java.io.File
import java.lang.Process
import kotlin.concurrent.thread

class ConvertService : Service() {
    companion object {
        @Volatile var running = false
        @Volatile var status = ""
        @Volatile var percent = 0
        @Volatile var detail = ""
    }

    @Volatile private var process: Process? = null
    @Volatile private var cancelled = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "cancel") {
            cancelled = true
            process?.destroy()
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        val files = intent?.getStringArrayListExtra("files")
        @Suppress("DEPRECATION")
        val settings = intent?.getSerializableExtra("settings") as? Settings
        if (files == null || settings == null || running) return START_NOT_STICKY

        running = true; cancelled = false; percent = 0; status = "Starting"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("convert", "Conversion", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "videoconverter:convert")
        lock.acquire(12 * 60 * 60 * 1000L)

        thread {
            val results = mutableListOf<String>()
            try {
                files.forEachIndexed { i, path ->
                    if (!cancelled) results += convert(path, settings, "${i + 1}/${files.size}")
                }
            } finally {
                status = (if (cancelled) "Cancelled\n" else "Finished\n") + results.joinToString("\n")
                running = false
                if (lock.isHeld) lock.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun convert(path: String, s: Settings, count: String): String {
        val src = File(path)
        var out: File? = null
        return try {
            val info = probe(this, path)
            validate(s, info)?.let { return "${src.name}: $it" }
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "VideoConverter")
            check(dir.isDirectory || dir.mkdirs()) { "Cannot create the output folder" }
            var target = File(dir, "${src.nameWithoutExtension}.${s.container.ext}")
            var n = 1
            while (target.exists()) target = File(dir, "${src.nameWithoutExtension} (${n++}).${s.container.ext}")
            out = target

            val log = File(cacheDir, "ffmpeg.log")
            val canHw = s.speed != 2 && s.video != VideoFormat.COPY && hwDecoder(info.videoCodec) != null
            var code = -1
            for (attempt in 0..(if (canHw) 1 else 0)) {
                val hw = canHw && attempt == 0
                percent = 0; detail = ""
                status = "Converting $count: ${src.name}" + if (canHw && !hw) "\nHardware decoding failed, using software decoding" else ""
                code = run(buildArgs(s, info, path, target.absolutePath, hw), info, log)
                if (code == 0 || cancelled) break
                target.delete()
            }
            if (code == 0 && !cancelled) {
                MediaScannerConnection.scanFile(this, arrayOf(target.absolutePath), null, null)
                "${target.name}: done"
            } else {
                target.delete()
                if (cancelled) "${src.name}: cancelled"
                else "${src.name}: failed\n" + log.readLines().takeLast(6).joinToString("\n")
            }
        } catch (e: Exception) {
            out?.delete()
            "${src.name}: ${e.message}"
        }
    }

    /** Runs FFmpeg, updating progress, speed and time left. Returns its exit code. */
    private fun run(args: List<String>, info: MediaInfo, log: File): Int {
        val p = ProcessBuilder(listOf(binary(this, "ffmpeg")) + args).redirectError(log).start()
        process = p
        if (cancelled) p.destroy()
        var last = 0L
        var seconds = 0.0
        p.inputStream.bufferedReader().forEachLine { line ->
            when {
                line.startsWith("out_time_us=") && info.duration > 0 -> {
                    val us = line.substringAfter('=').toLongOrNull() ?: return@forEachLine
                    seconds = us / 1_000_000.0
                    percent = (seconds * 100 / info.duration).toInt().coerceIn(0, 100)
                }
                line.startsWith("speed=") -> {
                    val x = line.substringAfter('=').trim().removeSuffix("x").trim().toDoubleOrNull()
                    if (x != null && x > 0 && info.duration > 0) {
                        val left = ((info.duration - seconds) / x).toInt().coerceAtLeast(0)
                        detail = "Speed %.1fx, about %s left".format(x, if (left >= 60) "${left / 60} min" else "$left sec")
                    }
                    if (SystemClock.elapsedRealtime() - last > 1000) {
                        last = SystemClock.elapsedRealtime()
                        getSystemService(NotificationManager::class.java).notify(1, notification())
                    }
                }
            }
        }
        return p.waitFor()
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "convert")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Video Converter")
            .setContentText(if (detail.isEmpty()) status else "$status\n$detail")
            .setProgress(100, percent, false)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        process?.destroy()
        super.onDestroy()
    }
}
