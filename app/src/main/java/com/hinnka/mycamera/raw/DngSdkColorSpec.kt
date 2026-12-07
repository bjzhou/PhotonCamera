package com.hinnka.mycamera.raw

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt

internal object DngSdkColorSpec {
    private const val EPSILON = 1e-6f
    private const val D50_X = 0.3457f
    private const val D50_Y = 0.3585f

    private val PCS_TO_XYZ = floatArrayOf(0.9642957f, 1.0f, 0.8251046f)
    private val IDENTITY_3X3 = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    )

    private data class PreparedProfile(
        val temperature1: Float,
        val temperature2: Float,
        val colorMatrix1: FloatArray,
        val colorMatrix2: FloatArray,
        val forwardMatrix1: FloatArray?,
        val forwardMatrix2: FloatArray?,
        val cameraCalibration1: FloatArray,
        val cameraCalibration2: FloatArray,
        val analogBalance: FloatArray
    )

    private data class MatrixForWhite(
        val colorMatrix: FloatArray,
        val forwardMatrix: FloatArray?,
        val cameraCalibration: FloatArray
    )

    data class CaptureColor(
        val cameraToWorking: FloatArray?,
        val cameraWhite: FloatArray?,
        val whiteXy: FloatArray,
    )

    /** Derives all color fields of a Camera2 frame from one white point solution. */
    fun resolveCaptureColor(
        calibration: RawCameraCalibration,
        whiteBalanceGains: FloatArray,
        workingColorSpace: ColorSpace,
    ): CaptureColor? {
        val prepared = prepareProfile(
            colorMatrix1 = calibration.colorMatrix1,
            colorMatrix2 = calibration.colorMatrix2,
            forwardMatrix1 = calibration.forwardMatrix1,
            forwardMatrix2 = calibration.forwardMatrix2,
            calibrationIlluminant1 = calibration.calibrationIlluminant1,
            calibrationIlluminant2 = calibration.calibrationIlluminant2,
            analogBalance = calibration.analogBalance,
            cameraCalibration1 = calibration.cameraCalibration1,
            cameraCalibration2 = calibration.cameraCalibration2,
        ) ?: return null
        val whiteXy = neutralToXy(prepared, cameraNeutralFromWb(whiteBalanceGains)) ?: return null
        val matrices = findXyzToCamera(prepared, whiteXy)
        val cameraWhite = cameraWhiteForWhite(matrices.colorMatrix, whiteXy)
        val cameraToPcs = cameraWhite?.let { cameraToPcsForWhite(prepared, whiteXy, matrices, it) }
        val cameraToWorking = cameraToPcs?.let { toWorkingMatrix(it, workingColorSpace) }
        return CaptureColor(cameraToWorking, cameraWhite, whiteXy)
    }

    /** Maps a Planckian scene white to the calibrated sensor response. */
    class TemperatureCalibration(calibration: RawCameraCalibration) {
        private val profile = prepareProfile(
            colorMatrix1 = calibration.colorMatrix1,
            colorMatrix2 = calibration.colorMatrix2,
            forwardMatrix1 = null,
            forwardMatrix2 = null,
            calibrationIlluminant1 = calibration.calibrationIlluminant1,
            calibrationIlluminant2 = calibration.calibrationIlluminant2,
            analogBalance = calibration.analogBalance,
            cameraCalibration1 = calibration.cameraCalibration1,
            cameraCalibration2 = calibration.cameraCalibration2,
        )

        fun cameraNeutralForTemperature(kelvin: Int): FloatArray? {
            val profile = profile ?: return null
            val whiteXyz = planckianWhiteXy(kelvin)?.let(::xyToXyz) ?: return null
            val xyzToCamera = findXyzToCamera(profile, kelvin.toFloat()).colorMatrix
            val neutral = multiplyMatrixVector(xyzToCamera, whiteXyz)
            if (neutral.any { !it.isFinite() || it <= 0f }) return null
            val brightestChannel = neutral.maxOrNullValue()
            return FloatArray(neutral.size) { neutral[it] / brightestChannel }
        }
    }

    /**
     * Resolves source color metadata from the profile and as-shot gains stored in the DNG.
     * Replacing only the gains leaves Camera2's old white/CCT and lens calibration behind;
     * equivalent-camera engines then use a different color transform after reopening the file.
     * A selected creative DCP must never be supplied as the source profile here.
     */
    fun resolveSourceMetadata(
        profile: DcpProfile,
        metadata: RawMetadata,
        workingColorSpace: ColorSpace,
    ): RawMetadata? {
        val whiteXy = whiteXyForProfile(profile, metadata)
        if (!profile.isForwardOnly() && whiteXy == null) return null
        val temperature = whiteXy?.let(::colorTemperatureForXy)
        val matrix = computeCameraToWorkingMatrix(profile, metadata, workingColorSpace) ?: return null
        val white = computeCameraWhite(profile, metadata) ?: return null
        return metadata.copy(
            colorCorrectionMatrix = matrix,
            cameraWhite = white,
            whitePointXy = whiteXy,
            colorTemperature = temperature,
            cameraCalibration = RawCameraCalibration.fromProfile(profile),
        )
    }

    fun computeCameraToWorkingMatrix(
        profile: DcpProfile,
        metadata: RawMetadata,
        workingColorSpace: ColorSpace
    ): FloatArray? {
        if (profile.isForwardOnly()) {
            val matrices = forwardOnlyMatrices(profile, whiteXyForProfile(profile, metadata)) ?: return null
            val cameraWhite = computeCameraWhite(profile, metadata) ?: return null
            val individualToReference = invertMatrix3x3(multiplyMatrix3x3(
                diagonalMatrix(profile.analogBalance.validVectorOrDefault()), matrices.second,
            )) ?: return null
            val referenceWhite = multiplyMatrixVector(individualToReference, cameraWhite)
            if (referenceWhite.any { !it.isFinite() || it <= EPSILON }) return null
            // dng_color_spec::SetWhiteXY, with AsShotNeutral supplying camera white
            // directly when CM is absent. FM is never treated as XYZ-to-camera.
            val cameraToPcs = multiplyMatrix3x3(multiplyMatrix3x3(
                matrices.first, diagonalMatrix(referenceWhite.map { 1f / it }.toFloatArray()),
            ), individualToReference)
            return toWorkingMatrix(cameraToPcs, workingColorSpace)
        }
        return computeCameraToWorkingMatrix(
            colorMatrix1 = profile.colorMatrix1,
            colorMatrix2 = profile.colorMatrix2,
            forwardMatrix1 = profile.forwardMatrix1,
            forwardMatrix2 = profile.forwardMatrix2,
            calibrationIlluminant1 = profile.calibrationIlluminant1,
            calibrationIlluminant2 = profile.calibrationIlluminant2,
            whiteBalanceGains = metadata.whiteBalanceGains,
            workingColorSpace = workingColorSpace,
            analogBalance = profile.analogBalance,
            cameraCalibration1 = profile.cameraCalibration1,
            cameraCalibration2 = profile.cameraCalibration2
        )
    }

    fun computeCameraWhite(
        profile: DcpProfile,
        metadata: RawMetadata
    ): FloatArray? {
        if (profile.isForwardOnly()) {
            val neutral = cameraNeutralFromWb(metadata.whiteBalanceGains)
            val scale = neutral.maxOrNullValue()
            return neutral.map { (it / scale).coerceIn(0.001f, 1f) }.toFloatArray()
        }
        return computeCameraWhite(
            colorMatrix1 = profile.colorMatrix1,
            colorMatrix2 = profile.colorMatrix2,
            forwardMatrix1 = profile.forwardMatrix1,
            forwardMatrix2 = profile.forwardMatrix2,
            calibrationIlluminant1 = profile.calibrationIlluminant1,
            calibrationIlluminant2 = profile.calibrationIlluminant2,
            whiteBalanceGains = metadata.whiteBalanceGains,
            analogBalance = profile.analogBalance,
            cameraCalibration1 = profile.cameraCalibration1,
            cameraCalibration2 = profile.cameraCalibration2
        )
    }

    /**
     * Colorimetric transform of neutral-normalized, white-balanced camera RGB.
     * Uses the supplied scene white for both dual-illuminant matrix interpolation and
     * chromatic adaptation. CameraWhite is factored out of CameraToPCS, so neutral
     * (1,1,1) maps to the working-space white without baking another camera's WB in.
     */
    fun computeWhiteBalancedCameraToWorkingMatrix(
        profile: DcpProfile,
        whiteXy: FloatArray,
        workingColorSpace: ColorSpace,
    ): FloatArray? {
        if (whiteXy.size != 2 || whiteXy.any { !it.isFinite() || it <= 0f } ||
            whiteXy.sum() >= 1f) return null
        if (profile.isForwardOnly()) {
            return computeReferenceCameraToWorkingMatrix(profile, whiteXy, workingColorSpace)
        }
        val prepared = prepareProfile(
            profile.colorMatrix1, profile.colorMatrix2,
            profile.forwardMatrix1, profile.forwardMatrix2,
            profile.calibrationIlluminant1, profile.calibrationIlluminant2,
            profile.analogBalance, profile.cameraCalibration1, profile.cameraCalibration2,
        ) ?: return null
        val matrices = findXyzToCamera(prepared, whiteXy)
        val cameraWhite = cameraWhiteForWhite(matrices.colorMatrix, whiteXy) ?: return null
        val cameraToPcs = cameraToPcsForWhite(prepared, whiteXy, matrices, cameraWhite) ?: return null
        return toWorkingMatrix(cameraToPcs, workingColorSpace)?.also { matrix ->
            for (row in 0..2) for (column in 0..2) {
                matrix[row * 3 + column] *= cameraWhite[column]
            }
        }
    }

    fun computeCameraToWorkingMatrix(
        colorMatrix1: FloatArray?,
        colorMatrix2: FloatArray?,
        forwardMatrix1: FloatArray?,
        forwardMatrix2: FloatArray?,
        calibrationIlluminant1: Int,
        calibrationIlluminant2: Int,
        whiteBalanceGains: FloatArray,
        workingColorSpace: ColorSpace,
        analogBalance: FloatArray? = null,
        cameraCalibration1: FloatArray? = null,
        cameraCalibration2: FloatArray? = null
    ): FloatArray? {
        val cameraToPcs = computeCameraToPcsD50(
            colorMatrix1 = colorMatrix1,
            colorMatrix2 = colorMatrix2,
            forwardMatrix1 = forwardMatrix1,
            forwardMatrix2 = forwardMatrix2,
            calibrationIlluminant1 = calibrationIlluminant1,
            calibrationIlluminant2 = calibrationIlluminant2,
            whiteBalanceGains = whiteBalanceGains,
            analogBalance = analogBalance,
            cameraCalibration1 = cameraCalibration1,
            cameraCalibration2 = cameraCalibration2
        ) ?: return null
        return toWorkingMatrix(cameraToPcs, workingColorSpace)
    }

    fun computeCameraWhite(
        colorMatrix1: FloatArray?,
        colorMatrix2: FloatArray?,
        forwardMatrix1: FloatArray?,
        forwardMatrix2: FloatArray?,
        calibrationIlluminant1: Int,
        calibrationIlluminant2: Int,
        whiteBalanceGains: FloatArray,
        analogBalance: FloatArray? = null,
        cameraCalibration1: FloatArray? = null,
        cameraCalibration2: FloatArray? = null
    ): FloatArray? {
        val prepared = prepareProfile(
            colorMatrix1 = colorMatrix1,
            colorMatrix2 = colorMatrix2,
            forwardMatrix1 = forwardMatrix1,
            forwardMatrix2 = forwardMatrix2,
            calibrationIlluminant1 = calibrationIlluminant1,
            calibrationIlluminant2 = calibrationIlluminant2,
            analogBalance = analogBalance,
            cameraCalibration1 = cameraCalibration1,
            cameraCalibration2 = cameraCalibration2
        ) ?: return null

        val whiteXy = neutralToXy(prepared, cameraNeutralFromWb(whiteBalanceGains)) ?: return null
        return cameraWhiteForWhite(findXyzToCamera(prepared, whiteXy).colorMatrix, whiteXy)
    }

    fun computeWhiteXy(
        colorMatrix1: FloatArray?,
        colorMatrix2: FloatArray?,
        forwardMatrix1: FloatArray?,
        forwardMatrix2: FloatArray?,
        calibrationIlluminant1: Int,
        calibrationIlluminant2: Int,
        whiteBalanceGains: FloatArray,
        analogBalance: FloatArray? = null,
        cameraCalibration1: FloatArray? = null,
        cameraCalibration2: FloatArray? = null
    ): FloatArray? {
        val prepared = prepareProfile(
            colorMatrix1 = colorMatrix1,
            colorMatrix2 = colorMatrix2,
            forwardMatrix1 = forwardMatrix1,
            forwardMatrix2 = forwardMatrix2,
            calibrationIlluminant1 = calibrationIlluminant1,
            calibrationIlluminant2 = calibrationIlluminant2,
            analogBalance = analogBalance,
            cameraCalibration1 = cameraCalibration1,
            cameraCalibration2 = cameraCalibration2
        ) ?: return null
        return neutralToXy(prepared, cameraNeutralFromWb(whiteBalanceGains))
    }

    fun colorTemperatureForXy(whiteXy: FloatArray): Float? {
        if (whiteXy.size < 2 ||
            whiteXy[0] <= 0f ||
            whiteXy[1] <= 0f ||
            !whiteXy[0].isFinite() ||
            !whiteXy[1].isFinite()
        ) {
            return null
        }
        return temperatureForXy(whiteXy).takeIf { it.isFinite() && it > 0f }
    }

    fun computeCameraToPcsD50(
        colorMatrix1: FloatArray?,
        colorMatrix2: FloatArray?,
        forwardMatrix1: FloatArray?,
        forwardMatrix2: FloatArray?,
        calibrationIlluminant1: Int,
        calibrationIlluminant2: Int,
        whiteBalanceGains: FloatArray,
        analogBalance: FloatArray? = null,
        cameraCalibration1: FloatArray? = null,
        cameraCalibration2: FloatArray? = null
    ): FloatArray? {
        val prepared = prepareProfile(
            colorMatrix1 = colorMatrix1,
            colorMatrix2 = colorMatrix2,
            forwardMatrix1 = forwardMatrix1,
            forwardMatrix2 = forwardMatrix2,
            calibrationIlluminant1 = calibrationIlluminant1,
            calibrationIlluminant2 = calibrationIlluminant2,
            analogBalance = analogBalance,
            cameraCalibration1 = cameraCalibration1,
            cameraCalibration2 = cameraCalibration2
        ) ?: return null

        val whiteXy = neutralToXy(prepared, cameraNeutralFromWb(whiteBalanceGains)) ?: return null
        val matrices = findXyzToCamera(prepared, whiteXy)
        val cameraWhite = cameraWhiteForWhite(matrices.colorMatrix, whiteXy) ?: return null
        return cameraToPcsForWhite(prepared, whiteXy, matrices, cameraWhite)
    }

    /** Build a single-illuminant DNG calibration for this capture's ISP color transform. */
    fun deriveIspColorMatrices(
        cameraToLinearSrgb: FloatArray,
        neutral: FloatArray,
        sceneWhiteXy: FloatArray?,
    ): Pair<FloatArray, FloatArray>? {
        val pcsToSrgb = computeXyzD50ToGamut(ColorSpace.SRGB) ?: return null
        val srgbToPcs = invertMatrix3x3(pcsToSrgb) ?: return null
        // Android already applies the gains before its CCM. DNG applies them via AsShotNeutral.
        val forward = normalizeForwardMatrix(multiplyMatrix3x3(srgbToPcs, cameraToLinearSrgb))
        val pcsToWhiteBalancedCamera = invertMatrix3x3(forward) ?: return null
        val white = sceneWhiteXy?.takeIf {
            it.size == 2 && it.all { value -> value.isFinite() && value > 0f } && it.sum() < 1f
        } ?: ColorSpace.SRGB.whitePoint
        val sceneToPcs = mapWhiteMatrix(white, floatArrayOf(D50_X, D50_Y))
        // Reconstruct XYZ-to-camera so it maps the scene white to the same raw neutral.
        val color = multiplyMatrix3x3(
            diagonalMatrix(neutral), multiplyMatrix3x3(pcsToWhiteBalancedCamera, sceneToPcs),
        )
        return normalizeColorMatrix(color) to forward
    }

    fun whiteXyForProfile(profile: DcpProfile, metadata: RawMetadata): FloatArray? {
        if (profile.isForwardOnly()) {
            // FM maps neutral to D50 after WB: it cannot recover the scene illuminant.
            return metadata.whitePointXy?.takeIf {
                it.size == 2 && it.all { value -> value.isFinite() && value > 0f } && it.sum() < 1f
            }?.copyOf()
        }
        val prepared = prepareProfile(
            colorMatrix1 = profile.colorMatrix1,
            colorMatrix2 = profile.colorMatrix2,
            forwardMatrix1 = profile.forwardMatrix1,
            forwardMatrix2 = profile.forwardMatrix2,
            calibrationIlluminant1 = profile.calibrationIlluminant1,
            calibrationIlluminant2 = profile.calibrationIlluminant2,
            analogBalance = profile.analogBalance,
            cameraCalibration1 = profile.cameraCalibration1,
            cameraCalibration2 = profile.cameraCalibration2
        ) ?: return null
        return neutralToXy(prepared, cameraNeutralFromWb(metadata.whiteBalanceGains))
    }

    private fun DcpProfile.isForwardOnly(): Boolean =
        colorMatrix1 == null && colorMatrix2 == null &&
            (forwardMatrix1 != null || forwardMatrix2 != null)

    /** Matrix from WB reference-camera RGB for ForwardMatrix-only sources. */
    fun computeReferenceCameraToWorkingMatrix(
        profile: DcpProfile, whiteXy: FloatArray?, workingColorSpace: ColorSpace,
    ): FloatArray? {
        val forward = forwardOnlyMatrices(profile, whiteXy)?.first ?: return null
        return multiplyMatrix3x3(computeXyzD50ToGamut(workingColorSpace) ?: return null, forward)
    }

    /**
     * The FM/CameraCalibration part of dng_color_spec::FindXYZtoCamera_SingleOrDual.
     * Adobe's full profile validator requires CM; this extension accepts FM-only data
     * with an independently supplied scene white, without inventing a ColorMatrix.
     */
    private fun forwardOnlyMatrices(profile: DcpProfile, whiteXy: FloatArray?): Pair<FloatArray, FloatArray>? {
        val first = profile.forwardMatrix1.validMatrixOrNull()?.let(::normalizeForwardMatrix)
        val second = profile.forwardMatrix2.validMatrixOrNull()?.let(::normalizeForwardMatrix)
        if (first == null && second == null) return null
        val temp1 = illuminantToTemperature(profile.calibrationIlluminant1)
        val temp2 = illuminantToTemperature(profile.calibrationIlluminant2)
        val dual = temp1 > 0f && temp2 > 0f && abs(temp1 - temp2) >= EPSILON &&
            ((first != null && second != null) ||
                (profile.cameraCalibration1 != null && profile.cameraCalibration2 != null))
        val weight = if (dual) {
            hueSatWeightForWhite(profile.calibrationIlluminant1, profile.calibrationIlluminant2,
                whiteXy ?: return null)
        } else if (first == null) 0f else 1f
        val forward = interpolateOptionalMatrix(first, second, weight) ?: return null
        val calibration = interpolateMatrix(profile.cameraCalibration1.validMatrixOrIdentity(),
            profile.cameraCalibration2.validMatrixOrIdentity(), weight)
        return forward to calibration
    }

    fun hueSatWeightForWhite(illuminant1: Int, illuminant2: Int, whiteXy: FloatArray): Float {
        var temperature1 = illuminantToTemperature(illuminant1)
        var temperature2 = illuminantToTemperature(illuminant2)
        if (temperature1 <= 0f || temperature2 <= 0f || abs(temperature1 - temperature2) < EPSILON) {
            return 1f
        }

        val reverseOrder = temperature1 > temperature2
        if (reverseOrder) {
            val temp = temperature1
            temperature1 = temperature2
            temperature2 = temp
        }

        val whiteTemperature = temperatureForXy(whiteXy)
        val weight = when {
            whiteTemperature <= temperature1 -> 1f
            whiteTemperature >= temperature2 -> 0f
            else -> {
                val inverseWhite = 1f / whiteTemperature
                ((inverseWhite - (1f / temperature2)) / ((1f / temperature1) - (1f / temperature2)))
                    .coerceIn(0f, 1f)
            }
        }
        return if (reverseOrder) 1f - weight else weight
    }

    fun computeXyzD50ToGamut(colorSpace: ColorSpace): FloatArray? {
        val xr = colorSpace.xr
        val yr = colorSpace.yr
        val xg = colorSpace.xg
        val yg = colorSpace.yg
        val xb = colorSpace.xb
        val yb = colorSpace.yb
        val xw = colorSpace.xw
        val yw = colorSpace.yw
        if (listOf(xr, yr, xg, yg, xb, yb, xw, yw).any { !it.isFinite() || abs(it) < EPSILON }) {
            return null
        }

        val scaleMatrix = floatArrayOf(
            xr / yr, xg / yg, xb / yb,
            1f, 1f, 1f,
            (1f - xr - yr) / yr, (1f - xg - yg) / yg, (1f - xb - yb) / yb
        )
        val inverseScale = invertMatrix3x3(scaleMatrix) ?: return null
        val whiteXyz = floatArrayOf(xw / yw, 1f, (1f - xw - yw) / yw)
        val sr = dotRow(inverseScale, 0, whiteXyz)
        val sg = dotRow(inverseScale, 1, whiteXyz)
        val sb = dotRow(inverseScale, 2, whiteXyz)

        val gamutToXyzNative = floatArrayOf(
            scaleMatrix[0] * sr, scaleMatrix[1] * sg, scaleMatrix[2] * sb,
            scaleMatrix[3] * sr, scaleMatrix[4] * sg, scaleMatrix[5] * sb,
            scaleMatrix[6] * sr, scaleMatrix[7] * sg, scaleMatrix[8] * sb
        )

        val isD50WhitePoint = abs(xw - D50_X) < 0.002f && abs(yw - D50_Y) < 0.002f
        val gamutToXyzD50 = if (isD50WhitePoint) {
            gamutToXyzNative
        } else {
            multiplyMatrix3x3(BRADFORD_D65_TO_D50, gamutToXyzNative)
        }
        return invertMatrix3x3(gamutToXyzD50)
    }

    fun multiplyMatrix3x3(left: FloatArray, right: FloatArray): FloatArray {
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

    fun invertMatrix3x3(matrix: FloatArray): FloatArray? {
        if (matrix.size != 9 || matrix.any { !it.isFinite() }) return null
        val det =
            matrix[0] * (matrix[4] * matrix[8] - matrix[5] * matrix[7]) -
                matrix[1] * (matrix[3] * matrix[8] - matrix[5] * matrix[6]) +
                matrix[2] * (matrix[3] * matrix[7] - matrix[4] * matrix[6])
        if (abs(det) < 1e-12f || !det.isFinite()) return null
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

    private fun prepareProfile(
        colorMatrix1: FloatArray?,
        colorMatrix2: FloatArray?,
        forwardMatrix1: FloatArray?,
        forwardMatrix2: FloatArray?,
        calibrationIlluminant1: Int,
        calibrationIlluminant2: Int,
        analogBalance: FloatArray?,
        cameraCalibration1: FloatArray?,
        cameraCalibration2: FloatArray?
    ): PreparedProfile? {
        var matrix1 = colorMatrix1.validMatrixOrNull()
        var matrix2 = colorMatrix2.validMatrixOrNull()
        val promoteSecond = matrix1 == null && matrix2 != null
        var illuminant1 = calibrationIlluminant1
        var illuminant2 = calibrationIlluminant2
        if (matrix1 == null && matrix2 != null) {
            matrix1 = matrix2
            matrix2 = null
            illuminant1 = illuminant2
        }
        matrix1 ?: return null

        val analog = analogBalance.validVectorOrDefault()
        val calibration1 = (if (promoteSecond) cameraCalibration2 else cameraCalibration1).validMatrixOrIdentity()
        val calibration2 = cameraCalibration2.validMatrixOrIdentity()
        val analogMatrix = diagonalMatrix(analog)

        var temperature1 = illuminantToTemperature(illuminant1)
        var temperature2 = illuminantToTemperature(illuminant2)
        var preparedColor1 = applyCameraCalibration(normalizeColorMatrix(matrix1), calibration1, analogMatrix)
        var preparedForward1 = (if (promoteSecond) forwardMatrix2 else forwardMatrix1)
            .validMatrixOrNull()?.let(::normalizeForwardMatrix)
        var preparedCalibration1 = calibration1

        var preparedColor2 = matrix2?.let {
            applyCameraCalibration(normalizeColorMatrix(it), calibration2, analogMatrix)
        }
        var preparedForward2 = forwardMatrix2.validMatrixOrNull()?.let(::normalizeForwardMatrix)
        var preparedCalibration2 = calibration2

        if (preparedColor2 == null || temperature1 <= 0f || temperature2 <= 0f || abs(temperature1 - temperature2) < EPSILON) {
            temperature1 = 5000f
            temperature2 = 5000f
            preparedColor2 = preparedColor1
            preparedForward2 = preparedForward1
            preparedCalibration2 = preparedCalibration1
        } else if (temperature1 > temperature2) {
            val tempTemperature = temperature1
            temperature1 = temperature2
            temperature2 = tempTemperature

            val tempColor = preparedColor1
            preparedColor1 = preparedColor2
            preparedColor2 = tempColor

            val tempForward = preparedForward1
            preparedForward1 = preparedForward2
            preparedForward2 = tempForward

            val tempCalibration = preparedCalibration1
            preparedCalibration1 = preparedCalibration2
            preparedCalibration2 = tempCalibration
        }

        return PreparedProfile(
            temperature1 = temperature1,
            temperature2 = temperature2,
            colorMatrix1 = preparedColor1,
            colorMatrix2 = preparedColor2,
            forwardMatrix1 = preparedForward1,
            forwardMatrix2 = preparedForward2,
            cameraCalibration1 = preparedCalibration1,
            cameraCalibration2 = preparedCalibration2,
            analogBalance = analog
        )
    }

    private fun toWorkingMatrix(cameraToPcs: FloatArray, workingColorSpace: ColorSpace): FloatArray? {
        val xyzToWorking = computeXyzD50ToGamut(workingColorSpace) ?: return null
        return multiplyMatrix3x3(xyzToWorking, cameraToPcs)
    }

    private fun cameraToPcsForWhite(
        profile: PreparedProfile,
        whiteXy: FloatArray,
        matrices: MatrixForWhite,
        cameraWhite: FloatArray,
    ): FloatArray? {
        val forwardMatrix = matrices.forwardMatrix
        if (forwardMatrix != null) {
            val individualToReference = invertMatrix3x3(
                multiplyMatrix3x3(diagonalMatrix(profile.analogBalance), matrices.cameraCalibration)
            ) ?: return null
            val referenceCameraWhite = multiplyMatrixVector(individualToReference, cameraWhite)
            if (referenceCameraWhite.any { it <= EPSILON || !it.isFinite() }) {
                return null
            }
            val inverseWhite = diagonalMatrix(floatArrayOf(
                1f / referenceCameraWhite[0],
                1f / referenceCameraWhite[1],
                1f / referenceCameraWhite[2]
            ))
            return multiplyMatrix3x3(multiplyMatrix3x3(forwardMatrix, inverseWhite), individualToReference)
        }

        val pcsToCamera = multiplyMatrix3x3(
            matrices.colorMatrix,
            mapWhiteMatrix(floatArrayOf(D50_X, D50_Y), whiteXy)
        )
        val pcsWhite = multiplyMatrixVector(pcsToCamera, PCS_TO_XYZ)
        val scale = 1f / pcsWhite.maxOrNullValue().coerceAtLeast(EPSILON)
        for (index in pcsToCamera.indices) {
            pcsToCamera[index] *= scale
        }
        return invertMatrix3x3(pcsToCamera)
    }

    private fun cameraWhiteForWhite(colorMatrix: FloatArray, whiteXy: FloatArray): FloatArray? {
        val whiteXyz = xyToXyz(whiteXy) ?: return null
        val cameraWhite = multiplyMatrixVector(colorMatrix, whiteXyz)
        val whiteScale = 1f / cameraWhite.maxOrNullValue().coerceAtLeast(EPSILON)
        for (index in cameraWhite.indices) {
            cameraWhite[index] = (cameraWhite[index] * whiteScale).coerceIn(0.001f, 1f)
        }
        return cameraWhite
    }

    private fun neutralToXy(profile: PreparedProfile, neutral: FloatArray): FloatArray? {
        var last = floatArrayOf(D50_X, D50_Y)
        repeat(30) { pass ->
            val xyzToCamera = findXyzToCamera(profile, last).colorMatrix
            val cameraToXyz = invertMatrix3x3(xyzToCamera) ?: return null
            val nextXyz = multiplyMatrixVector(cameraToXyz, neutral)
            val next = xyzToXy(nextXyz) ?: return null
            if (abs(next[0] - last[0]) + abs(next[1] - last[1]) < 1e-7f) {
                return next
            }
            if (pass == 29) {
                next[0] = (last[0] + next[0]) * 0.5f
                next[1] = (last[1] + next[1]) * 0.5f
                return next
            }
            last = next
        }
        return last
    }

    private fun findXyzToCamera(profile: PreparedProfile, whiteXy: FloatArray): MatrixForWhite =
        findXyzToCamera(profile, temperatureForXy(whiteXy))

    private fun findXyzToCamera(profile: PreparedProfile, whiteTemperature: Float): MatrixForWhite {
        val weight = when {
            whiteTemperature <= profile.temperature1 -> 1f
            whiteTemperature >= profile.temperature2 -> 0f
            abs(profile.temperature1 - profile.temperature2) < EPSILON -> 1f
            else -> {
                val inverseWhite = 1f / whiteTemperature
                ((inverseWhite - (1f / profile.temperature2)) /
                    ((1f / profile.temperature1) - (1f / profile.temperature2))).coerceIn(0f, 1f)
            }
        }
        return MatrixForWhite(
            colorMatrix = interpolateMatrix(profile.colorMatrix1, profile.colorMatrix2, weight),
            forwardMatrix = interpolateOptionalMatrix(profile.forwardMatrix1, profile.forwardMatrix2, weight),
            cameraCalibration = interpolateMatrix(profile.cameraCalibration1, profile.cameraCalibration2, weight)
        )
    }

    fun cameraNeutralFromWb(whiteBalanceGains: FloatArray): FloatArray {
        val red = whiteBalanceGains.getOrElse(0) { 1f }.coerceAtLeast(EPSILON)
        val greenEven = whiteBalanceGains.getOrElse(1) { 1f }.coerceAtLeast(EPSILON)
        val greenOdd = whiteBalanceGains.getOrElse(2) { greenEven }.coerceAtLeast(EPSILON)
        val blue = whiteBalanceGains.getOrElse(3) {
            whiteBalanceGains.getOrElse(2) { 1f }
        }.coerceAtLeast(EPSILON)
        val green = ((greenEven + greenOdd) * 0.5f).coerceAtLeast(EPSILON)
        return floatArrayOf(green / red, 1f, green / blue)
    }

    private fun normalizeColorMatrix(matrix: FloatArray): FloatArray {
        val result = matrix.copyOf()
        val coord = multiplyMatrixVector(result, PCS_TO_XYZ)
        val maxCoord = coord.maxOrNullValue()
        if (maxCoord > 0f && (maxCoord < 0.99f || maxCoord > 1.01f)) {
            val scale = 1f / maxCoord
            for (index in result.indices) {
                result[index] *= scale
            }
        }
        for (index in result.indices) {
            result[index] = round(result[index] * 10000f) / 10000f
        }
        return result
    }

    private fun normalizeForwardMatrix(matrix: FloatArray): FloatArray {
        val xyz = floatArrayOf(
            matrix[0] + matrix[1] + matrix[2],
            matrix[3] + matrix[4] + matrix[5],
            matrix[6] + matrix[7] + matrix[8]
        )
        val result = matrix.copyOf()
        for (row in 0 until 3) {
            val scale = if (abs(xyz[row]) > EPSILON) PCS_TO_XYZ[row] / xyz[row] else 1f
            result[row * 3] *= scale
            result[row * 3 + 1] *= scale
            result[row * 3 + 2] *= scale
        }
        return result
    }

    private fun applyCameraCalibration(
        colorMatrix: FloatArray,
        cameraCalibration: FloatArray,
        analogMatrix: FloatArray
    ): FloatArray {
        return multiplyMatrix3x3(multiplyMatrix3x3(analogMatrix, cameraCalibration), colorMatrix)
    }

    private fun mapWhiteMatrix(white1: FloatArray, white2: FloatArray): FloatArray {
        val w1 = multiplyMatrixVector(BRADFORD_LINEAR, xyToXyz(white1) ?: return IDENTITY_3X3)
        val w2 = multiplyMatrixVector(BRADFORD_LINEAR, xyToXyz(white2) ?: return IDENTITY_3X3)
        for (index in 0 until 3) {
            w1[index] = max(w1[index], 0f)
            w2[index] = max(w2[index], 0f)
        }
        val adaptation = diagonalMatrix(floatArrayOf(
            (if (w1[0] > 0f) w2[0] / w1[0] else 10f).coerceIn(0.1f, 10f),
            (if (w1[1] > 0f) w2[1] / w1[1] else 10f).coerceIn(0.1f, 10f),
            (if (w1[2] > 0f) w2[2] / w1[2] else 10f).coerceIn(0.1f, 10f)
        ))
        val inverseBradford = invertMatrix3x3(BRADFORD_LINEAR) ?: return IDENTITY_3X3
        return multiplyMatrix3x3(multiplyMatrix3x3(inverseBradford, adaptation), BRADFORD_LINEAR)
    }

    private fun temperatureForXy(xy: FloatArray): Float {
        val denominator = 1.5 - xy[0] + 6.0 * xy[1]
        if (!denominator.isFinite() || abs(denominator) < 1e-12) {
            return 5000f
        }
        val u = 2.0 * xy[0] / denominator
        val v = 3.0 * xy[1] / denominator

        var lastDistance = 0.0
        for (index in 1 until TEMP_TABLE.size) {
            var du = 1.0
            var dv = TEMP_TABLE[index].slope
            val length = sqrt(1.0 + dv * dv)
            du /= length
            dv /= length

            var uu = u - TEMP_TABLE[index].u
            var vv = v - TEMP_TABLE[index].v
            var distance = -uu * dv + vv * du

            if (distance <= 0.0 || index == TEMP_TABLE.lastIndex) {
                if (distance > 0.0) {
                    distance = 0.0
                }
                val dt = -distance
                val fraction = if (index == 1) 0.0 else dt / (lastDistance + dt)
                val reciprocal = TEMP_TABLE[index - 1].reciprocal * fraction +
                    TEMP_TABLE[index].reciprocal * (1.0 - fraction)
                return (1.0E6 / reciprocal).toFloat().coerceIn(1000f, 100000f)
            }

            lastDistance = distance
        }
        return 5000f
    }

    private fun planckianWhiteXy(kelvin: Int): FloatArray? {
        if (kelvin <= 0) return null
        val reciprocal = 1.0e6 / kelvin
        val upperIndex = TEMP_TABLE.indexOfFirst { it.reciprocal >= reciprocal }
        if (upperIndex <= 0) return null
        val lower = TEMP_TABLE[upperIndex - 1]
        val upper = TEMP_TABLE[upperIndex]
        val fraction = (reciprocal - lower.reciprocal) / (upper.reciprocal - lower.reciprocal)
        val u = lower.u + (upper.u - lower.u) * fraction
        val v = lower.v + (upper.v - lower.v) * fraction
        // Robertson tabulates CIE 1960 UCS coordinates on the Planckian locus.
        val denominator = 2.0 * u - 8.0 * v + 4.0
        return floatArrayOf((3.0 * u / denominator).toFloat(), (2.0 * v / denominator).toFloat())
    }

    private fun illuminantToTemperature(illuminant: Int): Float {
        return when (illuminant) {
            3, 17 -> 2850f
            24 -> 3200f
            23 -> 5000f
            1, 4, 9, 18, 20 -> 5500f
            10, 19, 21 -> 6500f
            11, 22 -> 7500f
            12 -> 6400f
            2, 14 -> 4150f
            13 -> 5050f
            15 -> 3525f
            16 -> 2925f
            else -> 0f
        }
    }

    private fun FloatArray?.validMatrixOrNull(): FloatArray? {
        val matrix = this ?: return null
        if (matrix.size != 9 || matrix.any { !it.isFinite() }) return null
        return if (matrix.sumOf { abs(it).toDouble() } > 0.01) matrix.copyOf() else null
    }

    private fun FloatArray?.validMatrixOrIdentity(): FloatArray {
        return validMatrixOrNull() ?: IDENTITY_3X3.copyOf()
    }

    private fun FloatArray?.validVectorOrDefault(): FloatArray {
        val vector = this
        if (vector == null || vector.size < 3 || vector.take(3).any { !it.isFinite() || it <= 0f }) {
            return floatArrayOf(1f, 1f, 1f)
        }
        return vector.copyOf(3)
    }

    private fun diagonalMatrix(values: FloatArray): FloatArray {
        return floatArrayOf(
            values[0], 0f, 0f,
            0f, values[1], 0f,
            0f, 0f, values[2]
        )
    }

    private fun interpolateOptionalMatrix(first: FloatArray?, second: FloatArray?, weight: Float): FloatArray? {
        return when {
            first != null && second != null -> interpolateMatrix(first, second, weight)
            first != null -> first.copyOf()
            second != null -> second.copyOf()
            else -> null
        }
    }

    private fun interpolateMatrix(first: FloatArray, second: FloatArray, weight: Float): FloatArray {
        return FloatArray(9) { index -> first[index] * weight + second[index] * (1f - weight) }
    }

    private fun xyToXyz(xy: FloatArray): FloatArray? {
        val x = xy.getOrNull(0) ?: return null
        val y = xy.getOrNull(1) ?: return null
        if (!x.isFinite() || !y.isFinite() || y <= EPSILON) return null
        return floatArrayOf(x / y, 1f, (1f - x - y) / y)
    }

    private fun xyzToXy(xyz: FloatArray): FloatArray? {
        val sum = xyz[0] + xyz[1] + xyz[2]
        if (sum <= EPSILON || !sum.isFinite() || xyz.any { !it.isFinite() }) return null
        return floatArrayOf(xyz[0] / sum, xyz[1] / sum)
    }

    private fun multiplyMatrixVector(matrix: FloatArray, vector: FloatArray): FloatArray {
        return floatArrayOf(
            matrix[0] * vector[0] + matrix[1] * vector[1] + matrix[2] * vector[2],
            matrix[3] * vector[0] + matrix[4] * vector[1] + matrix[5] * vector[2],
            matrix[6] * vector[0] + matrix[7] * vector[1] + matrix[8] * vector[2]
        )
    }

    private fun dotRow(matrix: FloatArray, row: Int, vector: FloatArray): Float {
        val offset = row * 3
        return matrix[offset] * vector[0] + matrix[offset + 1] * vector[1] + matrix[offset + 2] * vector[2]
    }

    private fun FloatArray.maxOrNullValue(): Float {
        var result = Float.NEGATIVE_INFINITY
        for (value in this) {
            if (value.isFinite() && value > result) {
                result = value
            }
        }
        return if (result.isFinite()) result else 0f
    }

    private data class TempEntry(
        val reciprocal: Double,
        val u: Double,
        val v: Double,
        val slope: Double
    )

    private val TEMP_TABLE = arrayOf(
        TempEntry(0.0, 0.18006, 0.26352, -0.24341),
        TempEntry(10.0, 0.18066, 0.26589, -0.25479),
        TempEntry(20.0, 0.18133, 0.26846, -0.26876),
        TempEntry(30.0, 0.18208, 0.27119, -0.28539),
        TempEntry(40.0, 0.18293, 0.27407, -0.30470),
        TempEntry(50.0, 0.18388, 0.27709, -0.32675),
        TempEntry(60.0, 0.18494, 0.28021, -0.35156),
        TempEntry(70.0, 0.18611, 0.28342, -0.37915),
        TempEntry(80.0, 0.18740, 0.28668, -0.40955),
        TempEntry(90.0, 0.18880, 0.28997, -0.44278),
        TempEntry(100.0, 0.19032, 0.29326, -0.47888),
        TempEntry(125.0, 0.19462, 0.30141, -0.58204),
        TempEntry(150.0, 0.19962, 0.30921, -0.70471),
        TempEntry(175.0, 0.20525, 0.31647, -0.84901),
        TempEntry(200.0, 0.21142, 0.32312, -1.0182),
        TempEntry(225.0, 0.21807, 0.32909, -1.2168),
        TempEntry(250.0, 0.22511, 0.33439, -1.4512),
        TempEntry(275.0, 0.23247, 0.33904, -1.7298),
        TempEntry(300.0, 0.24010, 0.34308, -2.0637),
        TempEntry(325.0, 0.24702, 0.34655, -2.4681),
        TempEntry(350.0, 0.25591, 0.34951, -2.9641),
        TempEntry(375.0, 0.26400, 0.35200, -3.5814),
        TempEntry(400.0, 0.27218, 0.35407, -4.3633),
        TempEntry(425.0, 0.28039, 0.35577, -5.3762),
        TempEntry(450.0, 0.28863, 0.35714, -6.7262),
        TempEntry(475.0, 0.29685, 0.35823, -8.5955),
        TempEntry(500.0, 0.30505, 0.35907, -11.324),
        TempEntry(525.0, 0.31320, 0.35968, -15.628),
        TempEntry(550.0, 0.32129, 0.36011, -23.325),
        TempEntry(575.0, 0.32931, 0.36038, -40.770),
        TempEntry(600.0, 0.33724, 0.36051, -116.45)
    )

    private val BRADFORD_LINEAR = floatArrayOf(
        0.8951f, 0.2664f, -0.1614f,
        -0.7502f, 1.7135f, 0.0367f,
        0.0389f, -0.0685f, 1.0296f
    )

    private val BRADFORD_D65_TO_D50 = floatArrayOf(
        1.0478112f, 0.0228866f, -0.0501270f,
        0.0295424f, 0.9904844f, -0.0170491f,
        -0.0092345f, 0.0150436f, 0.7521316f
    )
}
