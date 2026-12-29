package com.hinnka.mycamera.raw

import kotlin.math.abs

/** Shared constants and helpers for the dedicated Monochrome shooting mode and RAW pipeline. */
object MonochromeConfig {
    const val CAPTURE_MODE_ID = "monochrome"
    const val CUSTOM_PROPERTY_FILTER = "monochrome_filter"
    const val CUSTOM_PROPERTY_CURVE = "monochrome_curve"

    const val MIN_FRAME_COUNT = 1
    const val MAX_FRAME_COUNT = 20
    const val DEFAULT_FRAME_COUNT = 8

    /** Default Clarity boost (+50 in UI -100..+100 scale). */
    const val DEFAULT_CLARITY = 0.50f

    /** Default Film Grain strength (0 in UI 0..100 scale). */
    const val DEFAULT_GRAIN = 0f

    fun normalizeFrameCount(frameCount: Int): Int =
        frameCount.coerceIn(MIN_FRAME_COUNT, MAX_FRAME_COUNT)

    fun normalizeClarity(clarity: Float): Float =
        if (clarity.isFinite()) clarity.coerceIn(-1f, 1f) else DEFAULT_CLARITY

    fun normalizeGrain(grain: Float): Float =
        if (grain.isFinite()) grain.coerceIn(0f, 1f) else DEFAULT_GRAIN

    fun isMonochromeCaptureMode(captureMode: String?): Boolean =
        captureMode.equals(CAPTURE_MODE_ID, ignoreCase = true)
}

/**
 * Physical optical glass filter presets for the Monochrome pipeline.
 *
 * - [STANDARD] uses pure no-CCM native camera luminance for minimum noise and maximum micro-contrast.
 * - Colored glass filters ([YELLOW], [ORANGE], [RED], [GREEN]) preserve the pure no-CCM luminance
 *   foundation while computing spectral transmittance gain in calibrated (crosstalk-removed) linear
 *   sRGB space, faithfully reproducing sharp glass cut-off filters (e.g. B+W 022 / 040 / 090 / 061)
 *   without introducing shadow CCM noise amplification.
 */
enum class MonochromeOpticalFilter(
    val id: String,
    val weightR: Float,
    val weightG: Float,
    val weightB: Float,
    /** Spectral cut-off steepness in calibrated linear sRGB space (1.0 = no modulation). */
    val selectivityPower: Float,
    /** Short-wavelength Rayleigh sky/cyan absorption factor for Yellow/Orange/Red long-pass glass. */
    val blueAbsorption: Float,
) {
    STANDARD("standard", 0.24f, 0.68f, 0.08f, 1.00f, 0.00f),
    YELLOW("yellow", 0.45f, 0.55f, 0.00f, 1.65f, 0.42f),
    ORANGE("orange", 0.76f, 0.24f, 0.00f, 2.15f, 0.88f),
    RED("red", 0.96f, 0.04f, 0.00f, 2.45f, 1.28f),
    GREEN("green", 0.05f, 0.90f, 0.05f, 2.25f, 0.00f),
    ;

    val isStandard: Boolean
        get() = this == STANDARD

    val weights: FloatArray
        get() = floatArrayOf(weightR, weightG, weightB)

    companion object {
        val DEFAULT: MonochromeOpticalFilter = STANDARD

        private val PROPHOTO_TO_LINEAR_SRGB: FloatArray by lazy {
            RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.SRGB)
        }

        fun fromId(id: String?): MonochromeOpticalFilter {
            if (id.isNullOrBlank()) return DEFAULT
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DEFAULT
        }

        /**
         * Pure diagonal white-balance matrix (zero CCM cross-channel noise amplification).
         * Maps un-white-balanced linear Camera RGB to white-balanced Camera RGB where
         * `cameraWhite` maps to `(1, 1, 1)`.
         */
        fun buildWhiteBalanceMatrix(cameraWhite: FloatArray): FloatArray {
            val cR = cameraWhite.getOrNull(0)?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.001f, 1f) ?: 1f
            val cG = cameraWhite.getOrNull(1)?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.001f, 1f) ?: 1f
            val cB = cameraWhite.getOrNull(2)?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.001f, 1f) ?: 1f
            return floatArrayOf(
                1f / cR, 0f, 0f,
                0f, 1f / cG, 0f,
                0f, 0f, 1f / cB,
            )
        }

        /**
         * Maps white-balanced linear Camera RGB into crosstalk-removed linear sRGB:
         * `M = ProPhotoToSrgb * cameraToProPhoto * diag(cameraWhite)`.
         * Neutral `(1, 1, 1)` maps identically to `(1, 1, 1)`.
         */
        fun buildWhiteBalancedCameraToSrgbMatrix(
            cameraToProPhoto: FloatArray?,
            cameraWhite: FloatArray,
        ): FloatArray {
            if (cameraToProPhoto == null || cameraToProPhoto.size < 9 || !cameraToProPhoto.all(Float::isFinite)) {
                return RawToneMappingGl.identityMatrix3x3()
            }
            val cR = cameraWhite.getOrNull(0)?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.001f, 1f) ?: 1f
            val cG = cameraWhite.getOrNull(1)?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.001f, 1f) ?: 1f
            val cB = cameraWhite.getOrNull(2)?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.001f, 1f) ?: 1f
            // Scale columns by cameraWhite so the matrix consumes already-white-balanced camera RGB.
            val wbToProPhoto = floatArrayOf(
                cameraToProPhoto[0] * cR, cameraToProPhoto[1] * cG, cameraToProPhoto[2] * cB,
                cameraToProPhoto[3] * cR, cameraToProPhoto[4] * cG, cameraToProPhoto[5] * cB,
                cameraToProPhoto[6] * cR, cameraToProPhoto[7] * cG, cameraToProPhoto[8] * cB,
            )
            val result = DngSdkColorSpec.multiplyMatrix3x3(PROPHOTO_TO_LINEAR_SRGB, wbToProPhoto)
            return if (result.all(Float::isFinite)) result else RawToneMappingGl.identityMatrix3x3()
        }
    }
}

