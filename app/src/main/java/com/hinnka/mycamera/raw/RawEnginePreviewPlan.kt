package com.hinnka.mycamera.raw

import android.content.Context
import com.hinnka.mycamera.lut.RawEnginePreviewGl
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
import com.hinnka.mycamera.raw.fotufilm.FotufilmRuntime
import kotlin.math.abs

/** Latest physical-camera color state. Value equality suppresses unchanged frame metadata. */
data class RawEnginePreviewSource(
    val cameraId: String,
    val calibration: RawCameraCalibration,
    val whiteBalanceGains: List<Float>,
    /** WB-camera -> linear sRGB; authoritative only in Camera2 TRANSFORM_MATRIX mode. */
    val camera2Transform: List<Float>?,
    val iso: Int,
)

/** How far to undo the ISP before entering the selected engine's actual input domain. */
enum class RawPreviewRestoration {
    SceneLinearSrgb,
    SourceCameraRgb,
    SourceWhiteBalancedCameraRgb,
}

data class RawEnginePreviewSettings(
    val engine: RawRenderingEngine,
    val dcp: DcpInfo?,
    val calibrationDcp: DcpInfo? = null,
    val exposureEv: Float,
    val tone: RawToneMappingParameters,
    val hncsFilmCurve: HncsFilmCurveMode,
    val filmStock: String,
    val filmPrint: String,
    val filmTuning: SpectralFilmTuning,
    val fotufilmDocument: FotufilmDocument? = null,
    val adjustments: RawEnginePreviewAdjustments = RawEnginePreviewAdjustments.NEUTRAL,
    val isLinearRawCapture: Boolean = false,
)

data class RawEnginePreviewAdjustments(
    val highlights: Float,
    val shadows: Float,
    val blacks: Float,
    val whites: Float,
) {
    internal val isActive: Boolean
        get() = abs(highlights) >= 0.001f || abs(shadows) >= 0.001f || abs(blacks) >= 0.001f || abs(whites) >= 0.001f

    companion object {
        val NEUTRAL = RawEnginePreviewAdjustments(0f, 0f, 0f, 0f)
    }
}

/** Immutable CPU solution. Matrices are row-major; the owning GL context uploads them. */
class RawEnginePreviewPlan internal constructor(
    val engine: RawRenderingEngine,
    val restoration: RawPreviewRestoration,
    internal val restoreTransform: FloatArray,
    internal val inputTransform: FloatArray,
    internal val cameraClip: FloatArray?,
    internal val resources: RawEngineColorResources,
) {
    companion object {
        /**
         * Builds the monochrome YUV preview plan synchronously without I/O or camera frame metadata.
         * Keeping monochrome plan creation synchronous avoids a null-plan gap (which would expose
         * unprocessed color frames) on YUV session start, Auto RAW->YUV fallback, or filter/curve switches.
         */
        fun monochrome(settings: RawEnginePreviewSettings): RawEnginePreviewPlan {
            val tone = settings.tone.normalized()
            require(tone.monochromeMode) { "Expected monochrome preview settings" }
            val identity = RawToneMappingGl.identityMatrix3x3()
            val exposure = RawProfileExposureGl.compute(
                profileExposureCompensation = settings.exposureEv,
                dcpBaselineExposureOffset = 0f,
                supportOverrange = false,
                useRamp = false,
            )
            return RawEnginePreviewPlan(
                engine = RawRenderingEngine.Standard,
                restoration = RawPreviewRestoration.SceneLinearSrgb,
                restoreTransform = identity,
                inputTransform = identity,
                cameraClip = null,
                resources = RawEngineColorResources(
                    colorEngine = RawRenderingEngine.Standard,
                    toneMappingParameters = tone,
                    profileExposure = exposure,
                    outputTransform = identity,
                    dcpRenderPlan = null,
                    applyDcpHueSatMap = false,
                    spectralFilmLut = null,
                    hncsRenderPlan = null,
                    lumixRenderPlan = null,
                    canonRenderPlan = null,
                    leicaRenderPlan = null,
                    fotufilm = null,
                    monochromeCamToSrgb = identity,
                ),
            )
        }
    }
}

