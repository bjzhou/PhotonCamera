package com.hinnka.mycamera.raw

import kotlin.math.roundToInt

import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.processor.PhotonCoreImagingTuning
import com.hinnka.mycamera.processor.PhotonDenoisePoint
import com.hinnka.mycamera.processor.PhotonStackDenoiseNoiseSource
import com.hinnka.mycamera.processor.RawNoiseModel
import com.hinnka.mycamera.utils.PLog

/**
 * Host bridge for the non-AI MGC 9.6.080 V24 full-resolution denoise chain.
 *
 * Selects the luma/chroma tuning curves and prepares the Q14 noise model for
 * [GlesMgcDenoise]. Stack denoise combines each merge's noise model with its local variance map.
 * Classic Sabre uses dedicated luma tuning.
 */
internal object MgcFullResolutionDenoise {
    private const val TAG = "MgcFullResolutionDenoise"
    private const val MAX_DENOISE_EXPOSURE_GAIN = 16f

    /**
     * Linear exposure gain applied when entering Q14 denoise space (and divided out on exit).
     *
     * Exposure-normalized RAWs (such as Bento merges with an accepted ultrashort highlight frame,
     * which divide linear pixels by `exposureRatio` and record `baselineExposure = log2(ratio) > 0`)
     * otherwise leave shadow signals near zero in Q14 integer space, causing Pecan's fixed-point
     * `readCoeff`/`shotCoeff` and `(yPos * uShotCoeff) >> 8` to underflow to zero. Lifting both
     * pixels and noise model back into the reference-exposure Q14 domain preserves fixed-point
     * precision while `applyDenoiseDelta`'s highlight guard leaves extended-range highlights intact.
     */
    internal fun resolveDenoiseExposureGain(metadata: RawMetadata): Float {
        val ev = DngBaselineExposure.sanitize(metadata.baselineExposure)
        if (ev <= 0f) return 1f
        return DngBaselineExposure.exactGain(ev).coerceIn(1f, MAX_DENOISE_EXPOSURE_GAIN)
    }
    data class Tuning(
        val strength: FloatArray,
        val revertFactor: FloatArray,
        val outlierDistance: FloatArray,
    )

    /**
     * Multi-frame captures use the merged noise model, spatial coverage strength map, and
     * `denoise.raw_max` curves; single-frame captures use the demosaic noise transfer and
     * `denoise.single_frame` curves. Both are evaluated non-destructively at RAW develop time.
     */
    enum class Pass {
        SABRE_DEFAULT,
        USER_ADJUSTMENT,
    }

    data class NormalizedCameraRgbNoise(
        val read: FloatArray,
        val shot: FloatArray,
    )

    /**
     * Noise model at MGC's white-balanced Y/Cb/Cr boundary after NoiseModel.Scale(2).
     *
     * ChromaDenoisePyramidComplete keeps per-channel read variance, but its generated ABI
     * accepts only one shared shot/quadratic curve. The measured VGN path stores its fitted
     * shared chroma curve here. The ordinary MGC noise model derives the curve from
     * the original builder's channel-0 slice.
     */
    data class PreparedYuvNoiseModel(
        val normalizedRead: FloatArray,
        val normalizedLumaShot: Float,
        val normalizedLumaQuadratic: Float,
        val normalizedChromaShot: Float,
        val normalizedChromaQuadratic: Float,
        val lumaCorrelation: FloatArray,
        val chromaCorrelation: FloatArray,
    )

    data class LumaDenoiseConfig(
        val q14Noise: MgcLumaNoiseModel.Q14LumaNoise,
        val strength: FloatArray,
        val outlierDistance: FloatArray,
        val revertFactor: FloatArray,
    )

    data class ChromaDenoiseConfig(
        val q14Noise: MgcChromaNoiseModel.Q14ChromaNoise,
        val strength: FloatArray,
        val outlierThreshold: FloatArray,
        val lowFrequencyLog2: Int,
        val chromaMedianFilterType: Int,
    )

