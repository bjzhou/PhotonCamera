package com.hinnka.mycamera.model

import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.HncsRenderIntent
import com.hinnka.mycamera.raw.HncsProfileManager
import com.hinnka.mycamera.raw.LumixPhotoStyle
import com.hinnka.mycamera.raw.CanonPictureStyle
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.raw.RawToneMappingParameters

/**
 * 拍摄预设。通用画面参数适用于全部拍摄模式，RAW 参数仅适用于专业模式。
 */
@Keep
data class CameraPreset(
    val id: String,
    val name: String,
    val lutId: String?,
    val colorRecipe: ColorRecipeParams, // 仅保留可烘焙色彩微调
    val effects: EffectParams,          // 独立物理效果
    val frameId: String? = null,
    val ultraHdrGainMapEnabled: Boolean = false,
    // 专业模式参数
    val rawAdaptiveExposureMode: String = RawAdaptiveExposureMode.DEFAULT.persistedValue,
    val rawAutoExposureEnabled: Boolean = true,
    val rawMeteringMode: String = MeteringMode.SYSTEM_DEFAULT.name,
    val rawDcpId: String? = null,
    val rawDcpIdsByLens: Map<String, String?> = emptyMap(),
    val rawCalibrationDcpId: String? = null,
    val rawCalibrationDcpIdsByLens: Map<String, String?> = emptyMap(),
    val rawHncsProfileId: String? = HncsProfileManager.DEFAULT_PROFILE_ID,
    val rawHncsRenderIntent: String = HncsRenderIntent.Standard.assetValue,
    val rawHncsFilmCurveMode: String = HncsFilmCurveMode.Standard.persistedValue,
    val rawRenderingEngine: String = RawRenderingEngine.Standard.name,
    @SerializedName(CameraPresetJsonCodec.RAW_SHARPENING_KEY)
    val rawMaxSharpening: Float = RawSharpeningDefaults.DEFAULT_STRENGTH,
    val rawMaxNoiseReduction: Float = RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH,
    val rawMaxChromaNoiseReduction: Float = RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH,
    val rawExposureCompensation: Float = 0f,
    val rawHighlightsAdjustment: Float = 0f,
    val rawShadowsAdjustment: Float = 0f,
    val rawBlackPointCorrection: Float = 0f,
    val rawWhitePointCorrection: Float = 0f,
    val rawFilmToneMap: Boolean = false,
    val rawLumixPhotoStyle: String = LumixPhotoStyle.Standard.assetName,
    val rawCanonPictureStyle: String = CanonPictureStyle.Standard.persistedValue,
    val rawCanonExposureCompensationEv: Float = RawToneMappingParameters.CANON_EXPOSURE_COMPENSATION_DEFAULT,
    val rawLumixColorMatchingEnabled: Boolean = true,
    val rawHncsColorMatchingEnabled: Boolean = true,
    val rawCanonUseR5ColorMatrix: Boolean = false,
    val rawLeicaUseM9ColorMatrix: Boolean = false,
    val rawOppoMasterVignetteEnabled: Boolean = true,
    val rawAgxBlackRelativeExposure: Float = RawToneMappingParameters.AGX_BLACK_RELATIVE_EXPOSURE_DEFAULT,
    val rawAgxWhiteRelativeExposure: Float = RawToneMappingParameters.AGX_WHITE_RELATIVE_EXPOSURE_DEFAULT,
    val rawAgxToe: Float = RawToneMappingParameters.AGX_TOE_DEFAULT,
    val rawAgxShoulder: Float = RawToneMappingParameters.AGX_SHOULDER_DEFAULT,
    val rawFilmicBlackRelativeExposure: Float = RawToneMappingParameters.FILMIC_BLACK_RELATIVE_EXPOSURE_DEFAULT,
    val rawFilmicWhiteRelativeExposure: Float = RawToneMappingParameters.FILMIC_WHITE_RELATIVE_EXPOSURE_DEFAULT,
    val rawSpectralFilmStock: String? = null,
    val rawSpectralFilmPrint: String? = null,
    val rawFotufilmDocument: String? = null,
    // 专业模式基准色彩校正
    val rawBaselineLutId: String? = null,
    // 是否为内置预设
    val isBuiltIn: Boolean = false,
    val professionalModeOnly: Boolean = false,
) {
    fun isAvailableInMode(isProfessionalMode: Boolean): Boolean = !professionalModeOnly || isProfessionalMode

    fun toJson(): String = gson.toJson(normalizedForPersistence())

    fun withoutLegacyHdf(): CameraPreset {
        return copy(
            colorRecipe = colorRecipe.copy(halation = 0f),
            effects = effects.copy(hdf = 0f)
        )
    }

    fun rawDcpIdForLens(lensId: String?): String? {
        val normalizedLensId = lensId?.takeIf { it.isNotBlank() } ?: return rawDcpId
        return if (rawDcpIdsByLens.containsKey(normalizedLensId)) {
            rawDcpIdsByLens[normalizedLensId]
        } else {
            rawDcpId
        }
    }

    fun rawCalibrationDcpIdForLens(lensId: String?): String? {
        val normalizedLensId = lensId?.takeIf { it.isNotBlank() } ?: return rawCalibrationDcpId
        return if (rawCalibrationDcpIdsByLens.containsKey(normalizedLensId)) {
            rawCalibrationDcpIdsByLens[normalizedLensId]
        } else {
            rawCalibrationDcpId
        }
    }

    fun hasRawDcpSelection(): Boolean {
        return !com.hinnka.mycamera.raw.DcpManager.isStandardBuiltInId(rawDcpId) ||
            rawDcpIdsByLens.values.any { !com.hinnka.mycamera.raw.DcpManager.isStandardBuiltInId(it) } ||
            rawCalibrationDcpId != null ||
            rawCalibrationDcpIdsByLens.values.any { it != null } ||
            rawFilmToneMap
    }

    /**
     * 返回该预设依赖的全部 LUT 键，包括主 LUT 与专业模式基准色彩校正 LUT。
     */
    fun referencedLutIds(): List<String> {
        return listOfNotNull(
            normalizeLutId(lutId),
            normalizeLutId(rawBaselineLutId),
        ).distinct()
    }

    /** 返回该预设依赖的全部 DCP/XMP 键，包括配置与相机色彩标定（含镜头覆盖）。 */
    fun referencedDcpIds(): List<String> {
        return buildList {
            rawDcpId?.takeIf { it.isNotBlank() }?.let(::add)
            rawDcpIdsByLens.values.forEach { dcpId ->
                dcpId?.takeIf { it.isNotBlank() }?.let(::add)
            }
            rawCalibrationDcpId?.takeIf { it.isNotBlank() }?.let(::add)
            rawCalibrationDcpIdsByLens.values.forEach { dcpId ->
                dcpId?.takeIf { it.isNotBlank() }?.let(::add)
            }
        }.distinct()
    }

    /**
     * 将包内资源键替换为导入后实际生成的资源 ID。
     */
    fun withResolvedContentReferences(
        lutIdsBySourceKey: Map<String, String>,
        resolvedFrameId: String?,
        dcpIdsBySourceKey: Map<String, String> = emptyMap(),
    ): CameraPreset {
        fun resolveLut(sourceKey: String?): String? {
            val normalizedKey = normalizeLutId(sourceKey) ?: return null
            return requireNotNull(lutIdsBySourceKey[normalizedKey]) {
                "Missing resolved LUT key: $normalizedKey"
            }
        }

        fun resolveDcp(sourceKey: String?): String? {
            val normalizedKey = sourceKey?.takeIf { it.isNotBlank() } ?: return null
            return requireNotNull(dcpIdsBySourceKey[normalizedKey]) {
                "Missing resolved DCP key: $normalizedKey"
            }
        }

        return copy(
            lutId = resolveLut(lutId),
            frameId = resolvedFrameId,
            rawDcpId = resolveDcp(rawDcpId),
            rawDcpIdsByLens = rawDcpIdsByLens.mapValues { (_, dcpId) -> resolveDcp(dcpId) },
            rawCalibrationDcpId = resolveDcp(rawCalibrationDcpId),
            rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens.mapValues { (_, dcpId) -> resolveDcp(dcpId) },
            rawBaselineLutId = resolveLut(rawBaselineLutId),
        )
    }

    /** 预设携带的 AgX / Filmic 曲线参数，其余字段为默认值。 */
    fun rawEngineToneCurve(): RawToneMappingParameters {
        return RawToneMappingParameters.DEFAULT.copy(
            agxBlackRelativeExposure = rawAgxBlackRelativeExposure,
            agxWhiteRelativeExposure = rawAgxWhiteRelativeExposure,
            agxToe = rawAgxToe,
            agxShoulder = rawAgxShoulder,
            filmicBlackRelativeExposure = rawFilmicBlackRelativeExposure,
            filmicWhiteRelativeExposure = rawFilmicWhiteRelativeExposure,
        ).normalized()
    }

    fun resolvedRawAdaptiveExposureMode(): RawAdaptiveExposureMode =
        normalizeRawAdaptiveExposureMode(rawAdaptiveExposureMode)

    fun resolvedRawMeteringMode(): MeteringMode =
        normalizeRawMeteringMode(rawMeteringMode)

    fun normalizedForPersistence(): CameraPreset {
        val normalized = withoutLegacyHdf()
        val engineToneCurve = rawEngineToneCurve()
        return normalized
            .copy(
                colorRecipe = normalized.colorRecipe,
                lutId = normalizeLutId(lutId),
                rawAdaptiveExposureMode = normalizeRawAdaptiveExposureMode(rawAdaptiveExposureMode).persistedValue,
                rawMeteringMode = normalizeRawMeteringMode(rawMeteringMode).name,
                rawDcpId = rawDcpId?.takeIf { it.isNotBlank() },
                rawDcpIdsByLens = normalizeRawDcpIdsByLens(rawDcpIdsByLens),
                rawCalibrationDcpId = rawCalibrationDcpId?.takeIf { it.isNotBlank() },
                rawCalibrationDcpIdsByLens = normalizeRawDcpIdsByLens(rawCalibrationDcpIdsByLens),
                rawHncsProfileId = HncsProfileManager.DEFAULT_PROFILE_ID,
                rawHncsRenderIntent = HncsRenderIntent.Standard.assetValue,
                rawHncsFilmCurveMode = HncsFilmCurveMode.fromPersistedValue(
                    rawHncsFilmCurveMode
                ).persistedValue,
                rawMaxSharpening = RawSharpeningDefaults.normalize(rawMaxSharpening),
                rawMaxNoiseReduction = RawDenoiseDefaults.normalize(rawMaxNoiseReduction),
                rawMaxChromaNoiseReduction =
                    RawDenoiseDefaults.normalize(rawMaxChromaNoiseReduction),
                rawExposureCompensation = rawExposureCompensation.coerceIn(-4f, 4f),
                rawHighlightsAdjustment = rawHighlightsAdjustment.coerceIn(-1f, 1f),
                rawShadowsAdjustment = rawShadowsAdjustment.coerceIn(-1f, 1f),
                rawBlackPointCorrection = rawBlackPointCorrection.coerceIn(-1f, 1f),
                rawWhitePointCorrection = rawWhitePointCorrection.coerceIn(-1f, 1f),
                rawFilmToneMap = rawFilmToneMap,
                rawLumixPhotoStyle = LumixPhotoStyle.fromPersistedValue(rawLumixPhotoStyle).assetName,
                rawCanonPictureStyle = CanonPictureStyle.fromPersistedValue(rawCanonPictureStyle).persistedValue,
                rawCanonExposureCompensationEv = RawToneMappingParameters.normalizeCanonExposureCompensation(
                    rawCanonExposureCompensationEv
                ),
                rawAgxBlackRelativeExposure = engineToneCurve.agxBlackRelativeExposure,
                rawAgxWhiteRelativeExposure = engineToneCurve.agxWhiteRelativeExposure,
                rawAgxToe = engineToneCurve.agxToe,
                rawAgxShoulder = engineToneCurve.agxShoulder,
                rawFilmicBlackRelativeExposure = engineToneCurve.filmicBlackRelativeExposure,
                rawFilmicWhiteRelativeExposure = engineToneCurve.filmicWhiteRelativeExposure,
            )
    }

    companion object {
        private val gson = Gson()

        internal fun normalizeLutId(lutId: String?): String? {
            return lutId?.takeIf { it.isNotBlank() && it != "none" }
        }

        internal fun normalizeRawAdaptiveExposureMode(value: String?): RawAdaptiveExposureMode {
            return RawAdaptiveExposureMode.fromPersistedValue(value)
                .takeUnless(RawAdaptiveExposureMode::usesQualcommAdrc)
                ?: RawAdaptiveExposureMode.DEFAULT
        }

        internal fun normalizeRawMeteringMode(value: String?): MeteringMode {
            return value?.let { name ->
                MeteringMode.entries.firstOrNull { it.name == name }
            } ?: MeteringMode.SYSTEM_DEFAULT
        }

        internal fun normalizeRawDcpIdsByLens(rawDcpIdsByLens: Map<String, String?>): Map<String, String?> {
            return rawDcpIdsByLens
                .filterKeys { it.isNotBlank() }
                .mapValues { (_, dcpId) -> dcpId?.takeIf { it.isNotBlank() } }
                .toSortedMap()
        }

        // 场景默认预设
        val BUILT_IN_PRESETS = listOf(
            CameraPreset(
                id = "builtin_250d",
                name = "250D",
                lutId = "film_kodak_5207",
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT.copy(
                    bloom = 0.08f,
                    filmGrain = 0.2f,
                    softLight = 0.2f,
                    vignette = -0.25f,
                ),
                frameId = "time",
                rawAdaptiveExposureMode = RawAdaptiveExposureMode.OFF.persistedValue,
                rawMeteringMode = MeteringMode.CENTER_WEIGHTED.name,
                rawRenderingEngine = RawRenderingEngine.AgX.name,
                rawMaxNoiseReduction = 0f,
                rawMaxChromaNoiseReduction = 0f,
                isBuiltIn = true,
            ),
            CameraPreset(
                id = "builtin_500t",
                name = "500T",
                lutId = "film_kodak_5219",
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT.copy(
                    bloom = 0.1f,
                    filmGrain = 0.2f,
                    halation = 0.2f,
                    softLight = 0.2f,
                    vignette = -0.25f,
                ),
                frameId = "time",
                rawAdaptiveExposureMode = RawAdaptiveExposureMode.OFF.persistedValue,
                rawMeteringMode = MeteringMode.CENTER_WEIGHTED.name,
                rawRenderingEngine = RawRenderingEngine.AgX.name,
                rawMaxNoiseReduction = 0f,
                rawMaxChromaNoiseReduction = 0f,
                isBuiltIn = true,
            ),
            CameraPreset(
                id = "builtin_std",
                name = "STD",
                lutId = "standard",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    contrast = 1.05f,
                    saturation = 1.05f,
                    tonality = 0.3f,
                ),
                effects = EffectParams.DEFAULT.copy(
                    clarity = 0.25f,
                ),
                rawDcpId = "builtin_profile_standard",
                rawMaxNoiseReduction = 0f,
                rawMaxChromaNoiseReduction = 0f,
                professionalModeOnly = true,
                isBuiltIn = true,
            ),
            CameraPreset(
                id = "builtin_fotu",
                name = "FOTU",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.2f,
                ),
                frameId = "time",
                rawAdaptiveExposureMode = RawAdaptiveExposureMode.OFF.persistedValue,
                rawMeteringMode = MeteringMode.CENTER_WEIGHTED.name,
                rawRenderingEngine = RawRenderingEngine.Fotufilm.name,
                rawMaxNoiseReduction = 0f,
                rawMaxChromaNoiseReduction = 0f,
                rawExposureCompensation = 0.7f,
                rawFotufilmDocument = """{"stock":"portra400","paper":"vision-2383"}""",
                professionalModeOnly = true,
                isBuiltIn = true,
            ),
            CameraPreset(
                id = "builtin_m9",
                name = "M9",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    color = 0.2f,
                    contrast = 1.1f,
                    temperature = -0.2f,
                ),
                effects = EffectParams.DEFAULT,
                rawRenderingEngine = RawRenderingEngine.Leica.name,
                rawMaxNoiseReduction = 0f,
                rawMaxChromaNoiseReduction = 0f,
                rawExposureCompensation = -0.3f,
                rawLeicaUseM9ColorMatrix = true,
                professionalModeOnly = true,
                isBuiltIn = true,
            ),
            CameraPreset(
                id = "builtin_x2d",
                name = "X2D",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.0f, 0.33f, 0.28f, 0.65f, 0.7f, 1.0f, 1.0f
                    ),
                ),
                effects = EffectParams.DEFAULT.copy(
                    clarity = 0.25f,
                ),
                ultraHdrGainMapEnabled = true,
                rawRenderingEngine = RawRenderingEngine.Hncs.name,
                rawMaxNoiseReduction = 0f,
                rawMaxChromaNoiseReduction = 0f,
                rawHncsColorMatchingEnabled = false,
                professionalModeOnly = true,
                isBuiltIn = true,
            ),
            CameraPreset(
                id = "builtin_grd",
                name = "GRD",
                lutId = "ricoh_negative",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    blueChroma = 0.1f,
                    blueLightness = -0.2f,
                    contrast = 1.075f,
                    temperature = -0.05f,
                    tint = -0.25f,
                    tonality = 0.25f,
                ),
                effects = EffectParams.DEFAULT,
                rawMaxNoiseReduction = 0f,
                rawMaxChromaNoiseReduction = 0f,
                isBuiltIn = true,
            ),
        )

        fun fromJson(json: String): CameraPreset? = CameraPresetJsonCodec.fromJson(json)

        fun listFromJson(json: String): List<CameraPreset> = CameraPresetJsonCodec.listFromJson(json)

        fun listToJson(list: List<CameraPreset>): String = gson.toJson(list.map { it.normalizedForPersistence() })
    }
}
