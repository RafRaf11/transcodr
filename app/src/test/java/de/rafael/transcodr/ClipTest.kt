package de.rafael.transcodr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipTest {
    private fun clip(codec: String, pixFmt: String, w: Int = 3840, h: Int = 2160, fps: Double = 25.0) =
        ClipInfo(codec, null, pixFmt, w, h, fps, 60.0, 1L shl 30, "pcm_s16be", null)

    @Test fun pixelFormats() {
        assertEquals(PixelFormat("4:2:2", 10), PixelFormat.parse("yuv422p10le"))
        assertEquals(PixelFormat("4:2:0", 8), PixelFormat.parse("yuvj420p"))
        assertEquals(PixelFormat("4:2:0", 10), PixelFormat.parse("p010le"))
        assertEquals(PixelFormat("4:4:4", 12), PixelFormat.parse("yuv444p12le"))
    }

    @Test fun xavcS422NeedsConversion() = assertFalse(clip("h264", "yuv422p10le").playsOnPhone)
    @Test fun xavcS420_8bitPlays() = assertTrue(clip("h264", "yuv420p").playsOnPhone)
    @Test fun h264_10bit420NeedsConversion() = assertFalse(clip("h264", "yuv420p10le").playsOnPhone)
    @Test fun xavcHs420Plays() = assertTrue(clip("hevc", "yuv420p10le").playsOnPhone)
    @Test fun xavcHs422NeedsConversion() = assertFalse(clip("hevc", "yuv422p10le").playsOnPhone)

    @Test fun rates() {
        assertEquals(50.0, parseRate("50/1"), 1e-9)
        assertEquals(29.97, parseRate("30000/1001"), 1e-3)
        assertEquals(0.0, parseRate("0/0"), 1e-9)
    }

    @Test fun bitrates() {
        assertEquals(45_000_000L, Presets.phoneBitrate(clip("h264", "yuv422p10le")))
        assertEquals(60_000_000L, Presets.phoneBitrate(clip("h264", "yuv422p10le", fps = 100.0)))
        assertEquals(15_000_000L, Presets.phoneBitrate(clip("h264", "yuv422p10le", 1920, 1080)))
    }

    @Test fun decodeArgsWriteRawFramesToPipe() {
        val a = Presets.decodeArgs("in", "/pipe", "format=p010le", "p010le")
        assertEquals("/pipe", a.last())
        assertEquals("rawvideo", a[a.indexOf("-f") + 1])
        assertEquals("p010le", a[a.indexOf("-pix_fmt") + 1])
    }

    @Test fun remuxJoinsVideoAudioAndSourceMetadata() {
        val a = Presets.remuxArgs("v.mp4", "a.m4a", "src", "o.mp4")
        assertEquals("copy", a[a.indexOf("-c") + 1])
        assertEquals("2", a[a.indexOf("-map_metadata") + 1])
        assertTrue(a.containsAll(listOf("0:v:0", "1:a:0")))
        assertEquals("o.mp4", a.last())
        val noAudio = Presets.remuxArgs("v.mp4", null, "src", "o.mp4")
        assertEquals("1", noAudio[noAudio.indexOf("-map_metadata") + 1])
        assertFalse(noAudio.contains("1:a:0"))
    }

    @Test fun hlgDetected() {
        assertTrue(clip("hevc", "yuv422p10le").copy(colorTransfer = "arib-std-b67").isHlg)
        assertFalse(clip("hevc", "yuv422p10le").copy(colorTransfer = "bt709").isHlg)
    }

    @Test fun progressTextDoesNotThrow() =
        assertEquals("42 % · 12.5 fps · 1:05 left", progressText(0.42f, 12.5f, 65))

    @Test fun profiles() {
        assertEquals("High 4:2:2", profileName("h264", "122"))
        assertEquals("High", profileName("h264", "100"))
        assertEquals("Main 10", profileName("hevc", "Main 10"))
    }

    @Test fun keyframeStats() {
        val csv = "0.000000,K__\n0.020000,___\n1.000000,K__\n1.020000,___\n"
        val k = KeyframeStats.parse(csv, 3.0)
        assertEquals(4, k.packets); assertEquals(2, k.keyframes); assertEquals(2.0, k.maxGapSec, 1e-9)
    }

    @Test fun rotation() {
        assertEquals(90, clockwiseRotation(-90.0))
        assertEquals(270, clockwiseRotation(90.0))
        assertEquals(180, clockwiseRotation(180.0))
        assertEquals(0, clockwiseRotation(null))
    }

    @Test fun decodeKeepsStoredOrientation() {
        val a = Presets.decodeArgs("in", "/pipe", "format=p010le", "p010le")
        assertTrue(a.indexOf("-noautorotate") < a.indexOf("-i"))
    }

    @Test fun remuxSetsRotationOnVideoInput() {
        val a = Presets.remuxArgs("v.mp4", null, "src", "o.mp4", rotation = 90)
        assertEquals("270", a[a.indexOf("-display_rotation:v:0") + 1])
        assertTrue(a.indexOf("-display_rotation:v:0") < a.indexOf("v.mp4"))
    }

    @Test fun whatsappSpecFor4k50() {
        val spec = Presets.spec(Preset.WHATSAPP, clip("h264", "yuv422p10le", fps = 50.0))
        assertEquals(1280, spec.width); assertEquals(720, spec.height)
        assertEquals(25.0, spec.fps, 1e-9)
        assertFalse(spec.tenBit)
        assertEquals(null, spec.warning) // 60 s clip fits
    }

    @Test fun whatsappKeepsPortraitStorageAndEvenSizes() {
        assertEquals(1280 to 720, Presets.fitShortSide(3840, 2160, 720))
        assertEquals(720 to 1280, Presets.fitShortSide(2160, 3840, 720))
        assertEquals(640 to 360, Presets.fitShortSide(640, 360, 720)) // never upscale
    }

    @Test fun frameRates() {
        assertEquals(25.0, Presets.reducedFps(50.0), 1e-9)
        assertEquals(25.0, Presets.reducedFps(100.0), 1e-9)
        assertEquals(29.97, Presets.reducedFps(59.94), 1e-9)
        assertEquals(25.0, Presets.reducedFps(25.0), 1e-9)
    }

    @Test fun whatsappBitrateFitsBudget() {
        // 5 min: total must stay under 95 MB.
        val v = Presets.whatsappVideoBitrate(300.0)
        assertTrue((v + 128_000) / 8.0 * 300 <= Presets.WHATSAPP_BUDGET_BYTES)
        assertEquals(2_400_000L, Presets.whatsappVideoBitrate(30.0)) // short clips capped
    }

    @Test fun whatsappWarnsWhenTooLong() {
        val long = clip("h264", "yuv422p10le", fps = 50.0).copy(durationSec = 1200.0)
        assertTrue(Presets.spec(Preset.WHATSAPP, long).warning != null)
    }

    @Test fun filterScalesAndDropsFrames() {
        val info = clip("h264", "yuv422p10le", fps = 50.0)
        val f = Presets.filter(info, Presets.spec(Preset.WHATSAPP, info), "nv12")
        assertEquals("scale=1280:720:flags=lanczos,fps=25.000000,format=nv12", f)
        assertEquals("format=p010le", Presets.filter(info, Presets.spec(Preset.PHONE, info), "p010le"))
    }

    @Test fun remuxTagsHvc1OnlyForHevc() {
        assertFalse(Presets.remuxArgs("v", null, "s", "o", hevc = false).contains("hvc1"))
    }

    @Test fun phone1080Spec() {
        val spec = Presets.spec(Preset.PHONE_1080, clip("h264", "yuv422p10le", fps = 50.0))
        assertEquals(1920, spec.width); assertEquals(1080, spec.height)
        assertEquals(50.0, spec.fps, 1e-9)
        assertTrue(spec.tenBit)
        assertEquals(15_000_000L, spec.videoBitrate)
    }

    @Test fun whatsappDocumentSpec() {
        val spec = Presets.spec(Preset.WHATSAPP_DOC, clip("h264", "yuv422p10le", fps = 100.0))
        assertEquals(1920, spec.width); assertEquals(1080, spec.height)
        assertEquals(50.0, spec.fps, 1e-9)
        assertFalse(spec.tenBit)
        assertEquals(16_000_000L, spec.videoBitrate)
        assertEquals(null, spec.warning)
        val hours = clip("h264", "yuv422p10le").copy(durationSec = 2 * 3600.0)
        assertTrue(Presets.spec(Preset.WHATSAPP_DOC, hours).warning != null)
    }

    @Test fun documentStaysUnderTwoGb() {
        val v = Presets.budgetBitrate(1200.0, Presets.DOCUMENT_BUDGET_BYTES, 192_000, 4_000_000, 16_000_000)
        assertTrue((v + 192_000) / 8.0 * 1200 <= Presets.DOCUMENT_BUDGET_BYTES)
    }

    @Test fun trimSeeksBeforeInput() {
        val a = Presets.decodeArgs("in", "/pipe", "format=nv12", "nv12", limitSec = 10.0, startSec = 3.25)
        assertEquals("3.250", a[a.indexOf("-ss") + 1])
        assertTrue(a.indexOf("-ss") < a.indexOf("-i"))
        assertEquals("10.0", a[a.indexOf("-t") + 1])
        assertFalse(Presets.audioArgs("in", "o", 128_000).contains("-ss"))
    }

    @Test fun times() {
        assertEquals("1:05.3", formatTime(65.26))
        assertEquals("0:00.0", formatTime(0.0))
    }

    @Test fun customSpecs() {
        val src = clip("h264", "yuv422p10le", fps = 50.0)
        val a = CustomSpecs.spec(Custom(Codec.HEVC10, Resolution.ORIGINAL), src)
        assertEquals(3840, a.width); assertTrue(a.tenBit); assertEquals(45_000_000L, a.videoBitrate)
        val b = CustomSpecs.spec(Custom(Codec.AVC, Resolution.P1080), src.copy(fps = 100.0))
        assertEquals(1920, b.width); assertFalse(b.tenBit); assertEquals(50.0, b.fps, 1e-9)
        assertEquals(22_500_000L, b.videoBitrate)
        val c = CustomSpecs.spec(Custom(Codec.HEVC8, Resolution.P720), src.copy(fps = 25.0))
        assertEquals(720, c.height); assertEquals(3_600_000L, c.videoBitrate) // 6 M × 0.6
        assertEquals("h264_1080p", Custom(Codec.AVC, Resolution.P1080).suffix)
    }

    @Test fun slog3Grey() {
        // S-Log3 18 % grey is code 420 → 0.18 linear; mid grey lands around 0.4 in Rec.709.
        val v = (420.0 - 64) / 876
        assertEquals(0.18, Luts.slog3ToLinear(v), 1e-6)
        val out = Luts.map(ColorFix.SLOG3, v, v, v)
        assertTrue(out[0] in 0.3..0.55)
        assertEquals(out[0], out[1], 1e-6) // neutral stays neutral
    }

    @Test fun hlgWhiteAndBlack() {
        val white = Luts.map(ColorFix.HLG, 0.75, 0.75, 0.75)
        assertTrue(white[0] > 0.85 && white[0] <= 1.0)
        assertEquals(0.0, Luts.map(ColorFix.HLG, 0.0, 0.0, 0.0)[0], 1e-9)
    }

    @Test fun crop916() {
        val info = clip("h264", "yuv422p10le")
        assertTrue(Effects.canCrop(info))
        assertEquals(1216, Effects.cropWidth(info))
        assertEquals("crop=1216:2160:0:0", Effects.cropFilter(info, 0f))
        assertEquals("crop=1216:2160:2624:0", Effects.cropFilter(info, 1f))
        assertFalse(Effects.canCrop(info.copy(rotation = 90)))
    }

    @Test fun slowMoFactors() {
        assertEquals(listOf(2, 4), Effects.slowMoFactors(100.0))
        assertEquals(listOf(2), Effects.slowMoFactors(50.0))
        assertEquals(emptyList<Int>(), Effects.slowMoFactors(25.0))
    }

    @Test fun slowMotionIsOfferedFor100And120() {
        for (fps in listOf(100.0, 120.0, 119.88, 119.6)) assertTrue("$fps", Effects.asksSlowMo(fps))
        for (fps in listOf(25.0, 50.0, 59.94, 60.0, 90.0, 240.0)) assertFalse("$fps", Effects.asksSlowMo(fps))
        assertEquals(listOf(2, 4, 5), Effects.slowMoFactors(119.88))
    }

    @Test fun effectiveInfoAppliesEffects() {
        val e = Effects(crop916 = 0.5f, slowMo = 4).applyTo(clip("h264", "yuv422p10le", fps = 100.0), 60.0)
        assertEquals(1216, e.width); assertEquals(25.0, e.fps, 1e-9); assertEquals(240.0, e.durationSec, 1e-9)
        assertEquals(null, e.audioCodec)
    }

    @Test fun filterOrder() {
        val info = clip("h264", "yuv422p10le")
        val f = Presets.filter(info, Presets.spec(Preset.PHONE_1080, info), "p010le",
            pre = listOf("vidstabtransform=x", "crop=a"), post = Presets.lutFilters("/l.cube"))
        assertTrue(f.startsWith("vidstabtransform=x,crop=a,scale=1920:1080"))
        assertTrue(f.endsWith("lut3d=file=/l.cube:interp=tetrahedral,scale=out_color_matrix=bt709:out_range=tv,format=p010le"))
    }
}
