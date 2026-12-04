package com.hinnka.mycamera.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import com.google.ai.edge.litert.CompiledModel
import com.hinnka.mycamera.utils.LargeDirectBuffer
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.utils.StartupTrace
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import com.google.ai.edge.litert.support.tensorbuffer.TensorBuffer
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/** Runs a verified depth model and returns normalized disparity in the input image orientation. */
class DepthEstimator(context: Context, private val model: DepthModel = DepthModel.DEPTH_ANYTHING_V3) {
    private var cpuInterpreter: Interpreter? = null
    private var gpuModel: LiteRtGpuModel? = null
    private var verifiedModelFile: File? = null
    private var modelBuffer: MappedByteBuffer? = null
    private lateinit var contract: DepthModelContract
    private var isInitialized = false
    internal val isReady: Boolean
        get() = isInitialized

    init {
        try {
            val startedAt = SystemClock.elapsedRealtime()
            val modelFile = StartupTrace.measure("DepthEstimator.verifyModel", model.persistedName) {
                DepthModelManager.requireVerifiedModelFile(context, model)
            }
            verifiedModelFile = modelFile
            val verifiedAt = SystemClock.elapsedRealtime()
            contract = when (model) {
                DepthModel.APPLE_DEPTH_PRO_2 -> depthPro2Contract
                DepthModel.DEPTH_ANYTHING_V3 -> {
                    StartupTrace.measure("DepthEstimator.inspectModel", model.persistedName) {
                        Interpreter(mapModelFile(modelFile), Interpreter.Options().setUseXNNPACK(false)).use {
                            inspectDepthModelContract(it, model)
                        }
                    }
                }
            }
            val contractReadyAt = SystemClock.elapsedRealtime()
            PLog.d(TAG, "Depth model $model preparing GPU: verify=${verifiedAt - startedAt}ms, " +
                "contract=${contractReadyAt - verifiedAt}ms")
            gpuModel = createGpuModel(context, modelFile)
            val gpuReadyAt = SystemClock.elapsedRealtime()
            if (gpuModel == null) {
                cpuInterpreter = createCpuInterpreter(modelFile)
            }
            isInitialized = true
            PLog.d(
                TAG,
                "Depth model $model ready: backend=${if (gpuModel != null) "GPU" else "CPU"} " +
                    "input=${contract.inputWidth}x${contract.inputHeight} output=${contract.outputWidth}x${contract.outputHeight} " +
                    "inputLayout=${if (contract.inputChannelsFirst) "NCHW" else "NHWC"} " +
                    "gpuStartup=${gpuReadyAt - contractReadyAt}ms total=${SystemClock.elapsedRealtime() - startedAt}ms"
            )
        } catch (e: Exception) {
            close()
            PLog.e(TAG, "Error initializing depth model $model", e)
        }
    }

    private fun createGpuModel(context: Context, file: File): LiteRtGpuModel? {
        val precision = when (model) {
            DepthModel.DEPTH_ANYTHING_V3 -> CompiledModel.GpuOptions.Precision.FP16
            DepthModel.APPLE_DEPTH_PRO_2 -> CompiledModel.GpuOptions.Precision.FP32
        }
        val cacheName = when (model) {
            DepthModel.DEPTH_ANYTHING_V3 -> "depth_fp16"
            DepthModel.APPLE_DEPTH_PRO_2 -> "depth_pro_2_fp32"
        }
        return try {
            val cache = MlDelegateCacheFactory.create(
                context = context,
                tag = TAG,
                cacheName = cacheName,
                modelAssetName = file.name,
                modelSizeBytes = file.length().toInt(),
                modelFingerprint = model.sha256,
            )
            StartupTrace.measure("DepthEstimator.CompiledModel(GPU)", model.persistedName) {
                LiteRtGpuModel.fromFile(
                    file = file,
                    cache = cache,
                    precision = precision,
                    inputElementCount = contract.inputWidth * contract.inputHeight * RGB_CHANNELS,
                    outputElementCount = contract.outputWidth * contract.outputHeight,
                )
            }
        } catch (e: Exception) {
            PLog.w(TAG, "LiteRT GPU unavailable for depth model $model, falling back to CPU", e)
            null
        }
    }

    private fun mapModelFile(file: File): MappedByteBuffer =
        modelBuffer ?: StartupTrace.measure("DepthEstimator.mapModelFile", model.persistedName) {
            FileInputStream(file).channel.use { channel ->
                channel.map(FileChannel.MapMode.READ_ONLY, 0L, channel.size())
            }
        }.also { modelBuffer = it }

