package com.hinnka.mycamera.ml

import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.Tensor
import java.io.File
import kotlin.math.sqrt

/**
 * Tensor contract required by the app's monocular depth pipeline.
 *
 * The app provides one fixed-size, ImageNet-normalized RGB image and reads a
 * single-channel depth or inverse-depth map from a FLOAT32 or affine-quantized tensor.
 */
internal data class DepthModelContract(
    val inputWidth: Int,
    val inputHeight: Int,
    val inputChannelsFirst: Boolean,
    val inputDataType: DataType,
    val outputTensorIndex: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val outputDataType: DataType,
    val outputTensorCount: Int = 1,
    val inputQuantization: DepthTensorQuantization? = null,
    val outputQuantization: DepthTensorQuantization? = null,
) {
    val supportsGpu: Boolean
        get() = outputTensorCount == 1 && inputDataType == DataType.FLOAT32 && outputDataType == DataType.FLOAT32
}

internal data class DepthTensorQuantization(val scale: Float, val zeroPoint: Int)

// The manager verifies the exact SHA-256 of this export before it reaches the GPU path.
internal val depthPro2Contract = DepthModelContract(
    inputWidth = 504,
    inputHeight = 896,
    inputChannelsFirst = true,
    inputDataType = DataType.FLOAT32,
    outputTensorIndex = 0,
    outputWidth = 504,
    outputHeight = 896,
    outputDataType = DataType.FLOAT32,
)

internal fun inspectImportedDepthModel(file: File): DepthModelContract =
    Interpreter(file, Interpreter.Options().setUseXNNPACK(true)).use { interpreter ->
        interpreter.allocateTensors()
        inspectDepthModelContract(interpreter, imported = true)
    }

internal fun inspectDepthModelContract(interpreter: Interpreter, model: DepthModel): DepthModelContract {
    val imported = model is DepthModel.Imported
    val contract = inspectDepthModelContract(interpreter, imported)
    if (imported) return contract
    require(contract.inputDataType == DataType.FLOAT32 &&
        contract.outputDataType == DataType.FLOAT32 && interpreter.outputTensorCount == 1
    ) { "Depth model $model requires a FLOAT32 RGB input and one FLOAT32 depth output" }
    if (model == DepthModel.APPLE_DEPTH_PRO_2) {
        val outputShape = interpreter.getOutputTensor(contract.outputTensorIndex).shape()
        require(contract == depthPro2Contract &&
            outputShape.contentEquals(intArrayOf(1, depthPro2Contract.outputHeight, depthPro2Contract.outputWidth))
        ) { "Apple Depth Pro 2 requires [1,3,896,504] RGB and [1,896,504] inverse depth" }
    }
    return contract
}

private fun inspectDepthModelContract(interpreter: Interpreter, imported: Boolean): DepthModelContract {
    require(interpreter.inputTensorCount == 1) {
        "Depth model must have exactly one input tensor"
    }

    val inputTensor = interpreter.getInputTensor(0)
    val inputShape = inputTensor.shape()
    require(inputShape.size == 4 && inputShape[0] == 1) {
        "Depth model input must have shape [1, H, W, 3] or [1, 3, H, W], " +
            "actual=${inputShape.contentToString()}"
    }

    val inputChannelsFirst = inputShape[1] == RGB_CHANNEL_COUNT
    val inputChannelsLast = inputShape[3] == RGB_CHANNEL_COUNT
    require(inputChannelsFirst || inputChannelsLast) {
        "Depth model input must contain three RGB channels, " +
            "actual=${inputShape.contentToString()}"
    }
    require(!imported || !(inputChannelsFirst && inputChannelsLast)) {
        "Cannot identify the channel axis of the depth model input: ${inputShape.contentToString()}"
    }

    val inputHeight = if (inputChannelsFirst) inputShape[2] else inputShape[1]
    val inputWidth = if (inputChannelsFirst) inputShape[3] else inputShape[2]
    require(inputWidth > 0 && inputHeight > 0 && (!imported || inputTensor.hasFixedShape(inputShape))) {
        "Depth model input dimensions must be fixed and positive"
    }
    val inputType = inputTensor.dataType()
    require(inputType in SUPPORTED_TENSOR_TYPES) {
        "Unsupported depth model input type: ${inputTensor.dataType()}"
    }
    require(inputWidth.toLong() * inputHeight <= Int.MAX_VALUE / (RGB_CHANNEL_COUNT * Float.SIZE_BYTES)) {
        "Depth model input is too large: ${inputShape.contentToString()}"
    }
    val inputQuantization = inputTensor.depthQuantization()
    require(inputType == DataType.FLOAT32 || inputQuantization != null) {
        "Integer depth model input must have valid affine quantization"
    }

    val outputCandidates = (0 until interpreter.outputTensorCount)
        .mapNotNull { index ->
            createOutputCandidate(index, interpreter.getOutputTensor(index), imported)
        }
        .sortedWith(compareByDescending<DepthOutputCandidate> { it.namePriority }.thenByDescending { it.pixelCount })
    val outputCandidate = outputCandidates.firstOrNull()
        ?: throw IllegalArgumentException(
            "Depth model must expose a FLOAT32, UINT8, or INT8 single-channel depth output"
        )
    if (imported && outputCandidates.size > 1) {
        val next = outputCandidates[1]
        require(outputCandidate.namePriority != next.namePriority || outputCandidate.pixelCount != next.pixelCount) {
            "Cannot identify the depth tensor among competing model outputs"
        }
    }

    return DepthModelContract(
        inputWidth = inputWidth,
        inputHeight = inputHeight,
        inputChannelsFirst = inputChannelsFirst,
        inputDataType = inputType,
        outputTensorIndex = outputCandidate.index,
        outputWidth = outputCandidate.width,
        outputHeight = outputCandidate.height,
        outputDataType = outputCandidate.dataType,
        outputTensorCount = interpreter.outputTensorCount,
        inputQuantization = inputQuantization,
        outputQuantization = outputCandidate.quantization,
    )
}

