package com.hinnka.mycamera.camera

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.util.Range
import android.util.Size
import com.hinnka.mycamera.raw.RawCfaCorrection
import com.hinnka.mycamera.utils.PLog

internal interface UltraHighResolutionProfile {
    val captureSize: Size
    val previewSize: Size
    val rawFormat: Int
    val rawUsage: Long
    val previewRawUsage: Long get() = rawUsage
    val cfaMode: String
    val variants: List<UltraHighResolutionVariant>
    val captureStreamUseCase: Long? get() = null
    val sessionTemplate: Int get() = CameraDevice.TEMPLATE_PREVIEW
    val useDynamicRawWhiteLevel: Boolean get() = false

    fun applySessionParameters(builder: CaptureRequest.Builder)
    fun applyPreviewParameters(builder: CaptureRequest.Builder) = Unit
    fun applyStillParameters(builder: CaptureRequest.Builder, sensorModeRow: Int)
}

internal data class UltraHighResolutionVariant(
    val sensorModeRow: Int,
    val operationMode: Int = 0,
    val companionSize: Size? = null,
    val companionFormat: Int = ImageFormat.YUV_420_888,
    val useZslTopUpSettingsForStill: Boolean = false,
)

internal object UltraHighResolutionProfiles {
    private const val TAG = "UltraHighResolution"
    private const val OPLUS_PHOTO_OPERATION_MODE = 0x8001
    private const val XIAOMI_FULL_RESOLUTION_RAW_USE_CASE = 0x80103L
    private const val USAGE_RENDERSCRIPT = 0x100000L
    private val vgaCompanionSize = Size(640, 480)
    private val findX9UltraModels = setOf("CPH2841", "PMA110", "PMA120")
    private val findX9UltraLenses = mapOf(
        "2" to LensRecipe(Size(8160, 6128), listOf(13, 12, 5)),
        "3" to LensRecipe(Size(8192, 6144), listOf(5, 9)),
        "4" to LensRecipe(Size(8192, 6144), listOf(8, 15, 39)),
        "5" to LensRecipe(Size(8192, 6144), listOf(25, 0)),
    )
    private val xiaomi17UltraLenses = mapOf(
        "2" to Xiaomi17UltraProfile(Size(8192, 6144), Size(4096, 3072), sensorModeRow = 0, remosaic = true, main = true),
        "3" to Xiaomi17UltraProfile(Size(8192, 6144), Size(4096, 3072), sensorModeRow = 0, remosaic = true),
        "4" to Xiaomi17UltraProfile(Size(8160, 6144), Size(4080, 3072), sensorModeRow = 1),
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
    private val xiaomiSensorModeKey = CaptureRequest.Key(
        "org.codeaurora.qcamera3.sensor_meta_data.current_mode",
        IntArray::class.java,
    )
    private val xiaomiRemosaicKey = CaptureRequest.Key("xiaomi.remosaic.enabled", ByteArray::class.java)

    private fun isFindX9Ultra(): Boolean {
        if (!Build.MANUFACTURER?.trim().equals("OPPO", ignoreCase = true)) return false
        val model = Build.MODEL?.trim()
        return findX9UltraModels.any { it.equals(model, ignoreCase = true) }
    }

    private fun isXiaomi17UltraDevice(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && Xiaomi17UltraOpticalZoom.isDevice()

    fun isSupportedDevice(): Boolean = isFindX9Ultra() || isXiaomi17UltraDevice()

    fun isXiaomi17UltraCamera(cameraId: String): Boolean =
        cameraId in xiaomi17UltraLenses && isXiaomi17UltraDevice()

    /** [cameraId] and [characteristics] must refer to the same standalone Camera2 device. */
    fun find(cameraId: String, characteristics: CameraCharacteristics): UltraHighResolutionProfile? {
        if (isXiaomi17UltraCamera(cameraId)) return xiaomi17UltraLenses[cameraId]
        if (!isFindX9Ultra()) return null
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

        val streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val previewSizes = streamMap.getOutputSizes(ImageFormat.RAW10)
            ?.filter { it.width in 1 until recipe.captureSize.width && it.height in 1 until recipe.captureSize.height }
            .orEmpty()
        val previewSize = previewSizes.filter {
            it.width <= recipe.captureSize.width / 2 && it.height <= recipe.captureSize.height / 2
        }.maxByOrNull { it.width.toLong() * it.height }
            ?: previewSizes.maxByOrNull { it.width.toLong() * it.height }
            ?: return null
        val yuvSizes = streamMap.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        val companionSize = yuvSizes.firstOrNull { it == vgaCompanionSize }
            ?: yuvSizes.filter { it.width in 1..1920 && it.height in 1..1080 }
                .minByOrNull { it.width * it.height }
        return FindX9UltraProfile(
            captureSize = recipe.captureSize,
            previewSize = previewSize,
            sensorModeRows = rows,
            cfaMode = RawCfaCorrection.quadBayerModeForSensor(characteristics),
            companionSize = companionSize,
            supportsPrivateCompanion = companionSize != null &&
                companionSize in streamMap.getOutputSizes(ImageReader::class.java).orEmpty(),
        )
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
        val sensorModeRows: List<Int>,
        override val cfaMode: String,
        val companionSize: Size?,
        val supportsPrivateCompanion: Boolean,
    ) : UltraHighResolutionProfile {
        override val rawFormat: Int = ImageFormat.RAW10
        override val rawUsage: Long = HardwareBuffer.USAGE_CPU_READ_OFTEN
        override val variants: List<UltraHighResolutionVariant> = buildList {
            val rawVariants = sensorModeRows.map { UltraHighResolutionVariant(it) } +
                UltraHighResolutionVariant(sensorModeRows.first(), OPLUS_PHOTO_OPERATION_MODE)
            // Try the same size and request settings with each processed output format before falling back.
            if (companionSize != null) {
                val companionVariants = rawVariants.map { it.copy(companionSize = companionSize) }
                val topUpVariants = companionVariants.map { it.copy(useZslTopUpSettingsForStill = true) }
                if (supportsPrivateCompanion) {
                    addAll(topUpVariants.map { it.copy(companionFormat = ImageFormat.PRIVATE) })
                }
                addAll(topUpVariants)
                addAll(companionVariants)
            }
            addAll(rawVariants)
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

    private data class Xiaomi17UltraProfile(
        override val captureSize: Size,
        override val previewSize: Size,
        val sensorModeRow: Int,
        val remosaic: Boolean = false,
        val main: Boolean = false,
    ) : UltraHighResolutionProfile {
        override val rawFormat: Int = ImageFormat.RAW_SENSOR
        override val rawUsage: Long = HardwareBuffer.USAGE_CPU_READ_OFTEN or USAGE_RENDERSCRIPT
        override val previewRawUsage: Long = HardwareBuffer.USAGE_CPU_READ_OFTEN
        override val cfaMode: String = RawCfaCorrection.MODE_DEFAULT
        override val variants = listOf(UltraHighResolutionVariant(sensorModeRow, companionSize = vgaCompanionSize))
        override val captureStreamUseCase: Long = XIAOMI_FULL_RESOLUTION_RAW_USE_CASE
        override val sessionTemplate: Int = CameraDevice.TEMPLATE_STILL_CAPTURE
        override val useDynamicRawWhiteLevel = true

        override fun applySessionParameters(builder: CaptureRequest.Builder) {
            if (main) builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
        }

        override fun applyPreviewParameters(builder: CaptureRequest.Builder) {
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
        }

        override fun applyStillParameters(builder: CaptureRequest.Builder, sensorModeRow: Int) {
            builder.set(xiaomiSensorModeKey, intArrayOf(sensorModeRow))
            if (remosaic) builder.set(xiaomiRemosaicKey, byteArrayOf(1))
        }
    }
}