    private fun createCpuInterpreter(file: File): Interpreter {
        val startedAt = SystemClock.elapsedRealtime()
        val interpreter = StartupTrace.measure("DepthEstimator.Interpreter(CPU)", model.persistedName) {
            Interpreter(mapModelFile(file), Interpreter.Options().setNumThreads(CPU_THREADS).setUseXNNPACK(true))
        }
        try {
            check(inspectDepthModelContract(interpreter, model) == contract) {
                "Depth model $model has a different tensor contract on CPU"
            }
        } catch (error: Throwable) {
            interpreter.close()
            throw error
        }
        PLog.d(TAG, "Depth model $model CPU ready: startup=${SystemClock.elapsedRealtime() - startedAt}ms")
        return interpreter
    }

    /**
     * Estimates depth for the given bitmap.
     * @param inputBitmap Original image bitmap.
     * @return Normalized disparity at the model output resolution (rotated back to the
     * input orientation), or null if failed.
     */
    fun estimateDepth(inputBitmap: Bitmap): RelativeDepthMap? {
        if (!isInitialized) {
            PLog.e(TAG, "DepthEstimator is not initialized")
            return null
        }
        val rotate = contract.inputWidth != contract.inputHeight &&
            (inputBitmap.width > inputBitmap.height) != (contract.inputWidth > contract.inputHeight)
        return try {
            val input = floatInput(readModelInputPixels(inputBitmap, rotate))
            val raw = runGpu(input) ?: runCpu(input)
            val disparity = when (model) {
                DepthModel.DEPTH_ANYTHING_V3 -> depthToDisparity(raw)
                DepthModel.APPLE_DEPTH_PRO_2 -> raw
            }
            val map = normalize(disparity, contract.outputWidth, contract.outputHeight)
            if (rotate) rotateBack(map) else map
        } catch (e: Exception) {
            PLog.e(TAG, "Error during inference for depth model $model", e)
            null
        }
    }

    /**
     * GPU failures disable that backend for this estimator. DA3 has historically
     * returned a constant tensor on delegate failure. Depth Pro 2 inverse depth
     * can legitimately be flat, including zero for a distant scene.
     */
    private fun runGpu(input: FloatArray): FloatArray? {
        val gpu = gpuModel ?: return null
        val output = try {
            gpu.run(input)
        } catch (error: Exception) {
            PLog.w(TAG, "GPU inference failed for depth model $model, switching to CPU", error)
            switchToCpu(gpu)
            return null
        }
        var min = Float.POSITIVE_INFINITY
        var max = Float.NEGATIVE_INFINITY
        var finite = true
        for (value in output) {
            if (!value.isFinite()) {
                finite = false
                break
            }
            if (value < min) min = value
            if (value > max) max = value
        }
        val valid = when (model) {
            DepthModel.DEPTH_ANYTHING_V3 -> finite && max > min
            DepthModel.APPLE_DEPTH_PRO_2 -> finite && min >= 0f
        }
        if (valid) return output
        PLog.e(TAG, "Invalid GPU output for $model (finite=$finite min=$min max=$max), switching to CPU")
        switchToCpu(gpu)
        return null
    }

    private fun switchToCpu(gpu: LiteRtGpuModel) {
        gpuModel = null
        runCatching { gpu.close() }.onFailure { PLog.w(TAG, "Unable to close failed GPU depth backend", it) }
        cpuInterpreter = createCpuInterpreter(checkNotNull(verifiedModelFile))
    }

    private fun runCpu(input: FloatArray): FloatArray {
        val interpreter = cpuInterpreter ?: error("CPU depth interpreter is not available")
        val outputBuffer = TensorBuffer.createFixedSize(
            interpreter.getOutputTensor(contract.outputTensorIndex).shape(),
            DataType.FLOAT32,
        )
        val inputBuffer = LargeDirectBuffer.allocate(input.size.toLong() * Float.SIZE_BYTES, "Depth model input")
            ?: throw OutOfMemoryError("Failed to allocate depth model input buffer")
        try {
            inputBuffer.asFloatBuffer().put(input)
            inputBuffer.rewind()
            interpreter.run(inputBuffer, outputBuffer.buffer)
        } finally {
            LargeDirectBuffer.free(inputBuffer)
        }
        return outputBuffer.floatArray
    }

