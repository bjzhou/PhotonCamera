package com.hinnka.mycamera.raw

import android.content.Context
import com.hinnka.mycamera.utils.PLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

enum class DcpProfileGroup {
    BUILT_IN_STANDARD,
    CUSTOM,
    BUILT_IN_LEGACY,
}

data class DcpInfo(
    val id: String,
    val nameMap: Map<String, String>,
    val filePath: String,
    val isBuiltIn: Boolean = false,
    val group: DcpProfileGroup = if (isBuiltIn) DcpProfileGroup.BUILT_IN_LEGACY else DcpProfileGroup.CUSTOM,
    val role: DcpRole = DcpRole.PROFILE,
    val takesOverCameraCalibration: Boolean = false,
) {
    val isCameraCalibration: Boolean
        get() = role == DcpRole.CAMERA_CALIBRATION

    fun getName(locale: Locale = Locale.getDefault()): String {
        val language = if (locale.language == "zh") "zh" else "en"
        return nameMap[language] ?: nameMap["en"] ?: id
    }
}

data class DcpRgbTable(
    val dimensions: Int,
    val divisions: Int,
    val primaries: Int = PRIMARIES_SRGB,
    val gamma: Int = GAMMA_SRGB,
    val gamut: Int = GAMUT_CLIP,
    val samples: FloatArray,
    val monochrome: Boolean = false,
) {
    val isValid: Boolean
        get() {
            if (divisions < 2) return false
            val expectedEntries = when (dimensions) {
                1 -> divisions.toLong()
                3 -> divisions.toLong() * divisions.toLong() * divisions.toLong()
                else -> return false
            }
            return samples.size.toLong() == expectedEntries * 3L
        }

    /** Row-major 3x3 matrix mapping linear ProPhoto RGB (D50) to this table's linear primaries. */
    fun proPhotoToTableMatrix(): FloatArray = when (primaries) {
        PRIMARIES_PROPHOTO -> RawToneMappingGl.identityMatrix3x3()
        PRIMARIES_SRGB -> RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.SRGB)
        PRIMARIES_P3 -> RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.DisplayP3)
        PRIMARIES_REC2020 -> RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.BT2020)
        PRIMARIES_ADOBE -> PROPHOTO_TO_ADOBE_RGB.copyOf()
        else -> RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.SRGB)
    }

    /** Row-major 3x3 matrix mapping this table's linear primaries back to linear ProPhoto RGB (D50). */
    fun tableToProPhotoMatrix(): FloatArray = when (primaries) {
        PRIMARIES_PROPHOTO -> RawToneMappingGl.identityMatrix3x3()
        PRIMARIES_SRGB -> RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.SRGB, ColorSpace.ProPhoto)
        PRIMARIES_P3 -> RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.DisplayP3, ColorSpace.ProPhoto)
        PRIMARIES_REC2020 -> RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.BT2020, ColorSpace.ProPhoto)
        PRIMARIES_ADOBE -> ADOBE_RGB_TO_PROPHOTO.copyOf()
        else -> RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.SRGB, ColorSpace.ProPhoto)
    }

    companion object {
        const val PRIMARIES_SRGB = 0
        const val PRIMARIES_ADOBE = 1
        const val PRIMARIES_PROPHOTO = 2
        const val PRIMARIES_P3 = 3
        const val PRIMARIES_REC2020 = 4

        const val GAMMA_LINEAR = 0
        const val GAMMA_SRGB = 1
        const val GAMMA_1_8 = 2
        const val GAMMA_2_2 = 3
        const val GAMMA_REC2020 = 4

        const val GAMUT_CLIP = 0
        const val GAMUT_EXTEND = 1

        // Exact D50 Bradford-adapted ProPhoto <-> Adobe RGB (1998) linear matrices.
        private val PROPHOTO_TO_ADOBE_RGB = floatArrayOf(
            1.3265656f, -0.2768808f, -0.0496848f,
            -0.0259110f, 1.0793884f, -0.0534774f,
            0.0000000f, -0.0000001f, 1.0000001f,
        )
        private val ADOBE_RGB_TO_PROPHOTO = floatArrayOf(
            0.7576531f, 0.1943862f, 0.0479607f,
            0.0181845f, 0.9310903f, 0.0507252f,
            0.0000000f, 0.0000001f, 0.9999999f,
        )
    }
}

data class DcpRgbToneCurves(
    val red: FloatArray,
    val green: FloatArray,
    val blue: FloatArray,
) {
    val sampleCount: Int
        get() = red.size

    val isValid: Boolean
        get() = red.size >= 2 && red.size == green.size && red.size == blue.size
}

data class DcpHueSatMap(
    val hueDivisions: Int,
    val satDivisions: Int,
    val valueDivisions: Int,
    val values: FloatArray,
    val encoding: Int = ENCODING_LINEAR
) {
    companion object {
        const val ENCODING_LINEAR = 0
        const val ENCODING_SRGB = 1
    }

    val isValid: Boolean
        get() = hueDivisions > 0 &&
            satDivisions > 0 &&
            valueDivisions > 0 &&
            values.size == hueDivisions * satDivisions * valueDivisions * 3
}

enum class DcpDefaultBlackRender(val tagValue: Int) {
    Auto(0),
    None(1);

