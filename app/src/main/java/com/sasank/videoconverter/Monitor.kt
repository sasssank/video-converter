package com.sasank.videoconverter

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

private fun db(x: Double) = if (x < 1e-6) -120.0 else 20 * log10(x)

private fun bar(d: Double): String {
    val n = ((d + 60) / 60 * 20).toInt().coerceIn(0, 20)
    return "█".repeat(n) + "·".repeat(20 - n)
}

/** Decodes up to 60 s of the first audio track and reports levels, balance and phase correlation per channel. */
fun analyse(ctx: Context, path: String): String {
    val info = probe(ctx, path)
    val track = info.audio.firstOrNull() ?: return "No audio track"
    val ch = track.channels
    if (ch !in listOf(2, 6)) return "The monitor supports stereo and 5.1 tracks (first track has $ch channels)."
    val skip = if (info.duration > 90) 30 else 0
    val p = ProcessBuilder(binary(ctx, "ffmpeg"), "-v", "error", "-nostdin", "-ss", "$skip", "-t", "60", "-i", path,
        "-map", "0:a:0", "-vn", "-sn", "-ac", "$ch", "-ar", "48000", "-f", "f32le", "-").redirectErrorStream(false).start()
    val sum = DoubleArray(ch); val peak = DoubleArray(ch)
    val cross = DoubleArray(4) // FL*FR, Ls*Rs (and unused)
    var frames = 0L
    val buf = ByteArray(ch * 4 * 4096)
    p.inputStream.use { ins ->
        while (true) {
            var got = 0
            while (got < buf.size) { val r = ins.read(buf, got, buf.size - got); if (r < 0) break; got += r }
            val n = got / (ch * 4)
            if (n == 0) break
            val b = ByteBuffer.wrap(buf, 0, n * ch * 4).order(ByteOrder.LITTLE_ENDIAN)
            val v = DoubleArray(ch)
            repeat(n) {
                for (c in 0 until ch) { v[c] = b.float.toDouble(); sum[c] += v[c] * v[c]; if (abs(v[c]) > peak[c]) peak[c] = abs(v[c]) }
                cross[0] += v[0] * v[1]
                if (ch == 6) cross[1] += v[4] * v[5]
            }
            frames += n
            if (got < buf.size) break
        }
    }
    p.destroy()
    if (frames < 4800) return "Not enough audio to measure."
    val rms = DoubleArray(ch) { sqrt(sum[it] / frames) }
    val names = if (ch == 6) listOf("L ", "R ", "C ", "LFE", "Ls", "Rs") else listOf("L ", "R ")
    val corr = { i: Int, j: Int, x: Double -> val d = sqrt(sum[i] * sum[j]); if (d < 1e-9) 0.0 else x / d }
    val sb = StringBuilder("Measured on ${frames / 48000}s of audio\n\n")
    for (c in 0 until ch) sb.append("%-3s %s %6.1f dB  pk %5.1f\n".format(names[c], bar(db(rms[c])), db(rms[c]), db(peak[c])))
    sb.append("\n")
    val cf = corr(0, 1, cross[0])
    sb.append("Phase L/R:   %+.2f  %s\n".format(cf, phaseWord(cf)))
    val left = sqrt(sum[0] + if (ch == 6) sum[4] else 0.0); val right = sqrt(sum[1] + if (ch == 6) sum[5] else 0.0)
    val bal = db(left) - db(right)
    sb.append("Balance L-R: %+.1f dB  %s\n".format(bal, if (abs(bal) < 1.5) "centred" else if (bal > 0) "leans left" else "leans right"))
    if (ch == 6) {
        val cr = corr(4, 5, cross[1])
        sb.append("Phase Ls/Rs: %+.2f  %s\n".format(cr, phaseWord(cr)))
        val front = sqrt(sum[0] + sum[1] + sum[2]); val rear = sqrt(sum[4] + sum[5])
        sb.append("Front/rear:  %+.1f dB\n".format(db(front) - db(rear)))
        val lfe = db(rms[3]) - db(sqrt(sum.take(3).sum() / frames / 3))
        sb.append("LFE vs mains: %+.1f dB\n".format(lfe))
        val notes = mutableListOf<String>()
        if (peak.any { it >= 0.999 }) notes += "A channel reaches full scale (possible clipping)."
        if (rms[3] > rms[0] * 1.5) notes += "LFE is louder than the front speakers; try Standard bass."
        if (cr < -0.3) notes += "Rear channels are out of phase with each other."
        if (cf < -0.3) notes += "Front channels are out of phase; the mix may cancel in mono."
        sb.append("\n").append(if (notes.isEmpty()) "No problems found." else notes.joinToString("\n"))
    }
    sb.append("\n\nSoftware meters on the converted file, not a replacement for listening on your speakers.")
    return sb.toString()
}

private fun phaseWord(c: Double) = when { c > 0.7 -> "very mono-like"; c > 0.2 -> "healthy"; c > -0.2 -> "wide"; else -> "out of phase" }