    data class GpuDenoiseConfig(
        val whiteBalance: FloatArray,
        val responseOffset: Float,
        val responseCosineOffset: Float,
        val measureMoireEnabled: Boolean,
        val spatialStrengthQ8: ShortArray?,
        val spatialStrengthWidth: Int,
        val spatialStrengthHeight: Int,
        val lensShadingMap: FloatArray?,
        val lensWidth: Int,
        val lensHeight: Int,
        val luma: LumaDenoiseConfig?,
        val chroma: ChromaDenoiseConfig?,
        val lensShadingMapGrid: FloatArray? = null,
        val denoiseExposureGain: Float = 1f,
    )

    /**
     * Prepares all parameters needed to run [GlesMgcDenoise] (luma and/or chroma) for a RAW pass
     * (`SABRE_DEFAULT` for multi-frame merged RAW, or `USER_ADJUSTMENT` for single-frame RAW).
     */
    fun prepareRawGpuDenoiseConfig(
        fullWidth: Int,
        fullHeight: Int,
        outputScale: Float = 1f,
        metadata: RawMetadata,
        sourceIsBayer: Boolean,
        preparedYuvNoiseModel: PreparedYuvNoiseModel? = null,
        applyLensShadingToDenoiseStrength: Boolean = false,
        tuningSnr: Float,
        pass: Pass,
        lumaStrengthScale: Float,
        chromaStrengthScale: Float,
        observedStackNoise: MgcRawStackNoiseObservation? = null,
    ): GpuDenoiseConfig? {
        val finiteLumaScale = DenoiseStrength.clamp(lumaStrengthScale)
        val finiteChromaScale = DenoiseStrength.clamp(chromaStrengthScale)
        val lumaEnabled = finiteLumaScale > 0f
        val chromaEnabled = finiteChromaScale > 0f
        if ((!lumaEnabled && !chromaEnabled) ||
            !outputScale.isFinite() || outputScale <= 0f
        ) {
            return null
        }
        val useSabreModel = pass == Pass.SABRE_DEFAULT
        if (preparedYuvNoiseModel != null && !validPreparedYuvNoise(preparedYuvNoiseModel)) {
            PLog.e(TAG, "MGC denoise config rejected malformed prepared VGN YUV model")
            return null
        }
        val coreTuning = metadata.resolvedPhotonImagingTuning
        val denoiseTuning = coreTuning.denoise
        val activeTuning = if (useSabreModel) denoiseTuning.rawMax else denoiseTuning.singleFrame
        val effectiveLumaScale = finiteLumaScale * activeTuning.lumaStrengthScale
        val effectiveChromaScale = finiteChromaScale * activeTuning.chromaStrengthScale
        val lumaActive = effectiveLumaScale > 0f
        val chromaActive = effectiveChromaScale > 0f
        if (!lumaActive && !chromaActive) {
            return null
        }
        val filterNoiseVarianceScale = activeTuning.filterNoiseVarianceScale
        val frequencyResponse = denoiseTuning.frequencyResponse
        val mergedCorrelation = if (useSabreModel) {
            metadata.mgcDenoiseCorrelation
                ?: FloatArray(128) { coreTuning.noiseModel.defaultSpectrumSeed }
        } else null
        val defaultCorrelation = if (!useSabreModel) {
            FloatArray(128) { SingleImageDenoiseTuning.NOISE_SPECTRUM_SEED }
        } else null
        val lumaCorrelation = preparedYuvNoiseModel?.lumaCorrelation ?: mergedCorrelation ?: defaultCorrelation
        val chromaCorrelation = preparedYuvNoiseModel?.chromaCorrelation ?: mergedCorrelation ?: defaultCorrelation
        if (useSabreModel &&
            ((lumaActive && !validCorrelation(lumaCorrelation)) ||
                (chromaActive && !validCorrelation(chromaCorrelation)))
        ) {
            PLog.e(TAG, "MGC denoise config rejected missing/malformed $pass correlation spectrum")
            return null
        }
        val spatialStrengthMap = metadata.mgcSpatialStrengthMap.takeIf { useSabreModel }
        if (spatialStrengthMap != null &&
            (spatialStrengthMap.width != (fullWidth + 3) / 4 ||
                spatialStrengthMap.height != (fullHeight + 3) / 4)
        ) {
            PLog.e(TAG, "MGC denoise config rejected $pass strength map")
            return null
        }
        val rgbRead: FloatArray
        val rgbShot: FloatArray
        if (preparedYuvNoiseModel != null) {
            rgbRead = FloatArray(3)
            rgbShot = FloatArray(3)
        } else if (useSabreModel && metadata.mgcDenoiseReadNoise != null && metadata.mgcDenoiseShotNoise != null) {
            rgbRead = metadata.mgcDenoiseReadNoise.copyOf()
            rgbShot = metadata.mgcDenoiseShotNoise.copyOf()
            if (!validRgbNoise(rgbRead) || !validRgbNoise(rgbShot) ||
                (rgbRead.none { it > 0f } && rgbShot.none { it > 0f })
            ) {
                return null
            }
        } else {
            val resolvedNoise = resolveUserAdjustmentCameraRgbNoise(metadata) ?: return null
            rgbRead = resolvedNoise.read
            rgbShot = resolvedNoise.shot
        }
        val useLensShadingForStrength =
            (useSabreModel || applyLensShadingToDenoiseStrength) &&
                hasValidLensShadingMap(metadata)
        val rgbWhiteBalance = normalizedRgbWhiteBalance(metadata.whiteBalanceGains)
        val exposureGain = resolveDenoiseExposureGain(metadata)
        val denoiseWhiteBalance = if (exposureGain == 1f) {
            rgbWhiteBalance
        } else {
            FloatArray(3) { rgbWhiteBalance[it] * exposureGain }
        }
        val scaledPreparedYuv = preparedYuvNoiseModel?.withExposureGain(exposureGain)

        val stackObservation = observedStackNoise.takeIf { useSabreModel }
        val effectiveSnr = stackObservation?.snr ?: tuningSnr
        val filterNoiseObservation = stackObservation.takeIf {
            coreTuning.noiseModel.stackDenoiseNoiseSource == PhotonStackDenoiseNoiseSource.OBSERVED
        }
        val lumaConfig = if (lumaActive) {
            val lumaTuning = applyStrengthScale(
                interpolateTuning(effectiveSnr, activeTuning.luma),
                effectiveLumaScale,
            )
            val noise = filterNoiseObservation?.luma ?: MgcLumaNoiseModel.prepareQ14Noise(
                normalizedRgbRead = rgbRead,
                normalizedRgbShot = rgbShot,
                whiteBalance = denoiseWhiteBalance,
                preparedYuv = scaledPreparedYuv,
                lumaCorrelation = lumaCorrelation,
            )
            LumaDenoiseConfig(
                q14Noise = noise.withVarianceScale(filterNoiseVarianceScale),
                strength = lumaTuning.strength,
                outlierDistance = lumaTuning.outlierDistance,
                revertFactor = lumaTuning.revertFactor,
            )
        } else null

        val chromaConfig = if (chromaActive) {
            val chromaTuning = applyStrengthScale(
                interpolateTuning(effectiveSnr, activeTuning.chroma),
                effectiveChromaScale,
            )
            val lowFrequencyLog2 = MgcFinishResolution.resolve(
                cropWidth = fullWidth,
                cropHeight = fullHeight,
                outputWidth = maxOf(1, (fullWidth * outputScale).roundToInt()),
                outputHeight = maxOf(1, (fullHeight * outputScale).roundToInt()),
            ).log2Downsample
            val noise = filterNoiseObservation?.chroma ?: MgcChromaNoiseModel.prepareQ14Noise(
                normalizedRgbRead = rgbRead,
                normalizedRgbShot = rgbShot,
                whiteBalance = denoiseWhiteBalance,
                preparedYuv = scaledPreparedYuv,
                chromaCorrelation = chromaCorrelation,
            )
            ChromaDenoiseConfig(
                q14Noise = noise.withVarianceScale(filterNoiseVarianceScale),
                strength = chromaTuning.strength,
                outlierThreshold = chromaTuning.outlierDistance,
                lowFrequencyLog2 = lowFrequencyLog2,
                chromaMedianFilterType = activeTuning.chromaMedianFilterType,
            )
        } else null

        // Resolve can retain sensor CFA metadata even when its output is linear RGB.
        // V25 requires explicit tuning to run MeasureMoire on that RGB input.
        val measureMoireEnabled = chromaActive && sourceIsBayer &&
            metadata.cfaPattern in RawMetadata.CFA_RGGB..RawMetadata.CFA_BGGR &&
            outputScale == 1f

        return GpuDenoiseConfig(
            whiteBalance = denoiseWhiteBalance,
            responseOffset = frequencyResponse.responseOffset,
            responseCosineOffset = frequencyResponse.cosineOffset,
            measureMoireEnabled = measureMoireEnabled,
            spatialStrengthQ8 = spatialStrengthMap?.q8,
            spatialStrengthWidth = spatialStrengthMap?.width ?: 0,
            spatialStrengthHeight = spatialStrengthMap?.height ?: 0,
            lensShadingMap = metadata.lensShadingMap.takeIf { useLensShadingForStrength },
            lensWidth = if (useLensShadingForStrength) metadata.lensShadingMapWidth else 0,
            lensHeight = if (useLensShadingForStrength) metadata.lensShadingMapHeight else 0,
            luma = lumaConfig,
            chroma = chromaConfig,
            lensShadingMapGrid = metadata.lensShadingMapGrid.takeIf { useLensShadingForStrength },
            denoiseExposureGain = exposureGain,
        )
    }

