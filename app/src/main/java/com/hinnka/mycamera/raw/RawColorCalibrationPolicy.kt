package com.hinnka.mycamera.raw

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.os.Build
import com.hinnka.mycamera.camera.associatedMetadataCameraId
import com.hinnka.mycamera.camera.readMetadataOrNull
import com.hinnka.mycamera.utils.PLog
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Frame CCM takes precedence over static ForwardMatrix and ColorMatrix calibration. */
internal object RawColorCalibrationPolicy {
    enum class Source { ISP_CCM, CAMERA_FORWARD_MATRIX, CAMERA_COLOR_MATRIX, SRGB_FALLBACK }

    data class CameraCalibration(
        val colorMatrix1: ColorSpaceTransform?,
        val colorMatrix2: ColorSpaceTransform?,
        val forwardMatrix1: ColorSpaceTransform?,
        val forwardMatrix2: ColorSpaceTransform?,
        val illuminant1: Int,
        val illuminant2: Int,
        val calibration1: ColorSpaceTransform?,
        val calibration2: ColorSpaceTransform?,
        val source: Source,
        /** A white point derived from the gains used to render the capture. */
        val asShotNeutral: FloatArray? = null,
        val ispTransform: FloatArray? = null,
    ) {
        fun toRawCalibration(): RawCameraCalibration = RawCameraCalibration(
            colorMatrix1 = colorMatrix1?.toMatrix(), colorMatrix2 = colorMatrix2?.toMatrix(),
            calibrationIlluminant1 = illuminant1, calibrationIlluminant2 = illuminant2,
            forwardMatrix1 = forwardMatrix1?.toMatrix(), forwardMatrix2 = forwardMatrix2?.toMatrix(),
            cameraCalibration1 = calibration1?.toMatrix(), cameraCalibration2 = calibration2?.toMatrix(),
        )
    }

    internal data class Selection(
        val useForward: Boolean,
        val firstSlot: Int,
        val keepSlot2: Boolean,
    ) {
        fun <T> primary(first: T, second: T): T = if (firstSlot == 1) first else second
    }

    /** XYZ(D65) -> linear sRGB, so a D65 white maps to camera (1, 1, 1). */
    internal val SRGB_D65_COLOR_MATRIX = floatArrayOf(
        3.2404542f, -1.5371385f, -0.4985314f,
        -0.9692660f, 1.8760108f, 0.0415560f,
        0.0556434f, -0.2040259f, 1.0572252f,
    )
    private const val ILLUMINANT_D65 = 21

    internal fun select(
        colorMatrix1: FloatArray?, colorMatrix2: FloatArray?,
        forwardMatrix1: FloatArray?, forwardMatrix2: FloatArray?,
    ): Selection? {
        return when {
            isCalibrationMatrix(forwardMatrix1) -> Selection(true, 1, isCalibrationMatrix(forwardMatrix2))
            isCalibrationMatrix(forwardMatrix2) -> Selection(true, 2, false)
            isCalibrationMatrix(colorMatrix1) -> Selection(false, 1, isCalibrationMatrix(colorMatrix2))
            isCalibrationMatrix(colorMatrix2) -> Selection(false, 2, false)
            else -> null
        }
    }

    // CameraCharacteristics is immutable; one capture resolves the same instance many times.
    private val characteristicsCache = Collections.synchronizedMap(
        WeakHashMap<CameraCharacteristics, CameraCalibration>()
    )

    fun fromCharacteristics(characteristics: CameraCharacteristics): CameraCalibration =
        characteristicsCache[characteristics] ?: resolveCharacteristics(characteristics).also {
            characteristicsCache[characteristics] = it
        }

