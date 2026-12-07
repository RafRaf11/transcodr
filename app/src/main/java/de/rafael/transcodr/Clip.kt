package de.rafael.transcodr

/** What ffprobe told us about a clip's first video stream (and the file). */
data class ClipInfo(
    val videoCodec: String,      // "h264", "hevc", …
    val profile: String?,        // "High 4:2:2", "Main 4:2:2 10", …
    val pixFmt: String,          // "yuv422p10le", …
    val width: Int,
    val height: Int,
    val fps: Double,
    val durationSec: Double,
    val sizeBytes: Long,
    val audioCodec: String?,
    val creationTime: String?,   // ISO 8601 from the container, e.g. 2026-11-30T14:02:11.000000Z
) {
    val format: PixelFormat get() = PixelFormat.parse(pixFmt)

    /**
     * Whether the S23's hardware decoder (and with it the gallery and WhatsApp)
     * can play this. Snapdragon 8 Gen 2: H.264 8-bit 4:2:0, HEVC up to 10-bit 4:2:0.
     */
    val playsOnPhone: Boolean
        get() = when (videoCodec) {
            "h264" -> format.chroma == "4:2:0" && format.bitDepth == 8
            "hevc" -> format.chroma == "4:2:0" && format.bitDepth <= 10
            else -> false
        }

    fun summary(): String = buildString {
        append(codecLabel(videoCodec))
        append(" · ${format.bitDepth}-bit ${format.chroma}")
        append(" · ${width}×$height")
        append(" · ${formatFps(fps)} fps")
        append(" · ${formatDuration(durationSec)}")
        append(" · ${formatBytes(sizeBytes)}")
    }
}

data class PixelFormat(val chroma: String, val bitDepth: Int) {
    companion object {
        private val yuv = Regex("""^yuvj?(4\d\d)p(\d+)?(le|be)?$""")

        fun parse(pixFmt: String): PixelFormat {
            yuv.matchEntire(pixFmt)?.let { m ->
                val c = m.groupValues[1]
                val depth = m.groupValues[2].toIntOrNull() ?: 8
                return PixelFormat("${c[0]}:${c[1]}:${c[2]}", depth)
            }
            return when (pixFmt) {
                "nv12", "nv21" -> PixelFormat("4:2:0", 8)
                "p010le", "p010be" -> PixelFormat("4:2:0", 10)
                "nv16" -> PixelFormat("4:2:2", 8)
                "p210le", "p210be" -> PixelFormat("4:2:2", 10)
                else -> PixelFormat("?", 8)
            }
        }
    }
}

fun codecLabel(codec: String) = when (codec) {
    "h264" -> "H.264"
    "hevc" -> "H.265"
    else -> codec.uppercase()
}

/** "50/1" or "30000/1001" → 50.0 / 29.97 */
fun parseRate(rate: String?): Double {
    if (rate.isNullOrBlank()) return 0.0
    val parts = rate.split('/')
    val num = parts[0].toDoubleOrNull() ?: return 0.0
    val den = parts.getOrNull(1)?.toDoubleOrNull() ?: 1.0
    return if (den == 0.0) 0.0 else num / den
}

fun formatFps(fps: Double): String =
    if (fps == Math.rint(fps)) fps.toInt().toString() else "%.2f".format(fps)

fun formatDuration(sec: Double): String {
    val s = sec.toLong()
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    else "%d:%02d".format(s / 60, s % 60)
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
    else -> "%.0f KB".format(b / 1024.0)
}

/** "ExceptionInInitializerError: … ← UnsatisfiedLinkError: …", so a bare class name never hides the cause. */
fun describe(e: Throwable): String =
    generateSequence(e) { it.cause }.take(4)
        .joinToString(" ← ") { "${it.javaClass.simpleName}: ${it.message ?: ""}".trimEnd(':', ' ') }