    /** Prepares parameters for unified GPU luma + chroma denoise on an ISP bitmap. */
    fun prepareBitmapGpuDenoiseConfig(
        fullWidth: Int,
        fullHeight: Int,
        lowFrequencyLog2: Int,
        noiseModel: PreparedYuvNoiseModel,
        spatialStrengthQ8: ShortArray?,
        tuningSnr: Float,
        lumaStrengthScale: Float,
        chromaStrengthScale: Float,
    ): GpuDenoiseConfig? {
        val lumaScale = DenoiseStrength.clamp(lumaStrengthScale)
        val chromaScale = DenoiseStrength.clamp(chromaStrengthScale)
        if (lumaScale <= 0f && chromaScale <= 0f) return null
        check(
            validPreparedYuvNoise(noiseModel) &&
                validCorrelation(noiseModel.lumaCorrelation) &&
                validCorrelation(noiseModel.chromaCorrelation),
        ) {
            "Malformed bitmap MGC noise model"
        }
        val strengthWidth = (fullWidth + 3) / 4
        val strengthHeight = (fullHeight + 3) / 4
        check(spatialStrengthQ8 == null || spatialStrengthQ8.size == strengthWidth * strengthHeight) {
            "Bitmap strength map does not cover ${fullWidth}x$fullHeight"
        }
        val defaultDenoise = PhotonCoreImagingTuning.defaultProfile.denoise
        val singleFrameTuning = defaultDenoise.singleFrame
        val frequencyResponse = defaultDenoise.frequencyResponse
        val whiteBalance = floatArrayOf(1f, 1f, 1f)
        val lumaConfig = if (lumaScale > 0f) {
            val lumaTuning = applyStrengthScale(
                interpolateTuning(tuningSnr, singleFrameTuning.luma),
                lumaScale * singleFrameTuning.lumaStrengthScale,
            )
            LumaDenoiseConfig(
                q14Noise = MgcLumaNoiseModel.prepareQ14Noise(
                    normalizedRgbRead = FloatArray(3),
                    normalizedRgbShot = FloatArray(3),
                    whiteBalance = whiteBalance,
                    preparedYuv = noiseModel,
                    lumaCorrelation = noiseModel.lumaCorrelation,
                ).withVarianceScale(singleFrameTuning.filterNoiseVarianceScale),
                strength = lumaTuning.strength,
                outlierDistance = lumaTuning.outlierDistance,
                revertFactor = lumaTuning.revertFactor,
            )
        } else null
        val chromaConfig = if (chromaScale > 0f) {
            val chromaTuning = applyStrengthScale(
                interpolateTuning(tuningSnr, singleFrameTuning.chroma),
                chromaScale * singleFrameTuning.chromaStrengthScale,
            )
            ChromaDenoiseConfig(
                q14Noise = MgcChromaNoiseModel.prepareQ14Noise(
                    normalizedRgbRead = FloatArray(3),
                    normalizedRgbShot = FloatArray(3),
                    whiteBalance = whiteBalance,
                    preparedYuv = noiseModel,
                    chromaCorrelation = noiseModel.chromaCorrelation,
                ).withVarianceScale(singleFrameTuning.filterNoiseVarianceScale),
                strength = chromaTuning.strength,
                outlierThreshold = chromaTuning.outlierDistance,
                lowFrequencyLog2 = lowFrequencyLog2,
                chromaMedianFilterType = singleFrameTuning.chromaMedianFilterType,
            )
        } else null
        return GpuDenoiseConfig(
            whiteBalance = whiteBalance,
            responseOffset = frequencyResponse.responseOffset,
            responseCosineOffset = frequencyResponse.cosineOffset,
            measureMoireEnabled = false,
            spatialStrengthQ8 = spatialStrengthQ8,
            spatialStrengthWidth = if (spatialStrengthQ8 != null) strengthWidth else 0,
            spatialStrengthHeight = if (spatialStrengthQ8 != null) strengthHeight else 0,
            lensShadingMap = null,
            lensWidth = 0,
            lensHeight = 0,
            luma = lumaConfig,
            chroma = chromaConfig,
        )
    }

