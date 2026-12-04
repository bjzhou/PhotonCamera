package com.hinnka.mycamera.processor

/**
 * Lens Blur parameters with Camera Raw's `crs:LensBlur` semantics
 * in render units: percentages are 0..1, aspect is -1..1 and rotation
 * is in degrees.
 */
internal data class LensBlurParams(
    val blurAmount: Float,
    /** 0 = circle / iris blades, 1 = ring. */
    val bokehShape: Int,
    /** Blade count - 4 for shape 0 (0 = circle); ring hole (detail + 1) / 8 for shape 1. */
    val bokehShapeDetail: Int,
    val highlightsBoost: Float,
    val bokehAspect: Float,
    val bokehRotationDegrees: Float,
    val sphericalAberration: Float,
) {
    companion object {
        /** Internal parameter 11: alpha gain of far-field bands. */
        const val FAR_ALPHA_GAIN = 1.5f

        /** Internal parameter 12: alpha gain of near-field bands. */
        const val NEAR_ALPHA_GAIN = 2.0f

        /** Internal parameters 26/29/30: 2^3 PSFs per pixel of radius up to 20 px, 1 at 50 px. */
        const val PSF_DENSITY_LOG2 = 3
        const val PSF_DENSITY_FULL_RADIUS = 20
        const val PSF_DENSITY_UNIT_RADIUS = 50

        /** Posterize levels of the PSF edge values in full-quality rendering. */
        const val PSF_POSTERIZE_LEVELS = 16

        /** Lens Blur's own maximum: 2% of the long edge, at most 300 px. */
        const val MAX_BLUR_RADIUS_FRACTION = 0.02f
        const val MAX_BLUR_RADIUS_LIMIT = 300

        private const val PRESET_HIGHLIGHTS_BOOST = 0.5f

        /** The camera's widest simulated aperture corresponds to Blur Amount 100. */
        private const val FULL_AMOUNT_F_NUMBER = 1.2f

        /**
         * Circle is the base PSF for Natural and Tangential Swirl. Bubble
         * uses Lightroom's spherical aberration setting. The f-number sets
         * Blur Amount for every profile.
         */
        fun forAperture(aperture: Float, style: BokehStyle): LensBlurParams = LensBlurParams(
            blurAmount = (FULL_AMOUNT_F_NUMBER / aperture).coerceAtMost(1f),
            bokehShape = 0,
            bokehShapeDetail = 0,
            highlightsBoost = PRESET_HIGHLIGHTS_BOOST,
            bokehAspect = 0f,
            bokehRotationDegrees = 0f,
            sphericalAberration = if (style == BokehStyle.BUBBLE) 0.8f else 0f,
        )
    }
}