    companion object {
        fun fromTagValue(tagValue: Int?): DcpDefaultBlackRender {
            return values().firstOrNull { it.tagValue == tagValue } ?: Auto
        }

        /** Black-render policy authored into PhotonCamera's generated DNG profiles. */
        fun generated(isLinearRaw: Boolean, hasGainMap: Boolean): DcpDefaultBlackRender =
            if (isLinearRaw || hasGainMap) None else Auto
    }
}

internal data class ResolvedHncsCalibration(
    val colorCorrectionMatrix: FloatArray,
    val cameraWhite: FloatArray,
    val hncsColorCalibration: DcpHncsColorCalibration,
)

class HncsCalibrationSource internal constructor(context: Context) {
    private val appContext = context.applicationContext
    private val profileManager = HncsProfileManager(appContext)
    private val targetCalibration = EquivalentCameraTarget.HasselbladX2DII100C.calibration

    internal fun prewarm() {
        targetCalibration.prewarm(appContext)
        profileManager.prewarmCalibration()
    }

    /**
     * Direct X2D II 100C sensor calibration semantics: interprets the RAW sensor with
     * Hasselblad's Phocus CCT matrix and 2D Cb/Cr LUT into linear HNCS/ProPhoto RGB.
     */
    internal fun resolve(
        metadata: RawMetadata,
        workingColorSpace: ColorSpace,
    ): ResolvedHncsCalibration? {
        val whiteXy = runCatching {
            targetCalibration.directCameraWhiteXy(appContext, metadata)
        }.getOrNull()
        val cct = whiteXy?.let(DngSdkColorSpec::colorTemperatureForXy)
            ?: metadata.colorTemperature?.takeIf { it.isFinite() && it > 0f }
            ?: return null
        val resolved = profileManager.resolveColorCalibration(cct) ?: return null
        val neutral = DngSdkColorSpec.cameraNeutralFromWb(metadata.whiteBalanceGains)
        val maxNeutral = neutral.maxOrNull()?.takeIf { it.isFinite() && it > 0f } ?: 1f
        val cameraWhite = FloatArray(3) { channel ->
            (neutral[channel] / maxNeutral).coerceIn(0.001f, 1f)
        }
        val wbCameraToWorking = if (
            workingColorSpace == ColorSpace.ProPhoto || workingColorSpace == ColorSpace.HNCS
        ) {
            resolved.cameraToHncsMatrix
        } else {
            DngSdkColorSpec.multiplyMatrix3x3(
                RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.HNCS, workingColorSpace),
                resolved.cameraToHncsMatrix,
            )
        }
        val sensorToWorking = wbCameraToWorking.copyOf().also { matrix ->
            for (row in 0..2) {
                for (column in 0..2) {
                    matrix[row * 3 + column] /= cameraWhite[column]
                }
            }
        }
        if (sensorToWorking.any { !it.isFinite() }) return null
        return ResolvedHncsCalibration(
            colorCorrectionMatrix = sensorToWorking,
            cameraWhite = cameraWhite,
            hncsColorCalibration = resolved.colorCalibration,
        )
    }
}

data class DcpProfile(
    val profileName: String,
    val calibrationIlluminant1: Int,
    val calibrationIlluminant2: Int,
    val baselineExposureOffset: Float,
    val defaultBlackRender: DcpDefaultBlackRender = DcpDefaultBlackRender.Auto,
    val supportsOverrange: Boolean = false,
    val colorMatrix1: FloatArray?,
    val colorMatrix2: FloatArray?,
    val forwardMatrix1: FloatArray?,
    val forwardMatrix2: FloatArray?,
    val hueSatDeltas1: DcpHueSatMap?,
    val hueSatDeltas2: DcpHueSatMap?,
    val lookTable: DcpHueSatMap?,
    val toneCurve: DcpToneCurve?,
    val analogBalance: FloatArray? = null,
    val cameraCalibration1: FloatArray? = null,
    val cameraCalibration2: FloatArray? = null,
    val rgbTable: DcpRgbTable? = null,
    val toneCurvePv2012: DcpToneCurve? = null,
    val toneCurvePv2012Red: DcpToneCurve? = null,
    val toneCurvePv2012Green: DcpToneCurve? = null,
    val toneCurvePv2012Blue: DcpToneCurve? = null,
    val convertToGrayscale: Boolean = false,
    val profileGainTableMap: DngProfileGainTableMap? = null,
    val prebuiltToneCurveLut: FloatArray? = null,
    internal val hncsCalibrationSource: HncsCalibrationSource? = null,
) {
    val hasCameraCalibration: Boolean
        get() = hncsCalibrationSource != null ||
            colorMatrix1 != null ||
            colorMatrix2 != null ||
            forwardMatrix1 != null ||
            forwardMatrix2 != null

    val classification: DcpClassification by lazy {
        DcpRoleClassifier.classify(this)
    }

    val role: DcpRole
        get() = classification.role

    val isCameraCalibrationOnly: Boolean
        get() = classification.role == DcpRole.CAMERA_CALIBRATION

    val takesOverCameraCalibration: Boolean
        get() = classification.takesOverCameraCalibration

    // Parsed profile assets are immutable. Share this curve across AWB-dependent
    // render plans; a reloaded or copied profile owns a fresh lazy cache.
    internal val toneCurveLut: FloatArray? by lazy {
        val baseCurve = prebuiltToneCurveLut
            ?: toneCurve?.takeIf { it.isValid }?.toLut()
        val pv2012 = toneCurvePv2012?.takeIf { it.isValid && !it.isIdentity }
        if (pv2012 != null) {
            DcpToneCurve.composeSrgbCurveOverLinearLut(
                baseLinearLut = baseCurve ?: ACR3Curve.samples(),
                srgbOverlayCurve = pv2012,
            )
        } else {
            baseCurve
        }
    }

    internal val rgbToneCurvesLut: DcpRgbToneCurves? by lazy {
        val red = toneCurvePv2012Red?.takeIf { it.isValid && !it.isIdentity }
        val green = toneCurvePv2012Green?.takeIf { it.isValid && !it.isIdentity }
        val blue = toneCurvePv2012Blue?.takeIf { it.isValid && !it.isIdentity }
        if (red == null && green == null && blue == null) {
            null
        } else {
            val count = DcpToneCurve.RGB_CURVE_SAMPLE_COUNT
            val identity = FloatArray(count) { index -> index / (count - 1f) }
            DcpRgbToneCurves(
                red = red?.toLut(count) ?: identity,
                green = green?.toLut(count) ?: identity,
                blue = blue?.toLut(count) ?: identity,
            )
        }
    }
}

