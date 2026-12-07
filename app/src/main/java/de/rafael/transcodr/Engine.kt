package de.rafael.transcodr

import android.content.Context
import android.graphics.ImageFormat
import android.media.ImageWriter
import android.net.Uri
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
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

    /**
     * How raw frames reach the encoder. The S23's c2.qti.hevc.encoder garbled
     * P010 written through getInputImage (v0.2.1), so the encoder test tries all.
     */
    enum class Mode(val label: String, val tenBit: Boolean) {
        IMAGE10("image10", true),     // ByteBuffer mode, Image planes
        BUFFER10("buffer10", true),   // ByteBuffer mode, stride/slice-height from inputFormat
        SURFACE10("surface10", true), // input Surface fed by ImageWriter(YCBCR_P010)
        IMAGE8("image8", false),      // 8-bit NV12 through Image planes
    }

    /** Converts [input] to [out]. Returns a short description of the encoder used. */
    fun run(
        input: Uri, info: ClipInfo, spec: OutputSpec, work: File, out: File,
        mode: Mode = if (spec.tenBit) Mode.IMAGE10 else Mode.IMAGE8,
        limitSec: Double? = null,
        startSec: Double = 0.0,
        diagnostics: Boolean = false,
        onProgress: (progress: Float, fps: Float) -> Unit,
    ): String {
        val audio = File(work, "audio.m4a")
        val muxed = File(work, "muxed.mp4")
        try {
            if (info.audioCodec != null) {
                onProgress(0f, 0f)
                ffmpeg(Presets.audioArgs(saf(input), audio.path, spec.audioBitrate, limitSec, startSec), "audio")
            }
            val enc = pickEncoder(spec.mime, spec.width, spec.height, mode.tenBit)
                ?: error("No hardware ${spec.mime} encoder for ${spec.width}×${spec.height} (${mode.label})")
            encode(input, info, spec, enc, mode, limitSec, startSec, diagnostics, muxed, onProgress)
            ffmpeg(Presets.remuxArgs(muxed.path, audio.takeIf { it.exists() }?.path, saf(input), out.path,
                info.rotation, hevc = spec.mime == MediaFormat.MIMETYPE_VIDEO_HEVC), "remux")
            return spec.label + if (info.isHlg && mode.tenBit) " HLG" else ""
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
        input: Uri, info: ClipInfo, spec: OutputSpec, encName: String, mode: Mode, limitSec: Double?, startSec: Double, diagnostics: Boolean,
        muxedFile: File, onProgress: (Float, Float) -> Unit,
    ) {
        val w = spec.width; val h = spec.height
        val bps = if (mode.tenBit) 2 else 1
        val pixFmt = if (mode.tenBit) "p010le" else "nv12"
        val frameBytes = w * h * bps * 3 / 2
        val seconds = limitSec?.let { minOf(it, info.durationSec) } ?: info.durationSec
        val totalFrames = (spec.fps * seconds).coerceAtLeast(1.0)
        log("encoder $encName, ${spec.label} ${w}×$h @ ${spec.fps} fps, ${spec.videoBitrate / 1000} kbit/s, " +
            "mode ${mode.label}, frame $frameBytes B, rotation ${info.rotation}")
        val avcHigh = spec.mime == MediaFormat.MIMETYPE_VIDEO_AVC && MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .codecInfos.first { it.name == encName }.getCapabilitiesForType(spec.mime)
            .profileLevels.any { it.profile == CodecProfileLevel.AVCProfileHigh }

        val format = MediaFormat.createVideoFormat(spec.mime, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, when (mode) {
                Mode.SURFACE10 -> CodecCapabilities.COLOR_FormatSurface
                Mode.IMAGE8 -> CodecCapabilities.COLOR_FormatYUV420Flexible
                else -> CodecCapabilities.COLOR_FormatYUVP010
            })
            setInteger(MediaFormat.KEY_BIT_RATE, spec.videoBitrate.toInt())
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            setFloat(MediaFormat.KEY_FRAME_RATE, spec.fps.toFloat())
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (mode.tenBit) setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.HEVCProfileMain10)
            if (avcHigh) setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.AVCProfileHigh)
            if (info.isHlg && mode.tenBit) {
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
        var writer: ImageWriter? = null
        if (mode == Mode.SURFACE10) {
            val surface = codec.createInputSurface()
            writer = ImageWriter.newInstance(surface, 3, ImageFormat.YCBCR_P010)
        }
        codec.start()
        if (mode == Mode.BUFFER10) {
            val f = codec.inputFormat
            log("inputFormat $f")
        }

        // Output side on its own thread: with a Surface the input side can block.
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
            Presets.decodeArgs(saf(input), pipe, Presets.filter(info, spec, pixFmt), pixFmt, limitSec, startSec).toTypedArray(),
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
                    if (frames == 0L) {
                        log("first read: $got of $frameBytes bytes; head ${frame.take(16).joinToString(" ") { "%02x".format(it) }}")
                        if (diagnostics && !eof) runCatching { dumpLuma(frame, w, h, bps, mode.label) }
                            .onFailure { log("dump failed: ${describe(it)}") }
                    }
                    val ptsUs = pts(frames, spec.fps)
                    if (writer != null) {
                        if (eof) { codec.signalEndOfInputStream(); break }
                        val img = writer.dequeueInputImage()
                        if (frames == 0L) logImage(img)
                        fill(img, frame, w, h, bps)
                        img.timestamp = ptsUs * 1000
                        writer.queueInputImage(img)
                    } else {
                        var idx: Int
                        do {
                            if (cancelled) throw Cancelled()
                            idx = codec.dequeueInputBuffer(20_000)
                        } while (idx < 0)
                        if (eof) {
                            codec.queueInputBuffer(idx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            break
                        }
                        if (mode == Mode.BUFFER10) {
                            val buf = codec.getInputBuffer(idx)!!
                            val size = fillLinear(buf, codec.inputFormat, frame, w, h, bps)
                            codec.queueInputBuffer(idx, 0, size, ptsUs, 0)
                        } else {
                            val capacity = codec.getInputBuffer(idx)!!.capacity()
                            val img = codec.getInputImage(idx) ?: error("Encoder gives no input image")
                            if (frames == 0L) logImage(img)
                            fill(img, frame, w, h, bps)
                            codec.queueInputBuffer(idx, 0, capacity, ptsUs, 0)
                        }
                    }
                    frames++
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
            writer?.close()
            runCatching { muxer.stop() }; muxer.release()
        }
        if (cancelled) throw Cancelled()
        val rc = session?.returnCode
        if (!ReturnCode.isSuccess(rc) || frames == 0L) {
            error("Decoder: " + synchronized(ffLog) { ffLog.joinToString("").lines().filter { it.isNotBlank() }.takeLast(5).joinToString("\n") })
        }
        log("encoded $frames frames")
    }

    /** Test only: saves the raw frame's luma, 1/4 size, as Pictures/Transcodr/frame0_<mode>.png. */
    private fun dumpLuma(src: ByteArray, w: Int, h: Int, bps: Int, label: String) {
        val sw = w / 4; val sh = h / 4
        val px = IntArray(sw * sh)
        for (y in 0 until sh) for (x in 0 until sw) {
            val i = ((y * 4) * w + x * 4) * bps + (bps - 1) // high byte of the sample
            val v = src[i].toInt() and 0xff
            px[y * sw + x] = (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bmp = android.graphics.Bitmap.createBitmap(px, sw, sh, android.graphics.Bitmap.Config.ARGB_8888)
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "frame0_$label.png")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Transcodr")
        }
        val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        context.contentResolver.openOutputStream(uri)!!.use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        log("saved frame0_$label.png")
    }

    private fun logImage(img: Image) = log("input image fmt ${img.format} ${img.width}×${img.height} " +
        img.planes.joinToString { "row ${it.rowStride} px ${it.pixelStride} cap ${it.buffer.capacity()}" })

    /**
     * Classic ByteBuffer layout: Y rows at stride, UV plane starting at
     * stride × slice-height. Returns the byte count to queue.
     */
    private fun fillLinear(buf: java.nio.ByteBuffer, f: MediaFormat, src: ByteArray, w: Int, h: Int, bps: Int): Int {
        val stride = f.getIntegerOr(MediaFormat.KEY_STRIDE, w * bps)
        val slice = f.getIntegerOr(MediaFormat.KEY_SLICE_HEIGHT, h)
        val row = w * bps
        buf.clear()
        for (r in 0 until h) { buf.position(r * stride); buf.put(src, r * row, row) }
        val uvStart = stride * slice
        for (r in 0 until h / 2) { buf.position(uvStart + r * stride); buf.put(src, w * h * bps + r * row, row) }
        return uvStart + stride * (h / 2)
    }

    private fun MediaFormat.getIntegerOr(key: String, def: Int) =
        if (containsKey(key)) getInteger(key).takeIf { it > 0 } ?: def else def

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
