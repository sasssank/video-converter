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

            percent = 0
            status = "Converting $count: ${src.name}"
            val log = File(cacheDir, "ffmpeg.log")
            val p = ProcessBuilder(listOf(binary(this, "ffmpeg")) + buildArgs(s, info, path, target.absolutePath))
                .redirectError(log).start()
            process = p
            if (cancelled) p.destroy()
            var last = 0L
            p.inputStream.bufferedReader().forEachLine { line ->
                if (line.startsWith("out_time_us=") && info.duration > 0) {
                    val us = line.substringAfter('=').toLongOrNull() ?: return@forEachLine
                    percent = (us / 10_000 / info.duration).toInt().coerceIn(0, 100)
                    if (SystemClock.elapsedRealtime() - last > 1000) {
                        last = SystemClock.elapsedRealtime()
                        getSystemService(NotificationManager::class.java).notify(1, notification())
                    }
                }
            }
            val code = p.waitFor()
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

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "convert")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Video Converter")
            .setContentText(status)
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