/** Static engine assets shared by the ISP and sensor preview paths. */
internal class RawEnginePreviewAssets(private val context: Context, val settings: RawEnginePreviewSettings) {
    val engine = settings.engine
    val tone = settings.tone.normalized()
    val isMonochrome = tone.monochromeMode
    val dcp: DcpProfile? = if (!isMonochrome && engine == RawRenderingEngine.Standard) {
        val selectedInfo = settings.dcp
        val selectedProfile = if (selectedInfo != null) {
            requireNotNull(DcpProfileParser.resolveProfile(context, selectedInfo)) {
                "Unable to load profile ${selectedInfo.id}"
            }
        } else {
            val fallbackId = DcpManager.resolveEffectiveProfileId(null, tone)
            DcpProfileParser.resolveBuiltInProfile(context, fallbackId)
        }
        val calibrationProfile = settings.calibrationDcp?.let { calibrationInfo ->
            DcpProfileParser.resolveProfile(context, calibrationInfo)
        }
        DcpProfileParser.composeCalibrationAndProfile(calibrationProfile, selectedProfile)
    } else {
        null
    }
    private val spectral = if (!isMonochrome && engine == RawRenderingEngine.Spektrafilm) requireNotNull(
        SpectralFilmProfile.loadCombinedLut(context, settings.filmStock, settings.filmPrint, settings.filmTuning),
    ) { "Unable to load Spektrafilm preview stages" } else null
    private val fotufilm = if (!isMonochrome && engine.isFotufilm) {
        val document = requireNotNull(settings.fotufilmDocument) { "Fotufilm preview needs a document" }
        val appContext = context.applicationContext
        FotufilmRenderRequest(
            context = appContext,
            document = document,
            flatPreviewFrame = FotufilmRuntime.buildFlatPreviewFrame(
                context = appContext,
                document = document,
                width = RawEnginePreviewGl.ATLAS_WIDTH,
                height = RawEnginePreviewGl.ATLAS_HEIGHT,
            ),
        )
    } else null
    private val hncsManager = if (!isMonochrome && engine.isHncs) HncsProfileManager(context) else null
    private val canon = if (!isMonochrome && engine.isCanon) CanonProfile.createRenderPlan(context, tone.canonPictureStyle) else null
    private val leica = if (!isMonochrome && engine.isLeica) LeicaProfile.createRenderPlan(context) else null
    val target = if (isMonochrome) {
        null
    } else when (engine) {
        RawRenderingEngine.Hncs -> EquivalentCameraTarget.HasselbladX2DII100C
        RawRenderingEngine.Lumix -> EquivalentCameraTarget.LumixS9
        RawRenderingEngine.Canon -> EquivalentCameraTarget.CanonEOSR5
        RawRenderingEngine.Leica -> EquivalentCameraTarget.LeicaM9
        else -> null
    }
    private val outputTransform = if (isMonochrome) {
        RawToneMappingGl.identityMatrix3x3()
    } else {
        RawToneMappingGl.computeWorkingToOutputTransform(engine.workingColorSpace, ColorSpace.SRGB)
    }

    /** Populate the engine asset caches before the first exact-frame color calculation. */
    fun prewarmForward() {
        if (isMonochrome) return
        target?.calibration?.prewarm(context)
        hncsManager?.prewarm(settings.hncsFilmCurve)
        dcp?.hncsCalibrationSource?.prewarm()
        if (engine.isLumix) LumixProfile.createRenderPlan(context, tone.lumixPhotoStyle, null)
    }