    private fun validPreparedYuvNoise(model: PreparedYuvNoiseModel): Boolean =
        validRgbNoise(model.normalizedRead) &&
            model.normalizedLumaShot.isFinite() && model.normalizedLumaShot >= 0f &&
            model.normalizedLumaQuadratic.isFinite() &&
            model.normalizedLumaQuadratic >= 0f &&
            model.normalizedChromaShot.isFinite() && model.normalizedChromaShot >= 0f &&
            model.normalizedChromaQuadratic.isFinite() &&
            model.normalizedChromaQuadratic >= 0f &&
            validCorrelation(model.lumaCorrelation) &&
            validCorrelation(model.chromaCorrelation) &&
            (model.normalizedRead.any { it > 0f } ||
                model.normalizedLumaShot > 0f || model.normalizedLumaQuadratic > 0f ||
                model.normalizedChromaShot > 0f || model.normalizedChromaQuadratic > 0f)

    private fun validCorrelation(correlation: FloatArray?): Boolean =
        correlation?.let { values ->
            values.size == 128 && values.all { it.isFinite() && it >= 0f }
        } == true

    /** Canonical (R, G1, G2, B) normalized Bayer noise used by the MGC render tuning. */
    internal data class CanonicalBayerNoise(
        val shot: FloatArray,
        val read: FloatArray,
    )

