package com.sasank.videoconverter

import kotlin.math.abs
import java.io.Serializable

enum class Container(val label: String, val ext: String) { MKV("MKV", "mkv"), MP4("MP4", "mp4"), M2TS("M2TS", "m2ts") }

enum class VideoFormat(val label: String, val encoder: String) {
    COPY("Copy unchanged", "copy"),
    H264("H.264 (hardware)", "h264_mediacodec"),
    H265("H.265 (hardware)", "hevc_mediacodec"),
    AV1("AV1 (software, slow)", "libsvtav1")
}

enum class AudioFormat(val label: String, val encoder: String, val maxChannels: Int, val lossless: Boolean = false) {
    COPY("Copy unchanged", "copy", 8),
    AAC("AAC", "aac", 8),
    AC3("DD (AC-3)", "ac3", 6),
    EAC3("DD+ (E-AC-3)", "eac3", 6),
    DTS("DTS (experimental)", "dca", 6),
    DTSHD("DTS-HD MA (keep original)", "copy", 8, true),
    TRUEHD("TrueHD (experimental)", "truehd", 6, true),
    FLAC("FLAC (lossless, same quality as DTS-HD MA)", "flac", 8, true),
    OPUS("Opus", "libopus", 8)
}

/** Formats that pass the source audio through without re-encoding. */
val AudioFormat.copies get() = encoder == "copy"

data class Settings(
    val container: Container,
    val video: VideoFormat,
    val videoKbps: Int,
    val height: Int,          // 0 = keep
    val fps: Int,             // 0 = keep
    val audio: AudioFormat,
    val audioTrack: Int,      // -1 = all tracks
    val channels: Int,        // 0 = keep
    val audioKbps: Int,
    val speed: Int = 0,       // 0 fast (hardware decode), 1 fastest, 2 safe (software decode)
    val upmix: Boolean = false, // stereo tracks become 5.1 (Dolby Digital only)
    val bass: Int = 0,          // upmixer bass management: 0 standard, 1 redirect to LFE, 2 no LFE
    val compress: Boolean = false, // lower the video and audio bitrates by a percentage; channel layout is never changed
    val hq: Boolean = false,       // high quality: software decoding, bicubic resize, slower AV1 preset
    val vPct: Int = 100,
    val aPct: Int = 100,
    val colour: Int = 0         // index into COLOURS
) : Serializable

/** Colour / dynamic range choices. Every one works with any video format; hardware encoders are 8-bit only, so 10-bit uses software encoders. */
val COLOUR_LABELS = listOf(
    "Same as source (H.264 stays 8-bit)", "8-bit SDR", "10-bit SDR", "10-bit HDR (HDR10 or HLG, from an HDR source)", "Dolby Vision (keep from source, no re-encode)")
val COLOUR_SHORT = listOf("Same as source", "8-bit SDR", "10-bit SDR", "10-bit HDR", "Dolby Vision")
const val C_SOURCE = 0; const val C_SDR8 = 1; const val C_SDR10 = 2; const val C_HDR = 3; const val C_DV = 4

/** Output bit depth for re-encoded video. */
fun targetDepth(s: Settings, info: MediaInfo): Int = when (s.colour) {
    C_SDR8 -> 8
    C_SDR10, C_HDR -> 10
    else -> if (info.bitDepth >= 10 && s.video != VideoFormat.H264) 10 else 8
}

/** True when the re-encoded video keeps HDR. */
fun targetHdr(s: Settings, info: MediaInfo) = info.hdr && (s.colour == C_HDR || (s.colour == C_SOURCE && targetDepth(s, info) == 10))

/** Encoder to use: hardware for 8-bit H.264/H.265, software for 10-bit and AV1. */
fun videoEncoder(s: Settings, info: MediaInfo) = when {
    s.video == VideoFormat.H264 && targetDepth(s, info) == 10 -> "libx264"
    s.video == VideoFormat.H265 && targetDepth(s, info) == 10 -> "libx265"
    else -> s.video.encoder
}

