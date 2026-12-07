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
        val a = Presets.decodeArgs("in", "/pipe", "p010le")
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
        val a = Presets.decodeArgs("in", "/pipe", "p010le")
        assertTrue(a.indexOf("-noautorotate") < a.indexOf("-i"))
    }

    @Test fun remuxSetsRotationOnVideoInput() {
        val a = Presets.remuxArgs("v.mp4", null, "src", "o.mp4", rotation = 90)
        assertEquals("270", a[a.indexOf("-display_rotation:v:0") + 1])
        assertTrue(a.indexOf("-display_rotation:v:0") < a.indexOf("v.mp4"))
    }
}
