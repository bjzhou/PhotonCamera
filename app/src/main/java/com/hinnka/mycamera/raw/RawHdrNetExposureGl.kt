package com.hinnka.mycamera.raw

import android.content.Context
import android.graphics.Rect
import android.opengl.GLES31
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Fast Moments exposure measured from the calibrated linear frame. */
internal class RawHdrNetExposureGl(context: Context, includePortrait: Boolean = true) {
    private val model = RawHdrNetExposureModelGl(context.applicationContext, includePortrait)
    private var initialized = false
    private var meterProgram = 0
    private var brightnessProgram = 0
    private var finalProgram = 0
    private var meterTexture = 0
    private var exposureTexture = 0
    private var captureCfaTexture = 0
    private var partialBrightness = 0
    private var sceneBrightness = 0
    private var faceBuffer = 0
    private var uploadedFaces: List<RawExposureMeteringRegion> = emptyList()
    private var meterUniforms = IntArray(0)
    private var brightnessMeterUniform = -1
    private var brightnessExposureUniform = -1
    private var faceCapUniform = -1
    private var finalExposureUniform = -1
    private var finalSourceBaselineGainUniform = -1
    private var compensationUniform = -1

    /** Feeds the selected Bayer frame's calibrated box means into the same Fast Moments heads. */
    fun prepareCaptureCfa(
        source: RawCaptureCfaMeter,
        renderingMetadata: RawMetadata,
        maxHdrRatio: Float,
        meteringPlan: RawExposureMeteringPlan = source.metadata.exposureMetering.resolve(
            source.width, source.height, renderingMetadata.resolvedPhotonImagingTuning.exposureMetering,
        ),
    ): Int {
        if (source.linearRgb.size != METER_SIZE * METER_SIZE * 3 || !initialize()) return 0
        GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
        if (captureCfaTexture == 0) {
            val texture = IntArray(1)
            GLES31.glGenTextures(1, texture, 0)
            captureCfaTexture = texture[0]
            if (captureCfaTexture == 0) return 0
            allocateTexture(captureCfaTexture, METER_SIZE)
        }
        val texels = ByteBuffer.allocateDirect(METER_SIZE * METER_SIZE * 4 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (index in source.linearRgb.indices step 3) {
            texels.put(source.linearRgb[index]).put(source.linearRgb[index + 1]).put(source.linearRgb[index + 2]).put(1f)
        }
        texels.flip()
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, captureCfaTexture)
        GLES31.glBindBuffer(GLES31.GL_PIXEL_UNPACK_BUFFER, 0)
        GLES31.glPixelStorei(GLES31.GL_UNPACK_ALIGNMENT, 4)
        GLES31.glPixelStorei(GLES31.GL_UNPACK_ROW_LENGTH, 0)
        GLES31.glPixelStorei(GLES31.GL_UNPACK_SKIP_PIXELS, 0)
        GLES31.glPixelStorei(GLES31.GL_UNPACK_SKIP_ROWS, 0)
        GLES31.glTexSubImage2D(
            GLES31.GL_TEXTURE_2D, 0, 0, 0, METER_SIZE, METER_SIZE, GLES31.GL_RGBA, GLES31.GL_FLOAT, texels,
        )
        if (!checkGl("base CFA input upload")) return 0
        val meteringMetadata = source.metadata.copy(
            baselineExposure = renderingMetadata.baselineExposure,
            exposureCompensation = renderingMetadata.exposureCompensation,
        )
        PLog.i(TAG, "Capture AE source=base_cfa frame=${source.frameNumber} " +
            "size=${source.width}x${source.height} iso=${meteringMetadata.iso} shutterNs=${meteringMetadata.shutterSpeed} " +
            "exposureNormalizationScale=${source.exposureNormalizationScale} baselineEv=${meteringMetadata.baselineExposure}")
        return prepare(
            captureCfaTexture, METER_SIZE, METER_SIZE, IDENTITY_COLOR_MATRIX, meteringMetadata, maxHdrRatio,
            meteringPlan = meteringPlan,
            meteringExposureNormalizationScale = source.exposureNormalizationScale,
        )
    }

