package com.hinnka.mycamera.raw

import android.graphics.Rect
import android.hardware.camera2.CaptureResult
import java.nio.ShortBuffer

/** The selected capture's 64×64 linear-sRGB meter and matching RAW exposure metadata. */
class RawCaptureCfaMeter internal constructor(
    val linearRgb: FloatArray,
    val metadata: RawMetadata,
    val width: Int,
    val height: Int,
    val frameNumber: Long?,
    internal val exposureNormalizationScale: Float = 1f,
) {
    internal fun withExposureNormalizationScale(scale: Float): RawCaptureCfaMeter =
        if (scale == exposureNormalizationScale) this
        else RawCaptureCfaMeter(linearRgb, metadata, width, height, frameNumber, scale)

    companion object {
        const val SIDE = 64
    }
}

/** Builds the Fast Moments input directly from unsigned sensor samples of a single CFA frame. */
internal object RawFastMomentsCfaMeter {
    // RawToLoResRgb worker 0x5874ab0 bins four columns at once for wide inputs.
    private const val COLUMN_GROUP = 4
    private const val VECTOR_MIN_COLUMNS_PER_TILE = 12
    private val profileToSrgb by lazy {
        RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.SRGB)
    }

    /**
     * The buffer addresses the full frame. Metadata, including shading and AE areas, is already
     * rebased to [sourceBounds]. The CFA origin locates the first Bayer phase in the source plane.
     */
    fun prepare(
        samples: ShortBuffer,
        width: Int,
        height: Int,
        sourceBounds: Rect,
        metadata: RawMetadata,
        frameNumber: Long? = null,
        rowStride: Int = width,
        columnStride: Int = 1,
        cfaOriginX: Int = sourceBounds.left,
        cfaOriginY: Int = sourceBounds.top,
    ): RawCaptureCfaMeter? {
        val cropWidth = sourceBounds.width()
        val cropHeight = sourceBounds.height()
        val lastSample = samples.position() + (height - 1L) * rowStride + (width - 1L) * columnStride
        if (width <= 0 || height <= 0 || columnStride <= 0 || rowStride <= (width - 1L) * columnStride ||
            lastSample >= samples.limit() || sourceBounds.isEmpty || sourceBounds.left < 0 || sourceBounds.top < 0 ||
            sourceBounds.right > width || sourceBounds.bottom > height ||
            cropWidth != metadata.width || cropHeight != metadata.height ||
            metadata.cfaPattern !in RawMetadata.CFA_RGGB..RawMetadata.CFA_QUAD_8X8_BGGR ||
            metadata.blackLevel.size < 4 || metadata.blackLevel.take(4).any { !it.isFinite() || it < 0f } ||
            !metadata.whiteLevel.isFinite() || metadata.iso <= 0 || metadata.shutterSpeed <= 0L
        ) return null

        val black = metadata.blackLevel
        val sensorRange = metadata.whiteLevel - maxOf(maxOf(black[0], black[1]), maxOf(black[2], black[3]))
        if (sensorRange <= 0f) return null
        val pedestal = rgbChannels(black)
        val nativeTransform = metadata.camera2ColorCorrectionTransform?.takeIf {
            metadata.camera2ColorCorrectionMode == CaptureResult.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
        }
        val gainChannels = if (nativeTransform != null) {
            metadata.camera2ColorCorrectionGains ?: metadata.whiteBalanceGains
        } else {
            metadata.whiteBalanceGains
        }
        if (gainChannels.size < 4 || gainChannels.take(4).any { !it.isFinite() || it <= 0f }) return null
        val whiteBalance = rgbChannels(gainChannels)
        val cameraToSrgb = nativeTransform ?: profileCameraToSrgb(metadata.colorCorrectionMatrix, whiteBalance)
            ?: return null
        if (cameraToSrgb.size != 9 || cameraToSrgb.any { !it.isFinite() }) return null

        val side = RawCaptureCfaMeter.SIDE
        val repeat = RawCfaCorrection.expandedBayerBlockSize(metadata.cfaPattern) * 2
        if (cropWidth < repeat || cropHeight < repeat) return null
        val colorAt = RawCfaCorrection.cfaPatternBytes(metadata.cfaPattern)
        val group = if (cropWidth >= side * VECTOR_MIN_COLUMNS_PER_TILE && cropWidth % COLUMN_GROUP == 0) {
            COLUMN_GROUP
        } else {
            1
        }
        val xEdges = IntArray(side + 1) { cell ->
            val cells = side * group
            sourceBounds.left + ((cell.toLong() * cropWidth + cells - 1) / cells).toInt() * group
        }
        val yEdges = IntArray(side + 1) { cell ->
            sourceBounds.top + (cell.toLong() * cropHeight / side).toInt()
        }
        val xBins = completeCfaBins(xEdges, repeat)
        val yBins = completeCfaBins(yEdges, repeat)
        val shading = LensShading(metadata)
        val rgb = FloatArray(side * side * 3)
        val sums = LongArray(3)
        val counts = IntArray(3)
        val calibrated = FloatArray(3)
        val offset = samples.position()

        for (cellY in 0 until side) {
            for (cellX in 0 until side) {
                sums.fill(0)
                counts.fill(0)
                for (y in yBins[cellY]) {
                    val row = offset + y * rowStride
                    val phaseRow = ((y - cfaOriginY) and (repeat - 1)) * repeat
                    for (x in xBins[cellX]) {
                        val channel = colorAt[phaseRow + ((x - cfaOriginX) and (repeat - 1))].toInt()
                        sums[channel] += (samples.get(row + x * columnStride).toInt() and 0xffff).toLong()
                        counts[channel]++
                    }
                }
                val u = (cellX + 0.5f) / side
                val v = (cellY + 0.5f) / side
                for (channel in 0..2) {
                    val mean = sums[channel].toFloat() / counts[channel]
                    val signal = (mean - pedestal[channel]).coerceAtLeast(0f) / sensorRange
                    calibrated[channel] = (signal * shading.gain(channel, u, v) * whiteBalance[channel]).coerceIn(0f, 1f)
                }
                val cellOffset = (cellY * side + cellX) * 3
                for (channel in 0..2) {
                    val index = channel * 3
                    rgb[cellOffset + channel] = (
                        cameraToSrgb[index] * calibrated[0] +
                            cameraToSrgb[index + 1] * calibrated[1] +
                            cameraToSrgb[index + 2] * calibrated[2]
                        ).coerceIn(0f, 1f)
                }
            }
        }
        return RawCaptureCfaMeter(rgb, metadata, cropWidth, cropHeight, frameNumber)
    }

    // A very tight crop can place fewer than one CFA period in a nominal bin. Keep the
    // bin center and sample a complete period inside the crop so every color is measured.
    private fun completeCfaBins(edges: IntArray, period: Int): Array<IntRange> = Array(edges.size - 1) { cell ->
        val first = edges[cell]
        val end = edges[cell + 1]
        if (end - first >= period) {
            first until end
        } else {
            val start = ((first + end - period) / 2).coerceIn(edges.first(), edges.last() - period)
            start until start + period
        }
    }

    private fun rgbChannels(channels: FloatArray): FloatArray =
        floatArrayOf(channels[0], (channels[1] + channels[2]) * 0.5f, channels[3])

    private fun profileCameraToSrgb(matrix: FloatArray, gains: FloatArray): FloatArray? {
        if (matrix.size != 9 || matrix.any { !it.isFinite() }) return null
        // The capture matrix already includes WB. Factor it out before applying the native WB clamp.
        val cameraToSrgb = DngSdkColorSpec.multiplyMatrix3x3(profileToSrgb, matrix)
        return FloatArray(cameraToSrgb.size) { cameraToSrgb[it] / gains[it % 3] }
    }

    private class LensShading(metadata: RawMetadata) {
        private val width = metadata.lensShadingMapWidth
        private val height = metadata.lensShadingMapHeight
        private val map = metadata.lensShadingMap?.takeIf {
            width > 0 && height > 0 && it.size >= width.toLong() * height * 4
        }

        fun gain(color: Int, u: Float, v: Float): Float {
            val values = map ?: return 1f
            val x = u * (width - 1)
            val y = v * (height - 1)
            val x0 = x.toInt()
            val y0 = y.toInt()
            val x1 = (x0 + 1).coerceAtMost(width - 1)
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val horizontal = x - x0
            val vertical = y - y0
            fun sample(channel: Int, column: Int, row: Int): Float =
                values[(row * width + column) * 4 + channel].takeIf { it.isFinite() && it > 0f } ?: 1f
            fun interpolate(channel: Int): Float {
                val topLeft = sample(channel, x0, y0)
                val bottomLeft = sample(channel, x0, y1)
                val top = topLeft + (sample(channel, x1, y0) - topLeft) * horizontal
                val bottom = bottomLeft + (sample(channel, x1, y1) - bottomLeft) * horizontal
                return top + (bottom - top) * vertical
            }
            return when (color) {
                0 -> interpolate(0)
                1 -> (interpolate(1) + interpolate(2)) * 0.5f
                else -> interpolate(3)
            }
        }
    }
}