    /**
     * The RAW's noise model in canonical Bayer order, or null when it has no usable one.
     * RawMetadata.withFallbackNoiseProfile() supplies the app's calibrated fallback profile
     * before rendering, so a render source always carries a model.
     */
    internal fun resolveCanonicalBayerNoise(metadata: RawMetadata): CanonicalBayerNoise? {
        val rawNoise = when (metadata.noiseProfileLayout) {
            RawNoiseProfileLayout.CAMERA2_CFA ->
                RawNoiseModel.fromCamera2NoiseProfile(metadata.channelNoiseProfile)
            RawNoiseProfileLayout.DNG_RGB ->
                RawNoiseModel.fromDngNoiseProfile(metadata.channelNoiseProfile)
            RawNoiseProfileLayout.CANONICAL_BAYER ->
                if (metadata.channelNoiseProfile.size < 8) {
                    RawNoiseModel.EMPTY
                } else {
                    RawNoiseModel.fromCanonicalBayerChannels(
                        shotNoise = FloatArray(4) { metadata.channelNoiseProfile[it * 2] },
                        readNoise = FloatArray(4) { metadata.channelNoiseProfile[it * 2 + 1] },
                    )
                }
            RawNoiseProfileLayout.NONE -> RawNoiseModel.EMPTY
        }
        val shot = rawNoise.normalizedShotNoiseForShader(metadata.cfaPattern)
        val read = rawNoise.normalizedReadNoiseForShader(metadata.cfaPattern)
        val usable = shot.all { it.isFinite() && it >= 0f } &&
            read.all { it.isFinite() && it >= 0f } &&
            (shot.any { it > 0f } || read.any { it > 0f })
        return if (usable) CanonicalBayerNoise(shot = shot, read = read) else null
    }