    /**
     * Returns short gain, long/short ratio, long gain and portrait gain in a 1x1 RGBA32F texture.
     * Regions are normalized to the metering bounds in sensor row order. Set [flipSourceRows]
     * when the profile texture has the bottom sensor row at texture row zero.
     */
    fun prepare(
        profileTexture: Int,
        width: Int,
        height: Int,
        profileToLinearSrgb: FloatArray,
        metadata: RawMetadata,
        maxHdrRatio: Float,
        bounds: Rect? = null,
        boxedSourceWidth: Int = width,
        boxedSourceHeight: Int = height,
        meteringPlan: RawExposureMeteringPlan = metadata.exposureMetering.resolve(
            boxedSourceWidth, boxedSourceHeight, metadata.resolvedPhotonImagingTuning.exposureMetering,
        ),
        flipSourceRows: Boolean = false,
        meteringExposureNormalizationScale: Float = 1f,
    ): Int {
        if (profileTexture == 0 || width <= 0 || height <= 0 ||
            boxedSourceWidth <= 0 || boxedSourceHeight <= 0 ||
            profileToLinearSrgb.size != 9 || !profileToLinearSrgb.all(Float::isFinite) ||
            metadata.iso <= 0 || metadata.shutterSpeed <= 0L ||
            !metadata.aperture.isFinite() || metadata.aperture <= 0f ||
            !metadata.exposureCompensation.isFinite()
        ) return 0
        val left = bounds?.left ?: 0
        val top = bounds?.top ?: 0
        val right = bounds?.right ?: width
        val bottom = bounds?.bottom ?: height
        if (left < 0 || top < 0 || right > width || bottom > height ||
            left >= right || top >= bottom || !initialize()
        ) return 0

        val deviceLimits = RawSceneExposureDeviceLimits.fromCamera2Ranges(
            metadata.maxExposureTimeNs, metadata.minimumSensitivityIso, metadata.maximumSensitivityIso,
        )
        val referenceIso = deviceLimits?.referenceSensitivityIso
            ?: RawSceneExposureMath.DNG_REFERENCE_SENSITIVITY_ISO
        val shutterMs = (metadata.shutterSpeed / 1_000_000.0).toFloat()
        val overallGain = metadata.iso.toFloat() / referenceIso.toFloat()
        val currentTet = shutterMs * overallGain
        val shotRange = RawSceneExposureMath.resolveMgcShotRange(
            shutterMs, overallGain, deviceLimits?.minTetMs ?: RawSceneExposureDeviceLimits.MIN_TET_MS,
        ) ?: return 0
        val exposureCoordinate = (1.2 * currentTet.toDouble() / 1000.0).toFloat()
        if (!exposureCoordinate.isFinite() || exposureCoordinate <= 0f) return 0
        val sourceBaselineGain = DngBaselineExposure.exactGain(metadata.baselineExposure)
        // The CFA meter sees the unscaled reference frame. The output gains address the stored RAW.
        val meteringBaselineGain = sourceBaselineGain * meteringExposureNormalizationScale
        dispatchMeter(
            profileTexture, width, height, profileToLinearSrgb, left, top, right, bottom,
            boxedSourceWidth, boxedSourceHeight, meteringBaselineGain, meteringPlan, flipSourceRows,
        )

        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
        GLES31.glUseProgram(brightnessProgram)
        GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
        GLES31.glBindSampler(0, 0)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, meterTexture)
        GLES31.glUniform1i(brightnessMeterUniform, 0)
        GLES31.glUniform1f(brightnessExposureUniform, exposureCoordinate)
        GLES31.glUniform1f(faceCapUniform, meteringPlan.tuning.faceMaxWeightFraction)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, sceneBrightness)
        GLES31.glDispatchCompute(1, 1, 1)
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, 0)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, 0)

        val heads = model.run(meterTexture, sceneBrightness)
        if (heads == 0) return 0

        GLES31.glUseProgram(finalProgram)
        GLES31.glUniform3f(
            finalExposureUniform, currentTet, shotRange.maxTetMs, shotRange.requestMinTetMs,
        )
        GLES31.glUniform1f(finalSourceBaselineGainUniform, sourceBaselineGain)
        GLES31.glUniform2f(
            compensationUniform, metadata.exposureCompensation,
            RawSceneExposureMath.normalizeConfiguredMaxHdrRatio(maxHdrRatio),
        )
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, heads)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, sceneBrightness)
        GLES31.glBindImageTexture(0, exposureTexture, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
        GLES31.glDispatchCompute(1, 1, 1)
        GLES31.glMemoryBarrier(
            GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
                GLES31.GL_FRAMEBUFFER_BARRIER_BIT,
        )
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, 0)
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
        return if (checkGl("exposure dispatch")) exposureTexture else 0
    }

    private fun dispatchMeter(
        profileTexture: Int,
        width: Int,
        height: Int,
        profileToLinearSrgb: FloatArray,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        boxedSourceWidth: Int,
        boxedSourceHeight: Int,
        meteringBaselineGain: Float,
        meteringPlan: RawExposureMeteringPlan,
        flipSourceRows: Boolean,
    ) {
        uploadFaces(meteringPlan.faces)
        GLES31.glMemoryBarrier(
            GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                GLES31.GL_TEXTURE_FETCH_BARRIER_BIT,
        )
        GLES31.glUseProgram(meterProgram)
        GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
        GLES31.glBindSampler(0, 0)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, profileTexture)
        GLES31.glUniform1i(meterUniforms[0], 0)
        GLES31.glUniform4i(meterUniforms[1], left, top, right, bottom)
        GLES31.glUniformMatrix3fv(
            meterUniforms[2], 1, false, RawToneMappingGl.transposeMatrix3x3(profileToLinearSrgb), 0,
        )
        GLES31.glUniform4i(meterUniforms[3], boxedSourceWidth, boxedSourceHeight, width, height)
        GLES31.glUniform1f(meterUniforms[4], meteringBaselineGain)
        GLES31.glUniform1i(meterUniforms[5], uploadedFaces.size)
        bindSpatialWeights(meterUniforms, 6, meteringPlan)
        val tuning = meteringPlan.tuning
        GLES31.glUniform2f(meterUniforms[9], tuning.faceShortWeight, tuning.faceLongWeight)
        GLES31.glUniform2f(meterUniforms[10], meteringPlan.aspectX, meteringPlan.aspectY)
        GLES31.glUniform1i(meterUniforms[11], if (flipSourceRows) 1 else 0)
        GLES31.glBindImageTexture(0, meterTexture, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, partialBrightness)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, faceBuffer)
        GLES31.glDispatchCompute(8, 8, 1)
        GLES31.glMemoryBarrier(
            GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_TEXTURE_FETCH_BARRIER_BIT,
        )
    }

    private fun bindSpatialWeights(uniforms: IntArray, offset: Int, meteringPlan: RawExposureMeteringPlan) {
        GLES31.glUniform1i(uniforms[offset], meteringPlan.mode.ordinal)
        val window = meteringPlan.local
        GLES31.glUniform4f(
            uniforms[offset + 1], window?.center?.first ?: 0.5f, window?.center?.second ?: 0.5f,
            window?.radiusX ?: 0f, window?.radiusY ?: 0f,
        )
        val tuning = meteringPlan.tuning
        GLES31.glUniform4f(
            uniforms[offset + 2], tuning.centerWeight, tuning.spotWeight, tuning.highlightWeight, tuning.highlightLumaStrength,
        )
    }

    private fun initialize(): Boolean {
        if (initialized) return exposureTexture != 0
        initialized = true
        val limit = IntArray(1)
        GLES31.glGetIntegerv(GLES31.GL_MAJOR_VERSION, limit, 0)
        val major = limit[0]
        GLES31.glGetIntegerv(GLES31.GL_MINOR_VERSION, limit, 0)
        if (major < 3 || (major == 3 && limit[0] < 1)) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, limit, 0)
        if (limit[0] < 4) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS, limit, 0)
        if (limit[0] < 4) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_IMAGE_UNITS, limit, 0)
        if (limit[0] < 1) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_IMAGE_UNIFORMS, limit, 0)
        if (limit[0] < 1) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_TEXTURE_SIZE, limit, 0)
        if (limit[0] < 64) return false
        val blockLimit = LongArray(1)
        GLES31.glGetInteger64v(GLES31.GL_MAX_SHADER_STORAGE_BLOCK_SIZE, blockLimit, 0)
        if (blockLimit[0] < model.featureBufferSizeBytes) return false

        meterProgram = RawGlesProgram.compileCompute(METER_SHADER, "Fast Moments exposure metering")
        brightnessProgram = RawGlesProgram.compileCompute(BRIGHTNESS_SHADER, "Fast Moments scene brightness")
        finalProgram = RawGlesProgram.compileCompute(finalShader(model.headCount), "Fast Moments exposure finalizer")
        if (meterProgram != 0 && brightnessProgram != 0 && finalProgram != 0) {
            meterUniforms = arrayOf(
                "uProfile", "uBounds", "uProfileToSrgb", "uBoxGeometry", "uMeteringBaselineGain", "uFaceCount",
                "uMeteringMode", "uLocalWindow", "uLocalWeights", "uFaceWeights", "uImageAspect", "uFlipSourceRows",
            ).map {
                GLES31.glGetUniformLocation(meterProgram, it)
            }.toIntArray()
            brightnessMeterUniform = GLES31.glGetUniformLocation(brightnessProgram, "uMeter")
            brightnessExposureUniform = GLES31.glGetUniformLocation(brightnessProgram, "uNormalizedExposure")
            faceCapUniform = GLES31.glGetUniformLocation(brightnessProgram, "uFaceMaxFraction")
            finalExposureUniform = GLES31.glGetUniformLocation(finalProgram, "uExposure")
            finalSourceBaselineGainUniform = GLES31.glGetUniformLocation(finalProgram, "uSourceBaselineGain")
            compensationUniform = GLES31.glGetUniformLocation(finalProgram, "uCompensationAndRatio")
            val textures = IntArray(2)
            GLES31.glGenTextures(textures.size, textures, 0)
            meterTexture = textures[0]
            exposureTexture = textures[1]
            GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
            allocateTexture(meterTexture, METER_SIZE)
            allocateTexture(exposureTexture, 1)
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, 0)
            val buffers = IntArray(3)
            GLES31.glGenBuffers(buffers.size, buffers, 0)
            partialBrightness = buffers[0]
            sceneBrightness = buffers[1]
            faceBuffer = buffers[2]
            allocateBuffer(partialBrightness, METERING_STATISTICS_BYTES)
            allocateBuffer(sceneBrightness, 4 * Float.SIZE_BYTES)
            allocateBuffer(faceBuffer, FACE_FLOATS * Float.SIZE_BYTES)
            GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
            if (textures.all { it != 0 } && buffers.all { it != 0 } && checkGl("resource allocation")) return true
        }
        release()
        initialized = true
        return false
    }

    private fun allocateTexture(texture: Int, side: Int) {
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, texture)
        GLES31.glTexStorage2D(GLES31.GL_TEXTURE_2D, 1, GLES31.GL_RGBA32F, side, side)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_MIN_FILTER, GLES31.GL_NEAREST)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_MAG_FILTER, GLES31.GL_NEAREST)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_WRAP_S, GLES31.GL_CLAMP_TO_EDGE)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_WRAP_T, GLES31.GL_CLAMP_TO_EDGE)
    }

    private fun allocateBuffer(buffer: Int, bytes: Int) {
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer)
        GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes, null, GLES31.GL_DYNAMIC_COPY)
    }

    private fun uploadFaces(faces: List<RawExposureMeteringRegion>) {
        if (faces == uploadedFaces) return
        if (faces.isNotEmpty()) {
            val bytes = faces.size * FACE_FLOATS * Float.SIZE_BYTES
            val data = ByteBuffer.allocateDirect(bytes)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            for (face in faces) {
                data.put(face.left).put(face.top).put(face.right).put(face.bottom).put(face.weight)
            }
            data.flip()
            GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, faceBuffer)
            GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes, data, GLES31.GL_DYNAMIC_DRAW)
            GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        }
        uploadedFaces = faces
    }

    private fun checkGl(operation: String): Boolean {
        val error = GLES31.glGetError()
        if (error == GLES31.GL_NO_ERROR) return true
        PLog.e(TAG, "Fast Moments $operation failed format=RGBA32F GL=$error")
        return false
    }

    fun reset() {
        initialized = false
        meterProgram = 0
        brightnessProgram = 0
        finalProgram = 0
        meterTexture = 0
        exposureTexture = 0
        captureCfaTexture = 0
        partialBrightness = 0
        sceneBrightness = 0
        faceBuffer = 0
        uploadedFaces = emptyList()
        model.reset()
    }

    fun release() {
        for (program in intArrayOf(meterProgram, brightnessProgram, finalProgram)) {
            if (program != 0) GLES31.glDeleteProgram(program)
        }
        GLES31.glDeleteTextures(3, intArrayOf(meterTexture, exposureTexture, captureCfaTexture), 0)
        GLES31.glDeleteBuffers(3, intArrayOf(partialBrightness, sceneBrightness, faceBuffer), 0)
        model.release()
        reset()
    }

    private companion object {
        const val TAG = "RawHdrNetExposureGl"
        const val METER_SIZE = RawCaptureCfaMeter.SIDE
        const val METERING_STATISTICS_BYTES = (64 * 3 * 4 + METER_SIZE * METER_SIZE * 2) * Float.SIZE_BYTES
        const val FACE_FLOATS = 5
        val IDENTITY_COLOR_MATRIX = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

        val METERING_WEIGHTS_GLSL = """
            uniform int uMeteringMode;
            uniform vec4 uLocalWindow;
            uniform vec4 uLocalWeights;

            vec2 radialWeight(ivec2 cell, vec2 center) {
                vec2 centered = (2.0 * vec2(cell) + 1.0 - 128.0 * center) / 63.0;
                float radius = length(centered) * 0.7071067812;
                return mix(vec2(1.0), vec2(0.36, 0.384),
                    clamp((vec2(radius) - 0.1) / vec2(0.7, 0.45), 0.0, 1.0));
            }

            float localFalloff(vec2 uv) {
                if (any(lessThanEqual(uLocalWindow.zw, vec2(0.0)))) return 0.0;
                vec2 distance = (uv - uLocalWindow.xy) / uLocalWindow.zw;
                return 1.0 - clamp(dot(distance, distance), 0.0, 1.0);
            }

            float highlightWeight(vec2 uv, vec3 rgb) {
                float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                const float lumaFloor = 10.0 / 32768.0;
                float brightness = (1.0 - uLocalWeights.w) +
                    uLocalWeights.w * max(luma * luma, lumaFloor * lumaFloor);
                return brightness * (1.0 + (uLocalWeights.z - 1.0) * localFalloff(uv));
            }

            float boxCoverage(ivec2 cell) {
                vec2 low = vec2(cell) / 64.0 - uLocalWindow.xy;
                vec2 high = (vec2(cell) + 1.0) / 64.0 - uLocalWindow.xy;
                vec2 radius = uLocalWindow.zw;
                vec2 overlap = max(min(high, radius) - max(low, -radius), 0.0);
                vec2 fraction = (overlap / radius) * 0.5;
                return fraction.x * fraction.y;
            }

            vec2 spatialWeight(ivec2 cell, vec2 uv, vec3 rgb) {
                // MeteringMode order: system, center, spot, average, highlight.
                if (uMeteringMode == 3) {
                    return vec2(uLocalWindow.z > 0.0 ? boxCoverage(cell) : 1.0);
                }
                if (uMeteringMode == 1) return vec2(1.0 + (uLocalWeights.x - 1.0) * localFalloff(uv));
                if (uMeteringMode == 2) {
                    return vec2(boxCoverage(cell) * (1.0 + uLocalWeights.y * localFalloff(uv)));
                }
                if (uMeteringMode == 4) return vec2(highlightWeight(uv, rgb));
                return radialWeight(cell, uLocalWindow.xy);
            }
        """.trimIndent()

        val METER_SHADER = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=8, local_size_y=8) in;
            uniform highp sampler2D uProfile;
            uniform ivec4 uBounds;
            uniform mat3 uProfileToSrgb;
            uniform ivec4 uBoxGeometry;
            uniform float uMeteringBaselineGain;
            uniform int uFaceCount;
            uniform vec2 uFaceWeights;
            uniform vec2 uImageAspect;
            uniform bool uFlipSourceRows;
            layout(rgba32f, binding=0) writeonly uniform highp image2D uMeter;
            layout(std430, binding=0) writeonly buffer BrightnessTiles {
                vec4 brightnessTiles[128];
                vec4 referenceTiles[64];
                vec2 shortWeights[4096];
            };
            layout(std430, binding=1) readonly buffer MeteringFaces { float faces[]; };
            shared vec4 sums[64];
            shared vec4 faceSums[64];
            shared vec4 referenceSums[64];

            $METERING_WEIGHTS_GLSL

            vec2 faceExtraWeight(vec2 uv, vec2 radialReference) {
                if (uFaceCount == 0) return vec2(0.0);
                vec2 relativeToLongSide = uImageAspect / max(uImageAspect.x, uImageAspect.y);
                vec2 multiplier = vec2(1.0);
                for (int i = 0; i < uFaceCount; ++i) {
                    int offset = i * 5;
                    vec2 low = vec2(faces[offset], faces[offset + 1]);
                    vec2 high = vec2(faces[offset + 2], faces[offset + 3]);
                    float confidence = faces[offset + 4];
                    vec2 extent = (high - low) * relativeToLongSide;
                    // Adapt a Camera2 rectangle to the V25 square of the same pixel area.
                    float sideSquared = extent.x * extent.y;
                    vec2 distance = (uv - (low + high) * 0.5) * relativeToLongSide;
                    float radiusSquared = 2.0 * dot(distance, distance) / max(sideSquared, 1e-12);
                    float taper = 1.0 - clamp((radiusSquared - 0.25) / 0.3125, 0.0, 1.0);
                    vec2 offsetWeight = vec2(0.75, 0.53);
                    vec2 amplitude = uFaceWeights * (offsetWeight +
                        (1.0 - offsetWeight) * 0.0064 / max(sideSquared, 0.0016));
                    multiplier = max(multiplier, amplitude * taper * confidence);
                }
                return radialReference * (multiplier - 1.0);
            }

            void main() {
                ivec2 cell = ivec2(gl_GlobalInvocationID.xy);
                ivec2 extent = uBounds.zw - uBounds.xy;
                ivec2 first = uBounds.xy + cell * extent / 64;
                ivec2 last = min(uBounds.zw, max(first + 1, uBounds.xy + (cell + 1) * extent / 64));
                ivec2 originalSize = uBoxGeometry.xy;
                ivec2 reducedSize = uBoxGeometry.zw;
                // Recover each source area when the input consists of integer box means.
                // An upsampled box can duplicate original pixels and cannot be inverted.
                bool weighted = all(greaterThanEqual(originalSize, reducedSize)) &&
                    any(notEqual(originalSize, reducedSize));
                vec3 sum = vec3(0.0);
                int count = 0;
                for (int y = first.y; y < last.y; ++y) {
                    int sourceY = uFlipSourceRows ? uBounds.y + (uBounds.w - 1 - y) : y;
                    int rows = weighted ? (y + 1) * originalSize.y / reducedSize.y -
                        y * originalSize.y / reducedSize.y : 1;
                    for (int x = first.x; x < last.x; ++x) {
                        int columns = weighted ? (x + 1) * originalSize.x / reducedSize.x -
                            x * originalSize.x / reducedSize.x : 1;
                        int area = rows * columns;
                        sum += texelFetch(uProfile, ivec2(x, sourceY), 0).rgb * float(area);
                        count += area;
                    }
                }
                vec3 calibrated = (uProfileToSrgb * (sum / float(count))) * uMeteringBaselineGain;
                bool valid = !any(isnan(calibrated)) && !any(isinf(calibrated));
                vec3 linear = valid ? max(calibrated, 0.0) : vec3(0.0);
                float peak = max(linear.r, max(linear.g, linear.b));
                vec3 rgb = floor(min(linear, 1.0) * 32767.0 + 0.5) / 32768.0;
                // Fast Moments samples RGB only. Alpha retains overrange for highlight metering.
                imageStore(uMeter, cell, vec4(rgb, valid ? peak : -1.0));
                int lane = int(gl_LocalInvocationIndex);
                float logSignal = log(max(max(rgb.r, rgb.g), rgb.b) + 10.0 / 32768.0);
                vec2 uv = (vec2(cell) + 0.5) / 64.0;
                vec2 weight = valid ? spatialWeight(cell, uv, rgb) : vec2(0.0);
                // The face distribution and its calibration are independent of the chosen metering area.
                vec2 radialReference = valid && uFaceCount > 0 ? radialWeight(cell, vec2(0.5)) : vec2(0.0);
                vec2 faceWeight = faceExtraWeight(uv, radialReference);
                sums[lane] = vec4(weight * logSignal, weight);
                faceSums[lane] = vec4(faceWeight * logSignal, faceWeight);
                // A square-root mean retains the influence of dark areas in a mixed-brightness range.
                float referenceSignal = sqrt(dot(linear, vec3(0.2126, 0.7152, 0.0722)));
                referenceSums[lane] = vec4(vec2(weight.y, faceWeight.y) * referenceSignal, radialReference);
                shortWeights[cell.y * 64 + cell.x] = vec2(weight.x, faceWeight.x);
                barrier();
                for (int step = 32; step > 0; step /= 2) {
                    if (lane < step) {
                        sums[lane] += sums[lane + step];
                        faceSums[lane] += faceSums[lane + step];
                        referenceSums[lane] += referenceSums[lane + step];
                    }
                    barrier();
                }
                if (lane == 0) {
                    uint tile = gl_WorkGroupID.y * 8u + gl_WorkGroupID.x;
                    brightnessTiles[tile] = sums[0];
                    brightnessTiles[tile + 64u] = faceSums[0];
                    referenceTiles[tile] = referenceSums[0];
                }
            }
        """.trimIndent().trimStart()

        val BRIGHTNESS_SHADER = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=64) in;
            uniform highp sampler2D uMeter;
            uniform float uNormalizedExposure;
            uniform float uFaceMaxFraction;
            layout(std430, binding=0) readonly buffer BrightnessTiles {
                vec4 brightnessTiles[128];
                vec4 referenceTiles[64];
                vec2 shortWeights[4096];
            };
            layout(std430, binding=1) writeonly buffer Scene {
                vec2 logSceneBrightness;
                float referenceLuma;
                float highlightPeak;
            };
            shared vec4 sums[64];
            shared vec4 faceSums[64];
            shared vec4 referenceSums[64];
            shared uint bins[256];
            shared int selectedBin;
            shared vec2 peakSums[64];

            int peakBin(float peak) {
                // Monotonic companding keeps resolution near white and includes overrange values.
                return min(int((1.0 - 1.0 / (1.0 + peak)) * 256.0), 255);
            }

            uint peakWeight(ivec2 cell, vec2 normalizedMix) {
                vec2 weight = shortWeights[cell.y * 64 + cell.x];
                // Normalize before quantizing so the full histogram fits in uint at any tuning.
                return uint(round(dot(weight, normalizedMix) * 16777216.0));
            }

            void main() {
                int lane = int(gl_LocalInvocationIndex);
                sums[lane] = brightnessTiles[lane];
                faceSums[lane] = brightnessTiles[lane + 64];
                referenceSums[lane] = referenceTiles[lane];
                for (int bin = lane; bin < 256; bin += 64) bins[bin] = 0u;
                barrier();
                for (int step = 32; step > 0; step /= 2) {
                    if (lane < step) {
                        sums[lane] += sums[lane + step];
                        faceSums[lane] += faceSums[lane + step];
                        referenceSums[lane] += referenceSums[lane + step];
                    }
                    barrier();
                }
                vec2 baseWeight = sums[0].zw;
                vec2 faceWeight = faceSums[0].zw;
                vec4 reference = referenceSums[0];
                vec2 faceFraction = min(vec2(uFaceMaxFraction), faceWeight / max(reference.zw + faceWeight, vec2(1e-20)));
                vec2 baseFraction = (1.0 - faceFraction) * vec2(greaterThan(baseWeight, vec2(0.0)));
                vec2 availableFraction = baseFraction + faceFraction;
                vec2 faceMix = faceFraction / max(availableFraction, vec2(1e-20));
                vec2 normalizedMix = vec2(1.0 - faceMix.x, faceMix.x) /
                    max(vec2(baseWeight.x, faceWeight.x), vec2(1e-20));
                if (lane == 0) {
                    vec2 baseLog = sums[0].xy / max(baseWeight, vec2(1e-20));
                    vec2 faceLog = faceSums[0].xy / max(faceWeight, vec2(1e-20));
                    vec2 signal = max(exp(mix(baseLog, faceLog, faceMix)) - 10.0 / 32768.0, 0.0);
                    signal *= vec2(greaterThan(availableFraction, vec2(0.0)));
                    logSceneBrightness = log(signal / uNormalizedExposure + 1e-4);
                    vec2 means = reference.xy / max(vec2(baseWeight.y, faceWeight.y), vec2(1e-20));
                    float meanRootLuma = mix(means.x, means.y, faceMix.y);
                    referenceLuma = availableFraction.y > 0.0 ? meanRootLuma * meanRootLuma : -1.0;
                }
                for (int row = 0; row < 64; ++row) {
                    ivec2 cell = ivec2(lane, row);
                    vec4 sampleValue = texelFetch(uMeter, cell, 0);
                    uint weight = peakWeight(cell, normalizedMix);
                    if (weight > 0u) atomicAdd(bins[peakBin(sampleValue.a)], weight);
                }
                barrier();
                if (lane == 0) {
                    uint weightSum = 0u;
                    for (int bin = 0; bin < 256; ++bin) weightSum += bins[bin];
                    // The bright reference is P99 under the selected mode's metering weights.
                    uint remaining = max(1u, (weightSum + 99u) / 100u);
                    selectedBin = -1;
                    for (int bin = 255; bin >= 0; --bin) {
                        if (bins[bin] >= remaining) {
                            selectedBin = bin;
                            break;
                        }
                        remaining -= bins[bin];
                    }
                }
                barrier();
                vec2 peakAndWeight = vec2(0.0);
                for (int row = 0; row < 64; ++row) {
                    ivec2 cell = ivec2(lane, row);
                    vec4 sampleValue = texelFetch(uMeter, cell, 0);
                    if (sampleValue.a >= 0.0 && peakBin(sampleValue.a) == selectedBin) {
                        float weight = float(peakWeight(cell, normalizedMix));
                        peakAndWeight += vec2(sampleValue.a * weight, weight);
                    }
                }
                // Refine the chosen bin with its actual peaks to keep exposure continuous.
                peakSums[lane] = peakAndWeight;
                barrier();
                for (int step = 32; step > 0; step /= 2) {
                    if (lane < step) {
                        peakSums[lane] += peakSums[lane + step];
                    }
                    barrier();
                }
                if (lane == 0) {
                    vec2 peaks = peakSums[0];
                    highlightPeak = peaks.y > 0.0 ? peaks.x / peaks.y : -1.0;
                }
            }
        """.trimIndent().trimStart()

        fun finalShader(headCount: Int) = """
            #version 310 es
            #define HEAD_COUNT $headCount
            precision highp float;
            precision highp int;
            layout(local_size_x=1) in;
            layout(std430, binding=0) readonly buffer HeadResults { float headLogit[HEAD_COUNT]; };
            layout(std430, binding=1) readonly buffer SceneExposure {
                vec2 logSceneBrightness;
                float referenceLuma;
                float highlightPeak;
            };
            layout(rgba32f, binding=0) writeonly uniform highp image2D uResult;
            uniform vec3 uExposure;
            uniform vec2 uCompensationAndRatio;
            uniform float uSourceBaselineGain;

            void main() {
                float current = uExposure.x;
            #if HEAD_COUNT == 3
                vec3 ideal = (exp(vec3(headLogit[0], headLogit[1], headLogit[2])) - 1e-6) * current;
                float idealShort = min(ideal.x, min(ideal.y, ideal.z));
            #else
                vec2 ideal = (exp(vec2(headLogit[0], headLogit[1])) - 1e-6) * current;
                float idealShort = min(ideal.x, ideal.y);
            #endif
                float minimum = uExposure.z;
                float maximum = uExposure.y;
                float compensation = exp2(uCompensationAndRatio.x);
                float maxRatio = uCompensationAndRatio.y;
                const float middleGray = 0.18;
                const float highlightHeadroom = 0.90;
                float requestedLong = referenceLuma >= 0.0 ?
                    current * (middleGray / max(referenceLuma, 1e-6)) : ideal.y;
                float highlightTet = highlightPeak >= 0.0 ?
                    clamp(current * (highlightHeadroom / max(highlightPeak, 1e-6)), minimum, maximum) : maximum;
                float longTet = clamp(requestedLong * compensation, minimum, maximum);
                float shortTet = clamp(idealShort * compensation, minimum, longTet);
                float portraitGain = 0.0;
            #if HEAD_COUNT == 3
                float portraitTet = clamp(ideal.z * (longTet / ideal.y), minimum, maximum);
                shortTet = min(shortTet, portraitTet);
                portraitGain = portraitTet / current;
            #endif
                // Constrain the short exposure by the metered bright tail. Limit HDR by
                // reducing the long exposure so the short exposure keeps its headroom.
                shortTet = min(shortTet, min(longTet, highlightTet));
                longTet = min(longTet, shortTet * maxRatio);
                // Keep sensor TET constraints in metering space and convert the solution back to RAW.
                imageStore(uResult, ivec2(0), vec4(shortTet / current * uSourceBaselineGain,
                    longTet / shortTet, longTet / current * uSourceBaselineGain,
                    portraitGain * uSourceBaselineGain));
            }
        """.trimIndent()
    }
}