    fun colorResources(
        profile: DcpRenderPlan?,
        profileExposure: RawProfileExposureGl.Uniforms,
        engineWhite: FloatArray?,
        iso: Int,
        applyDcpHueSatMap: Boolean,
    ): RawEngineColorResources {
        if (isMonochrome) {
            return RawEngineColorResources(
                colorEngine = RawRenderingEngine.Standard,
                toneMappingParameters = tone,
                profileExposure = profileExposure,
                outputTransform = outputTransform,
                dcpRenderPlan = null,
                applyDcpHueSatMap = false,
                spectralFilmLut = null,
                hncsRenderPlan = null,
                lumixRenderPlan = null,
                canonRenderPlan = null,
                leicaRenderPlan = null,
                fotufilm = null,
            )
        }
        val cct = engineWhite?.let(DngSdkColorSpec::colorTemperatureForXy)
        val hncs = hncsManager?.let {
            requireNotNull(it.resolveLutRenderPlan(cct, settings.hncsFilmCurve)) { "Unable to resolve HNCS preview at CCT=$cct" }
        }
        val lumix = if (engine.isLumix) LumixProfile.createRenderPlan(
            context, tone.lumixPhotoStyle, cct, iso = iso,
        ) else null
        return RawEngineColorResources(
            colorEngine = engine, toneMappingParameters = tone, profileExposure = profileExposure,
            outputTransform = outputTransform,
            dcpRenderPlan = profile, applyDcpHueSatMap = applyDcpHueSatMap, spectralFilmLut = spectral,
            hncsRenderPlan = hncs, lumixRenderPlan = lumix, canonRenderPlan = canon, leicaRenderPlan = leica,
            fotufilm = fotufilm,
        )
    }
}

/** Assets are loaded once per selection; frame-dependent matrices/tables resolve off the GL thread. */
class RawEnginePreviewResolver(private val context: Context, val settings: RawEnginePreviewSettings) {
    private val assets = RawEnginePreviewAssets(context, settings)
    private val engine = assets.engine
    private val tone = assets.tone
    private val dcp = assets.dcp
    private val target = assets.target
    val needsCameraMetadata: Boolean = (dcp?.hasCameraCalibration == true) || target != null

    fun resolve(source: RawEnginePreviewSource?): RawEnginePreviewPlan? {
        if (tone.monochromeMode) {
            return RawEnginePreviewPlan.monochrome(settings)
        }
        if (needsCameraMetadata && source == null) return null
        val camera = source?.takeIf { needsCameraMetadata }?.let(::resolveCamera)
        var restoration = RawPreviewRestoration.SceneLinearSrgb
        var restore = RawToneMappingGl.identityMatrix3x3()
        var input = RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.SRGB, engine.workingColorSpace)
        var clip: FloatArray? = null
        var profile: DcpRenderPlan? = null
        var engineWhite = camera?.metadata?.whitePointXy

        if (dcp != null && dcp.hasCameraCalibration) {
            val resolvedCamera = requireNotNull(camera)
            restoration = RawPreviewRestoration.SourceCameraRgb
            restore = resolvedCamera.srgbToCamera
            profile = requireNotNull(DcpProfileParser.resolveRenderPlan(dcp, resolvedCamera.metadata, ColorSpace.ProPhoto))
            input = profile.colorCorrectionMatrix
            clip = profile.cameraWhite
        } else if (dcp != null) {
            profile = DcpRenderPlan(
                profileName = dcp.profileName,
                workingColorSpace = ColorSpace.ProPhoto,
                baselineExposureOffset = dcp.baselineExposureOffset,
                defaultBlackRender = dcp.defaultBlackRender,
                supportsOverrange = dcp.supportsOverrange,
                colorCorrectionMatrix = input,
                hueSatMap = dcp.hueSatDeltas1?.takeIf { it.isValid },
                lookTable = dcp.lookTable?.takeIf { it.isValid },
                toneCurveLut = dcp.toneCurveLut,
                rgbTable = dcp.rgbTable?.takeIf { it.isValid },
                rgbToneCurves = dcp.rgbToneCurvesLut?.takeIf { it.isValid },
                convertToGrayscale = dcp.convertToGrayscale,
                profileGainTableMap = dcp.profileGainTableMap?.takeIf { it.isValid },
            )
        } else if (target != null) {
            val resolvedCamera = requireNotNull(camera)
            val metadata = resolvedCamera.metadata
            if (tone.colorMatchingEnabled(engine)) {
                restoration = RawPreviewRestoration.SourceCameraRgb
                restore = resolvedCamera.srgbToCamera
                // Match RAW's physical ColorMatrix path (FM only for FM-only sources),
                // then map colorimetric ProPhoto to the target's WB camera basis.
                input = DngSdkColorSpec.multiplyMatrix3x3(
                    target.calibration.colorTransform(context, requireNotNull(engineWhite)).proPhotoToWhiteBalancedCamera,
                    EquivalentCameraCalibration.sourceToProPhoto(metadata),
                )
            } else {
                restoration = RawPreviewRestoration.SourceWhiteBalancedCameraRgb
                restore = DngSdkColorSpec.multiplyMatrix3x3(
                    EquivalentCameraCalibration.whiteBalanceTransform(metadata), resolvedCamera.srgbToCamera,
                )
                input = RawToneMappingGl.identityMatrix3x3()
                engineWhite = target.calibration.directCameraWhiteXy(context, metadata)
            }
        }