data class DcpRenderPlan(
    val profileName: String,
    val workingColorSpace: ColorSpace,
    val baselineExposureOffset: Float,
    val defaultBlackRender: DcpDefaultBlackRender,
    val supportsOverrange: Boolean = false,
    val colorCorrectionMatrix: FloatArray,
    val cameraWhite: FloatArray = floatArrayOf(1f, 1f, 1f),
    val hueSatMap: DcpHueSatMap?,
    val lookTable: DcpHueSatMap?,
    val toneCurveLut: FloatArray?,
    val rgbTable: DcpRgbTable? = null,
    val rgbToneCurves: DcpRgbToneCurves? = null,
    val convertToGrayscale: Boolean = false,
    val profileGainTableMap: DngProfileGainTableMap? = null,
    val hncsColorCalibration: DcpHncsColorCalibration? = null,
)

object DcpProfileParser {
    private const val TAG = "DcpProfileParser"

    private data class CacheEntry(
        val contentSha256: String,
        val profile: DcpProfile
    )

    private val cache = mutableMapOf<String, CacheEntry>()
    private val renderPlanCache = mutableMapOf<String, DcpRenderPlan>()
    private data class FileStamp(val modified: Long, val length: Long)
    private data class FileHash(val stamp: FileStamp, val sha256: String)
    private val fileHashes = mutableMapOf<String, FileHash>()
    private val verifiedAssets = mutableMapOf<String, FileStamp>()
    @Volatile
    private var builtInHncsCalibrationProfile: DcpProfile? = null
    private fun File.stamp() = FileStamp(lastModified(), length())

    fun parse(filePath: String): DcpProfile? {
        val file = File(filePath)
        if (!file.exists() || !file.canRead()) {
            PLog.e(TAG, "DCP file not readable: $filePath")
            return null
        }
        val contentSha256 = runCatching { sha256(file) }.getOrElse {
            PLog.e(TAG, "Failed to hash DCP: $filePath", it)
            return null
        }
        val cached = synchronized(cache) { cache[filePath] }
        if (cached != null && cached.contentSha256 == contentSha256) {
            return cached.profile
        }

        return runCatching {
            if (XmpProfileParser.isXmpFileName(filePath)) {
                XmpProfileParser.parse(filePath)
                    ?: error("Invalid XMP profile: $filePath")
            } else {
                val json = DcpNativeBridge.parseDcpToJson(filePath)
                parseJson(json)
            }
        }.onSuccess { profile ->
            synchronized(cache) {
                cache[filePath] = CacheEntry(contentSha256, profile)
            }
            PLog.d(TAG, "Parsed profile: $filePath, profile=${profile.profileName}")
        }.onFailure { error ->
            PLog.e(TAG, "Failed to parse profile: $filePath", error)
        }.getOrNull()
    }

    /** Resolves a DCP/XMP/built-in profile, materializing assets and parsing its current content. */
    fun resolveProfile(context: Context, dcpInfo: DcpInfo?): DcpProfile? {
        if (dcpInfo == null) return null
        resolveProgrammaticBuiltInProfile(context, dcpInfo.id)?.let { return it }
        return resolveFilePath(context, dcpInfo)?.let(::parse)
    }

    /** Resolves a built-in profile ID (programmatic or asset-backed) without requiring a [DcpInfo] lookup. */
    internal fun resolveBuiltInProfile(context: Context, profileId: String?): DcpProfile? {
        resolveProgrammaticBuiltInProfile(context, profileId)?.let { return it }
        val assetPath = when (profileId) {
            DcpManager.BUILTIN_PROFILE_COLOR -> DcpManager.BUILTIN_COLOR_PROFILE_ASSET_PATH
            DcpManager.BUILTIN_PROFILE_MONOCHROME -> DcpManager.BUILTIN_MONOCHROME_PROFILE_ASSET_PATH
            DcpManager.BUILTIN_PROFILE_LANDSCAPE -> DcpManager.BUILTIN_LANDSCAPE_PROFILE_ASSET_PATH
            DcpManager.BUILTIN_PROFILE_FILM -> DcpManager.BUILTIN_FILM_PROFILE_ASSET_PATH
            DcpManager.BUILTIN_PROFILE_FILM2 -> DcpManager.BUILTIN_FILM2_PROFILE_ASSET_PATH
            else -> return null
        }
        return resolveProfile(
            context,
            DcpInfo(
                id = profileId,
                nameMap = mapOf("en" to profileId, "zh" to profileId),
                filePath = assetPath,
                isBuiltIn = true,
                group = DcpProfileGroup.BUILT_IN_STANDARD,
            ),
        )
    }

