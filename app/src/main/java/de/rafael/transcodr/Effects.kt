package de.rafael.transcodr

import java.io.File
import java.util.Locale
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/** Colour handling per clip. Sony doesn't tag S-Log3 in the file, so that one is a manual choice. */
enum class ColorFix(private val en: String, private val de: String) {
    NONE("As shot", "Wie aufgenommen"),
    SLOG3("S-Log3 → normal", "S-Log3 → normal"),
    HLG("HLG → normal", "HLG → normal");

    val label get() = tr(en, de)
}

/** Per-clip extras on top of preset/trim. Defaults change nothing. */
data class Effects(
    val color: ColorFix = ColorFix.NONE,
    val stabilize: Boolean = false,
    /** 9:16 crop of a landscape clip; horizontal position 0 (left) … 1 (right); null = off. */
    val crop916: Float? = null,
    /** Slow motion factor (1 = off): every frame is kept and played at fps / factor. */
    val slowMo: Int = 1,
) {
    val any get() = this != Effects()

    /** The clip as the output will be, for [seconds] of source: cropped, slowed down, SDR after a colour fix. */
    fun applyTo(i: ClipInfo, seconds: Double): ClipInfo {
        var e = i.copy(durationSec = seconds)
        if (crop916 != null && canCrop(i)) e = e.copy(width = cropWidth(i))
        if (slowMo > 1) e = e.copy(fps = i.fps / slowMo, durationSec = seconds * slowMo, audioCodec = null)
        if (color != ColorFix.NONE) e = e.copy(colorTransfer = "bt709")
        return e
    }

    fun summary(): String = listOfNotNull(
        color.takeIf { it != ColorFix.NONE }?.label,
        tr("stabilised", "stabilisiert").takeIf { stabilize },
        crop916?.let { tr("9:16 crop", "Zuschnitt 9:16") },
        slowMo.takeIf { it > 1 }?.let { tr("${it}× slow motion", "${it}× Zeitlupe") },
    ).joinToString(" · ")

    companion object {
        /** 9:16 only makes sense for clips that are displayed in landscape. */
        fun canCrop(info: ClipInfo): Boolean {
            val portrait = info.rotation == 90 || info.rotation == 270
            return !portrait && info.width > info.height
        }

        /** Crop width for 9:16 at full height, a multiple of 8 for the encoder. */
        fun cropWidth(info: ClipInfo): Int = ((info.height * 9.0 / 16 / 8).roundToInt() * 8)

        fun cropFilter(info: ClipInfo, pos: Float): String {
            val cw = cropWidth(info)
            val x = (((info.width - cw) * pos.coerceIn(0f, 1f)) / 2).roundToInt() * 2
            return "crop=$cw:${info.height}:$x:0"
        }

        /** Slow-motion factors that leave at least ~24 fps: 100p → 2×, 4×; 50p → 2×. */
        fun slowMoFactors(fps: Double): List<Int> = (2..5).filter { fps / it >= 23.9 && isWhole(fps, it) }

        private fun isWhole(fps: Double, f: Int): Boolean {
            val out = fps / f
            // Phones don't hold their rate exactly (119.6 instead of 120), so 1 % off still counts.
            return listOf(24.0, 25.0, 30.0, 50.0, 60.0).any { kotlin.math.abs(it - out) <= it * 0.01 }
        }

        /** The factor the app asks about when a clip is added. */
        const val ASK_FACTOR = 4

        /** Whether to ask: 100 and 120 fps clips, which 4× slower play at 25 or 30 fps. */
        fun asksSlowMo(fps: Double): Boolean = ASK_FACTOR in slowMoFactors(fps) && fps / ASK_FACTOR < 31
    }
}

/**
 * 3D LUTs for lut3d, computed from the published curves instead of shipping
 * Sony's LUT files. Input: full-range RGB decoded from limited-range video;
 * output: Rec.709 (BT.1886-ish OETF), full range.
 */
object Luts {
    private const val SIZE = 33

