package com.hinnka.mycamera.raw

import android.content.Context
import android.opengl.GLES30
import com.hinnka.mycamera.lut.FotufilmForwardPreviewGl
import com.hinnka.mycamera.lut.VideoRenderTiming
import com.hinnka.mycamera.lut.cpu
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Develops demosaicked RAW on the preview GL context. Only the static assets load off-thread. */
internal class RawForwardPreviewEngineGl(
    context: Context,
    private val timing: VideoRenderTiming? = null,
    private val onResultAvailable: () -> Unit,
) {
    class PreparedFrame internal constructor(
        val textureId: Int,
        val profileToLinearSrgb: FloatArray,
        val rendererBaselineExposureEv: Float,
        internal val adjustments: RawEnginePreviewAdjustments,
        internal val toneInput: RawEngineTonePass.Input,
        private val baseExposureCompensationEv: Float,
        private val engineDefaultExposureEv: Float,
        private val sourceBaselineExposureEv: Float,
        private val dcpBaselineOffsetEv: Float,
        private val supportOverrange: Boolean,
        private val useProfileExposureRamp: Boolean,
    ) {
        internal fun resolveProfileExposure(autoExposureLongEv: Float?): RawProfileExposureGl.Uniforms {
            if (autoExposureLongEv == null || !autoExposureLongEv.isFinite()) return toneInput.profileExposure
            val preExposureEv = RawProfileExposureGl.resolvePreExposureEv(
                engineDefaultEv = engineDefaultExposureEv,
                autoExposureLongEv = autoExposureLongEv,
            )
            return RawProfileExposureGl.compute(
                profileExposureCompensation = baseExposureCompensationEv + preExposureEv,
                dngBaselineExposure = sourceBaselineExposureEv,
                dcpBaselineExposureOffset = dcpBaselineOffsetEv,
                supportOverrange = supportOverrange,
                useRamp = useProfileExposureRamp,
            )
        }
    }

    private class Selection(val settings: RawEnginePreviewSettings) {
        @Volatile var assets: RawEnginePreviewAssets? = null
    }

    private data class PreparedCache(
        val assets: RawEnginePreviewAssets,
        val metadata: RawMetadata,
        val cameraTextureId: Int,
        val frame: PreparedFrame,
    )

    data class FrameColor internal constructor(
        val cameraToProfile: FloatArray,
        val cameraWhite: FloatArray,
        val profileToEngine: FloatArray,
        val hncsCameraDomain: HncsCameraDomainContract?,
        val rendererBaselineExposureEv: Float,
        val adjustments: RawEnginePreviewAdjustments,
        val resources: RawEngineColorResources,
        val baseExposureCompensationEv: Float,
        val engineDefaultExposureEv: Float,
        val sourceBaselineExposureEv: Float,
        val dcpBaselineOffsetEv: Float,
        val supportOverrange: Boolean,
        val useProfileExposureRamp: Boolean,
    )

    private val context = context.applicationContext
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var selection: Selection? = null
    private var loadJob: Job? = null
    private var closed = false
    private var gl = Gl(timing)
    private var colorAssets: RawEnginePreviewAssets? = null
    private var colorMetadata: RawMetadata? = null
    private var frameColor: FrameColor? = null
    private var preparedCache: PreparedCache? = null
    private var lastFailure: String? = null

    val isReady: Boolean
        get() = selection?.assets != null

    @Synchronized
    fun setSettings(settings: RawEnginePreviewSettings?) {
        if (closed || selection?.settings == settings) return
        loadJob?.cancel()
        val next = settings?.let(::Selection)
        selection = next
        loadJob = next?.let { pending ->
            worker.launch {
                try {
                    val assets = RawEnginePreviewAssets(context, pending.settings)
                    assets.prewarmForward()
                    pending.assets = assets
                    if (selection === pending) onResultAvailable()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (selection === pending) PLog.e(TAG, "Unable to load RAW preview engine", failure)
                }
            }
        }
    }

    /** Returns linear ProPhoto after forward color calibration, with RAW exposure coverage in alpha. */
    fun prepare(
        cameraTextureId: Int,
        width: Int,
        height: Int,
        metadata: RawMetadata,
    ): PreparedFrame? {
        val assets = selection?.assets ?: return null
        preparedCache?.let { cached ->
            if (cached.assets === assets && cached.metadata === metadata && cached.cameraTextureId == cameraTextureId &&
                cached.frame.toneInput.width == width && cached.frame.toneInput.height == height
            ) return cached.frame
        }
        return timing.cpu("raw.develop.prepare") {
            val color = try {
                timing.cpu("raw.develop.profileMetadata") { frameColor(assets, metadata) }
            } catch (failure: RuntimeException) {
                reportFailure(failure)
                return@cpu null
            }
            prepare(cameraTextureId, width, height, color)?.also {
                preparedCache = PreparedCache(assets, metadata, cameraTextureId, it)
            }
        }
    }

    /** Resolve an exact sensor frame and preset before sending a thumbnail to its GL worker. */
    suspend fun resolve(settings: RawEnginePreviewSettings, metadata: RawMetadata): FrameColor =
        withContext(Dispatchers.Default) {
            resolveFrameColor(RawEnginePreviewAssets(context, settings), metadata)
        }

    fun prepare(cameraTextureId: Int, width: Int, height: Int, color: FrameColor): PreparedFrame? {
        preparedCache = null
        return try {
            val resources = color.resources
            val dcp = resources.dcpRenderPlan
            val hncs = color.hncsCameraDomain
            timing.cpu("raw.develop.targets") {
                gl.profile.ensure(width, height)
                gl.tone.ensure(width, height)
                gl.enterEngine(resources.colorEngine, resources.toneMappingParameters.monochromeMode)
            }
            bindDrawState()
            val isMonochrome = resources.toneMappingParameters.monochromeMode
            val profileInput = RawLinearRcdPass.Input(
                textureId = cameraTextureId,
                targetFramebufferId = gl.profile.framebuffer,
                targetTextureId = gl.profile.texture,
                width = width,
                height = height,
                colorCorrectionMatrix = hncs?.cameraToWorkingMatrix ?: color.cameraToProfile,
                cameraWhite = color.cameraWhite,
                exposureGain = 1f,
                hncsCameraDomainGain = hncs?.normalizedGain,
                hncsInputEv = hncs?.inputEv ?: 1f,
                hncsHighlightTruncation = hncs?.hrTrunc ?: 1f,
                hncsHighlightMaximum = hncs?.hrMax ?: 1f,
                clampProfileRgb = !isMonochrome && resources.colorEngine == RawRenderingEngine.Standard,
                hueSatMapSupportsOverrange = dcp?.supportsOverrange == true,
                preserveRawExposureCoverage = true,
                bindHueSatMap = { program ->
                    bindLinearHueSatMap(program, dcp?.hueSatMap?.takeUnless { resources.applyDcpHueSatMap })
                },
                label = "RawPreviewCameraToProfile",
            )
            val profile = gl.pass("raw.develop.cameraToProfile") {
                gl.linear.render(profileInput)
            } ?: return null
            PreparedFrame(
                textureId = profile.textureId,
                profileToLinearSrgb = PROFILE_TO_LINEAR_SRGB,
                rendererBaselineExposureEv = color.rendererBaselineExposureEv,
                adjustments = color.adjustments,
                toneInput = RawEngineTonePass.Input(
                    textureId = profile.textureId,
                    targetFramebufferId = gl.tone.framebuffer,
                    targetTextureId = gl.tone.texture,
                    colorEngine = resources.colorEngine,
                    profileToEngineTransform = color.profileToEngine,
                    outputTransform = resources.outputTransform,
                    globalOriginX = 0,
                    globalOriginY = 0,
                    fullImageWidth = width,
                    fullImageHeight = height,
                    width = width,
                    height = height,
                    toneMappingParameters = resources.toneMappingParameters,
                    profileExposure = resources.profileExposure,
                    dcpRenderPlan = dcp,
                    applyDcpHueSatMap = resources.applyDcpHueSatMap,
                    spectralFilmLut = resources.spectralFilmLut,
                    hncsRenderPlan = resources.hncsRenderPlan,
                    lumixRenderPlan = resources.lumixRenderPlan,
                    canonRenderPlan = resources.canonRenderPlan,
                    leicaRenderPlan = resources.leicaRenderPlan,
                    fotufilm = resources.fotufilm,
                    monochromeCamToSrgb = resources.monochromeCamToSrgb,
                    bindProfileGainTable = gl::disableProfileGainTable,
                ),
                baseExposureCompensationEv = color.baseExposureCompensationEv,
                engineDefaultExposureEv = color.engineDefaultExposureEv,
                sourceBaselineExposureEv = color.sourceBaselineExposureEv,
                dcpBaselineOffsetEv = color.dcpBaselineOffsetEv,
                supportOverrange = color.supportOverrange,
                useProfileExposureRamp = color.useProfileExposureRamp,
            )
        } catch (failure: RuntimeException) {
            reportFailure(failure)
            null
        }
    }

    /** [workingTextureId] is the prepared ProPhoto frame after optional dynamic-range mapping. */
    fun render(
        prepared: PreparedFrame,
        workingTextureId: Int = prepared.textureId,
        autoExposureLongEv: Float? = null,
    ): Int = timing.cpu("raw.develop.render") {
        try {
            bindDrawState()
            var input = prepared.toneInput.copy(
                textureId = workingTextureId,
                profileExposure = prepared.resolveProfileExposure(autoExposureLongEv),
            )
            val isMonochrome = input.toneMappingParameters.monochromeMode
            val isHncs = !isMonochrome && input.colorEngine.isHncs
            val isFotufilm = !isMonochrome && input.colorEngine.isFotufilm
            if (!isMonochrome && input.colorEngine == RawRenderingEngine.DarktableFilmic) {
                val reconstructed = gl.pass("raw.develop.filmicHighlights") {
                    gl.reconstructFilmicHighlights(input)
                } ?: return@cpu 0
                input = input.copy(
                    textureId = reconstructed.textureId,
                    profileExposure = RawProfileExposureGl.Uniforms.NEUTRAL,
                    profileToEngineTransform = IDENTITY,
                )
            }
            val output = gl.pass("raw.develop.tone") {
                if (isFotufilm) {
                    gl.fotufilmPreview.render(input)
                } else {
                    gl.engine.render(input)
                }
            } ?: return@cpu 0
            val linearOutput = if (isHncs) {
                gl.postTone.ensure(output.width, output.height)
                val outputInput = HncsOutputLinearPass.Input(
                    textureId = output.textureId,
                    targetFramebufferId = gl.postTone.framebuffer,
                    targetTextureId = gl.postTone.texture,
                    outputTransform = input.outputTransform,
                    width = output.width,
                    height = output.height,
                )
                gl.pass("raw.develop.hncsOutput") { gl.hncs.render(outputInput) }?.textureId ?: return@cpu 0
            } else {
                output.textureId
            }
            val adjustments = prepared.adjustments
            val texture = if (adjustments.isActive) {
                // HNCS already consumed the engine texture while converting to linear sRGB.
                val target = if (isHncs) gl.tone else gl.postTone
                target.ensure(output.width, output.height)
                val adjustmentInput = RawAdjustmentPass.Input(
                    textureId = linearOutput,
                    targetFramebufferId = target.framebuffer,
                    targetTextureId = target.texture,
                    width = output.width,
                    height = output.height,
                    highlights = adjustments.highlights,
                    shadows = adjustments.shadows,
                    blacks = adjustments.blacks,
                    whites = adjustments.whites,
                )
                gl.pass("raw.develop.adjustments") {
                    gl.adjustment.render(adjustmentInput)
                }?.textureId ?: return@cpu 0
            } else {
                if (!isHncs) gl.postTone.release()
                linearOutput
            }
            lastFailure = null
            texture
        } catch (failure: RuntimeException) {
            reportFailure(failure)
            0
        }
    }

    private fun frameColor(assets: RawEnginePreviewAssets, metadata: RawMetadata): FrameColor {
        val previous = colorMetadata
        if (colorAssets === assets && previous != null &&
            previous.cameraCalibration == metadata.cameraCalibration &&
            previous.colorCorrectionMatrix.contentEquals(metadata.colorCorrectionMatrix) &&
            previous.whiteBalanceGains.contentEquals(metadata.whiteBalanceGains) &&
            previous.cameraWhite.contentEquals(metadata.cameraWhite) &&
            previous.whitePointXy.contentEquals(metadata.whitePointXy) &&
            (!assets.engine.isLumix || previous.iso == metadata.iso) &&
            previous.baselineExposure == metadata.baselineExposure
        ) frameColor?.let { return it }
        return resolveFrameColor(assets, metadata).also {
            colorAssets = assets
            colorMetadata = metadata
            frameColor = it
        }
    }

    private fun resolveFrameColor(assets: RawEnginePreviewAssets, metadata: RawMetadata): FrameColor {
        val engine = assets.engine
        val tone = assets.tone
        if (tone.monochromeMode) {
            val cameraWhite = metadata.cameraWhite
                .takeIf { white -> white.size == 3 && white.all(Float::isFinite) }
                ?.let { white -> FloatArray(3) { white[it].coerceIn(0.001f, 1f) } } ?: CAMERA_WHITE
            val cameraToWb = MonochromeOpticalFilter.buildWhiteBalanceMatrix(cameraWhite)
            val monochromeCamToSrgb = MonochromeOpticalFilter.buildWhiteBalancedCameraToSrgbMatrix(
                cameraToProPhoto = metadata.colorCorrectionMatrix,
                cameraWhite = cameraWhite,
            )
            val sourceBaselineExposure = DngBaselineExposure.sanitize(metadata.baselineExposure)
            val profileExposure = RawProfileExposureGl.compute(
                profileExposureCompensation = assets.settings.exposureEv,
                dngBaselineExposure = sourceBaselineExposure,
                dcpBaselineExposureOffset = 0f,
                supportOverrange = false,
                useRamp = false,
            )
            val resources = assets.colorResources(
                profile = null,
                profileExposure = profileExposure,
                engineWhite = null,
                iso = metadata.iso,
                applyDcpHueSatMap = false,
            ).copy(monochromeCamToSrgb = monochromeCamToSrgb)
            return FrameColor(
                cameraToProfile = cameraToWb,
                cameraWhite = cameraWhite,
                profileToEngine = IDENTITY,
                hncsCameraDomain = null,
                rendererBaselineExposureEv = sourceBaselineExposure,
                adjustments = assets.settings.adjustments,
                resources = resources,
                baseExposureCompensationEv = assets.settings.exposureEv,
                engineDefaultExposureEv = 0f,
                sourceBaselineExposureEv = sourceBaselineExposure,
                dcpBaselineOffsetEv = 0f,
                supportOverrange = false,
                useProfileExposureRamp = false,
            )
        }
        val dcp = assets.dcp?.let { DcpProfileParser.resolveRenderPlan(it, metadata, ColorSpace.ProPhoto) }
        val profile = if (engine == RawRenderingEngine.Standard) dcp else null
        val target = assets.target?.calibration
        val direct = target != null && (!tone.colorMatchingEnabled(engine) || metadata.cameraCalibration == null)
        val engineWhite = if (direct) requireNotNull(target).directCameraWhiteXy(context, metadata) else metadata.whitePointXy
        val targetTransform = target?.colorTransform(context, requireNotNull(engineWhite) {
            "Equivalent camera rendering requires the sensor white point"
        })
        val cameraToProfile = when {
            direct -> requireNotNull(targetTransform).sensorToProPhoto(EquivalentCameraCalibration.whiteBalanceTransform(metadata))
            target != null -> EquivalentCameraCalibration.sourceToProPhoto(metadata)
            else -> profile?.colorCorrectionMatrix ?: metadata.colorCorrectionMatrix
        }
        val cameraWhite = (profile?.cameraWhite ?: metadata.cameraWhite)
            .takeIf { white -> white.size == 3 && white.all(Float::isFinite) }
            ?.let { white -> FloatArray(3) { white[it].coerceIn(0.001f, 1f) } } ?: CAMERA_WHITE
        val profileToEngine = targetTransform?.proPhotoToWhiteBalancedCamera
            ?: RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, engine.workingColorSpace)
        val sourceBaselineExposure = DngBaselineExposure.sanitize(metadata.baselineExposure)
        val dcpBaselineOffset = profile?.baselineExposureOffset?.takeIf(Float::isFinite) ?: 0f
        val baseExposureCompensation = assets.settings.exposureEv + tone.engineExposureCompensationEv(engine)
        val exposureCompensation = baseExposureCompensation + engine.defaultExposureCompensationEv
        val supportOverrange = profile?.supportsOverrange == true
        val useProfileExposureRamp = engine == RawRenderingEngine.Standard
        val profileExposure = RawProfileExposureGl.compute(
            profileExposureCompensation = exposureCompensation,
            dngBaselineExposure = sourceBaselineExposure,
            dcpBaselineExposureOffset = dcpBaselineOffset,
            supportOverrange = supportOverrange,
            useRamp = useProfileExposureRamp,
        )
        val hncsDomain = if (engine.isHncs) HncsCameraDomain.resolve(
            compositeCameraToWorkingMatrix = cameraToProfile,
            cameraGains = HncsCameraDomain.fromWhiteBalanceGains(metadata.whiteBalanceGains),
            baselineExposureEv = 0f,
        ) else null
        val resources = assets.colorResources(
            profile, profileExposure, engineWhite, metadata.iso,
            applyDcpHueSatMap = tone.adaptiveExposureMode != RawAdaptiveExposureMode.OFF,
        )
        return FrameColor(
            cameraToProfile, cameraWhite, profileToEngine, hncsDomain,
            sourceBaselineExposure + dcpBaselineOffset, assets.settings.adjustments, resources,
            baseExposureCompensationEv = baseExposureCompensation,
            engineDefaultExposureEv = engine.defaultExposureCompensationEv,
            sourceBaselineExposureEv = sourceBaselineExposure,
            dcpBaselineOffsetEv = dcpBaselineOffset,
            supportOverrange = supportOverrange,
            useProfileExposureRamp = useProfileExposureRamp,
        )
    }

    private fun bindLinearHueSatMap(program: Int, map: DcpHueSatMap?) {
        val active = map?.takeIf { it.isValid }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        val texture = active?.let(gl.dcp::ensureHueSatTexture) ?: gl.dcp.ensureDummyTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLinearDcpHueSatMap"), 3)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLinearDcpHueSatEnabled"), if (active == null) 0 else 1)
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uLinearDcpHueSatEncoding"),
            active?.encoding ?: DcpHueSatMap.ENCODING_LINEAR,
        )
        GLES30.glUniform3i(
            GLES30.glGetUniformLocation(program, "uLinearDcpHueSatDivisions"),
            active?.hueDivisions ?: 1, active?.satDivisions ?: 1, active?.valueDivisions ?: 1,
        )
    }

    private fun bindDrawState() {
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun reportFailure(failure: RuntimeException) {
        val message = failure.message ?: failure.javaClass.name
        if (lastFailure != message) PLog.e(TAG, "Unable to develop RAW preview", failure)
        lastFailure = message
    }

    fun resetAfterContextLoss() {
        gl = Gl(timing)
        preparedCache = null
    }

    fun release() {
        gl.release()
        preparedCache = null
        colorAssets = null
        colorMetadata = null
        frameColor = null
        releaseAfterGlThreadExit()
    }

    @Synchronized
    fun releaseAfterGlThreadExit() {
        if (closed) return
        closed = true
        selection = null
        worker.cancel()
    }

    private class Gl(private val timing: VideoRenderTiming?) {
        private val quad = RawFullscreenQuad(timing)
        val dcp = DcpTextureResources()
        private val curves = RawCurveTextureResources()
        val linear = RawLinearRcdPass(quad)
        var engine = RawEngineTonePass(quad, dcp, curves)
            private set
        val fotufilmPreview = FotufilmForwardPreviewGl(quad)
        val hncs = HncsOutputLinearPass(quad)
        val adjustment = RawAdjustmentPass(quad, logDiagnostics = false)
        private val filmic = DarktableFilmicHighlightReconstructionAlgorithm(quad)
        val profile = Target("RAW preview ProPhoto")
        val tone = Target("RAW preview engine")
        val postTone = Target("RAW preview post-tone output")
        private var neutralGain = 0
        private var activeEngine: RawRenderingEngine? = null
        private var activeMonochrome = false

        inline fun <T> pass(stage: String, block: () -> T): T {
            if (timing?.isGpuTimingActive != true) return block()
            val previousStage = quad.timingStage
            quad.timingStage = stage
            try {
                return timing.cpu(stage, block)
            } finally {
                quad.timingStage = previousStage
            }
        }

        fun enterEngine(next: RawRenderingEngine, monochrome: Boolean = false) {
            val previous = activeEngine
            if (previous == next && activeMonochrome == monochrome) return
            if (previous != null) {
                if (!activeMonochrome && previous == RawRenderingEngine.DarktableFilmic) filmic.release()
                if (!activeMonochrome && previous == RawRenderingEngine.Fotufilm) fotufilmPreview.release()
                engine.release()
                curves.release()
                dcp.release()
                engine = RawEngineTonePass(quad, dcp, curves)
            }
            activeEngine = next
            activeMonochrome = monochrome
        }

        fun disableProfileGainTable(program: Int) {
            val sampler = GLES30.glGetUniformLocation(program, "uProfileGainTableMap")
            if (sampler < 0) return
            GLES30.glActiveTexture(GLES30.GL_TEXTURE7)
            if (neutralGain == 0) {
                neutralGain = MgcGlesSurfaces.texture(GLES30.GL_RGBA16F, 1, 1, "Disabled RAW gain table")
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, neutralGain)
            GLES30.glUniform1i(sampler, 7)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uProfileGainEnabled"), 0)
        }

        fun reconstructFilmicHighlights(input: RawEngineTonePass.Input) = filmic.execute(
            DarktableFilmicHighlightReconstructionAlgorithm.Input(
                sourceTextureId = input.textureId,
                width = input.width,
                height = input.height,
                rawToneMappingParameters = input.toneMappingParameters,
                profileExposureEv = input.profileExposure.exposureEv,
                profileExposureLinearGain = input.profileExposure.linearGain,
                bindPreparedInput = { program ->
                    disableProfileGainTable(program)
                    GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uGlobalUvOrigin"), 0f, 0f)
                    GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uGlobalUvScale"), 1f, 1f)
                    GLES30.glUniform1f(
                        GLES30.glGetUniformLocation(program, "uProfileExposureLinearGain"),
                        input.profileExposure.linearGain,
                    )
                    GLES30.glUniformMatrix3fv(
                        GLES30.glGetUniformLocation(program, "uProfileToEngineTransform"),
                        1, false, RawToneMappingGl.transposeMatrix3x3(input.profileToEngineTransform), 0,
                    )
                },
            ),
        )

        fun release() {
            filmic.release()
            fotufilmPreview.release()
            hncs.release()
            adjustment.release()
            engine.release()
            linear.release()
            dcp.release()
            curves.release()
            profile.release()
            tone.release()
            postTone.release()
            MgcGlesSurfaces.deleteTextures(neutralGain)
            neutralGain = 0
        }
    }

    private class Target(private val label: String) {
        var texture = 0
            private set
        var framebuffer = 0
            private set
        private var width = 0
        private var height = 0

        fun ensure(width: Int, height: Int) {
            if (texture != 0 && this.width == width && this.height == height) return
            release()
            val color = MgcGlesSurfaces.texture(GLES30.GL_RGBA16F, width, height, label, GLES30.GL_LINEAR)
            try {
                framebuffer = MgcGlesSurfaces.framebuffer(label, color)
            } catch (failure: RuntimeException) {
                MgcGlesSurfaces.deleteTextures(color)
                throw failure
            }
            texture = color
            this.width = width
            this.height = height
        }

        fun release() {
            MgcGlesSurfaces.deleteFramebuffers(framebuffer)
            MgcGlesSurfaces.deleteTextures(texture)
            texture = 0
            framebuffer = 0
        }
    }

    private companion object {
        const val TAG = "RawForwardPreviewEngine"
        val IDENTITY = RawToneMappingGl.identityMatrix3x3()
        val CAMERA_WHITE = floatArrayOf(1f, 1f, 1f)
        val PROFILE_TO_LINEAR_SRGB = RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.SRGB)
    }
}