    /**
     * Composes a base camera calibration profile (CM/FM/HueSatDeltas) with a look/rendering
     * profile (LookTable/ToneCurve/RGBTable/Grayscale) following DNG SDK / ACR semantics:
     * - If [profile] carries its own camera calibration (stylized camera DCP), it takes over completely.
     * - If [profile] is look-only (built-in standard profiles or XMP), [baseCalibration] provides the
     *   sensor calibration layer and [profile] provides the creative rendering layer.
     * - A neutral hue-twist protection LookTable on [baseCalibration] (such as Adobe Standard's
     *   constant-value table) is preserved only when [profile] does not supply its own LookTable.
     */
    fun composeCalibrationAndProfile(
        baseCalibration: DcpProfile?,
        profile: DcpProfile?,
    ): DcpProfile? {
        if (profile == null) return baseCalibration
        if (baseCalibration == null) return profile
        if (profile.hasCameraCalibration) return profile

        val baseProtectionLookTable = baseCalibration.lookTable
            ?.takeIf { it.isValid && !DcpRoleClassifier.isStylizedLookTable(it) }
        val effectiveLookTable = profile.lookTable?.takeIf { it.isValid } ?: baseProtectionLookTable

        return DcpProfile(
            profileName = "${baseCalibration.profileName} + ${profile.profileName}",
            calibrationIlluminant1 = baseCalibration.calibrationIlluminant1,
            calibrationIlluminant2 = baseCalibration.calibrationIlluminant2,
            baselineExposureOffset = baseCalibration.baselineExposureOffset,
            defaultBlackRender = baseCalibration.defaultBlackRender,
            supportsOverrange = baseCalibration.supportsOverrange,
            colorMatrix1 = baseCalibration.colorMatrix1,
            colorMatrix2 = baseCalibration.colorMatrix2,
            forwardMatrix1 = baseCalibration.forwardMatrix1,
            forwardMatrix2 = baseCalibration.forwardMatrix2,
            hueSatDeltas1 = baseCalibration.hueSatDeltas1,
            hueSatDeltas2 = baseCalibration.hueSatDeltas2,
            lookTable = effectiveLookTable,
            toneCurve = profile.toneCurve,
            analogBalance = baseCalibration.analogBalance,
            cameraCalibration1 = baseCalibration.cameraCalibration1,
            cameraCalibration2 = baseCalibration.cameraCalibration2,
            rgbTable = profile.rgbTable,
            toneCurvePv2012 = profile.toneCurvePv2012,
            toneCurvePv2012Red = profile.toneCurvePv2012Red,
            toneCurvePv2012Green = profile.toneCurvePv2012Green,
            toneCurvePv2012Blue = profile.toneCurvePv2012Blue,
            convertToGrayscale = profile.convertToGrayscale,
            profileGainTableMap = profile.profileGainTableMap,
            prebuiltToneCurveLut = profile.prebuiltToneCurveLut,
            hncsCalibrationSource = baseCalibration.hncsCalibrationSource,
        )
    }

    fun resolveRenderPlan(
        context: Context,
        dcpInfo: DcpInfo?,
        metadata: RawMetadata,
        workingColorSpace: ColorSpace = ColorSpace.ProPhoto
    ): DcpRenderPlan? {
        return resolveRenderPlan(
            context = context,
            profileInfo = dcpInfo,
            calibrationInfo = null,
            metadata = metadata,
            workingColorSpace = workingColorSpace,
        )
    }

    fun resolveRenderPlan(
        context: Context,
        profileInfo: DcpInfo?,
        calibrationInfo: DcpInfo?,
        metadata: RawMetadata,
        workingColorSpace: ColorSpace = ColorSpace.ProPhoto,
    ): DcpRenderPlan? {
        if (profileInfo == null && calibrationInfo == null) return null
        if (calibrationInfo == null && profileInfo != null) {
            resolveProgrammaticBuiltInProfile(context, profileInfo.id)?.let { programmatic ->
                return resolveRenderPlan(programmatic, metadata, workingColorSpace)
            }
        }
        val profileFilePath = profileInfo?.takeIf { !isProgrammaticBuiltInId(it.id) }
            ?.let { resolveFilePath(context, it) }
        val calibrationFilePath = calibrationInfo?.takeIf { !isProgrammaticBuiltInId(it.id) }
            ?.let { resolveFilePath(context, it) }
        val profileSha = profileFilePath?.let { path ->
            runCatching { sha256(File(path)) }.getOrElse {
                PLog.e(TAG, "Failed to hash profile: $path", it)
                return null
            }
        } ?: ""
        val calibrationSha = calibrationFilePath?.let { path ->
            runCatching { sha256(File(path)) }.getOrElse {
                PLog.e(TAG, "Failed to hash calibration DCP: $path", it)
                return null
            }
        } ?: ""
        val renderPlanKey =
            "${profileInfo?.id.orEmpty()}|$profileSha|${calibrationInfo?.id.orEmpty()}|$calibrationSha|" +
                "${buildRenderPlanKey(profileFilePath ?: calibrationFilePath.orEmpty(), "", metadata)}|working=${workingColorSpace.name}"
        synchronized(renderPlanCache) {
            renderPlanCache[renderPlanKey]?.let { return it }
        }

        val resolvedProfile = profileInfo?.let { resolveProfile(context, it) }
        val resolvedCalibration = calibrationInfo?.let { resolveProfile(context, it) }
        val composed = composeCalibrationAndProfile(resolvedCalibration, resolvedProfile) ?: return null
        return resolveRenderPlan(composed, metadata, workingColorSpace)?.also { plan ->
            synchronized(renderPlanCache) {
                renderPlanCache[renderPlanKey] = plan
            }
        }
    }