    internal fun resolveUserAdjustmentCameraRgbNoise(
        metadata: RawMetadata,
    ): NormalizedCameraRgbNoise? {
        val bayer = resolveCanonicalBayerNoise(metadata) ?: return null
        return NormalizedCameraRgbNoise(
            read = RawNoiseModel.bayerNoiseModelToRgb(bayer.read),
            shot = RawNoiseModel.bayerNoiseModelToRgb(bayer.shot),
        )
    }

    private fun hasValidLensShadingMap(metadata: RawMetadata): Boolean {
        val map = metadata.lensShadingMap ?: return false
        val expectedSize = metadata.lensShadingMapWidth.toLong() *
            metadata.lensShadingMapHeight.toLong() * 4L
        return metadata.lensShadingMapWidth > 0 && metadata.lensShadingMapHeight > 0 &&
            expectedSize in 1L..Int.MAX_VALUE.toLong() && map.size == expectedSize.toInt() &&
            map.all { it.isFinite() && it > 0f }
    }

    private fun PreparedYuvNoiseModel.withExposureGain(gain: Float): PreparedYuvNoiseModel {
        if (gain == 1f) return this
        val gainSq = gain * gain
        return copy(
            normalizedRead = FloatArray(normalizedRead.size) { normalizedRead[it] * gainSq },
            normalizedLumaShot = normalizedLumaShot * gain,
            normalizedChromaShot = normalizedChromaShot * gain,
        )
    }

    private fun MgcLumaNoiseModel.Q14LumaNoise.withVarianceScale(scale: Float) =
        if (scale == 1f) this else copy(read = read * scale, shot = shot * scale, quadratic = quadratic * scale)

    private fun MgcChromaNoiseModel.Q14ChromaNoise.withVarianceScale(scale: Float) =
        if (scale == 1f) this else copy(
            read = FloatArray(read.size) { read[it] * scale },
            sharedShot = sharedShot * scale,
            sharedQuadratic = sharedQuadratic * scale,
        )

    internal fun applyStrengthScale(tuning: Tuning, scale: Float): Tuning =
        if (scale == 1f) tuning else tuning.copy(
            strength = FloatArray(tuning.strength.size) { tuning.strength[it] * scale },
        )