private fun createOutputCandidate(index: Int, tensor: Tensor, imported: Boolean): DepthOutputCandidate? {
    val dataType = tensor.dataType()
    if (dataType !in SUPPORTED_TENSOR_TYPES) return null
    val shape = tensor.shape()
    if (imported && !tensor.hasFixedShape(shape)) return null
    val (width, height) = resolveSingleChannelSpatialSize(shape) ?: return null
    if (width.toLong() * height > RelativeDepthMapFile.MAX_PIXEL_COUNT) return null
    val quantization = tensor.depthQuantization()
    if (dataType != DataType.FLOAT32 && quantization == null) return null
    val normalizedName = tensor.name().lowercase()
    val isConfidence = CONFIDENCE_OUTPUT_NAME_HINTS.any(normalizedName::contains)
    if (imported && isConfidence) return null
    val namePriority = when {
        isConfidence -> 0
        DEPTH_OUTPUT_NAME_HINTS.any(normalizedName::contains) -> 2
        else -> 1
    }
    return DepthOutputCandidate(
        index = index,
        width = width,
        height = height,
        dataType = dataType,
        quantization = quantization,
        namePriority = namePriority,
    )
}

private fun resolveSingleChannelSpatialSize(shape: IntArray): Pair<Int, Int>? {
    if (shape.any { it <= 0 }) return null
    return when (shape.size) {
        1 -> resolveFlattenedSquare(shape[0])
        2 -> if (shape[0] == 1) resolveFlattenedSquare(shape[1]) ?: (shape[1] to 1) else shape[1] to shape[0]
        3 -> when {
            shape[0] == 1 -> shape[2] to shape[1]
            shape[2] == 1 -> shape[1] to shape[0]
            else -> null
        }
        4 -> when {
            shape[0] != 1 -> null
            shape[1] == 1 -> shape[3] to shape[2]
            shape[3] == 1 -> shape[2] to shape[1]
            else -> null
        }
        else -> null
    }
}

private fun resolveFlattenedSquare(elementCount: Int): Pair<Int, Int>? {
    val side = sqrt(elementCount.toDouble()).toInt()
    return if (side * side == elementCount) side to side else null
}

private fun Tensor.hasFixedShape(shape: IntArray): Boolean = shape.contentEquals(shapeSignature())

private fun Tensor.depthQuantization(): DepthTensorQuantization? {
    val zeroPointRange = when (dataType()) {
        DataType.UINT8 -> 0..255
        DataType.INT8 -> -128..127
        else -> return null
    }
    val params = quantizationParams()
    val scale = params.scale
    return if (scale.isFinite() && scale > 0f && params.zeroPoint in zeroPointRange) {
        DepthTensorQuantization(scale, params.zeroPoint)
    } else {
        null
    }
}

private data class DepthOutputCandidate(
    val index: Int,
    val width: Int,
    val height: Int,
    val dataType: DataType,
    val quantization: DepthTensorQuantization?,
    val namePriority: Int,
) {
    val pixelCount: Long get() = width.toLong() * height
}

private const val RGB_CHANNEL_COUNT = 3
private val SUPPORTED_TENSOR_TYPES = setOf(DataType.FLOAT32, DataType.UINT8, DataType.INT8)
private val DEPTH_OUTPUT_NAME_HINTS = listOf("depth", "disparity", "inverse_depth", "inv_depth")
private val CONFIDENCE_OUTPUT_NAME_HINTS = listOf("confidence", "conf", "uncertainty")