    fun resolveRenderPlan(
        profile: DcpProfile,
        metadata: RawMetadata,
        workingColorSpace: ColorSpace = ColorSpace.ProPhoto
    ): DcpRenderPlan? {
        val hncsResolved = profile.hncsCalibrationSource?.resolve(metadata, workingColorSpace)
        val selectedHueSat = if (hncsResolved != null) null else interpolateHueSatMap(profile, metadata)
        val selectedMatrix = hncsResolved?.colorCorrectionMatrix
            ?: DngSdkColorSpec.computeCameraToWorkingMatrix(
                profile = profile,
                metadata = metadata,
                workingColorSpace = workingColorSpace
            )
            ?: metadata.colorCorrectionMatrix
        val selectedCameraWhite = hncsResolved?.cameraWhite
            ?: DngSdkColorSpec.computeCameraWhite(
                profile = profile,
                metadata = metadata
            )
            ?: metadata.cameraWhite
        return DcpRenderPlan(
            profileName = profile.profileName,
            workingColorSpace = workingColorSpace,
            baselineExposureOffset = profile.baselineExposureOffset,
            defaultBlackRender = profile.defaultBlackRender,
            supportsOverrange = profile.supportsOverrange,
            colorCorrectionMatrix = selectedMatrix,
            cameraWhite = selectedCameraWhite,
            hueSatMap = selectedHueSat,
            lookTable = profile.lookTable?.takeIf { it.isValid },
            toneCurveLut = profile.toneCurveLut,
            rgbTable = profile.rgbTable?.takeIf { it.isValid },
            rgbToneCurves = profile.rgbToneCurvesLut?.takeIf { it.isValid },
            convertToGrayscale = profile.convertToGrayscale,
            profileGainTableMap = profile.profileGainTableMap?.takeIf { it.isValid },
            hncsColorCalibration = hncsResolved?.hncsColorCalibration?.takeIf { it.isValid },
        )
    }

    fun prewarm(context: Context, dcpInfo: DcpInfo?) {
        if (dcpInfo == null) return
        if (dcpInfo.id == DcpManager.BUILTIN_CALIBRATION_HNCS) {
            resolveBuiltInHncsCalibrationProfile(context).hncsCalibrationSource?.prewarm()
            return
        }
        if (isProgrammaticBuiltInId(dcpInfo.id)) return
        val start = System.currentTimeMillis()
        val filePath = resolveFilePath(context, dcpInfo) ?: return
        parse(filePath)
        PLog.d(TAG, "Prewarmed profile: ${dcpInfo.id}, took=${System.currentTimeMillis() - start}ms")
    }

    private val builtInStandardProfile by lazy {
        DcpProfile(
            profileName = "Standard",
            calibrationIlluminant1 = 0,
            calibrationIlluminant2 = 0,
            baselineExposureOffset = 0f,
            defaultBlackRender = DcpDefaultBlackRender.Auto,
            supportsOverrange = false,
            colorMatrix1 = null,
            colorMatrix2 = null,
            forwardMatrix1 = null,
            forwardMatrix2 = null,
            hueSatDeltas1 = null,
            hueSatDeltas2 = null,
            lookTable = null,
            toneCurve = null,
        )
    }

    private fun isProgrammaticBuiltInId(profileId: String?): Boolean =
        profileId == DcpManager.BUILTIN_PROFILE_STANDARD ||
            profileId == DcpManager.BUILTIN_CALIBRATION_HNCS

    private fun resolveBuiltInHncsCalibrationProfile(context: Context): DcpProfile {
        builtInHncsCalibrationProfile?.let { return it }
        return synchronized(this) {
            builtInHncsCalibrationProfile ?: DcpProfile(
                profileName = "Hasselblad X2D II 100C HNCS",
                calibrationIlluminant1 = 0,
                calibrationIlluminant2 = 0,
                baselineExposureOffset = 0f,
                defaultBlackRender = DcpDefaultBlackRender.Auto,
                supportsOverrange = false,
                colorMatrix1 = null,
                colorMatrix2 = null,
                forwardMatrix1 = null,
                forwardMatrix2 = null,
                hueSatDeltas1 = null,
                hueSatDeltas2 = null,
                lookTable = null,
                toneCurve = null,
                hncsCalibrationSource = HncsCalibrationSource(context.applicationContext),
            ).also { builtInHncsCalibrationProfile = it }
        }
    }

    internal fun resolveProgrammaticBuiltInProfile(
        context: Context,
        profileId: String?,
    ): DcpProfile? = when (profileId) {
        DcpManager.BUILTIN_PROFILE_STANDARD -> builtInStandardProfile
        DcpManager.BUILTIN_CALIBRATION_HNCS -> resolveBuiltInHncsCalibrationProfile(context)
        else -> null
    }