    /**
     * Applies the fixed single-image controls to the three independent denoise fields:
     * strength, revert factor (detail reconstruction), and outlier distance.
     */
    internal fun applyCoreDenoiseScales(
        tuning: Tuning,
        globalStrengthScale: Float,
        strengthLevelScales: FloatArray,
        revertLevelScales: FloatArray,
        outlierLevelScales: FloatArray,
    ): Tuning {
        val levelCount = tuning.strength.size
        require(tuning.revertFactor.size == levelCount && tuning.outlierDistance.size == levelCount)
        require(
            strengthLevelScales.size == levelCount &&
                revertLevelScales.size == levelCount &&
                outlierLevelScales.size == levelCount,
        ) { "Denoise control count does not match the tuning level count" }
        require(
            globalStrengthScale.isFinite() &&
                strengthLevelScales.all(Float::isFinite) &&
                revertLevelScales.all(Float::isFinite) &&
                outlierLevelScales.all(Float::isFinite),
        ) { "Denoise control is not finite" }
        return Tuning(
            strength = FloatArray(levelCount) { index ->
                tuning.strength[index] * globalStrengthScale * strengthLevelScales[index]
            },
            revertFactor = FloatArray(levelCount) { index ->
                tuning.revertFactor[index] * revertLevelScales[index]
            },
            outlierDistance = FloatArray(levelCount) { index ->
                tuning.outlierDistance[index] * outlierLevelScales[index]
            },
        )
    }

    private fun validRgbNoise(values: FloatArray): Boolean =
        values.size == 3 && values.all { it.isFinite() && it >= 0f }

    /**
     * MGC's BayerRawToYuv/RgbRawToYuv boundary applies channel gains before
     * denoising. Spatial/VGN exports un-white-balanced camera RGB for Linear
     * DNG, so the denoiser enters that same working domain and removes
     * the gains again after YUV -> RGB.
     */
    internal fun normalizedRgbWhiteBalance(gains: FloatArray): FloatArray {
        fun safeGain(index: Int, fallback: Float): Float {
            val value = gains.getOrElse(index) { fallback }
            return value.takeIf { it.isFinite() && it > 0f } ?: fallback
        }
        val greenEven = safeGain(1, 1f)
        val greenOdd = safeGain(2, greenEven)
        val green = (0.5f * (greenEven + greenOdd))
            .takeIf { it.isFinite() && it > 0f }
            ?: 1f
        return floatArrayOf(
            (safeGain(0, green) / green).coerceIn(1e-3f, 64f),
            1f,
            (safeGain(3, green) / green).coerceIn(1e-3f, 64f),
        )
    }

    /** Exact upper-bound clamp and linear SNR interpolation from libgcastartup.so+0x33ec5d4. */
    internal fun interpolateTuning(
        snr: Float,
        points: List<PhotonDenoisePoint>,
    ): Tuning {
        val finiteSnr = snr.takeIf { it.isFinite() && it >= 0f }
            ?: points.first().snr
        val upperIndex = points.indexOfFirst { it.snr > finiteSnr }
        if (upperIndex < 0) return points.last().toTuning()
        if (upperIndex == 0) return points.first().toTuning()
        val lower = points[upperIndex - 1]
        val upper = points[upperIndex]
        val amount = (
            (finiteSnr - lower.snr) /
                (upper.snr - lower.snr)
            ).coerceIn(0f, 1f)
        val lowerAmount = 1f - amount
        fun interpolate(
            first: List<Float>,
            second: List<Float>,
        ): FloatArray = FloatArray(5) { index ->
            // libgcastartup 0x54b3794..0x54b37ac: two FMULs, then FADD (not FMADD).
            lowerAmount * first[index] + second[index] * amount
        }
        return Tuning(
            strength = interpolate(
                lower.strength,
                upper.strength,
            ),
            revertFactor = interpolate(
                lower.revertFactor,
                upper.revertFactor,
            ),
            outlierDistance = interpolate(
                lower.outlierDistance,
                upper.outlierDistance,
            ),
        )
    }

    private fun PhotonDenoisePoint.toTuning(): Tuning = Tuning(
        strength.toFloatArray(),
        revertFactor.toFloatArray(),
        outlierDistance.toFloatArray(),
    )
}
