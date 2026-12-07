package de.rafael.transcodr

/** FFmpeg argument lists and bitrates for the phone preset (Engine 2, see Engine.kt). */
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

    /** Output size guess; the hardware encoder overshoots VBR targets by ~25 %. */
    fun estimatedOutputBytes(info: ClipInfo): Long =
        ((phoneBitrate(info) * 1.3 + 192_000) / 8.0 * info.durationSec).toLong()

    fun audioArgs(input: String, output: String, limitSec: Double? = null) = buildList {
        addAll(listOf("-hide_banner", "-y", "-i", input))
        limitSec?.let { addAll(listOf("-t", it.toString())) }
        addAll(listOf("-map", "0:a:0", "-vn", "-c:a", "aac", "-b:a", "192k", "-ac", "2", output))
    }

    /** Software decode of the first video stream into raw frames for MediaCodec. */
    fun decodeArgs(input: String, pipe: String, pixFmt: String, limitSec: Double? = null) = buildList {
        // Keep frames in stored orientation (w×h as probed); the muxer gets the rotation as a hint.
        // Without this, portrait clips came out as h×w and were read as garbage.
        addAll(listOf("-hide_banner", "-y", "-noautorotate", "-i", input))
        limitSec?.let { addAll(listOf("-t", it.toString())) }
        addAll(listOf("-map", "0:v:0", "-an", "-sn", "-dn",
            "-vf", "format=$pixFmt", "-f", "rawvideo", "-pix_fmt", pixFmt, pipe))
    }

    /** Stream copy: MediaMuxer's video + FFmpeg's AAC + the source's metadata, index at the front. */
    fun remuxArgs(video: String, audio: String?, source: String, output: String, rotation: Int = 0): List<String> = buildList {
        addAll(listOf("-hide_banner", "-y"))
        // -display_rotation is counter-clockwise; rotation is clockwise.
        if (rotation != 0) addAll(listOf("-display_rotation:v:0", ((360 - rotation) % 360).toString()))
        addAll(listOf("-i", video))
        if (audio != null) addAll(listOf("-i", audio))
        addAll(listOf("-i", source))
        addAll(listOf("-map", "0:v:0"))
        if (audio != null) addAll(listOf("-map", "1:a:0"))
        addAll(listOf("-c", "copy", "-map_metadata", if (audio != null) "2" else "1"))
        addAll(listOf("-tag:v", "hvc1", "-movflags", "+faststart+use_metadata_tags", output))
    }
}