    fun clearCache() {
        synchronized(cache) {
            cache.clear()
        }
        synchronized(renderPlanCache) {
            renderPlanCache.clear()
        }
    }

    private fun buildRenderPlanKey(filePath: String, contentSha256: String, metadata: RawMetadata): String {
        val wbKey = metadata.whiteBalanceGains.joinToString(",") { gain ->
            (gain * 1000f).toInt().toString()
        }
        return "$filePath|$contentSha256|$wbKey|${metadata.colorCorrectionMatrix.contentHashCode()}"
    }

    private fun resolveFilePath(context: Context, dcpInfo: DcpInfo): String? {
        if (dcpInfo.filePath.isBlank()) return null
        val file = File(dcpInfo.filePath)
        if (file.exists()) return file.absolutePath
        if (!dcpInfo.isBuiltIn) return null

        val extension = if (XmpProfileParser.isXmpFileName(dcpInfo.filePath)) "xmp" else "dcp"
        val outFile = File(context.cacheDir, "built_in_dcp/${dcpInfo.id}.$extension")
        val assetKey = "${outFile.absolutePath}|${dcpInfo.filePath}"
        // APK assets cannot change during a process lifetime. Recheck after an APK
        // restart or a changed/deleted materialized file, without slider-time asset I/O.
        if (outFile.isFile && synchronized(verifiedAssets) {
                verifiedAssets[assetKey] == outFile.stamp()
            }) return outFile.absolutePath
        return runCatching {
            val assetBytes = context.assets.open(dcpInfo.filePath).use { it.readBytes() }
            val assetSha256 = sha256(assetBytes)
            val existingSha256 = outFile.takeIf { it.isFile }?.let { sha256(it) }
            if (existingSha256 != assetSha256) {
                outFile.parentFile?.mkdirs()
                val temporary = File.createTempFile(".${dcpInfo.id}.", ".tmp", outFile.parentFile)
                try {
                    temporary.outputStream().use { it.write(assetBytes) }
                    check(temporary.renameTo(outFile)) {
                        "Unable to install built-in DCP materialization: ${outFile.absolutePath}"
                    }
                } finally {
                    temporary.delete()
                }
                synchronized(fileHashes) { fileHashes.remove(outFile.absolutePath) }
            }
            synchronized(verifiedAssets) { verifiedAssets[assetKey] = outFile.stamp() }
            outFile.absolutePath
        }.onFailure {
            PLog.e(TAG, "Failed to materialize built-in DCP asset: ${dcpInfo.filePath}", it)
        }.getOrNull()
    }