        if (engine == RawRenderingEngine.Standard && profile == null) {
            profile = DcpRenderPlan(
                profileName = "Standard preview", workingColorSpace = ColorSpace.ProPhoto,
                baselineExposureOffset = 0f, defaultBlackRender = DcpDefaultBlackRender.None,
                colorCorrectionMatrix = input, hueSatMap = null, lookTable = null, toneCurveLut = null,
            )
        }
        val exposure = RawProfileExposureGl.compute(
            profileExposureCompensation = settings.exposureEv + engine.defaultExposureCompensationEv +
                tone.engineExposureCompensationEv(engine),
            // The ISP has already applied sensor exposure/post-RAW gain. Never apply them twice.
            dcpBaselineExposureOffset = profile?.baselineExposureOffset?.takeIf(Float::isFinite) ?: 0f,
            supportOverrange = profile?.supportsOverrange == true,
            useRamp = engine == RawRenderingEngine.Standard,
        )
        return RawEnginePreviewPlan(
            engine, restoration, restore, input, clip,
            assets.colorResources(profile, exposure, engineWhite, source?.iso ?: 100, applyDcpHueSatMap = true),
        )
    }

    private data class CameraSolution(val metadata: RawMetadata, val srgbToCamera: FloatArray)

    private fun resolveCamera(source: RawEnginePreviewSource): CameraSolution {
        val gains = source.whiteBalanceGains.toFloatArray()
        require(gains.size == 4 && gains.all { it.isFinite() && it > 0f }) { "Invalid preview white balance" }
        val sourceProfile = source.calibration.toDcpProfile()
        val seed = RawMetadata(
            width = 1, height = 1, cfaPattern = 0, blackLevel = FloatArray(4), whiteLevel = 1f,
            whiteBalanceGains = gains, colorCorrectionMatrix = RawToneMappingGl.identityMatrix3x3(),
            cameraCalibration = source.calibration, iso = source.iso,
        )
        val metadata = requireNotNull(DngSdkColorSpec.resolveSourceMetadata(sourceProfile, seed, ColorSpace.ProPhoto))
        val white = metadata.cameraWhite
        // Without a reported CCM, estimate the ISP from the physical ColorMatrix path that
        // the engine input also uses, so restore and input cancel. A selected ForwardMatrix
        // (e.g. an sRGB placeholder kept by DNG_DEFAULT) does not describe the ISP.
        val sourceToSrgb = source.camera2Transform?.toFloatArray()?.also { matrix ->
            require(matrix.size == 9 && matrix.all(Float::isFinite))
            // Reported CCM consumes WB RGB; the DNG matrix includes WB derived from
            // this frame's gains. Both inverse paths must recover the same sensor domain.
            for (row in 0..2) for (column in 0..2) matrix[row * 3 + column] /= white[column]
        } ?: EquivalentCameraCalibration.sourceToWorking(metadata, ColorSpace.SRGB)
        val inverse = requireNotNull(DngSdkColorSpec.invertMatrix3x3(sourceToSrgb)) {
            "Non-invertible preview CCM: camera=${source.cameraId}"
        }
        require(inverse.all(Float::isFinite))
        return CameraSolution(metadata, inverse)
    }
}