/** Hardware decoders hand back 8-bit frames, so 10-bit work and tone mapping need software decoding. */
fun needsSoftwareDecode(s: Settings, info: MediaInfo) =
    info.bitDepth > 8 || targetDepth(s, info) == 10 || (info.hdr && !targetHdr(s, info))

/** Returns a message if these settings cannot produce a valid file, otherwise null. */
fun validate(s: Settings, info: MediaInfo): String? {
    if (s.colour == C_HDR && !info.hdr) return "This video is not HDR. HDR output needs an HDR source (SDR cannot be turned into real HDR)."
    if (s.colour == C_DV) {
        if (info.dvProfile == 0) return "This video has no Dolby Vision. Dolby Vision can only be kept from a Dolby Vision source."
        if (s.container == Container.M2TS) return "Dolby Vision needs MKV or MP4."
    }
    if (s.audio == AudioFormat.DTSHD && selectedTracks(s, info).any { !info.audio[it].isDtsHdMa() })
        return "DTS-HD MA can only be kept from a DTS-HD MA track. It cannot be created. Choose Copy unchanged, FLAC or DTS."
    if (s.container != Container.M2TS) return null
    val v = when (s.video) { VideoFormat.COPY -> info.videoCodec; VideoFormat.AV1 -> "av1"; else -> "h264" }
    if (info.videoCodec.isNotEmpty() && v !in listOf("h264", "hevc", "mpeg2video", "vc1"))
        return "M2TS needs H.264 or H.265 video. Choose H.264, H.265 or MKV."
    val ok = listOf("ac3", "eac3", "dts", "truehd", "aac", "opus", "mp2", "mp3")
    val audioOk = when (s.audio) {
        AudioFormat.COPY, AudioFormat.DTSHD -> selectedTracks(s, info).all { info.audio[it].codec in ok }
        AudioFormat.FLAC -> false
        else -> true
    }
    if (info.audio.isNotEmpty() && !audioOk) return "M2TS cannot hold FLAC or this audio. Choose DD, DD+, DTS, AAC or MKV."
    return null
}

/** Video bitrate to use: the chosen one, or the source's own when set to "keep original" (0). */
fun sourceKbps(info: MediaInfo) = if (info.videoKbps > 0) info.videoKbps else 12000

/** The resolution setting limits the shorter side, so portrait video is not squeezed. 1080p means 1080 on the short side. */
fun shortSide(info: MediaInfo) = minOf(info.width, info.height)
fun resizes(s: Settings, info: MediaInfo) = s.height in 1 until shortSide(info)

/** "Keep original" bitrate shrinks with the picture size, so 4K to 1080p does not keep a 4K bitrate. */
fun scaledSourceKbps(s: Settings, info: MediaInfo): Int {
    val f = if (resizes(s, info)) (s.height.toDouble() / shortSide(info)).let { it * it } else 1.0
    return maxOf((sourceKbps(info) * f).toInt(), 300)
}

fun effectiveKbps(s: Settings, info: MediaInfo) =
    if (s.compress) maxOf(scaledSourceKbps(s, info) * s.vPct / 100, 300)
    else if (s.videoKbps > 0) s.videoKbps else scaledSourceKbps(s, info)

val AUDIO_RATES = listOf(128, 192, 256, 384, 448, 640, 768, 1024, 1509)

/** Audio bitrate to use: the chosen one, or the chosen one scaled by the compression percentage (snapped to a standard rate). */
fun audioKbpsFor(s: Settings) =
    if (s.compress) AUDIO_RATES.minByOrNull { abs(it - s.audioKbps * s.aPct / 100) } ?: s.audioKbps else s.audioKbps

fun selectedTracks(s: Settings, info: MediaInfo): List<Int> = when {
    info.audio.isEmpty() -> emptyList()
    s.audioTrack < 0 -> info.audio.indices.toList()
    else -> listOf(if (s.audioTrack < info.audio.size) s.audioTrack else 0)
}

