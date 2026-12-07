package de.rafael.transcodr

import android.content.Context
import android.net.Uri
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch

/**
 * Engine 2: FFmpeg only decodes (software, so 4:2:2 works) and writes raw
 * P010/NV12 frames into a pipe; Android's own MediaCodec HEVC encoder (Main10
 * when possible) encodes them and MediaMuxer writes the MP4 with proper
 * parameter sets, so players can seek. A final FFmpeg stream copy adds the
 * source metadata (creation date) and moves the index to the front.
 *
 * FFmpeg's hevc_mediacodec (Engine 1) was dropped: it put VPS/SPS/PPS only in
 * the first frame, and the gallery froze after every seek.
 */
class Engine(
    private val context: Context,
    private val log: (String) -> Unit,
) {
    @Volatile private var cancelled = false
    @Volatile private var session: FFmpegSession? = null

    class Cancelled : Exception("Cancelled")

    fun cancel() {
        cancelled = true
        session?.let { FFmpegKit.cancel(it.sessionId) }
    }

    /** ffmpeg-kit closes a SAF descriptor after one use, so every FFmpeg call gets a fresh one. */
    private fun saf(uri: Uri) = FFmpegKitConfig.getSafParameterForRead(context, uri)

    /** Converts [input] to [out]. Returns a short description of the encoder used. */
    fun run(
        input: Uri, info: ClipInfo, work: File, out: File,
        onProgress: (progress: Float, fps: Float) -> Unit,
    ): String {
        val audio = File(work, "audio.m4a")
        val muxed = File(work, "muxed.mp4")
        try {
            if (info.audioCodec != null) {
                onProgress(0f, 0f)
                ffmpeg(Presets.audioArgs(saf(input), audio.path), "audio")
            }
            val hdr = info.isHlg
            val picked = pickEncoder(info.width, info.height, tenBit = true)
                ?: pickEncoder(info.width, info.height, tenBit = false)
                ?: error("No hardware HEVC encoder for ${info.width}×${info.height}")
            val used = try {
                encode(input, info, picked, audio.takeIf { it.exists() }, muxed, onProgress)
            } catch (e: Cancelled) {
                throw e
            } catch (e: Exception) {
                if (!picked.tenBit) throw e
                log("10-bit encode failed (${describe(e)}), retrying in 8-bit")
                val eight = pickEncoder(info.width, info.height, tenBit = false) ?: throw e
                encode(input, info, eight, audio.takeIf { it.exists() }, muxed, onProgress)
            }
            ffmpeg(Presets.remuxArgs(muxed.path, saf(input), out.path), "remux")
            return used + if (hdr) " HLG" else ""
        } finally {
            audio.delete(); muxed.delete()
        }
    }

    // ---------------------------------------------------------------- encoder

    data class Picked(val name: String, val colorFormat: Int, val tenBit: Boolean)

    private fun pickEncoder(w: Int, h: Int, tenBit: Boolean): Picked? {
        val p010 = CodecCapabilities.COLOR_FormatYUVP010
        val flex = CodecCapabilities.COLOR_FormatYUV420Flexible
        for (ci in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
            if (!ci.isEncoder || ci.isSoftwareOnly) continue
            if (ci.supportedTypes.none { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) }) continue
            val caps = ci.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC)
            if (caps.videoCapabilities?.isSizeSupported(w, h) != true) continue
            if (tenBit) {
                val main10 = caps.profileLevels.any { it.profile == CodecProfileLevel.HEVCProfileMain10 }
                if (main10 && p010 in caps.colorFormats) return Picked(ci.name, p010, true)
            } else if (flex in caps.colorFormats) {
                return Picked(ci.name, flex, false)
            }
        }
        return null
    }

    private fun encode(
        input: Uri, info: ClipInfo, enc: Picked, audio: File?, muxedFile: File,
        onProgress: (Float, Float) -> Unit,
    ): String {
        val w = info.width; val h = info.height
        val bps = if (enc.tenBit) 2 else 1
        val pixFmt = if (enc.tenBit) "p010le" else "nv12"
        val frameBytes = w * h * bps * 3 / 2
        val totalFrames = (info.fps * info.durationSec).coerceAtLeast(1.0)
        log("encoder ${enc.name}, ${if (enc.tenBit) "Main10 P010" else "Main NV12"}, frame $frameBytes B")

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, enc.colorFormat)
            setInteger(MediaFormat.KEY_BIT_RATE, Presets.phoneBitrate(info).toInt())
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            setFloat(MediaFormat.KEY_FRAME_RATE, info.fps.toFloat())
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (enc.tenBit) setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.HEVCProfileMain10)
            if (info.isHlg && enc.tenBit) {
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
            } else {
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        }
        val codec = MediaCodec.createByCodecName(enc.name)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        val muxer = MediaMuxer(muxedFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val audioSrc = audio?.let { a ->
            MediaExtractor().apply { setDataSource(a.path); selectTrack(0) }
        }
        var videoTrack = -1
        var audioTrack = -1
        var muxing = false
        val audioBuf = ByteBuffer.allocate(256 * 1024)
        val audioInfo = MediaCodec.BufferInfo()
        val outInfo = MediaCodec.BufferInfo()

        fun writeAudioUntil(ptsUs: Long) {
            val ex = audioSrc ?: return
            while (true) {
                val t = ex.sampleTime
                if (t < 0 || t > ptsUs) return
                val n = ex.readSampleData(audioBuf, 0)
                if (n < 0) return
                audioInfo.set(0, n, t, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(audioTrack, audioBuf, audioInfo)
                ex.advance()
            }
        }

        var sawEos = false
        fun drain(timeoutUs: Long) {
            while (true) {
                val idx = codec.dequeueOutputBuffer(outInfo, timeoutUs)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        videoTrack = muxer.addTrack(codec.outputFormat)
                        audioSrc?.let { audioTrack = muxer.addTrack(it.getTrackFormat(0)) }
                        muxer.start(); muxing = true
                    }
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)!!
                        val config = outInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!config && outInfo.size > 0 && muxing) {
                            writeAudioUntil(outInfo.presentationTimeUs)
                            muxer.writeSampleData(videoTrack, buf, outInfo)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (outInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { sawEos = true; return }
                    }
                }
            }
        }

        val pipe = FFmpegKitConfig.registerNewFFmpegPipe(context)
        val readerOpen = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = CountDownLatch(1)
        val ffLog = ArrayDeque<String>()
        session = FFmpegKit.executeWithArgumentsAsync(
            Presets.decodeArgs(saf(input), pipe, pixFmt).toTypedArray(),
            {
                // If FFmpeg died before opening the pipe, our open() would block forever.
                if (!readerOpen.get()) Thread { runCatching { FileOutputStream(pipe).close() } }
                    .apply { isDaemon = true }.start()
                done.countDown()
            },
            { l -> synchronized(ffLog) { ffLog.addLast(l.message); while (ffLog.size > 30) ffLog.removeFirst() } },
            null,
        )
        val started = System.nanoTime()
        var frames = 0L
        var ok = false
        try {
            FileInputStream(pipe).use { input ->
                readerOpen.set(true)
                val frame = ByteArray(frameBytes)
                while (true) {
                    if (cancelled) throw Cancelled()
                    val got = readFully(input, frame)
                    var inIdx: Int
                    do { inIdx = codec.dequeueInputBuffer(10_000); if (inIdx < 0) drain(0) } while (inIdx < 0)
                    if (got < frameBytes) {
                        codec.queueInputBuffer(inIdx, 0, 0, pts(frames, info.fps), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        break
                    }
                    val capacity = codec.getInputBuffer(inIdx)!!.capacity()
                    val img = codec.getInputImage(inIdx) ?: error("Encoder gives no input image")
                    if (frames == 0L) log("input image ${img.width}×${img.height} " +
                        img.planes.joinToString { "row ${it.rowStride} px ${it.pixelStride}" })
                    fill(img, frame, w, h, bps)
                    codec.queueInputBuffer(inIdx, 0, capacity, pts(frames, info.fps), 0)
                    frames++
                    drain(0)
                    if (frames % 10 == 0L) {
                        val secs = (System.nanoTime() - started) / 1e9
                        onProgress((frames / totalFrames).toFloat().coerceIn(0f, 1f), (frames / secs).toFloat())
                    }
                }
            }
            while (!sawEos) drain(10_000)
            writeAudioUntil(Long.MAX_VALUE)
            ok = true
        } finally {
            // Stop FFmpeg before it writes into a pipe nobody reads any more.
            if (!ok) session?.let { FFmpegKit.cancel(it.sessionId) }
            done.await()
            FFmpegKitConfig.closeFFmpegPipe(pipe)
            runCatching { codec.stop() }; codec.release()
            runCatching { if (muxing) muxer.stop() }; muxer.release()
            audioSrc?.release()
        }
        if (cancelled) throw Cancelled()
        val rc = session?.returnCode
        if (!ReturnCode.isSuccess(rc) || frames == 0L) {
            error("Decoder: " + synchronized(ffLog) { ffLog.joinToString("").lines().filter { it.isNotBlank() }.takeLast(5).joinToString("\n") })
        }
        log("encoded $frames frames")
        return if (enc.tenBit) "H.265 10-bit" else "H.265 8-bit"
    }

    private fun pts(frame: Long, fps: Double) = (frame * 1_000_000.0 / fps).toLong()

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) break
            off += n
        }
        return off
    }

    /** Copies one semi-planar frame (Y plane, then interleaved UV) into the encoder's image. */
    private fun fill(img: Image, src: ByteArray, w: Int, h: Int, bps: Int) {
        val y = img.planes[0]
        val yRow = w * bps
        val yb = y.buffer
        for (r in 0 until h) { yb.position(r * y.rowStride); yb.put(src, r * yRow, yRow) }

        val base = w * h * bps
        val u = img.planes[1]; val v = img.planes[2]
        val uvRow = w * bps
        if (u.pixelStride == 2 * bps) {
            // Semi-planar like the source (U first): copy whole rows into the U plane.
            val ub = u.buffer
            for (r in 0 until h / 2) {
                val off = base + r * uvRow
                val pos = r * u.rowStride
                val room = ub.limit() - pos
                ub.position(pos)
                if (room >= uvRow) ub.put(src, off, uvRow)
                else {
                    // The U view ends before the very last V sample.
                    ub.put(src, off, room)
                    val vb = v.buffer
                    vb.position(r * v.rowStride + (w / 2 - 1) * v.pixelStride)
                    vb.put(src, off + uvRow - bps, bps)
                }
            }
        } else {
            val ub = u.buffer; val vb = v.buffer
            for (r in 0 until h / 2) {
                val off = base + r * uvRow
                for (c in 0 until w / 2) {
                    val s = off + c * 2 * bps
                    ub.position(r * u.rowStride + c * u.pixelStride); ub.put(src, s, bps)
                    vb.position(r * v.rowStride + c * v.pixelStride); vb.put(src, s + bps, bps)
                }
            }
        }
    }

    // ----------------------------------------------------------------- ffmpeg

    private fun ffmpeg(args: List<String>, what: String) {
        if (cancelled) throw Cancelled()
        log("ffmpeg[$what] " + args.joinToString(" "))
        val tail = ArrayDeque<String>()
        val s = FFmpegKit.executeWithArguments(args.toTypedArray())
        session = s
        if (ReturnCode.isCancel(s.returnCode) || cancelled) throw Cancelled()
        if (!ReturnCode.isSuccess(s.returnCode)) {
            s.allLogsAsString.lines().filter { it.isNotBlank() }.takeLast(5).forEach { tail.addLast(it) }
            error("FFmpeg $what failed: " + tail.joinToString("\n"))
        }
    }
}
