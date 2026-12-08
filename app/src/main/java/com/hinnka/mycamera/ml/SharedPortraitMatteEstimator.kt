package com.hinnka.mycamera.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import com.google.ai.edge.litert.support.common.FileUtil
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.Tensor

/** An image-aligned matte and its optional detail, each kept at its inference resolution. */
internal data class PortraitMatte(val base: SubjectMask, val detail: SubjectMask? = null)

/** Refines the portrait guide from Vakunov, or the depth guide when available. */
internal object SharedPortraitMatteEstimator {
    private const val TAG = "SharedPortraitMatte"
    private const val MODEL_ASSET = "portrait_matte/portrait_matte.tflite"
    private const val WIDTH = 768
    private const val HEIGHT = 1024
    private const val PIXELS = WIDTH * HEIGHT
    private const val CPU_THREADS = 4
    private const val REFINED_OUTPUT = 1
    private const val FOREGROUND_CORE_ALPHA = 0.5f
    private val inputElements = intArrayOf(PIXELS * 3, PIXELS)
    private val outputElements = intArrayOf(PIXELS / 16, PIXELS)

    private val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, TAG).apply { isDaemon = true }
    }.asCoroutineDispatcher()

    // The inference dispatcher owns both backends and the transferable input buffers.
    private var model: PortraitModel? = null
    private var gpuDisabled = false

    suspend fun estimateMask(
        context: Context,
        inputBitmap: Bitmap,
        depthGuide: SubjectMask? = null,
    ): PortraitMatte? =
        withContext(dispatcher) {
            require(depthGuide == null || depthGuide.region == SubjectMaskRegion.FULL) {
                "Portrait matte requires a full-image guide"
            }
            ensureActive()
            val loaded = model ?: PortraitModel().also { model = it }
            val appContext = context.applicationContext
            val faces = loaded.detectFaces(appContext, inputBitmap)
            ensureActive()
            if (faces.isEmpty()) {
                PLog.d(TAG, "Portrait refinement skipped: no face detected")
                return@withContext null
            }
            val wholeImage = PortraitMatteRefinement.Crop(0, 0, inputBitmap.width, inputBitmap.height)
            val portraitGuide = loaded.estimateGuide(appContext, inputBitmap, wholeImage, faces)
            val fullGuide = portraitGuide ?: depthGuide ?: return@withContext null
            PLog.d(TAG, "Portrait matte full guide: source=${if (portraitGuide == null) "depth" else "Vakunov"} faces=${faces.size}")
            ensureActive()
            val full = try {
                loaded.estimate(appContext, inputBitmap, fullGuide, wholeImage)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                discardModel()
                PLog.e(TAG, "Portrait matte inference failed", error)
                return@withContext null
            } ?: return@withContext null
            ensureActive()

            val wholeSubject = PortraitMatteRefinement.plan(full, inputBitmap.width, inputBitmap.height, WIDTH, HEIGHT)
            val head = if (wholeSubject == null) selectHead(full, faces) else null
            val crop = wholeSubject ?: head?.let {
                PortraitMatteRefinement.planHead(full, inputBitmap.width, inputBitmap.height, WIDTH, HEIGHT, it)
            } ?: return@withContext PortraitMatte(full)
            val detailGuide = loaded.estimateGuide(appContext, inputBitmap, crop, faces) ?: full
            ensureActive()
            val detail = try {
                loaded.estimate(appContext, inputBitmap, detailGuide, crop)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                discardModel()
                PLog.w(TAG, "Portrait matte detail inference failed; using full-image result", error)
                null
            }
            ensureActive()
            val accepted = detail?.takeIf {
                if (head == null) PortraitMatteRefinement.accepts(full, it)
                else PortraitMatteRefinement.acceptsHead(full, it, head)
            }
            PLog.d(TAG, "Portrait matte detail: crop=$crop head=${head != null} accepted=${accepted != null}")
            PortraitMatte(full, accepted)
        }

    private fun selectHead(full: SubjectMask, faces: List<BlazeFaceDetector.Detection>): SubjectMaskRegion? =
        faces.asSequence()
            .map { it.box }
            .filter { it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() }
            .mapNotNull { box ->
                val left = box.left.coerceIn(0f, 1f)
                val top = box.top.coerceIn(0f, 1f)
                val right = box.right.coerceIn(0f, 1f)
                val bottom = box.bottom.coerceIn(0f, 1f)
                if (right <= left || bottom <= top || !full.isSubjectAt((left + right) * 0.5f, (top + bottom) * 0.5f)) {
                    null
                } else {
                    SubjectMaskRegion(left, top, right, bottom)
                }
            }
            .maxByOrNull { it.width * it.height }

    private fun discardModel() {
        val failed = model
        model = null
        runCatching { failed?.close() }.onFailure { PLog.w(TAG, "Could not close portrait matte", it) }
    }

    private sealed interface Backend : AutoCloseable {
        val name: String
        fun run(rgb: ByteBuffer, coarseAlpha: ByteBuffer, refinedAlpha: ByteBuffer)
    }

    private class CpuBackend(private val interpreter: Interpreter) : Backend {
        override val name = "CPU/XNNPACK"

        override fun run(rgb: ByteBuffer, coarseAlpha: ByteBuffer, refinedAlpha: ByteBuffer) {
            interpreter.runForMultipleInputsOutputs(arrayOf(rgb, coarseAlpha), mapOf(REFINED_OUTPUT to refinedAlpha))
        }

        override fun close() = interpreter.close()
    }

    private class GpuBackend(private val model: PortraitMatteGpuModel) : Backend {
        override val name = "GPU"

        override fun run(rgb: ByteBuffer, coarseAlpha: ByteBuffer, refinedAlpha: ByteBuffer) =
            model.run(rgb, coarseAlpha, refinedAlpha)

        override fun close() = model.close()
    }

    private fun createBackend(context: Context): Backend {
        val startedAt = SystemClock.elapsedRealtime()
        val mapped = FileUtil.loadMappedFile(context, MODEL_ASSET)
        if (!gpuDisabled) {
            try {
                // The interpreter exposes tensor types and shapes. CompiledModel validates buffer counts.
                Interpreter(mapped, Interpreter.Options().setUseXNNPACK(false)).use(::validateTensors)
                val gpu = PortraitMatteGpuModel.create(
                    context, MODEL_ASSET, mapped.capacity(), inputElements, outputElements, REFINED_OUTPUT,
                )
                PLog.d(TAG, "Portrait matte ready: GPU init=${SystemClock.elapsedRealtime() - startedAt}ms")
                return GpuBackend(gpu)
            } catch (error: Throwable) {
                if (error is CancellationException || (error !is Exception && error !is LinkageError)) throw error
                gpuDisabled = true
                PLog.w(TAG, "Portrait matte GPU compilation unavailable; using CPU/XNNPACK", error)
            }
        }
        mapped.rewind()
        val interpreter = Interpreter(
            mapped,
            Interpreter.Options().apply {
                setNumThreads(CPU_THREADS)
                setUseXNNPACK(true)
            },
        )
        try {
            validateTensors(interpreter)
            PLog.d(TAG, "Portrait matte ready: CPU/XNNPACK threads=$CPU_THREADS " +
                "init=${SystemClock.elapsedRealtime() - startedAt}ms")
            return CpuBackend(interpreter)
        } catch (error: Throwable) {
            interpreter.close()
            throw error
        }
    }

    private fun validateTensors(interpreter: Interpreter) {
        check(interpreter.inputTensorCount == 2 && interpreter.outputTensorCount == 2) {
            "Portrait matte requires two input and two output tensors"
        }
        validateTensor(interpreter.getInputTensor(0), HEIGHT, WIDTH, 3)
        validateTensor(interpreter.getInputTensor(1), HEIGHT, WIDTH, 1)
        validateTensor(interpreter.getOutputTensor(0), HEIGHT / 4, WIDTH / 4, 1)
        validateTensor(interpreter.getOutputTensor(REFINED_OUTPUT), HEIGHT, WIDTH, 1)
    }

    private fun validateTensor(tensor: Tensor, height: Int, width: Int, channels: Int) {
        check(tensor.dataType() == DataType.FLOAT32 &&
            tensor.shape().contentEquals(intArrayOf(1, height, width, channels))) {
            "Unexpected portrait matte tensor ${tensor.name()}: ${tensor.dataType()} ${tensor.shape().contentToString()}"
        }
    }

    private class PortraitModel : AutoCloseable {
        private val rgb by lazy(LazyThreadSafetyMode.NONE) { allocateBuffer(PIXELS * 3) }
        private val coarseAlpha by lazy(LazyThreadSafetyMode.NONE) { allocateBuffer(PIXELS) }
        private val refinedAlpha by lazy(LazyThreadSafetyMode.NONE) { allocateBuffer(PIXELS) }
        private val pixels by lazy(LazyThreadSafetyMode.NONE) { IntArray(PIXELS) }
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var backend: Backend? = null
        private var segmentation: PortraitSegmentationEstimator? = null
        private var segmentationUnavailable = false

        fun detectFaces(context: Context, input: Bitmap): List<BlazeFaceDetector.Detection> =
            useSegmentation(context) { it.detectFaces(input) }.orEmpty()

        fun estimateGuide(
            context: Context,
            input: Bitmap,
            crop: PortraitMatteRefinement.Crop,
            faces: List<BlazeFaceDetector.Detection>,
        ): SubjectMask? {
            if (faces.isEmpty()) return null
            return useSegmentation(context) { it.estimate(input, crop, faces) }
        }

        private fun <T> useSegmentation(context: Context, action: (PortraitSegmentationEstimator) -> T): T? {
            if (segmentationUnavailable) return null
            return try {
                val loaded = segmentation ?: PortraitSegmentationEstimator(context).also { segmentation = it }
                action(loaded)
            } catch (error: Throwable) {
                if (error is CancellationException || (error !is Exception && error !is LinkageError)) throw error
                val failed = segmentation
                segmentation = null
                segmentationUnavailable = true
                runCatching { failed?.close() }.onFailure { PLog.w(TAG, "Could not close portrait segmentation", it) }
                PLog.w(TAG, "Portrait segmentation unavailable; using the available matte guide", error)
                null
            }
        }

        fun estimate(
            context: Context,
            input: Bitmap,
            guide: SubjectMask,
            crop: PortraitMatteRefinement.Crop,
        ): SubjectMask? {
            val startedAt = SystemClock.elapsedRealtime()
            val scale = minOf(WIDTH.toFloat() / crop.width, HEIGHT.toFloat() / crop.height)
            val width = (crop.width * scale).roundToInt().coerceIn(1, WIDTH)
            val height = (crop.height * scale).roundToInt().coerceIn(1, HEIGHT)
            val region = crop.region(input.width, input.height)
            prepareInputs(input, guide, crop, region, width, height)

            val runStartedAt = SystemClock.elapsedRealtime()
            val loaded = backend ?: createBackend(context).also { backend = it }
            val matte = try {
                run(loaded, width, height, region)
            } catch (error: Throwable) {
                if (loaded !is GpuBackend || error is CancellationException ||
                    (error !is Exception && error !is LinkageError)
                ) throw error
                gpuDisabled = true
                backend = null
                runCatching { loaded.close() }.onFailure { PLog.w(TAG, "Could not close portrait matte GPU", it) }
                PLog.w(TAG, "Portrait matte GPU inference failed; retrying on CPU/XNNPACK", error)
                run(createBackend(context).also { backend = it }, width, height, region)
            }
            val peak = matte.values.max()
            PLog.d(TAG, "Portrait matte: backend=${backend?.name} crop=$crop content=${width}x$height " +
                "run=${SystemClock.elapsedRealtime() - runStartedAt}ms " +
                "total=${SystemClock.elapsedRealtime() - startedAt}ms maxAlpha=$peak")
            return matte.takeIf { peak >= FOREGROUND_CORE_ALPHA }
        }

        private fun run(backend: Backend, width: Int, height: Int, region: SubjectMaskRegion): SubjectMask {
            rgb.rewind()
            coarseAlpha.rewind()
            refinedAlpha.rewind()
            backend.run(rgb, coarseAlpha, refinedAlpha)

            val values = FloatArray(width * height)
            refinedAlpha.rewind()
            val output = refinedAlpha.asFloatBuffer()
            for (y in 0 until height) {
                output.position(y * WIDTH)
                output.get(values, y * width, width)
            }
            return SubjectMask(width, height, values, region)
        }

        override fun close() {
            val current = backend
            backend = null
            val currentSegmentation = segmentation
            segmentation = null
            try {
                current?.close()
            } finally {
                currentSegmentation?.close()
            }
        }

        private fun prepareInputs(
            input: Bitmap,
            guide: SubjectMask,
            crop: PortraitMatteRefinement.Crop,
            region: SubjectMaskRegion,
            width: Int,
            height: Int,
        ) {
            val pixels = this.pixels
            val rgb = this.rgb
            val coarseAlpha = this.coarseAlpha
            val resized = Bitmap.createBitmap(
                width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB),
            )
            try {
                val source = if (input.config == Bitmap.Config.HARDWARE) {
                    checkNotNull(input.copy(Bitmap.Config.ARGB_8888, false)) { "Cannot read hardware bitmap" }
                } else {
                    input
                }
                try {
                    Canvas(resized).drawBitmap(
                        source, Rect(crop.left, crop.top, crop.right, crop.bottom), Rect(0, 0, width, height), paint,
                    )
                    resized.getPixels(pixels, 0, width, 0, 0, width, height)
                } finally {
                    if (source !== input) source.recycle()
                }
            } finally {
                resized.recycle()
            }

            rgb.rewind()
            coarseAlpha.rewind()
            // The upright image and its guide occupy the same top-left inference ROI.
            // Pixels outside the ROI are black in RGB and zero in the guide.
            for (y in 0 until HEIGHT) {
                val row = y * width
                val v = region.top + (y + 0.5f) / height * region.height
                for (x in 0 until WIDTH) {
                    val inContent = x < width && y < height
                    val pixel = if (inContent) pixels[row + x] else 0
                    rgb.putFloat(((pixel ushr 16) and 0xff) / 255f)
                    rgb.putFloat(((pixel ushr 8) and 0xff) / 255f)
                    rgb.putFloat((pixel and 0xff) / 255f)
                    val alpha = if (inContent) {
                        val u = region.left + (x + 0.5f) / width * region.width
                        guide.sample(u, v)
                    } else {
                        0f
                    }
                    coarseAlpha.putFloat(alpha)
                }
            }
            rgb.rewind()
            coarseAlpha.rewind()
        }
    }

    private fun allocateBuffer(elements: Int): ByteBuffer =
        ByteBuffer.allocateDirect(elements * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
}