/** Output channel count: never upmixes, never exceeds what the encoder supports. */
fun outputChannels(source: Int, wanted: Int, max: Int): Int {
    val target = minOf(if (wanted == 0) source else minOf(wanted, source), max)
    return when { target >= 8 -> 8; target >= 3 -> 6; target == 2 -> 2; else -> 1 }
}

/** Stereo to 5.1 upmix filter chain. The filter delays audio by 2048 samples, which is cancelled so sound stays in sync. */
fun upmixFilter(bass: Int): String {
    // LFE is limited to 90-120 Hz (AC-3 LFE channel is band-limited to 120 Hz). Redirect also removes that bass from the main speakers.
    val lfe = when (bass) { 1 -> "lfe=1:lfe_low=90:lfe_high=120:lfe_mode=sub"; 2 -> "lfe=0"; else -> "lfe=1:lfe_low=90:lfe_high=120" }
    return "surround=chl_out=5.1(side):$lfe,atrim=start_sample=2048,asetpts=PTS-2048/SR/TB,volume=1.15,aformat=channel_layouts=5.1(side)"
}

/** True when this audio track is turned from stereo into 5.1 by the upmixer. */
fun isUpmixed(s: Settings, info: MediaInfo, track: Int) = s.upmix && s.audio == AudioFormat.AC3 && info.audio[track].channels == 2

fun layout(channels: Int, format: AudioFormat) = when (channels) {
    8 -> "7.1"
    6 -> if (format in listOf(AudioFormat.AC3, AudioFormat.EAC3, AudioFormat.DTS, AudioFormat.TRUEHD)) "5.1(side)" else "5.1"
    2 -> "stereo"
    else -> "mono"
}

/** MediaCodec decoder FFmpeg can use for a source codec, or null when there is none. */
fun hwDecoder(codec: String): String? = mapOf(
    "h264" to "h264_mediacodec", "hevc" to "hevc_mediacodec", "vp9" to "vp9_mediacodec", "av1" to "av1_mediacodec",
    "mpeg2video" to "mpeg2_mediacodec", "vp8" to "vp8_mediacodec", "mpeg4" to "mpeg4_mediacodec")[codec]

