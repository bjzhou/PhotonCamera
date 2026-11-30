package com.hinnka.mycamera.camera

import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.os.Build
import kotlin.math.roundToInt

internal object Xiaomi17UltraOpticalZoom {
    const val MIN_FOCAL_LENGTH_MM = 75
    private const val MAX_FOCAL_LENGTH_MM = 100
    const val MAX_ZOOM_RATIO = MAX_FOCAL_LENGTH_MM * 1f / MIN_FOCAL_LENGTH_MM
    private const val MIN_ZOOM_CODE = 3.2
    private const val MAX_ZOOM_CODE = 4.3
    private const val ZOOM_CODE_PER_MM = 0.044
    private const val ENABLE_TAG = "xiaomi.zoomRatio.debug.zoomRatioDebugEnable"
    private const val ZOOM_CODE_TAG = "xiaomi.zoomRatio.debug.setZoomRatioCode"

    private val models = setOf("25128PNA1G", "25128PNA1C", "2512BPNDAG", "2512BPNDAC", "2512BPNDAI")
    private val enableKey = CaptureRequest.Key(ENABLE_TAG, IntArray::class.java)
    private val requestCodeKey = CaptureRequest.Key(ZOOM_CODE_TAG, FloatArray::class.java)
    private val resultCodeKey = CaptureResult.Key(ZOOM_CODE_TAG, FloatArray::class.java)

    fun isDevice(): Boolean = Build.MANUFACTURER?.trim().equals("Xiaomi", ignoreCase = true) &&
        (Build.DEVICE?.startsWith("nezha", ignoreCase = true) == true ||
            models.any { it.equals(Build.MODEL?.trim(), ignoreCase = true) })

    fun matches(cameraId: String): Boolean = cameraId == "4" && isDevice()

    fun supports(camera: CameraInfo?): Boolean = camera != null && matches(camera.cameraId) &&
        !camera.isVirtualIszLens && camera.getOpenCameraId() == camera.cameraId && camera.outputPhysicalCameraId == null

    fun ownsTag(tag: String): Boolean = tag == ENABLE_TAG || tag == ZOOM_CODE_TAG

    fun requestedFocalLengthMm(camera: CameraInfo?, localZoomRatio: Float): Int? {
        if (!supports(camera)) return null
        val focalLength = MIN_FOCAL_LENGTH_MM * localZoomRatio
        if (!focalLength.isFinite()) return null
        // Match the camera UI's millimetre steps before selecting optical or digital zoom.
        return focalLength.roundToInt().takeIf { it in MIN_FOCAL_LENGTH_MM..MAX_FOCAL_LENGTH_MM }
    }

    fun applyFocalLength(builder: CaptureRequest.Builder, focalLengthMm: Int?) {
        if (focalLengthMm != null) {
            val code = MIN_ZOOM_CODE + (focalLengthMm - MIN_FOCAL_LENGTH_MM) * ZOOM_CODE_PER_MM
            builder.set(requestCodeKey, floatArrayOf((code * 100).roundToInt() / 100f))
            builder.set(enableKey, intArrayOf(1))
            return
        }

        // Both repeating and still requests must leave the optics at the default position
        // when the requested focal length is handled by digital zoom.
        try {
            builder.set(enableKey, intArrayOf(0))
        } catch (_: IllegalArgumentException) {
            // A firmware without this vendor key has no optical override to release.
            return
        }
        if (hasFocalLengthRequest(builder)) builder.set(requestCodeKey, null)
    }

    fun hasFocalLengthRequest(builder: CaptureRequest.Builder): Boolean = try {
        builder.get(requestCodeKey) != null
    } catch (_: IllegalArgumentException) {
        false
    }

    fun resultFocalLengthMm(result: CaptureResult?): Float? {
        val code = try {
            result?.readMetadataOrNull(resultCodeKey)?.firstOrNull()
        } catch (_: IllegalArgumentException) {
            null
        }
        return decodeFocalLengthMm(code)
    }

    fun requestFocalLengthMm(request: CaptureRequest): Float? {
        val code = try {
            request.get(requestCodeKey)?.firstOrNull()
        } catch (_: IllegalArgumentException) {
            null
        }
        return decodeFocalLengthMm(code)
    }

    private fun decodeFocalLengthMm(code: Float?): Float? {
        if (code == null || code !in MIN_ZOOM_CODE.toFloat()..MAX_ZOOM_CODE.toFloat()) return null
        val focalLength = MIN_FOCAL_LENGTH_MM + (code - MIN_ZOOM_CODE) / ZOOM_CODE_PER_MM
        return focalLength.roundToInt().toFloat()
    }
}