/**
 * Dedicated monochrome tonal curve presets operating natively in ITU-R BT.2100 HLG space.
 *
 * - [STANDARD]: Balanced sculptural monochrome curve inspired by M9 / ACR3 / HNCS with open shadows,
 *   crisp midtone separation, and long highlight rolloff past diffuse white (> 1.0).
 * - [HIGH_CONTRAST]: Grade 4.5–5 silver gelatin darkroom / Leica Monochrom HC / Ricoh GR Hi-Contrast
 *   B&W / pushed Tri-X 400 (+2) curve with deep inky graphic blacks (Zones I–III), +42% steeper
 *   midtone separation (Zones IV–VI), and luminous crisp highlights preserving HDR specular headroom.
 */
enum class MonochromeToneStyle(val id: String) {
    STANDARD("standard"),
    HIGH_CONTRAST("high_contrast"),
    ;

    val isDefault: Boolean
        get() = this == DEFAULT

    companion object {
        val DEFAULT: MonochromeToneStyle = STANDARD

        fun fromId(id: String?): MonochromeToneStyle {
            if (id.isNullOrBlank()) return DEFAULT
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DEFAULT
        }
    }
}

/**
 * Dedicated monochrome tonal curves operating natively in the ITU-R BT.2100 HLG domain, synthesized
 * via Fritsch-Carlson monotone cubic Hermite spline (PCHIP) with strictly unimodal H&D film slope.
 *
 * Domain: native HLG-encoded scene luminance [0, 1] (BT.2408 diffuse white Y=1.0 -> h=0.75,
 *         with C1 asymptotic highlight headroom for scene Y > 3.2 so >1.0 highlights never clip).
 * Range:  stylized HLG master luminance [0, 1], decoded once to BT.2100 display light for both
 *         HDR (UltraHDR GainMap reference up to 1000/203 = 4.926x) and SDR (C1 rational shoulder
 *         rolloff from k=0.55 to 1.0, bit-identical to HDR across shadows and midtones).
 */
object MonochromeToneCurve {
    const val TABLE_SIZE = 2048

    /** ITU-R BT.2100 HLG OETF constants. */
    const val HLG_A = 0.17883277f
    const val HLG_B = 0.28466892f
    const val HLG_C = 0.55991073f

    /**
     * BT.2408 scene diffuse-white scaling into HLG E in [0, 1]:
     * E_white = (203 / 1000)^(1 / 1.2) = 0.26496228 so linear Y = 1.0 maps to h = 0.75 and,
     * after HLG OOTF (gamma = 1.2) * (1000 / 203), maps back to display light = 1.0 (203 nit).
     */
    const val HLG_SCENE_WHITE_SCALE = 0.26496228f

    /** C1 soft highlight compression knee in HLG E domain (Y = 0.85 / 0.26496228 ~= 3.21 / +1.68 EV). */
    const val HLG_HIGHLIGHT_KNEE_E = 0.85f

    /** Linear SDR/HDR shoulder knee (1:1 identical across [0, 0.55] ~= sRGB [0, 0.77]). */
    const val SDR_SHOULDER_KNEE = 0.55f

    private val standardControlX = doubleArrayOf(
        0.0000,
        0.0630,
        0.1260,
        0.2000,
        0.2850,
        0.3781,
        0.5000,
        0.6200,
        0.7500,
        0.8800,
        1.0000,
    )

    private val standardControlY = doubleArrayOf(
        0.0000,
        0.0560,
        0.1220,
        0.2360,
        0.3860,
        0.5380,
        0.6640,
        0.7580,
        0.8440,
        0.9270,
        1.0000,
    )

