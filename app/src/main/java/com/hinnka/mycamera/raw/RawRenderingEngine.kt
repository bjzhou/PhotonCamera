package com.hinnka.mycamera.raw

const val RAW_RENDERING_ENGINE_DEFAULT_EXPOSURE_EV = 0.7f

enum class RawExposureCompensationDomain {
    Curve,
    Linear
}

enum class RawRenderingEngine(
    val shaderId: Int,
    val workingColorSpace: ColorSpace,
    val defaultExposureCompensationEv: Float,
    val exposureCompensationDomain: RawExposureCompensationDomain
) {
    Standard(
        shaderId = 0,
        workingColorSpace = ColorSpace.ProPhoto,
        defaultExposureCompensationEv = 0f,
        exposureCompensationDomain = RawExposureCompensationDomain.Curve
    ),
    Hncs(
        shaderId = 6,
        workingColorSpace = ColorSpace.HNCS,
        defaultExposureCompensationEv = 0f,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    Lumix(
        shaderId = 7,
        // Output/adjustment space only: calibration maps source WB camera RGB
        // to S9 camera RGB before the PhotoStyle curve/LUT, without sRGB encoding.
        workingColorSpace = ColorSpace.SRGB,
        defaultExposureCompensationEv = 0f,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    Canon(
        shaderId = 8,
        // Output/adjustment space; the renderer owns its Picture Style input domain.
        workingColorSpace = ColorSpace.SRGB,
        defaultExposureCompensationEv = 0f,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    Leica(
        shaderId = 10,
        // Output/adjustment space; M9's matrix/LUT stage consumes WB camera RGB.
        workingColorSpace = ColorSpace.SRGB,
        defaultExposureCompensationEv = 0f,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    OppoMaster(
        shaderId = 12,
        workingColorSpace = ColorSpace.DisplayP3,
        defaultExposureCompensationEv = 0f,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    AgX(
        shaderId = 1,
        workingColorSpace = ColorSpace.BT2020,
        defaultExposureCompensationEv = RAW_RENDERING_ENGINE_DEFAULT_EXPOSURE_EV,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    /**
     * Fotufilm physically based film simulation (docs/fotufilm-rendering-engine.md). Scene light
     * enters as linear Rec.2020; the print leaves as linear Display P3.
     */
    Fotufilm(
        shaderId = 11,
        workingColorSpace = ColorSpace.BT2020,
        defaultExposureCompensationEv = RAW_RENDERING_ENGINE_DEFAULT_EXPOSURE_EV,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    Spektrafilm(
        shaderId = 2,
        workingColorSpace = ColorSpace.ProPhoto,
        defaultExposureCompensationEv = RAW_RENDERING_ENGINE_DEFAULT_EXPOSURE_EV,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    DarktableSigmoid(
        shaderId = 3,
        workingColorSpace = ColorSpace.BT2020,
        defaultExposureCompensationEv = RAW_RENDERING_ENGINE_DEFAULT_EXPOSURE_EV,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    DarktableFilmic(
        shaderId = 4,
        workingColorSpace = ColorSpace.BT2020,
        defaultExposureCompensationEv = RAW_RENDERING_ENGINE_DEFAULT_EXPOSURE_EV,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear
    ),
    ;

    val isFotufilm: Boolean
        get() = this == Fotufilm

    val isHncs: Boolean
        get() = this == Hncs

    val isLumix: Boolean
        get() = this == Lumix

    val isCanon: Boolean
        get() = this == Canon

    val isLeica: Boolean
        get() = this == Leica

    val isOppoMaster: Boolean
        get() = this == OppoMaster

    val usesCameraInputDomain: Boolean
        get() = isLumix || isHncs || isCanon || isLeica

    fun supportsHdrReference(
        toneMappingParameters: RawToneMappingParameters = RawToneMappingParameters.DEFAULT,
    ): Boolean = when (this) {
        Standard,
        OppoMaster,
        AgX,
        DarktableSigmoid,
        DarktableFilmic,
        Hncs,
        Leica -> true
        Lumix -> toneMappingParameters.normalized().lumixPhotoStyle != LumixPhotoStyle.VLog
        Canon,
        Fotufilm,
        Spektrafilm -> false
    }

    companion object {
        fun fromPersistedName(
            value: String?,
            fallback: RawRenderingEngine = Standard
        ): RawRenderingEngine {
            if (value.equals("AdobeCurve", ignoreCase = true)) return Standard
            if (value.equals("HncsCcm", ignoreCase = true) ||
                value.equals("HncsLut", ignoreCase = true)) return Hncs
            return entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: fallback
        }
    }
}