    /**
     * Resizes (and, for [rotate], turns 90 degrees clockwise) the image into the model input
     * size in one Canvas draw, so RGBA_F16 captures never create a full-resolution
     * ARGB_8888 intermediate bitmap.
     */
    private fun readModelInputPixels(inputBitmap: Bitmap, rotate: Boolean): IntArray {
        val width = contract.inputWidth
        val height = contract.inputHeight
        val prepared = if (
            !rotate &&
            inputBitmap.config == Bitmap.Config.ARGB_8888 &&
            inputBitmap.width == width &&
            inputBitmap.height == height
        ) {
            inputBitmap
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { output ->
                val canvas = Canvas(output)
                if (rotate) {
                    // (u, v) -> (width - v, u): the image's top edge becomes the right edge.
                    canvas.translate(width.toFloat(), 0f)
                    canvas.rotate(90f)
                    canvas.drawBitmap(inputBitmap, null, Rect(0, 0, height, width), Paint(Paint.FILTER_BITMAP_FLAG))
                } else {
                    canvas.drawBitmap(inputBitmap, null, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
                }
            }
        }
        val pixels = IntArray(width * height)
        prepared.getPixels(pixels, 0, width, 0, 0, width, height)
        if (prepared !== inputBitmap) prepared.recycle()
        return pixels
    }

    /** ImageNet-normalized RGB channel value. */
    private fun channelValue(pixel: Int, channel: Int): Float {
        val value = when (channel) {
            0 -> (pixel shr 16) and 0xFF
            1 -> (pixel shr 8) and 0xFF
            else -> pixel and 0xFF
        } / 255.0f
        return (value - IMAGENET_MEAN[channel]) / IMAGENET_STD[channel]
    }

    private fun floatInput(pixels: IntArray): FloatArray {
        val out = FloatArray(pixels.size * RGB_CHANNELS)
        if (contract.inputChannelsFirst) {
            for (channel in 0 until RGB_CHANNELS) {
                val base = channel * pixels.size
                for (i in pixels.indices) out[base + i] = channelValue(pixels[i], channel)
            }
        } else {
            for (i in pixels.indices) {
                for (channel in 0 until RGB_CHANNELS) out[i * RGB_CHANNELS + channel] = channelValue(pixels[i], channel)
            }
        }
        return out
    }

    /** DA3 outputs positive depth. Its reciprocal is disparity. */
    private fun depthToDisparity(depth: FloatArray): FloatArray {
        return FloatArray(depth.size) { i ->
            val d = depth[i]
            if (d > 0f) 1f / d else Float.NaN
        }
    }

    /** Normalizes nonnegative finite disparity between the 2nd and 98th percentiles. */
    private fun normalize(values: FloatArray, width: Int, height: Int): RelativeDepthMap {
        val normalizedValues = FloatArray(width * height)
        val validValues = FloatArray(values.size)
        var validCount = 0
        for (value in values) {
            if (value.isFinite() && value >= 0f) validValues[validCount++] = value
        }
        if (validCount == 0) {
            PLog.e(TAG, "Depth output has no finite values")
            return RelativeDepthMap(width, height, normalizedValues)
        }

        validValues.sort(0, validCount)
        val loIndex = (validCount * CLIP_PERCENTILE).toInt().coerceIn(0, validCount - 1)
        val hiIndex = (validCount * (1.0f - CLIP_PERCENTILE)).toInt().coerceIn(0, validCount - 1)
        var min = validValues[loIndex]
        var max = validValues[hiIndex]
        if (min >= max) {
            min = validValues[0]
            max = validValues[validCount - 1]
        }
        val range = (max - min).takeIf { it > 0f } ?: 1f

        val limit = minOf(values.size, normalizedValues.size)
        for (i in 0 until limit) {
            val disparity = values[i]
            val value = if (disparity.isFinite() && disparity >= 0f) disparity else min
            normalizedValues[i] = ((value - min) / range).coerceIn(0.0f, 1.0f)
        }
        return RelativeDepthMap(width, height, normalizedValues)
    }

    /** Inverse of the clockwise input rotation: map (px, py) came from image (py, ow - 1 - px). */
    private fun rotateBack(map: RelativeDepthMap): RelativeDepthMap {
        val ow = map.width
        val oh = map.height
        val values = FloatArray(ow * oh)
        // The restored map is oh wide and ow tall.
        for (y in 0 until ow) {
            for (x in 0 until oh) {
                values[y * oh + x] = map.values[x * ow + (ow - 1 - y)]
            }
        }
        return RelativeDepthMap(oh, ow, values)
    }

    fun close() {
        gpuModel?.close()
        gpuModel = null
        cpuInterpreter?.close()
        cpuInterpreter = null
        modelBuffer = null
        verifiedModelFile = null
        isInitialized = false
    }

    companion object {
        private const val TAG = "DepthEstimator"
        private const val CPU_THREADS = 4
        private const val RGB_CHANNELS = 3
        private const val CLIP_PERCENTILE = 0.02f
        private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
    }
}