    /**
     * High-Contrast B&W (Grade 4.5–5 silver print / Leica Monochrom HC / Ricoh GR Hi-BW / Fan Ho):
     * - Zone I–II (-4..-3 EV): deep ink black (~0–1 / 255 sRGB) eliminating shadow haze
     * - Zone III (-2 EV): graphic darkroom silhouette (~9 / 255 sRGB) with emergent edge micro-texture
     * - Zone IV–VI (-1..+1 EV): +42% steeper midtone separation (~52 -> 133 -> 223 / 255 sRGB)
     * - Zone VII–X (+2..+4 EV): crisp luminous highlights (~247..255 sRGB) preserving 1000-nit HDR sparkle
     */
    private val highContrastControlX = doubleArrayOf(
        0.0000,
        0.0800,
        0.1400,
        0.2050,
        0.2800,
        0.3781,
        0.4800,
        0.5950,
        0.7250,
        0.8650,
        1.0000,
    )

    private val highContrastControlY = doubleArrayOf(
        0.0000,
        0.0090,
        0.0320,
        0.0980,
        0.2460,
        0.4880,
        0.6540,
        0.7900,
        0.8920,
        0.9540,
        1.0000,
    )

    private val lutsByStyle: Map<MonochromeToneStyle, FloatArray> by lazy {
        mapOf(
            MonochromeToneStyle.STANDARD to buildLut(standardControlX, standardControlY),
            MonochromeToneStyle.HIGH_CONTRAST to buildLut(highContrastControlX, highContrastControlY),
        )
    }

    /** 2048-entry native HLG-to-HLG monochrome master LUT for [style]. */
    fun hlgLut(style: MonochromeToneStyle): FloatArray =
        lutsByStyle.getValue(style)

    /** Packed 2D table of all [MonochromeToneStyle] rows (`TABLE_SIZE * entries.size`). */
    val packedHlgLuts: FloatArray by lazy {
        val styles = MonochromeToneStyle.entries
        FloatArray(TABLE_SIZE * styles.size).also { packed ->
            styles.forEachIndexed { row, style ->
                hlgLut(style).copyInto(packed, destinationOffset = row * TABLE_SIZE)
            }
        }
    }

    private fun buildLut(controlX: DoubleArray, controlY: DoubleArray): FloatArray {
        val n = controlX.size
        val h = DoubleArray(n - 1) { i -> controlX[i + 1] - controlX[i] }
        val delta = DoubleArray(n - 1) { i -> (controlY[i + 1] - controlY[i]) / h[i] }
        val m = DoubleArray(n)

        // Interior tangents via weighted harmonic mean (Fritsch-Carlson PCHIP).
        for (i in 1 until n - 1) {
            if (delta[i - 1] <= 0.0 || delta[i] <= 0.0) {
                m[i] = 0.0
            } else {
                val w1 = 2.0 * h[i] + h[i - 1]
                val w2 = h[i] + 2.0 * h[i - 1]
                m[i] = (w1 + w2) / (w1 / delta[i - 1] + w2 / delta[i])
            }
        }

        // Endpoint tangents with monotonicity clamping.
        m[0] = ((2.0 * h[0] + h[1]) * delta[0] - h[0] * delta[1]) / (h[0] + h[1])
        if (m[0] * delta[0] <= 0.0) {
            m[0] = 0.0
        } else if (abs(m[0]) > 3.0 * abs(delta[0])) {
            m[0] = 3.0 * delta[0]
        }

        val last = n - 1
        m[last] = ((2.0 * h[last - 1] + h[last - 2]) * delta[last - 1] -
            h[last - 1] * delta[last - 2]) / (h[last - 1] + h[last - 2])
        if (m[last] * delta[last - 1] <= 0.0) {
            m[last] = 0.0
        } else if (abs(m[last]) > 3.0 * abs(delta[last - 1])) {
            m[last] = 3.0 * delta[last - 1]
        }

        val lut = FloatArray(TABLE_SIZE)
        var segment = 0
        for (idx in 0 until TABLE_SIZE) {
            val x = idx.toDouble() / (TABLE_SIZE - 1).toDouble()
            while (segment < n - 2 && x > controlX[segment + 1]) {
                segment++
            }
            val hi = h[segment]
            val t = ((x - controlX[segment]) / hi).coerceIn(0.0, 1.0)
            val t2 = t * t
            val t3 = t2 * t
            val h00 = 2.0 * t3 - 3.0 * t2 + 1.0
            val h10 = t3 - 2.0 * t2 + t
            val h01 = -2.0 * t3 + 3.0 * t2
            val h11 = t3 - t2
            val y = h00 * controlY[segment] +
                h10 * hi * m[segment] +
                h01 * controlY[segment + 1] +
                h11 * hi * m[segment + 1]
            lut[idx] = y.toFloat().coerceIn(0f, 1f)
        }
        lut[0] = 0f
        lut[TABLE_SIZE - 1] = 1f
        return lut
    }
}