    fun fromCapture(
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult,
    ): CameraCalibration {
        val cameraId = characteristics.associatedMetadataCameraId()
        val resultCameraId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) captureResult.cameraId else null
        val request = captureResult.request
        val usesManualCct = Build.VERSION.SDK_INT >= 36 &&
            request.get(CaptureRequest.CONTROL_AWB_MODE) == CaptureRequest.CONTROL_AWB_MODE_OFF &&
            request.get(CaptureRequest.COLOR_CORRECTION_MODE) == CaptureRequest.COLOR_CORRECTION_MODE_CCT
        val gains = readCaptureWhiteBalanceGains(characteristics, captureResult)
        // The reported scene neutral can differ from the manual white point applied by the ISP.
        val calibration = fromCharacteristics(characteristics)
        val neutral = gains?.asShotNeutralOrNull()
        val source = if (usesManualCct || request.usesManualMatrixWhiteBalance()) {
            calibration.copy(asShotNeutral = neutral)
        } else calibration

        if (cameraId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && resultCameraId != cameraId) {
            val physicalId = captureResult.readMetadataOrNull(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            if (physicalId != cameraId) return source
        }

        val standardTransform = captureResult.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_TRANSFORM, cameraId)
            ?.toMatrix()
        val whiteBalance = gains?.toArray() ?: floatArrayOf(1f, 1f, 1f, 1f)
        val cameraNeutral = neutral ?: floatArrayOf(1f, 1f, 1f)

        fun deriveFromIsp(transform: FloatArray?): CameraCalibration? {
            if (transform == null || !isCalibrationMatrix(transform)) return null
            val sceneWhite = if (source.source != Source.SRGB_FALLBACK) {
                DngSdkColorSpec.computeWhiteXy(
                    colorMatrix1 = source.colorMatrix1?.toMatrix(), colorMatrix2 = source.colorMatrix2?.toMatrix(),
                    forwardMatrix1 = null, forwardMatrix2 = null,
                    calibrationIlluminant1 = source.illuminant1, calibrationIlluminant2 = source.illuminant2,
                    whiteBalanceGains = whiteBalance,
                    cameraCalibration1 = source.calibration1?.toMatrix(),
                    cameraCalibration2 = source.calibration2?.toMatrix(),
                )
            } else null
            val (color, forward) = DngSdkColorSpec.deriveIspColorMatrices(transform, cameraNeutral, sceneWhite)
                ?: return null
            if (!isUsableMatrix(color) || !isUsableMatrix(forward) ||
                color.any { abs(it) > MAX_TRANSFORM_ELEMENT } || forward.any { abs(it) > MAX_TRANSFORM_ELEMENT }
            ) return null
            return CameraCalibration(
                colorMatrix1 = color.toTransform(), colorMatrix2 = null,
                forwardMatrix1 = forward.toTransform(), forwardMatrix2 = null,
                illuminant1 = ILLUMINANT_D65, illuminant2 = 0,
                calibration1 = null, calibration2 = null,
                source = Source.ISP_CCM,
                asShotNeutral = cameraNeutral, ispTransform = transform,
            )
        }

