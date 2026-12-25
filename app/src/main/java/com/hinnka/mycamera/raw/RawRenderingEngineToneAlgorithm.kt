package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.util.Half
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class RawEngineToneShaderDefinition(
    val engineUniforms: String,
    val engineFunctions: String,
    val profileUniforms: String = RawEngineTonePass.PROFILE_EXPOSURE_COMBINED_UNIFORMS,
    val profileFunctions: String = "",
    val includeAdobeProfilePipeline: Boolean = false,
    val hdrEngineUniforms: String = "",
    val hdrToneFunctions: String? = null,
)

/** Shared GLES lifecycle for one selectable rendering-engine shader. */
internal abstract class RawRenderingEngineToneAlgorithm(
    private val quad: RawFullscreenQuad,
    internal val shaderDefinition: RawEngineToneShaderDefinition,
) {
    private var program = 0
    private var hdrReferenceProgram = 0
    private var hdrShadowMatchProgram = 0
    private var hdrShadowMatchTextureId = 0
    private var hdrShadowMatchFramebufferId = 0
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

    private fun ensureHdrReferenceProgram(): Int {
        if (shaderDefinition.hdrToneFunctions == null) return 0
        if (hdrReferenceProgram != 0) return hdrReferenceProgram
        return quad.createProgram(
            RawEngineTonePass.hdrReferenceFragmentShader(shaderDefinition),
            "rawHdrReference${javaClass.simpleName}",
        ).also { hdrReferenceProgram = it }
    }

    private fun ensureHdrShadowMatchProgram(): Int {
        if (hdrShadowMatchProgram != 0) return hdrShadowMatchProgram
        return quad.createProgram(
            RawEngineTonePass.hdrShadowMatchFragmentShader(),
            "rawHdrShadowMatch${javaClass.simpleName}",
        ).also { hdrShadowMatchProgram = it }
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
        bindSharedPipelineResources(activeProgram, input, hdrMode = false)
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
        enableShadowMatch: Boolean,
        coordinateInput: RawEngineTonePass.HdrCoordinateInput?,
        shadowMatchGain: Float? = null,
    ): RawEngineTonePass.Output? {
        if (shaderDefinition.hdrToneFunctions == null) return null
        val activeProgram = ensureHdrReferenceProgram()
        if (activeProgram == 0) return null

        val resolvedShadowMatchGain = when {
            !enableShadowMatch -> 1f
            shadowMatchGain != null && shadowMatchGain.isFinite() && shadowMatchGain > 0f -> shadowMatchGain
            else -> measureFullFrameShadowMatchGain(input, coordinateInput)
        }

        GLES30.glUseProgram(activeProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, input.targetFramebufferId)
        GLES30.glViewport(0, 0, input.width, input.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId)
        GLES30.glUniform1i(location(activeProgram, "uInputTexture"), 0)
        bindSharedPipelineResources(
            activeProgram,
            input,
            includeSpatialEffects = true,
            hdrMode = true,
        )
        bindHdrCoordinateInput(activeProgram, input, coordinateInput)
        GLES30.glUniform1i(
            location(activeProgram, "uHdrShadowMatchEnabled"),
            if (enableShadowMatch) 1 else 0,
        )
        GLES30.glUniform1f(
            location(activeProgram, "uHdrShadowMatchGain"),
            resolvedShadowMatchGain,
        )
        if (enableShadowMatch) {
            PLog.d(
                TAG,
                "RAW HDR shadow match engine=${input.colorEngine} linearGain=$resolvedShadowMatchGain",
            )
        }
        // Resource binders may leave another texture unit active; restore all pass inputs.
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
            val transformLoc = location(program, "uHdrCoordinateProfileToEngineTransform")
            if (transformLoc >= 0) {
                GLES30.glUniformMatrix3fv(
                    transformLoc,
                    1,
                    false,
                    transpose3x3(input.profileToEngineTransform),
                    0,
                )
            }
            val expLoc = location(program, "uHdrCoordinateExposureGain")
            if (expLoc >= 0) {
                GLES30.glUniform1f(expLoc, 1f)
            }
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
        val transformLoc = location(program, "uHdrCoordinateProfileToEngineTransform")
        if (transformLoc >= 0) {
            GLES30.glUniformMatrix3fv(
                transformLoc,
                1,
                false,
                transpose3x3(coordinateInput.profileToEngineTransform),
                0,
            )
        }
        val expLoc = location(program, "uHdrCoordinateExposureGain")
        if (expLoc >= 0) {
            GLES30.glUniform1f(expLoc, coordinateInput.exposureLinearGain)
        }
    }

    private fun measureFullFrameShadowMatchGain(
        input: RawEngineTonePass.Input,
        coordinateInput: RawEngineTonePass.HdrCoordinateInput?,
    ): Float {
        val sampleWidth = minOf(input.width, RawHdrReferenceMath.SHADOW_MATCH_GRID_SIZE).coerceAtLeast(1)
        val sampleHeight = minOf(input.height, RawHdrReferenceMath.SHADOW_MATCH_GRID_SIZE).coerceAtLeast(1)
        val matcher = RawHdrReferenceMath.ShadowLevelMatcher(sampleWidth * sampleHeight)
        if (!sampleHdrShadowMatch(
                input = input,
                coordinateInput = coordinateInput,
                windowX = 0,
                windowY = 0,
                windowWidth = input.width,
                windowHeight = input.height,
                sampleWidth = sampleWidth,
                sampleHeight = sampleHeight,
                matcher = matcher,
            )
        ) {
            return 1f
        }
        return matcher.solve()
    }

    internal fun sampleHdrShadowMatch(
        input: RawEngineTonePass.Input,
        coordinateInput: RawEngineTonePass.HdrCoordinateInput?,
        windowX: Int,
        windowY: Int,
        windowWidth: Int,
        windowHeight: Int,
        sampleWidth: Int,
        sampleHeight: Int,
        matcher: RawHdrReferenceMath.ShadowLevelMatcher,
    ): Boolean {
        val targetWidth = sampleWidth.coerceIn(1, RawHdrReferenceMath.SHADOW_MATCH_GRID_SIZE)
        val targetHeight = sampleHeight.coerceIn(1, RawHdrReferenceMath.SHADOW_MATCH_GRID_SIZE)
        val activeProgram = ensureHdrShadowMatchProgram()
        if (activeProgram == 0 || !ensureHdrShadowMatchTarget()) return false

        GLES30.glUseProgram(activeProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdrShadowMatchFramebufferId)
        GLES30.glViewport(0, 0, targetWidth, targetHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId)
        GLES30.glUniform1i(location(activeProgram, "uInputTexture"), 0)
        input.bindProfileGainTable(activeProgram)
        GLES30.glUniform2f(
            location(activeProgram, "uGlobalUvOrigin"),
            input.globalOriginX.toFloat() / input.fullImageWidth.coerceAtLeast(1),
            input.globalOriginY.toFloat() / input.fullImageHeight.coerceAtLeast(1),
        )
        GLES30.glUniform2f(
            location(activeProgram, "uGlobalUvScale"),
            input.globalWidth.toFloat() / input.fullImageWidth.coerceAtLeast(1),
            input.globalHeight.toFloat() / input.fullImageHeight.coerceAtLeast(1),
        )
        bindHdrCoordinateInput(activeProgram, input, coordinateInput)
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
                "Unable to read ${javaClass.simpleName} HDR shadow match: " +
                    "glError=0x${Integer.toHexString(error)}",
            )
            return false
        }
        for (i in 0 until pixelCount) {
            val base = i * 4
            matcher.add(Half.toFloat(readback.get(base)), Half.toFloat(readback.get(base + 1)))
        }
        return true
    }

    private fun ensureHdrShadowMatchTarget(): Boolean {
        if (hdrShadowMatchTextureId != 0 && hdrShadowMatchFramebufferId != 0) return true
        val size = RawHdrReferenceMath.SHADOW_MATCH_GRID_SIZE
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        hdrShadowMatchTextureId = textures[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdrShadowMatchTextureId)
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
        hdrShadowMatchFramebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdrShadowMatchFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            hdrShadowMatchTextureId,
            0,
        )
        if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) !=
            GLES30.GL_FRAMEBUFFER_COMPLETE
        ) {
            PLog.e(TAG, "Unable to create ${javaClass.simpleName} HDR shadow-match target")
            releaseHdrShadowMatchTarget()
            return false
        }
        return true
    }

    private fun releaseHdrShadowMatchTarget() {
        if (hdrShadowMatchTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(hdrShadowMatchTextureId), 0)
            hdrShadowMatchTextureId = 0
        }
        if (hdrShadowMatchFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(hdrShadowMatchFramebufferId), 0)
            hdrShadowMatchFramebufferId = 0
        }
    }

    private fun bindSharedPipelineResources(
        program: Int,
        input: RawEngineTonePass.Input,
        includeSpatialEffects: Boolean = true,
        hdrMode: Boolean = false,
    ) {
        bindColorResources(program, input.toColorResources(includeSpatialEffects = includeSpatialEffects), hdrMode)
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

    internal fun bindColorResources(
        program: Int,
        resources: RawEngineColorResources,
        hdrMode: Boolean = false,
    ) {
        RawToneMappingGl.bindRawToneMappingUniforms(
            engine = resources.colorEngine,
            params = resources.toneMappingParameters,
            location = { name -> location(program, name) },
            hdrMode = hdrMode,
        )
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
            program != hdrShadowMatchProgram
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
        if (hdrShadowMatchProgram != 0) {
            GLES30.glDeleteProgram(hdrShadowMatchProgram)
            hdrShadowMatchProgram = 0
        }
        releaseHdrShadowMatchTarget()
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
    }
}
