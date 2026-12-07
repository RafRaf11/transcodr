package de.rafael.transcodr

/**
 * FFmpeg argument lists. Engine 1: software decode (any profile, incl. 4:2:2),
 * hardware HEVC encode. FFmpeg's MediaCodec encoder takes 8-bit input only
 * (yuv420p/nv12), so this engine writes 8-bit 4:2:0; 10-bit is Engine 2 (PLAN.md).
 */
object Presets {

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

    fun estimatedOutputBytes(info: ClipInfo): Long =
        ((phoneBitrate(info) + 192_000) / 8.0 * info.durationSec * 1.05).toLong()

    fun phone(input: String, output: String, info: ClipInfo): List<String> {
        val gop = maxOf(1, Math.round(info.fps).toInt()) // one keyframe per second
        return buildList {
            addAll(listOf("-hide_banner", "-y"))
            addAll(listOf("-i", input))
            // First video and (if there is one) first audio stream. Sony's
            // timecode/meta data track is left out on purpose.
            addAll(listOf("-map", "0:v:0", "-map", "0:a:0?"))
            addAll(listOf("-map_metadata", "0"))
            addAll(listOf("-vf", "format=nv12"))
            addAll(listOf("-c:v", "hevc_mediacodec"))
            addAll(listOf("-b:v", phoneBitrate(info).toString()))
            addAll(listOf("-bitrate_mode", "vbr"))
            addAll(listOf("-g", gop.toString()))
            addAll(listOf("-tag:v", "hvc1"))
            addAll(listOf("-c:a", "aac", "-b:a", "192k", "-ac", "2"))
            addAll(listOf("-movflags", "+faststart+use_metadata_tags"))
            add(output)
        }
    }
}