        deriveFromIsp(standardTransform)?.let { return it }
        val oplusTransform = if (OplusIspColorTransform.isSupportedFamily) {
            OplusIspColorTransform.read(captureResult, cameraId)?.let(OplusIspColorTransform::decode)
        } else null
        return deriveFromIsp(oplusTransform) ?: source
    }

    fun readCaptureWhiteBalanceGains(
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult,
    ): RggbChannelVector? {
        val cameraId = characteristics.associatedMetadataCameraId()
        val gains = if (captureResult.request.usesManualMatrixWhiteBalance()) {
            readManualMatrixGains(captureResult, cameraId)
        } else captureResult.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_GAINS, cameraId)
        if (gains != null && gains.hasValidGains()) return gains
        val neutral = captureResult.readMetadataOrNull(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT, cameraId)
            ?: return null
        if (neutral.size < 3 || neutral.take(3).any { !it.toFloat().isFinite() || it.toFloat() <= 0f }) return null
        val red = neutral[1].toFloat() / neutral[0].toFloat()
        val blue = neutral[1].toFloat() / neutral[2].toFloat()
        return if (red.isFinite() && red > 0f && blue.isFinite() && blue > 0f) {
            RggbChannelVector(red, 1f, 1f, blue)
        } else null
    }

    private fun CaptureRequest.usesManualMatrixWhiteBalance(): Boolean =
        get(CaptureRequest.CONTROL_AWB_MODE) == CaptureRequest.CONTROL_AWB_MODE_OFF &&
            get(CaptureRequest.COLOR_CORRECTION_MODE) == CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX &&
            get(CaptureRequest.COLOR_CORRECTION_TRANSFORM) != null

    private fun readManualMatrixGains(captureResult: CaptureResult, cameraId: String?): RggbChannelVector? {
        // Result gains take precedence because the camera can clip the requested gains.
        val applied = captureResult.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_GAINS, cameraId)
        if (applied != null) return applied.takeIf { it.hasValidGains() }

        // Use the frame's explicit manual setting when the device omits the applied gains.
        // If the result reports another mode, its neutral is the remaining source.
        val awbMode = captureResult.readMetadataOrNull(CaptureResult.CONTROL_AWB_MODE, cameraId)
        val colorMode = captureResult.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_MODE, cameraId)
        if (awbMode != null && awbMode != CaptureResult.CONTROL_AWB_MODE_OFF) return null
        if (colorMode != null && colorMode != CaptureResult.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX) return null
        return captureResult.request.get(CaptureRequest.COLOR_CORRECTION_GAINS)
            ?.takeIf { it.hasValidGains() }
    }

    private fun RggbChannelVector.hasValidGains(): Boolean =
        red.isFinite() && red > 0f && greenEven.isFinite() && greenEven > 0f &&
            greenOdd.isFinite() && greenOdd > 0f && blue.isFinite() && blue > 0f

    private fun RggbChannelVector.toArray(): FloatArray = floatArrayOf(red, greenEven, greenOdd, blue)

    private fun RggbChannelVector.asShotNeutralOrNull(): FloatArray? =
        DngSdkColorSpec.cameraNeutralFromWb(toArray())
            .takeIf { neutral -> neutral.all { it.isFinite() && it > 0f } }

    fun isIdentityCcm(matrix: FloatArray): Boolean =
        matrix.size == 9 && matrix.indices.all { abs(matrix[it] - (if (it % 4 == 0) 1f else 0f)) < 0.001f }

    private fun isCalibrationMatrix(matrix: FloatArray?): Boolean =
        matrix != null && !isIdentityCcm(matrix) && isUsableMatrix(matrix)

    private fun resolveCharacteristics(characteristics: CameraCharacteristics): CameraCalibration {
        val illuminant1 = characteristics.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1) ?: 0
        val illuminant2 = characteristics.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt() ?: 0
        val cm1 = characteristics.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)
        val cm2 = characteristics.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)
        val fm1 = characteristics.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)
        val fm2 = characteristics.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2)
        val selection = select(cm1?.toMatrix(), cm2?.toMatrix(), fm1?.toMatrix(), fm2?.toMatrix())
        if (selection == null) {
            PLog.w(TAG, "No usable camera ForwardMatrix or ColorMatrix; using D65 sRGB ColorMatrix")
            return CameraCalibration(
                SRGB_D65_COLOR_MATRIX.toTransform(), null, null, null,
                ILLUMINANT_D65, 0, null, null, Source.SRGB_FALLBACK,
            )
        }

        // Captured DNGs require a ColorMatrix for each serialized ForwardMatrix slot.
        fun companionColorMatrix(matrix: ColorSpaceTransform?): ColorSpaceTransform =
            matrix?.takeIf { isCalibrationMatrix(it.toMatrix()) } ?: SRGB_D65_COLOR_MATRIX.toTransform()

        val calibration1 = characteristics.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)
        val calibration2 = characteristics.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)
        return CameraCalibration(
            colorMatrix1 = companionColorMatrix(selection.primary(cm1, cm2)),
            colorMatrix2 = if (selection.keepSlot2) companionColorMatrix(cm2) else null,
            forwardMatrix1 = if (selection.useForward) selection.primary(fm1, fm2) else null,
            forwardMatrix2 = fm2.takeIf { selection.useForward && selection.keepSlot2 },
            illuminant1 = selection.primary(illuminant1, illuminant2),
            illuminant2 = if (selection.keepSlot2) illuminant2 else 0,
            calibration1 = selection.primary(calibration1, calibration2),
            calibration2 = calibration2.takeIf { selection.keepSlot2 },
            source = if (selection.useForward) Source.CAMERA_FORWARD_MATRIX else Source.CAMERA_COLOR_MATRIX,
        )
    }

    fun sanitizeEmbedded(profile: DcpProfile): DcpProfile {
        val selection = select(profile.colorMatrix1, profile.colorMatrix2, profile.forwardMatrix1, profile.forwardMatrix2)
        if (selection != null) {
            val keep2 = selection.keepSlot2
            val color1 = selection.primary(profile.colorMatrix1, profile.colorMatrix2)?.takeIf(::isCalibrationMatrix)
            val color2 = profile.colorMatrix2?.takeIf { keep2 && isCalibrationMatrix(it) }
            val forwardOnly = selection.useForward && (color1 == null || (keep2 && color2 == null))
            return profile.copy(
                colorMatrix1 = color1.takeUnless { forwardOnly },
                colorMatrix2 = color2.takeUnless { forwardOnly },
                forwardMatrix1 = selection.primary(profile.forwardMatrix1, profile.forwardMatrix2).takeIf { selection.useForward },
                forwardMatrix2 = profile.forwardMatrix2.takeIf { selection.useForward && keep2 },
                calibrationIlluminant1 = selection.primary(profile.calibrationIlluminant1, profile.calibrationIlluminant2),
                calibrationIlluminant2 = if (keep2) profile.calibrationIlluminant2 else 0,
                cameraCalibration1 = selection.primary(profile.cameraCalibration1, profile.cameraCalibration2),
                cameraCalibration2 = profile.cameraCalibration2.takeIf { keep2 },
                hueSatDeltas1 = selection.primary(profile.hueSatDeltas1, profile.hueSatDeltas2),
                hueSatDeltas2 = profile.hueSatDeltas2.takeIf { keep2 },
            )
        }
        PLog.w(TAG, "No usable embedded ForwardMatrix or ColorMatrix; using D65 sRGB ColorMatrix")
        return profile.copy(
            colorMatrix1 = SRGB_D65_COLOR_MATRIX.copyOf(), colorMatrix2 = null,
            forwardMatrix1 = null, forwardMatrix2 = null,
            calibrationIlluminant1 = ILLUMINANT_D65, calibrationIlluminant2 = 0,
            analogBalance = null,
            cameraCalibration1 = null,
            cameraCalibration2 = null,
            // Tables tied to the missing source calibration do not belong to the replacement.
            hueSatDeltas1 = null, hueSatDeltas2 = null, lookTable = null,
        )
    }

    // Structural check for a matrix that can be represented and inverted.
    fun isUsableMatrix(matrix: FloatArray?): Boolean {
        if (matrix == null || matrix.size != 9 || matrix.any { !it.isFinite() }) return false
        val scale = matrix.maxOf { abs(it).toDouble() }
        if (scale == 0.0) return false
        val m = DoubleArray(9) { matrix[it] / scale }
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
            m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
        return abs(det) > 1e-6
    }

    private const val TAG = "RawColorCalibrationPolicy"
    private const val TRANSFORM_DENOMINATOR = 100_000_000
    private const val MAX_TRANSFORM_ELEMENT = Int.MAX_VALUE.toDouble() / TRANSFORM_DENOMINATOR

    private fun ColorSpaceTransform.toMatrix(): FloatArray = FloatArray(9) {
        getElement(it % 3, it / 3).toFloat()
    }

    private fun FloatArray.toTransform(): ColorSpaceTransform = ColorSpaceTransform(IntArray(18) {
        if (it % 2 == 0) (this[it / 2].toDouble() * TRANSFORM_DENOMINATOR).roundToInt() else TRANSFORM_DENOMINATOR
    })
}