fun buildArgs(s: Settings, info: MediaInfo, input: String, output: String, hwDecode: Boolean = false): List<String> {
    val a = mutableListOf("-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-nostats", "-progress", "pipe:1")
    if (hwDecode) hwDecoder(info.videoCodec)?.let { a += listOf("-c:v", it) }
    a += listOf("-i", input)
    val tracks = selectedTracks(s, info)

    if (info.videoCodec.isNotEmpty()) a += listOf("-map", "0:V:0")
    tracks.forEach { a += listOf("-map", "0:a:$it") }
    if (s.container == Container.MKV) {
        info.subtitles.indices.forEach { a += listOf("-map", "0:s:$it") }
        info.subtitles.forEachIndexed { i, codec -> a += listOf("-c:s:$i", if (codec == "mov_text") "srt" else "copy") }
    }

    if (info.videoCodec.isNotEmpty()) {
        val enc = if (s.video == VideoFormat.COPY) "copy" else videoEncoder(s, info)
        a += listOf("-c:v", enc)
        if (s.video != VideoFormat.COPY) {
            val depth = targetDepth(s, info)
            val hdrOut = targetHdr(s, info)
            val toneMap = info.hdr && !hdrOut
            a += listOf("-b:v", "${effectiveKbps(s, info)}k")
            val filters = mutableListOf<String>()
            if (resizes(s, info)) filters += (if (info.width >= info.height) "scale=-2:${s.height}" else "scale=${s.height}:-2") + ":flags=" + when (s.speed) { 1 -> "fast_bilinear"; 2 -> "bicubic"; else -> "bilinear" }
            if (s.fps > 0) filters += "fps=${s.fps}"
            if (toneMap) {
                val tin = if (info.transfer == "arib-std-b67") "arib-std-b67" else "smpte2084"
                filters += listOf("zscale=tin=$tin:min=bt2020nc:pin=bt2020:rin=tv:t=linear:npl=100", "format=gbrpf32le",
                    "zscale=p=bt709", "tonemap=tonemap=hable:desat=0", "zscale=t=bt709:m=bt709:r=tv")
            }
            filters += when {
                depth == 10 -> "format=yuv420p10le"
                s.video == VideoFormat.AV1 -> "format=yuv420p"
                else -> "format=nv12"
            }
            a += listOf("-vf", filters.joinToString(","))
            if (hdrOut) {
                val trc = if (info.transfer == "arib-std-b67") "arib-std-b67" else "smpte2084"
                a += listOf("-color_primaries", "bt2020", "-color_trc", trc, "-colorspace", "bt2020nc", "-color_range", "tv")
            } else if (toneMap) {
                a += listOf("-color_primaries", "bt709", "-color_trc", "bt709", "-colorspace", "bt709", "-color_range", "tv")
            }
            when (enc) {
                "libsvtav1" -> a += listOf("-preset", if (s.hq) "6" else "10")
                "libx264" -> a += listOf("-preset", if (s.hq) "medium" else "veryfast", "-profile:v", "high10")
                "libx265" -> a += listOf("-preset", if (s.hq) "medium" else "veryfast", "-x265-params",
                    "log-level=error:repeat-headers=1" + if (hdrOut && info.transfer != "arib-std-b67") ":hdr10=1" else "")
            }
        }
        val hevc = s.video == VideoFormat.H265 || (s.video == VideoFormat.COPY && info.videoCodec == "hevc")
        if (hevc && s.container == Container.MP4) a += listOf("-tag:v", if (s.colour == C_DV && info.dvProfile > 0) "dvh1" else "hvc1")
    }

    tracks.forEachIndexed { i, src ->
        a += listOf("-c:a:$i", s.audio.encoder)
        if (s.audio.copies) return@forEachIndexed
        val up = isUpmixed(s, info, src)
        val ch = if (up) 6 else outputChannels(info.audio[src].channels, s.channels, s.audio.maxChannels)
        a += listOf("-filter:a:$i", if (up) upmixFilter(s.bass) else "aformat=channel_layouts=${layout(ch, s.audio)}")
        if (!s.audio.lossless) {
            // Encoder limits: AC-3 tops out at 640k, Opus at 256k per channel, DTS 5.1 needs 768k or more.
            val kbps = when (s.audio) {
                AudioFormat.AC3 -> minOf(if (up) maxOf(audioKbpsFor(s), 384) else audioKbpsFor(s), 640)
                AudioFormat.OPUS -> minOf(audioKbpsFor(s), 256 * ch)
                AudioFormat.DTS -> maxOf(audioKbpsFor(s), if (ch == 6) 768 else 384)
                else -> audioKbpsFor(s)
            }
            a += listOf("-b:a:$i", "${kbps}k")
        }
        if (s.audio in listOf(AudioFormat.AC3, AudioFormat.EAC3, AudioFormat.DTS, AudioFormat.TRUEHD))
            a += listOf("-ar:a:$i", "48000")
    }

    a += listOf("-strict", "-2", "-max_muxing_queue_size", "1024")
    if (s.container == Container.MP4) a += listOf("-movflags", "+faststart")
    if (s.container == Container.M2TS) a += listOf("-f", "mpegts", "-mpegts_m2ts_mode", "1")
    a += output
    return a
}

/** Rough output size in MB; null when something is copied or lossless. */
fun estimateMb(s: Settings, info: MediaInfo): Double? {
    if (info.videoCodec.isNotEmpty() && s.video == VideoFormat.COPY) return null
    val tracks = selectedTracks(s, info)
    if (tracks.isNotEmpty() && (s.audio.copies || s.audio.lossless)) return null
    val kbps = (if (info.videoCodec.isNotEmpty()) effectiveKbps(s, info) else 0) + audioKbpsFor(s) * tracks.size
    return kbps * info.duration / 8 / 1024
}
