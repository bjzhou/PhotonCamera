package com.hinnka.mycamera.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import com.google.ai.edge.litert.support.common.FileUtil
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

/** Produces a soft portrait guide from RGB and the centers of the detected faces. */
internal class PortraitSegmentationEstimator(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val rgb by lazy(LazyThreadSafetyMode.NONE) { IntArray(SIZE * SIZE) }
    private val inputBuffer by lazy(LazyThreadSafetyMode.NONE) { floatBuffer(SIZE * SIZE * 4) }
    private val outputBuffer by lazy(LazyThreadSafetyMode.NONE) { floatBuffer(SIZE * SIZE) }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var faceDetector: BlazeFaceDetector? = null
    private var interpreter: Interpreter? = null
    private var closed = false

    /** Call detection, estimation, and close on the same inference thread. */
    fun detectFaces(input: Bitmap): List<BlazeFaceDetector.Detection> {
        check(!closed) { "Portrait segmentation is closed" }
        return try {
            val detector = faceDetector ?: BlazeFaceDetector(appContext, MIN_FACE_SCORE).also { faceDetector = it }
            detector.detect(input).filter { face ->
                val box = face.box
                box.width() > 0f && box.height() > 0f && box.centerX() in 0f..<1f && box.centerY() in 0f..<1f
            }
        } catch (error: Exception) {
            PLog.w(TAG, "Could not detect faces for portrait segmentation", error)
            emptyList()
        }
    }

    fun estimate(
        input: Bitmap,
        crop: PortraitMatteRefinement.Crop,
        faces: List<BlazeFaceDetector.Detection>,
    ): SubjectMask? {
        val roi = inferenceRoi(input, crop)
        val anchors = faces.mapNotNull { face ->
            val x = face.box.centerX() * input.width - crop.left
            val y = face.box.centerY() * input.height - crop.top
            if (x !in 0f..<crop.width.toFloat() || y !in 0f..<crop.height.toFloat()) {
                null
            } else {
                val tx = (roi.left + x * roi.width() / crop.width).roundToInt().coerceIn(roi.left, roi.right - 1)
                val ty = (roi.top + y * roi.height() / crop.height).roundToInt().coerceIn(roi.top, roi.bottom - 1)
                tx to ty
            }
        }
        if (anchors.isEmpty()) return null
        return infer(input, crop, roi, anchors)
    }

    private fun inferenceRoi(input: Bitmap, crop: PortraitMatteRefinement.Crop): Rect {
        check(!closed) { "Portrait segmentation is closed" }
        require(crop.left >= 0 && crop.top >= 0 && crop.right <= input.width && crop.bottom <= input.height &&
            crop.width > 0 && crop.height > 0) { "Portrait segmentation crop is outside the image" }
        val scale = minOf(SIZE.toFloat() / crop.width, SIZE.toFloat() / crop.height)
        val width = (crop.width * scale).roundToInt().coerceIn(1, SIZE)
        val height = (crop.height * scale).roundToInt().coerceIn(1, SIZE)
        val left = (SIZE - width) / 2
        val top = (SIZE - height) / 2
        return Rect(left, top, left + width, top + height)
    }

    private fun infer(
        input: Bitmap,
        crop: PortraitMatteRefinement.Crop,
        roi: Rect,
        anchors: List<Pair<Int, Int>>,
    ): SubjectMask? {
        return try {
            prepareInput(input, crop, roi, anchors)
            val model = interpreter ?: loadModel().also { interpreter = it }
            val startedAt = SystemClock.elapsedRealtime()
            outputBuffer.rewind()
            model.run(inputBuffer, outputBuffer)
            val runMs = SystemClock.elapsedRealtime() - startedAt

            val width = roi.width()
            val height = roi.height()
            val values = FloatArray(width * height)
            outputBuffer.rewind()
            val output = outputBuffer.asFloatBuffer()
            for (y in 0 until height) {
                output.position((roi.top + y) * SIZE + roi.left)
                output.get(values, y * width, width)
            }
            val mask = SubjectMask(width, height, values, crop.region(input.width, input.height))
            PLog.d(TAG, "Portrait segmentation: crop=$crop anchors=$anchors run=${runMs}ms")
            mask.takeIf { values.any { it > 0f } }
        } catch (error: Exception) {
            val failed = interpreter
            interpreter = null
            runCatching { failed?.close() }.onFailure { PLog.w(TAG, "Could not close portrait segmenter", it) }
            PLog.w(TAG, "Portrait segmentation failed", error)
            null
        }
    }

    private fun prepareInput(input: Bitmap, crop: PortraitMatteRefinement.Crop, roi: Rect, anchors: List<Pair<Int, Int>>) {
        val rgb = this.rgb
        val inputBuffer = this.inputBuffer
        val resized = Bitmap.createBitmap(
            SIZE, SIZE, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB),
        )
        try {
            val source = if (input.config == Bitmap.Config.HARDWARE) {
                checkNotNull(input.copy(Bitmap.Config.ARGB_8888, false)) { "Cannot read hardware bitmap" }
            } else {
                input
            }
            try {
                Canvas(resized).apply {
                    drawColor(Color.BLACK)
                    drawBitmap(source, Rect(crop.left, crop.top, crop.right, crop.bottom), roi, paint)
                }
                resized.getPixels(rgb, 0, SIZE, 0, 0, SIZE, SIZE)
            } finally {
                if (source !== input) source.recycle()
            }
        } finally {
            resized.recycle()
        }

        inputBuffer.rewind()
        for (y in 0 until SIZE) {
            for (x in 0 until SIZE) {
                val pixel = rgb[y * SIZE + x]
                inputBuffer.putFloat(((pixel ushr 16) and 0xff) / 255f - 0.5f)
                inputBuffer.putFloat(((pixel ushr 8) and 0xff) / 255f - 0.5f)
                inputBuffer.putFloat((pixel and 0xff) / 255f - 0.5f)
                var heat = 0f
                for ((faceX, faceY) in anchors) {
                    heat = maxOf(heat, faceHeat[abs(x - faceX)] * faceHeat[abs(y - faceY)])
                }
                inputBuffer.putFloat(heat)
            }
        }
        inputBuffer.rewind()
    }

    private fun loadModel(): Interpreter {
        val model = Interpreter(
            FileUtil.loadMappedFile(appContext, MODEL_ASSET),
            Interpreter.Options().setNumThreads(CPU_THREADS).setUseXNNPACK(true),
        )
        try {
            check(model.inputTensorCount == 1 && model.outputTensorCount == 1)
            val input = model.getInputTensor(0)
            val output = model.getOutputTensor(0)
            check(input.dataType() == DataType.FLOAT32 && input.shape().contentEquals(intArrayOf(1, SIZE, SIZE, 4)))
            check(output.dataType() == DataType.FLOAT32 && output.shape().contentEquals(intArrayOf(1, SIZE, SIZE, 1)))
            return model
        } catch (error: Throwable) {
            model.close()
            throw error
        }
    }

    override fun close() {
        closed = true
        val model = interpreter
        val detector = faceDetector
        interpreter = null
        faceDetector = null
        try {
            model?.close()
        } finally {
            detector?.close()
        }
    }

    private companion object {
        const val TAG = "PortraitSegmentation"
        const val MODEL_ASSET = "portrait_matte/vakunov.tflite"
        const val SIZE = 256
        const val CPU_THREADS = 4
        const val MIN_FACE_SCORE = 0.65f
        const val FACE_SIGMA = 21f
        val faceHeat = FloatArray(SIZE) { distance -> exp(-distance * distance / (2f * FACE_SIGMA * FACE_SIGMA)) }

        fun floatBuffer(elements: Int): ByteBuffer =
            ByteBuffer.allocateDirect(elements * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
    }
}
