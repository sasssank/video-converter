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
        @Volatile var title = ""
        @Volatile var lastOutput: String? = null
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
            lastOutput = null

            val log = File(cacheDir, "ffmpeg.log")
            val canHw = s.speed != 2 && s.video != VideoFormat.COPY && hwDecoder(info.videoCodec) != null && !needsSoftwareDecode(s, info)
            var code = -1
            for (attempt in 0..(if (canHw) 1 else 0)) {
                val hw = canHw && attempt == 0
                percent = 0; detail = ""
                title = "Converting $count"
                status = "Converting $count: ${src.name}" + if (canHw && !hw) "\nHardware decoding failed, using software decoding" else ""
                code = run(buildArgs(s, info, path, target.absolutePath, hw), info, log)
                if (code == 0 || cancelled) break
                target.delete()
            }
            if (code == 0 && !cancelled) {
                MediaScannerConnection.scanFile(this, arrayOf(target.absolutePath), null, null)
                lastOutput = target.absolutePath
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

    private fun eta(sec: Int) = when {
        sec >= 3600 -> "${sec / 3600}h ${sec % 3600 / 60}m"
        sec >= 60 -> "${sec / 60}m ${sec % 60}s"
        else -> "${sec}s"
    }

    /** Runs FFmpeg and reports progress, the current (not average) speed, time left and phone heat. */
    private fun run(args: List<String>, info: MediaInfo, log: File): Int {
        val p = ProcessBuilder(listOf(binary(this, "ffmpeg")) + args).redirectError(log).start()
        process = p
        if (cancelled) p.destroy()
        val power = getSystemService(PowerManager::class.java)
        val samples = java.util.ArrayDeque<Pair<Long, Double>>()
        var last = 0L
        p.inputStream.bufferedReader().forEachLine { line ->
            if (line.startsWith("out_time_us=") && info.duration > 0) {
                val us = line.substringAfter('=').toLongOrNull() ?: return@forEachLine
                val sec = us / 1_000_000.0
                val now = SystemClock.elapsedRealtime()
                percent = (sec * 100 / info.duration).toInt().coerceIn(0, 100)
                samples.addLast(now to sec)
                while (samples.size > 2 && now - samples.peekFirst()!!.first > 10_000) samples.removeFirst()
                val (t0, s0) = samples.peekFirst()!!
                if (now - t0 >= 3000) {
                    val x = (sec - s0) / ((now - t0) / 1000.0)
                    if (x > 0.01) {
                        val left = ((info.duration - sec) / x).toInt().coerceAtLeast(0)
                        detail = "${eta(left)} left · %.1fx".format(x) +
                            if (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) "\nPhone is hot and slowing down" else ""
                    }
                }
                if (now - last > 1000) {
                    last = now
                    getSystemService(NotificationManager::class.java).notify(1, notification())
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
