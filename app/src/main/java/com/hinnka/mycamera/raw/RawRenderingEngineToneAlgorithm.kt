package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.util.Half
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

internal data class RawEngineToneShaderDefinition(
    val engineUniforms: String,
    val engineFunctions: String,
    val profileUniforms: String = RawEngineTonePass.PROFILE_EXPOSURE_COMBINED_UNIFORMS,
    val profileFunctions: String = "",
    val includeAdobeProfilePipeline: Boolean = false,
    val nativeHdrGainFunctions: String? = null,
)

/** Shared GLES lifecycle for one selectable rendering-engine shader. */
internal abstract class RawRenderingEngineToneAlgorithm(
    private val quad: RawFullscreenQuad,
    internal val shaderDefinition: RawEngineToneShaderDefinition,
) {
    private var program = 0
    private var hdrReferenceProgram = 0
    private var hdrBaseCurveProgram = 0
    private var hdrDroAlignmentProgram = 0
    private var hdrBaseCurveTextureId = 0
    private var hdrBaseCurveFramebufferId = 0
    private var hdrDroAlignmentTextureId = 0
    private var hdrDroAlignmentFramebufferId = 0
    private val uniformLocations = HashMap<Int, MutableMap<String, Int>>()

    /** Compile without drawing when capture-specific calibration is not available yet. */
    fun prewarm(): Boolean = ensureProgram() != 0

    private fun ensureProgram(): Int {
        if (program != 0) return program
        return quad.createProgram(
            RawEngineTonePass.fragmentShader(shaderDefinition),
            "rawEngineTone${javaClass.simpleName}",
        ).also { program = it }
    }

    private fun ensureHdrReferenceProgram(input: RawEngineTonePass.Input): Int {
        if (hdrReferenceProgram != 0) return hdrReferenceProgram
        return quad.createProgram(
            RawEngineTonePass.hdrReferenceFragmentShader(
                shaderDefinition = shaderDefinition,
                isHncs = input.colorEngine.isHncs,
            ),
            "rawHdrReference${javaClass.simpleName}",
        ).also { hdrReferenceProgram = it }
    }

    private fun ensureHdrBaseCurveProgram(input: RawEngineTonePass.Input): Int {
        if (hdrBaseCurveProgram != 0) return hdrBaseCurveProgram
        return quad.createProgram(
            RawEngineTonePass.hdrBaseCurveFragmentShader(
                shaderDefinition = shaderDefinition,
                isHncs = input.colorEngine.isHncs,
            ),
            "rawHdrBaseCurve${javaClass.simpleName}",
        ).also { hdrBaseCurveProgram = it }
    }

    private fun ensureHdrDroAlignmentProgram(): Int {
        if (hdrDroAlignmentProgram != 0) return hdrDroAlignmentProgram
        return quad.createProgram(
            RawEngineTonePass.hdrDroAlignmentFragmentShader(shaderDefinition),
            "rawHdrDroAlignment${javaClass.simpleName}",
        ).also { hdrDroAlignmentProgram = it }
    }

    fun render(input: RawEngineTonePass.Input): RawEngineTonePass.Output? =
        render(input, 0, 0, input.width, input.height)

    /**
     * Renders only the texel window ([windowX], [windowY], [windowWidth] × [windowHeight]) of
     * [input] into its target, whose texel (0, 0) receives the window's first texel. The shader is
     * pixel-local and the profile gain table reads the whole input's global coordinates, so each
     * window texel is exactly what a whole-input render writes there.
     */
    fun render(
        input: RawEngineTonePass.Input,
        windowX: Int,
        windowY: Int,
        windowWidth: Int,
        windowHeight: Int,
    ): RawEngineTonePass.Output? {
        require(
            windowX >= 0 && windowY >= 0 && windowWidth > 0 && windowHeight > 0 &&
                windowX + windowWidth <= input.width && windowY + windowHeight <= input.height,
        ) { "Window ($windowX, $windowY) ${windowWidth}x$windowHeight outside ${input.width}x${input.height}" }
        val activeProgram = ensureProgram()
        if (activeProgram == 0) return null

        GLES30.glUseProgram(activeProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, input.targetFramebufferId)
        GLES30.glViewport(0, 0, windowWidth, windowHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId)
        GLES30.glUniform1i(location(activeProgram, "uInputTexture"), 0)
        bindSharedPipelineResources(activeProgram, input)
        quad.bindTextureWindowMatrix(
            activeProgram, windowX, windowY, windowWidth, windowHeight, input.width, input.height,
        )
        // Resource binders may leave another texture unit active.
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId)
        quad.draw(activeProgram)
        RawGlesProgram.logErrors("${javaClass.simpleName}.render")
        return RawEngineTonePass.Output(input.targetTextureId, windowWidth, windowHeight)
    }

    fun renderHdrReference(
        input: RawEngineTonePass.Input,
        sceneExposureGain: Float?,
        coordinateInput: RawEngineTonePass.HdrCoordinateInput?,
        droMidtoneScale: Float? = null,
    ): RawEngineTonePass.Output? {
        val activeProgram = ensureHdrReferenceProgram(input)
        if (activeProgram == 0) return null
        val effectiveSceneGain = sceneExposureGain?.takeIf { it.isFinite() && it > 0f } ?: 0f
        val resolvedDroMidtoneScale = when {
            effectiveSceneGain <= 0f -> 1f
            droMidtoneScale != null && droMidtoneScale.isFinite() && droMidtoneScale > 0f -> droMidtoneScale
            else -> measureFullFrameDroMidtoneScale(input, effectiveSceneGain, coordinateInput)
        }
        val hasNativeHdrGain = shaderDefinition.nativeHdrGainFunctions != null
        val curveExtension = if (hasNativeHdrGain) {
            null
        } else {
            analyzeHdrBaseCurve(input) ?: return null
        }

        GLES30.glUseProgram(activeProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, input.targetFramebufferId)
        GLES30.glViewport(0, 0, input.width, input.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId)
        GLES30.glUniform1i(location(activeProgram, "uInputTexture"), 0)
        if (!hasNativeHdrGain) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + HDR_BASE_CURVE_TEXTURE_UNIT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdrBaseCurveTextureId)
            GLES30.glUniform1i(
                location(activeProgram, "uHdrBaseCurveTexture"),
                HDR_BASE_CURVE_TEXTURE_UNIT,
            )
        }
        bindSharedPipelineResources(
            activeProgram,
            input,
            includeSpatialEffects = hasNativeHdrGain,
        )
        bindHdrCoordinateInput(activeProgram, input, coordinateInput)
        GLES30.glUniform1f(location(activeProgram, "uHdrSceneExposureGain"), effectiveSceneGain)
        GLES30.glUniform1f(location(activeProgram, "uHdrDroMidtoneScale"), resolvedDroMidtoneScale)
        if (effectiveSceneGain > 0f) {
            PLog.d(
                TAG,
                "RAW HDR DRO alignment engine=${input.colorEngine} " +
                    "sceneGain=$effectiveSceneGain midtoneScale=$resolvedDroMidtoneScale",
            )
        }
        if (curveExtension != null) {
            GLES30.glUniform1f(
                location(activeProgram, "uHdrBaseCurveMaxInput"),
                curveExtension.maxInput,
            )
            GLES30.glUniformMatrix3fv(
                location(activeProgram, "uHdrEngineToLinearSrgb"),
                1,
                false,
                transpose3x3(input.outputTransform),
                0,
            )
            GLES30.glUniform1f(
                location(activeProgram, "uHdrCurveJoinInput"),
                curveExtension.joinInput,
            )
            GLES30.glUniform1f(
                location(activeProgram, "uHdrCurveJoinOutput"),
                curveExtension.joinOutput,
            )
            GLES30.glUniform1f(
                location(activeProgram, "uHdrCurveJoinSlope"),
                curveExtension.joinSlope,
            )
        }
        // Resource binders may leave another texture unit active; restore all pass inputs.
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId)
        GLES30.glUniform1i(location(activeProgram, "uInputTexture"), 0)
        if (!hasNativeHdrGain) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + HDR_BASE_CURVE_TEXTURE_UNIT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdrBaseCurveTextureId)
            GLES30.glUniform1i(
                location(activeProgram, "uHdrBaseCurveTexture"),
                HDR_BASE_CURVE_TEXTURE_UNIT,
            )
        }
        if (coordinateInput != null) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + HDR_COORDINATE_TEXTURE_UNIT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, coordinateInput.textureId)
            GLES30.glUniform1i(
                location(activeProgram, "uHdrCoordinateTexture"),
                HDR_COORDINATE_TEXTURE_UNIT,
            )
        }
        quad.draw(activeProgram)
        RawGlesProgram.logErrors("${javaClass.simpleName}.renderHdrReference")
        return RawEngineTonePass.Output(input.targetTextureId, input.width, input.height)
    }

    private fun bindHdrCoordinateInput(
        program: Int,
        input: RawEngineTonePass.Input,
        coordinateInput: RawEngineTonePass.HdrCoordinateInput?,
    ) {
        GLES30.glUniform1i(
            location(program, "uHdrInputIsPreparedEngineRgb"),
            if (coordinateInput != null) 1 else 0,
        )
        if (coordinateInput == null) {
            // Keep the inactive sampler explicit and valid on drivers that validate every
            // declared sampler regardless of the uniform branch taken by the draw.
            GLES30.glUniform1i(
                location(program, "uHdrCoordinateTexture"),
                0,
            )
            GLES30.glUniformMatrix3fv(
                location(program, "uHdrCoordinateProfileToEngineTransform"),
                1,
                false,
                transpose3x3(input.profileToEngineTransform),
                0,
            )
            return
        }

        require(coordinateInput.textureId != 0) { "HDR coordinate texture is unavailable" }
        require(coordinateInput.profileToEngineTransform.size == 9) {
            "HDR coordinate transform must be 3x3"
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + HDR_COORDINATE_TEXTURE_UNIT)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, coordinateInput.textureId)
        GLES30.glUniform1i(
            location(program, "uHdrCoordinateTexture"),
            HDR_COORDINATE_TEXTURE_UNIT,
        )
        GLES30.glUniformMatrix3fv(
            location(program, "uHdrCoordinateProfileToEngineTransform"),
            1,
            false,
            transpose3x3(coordinateInput.profileToEngineTransform),
            0,
        )
    }

    private fun analyzeHdrBaseCurve(
        input: RawEngineTonePass.Input,
    ): RawHdrReferenceMath.CurveExtension? {
        val activeProgram = ensureHdrBaseCurveProgram(input)
        if (activeProgram == 0 || !ensureHdrBaseCurveTarget()) return null
        val maxInput = hdrBaseCurveMaxInput(input)

        GLES30.glUseProgram(activeProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdrBaseCurveFramebufferId)
        GLES30.glViewport(0, 0, RawHdrReferenceMath.BASE_CURVE_SAMPLE_COUNT, 1)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        bindSharedPipelineResources(activeProgram, input, includeSpatialEffects = false)
        GLES30.glUniformMatrix3fv(
            location(activeProgram, "uHdrEngineToLinearSrgb"),
            1,
            false,
            transpose3x3(input.outputTransform),
            0,
        )
        GLES30.glUniform1f(
            location(activeProgram, "uHdrBaseCurveSampleCount"),
            RawHdrReferenceMath.BASE_CURVE_SAMPLE_COUNT.toFloat(),
        )
        GLES30.glUniform1f(location(activeProgram, "uHdrBaseCurveMaxInput"), maxInput)
        quad.bindIdentityTextureMatrix(activeProgram)
        quad.draw(activeProgram)

        val sampleCount = RawHdrReferenceMath.BASE_CURVE_SAMPLE_COUNT
        val readback = ByteBuffer.allocateDirect(sampleCount * 4 * Short.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        GLES30.glReadPixels(
            0,
            0,
            sampleCount,
            1,
            GLES30.GL_RGBA,
            GLES30.GL_HALF_FLOAT,
            readback,
        )
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e(
                TAG,
                "Unable to read ${javaClass.simpleName} HDR base curve: " +
                    "glError=0x${Integer.toHexString(error)}",
            )
            return null
        }
        val measuredSamples = FloatArray(sampleCount) { index ->
            Half.toFloat(readback.get(index * 4))
        }
        val samples = RawHdrReferenceMath.sanitizeCurve(measuredSamples)
        if (!uploadHdrBaseCurve(samples)) return null
        return runCatching { RawHdrReferenceMath.solve(samples, maxInput) }
            .onFailure { PLog.e(TAG, "Unable to solve ${javaClass.simpleName} HDR curve", it) }
            .getOrNull()
            ?.also { curve ->
                PLog.d(
                    TAG,
                    "RAW HDR curve engine=${input.colorEngine} " +
                        "profileHighlights=${if (shaderDefinition.includeAdobeProfilePipeline) "unclipped" else "engine"} " +
                        "domainMax=${curve.maxInput} join=${curve.joinInput}/${curve.joinOutput} " +
                        "joinSlope=${curve.joinSlope}",
                )
            }
    }

    private fun hdrBaseCurveMaxInput(input: RawEngineTonePass.Input): Float {
        val params = input.toneMappingParameters.normalized()
        val endpoint = when (input.colorEngine) {
            // Measure through each engine's configured scene-white or authored LUT limit.
            RawRenderingEngine.AgX -> 0.18f * 2f.pow(params.agxWhiteRelativeExposure)
            RawRenderingEngine.DarktableFilmic -> 0.1845f * 2f.pow(params.filmicWhiteRelativeExposure)
            RawRenderingEngine.Spektrafilm -> input.spectralFilmLut?.inputScale ?: 1f
            // Canon remaps its 14-bit white code into a 16-bit input before clamping.
            RawRenderingEngine.Canon -> 65535f / 16383f
            RawRenderingEngine.Lumix -> input.lumixRenderPlan?.let { 1f / LumixToneShader.inputGain(it.tables.style) } ?: 1f
            else -> 1f
        }
        return endpoint.takeIf { it.isFinite() && it >= 1f } ?: 1f
    }

    private fun uploadHdrBaseCurve(samples: FloatArray): Boolean {
        val upload = ByteBuffer.allocateDirect(samples.size * 4 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        samples.forEach { sample ->
            upload.put(sample)
            upload.put(0f)
            upload.put(0f)
            upload.put(1f)
        }
        upload.position(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + HDR_BASE_CURVE_TEXTURE_UNIT)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdrBaseCurveTextureId)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            0,
            0,
            samples.size,
            1,
            GLES30.GL_RGBA,
            GLES30.GL_FLOAT,
            upload,
        )
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e(
                TAG,
                "Unable to upload measured HDR base curve: " +
                    "glError=0x${Integer.toHexString(error)}",
            )
            return false
        }
        return true
    }

    private fun ensureHdrBaseCurveTarget(): Boolean {
        if (hdrBaseCurveTextureId != 0 && hdrBaseCurveFramebufferId != 0) return true

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        hdrBaseCurveTextureId = textures[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdrBaseCurveTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA16F,
            RawHdrReferenceMath.BASE_CURVE_SAMPLE_COUNT,
            1,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_HALF_FLOAT,
            null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE,
        )

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        hdrBaseCurveFramebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdrBaseCurveFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            hdrBaseCurveTextureId,
            0,
        )
        if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) !=
            GLES30.GL_FRAMEBUFFER_COMPLETE
        ) {
            PLog.e(TAG, "Unable to create ${javaClass.simpleName} HDR base-curve target")
            releaseHdrBaseCurveTarget()
            return false
        }
        return true
    }

    private fun measureFullFrameDroMidtoneScale(
        input: RawEngineTonePass.Input,
        sceneExposureGain: Float,
        coordinateInput: RawEngineTonePass.HdrCoordinateInput?,
    ): Float {
        val sampleWidth = minOf(input.width, RawHdrReferenceMath.HDR_DRO_ALIGNMENT_SIZE).coerceAtLeast(1)
        val sampleHeight = minOf(input.height, RawHdrReferenceMath.HDR_DRO_ALIGNMENT_SIZE).coerceAtLeast(1)
        val accumulator = RawHdrReferenceMath.DroMidtoneAccumulator(sampleWidth * sampleHeight)
        if (!sampleHdrDroAlignment(
                input = input,
                sceneExposureGain = sceneExposureGain,
                coordinateInput = coordinateInput,
                windowX = 0,
                windowY = 0,
                windowWidth = input.width,
                windowHeight = input.height,
                sampleWidth = sampleWidth,
                sampleHeight = sampleHeight,
                accumulator = accumulator,
            )
        ) {
            return 1f
        }
        return accumulator.solve()
    }

    internal fun sampleHdrDroAlignment(
        input: RawEngineTonePass.Input,
        sceneExposureGain: Float,
        coordinateInput: RawEngineTonePass.HdrCoordinateInput?,
        windowX: Int,
        windowY: Int,
        windowWidth: Int,
        windowHeight: Int,
        sampleWidth: Int,
        sampleHeight: Int,
        accumulator: RawHdrReferenceMath.DroMidtoneAccumulator,
    ): Boolean {
        val targetWidth = sampleWidth.coerceIn(1, RawHdrReferenceMath.HDR_DRO_ALIGNMENT_SIZE)
        val targetHeight = sampleHeight.coerceIn(1, RawHdrReferenceMath.HDR_DRO_ALIGNMENT_SIZE)
        val activeProgram = ensureHdrDroAlignmentProgram()
        if (activeProgram == 0 || !ensureHdrDroAlignmentTarget()) return false

        GLES30.glUseProgram(activeProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdrDroAlignmentFramebufferId)
        GLES30.glViewport(0, 0, targetWidth, targetHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId)
        GLES30.glUniform1i(location(activeProgram, "uInputTexture"), 0)
        bindSharedPipelineResources(activeProgram, input, includeSpatialEffects = false)
        bindHdrCoordinateInput(activeProgram, input, coordinateInput)
        GLES30.glUniform1f(location(activeProgram, "uHdrSceneExposureGain"), sceneExposureGain)
        quad.bindTextureWindowMatrix(
            activeProgram,
            windowX,
            windowY,
            windowWidth,
            windowHeight,
            input.width,
            input.height,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId)
        GLES30.glUniform1i(location(activeProgram, "uInputTexture"), 0)
        if (coordinateInput != null) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + HDR_COORDINATE_TEXTURE_UNIT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, coordinateInput.textureId)
            GLES30.glUniform1i(
                location(activeProgram, "uHdrCoordinateTexture"),
                HDR_COORDINATE_TEXTURE_UNIT,
            )
        }
        quad.draw(activeProgram)

        val pixelCount = targetWidth * targetHeight
        val readback = ByteBuffer.allocateDirect(pixelCount * 4 * Short.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        GLES30.glReadPixels(
            0,
            0,
            targetWidth,
            targetHeight,
            GLES30.GL_RGBA,
            GLES30.GL_HALF_FLOAT,
            readback,
        )
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e(
                TAG,
                "Unable to read ${javaClass.simpleName} HDR DRO alignment: " +
                    "glError=0x${Integer.toHexString(error)}",
            )
            return false
        }
        for (i in 0 until pixelCount) {
            val base = i * 4
            accumulator.add(Half.toFloat(readback.get(base)), Half.toFloat(readback.get(base + 1)))
        }
        return true
    }

    private fun ensureHdrDroAlignmentTarget(): Boolean {
        if (hdrDroAlignmentTextureId != 0 && hdrDroAlignmentFramebufferId != 0) return true
        val size = RawHdrReferenceMath.HDR_DRO_ALIGNMENT_SIZE
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        hdrDroAlignmentTextureId = textures[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdrDroAlignmentTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA16F,
            size,
            size,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_HALF_FLOAT,
            null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        hdrDroAlignmentFramebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdrDroAlignmentFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            hdrDroAlignmentTextureId,
            0,
        )
        if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) !=
            GLES30.GL_FRAMEBUFFER_COMPLETE
        ) {
            PLog.e(TAG, "Unable to create ${javaClass.simpleName} HDR DRO alignment target")
            releaseHdrDroAlignmentTarget()
            return false
        }
        return true
    }

    private fun releaseHdrDroAlignmentTarget() {
        if (hdrDroAlignmentTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(hdrDroAlignmentTextureId), 0)
            hdrDroAlignmentTextureId = 0
        }
        if (hdrDroAlignmentFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(hdrDroAlignmentFramebufferId), 0)
            hdrDroAlignmentFramebufferId = 0
        }
    }

    private fun releaseHdrBaseCurveTarget() {
        if (hdrBaseCurveTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(hdrBaseCurveTextureId), 0)
            hdrBaseCurveTextureId = 0
        }
        if (hdrBaseCurveFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(hdrBaseCurveFramebufferId), 0)
            hdrBaseCurveFramebufferId = 0
        }
    }

    private fun bindSharedPipelineResources(
        program: Int,
        input: RawEngineTonePass.Input,
        includeSpatialEffects: Boolean = true,
    ) {
        bindColorResources(program, input.toColorResources(includeSpatialEffects = includeSpatialEffects))
        input.bindProfileGainTable(program)
        GLES30.glUniform2f(
            location(program, "uGlobalUvOrigin"),
            input.globalOriginX.toFloat() / input.fullImageWidth.coerceAtLeast(1),
            input.globalOriginY.toFloat() / input.fullImageHeight.coerceAtLeast(1),
        )
        GLES30.glUniform2f(
            location(program, "uGlobalUvScale"),
            input.globalWidth.toFloat() / input.fullImageWidth.coerceAtLeast(1),
            input.globalHeight.toFloat() / input.fullImageHeight.coerceAtLeast(1),
        )
        GLES30.glUniformMatrix3fv(
            location(program, "uProfileToEngineTransform"),
            1,
            false,
            transpose3x3(input.profileToEngineTransform),
            0,
        )
        quad.bindIdentityTextureMatrix(program)
    }

    internal fun bindColorResources(program: Int, resources: RawEngineColorResources) {
        RawToneMappingGl.bindRawToneMappingUniforms(resources.colorEngine, resources.toneMappingParameters) { name ->
            location(program, name)
        }
        bindEngineResources(program, resources)
        if (!resources.colorEngine.isHncs) {
            GLES30.glUniformMatrix3fv(
                location(program, "uOutputTransform"),
                1,
                false,
                transpose3x3(resources.outputTransform),
                0,
            )
        }
    }

    private fun location(program: Int, name: String): Int {
        if (
            program != this.program &&
            program != hdrReferenceProgram &&
            program != hdrBaseCurveProgram &&
            program != hdrDroAlignmentProgram
        ) {
            return GLES30.glGetUniformLocation(program, name)
        }
        return uniformLocations.getOrPut(program) { HashMap() }.getOrPut(name) {
            GLES30.glGetUniformLocation(program, name)
        }
    }

    fun release() {
        uniformLocations.clear()
        if (program != 0) {
            GLES30.glDeleteProgram(program)
            program = 0
        }
        if (hdrReferenceProgram != 0) {
            GLES30.glDeleteProgram(hdrReferenceProgram)
            hdrReferenceProgram = 0
        }
        if (hdrBaseCurveProgram != 0) {
            GLES30.glDeleteProgram(hdrBaseCurveProgram)
            hdrBaseCurveProgram = 0
        }
        if (hdrDroAlignmentProgram != 0) {
            GLES30.glDeleteProgram(hdrDroAlignmentProgram)
            hdrDroAlignmentProgram = 0
        }
        releaseHdrBaseCurveTarget()
        releaseHdrDroAlignmentTarget()
        releaseEngineResources()
    }

    protected open fun bindEngineResources(
        program: Int,
        input: RawEngineColorResources,
    ) {
        GLES30.glUniform1f(
            location(program, "uProfileExposureLinearGain"),
            input.profileExposure.linearGain,
        )
    }

    protected open fun releaseEngineResources() = Unit

    private fun transpose3x3(matrix: FloatArray): FloatArray {
        require(matrix.size == 9) { "Expected a 3x3 matrix" }
        return floatArrayOf(
            matrix[0], matrix[3], matrix[6],
            matrix[1], matrix[4], matrix[7],
            matrix[2], matrix[5], matrix[8],
        )
    }

    companion object {
        // Unit 2 is reused for the separate coordinate source only by Filmic, whose engine has no
        // texture resource there. Existing engines otherwise use 0..3 and 6; PGTM uses 7.
        private const val TAG = "RawRenderingEngineToneAlgorithm"
        private const val HDR_COORDINATE_TEXTURE_UNIT = 2
        private const val HDR_BASE_CURVE_TEXTURE_UNIT = 4
    }
}
