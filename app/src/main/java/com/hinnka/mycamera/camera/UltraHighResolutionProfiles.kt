package com.hinnka.mycamera.camera

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Size
import com.hinnka.mycamera.utils.PLog

internal interface UltraHighResolutionProfile {
    val captureSize: Size
    val previewSize: Size
    val rawFormat: Int
    val rawUsage: Long
    val sensorModeRows: List<Int>
    val variants: List<UltraHighResolutionVariant>

    fun applySessionParameters(builder: CaptureRequest.Builder)
    fun applyStillParameters(builder: CaptureRequest.Builder, sensorModeRow: Int)
}

internal data class UltraHighResolutionVariant(
    val sensorModeRow: Int,
    val operationMode: Int = 0,
)

internal object UltraHighResolutionProfiles {
    private const val TAG = "UltraHighResolution"
    private const val OPLUS_PHOTO_OPERATION_MODE = 0x8001
    private val findX9UltraModels = setOf("CPH2841", "PMA110", "PMA120")
    private val findX9UltraLenses = mapOf(
        "2" to LensRecipe(Size(8160, 6128), listOf(13, 12, 5)),
        "3" to LensRecipe(Size(8192, 6144), listOf(5, 9)),
        "4" to LensRecipe(Size(8192, 6144), listOf(8, 15, 39)),
        "5" to LensRecipe(Size(8192, 6144), listOf(25, 0)),
    )

    private val sensorModeTableKey = CameraCharacteristics.Key(
        "org.quic.camera2.sensormode.info.SensorModeTable",
        IntArray::class.java,
    )
    private val sdkCameraPackageKey = CaptureRequest.Key(
        "com.oplus.is.sdk.camera.package",
        Byte::class.javaObjectType,
    )
    private val fromExtensionKey = CaptureRequest.Key(
        "com.oplus.is.from.extension",
        Int::class.javaObjectType,
    )
    private val sensorModeSelectKey = CaptureRequest.Key(
        "com.oplus.engineercamera.agingtest.mode.select",
        Int::class.javaObjectType,
    )

    fun isSupportedDevice(): Boolean {
        if (!Build.MANUFACTURER?.trim().equals("OPPO", ignoreCase = true)) return false
        val model = Build.MODEL?.trim()
        return findX9UltraModels.any { it.equals(model, ignoreCase = true) }
    }

    /** [cameraId] and [characteristics] must refer to the same standalone Camera2 device. */
    fun find(cameraId: String, characteristics: CameraCharacteristics): UltraHighResolutionProfile? {
        if (!isSupportedDevice()) return null
        val recipe = findX9UltraLenses[cameraId] ?: return null
        return try {
            readFindX9UltraProfile(cameraId, characteristics, recipe)
        } catch (error: RuntimeException) {
            PLog.w(TAG, "Unable to read ultra high resolution capability for camera $cameraId", error)
            null
        } catch (error: AssertionError) {
            PLog.w(TAG, "Unable to decode ultra high resolution capability for camera $cameraId", error)
            null
        }
    }

    private fun readFindX9UltraProfile(
        cameraId: String,
        characteristics: CameraCharacteristics,
        recipe: LensRecipe,
    ): UltraHighResolutionProfile? {
        val sessionKeys = characteristics.availableSessionKeys ?: return null
        if (sessionKeys.none { it.name == sdkCameraPackageKey.name } ||
            sessionKeys.none { it.name == sensorModeSelectKey.name }
        ) return null

        val modeTable = try {
            characteristics.get(sensorModeTableKey)
        } catch (_: IllegalArgumentException) {
            // Some firmware exposes the request tags without exposing the optional mode table.
            null
        }
        val rows = if (modeTable == null) {
            recipe.sensorModeRows
        } else {
            if (!modeTable.matchesSize(recipe.sensorModeRows.first(), recipe.captureSize)) {
                PLog.w(TAG, "Ultra high resolution dimensions differ from the sensor mode table for camera $cameraId")
                return null
            }
            recipe.sensorModeRows.filter { modeTable.matchesSize(it, recipe.captureSize) }
        }

        val previewSizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.RAW10)
            ?.filter { it.width in 1 until recipe.captureSize.width && it.height in 1 until recipe.captureSize.height }
            .orEmpty()
        val previewSize = previewSizes.filter {
            it.width <= recipe.captureSize.width / 2 && it.height <= recipe.captureSize.height / 2
        }.maxByOrNull { it.width.toLong() * it.height }
            ?: previewSizes.maxByOrNull { it.width.toLong() * it.height }
            ?: return null
        return FindX9UltraProfile(recipe.captureSize, previewSize, rows)
    }

    private fun IntArray.matchesSize(row: Int, size: Size): Boolean {
        val rowCount = getOrNull(0) ?: return false
        val rowStride = getOrNull(1) ?: return false
        if (row !in 0 until rowCount || rowStride < 3) return false
        val offset = 2L + row.toLong() * rowStride
        if (offset + 2 >= this.size) return false
        val start = offset.toInt()
        return this[start] == size.width && this[start + 1] == size.height
    }

    private data class LensRecipe(val captureSize: Size, val sensorModeRows: List<Int>)

    private data class FindX9UltraProfile(
        override val captureSize: Size,
        override val previewSize: Size,
        override val sensorModeRows: List<Int>,
    ) : UltraHighResolutionProfile {
        override val rawFormat: Int = ImageFormat.RAW10
        override val rawUsage: Long = HardwareBuffer.USAGE_CPU_READ_OFTEN
        override val variants: List<UltraHighResolutionVariant> = buildList {
            for (row in sensorModeRows) {
                add(UltraHighResolutionVariant(row))
            }
            add(UltraHighResolutionVariant(sensorModeRows.first(), OPLUS_PHOTO_OPERATION_MODE))
        }

        override fun applySessionParameters(builder: CaptureRequest.Builder) {
            builder.set(sdkCameraPackageKey, 1.toByte())
            builder.set(fromExtensionKey, 1)
        }

        override fun applyStillParameters(builder: CaptureRequest.Builder, sensorModeRow: Int) {
            require(sensorModeRow in sensorModeRows)
            builder.set(sensorModeSelectKey, sensorModeRow)
        }
    }
}
