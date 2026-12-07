package de.rafael.transcodr

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFprobeKit

object Probe {
    /** Runs ffprobe on a content URI. Blocking; call off the main thread. */
    fun run(context: Context, uri: Uri): Result<ClipInfo> = runCatching {
        val input = FFmpegKitConfig.getSafParameterForRead(context, uri)
        val session = FFprobeKit.getMediaInformation(input)
        val media = session.mediaInformation
            ?: error("ffprobe found no media (${session.returnCode})")
        val streams = media.streams
        val video = streams.firstOrNull { it.type == "video" } ?: error("No video stream")
        val audio = streams.firstOrNull { it.type == "audio" }
        val vProps = video.allProperties
        ClipInfo(
            videoCodec = video.codec ?: "?",
            profile = vProps?.optString("profile")?.takeIf { it.isNotBlank() },
            pixFmt = vProps?.optString("pix_fmt") ?: "?",
            width = video.width?.toInt() ?: 0,
            height = video.height?.toInt() ?: 0,
            fps = parseRate(video.averageFrameRate ?: video.realFrameRate),
            durationSec = media.duration?.toDoubleOrNull() ?: 0.0,
            sizeBytes = media.size?.toLongOrNull() ?: 0L,
            audioCodec = audio?.codec,
            rotation = clockwiseRotation(
                vProps?.optJSONArray("side_data_list")?.let { list ->
                    (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                        .firstOrNull { it.has("rotation") }?.optDouble("rotation")
                } ?: vProps?.optJSONObject("tags")?.optString("rotate")?.toDoubleOrNull()?.let { -it }
            ),
            colorTransfer = vProps?.optString("color_transfer")?.takeIf { it.isNotBlank() },
            creationTime = media.tags?.optString("creation_time")?.takeIf { it.isNotBlank() },
        )
    }
}
