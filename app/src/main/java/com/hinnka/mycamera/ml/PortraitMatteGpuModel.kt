package com.hinnka.mycamera.ml

import android.content.Context
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** GPU runner for the portrait model's RGB, guide, and two alpha tensors. */
internal class PortraitMatteGpuModel private constructor(
    private val model: CompiledModel,
    private val inputs: List<TensorBuffer>,
    private val outputs: List<TensorBuffer>,
    inputElementCounts: IntArray,
    private val refinedOutputIndex: Int,
    private val refinedElementCount: Int,
) : AutoCloseable {
    // LiteRT 2.3.2 transfers FLOAT32 tensor data through arrays on the JVM.
    private val rgbScratch = FloatArray(inputElementCounts[0])
    private val coarseScratch = FloatArray(inputElementCounts[1])

    fun run(rgb: ByteBuffer, coarseAlpha: ByteBuffer, refinedAlpha: ByteBuffer) {
        requireFloatBuffer(rgb, rgbScratch.size, "RGB")
        requireFloatBuffer(coarseAlpha, coarseScratch.size, "coarse alpha")
        requireFloatBuffer(refinedAlpha, refinedElementCount, "refined alpha")

        rgb.asFloatBuffer().get(rgbScratch)
        coarseAlpha.asFloatBuffer().get(coarseScratch)
        inputs[0].writeFloat(rgbScratch)
        inputs[1].writeFloat(coarseScratch)
        model.run(inputs, outputs)
        val refined = outputs[refinedOutputIndex].readFloat()
        check(refined.size == refinedElementCount) {
            "Unexpected portrait matte GPU output size: ${refined.size}, expected $refinedElementCount"
        }
        refinedAlpha.asFloatBuffer().put(refined)
    }

    override fun close() = closeResources(inputs + outputs + model)

    companion object {
        private const val TAG = "PortraitMatteGpuModel"

        /** Accepts the tensor element counts in interpreter order after shape validation. */
        fun create(
            context: Context,
            assetName: String,
            modelSizeBytes: Int,
            inputElementCounts: IntArray,
            outputElementCounts: IntArray,
            refinedOutputIndex: Int,
        ): PortraitMatteGpuModel {
            require(inputElementCounts.size == 2 && outputElementCounts.size == 2)
            require(inputElementCounts.all { it > 0 } && outputElementCounts.all { it > 0 })
            require(refinedOutputIndex == 1 && outputElementCounts[refinedOutputIndex] == inputElementCounts[1]) {
                "Portrait matte GPU output 1 must have the same element count as the coarse alpha input"
            }

            val precision = CompiledModel.GpuOptions.Precision.FP32
            val cache = MlDelegateCacheFactory.create(
                context = context,
                tag = TAG,
                cacheName = "portrait_matte_${precision.name.lowercase()}",
                modelAssetName = assetName,
                modelSizeBytes = modelSizeBytes,
            )
            val model = CompiledModel.create(context.assets, assetName, LiteRtGpuModel.gpuOptions(cache, precision), null)
            var inputs: List<TensorBuffer> = emptyList()
            var outputs: List<TensorBuffer> = emptyList()
            try {
                inputs = model.createInputBuffers()
                outputs = model.createOutputBuffers()
                check(inputs.size == inputElementCounts.size && outputs.size == outputElementCounts.size) {
                    "Unexpected portrait matte GPU tensor counts: inputs=${inputs.size}, outputs=${outputs.size}"
                }
                return PortraitMatteGpuModel(model, inputs, outputs, inputElementCounts,
                    refinedOutputIndex, outputElementCounts[refinedOutputIndex])
            } catch (error: Throwable) {
                closeResources(inputs + outputs + model, error)
                throw error
            }
        }

        private fun requireFloatBuffer(buffer: ByteBuffer, elements: Int, label: String) {
            require(buffer.isDirect && buffer.order() == ByteOrder.nativeOrder() &&
                buffer.position() == 0 && buffer.remaining().toLong() == elements.toLong() * Float.SIZE_BYTES) {
                "Portrait matte $label requires a native-order direct FLOAT32 buffer with $elements elements"
            }
        }

        private fun closeResources(resources: List<AutoCloseable>, cause: Throwable? = null) {
            var failure = cause
            for (resource in resources) {
                try {
                    resource.close()
                } catch (error: Throwable) {
                    if (failure == null) failure = error else if (error !== failure) failure.addSuppressed(error)
                }
            }
            if (cause == null) failure?.let { throw it }
        }
    }
}
