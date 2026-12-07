package de.rafael.transcodr

import android.content.Context
import android.net.Uri
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.PowerManager
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch

/**
 * Engine 2: FFmpeg only decodes (software, so 4:2:2 works) and writes raw
 * P010/NV12 frames into a pipe; Android's own MediaCodec HEVC encoder (Main10
 * when possible) encodes them and MediaMuxer writes the MP4 with proper
 * parameter sets, so players can seek. A final FFmpeg stream copy joins that
 * video with FFmpeg's AAC audio, adds the source metadata (creation date) and
 * moves the index to the front. (FFmpeg refused MediaMuxer's AAC track.)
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
    /**
     * [source] is the clip as probed; [info] the clip as the output will be
     * (Job.effectiveInfo: cropped, slowed down, colour-fixed). [totalFrames] is
     * the number of source frames that get decoded (for progress).
     */
    fun run(
        input: Uri, source: ClipInfo, info: ClipInfo, spec: OutputSpec, work: File, out: File,
        limitSec: Double? = null,
        startSec: Double = 0.0,
        effects: Effects = Effects(),
        totalFrames: Double = (spec.fps * info.durationSec).coerceAtLeast(1.0),
        onPaused: (Boolean) -> Unit = {},
        onProgress: (progress: Float, fps: Float) -> Unit,
    ): String {
        val audio = File(work, "audio.m4a")
        val muxed = File(work, "muxed.mp4")
        try {
            if (info.audioCodec != null) {
                onProgress(0f, 0f)
                ffmpeg(Presets.audioArgs(saf(input), audio.path, spec.audioBitrate, limitSec, startSec), "audio")
            }
            val pre = mutableListOf<String>()
            // Stabilisation is two passes: motion analysis (about as slow as the encode), then transform.
            val stabShare = if (effects.stabilize) 0.4f else 0f
            if (effects.stabilize) {
                val trf = File(work, "motion.trf")
                val seconds = limitSec ?: source.durationSec
                ffmpegAsync(Presets.stabDetectArgs(saf(input), trf.path, limitSec, startSec), "stabilise") { ms ->
                    onProgress((ms / 1000.0 / seconds).toFloat().coerceIn(0f, 1f) * stabShare, 0f)
                }
                pre += Presets.stabTransform(trf.path)
            }
            if (effects.crop916 != null && Effects.canCrop(source)) pre += Effects.cropFilter(source, effects.crop916)
            val post = Luts.write(effects.color, work)?.let { Presets.lutFilters(it.path) } ?: emptyList()
            val enc = pickEncoder(spec.mime, spec.width, spec.height, spec.tenBit)
                ?: error("No hardware ${spec.mime} encoder for ${spec.width}×${spec.height}")
            encode(input, info, spec, enc, limitSec, startSec, muxed, pre, post, totalFrames, onPaused) { p, fps ->
                onProgress(stabShare + p * (1 - stabShare), fps)
            }
            ffmpeg(Presets.remuxArgs(muxed.path, audio.takeIf { it.exists() }?.path, saf(input), out.path,
                info.rotation, hevc = spec.mime == MediaFormat.MIMETYPE_VIDEO_HEVC), "remux")
            return spec.label + if (info.isHlg && spec.tenBit) " HLG" else ""
        } finally {
            audio.delete(); muxed.delete()
        }
    }

    // ---------------------------------------------------------------- encoder

    private fun pickEncoder(mime: String, w: Int, h: Int, tenBit: Boolean): String? {
        val p010 = CodecCapabilities.COLOR_FormatYUVP010
        val flex = CodecCapabilities.COLOR_FormatYUV420Flexible
        for (ci in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
            if (!ci.isEncoder || ci.isSoftwareOnly) continue
            if (ci.supportedTypes.none { it.equals(mime, true) }) continue
            val caps = ci.getCapabilitiesForType(mime)
            if (caps.videoCapabilities?.isSizeSupported(w, h) != true) continue
            if (tenBit) {
                val main10 = caps.profileLevels.any { it.profile == CodecProfileLevel.HEVCProfileMain10 }
                if (main10 && p010 in caps.colorFormats) return ci.name
            } else if (flex in caps.colorFormats) {
                return ci.name
            }
        }
        return null
    }

    private fun encode(
        input: Uri, info: ClipInfo, spec: OutputSpec, encName: String, limitSec: Double?, startSec: Double,
        muxedFile: File, pre: List<String>, post: List<String>, totalFrames: Double,
        onPaused: (Boolean) -> Unit, onProgress: (Float, Float) -> Unit,
    ) {
        val w = spec.width; val h = spec.height
        val bps = if (spec.tenBit) 2 else 1
        val pixFmt = if (spec.tenBit) "p010le" else "nv12"
        val frameBytes = w * h * bps * 3 / 2
        log("encoder $encName, ${spec.label} ${w}×$h @ ${spec.fps} fps, ${spec.videoBitrate / 1000} kbit/s, " +
            "frame $frameBytes B, rotation ${info.rotation}")
        val avcHigh = spec.mime == MediaFormat.MIMETYPE_VIDEO_AVC && MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .codecInfos.first { it.name == encName }.getCapabilitiesForType(spec.mime)
            .profileLevels.any { it.profile == CodecProfileLevel.AVCProfileHigh }

        val format = MediaFormat.createVideoFormat(spec.mime, w, h).apply {
            // Frames go in through getInputImage: P010 for 10-bit, flexible 4:2:0 (NV12) for 8-bit.
            setInteger(MediaFormat.KEY_COLOR_FORMAT,
                if (spec.tenBit) CodecCapabilities.COLOR_FormatYUVP010 else CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, spec.videoBitrate.toInt())
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            setFloat(MediaFormat.KEY_FRAME_RATE, spec.fps.toFloat())
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (spec.tenBit) setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.HEVCProfileMain10)
            if (avcHigh) setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.AVCProfileHigh)
            if (info.isHlg && spec.tenBit) {
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
            } else {
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        }
        val codec = MediaCodec.createByCodecName(encName)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        // Output side on its own thread, so input and output never wait on each other.
        val muxer = MediaMuxer(muxedFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        if (info.rotation != 0) muxer.setOrientationHint(info.rotation)
        var drainError: Throwable? = null
        val drainer = Thread({
            try {
                val outInfo = MediaCodec.BufferInfo()
                var track = -1
                while (true) {
                    val idx = codec.dequeueOutputBuffer(outInfo, 20_000)
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat); muxer.start()
                    } else if (idx >= 0) {
                        val buf = codec.getOutputBuffer(idx)!!
                        val config = outInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!config && outInfo.size > 0 && track >= 0) muxer.writeSampleData(track, buf, outInfo)
                        codec.releaseOutputBuffer(idx, false)
                        if (outInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    } else if (cancelled) break
                }
            } catch (t: Throwable) { drainError = t }
        }, "drain")
        drainer.start()

        val pipe = FFmpegKitConfig.registerNewFFmpegPipe(context)
        val readerOpen = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = CountDownLatch(1)
        val ffLog = ArrayDeque<String>()
        session = FFmpegKit.executeWithArgumentsAsync(
            Presets.decodeArgs(saf(input), pipe, Presets.filter(info, spec, pixFmt, pre, post), pixFmt, limitSec, startSec).toTypedArray(),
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
            FileInputStream(pipe).use { inp ->
                readerOpen.set(true)
                val frame = ByteArray(frameBytes)
                while (true) {
                    if (cancelled) throw Cancelled()
                    drainError?.let { throw it }
                    val got = readFully(inp, frame)
                    val eof = got < frameBytes
                    val ptsUs = pts(frames, spec.fps)
                    var idx: Int
                    do {
                        if (cancelled) throw Cancelled()
                        idx = codec.dequeueInputBuffer(20_000)
                    } while (idx < 0)
                    if (eof) {
                        codec.queueInputBuffer(idx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        break
                    }
                    val capacity = codec.getInputBuffer(idx)!!.capacity()
                    val img = codec.getInputImage(idx) ?: error("Encoder gives no input image")
                    if (frames == 0L) logImage(img)
                    fill(img, frame, w, h, bps)
                    codec.queueInputBuffer(idx, 0, capacity, ptsUs, 0)
                    frames++
                    if (frames % 25 == 0L) coolDown(onPaused)
                    if (frames % 10 == 0L) {
                        val secs = (System.nanoTime() - started) / 1e9
                        onProgress((frames / totalFrames).toFloat().coerceIn(0f, 1f), (frames / secs).toFloat())
                    }
                }
            }
            drainer.join()
            drainError?.let { throw it }
            ok = true
        } finally {
            if (!ok) {
                // Stop FFmpeg before it writes into a pipe nobody reads any more.
                session?.let { FFmpegKit.cancel(it.sessionId) }
                runCatching { codec.signalEndOfInputStream() }
                drainer.join(3000)
            }
            done.await()
            FFmpegKitConfig.closeFFmpegPipe(pipe)
            runCatching { codec.stop() }; codec.release()
            runCatching { muxer.stop() }; muxer.release()
        }
        if (cancelled) throw Cancelled()
        val rc = session?.returnCode
        if (!ReturnCode.isSuccess(rc) || frames == 0L) {
            error("Decoder: " + synchronized(ffLog) { ffLog.joinToString("").lines().filter { it.isNotBlank() }.takeLast(5).joinToString("\n") })
        }
        log("encoded $frames frames")
    }

    private fun logImage(img: Image) = log("input image fmt ${img.format} ${img.width}×${img.height} " +
        img.planes.joinToString { "row ${it.rowStride} px ${it.pixelStride} cap ${it.buffer.capacity()}" })

    /**
     * Thermal pause: at SEVERE the phone throttles hard and gets uncomfortably hot.
     * Stop feeding frames (FFmpeg then blocks on the full pipe) until it is back
     * at LIGHT or cooler, checking every 5 s.
     */
    private fun coolDown(onPaused: (Boolean) -> Unit) {
        val pm = context.getSystemService(PowerManager::class.java)
        if (pm.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE) return
        log("thermal status ${pm.currentThermalStatus}: pausing")
        onPaused(true)
        val since = System.nanoTime()
        while (!cancelled && pm.currentThermalStatus > PowerManager.THERMAL_STATUS_LIGHT) Thread.sleep(5000)
        log("resumed after ${(System.nanoTime() - since) / 1_000_000_000} s")
        onPaused(false)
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

    /** Like [ffmpeg], but cancellable while running and with progress (ms of media processed). */
    private fun ffmpegAsync(args: List<String>, what: String, onTimeMs: (Double) -> Unit) {
        if (cancelled) throw Cancelled()
        log("ffmpeg[$what] " + args.joinToString(" "))
        val done = CountDownLatch(1)
        val s = FFmpegKit.executeWithArgumentsAsync(args.toTypedArray(), { done.countDown() }, null, { st -> onTimeMs(st.time) })
        session = s
        done.await()
        if (ReturnCode.isCancel(s.returnCode) || cancelled) throw Cancelled()
        if (!ReturnCode.isSuccess(s.returnCode)) {
            error("FFmpeg $what failed: " + s.allLogsAsString.lines().filter { it.isNotBlank() }.takeLast(5).joinToString("\n"))
        }
    }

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
