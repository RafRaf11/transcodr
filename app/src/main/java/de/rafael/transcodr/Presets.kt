package de.rafael.transcodr

import android.media.MediaFormat
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * [short] is the use-case name, [technical] the encoding of the output file;
 * Settings → "Technical preset names" picks which one the chips show (default technical).
 */
enum class Preset(private val en: String, private val de: String, private val enShort: String, private val deShort: String,
                  private val tech: String, val suffix: String, private val enText: String, private val deText: String) {
    PHONE("Phone 4K", "Handy 4K", "Phone 4K", "Handy 4K", "H.265 10-bit 4K", "phone4k",
        "Phone 4K: original resolution and frame rate, for the gallery", "Handy 4K: ursprüngliche Auflösung und Bildrate, für die Galerie"),
    PHONE_1080("Phone 1080p", "Handy 1080p", "Phone 1080p", "Handy 1080p", "H.265 10-bit 1080p", "phone1080p",
        "Phone 1080p: original frame rate, about a third of the size, for the gallery", "Handy 1080p: ursprüngliche Bildrate, etwa ein Drittel der Größe, für die Galerie"),
    WHATSAPP("WhatsApp 720p", "WhatsApp 720p", "WA 720p", "WA 720p", "H.264 720p", "wa720p",
        "WhatsApp 720p, 25/30 fps: send with HD on, WhatsApp keeps it unchanged", "WhatsApp 720p, 25/30 fps: mit HD senden, WhatsApp lässt es dann unverändert"),
    WHATSAPP_DOC("WhatsApp 1080p", "WhatsApp 1080p", "WA 1080p", "WA 1080p", "H.264 1080p", "wa1080p",
        "WhatsApp 1080p, up to 50/60 fps: send via 📎 → Document, no recompression", "WhatsApp 1080p, bis 50/60 fps: über 📎 → Dokument senden, wird nicht neu komprimiert");

    val label get() = tr(en, de)
    val short get() = tr(enShort, deShort)
    val technical get() = tr(tech, tech.replace("10-bit", "10 Bit"))
    val description get() = tr(enText, deText)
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
    /** "1920×1080 @ 50 fps, 15000 kbit/s" */
    val summary get() = "${width}×$height @ ${formatFps(Math.round(fps * 100) / 100.0)} fps, ${videoBitrate / 1000} kbit/s"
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

    /** WhatsApp documents may be up to 2 GB. */
    const val DOCUMENT_BUDGET_BYTES = 1_900_000_000L
    private const val DOC_AUDIO = 192_000
    private const val DOC_MAX_VIDEO = 16_000_000L
    private const val DOC_MIN_VIDEO = 4_000_000L

    fun spec(preset: Preset, info: ClipInfo): OutputSpec = when (preset) {
        Preset.PHONE -> OutputSpec(
            preset, MediaFormat.MIMETYPE_VIDEO_HEVC, info.width, info.height, info.fps,
            phoneBitrate(info), 192_000, tenBit = true,
        )
        Preset.PHONE_1080 -> {
            val (w, h) = fitShortSide(info.width, info.height, 1080)
            OutputSpec(
                preset, MediaFormat.MIMETYPE_VIDEO_HEVC, w, h, info.fps,
                phoneBitrate(info.copy(width = w, height = h)), 192_000, tenBit = true,
            )
        }
        Preset.WHATSAPP_DOC -> {
            val (w, h) = fitShortSide(info.width, info.height, 1080)
            val fps = reducedFps(info.fps, max = 60.5)
            val video = budgetBitrate(info.durationSec, DOCUMENT_BUDGET_BYTES, DOC_AUDIO, DOC_MIN_VIDEO, DOC_MAX_VIDEO)
            val bytes = (video + DOC_AUDIO) / 8.0 * info.durationSec
            val warning = if (bytes > DOCUMENT_BUDGET_BYTES)
                "~${formatBytes(bytes.toLong())}: " + tr("over WhatsApp's 2 GB document limit. Trim it first.", "über der WhatsApp-Grenze von 2 GB für Dokumente. Erst kürzen.") else null
            OutputSpec(preset, MediaFormat.MIMETYPE_VIDEO_AVC, w, h, fps, video, DOC_AUDIO, tenBit = false, warning = warning)
        }
        Preset.WHATSAPP -> {
            val (w, h) = fitShortSide(info.width, info.height, 720)
            val video = whatsappVideoBitrate(info.durationSec)
            val bytes = (video + WA_AUDIO) / 8.0 * info.durationSec
            val warning = if (bytes > WHATSAPP_BUDGET_BYTES)
                "~${formatBytes(bytes.toLong())}: " + tr("too long for WhatsApp HD (100 MB). Send as document or trim.", "zu lang für WhatsApp HD (100 MB). Als Dokument senden oder kürzen.") else null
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

    /** Divides the frame rate by a whole number until it is ≤ [max]: 50p/100p → 25, 59.94 → 29.97 (max 30.5). */
    fun reducedFps(fps: Double, max: Double = 30.5): Double {
        if (fps <= max) return fps
        return fps / ceil(fps / max)
    }

    fun whatsappVideoBitrate(durationSec: Double): Long =
        budgetBitrate(durationSec, WHATSAPP_BUDGET_BYTES, WA_AUDIO, WA_MIN_VIDEO, WA_MAX_VIDEO)

    /** Highest video bitrate in [min, max] that keeps video + audio under [budget] bytes. */
    fun budgetBitrate(durationSec: Double, budget: Long, audio: Int, min: Long, max: Long): Long {
        if (durationSec <= 0) return max
        val total = budget * 8 / durationSec * 0.97 // 3 % container/VBR slack
        return (total - audio).toLong().coerceIn(min, max)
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

    /** "-ss" before "-i": FFmpeg seeks to the keyframe before and decodes up to the exact time. */
    private fun MutableList<String>.seek(startSec: Double) {
        if (startSec > 0) addAll(listOf("-ss", String.format(Locale.ROOT, "%.3f", startSec)))
    }

    fun audioArgs(input: String, output: String, bitrate: Int, limitSec: Double? = null, startSec: Double = 0.0) = buildList {
        addAll(listOf("-hide_banner", "-y"))
        seek(startSec)
        addAll(listOf("-i", input))
        limitSec?.let { addAll(listOf("-t", it.toString())) }
        addAll(listOf("-map", "0:a:0", "-vn", "-c:a", "aac", "-b:a", "${bitrate / 1000}k", "-ac", "2", output))
    }

    /** Video filter: scale and frame-rate reduction when the output differs from the source. */
    /**
     * [info] is the clip as it will be after [pre] (crop etc.), so scale/fps compare against that.
     * [post] runs on the scaled frames (colour LUT).
     */
    fun filter(info: ClipInfo, spec: OutputSpec, pixFmt: String, pre: List<String> = emptyList(), post: List<String> = emptyList()): String = buildList {
        addAll(pre)
        if (spec.width != info.width || spec.height != info.height) add("scale=${spec.width}:${spec.height}:flags=lanczos")
        if (spec.fps < info.fps - 0.01) add("fps=" + String.format(Locale.ROOT, "%.6f", spec.fps))
        addAll(post)
        add("format=$pixFmt")
    }.joinToString(",")

    /** Colour fix after scaling: to 16-bit RGB, through the LUT, back to Rec.709 limited-range YUV. */
    fun lutFilters(lut: String) = listOf(
        "format=rgb48le", "lut3d=file=$lut:interp=tetrahedral",
        "scale=out_color_matrix=bt709:out_range=tv",
    )

    /** Pass 1 of stabilisation: analyse motion into [trf]. */
    fun stabDetectArgs(input: String, trf: String, limitSec: Double?, startSec: Double) = buildList {
        addAll(listOf("-hide_banner", "-y", "-noautorotate"))
        seek(startSec)
        addAll(listOf("-i", input))
        limitSec?.let { addAll(listOf("-t", it.toString())) }
        addAll(listOf("-map", "0:v:0", "-an", "-vf", "vidstabdetect=shakiness=6:accuracy=9:result=$trf", "-f", "null", "-"))
    }

    fun stabTransform(trf: String) = "vidstabtransform=input=$trf:smoothing=20:optzoom=1:interpol=bicubic"

    /** Full-resolution still, upright, best JPEG quality. */
    fun photoArgs(input: String, atSec: Double, output: String) = buildList {
        addAll(listOf("-hide_banner", "-y"))
        seek(atSec)
        addAll(listOf("-i", input, "-map", "0:v:0", "-frames:v", "1", "-q:v", "1", output))
    }

    /** Software decode of the first video stream into raw frames for MediaCodec. */
    fun decodeArgs(input: String, pipe: String, filter: String, pixFmt: String, limitSec: Double? = null, startSec: Double = 0.0) = buildList {
        // Keep frames in stored orientation (w×h as probed); the muxer gets the rotation as a hint.
        // Without this, portrait clips came out as h×w and were read as garbage.
        addAll(listOf("-hide_banner", "-y", "-noautorotate"))
        seek(startSec)
        addAll(listOf("-i", input))
        limitSec?.let { addAll(listOf("-t", it.toString())) }
        addAll(listOf("-map", "0:v:0", "-an", "-sn", "-dn",
            "-vf", filter, "-f", "rawvideo", "-pix_fmt", pixFmt, pipe))
    }

    /** Stream copy: MediaMuxer's video + FFmpeg's AAC + the source's metadata, index at the front. */
    /** One upright preview frame at [atSec], 360 px high, as JPEG. */
    fun frameArgs(input: String, atSec: Double, output: String) = buildList {
        addAll(listOf("-hide_banner", "-y"))
        seek(atSec)
        addAll(listOf("-i", input, "-map", "0:v:0", "-frames:v", "1", "-vf", "scale=-2:360", "-q:v", "4", output))
    }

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

/** Free choice of codec and resolution (Settings → "Choose codec and resolution separately"). */
enum class Codec(val label: String, val tag: String, val mime: String, val tenBit: Boolean) {
    HEVC10("H.265 10-bit", "h265-10", MediaFormat.MIMETYPE_VIDEO_HEVC, true),
    HEVC8("H.265 8-bit", "h265", MediaFormat.MIMETYPE_VIDEO_HEVC, false),
    AVC("H.264", "h264", MediaFormat.MIMETYPE_VIDEO_AVC, false),
}

enum class Resolution(private val en: String, val tag: String, val shortSide: Int?) {
    ORIGINAL("Original", "orig", null),
    P1080("1080p", "1080p", 1080),
    P720("720p", "720p", 720);

    val label get() = if (this == ORIGINAL) tr(en, "Original") else en
}

data class Custom(val codec: Codec, val resolution: Resolution) {
    val label get() = "${codec.label} ${resolution.label}"
    val suffix get() = "${codec.tag}_${resolution.tag}"
}

object CustomSpecs {
    /** Bit/s at 50 fps; scaled linearly with frame rate (min 0.6×). */
    private fun baseBitrate(codec: Codec, shortSide: Int): Long {
        val hevc = when {
            shortSide >= 1600 -> 45_000_000L
            shortSide >= 1000 -> 15_000_000L
            shortSide >= 700 -> 6_000_000L
            else -> 3_000_000L
        }
        return if (codec == Codec.AVC) hevc * 3 / 2 else hevc
    }

    fun spec(c: Custom, info: ClipInfo): OutputSpec {
        val (w, h) = c.resolution.shortSide?.let { Presets.fitShortSide(info.width, info.height, it) }
            ?: ((info.width / 2 * 2) to (info.height / 2 * 2))
        val fps = if (c.codec == Codec.AVC) Presets.reducedFps(info.fps, max = 60.5) else info.fps
        val scale = (fps / 50.0).coerceIn(0.6, 2.0)
        val bitrate = (baseBitrate(c.codec, minOf(w, h)) * scale).toLong()
        return OutputSpec(
            Preset.PHONE, c.codec.mime, w, h, fps, bitrate,
            if (minOf(w, h) <= 720) 128_000 else 192_000, c.codec.tenBit,
        )
    }
}
