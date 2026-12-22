package com.sasank.videoconverter

import android.content.Context
import org.json.JSONObject
import java.io.File

data class AudioTrack(val codec: String, val profile: String, val channels: Int, val language: String) {
    fun isDtsHdMa() = codec == "dts" && profile.contains("MA")

    fun label(n: Int): String {
        val name = when {
            codec == "dts" && profile.isNotEmpty() -> profile
            codec == "ac3" -> "DD (AC-3)"
            codec == "eac3" -> "DD+ (E-AC-3)"
            codec == "truehd" -> "TrueHD"
            else -> codec.uppercase()
        }
        return "Track $n: $name, ${channelName(channels)}" + if (language.isNotEmpty()) " [$language]" else ""
    }
}

data class MediaInfo(
    val videoCodec: String, val width: Int, val height: Int, val duration: Double,
    val audio: List<AudioTrack>, val subtitles: List<String>, val videoKbps: Int = 0, val hdr: Boolean = false,
    val bitDepth: Int = 8, val transfer: String = "", val dvProfile: Int = 0
)

fun channelName(c: Int) = when (c) { 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "$c ch" }

fun binary(ctx: Context, name: String) = File(ctx.applicationInfo.nativeLibraryDir, "lib$name.so").absolutePath

fun probe(ctx: Context, path: String): MediaInfo {
    val p = ProcessBuilder(binary(ctx, "ffprobe"), "-v", "quiet", "-print_format", "json",
        "-show_streams", "-show_format", path).start()
    val text = p.inputStream.bufferedReader().readText()
    check(p.waitFor() == 0) { "Cannot read this file" }
    val root = JSONObject(text)
    val streams = root.getJSONArray("streams")
    var vc = ""; var w = 0; var h = 0; var vbr = 0; var hdr = false
    var depth = 8; var trc = ""; var dv = 0; var rot = 0
    val audio = mutableListOf<AudioTrack>()
    val subs = mutableListOf<String>()
    for (i in 0 until streams.length()) {
        val s = streams.getJSONObject(i)
        val codec = s.optString("codec_name")
        when (s.optString("codec_type")) {
            "video" -> if (vc.isEmpty() && s.optJSONObject("disposition")?.optInt("attached_pic") != 1) {
                vc = codec; w = s.optInt("width"); h = s.optInt("height")
                hdr = s.optString("color_transfer") in listOf("smpte2084", "arib-std-b67")
                trc = s.optString("color_transfer")
                s.optJSONObject("tags")?.optString("rotate")?.toIntOrNull()?.let { rot = it }
                val pf = s.optString("pix_fmt")
                depth = s.optString("bits_per_raw_sample").toIntOrNull() ?: if ("12" in pf) 12 else if ("10" in pf) 10 else 8
                val sd = s.optJSONArray("side_data_list")
                if (sd != null) for (k in 0 until sd.length()) {
                    val o = sd.getJSONObject(k)
                    if (o.optString("side_data_type").contains("DOVI")) dv = o.optInt("dv_profile", 8)
                    if (o.has("rotation")) rot = o.optInt("rotation")
                }
                vbr = ((s.optString("bit_rate").toLongOrNull() ?: 0L) / 1000).toInt()
            }
            "audio" -> audio.add(AudioTrack(codec, s.optString("profile"), s.optInt("channels"),
                s.optJSONObject("tags")?.optString("language") ?: ""))
            "subtitle" -> subs.add(codec)
        }
    }
    val duration = root.optJSONObject("format")?.optString("duration")?.toDoubleOrNull() ?: 0.0
    if (vbr == 0) vbr = ((root.optJSONObject("format")?.optString("bit_rate")?.toLongOrNull() ?: 0L) / 1000).toInt()
    // Phones often store portrait video sideways with a rotation flag; FFmpeg rotates it, so use the displayed size.
    if (Math.abs(rot) % 180 == 90) { val x = w; w = h; h = x }
    return MediaInfo(vc, w, h, duration, audio, subs, vbr, hdr, depth, trc, dv)
}