    private fun sha256(file: File): String {
        val stamp = file.stamp()
        synchronized(fileHashes) { fileHashes[file.absolutePath] }?.let {
            if (it.stamp == stamp) return it.sha256
        }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_HASH_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHexString().also {
            synchronized(fileHashes) { fileHashes[file.absolutePath] = FileHash(stamp, it) }
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .toHexString()

    private fun ByteArray.toHexString(): String = buildString(size * 2) {
        for (value in this@toHexString) {
            append(HEX[(value.toInt() ushr 4) and 0x0f])
            append(HEX[value.toInt() and 0x0f])
        }
    }

    private const val DEFAULT_HASH_BUFFER_SIZE = 16 * 1024
    private const val HEX = "0123456789abcdef"

    private fun parseJson(json: String): DcpProfile {
        val root = JSONObject(json)
        return DcpProfile(
            profileName = root.optString("profileName", ""),
            calibrationIlluminant1 = root.optInt("calibrationIlluminant1", 0),
            calibrationIlluminant2 = root.optInt("calibrationIlluminant2", 0),
            baselineExposureOffset = root.optDouble("baselineExposureOffset", 0.0).toFloat(),
            defaultBlackRender = DcpDefaultBlackRender.fromTagValue(root.optInt("defaultBlackRender", 0)),
            supportsOverrange = root.optBoolean("supportsOverrange", false),
            colorMatrix1 = root.optJSONArray("colorMatrix1")?.toFloatArray(),
            colorMatrix2 = root.optJSONArray("colorMatrix2")?.toFloatArray(),
            forwardMatrix1 = root.optJSONArray("forwardMatrix1")?.toFloatArray(),
            forwardMatrix2 = root.optJSONArray("forwardMatrix2")?.toFloatArray(),
            hueSatDeltas1 = root.optJSONObject("hueSatDeltas1")?.toHueSatMap(root.optInt("hueSatMapEncoding", 0)),
            hueSatDeltas2 = root.optJSONObject("hueSatDeltas2")?.toHueSatMap(root.optInt("hueSatMapEncoding", 0)),
            lookTable = root.optJSONObject("lookTable")?.toHueSatMap(root.optInt("lookTableEncoding", 0)),
            toneCurve = root.optJSONArray("toneCurve")?.let { DcpToneCurve(it.toFloatArray()) },
            profileGainTableMap = root.optJSONObject("profileGainTableMap")?.toProfileGainTableMap(),
        )
    }

    private fun JSONObject.toProfileGainTableMap(): DngProfileGainTableMap? {
        val weights = optJSONArray("mapInputWeights")?.toFloatArray() ?: return null
        val gains = optJSONArray("gains")?.toFloatArray() ?: return null
        return DngProfileGainTableMap(
            mapPointsV = optInt("mapPointsV"),
            mapPointsH = optInt("mapPointsH"),
            mapSpacingV = optDouble("mapSpacingV"),
            mapSpacingH = optDouble("mapSpacingH"),
            mapOriginV = optDouble("mapOriginV"),
            mapOriginH = optDouble("mapOriginH"),
            mapPointsN = optInt("mapPointsN"),
            mapInputWeights = weights,
            gamma = optDouble("gamma", 1.0).toFloat(),
            gains = gains,
        ).takeIf { it.isValid }
    }

    private fun JSONObject.toHueSatMap(encoding: Int): DcpHueSatMap {
        return DcpHueSatMap(
            hueDivisions = optInt("hueDivisions"),
            satDivisions = optInt("satDivisions"),
            valueDivisions = optInt("valueDivisions"),
            values = optJSONArray("values")?.toFloatArray() ?: FloatArray(0),
            encoding = encoding
        )
    }

    private fun JSONArray.toFloatArray(): FloatArray {
        return FloatArray(length()) { index -> optDouble(index).toFloat() }
    }

    private fun interpolateHueSatMap(profile: DcpProfile, metadata: RawMetadata): DcpHueSatMap? {
        val first = profile.hueSatDeltas1?.takeIf { it.isValid } ?: return null
        val second = profile.hueSatDeltas2?.takeIf { it.isValid }
        if (second == null ||
            first.hueDivisions != second.hueDivisions ||
            first.satDivisions != second.satDivisions ||
            first.valueDivisions != second.valueDivisions
        ) {
            return first
        }

        val weight = DngSdkColorSpec.whiteXyForProfile(profile, metadata)?.let { whiteXy ->
            DngSdkColorSpec.hueSatWeightForWhite(
                profile.calibrationIlluminant1,
                profile.calibrationIlluminant2,
                whiteXy
            )
        } ?: 1f
        val values = FloatArray(first.values.size) { index ->
            first.values[index] * weight + second.values[index] * (1f - weight)
        }
        return first.copy(values = values)
    }

    private fun computeInterpolatedCameraToXyz(profile: DcpProfile, metadata: RawMetadata): FloatArray? {
        val weight = calculateInterpolationWeight(
            profile.calibrationIlluminant1,
            profile.calibrationIlluminant2,
            metadata.whiteBalanceGains
        )
        val matrix1 = computeCameraToXyz(
            forwardMatrix = profile.forwardMatrix1,
            colorMatrix = profile.colorMatrix1,
            illuminant = profile.calibrationIlluminant1
        )
        val matrix2 = computeCameraToXyz(
            forwardMatrix = profile.forwardMatrix2,
            colorMatrix = profile.colorMatrix2,
            illuminant = profile.calibrationIlluminant2
        )

        return when {
            matrix1 != null && matrix2 != null -> FloatArray(9) { i ->
                matrix1[i] * weight + matrix2[i] * (1f - weight)
            }
            matrix1 != null -> matrix1
            matrix2 != null -> matrix2
            else -> null
        }
    }

    private fun calculateInterpolationWeight(
        illuminant1: Int,
        illuminant2: Int,
        wbGains: FloatArray
    ): Float {
        if (illuminant1 == 0 || illuminant2 == 0 || wbGains.size < 4) {
            return 0f
        }
        val t1 = illuminantToTemp(illuminant1)
        val t2 = illuminantToTemp(illuminant2)
        if (abs(t1 - t2) < 100f) return 1f

        val currentRatio = wbGains[0] / max(wbGains[3], 1e-4f)
        val ratioWarm = 0.5f
        val ratioCool = 1.6f
        fun targetRatio(temp: Float): Float {
            return when {
                temp <= 2856f -> ratioWarm
                temp >= 6504f -> ratioCool
                else -> ratioWarm + (ratioCool - ratioWarm) * (temp - 2856f) / (6504f - 2856f)
            }
        }

        val r1 = targetRatio(t1)
        val r2 = targetRatio(t2)
        val diff = r1 - r2
        if (abs(diff) < 0.01f) return 0.5f
        return ((currentRatio - r2) / diff).coerceIn(0f, 1f)
    }

    private fun computeCameraToXyz(
        forwardMatrix: FloatArray?,
        colorMatrix: FloatArray?,
        illuminant: Int
    ): FloatArray? {
        if (forwardMatrix != null && forwardMatrix.size == 9) {
            return forwardMatrix
        }
        if (colorMatrix == null || colorMatrix.size != 9) {
            return null
        }
        val xyzToCam = colorMatrix
        val (lx, ly, lz) = illuminantWhitePoint(illuminant)
        val cameraNeutral = FloatArray(3)
        for (row in 0 until 3) {
            cameraNeutral[row] =
                xyzToCam[row * 3] * lx +
                xyzToCam[row * 3 + 1] * ly +
                xyzToCam[row * 3 + 2] * lz
        }
        val referenceMatrix = xyzToCam.copyOf()
        for (row in 0 until 3) {
            val neutral = if (abs(cameraNeutral[row]) > 1e-4f) cameraNeutral[row] else 1f
            referenceMatrix[row * 3] /= neutral
            referenceMatrix[row * 3 + 1] /= neutral
            referenceMatrix[row * 3 + 2] /= neutral
        }
        val cameraToIlluminant = invertMatrix3x3(referenceMatrix) ?: return null
        return multiplyMatrix3x3(chromaticAdaptation(illuminant), cameraToIlluminant)
    }

    private fun illuminantWhitePoint(illuminant: Int): Triple<Float, Float, Float> {
        return if (illuminant == 17) {
            Triple(1.0985f, 1.0f, 0.3558f)
        } else {
            Triple(0.9504f, 1.0f, 1.0888f)
        }
    }

    private fun chromaticAdaptation(illuminant: Int): FloatArray {
        return if (illuminant == 17) {
            floatArrayOf(
                0.8924f, -0.0157f, 0.0529f,
                -0.1111f, 1.0505f, -0.0151f,
                0.0522f, -0.0077f, 2.2396f
            )
        } else {
            floatArrayOf(
                1.0478f, 0.0229f, -0.0501f,
                0.0295f, 0.9905f, -0.0170f,
                -0.0092f, 0.0150f, 0.7521f
            )
        }
    }

    private fun illuminantToTemp(illuminant: Int): Float {
        return when (illuminant) {
            1 -> 5500f
            2 -> 4000f
            3 -> 3200f
            4 -> 3400f
            9 -> 6500f
            10 -> 7500f
            11 -> 8000f
            12 -> 6500f
            13 -> 5000f
            14 -> 4200f
            15 -> 3500f
            17 -> 2856f
            18 -> 4874f
            19 -> 6774f
            20 -> 5500f
            21 -> 6504f
            22 -> 7505f
            23 -> 5000f
            24 -> 3200f
            else -> 5000f
        }
    }

    private fun invertMatrix3x3(matrix: FloatArray): FloatArray? {
        if (matrix.size != 9) return null
        val det =
            matrix[0] * (matrix[4] * matrix[8] - matrix[5] * matrix[7]) -
            matrix[1] * (matrix[3] * matrix[8] - matrix[5] * matrix[6]) +
            matrix[2] * (matrix[3] * matrix[7] - matrix[4] * matrix[6])
        if (abs(det) < 1e-8f) return null
        val invDet = 1f / det
        return floatArrayOf(
            (matrix[4] * matrix[8] - matrix[5] * matrix[7]) * invDet,
            (matrix[2] * matrix[7] - matrix[1] * matrix[8]) * invDet,
            (matrix[1] * matrix[5] - matrix[2] * matrix[4]) * invDet,
            (matrix[5] * matrix[6] - matrix[3] * matrix[8]) * invDet,
            (matrix[0] * matrix[8] - matrix[2] * matrix[6]) * invDet,
            (matrix[2] * matrix[3] - matrix[0] * matrix[5]) * invDet,
            (matrix[3] * matrix[7] - matrix[4] * matrix[6]) * invDet,
            (matrix[1] * matrix[6] - matrix[0] * matrix[7]) * invDet,
            (matrix[0] * matrix[4] - matrix[1] * matrix[3]) * invDet
        )
    }

    private fun multiplyMatrix3x3(left: FloatArray, right: FloatArray): FloatArray {
        val result = FloatArray(9)
        for (row in 0 until 3) {
            for (col in 0 until 3) {
                result[row * 3 + col] =
                    left[row * 3] * right[col] +
                    left[row * 3 + 1] * right[3 + col] +
                    left[row * 3 + 2] * right[6 + col]
            }
        }
        return result
    }

    private fun computeXyzD50ToGamut(colorSpace: ColorSpace): FloatArray? {
        val primaries = colorSpace.primaries
        val whitePoint = colorSpace.whitePoint
        if (primaries.size != 6 || whitePoint.size != 2) return null

        val xr = primaries[0]
        val yr = primaries[1]
        val xg = primaries[2]
        val yg = primaries[3]
        val xb = primaries[4]
        val yb = primaries[5]
        val xw = whitePoint[0]
        val yw = whitePoint[1]

        val mS = floatArrayOf(
            xr / yr, xg / yg, xb / yb,
            1f, 1f, 1f,
            (1 - xr - yr) / yr, (1 - xg - yg) / yg, (1 - xb - yb) / yb
        )
        val invS = invertMatrix3x3(mS) ?: return null
        val xWhite = xw / yw
        val yWhite = 1f
        val zWhite = (1 - xw - yw) / yw
        val sR = invS[0] * xWhite + invS[1] * yWhite + invS[2] * zWhite
        val sG = invS[3] * xWhite + invS[4] * yWhite + invS[5] * zWhite
        val sB = invS[6] * xWhite + invS[7] * yWhite + invS[8] * zWhite
        val gamutToXyzNative = floatArrayOf(
            (xr / yr) * sR, (xg / yg) * sG, (xb / yb) * sB,
            sR, sG, sB,
            ((1 - xr - yr) / yr) * sR,
            ((1 - xg - yg) / yg) * sG,
            ((1 - xb - yb) / yb) * sB
        )

        val isD50WhitePoint = abs(xw - 0.3457f) < 0.002f && abs(yw - 0.3585f) < 0.002f
        val gamutToXyzD50 = if (isD50WhitePoint) {
            gamutToXyzNative
        } else {
            val bradfordD65ToD50 = floatArrayOf(
                1.0478112f, 0.0228866f, -0.0501270f,
                0.0295424f, 0.9904844f, -0.0170491f,
                -0.0092345f, 0.0150436f, 0.7521316f
            )
            multiplyMatrix3x3(bradfordD65ToD50, gamutToXyzNative)
        }

        return invertMatrix3x3(gamutToXyzD50)
    }
}
