package com.hinnka.mycamera.model

import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.HncsRenderIntent
import com.hinnka.mycamera.raw.HncsProfileManager
import com.hinnka.mycamera.raw.LumixPhotoStyle
import com.hinnka.mycamera.raw.CanonPictureStyle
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
    // 专业模式参数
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

    fun normalizedForPersistence(): CameraPreset {
        val normalized = withoutLegacyHdf()
        val engineToneCurve = rawEngineToneCurve()
        return normalized
            .copy(
                colorRecipe = normalized.colorRecipe,
                lutId = normalizeLutId(lutId),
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

        internal fun normalizeRawDcpIdsByLens(rawDcpIdsByLens: Map<String, String?>): Map<String, String?> {
            return rawDcpIdsByLens
                .filterKeys { it.isNotBlank() }
                .mapValues { (_, dcpId) -> dcpId?.takeIf { it.isNotBlank() } }
                .toSortedMap()
        }

        // 场景默认预设
        val BUILT_IN_PRESETS = listOf(
            CameraPreset(
                id = "builtin_default",
                name = "builtin_default",
                lutId = "standard",
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT,
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_leica_m9_moment",
                name = "builtin_leica_m9_moment",
                lutId = "leica_m9",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    exposure = -0.3f,
                    saturation = 0.9f,
                    color = 0.12f,
                    primaryRedSaturation = 0.06f,
                    primaryBlueSaturation = 0.04f,
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.0f, 0.25f, 0.24f, 0.66f, 0.74f, 1.0f, 1.0f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.2f,
                ),
                frameId = "leica",
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_fuji_classic_neg",
                name = "builtin_fuji_classic_neg",
                lutId = "nc",
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT,
                frameId = "time",
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_ricoh_gr_street",
                name = "builtin_ricoh_gr_street",
                lutId = "ricoh_negative",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    masterCurvePoints = floatArrayOf(
                        0.0f, 0.02f, 0.28f, 0.25f, 0.72f, 0.76f, 1.0f, 0.98f
                    )
                ),
                effects = EffectParams.DEFAULT.copy(
                    clarity = 0.14f,
                    vignette = -0.18f,
                ),
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_cinematic",
                name = "builtin_cinematic",
                lutId = "film_kodak_5207",
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT.copy(
                    filmGrain = 0.20f,
                    vignette = -0.2f,
                ),
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_monochrome",
                name = "builtin_monochrome",
                lutId = "monochrome",
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    contrast = 1.2f,
                    masterCurvePoints = floatArrayOf(
                        0.06f, 0.0f, 0.30f, 0.26f, 0.72f, 0.78f, 0.94f, 1.0f
                    ),
                ),
                effects = EffectParams.DEFAULT.copy(
                    clarity = 0.16f,
                    filmGrain = 0.18f,
                    vignette = -0.20f,
                ),
                frameId = "black_border",
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_hasselblad_natural",
                name = "builtin_hasselblad_natural",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    masterCurvePoints = floatArrayOf(0f, 0f, 0.33f, 0.28f, 0.65f, 0.70f, 1f, 1f),
                ),
                effects = EffectParams.DEFAULT,
                frameId = "hasselblad",
                rawRenderingEngine = RawRenderingEngine.Hncs.name,
                rawHncsColorMatchingEnabled = false,
                professionalModeOnly = true,
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_leica_m9_raw",
                name = "builtin_leica_m9_raw",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT.copy(
                    color = 0.08f,
                ),
                effects = EffectParams.DEFAULT.copy(
                    vignette = -0.18f,
                ),
                frameId = "leica",
                rawRenderingEngine = RawRenderingEngine.Leica.name,
                rawLeicaUseM9ColorMatrix = true,
                rawExposureCompensation = -0.2f,
                professionalModeOnly = true,
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_classic_film",
                name = "builtin_classic_film",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT,
                frameId = "time",
                rawRenderingEngine = RawRenderingEngine.Fotufilm.name,
                rawFotufilmDocument = """{"stock":"ultramax400","paper":"endura-premier"}""",
                professionalModeOnly = true,
                isBuiltIn = true
            ),
            CameraPreset(
                id = "builtin_cinestill_night",
                name = "builtin_cinestill_night",
                lutId = null,
                colorRecipe = ColorRecipeParams.DEFAULT,
                effects = EffectParams.DEFAULT.copy(
                    halation = 0.22f,
                    bloom = 0.08f,
                ),
                frameId = "time",
                rawRenderingEngine = RawRenderingEngine.Fotufilm.name,
                rawFotufilmDocument = """{"stock":"cinestill800t"}""",
                professionalModeOnly = true,
                isBuiltIn = true
            ),
        )

        fun fromJson(json: String): CameraPreset? = CameraPresetJsonCodec.fromJson(json)

        fun listFromJson(json: String): List<CameraPreset> = CameraPresetJsonCodec.listFromJson(json)

        fun listToJson(list: List<CameraPreset>): String = gson.toJson(list.map { it.normalizedForPersistence() })
    }
}
