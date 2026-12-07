package de.rafael.transcodr

import android.media.MediaFormat
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

enum class Preset(val label: String, val suffix: String, val description: String) {
    PHONE("Phone", "phone", "H.265 10-bit 4:2:0, same resolution and frame rate"),
    WHATSAPP("WhatsApp HD", "whatsapp", "H.264 720p, 25/30 fps, ≤ 2.4 Mbit/s like WhatsApp HD"),
}

/** Everything the engine needs to know about the output. Width/height are in stored (unrotated) orientation. */
data class OutputSpec(
    val preset: Preset,
    val mime: String,
    val width: Int,
    val height: Int,
    val fps: Double,
    val videoBitrate: Long,
    val audioBitrate: Int,
    val tenBit: Boolean,
    /** Set when the result won't fit WhatsApp's 100 MB media limit. */
    val warning: String? = null,
) {
    val scaled get() = width != 0 && height != 0
    val label get() = (if (mime == MediaFormat.MIMETYPE_VIDEO_AVC) "H.264" else "H.265") +
        (if (tenBit) " 10-bit" else " 8-bit") + " ${minOf(width, height)}p"
}

object Presets {
    /** WhatsApp HD media limit is 100 MB; leave room for the container and rounding. */
    const val WHATSAPP_BUDGET_BYTES = 95_000_000L
    private const val WA_AUDIO = 128_000
    /**
     * WhatsApp HD re-encodes anything above its own target: a 6 Mbit/s 720p file
     * came back at 2.56 Mbit/s (2026-12-07). Staying at its rate gives it no reason to.
     */
    private const val WA_MAX_VIDEO = 2_400_000L
    private const val WA_MIN_VIDEO = 1_000_000L

    fun spec(preset: Preset, info: ClipInfo): OutputSpec = when (preset) {
        Preset.PHONE -> OutputSpec(
            preset, MediaFormat.MIMETYPE_VIDEO_HEVC, info.width, info.height, info.fps,
            phoneBitrate(info), 192_000, tenBit = true,
        )
        Preset.WHATSAPP -> {
            val (w, h) = fitShortSide(info.width, info.height, 720)
            val video = whatsappVideoBitrate(info.durationSec)
            val bytes = (video + WA_AUDIO) / 8.0 * info.durationSec
            val warning = if (bytes > WHATSAPP_BUDGET_BYTES)
                "~${formatBytes(bytes.toLong())}: too long for WhatsApp HD (100 MB). Send as document or trim." else null
            OutputSpec(
                preset, MediaFormat.MIMETYPE_VIDEO_AVC, w, h, reducedFps(info.fps),
                video, WA_AUDIO, tenBit = false, warning = warning,
            )
        }
    }

    /** Scales so the shorter side is [short] (never upscales), both sides even. */
    fun fitShortSide(w: Int, h: Int, short: Int): Pair<Int, Int> {
        val s = minOf(w, h)
        if (s <= short) return (w / 2 * 2) to (h / 2 * 2)
        val f = short.toDouble() / s
        fun even(x: Double) = ((x / 2).roundToInt() * 2)
        return even(w * f) to even(h * f)
    }

    /** 50p/100p → 25, 59.94/119.88 → 29.97, 25/30 stay. */
    fun reducedFps(fps: Double): Double {
        if (fps <= 30.5) return fps
        return fps / ceil(fps / 30.5)
    }

    fun whatsappVideoBitrate(durationSec: Double): Long {
        if (durationSec <= 0) return WA_MAX_VIDEO
        val total = WHATSAPP_BUDGET_BYTES * 8 / durationSec * 0.97 // 3 % container/VBR slack
        return (total - WA_AUDIO).toLong().coerceIn(WA_MIN_VIDEO, WA_MAX_VIDEO)
    }

    /** Video bitrate for the phone preset, in bit/s. */
    fun phoneBitrate(info: ClipInfo): Long {
        val base = when {
            info.width * info.height >= 3000 * 1600 -> 45_000_000L
            info.width * info.height >= 1900 * 1000 -> 15_000_000L
            else -> 8_000_000L
        }
        // High-frame-rate clips (100p) get a third more.
        return if (info.fps > 60) base * 4 / 3 else base
    }

    /** Output size guess; the hardware encoder overshoots VBR targets by ~25 %. */
    fun estimatedOutputBytes(spec: OutputSpec, durationSec: Double): Long =
        ((spec.videoBitrate * 1.3 + spec.audioBitrate) / 8.0 * durationSec).toLong()

    fun audioArgs(input: String, output: String, bitrate: Int, limitSec: Double? = null) = buildList {
        addAll(listOf("-hide_banner", "-y", "-i", input))
        limitSec?.let { addAll(listOf("-t", it.toString())) }
        addAll(listOf("-map", "0:a:0", "-vn", "-c:a", "aac", "-b:a", "${bitrate / 1000}k", "-ac", "2", output))
    }

    /** Video filter: scale and frame-rate reduction when the output differs from the source. */
    fun filter(info: ClipInfo, spec: OutputSpec, pixFmt: String): String = buildList {
        if (spec.width != info.width || spec.height != info.height) add("scale=${spec.width}:${spec.height}:flags=lanczos")
        if (spec.fps < info.fps - 0.01) add("fps=" + String.format(Locale.ROOT, "%.6f", spec.fps))
        add("format=$pixFmt")
    }.joinToString(",")

    /** Software decode of the first video stream into raw frames for MediaCodec. */
    fun decodeArgs(input: String, pipe: String, filter: String, pixFmt: String, limitSec: Double? = null) = buildList {
        // Keep frames in stored orientation (w×h as probed); the muxer gets the rotation as a hint.
        // Without this, portrait clips came out as h×w and were read as garbage.
        addAll(listOf("-hide_banner", "-y", "-noautorotate", "-i", input))
        limitSec?.let { addAll(listOf("-t", it.toString())) }
        addAll(listOf("-map", "0:v:0", "-an", "-sn", "-dn",
            "-vf", filter, "-f", "rawvideo", "-pix_fmt", pixFmt, pipe))
    }

    /** Stream copy: MediaMuxer's video + FFmpeg's AAC + the source's metadata, index at the front. */
    fun remuxArgs(video: String, audio: String?, source: String, output: String, rotation: Int = 0, hevc: Boolean = true): List<String> = buildList {
        addAll(listOf("-hide_banner", "-y"))
        // -display_rotation is counter-clockwise; rotation is clockwise.
        if (rotation != 0) addAll(listOf("-display_rotation:v:0", ((360 - rotation) % 360).toString()))
        addAll(listOf("-i", video))
        if (audio != null) addAll(listOf("-i", audio))
        addAll(listOf("-i", source))
        addAll(listOf("-map", "0:v:0"))
        if (audio != null) addAll(listOf("-map", "1:a:0"))
        addAll(listOf("-c", "copy", "-map_metadata", if (audio != null) "2" else "1"))
        if (hevc) addAll(listOf("-tag:v", "hvc1"))
        addAll(listOf("-movflags", "+faststart+use_metadata_tags", output))
    }
}