    fun write(fix: ColorFix, dir: File): File? {
        if (fix == ColorFix.NONE) return null
        val f = File(dir, "${fix.name.lowercase()}.cube")
        f.bufferedWriter().use { w ->
            w.write("LUT_3D_SIZE $SIZE\n")
            for (b in 0 until SIZE) for (g in 0 until SIZE) for (r in 0 until SIZE) {
                val rgb = map(fix, r / (SIZE - 1.0), g / (SIZE - 1.0), b / (SIZE - 1.0))
                w.write(String.format(Locale.ROOT, "%.6f %.6f %.6f\n", rgb[0], rgb[1], rgb[2]))
            }
        }
        return f
    }

    fun map(fix: ColorFix, r: Double, g: Double, b: Double): DoubleArray {
        val lin = when (fix) {
            ColorFix.SLOG3 -> doubleArrayOf(slog3ToLinear(r), slog3ToLinear(g), slog3ToLinear(b))
                .let { mul(SGAMUT3CINE_TO_709, it) }
                .map { filmic(it * EXPOSURE_SLOG3) }
            ColorFix.HLG -> doubleArrayOf(hlgToLinear(r), hlgToLinear(g), hlgToLinear(b))
                .map { (it / HLG_REF_WHITE).coerceAtLeast(0.0).pow(1.2) } // diffuse white → 1, OOTF γ 1.2
                .let { mul(BT2020_TO_709, it.toDoubleArray()) }
                .map { shoulder(it) }
            ColorFix.NONE -> listOf(r, g, b)
        }
        return lin.map { if (fix == ColorFix.NONE) it else oetf709(it.coerceIn(0.0, 1.0)) }.toDoubleArray()
    }

    // --- S-Log3 (Sony technical summary) -------------------------------------
    /** [v] is full-range RGB from limited-range video: code value = 64 + v × 876 (10-bit). */
    fun slog3ToLinear(v: Double): Double {
        val code = 64 + v * 876
        return if (code >= 171.2102946929) 10.0.pow((code - 420) / 261.5) * (0.18 + 0.01) - 0.01
        else (code - 95) * 0.01125 / (171.2102946929 - 95)
    }

    private val SGAMUT3CINE_TO_709 = arrayOf(
        doubleArrayOf(1.6269474, -0.5401385, -0.0868089),
        doubleArrayOf(-0.1785155, 1.4179409, -0.2394254),
        doubleArrayOf(-0.0444361, -0.1959199, 1.2403560),
    )
    /** Scene grey 0.18 → about 0.42 Rec.709 code value after the curve. */
    private const val EXPOSURE_SLOG3 = 1.0

    /** Soft filmic curve for scene-linear input: keeps mids, rolls highlights off up to ~6 stops over grey. */
    fun filmic(x: Double): Double {
        val v = x.coerceAtLeast(0.0)
        val w = 12.0 // linear white point
        return (v * (1 + v / (w * w)) / (1 + v)) * 1.25
    }

    // --- HLG (ITU-R BT.2100) ---------------------------------------------------
    private const val A = 0.17883277
    private const val B = 0.28466892
    private const val C = 0.55991073
    /** HLG 75 % signal = diffuse white. */
    private val HLG_REF_WHITE = hlgToLinear(0.75)

    fun hlgToLinear(e: Double): Double =
        if (e <= 0.5) e * e / 3 else (exp((e - C) / A) + B) / 12

    private val BT2020_TO_709 = arrayOf(
        doubleArrayOf(1.6605, -0.5876, -0.0728),
        doubleArrayOf(-0.1246, 1.1329, -0.0083),
        doubleArrayOf(-0.0182, -0.1006, 1.1187),
    )

    /** Linear up to 0.8, then compresses everything above into 0.8 … 1. */
    fun shoulder(x: Double): Double =
        if (x <= 0.8) x.coerceAtLeast(0.0) else 0.8 + 0.2 * (1 - exp(-(x - 0.8) / 0.2))

    // --- shared ------------------------------------------------------------------
    fun oetf709(l: Double): Double = if (l < 0.018) 4.5 * l else 1.099 * l.pow(0.45) - 0.099

    private fun mul(m: Array<DoubleArray>, v: DoubleArray) = List(3) { i ->
        m[i][0] * v[0] + m[i][1] * v[1] + m[i][2] * v[2]
    }
}
