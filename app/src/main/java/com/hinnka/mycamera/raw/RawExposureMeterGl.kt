package com.hinnka.mycamera.raw

import android.content.Context
import android.graphics.Rect
import android.hardware.camera2.CaptureResult
import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.lut.VideoRenderTiming
import com.hinnka.mycamera.lut.compute
import com.hinnka.mycamera.lut.cpu
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.utils.PLog
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Solves exposure from the source frame on the GL context that owns its texture. */
internal class RawExposureMeterGl(context: Context, private val timing: VideoRenderTiming? = null) {
    private val assets = context.applicationContext.assets
    private val toSrgb by lazy {
        RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.SRGB)
    }
    private var pipeline: Pipeline? = null
    private var attempted = false
    private val output = RawGlesTexture()
    private val display = RawGlesTexture()
    private var lastTimestampNs = 0L

    fun prepare(
        source: RawPreviewDemosaicGl.Frame,
        plan: RawExposureMeteringPlan,
        maxHdrRatio: Float,
        timestampNs: Long,
    ): Int = timing.cpu("raw.ae.total") {
        val baseline = DngBaselineExposure.exactGain(source.metadata.baselineExposure)
        val exposure = measure(
            source.bayer.textureId, source.crop.outputBounds, source.crop.samplingArea, source.metadata,
            plan, maxHdrRatio, baseline, source.bayer,
        )
        if (exposure == 0) return@cpu 0
        val tet = sourceExposure(source.metadata)?.tet ?: return@cpu 0
        smooth(exposure, tet, baseline, timestampNs)
    }

    fun prepareCaptureBayer(
        textureId: Int,
        sourceBounds: Rect,
        metadata: RawMetadata,
        maxHdrRatio: Float,
        plan: RawExposureMeteringPlan,
        sourceBaselineGain: Float = DngBaselineExposure.exactGain(metadata.baselineExposure),
    ): Int = measure(
        textureId, sourceBounds, PhotonPgtmSamplingArea(
            sourceBounds.left.toDouble() / metadata.width, sourceBounds.top.toDouble() / metadata.height,
            sourceBounds.width().toDouble() / metadata.width, sourceBounds.height().toDouble() / metadata.height,
        ),
        metadata, plan, maxHdrRatio, sourceBaselineGain, RawPreviewDemosaicGl.BayerTexture(textureId, 0, 0),
    )

    fun prepareDeveloped(
        profileTexture: Int,
        width: Int,
        height: Int,
        profileToLinearSrgb: FloatArray,
        metadata: RawMetadata,
        maxHdrRatio: Float,
        plan: RawExposureMeteringPlan,
        sourceBounds: Rect = Rect(0, 0, width, height),
        sourceBaselineGain: Float = DngBaselineExposure.exactGain(metadata.baselineExposure),
    ): Int {
        if (!Rect(0, 0, width, height).contains(sourceBounds)) return 0
        return measure(
            profileTexture, sourceBounds, PhotonPgtmSamplingArea.FULL, metadata, plan, maxHdrRatio, sourceBaselineGain,
            developedMatrix = profileToLinearSrgb,
        )
    }

    private fun measure(
        textureId: Int,
        bounds: Rect,
        shadingArea: PhotonPgtmSamplingArea,
        metadata: RawMetadata,
        plan: RawExposureMeteringPlan,
        maxHdrRatio: Float,
        baselineGain: Float,
        bayer: RawPreviewDemosaicGl.BayerTexture? = null,
        developedMatrix: FloatArray? = null,
    ): Int {
        if (textureId == 0 || bounds.isEmpty || !baselineGain.isFinite() || baselineGain <= 0f) return 0
        val exposure = sourceExposure(metadata) ?: return 0
        val calibration = calibration(metadata, developedMatrix) ?: return 0
        val period = if (bayer != null) calibration.cfaBlock * 2 else 1
        if (bounds.width() < period || bounds.height() < period) return 0
        val area = meteringArea(bounds.width(), bounds.height(), period, plan)
        val width = area.width()
        val height = area.height()
        val longest = maxOf(width, height)
        val boxWidth = boxCount(width, longest, period)
        val boxHeight = boxCount(height, longest, period)
        val meterWidth = 40
        val meterHeight = ((1f / width) * height * meterWidth).roundToInt().coerceIn(1, 160)
        val passes = resources() ?: return 0
        if (!output.ensure(1, 1, GLES30.GL_RGBA32F)) return 0

        val map = metadata.lensShadingMap.takeIf { bayer != null }
        val gridWidth = if (map == null) 1 else metadata.lensShadingMapWidth
        val gridHeight = if (map == null) 1 else metadata.lensShadingMapHeight
        if (gridWidth <= 0 || gridHeight <= 0 || (map != null && map.size != gridWidth * gridHeight * 4)) return 0
        val lenses = map ?: IDENTITY_SHADING
        val cells = meterWidth * meterHeight
        val boxes = boxWidth * boxHeight
        val window = plan.local
        val faceCount = plan.faces.size
        val scaleX = bounds.width().toFloat() / width
        val scaleY = bounds.height().toFloat() / height
        val offsetX = area.left.toFloat() / width
        val offsetY = area.top.toFloat() / height
        val activeX = (shadingArea.originH + area.left.toDouble() / bounds.width() * shadingArea.extentH).toFloat()
        val activeY = (shadingArea.originV + area.top.toDouble() / bounds.height() * shadingArea.extentV).toFloat()
        val activeWidth = shadingArea.extentH.toFloat() / scaleX
        val activeHeight = shadingArea.extentV.toFloat() / scaleY

        timing.cpu("raw.ae.upload") {
            passes.updateLensGrid(lenses)
            passes.updateFaces(plan.faces, scaleX, scaleY, offsetX, offsetY)
        }
        timing.compute("raw.ae.boxes") {
            val boxPass = if (bayer != null) passes.bayerBoxes else passes.linearBoxes
            boxPass.use()
            passes.bind(passes.boxes.ensure(boxes * 32), 0, passes.reciprocals.id)
            GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
            GLES31.glBindSampler(0, 0)
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, textureId)
            with(boxPass) {
                ints("uCropSize", width, height)
                ints("uBoxSize", boxWidth, boxHeight)
                if (bayer != null) {
                    int("uRaw", 0)
                    ints("uRawPacking", bayer.packingShift, bayer.packedXOffset)
                    ints("uRawOrigin", bounds.left + area.left, bounds.top + area.top)
                    int("uCfaBlock", calibration.cfaBlock)
                    floats("uBoxAxisReciprocal", 1f / boxWidth, 1f / boxHeight)
                    val phases = calibration.phases
                    GLES31.glUniform4i(location("uPhase"), phases[0], phases[1], phases[2], phases[3])
                    GLES31.glUniform1ui(location("uWhite"), metadata.whiteLevel.toInt())
                } else {
                    int("uSource", 0)
                    ints("uOrigin", bounds.left + area.left, bounds.top + area.top)
                    float("uSignalScale", calibration.sensorRange.toFloat())
                }
            }
            passes.dispatch(GlesComputeWorkGroup.imageGroupCount(boxWidth), GlesComputeWorkGroup.imageGroupCount(boxHeight))
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, 0)
        }

        timing.compute("raw.ae.split") {
            passes.bayerSplit.use()
            passes.bind(passes.boxes.id, passes.split.ensure(cells * 32), passes.reciprocals.id)
            passes.bayerSplit.ints("uBoxSize", boxWidth, boxHeight)
            passes.bayerSplit.ints("uSplitSize", meterWidth, meterHeight)
            passes.dispatch(GlesComputeWorkGroup.imageGroupCount(meterWidth), GlesComputeWorkGroup.imageGroupCount(meterHeight))
        }

        timing.compute("raw.ae.calibrateRows") {
            passes.calibrateRows.use()
            passes.bind(passes.split.id, passes.shading.id, passes.shaded.ensure(cells * 32), passes.rows.ensure(meterHeight * 16))
            with(passes.calibrateRows) {
                ints("uGridSize", gridWidth, gridHeight)
                floats("uBlack", calibration.black[0], calibration.black[1], calibration.black[2])
                floats("uHalfCell", .5f / meterWidth, .5f / meterHeight)
                floats("uLensArea", activeX, activeY, activeWidth, activeHeight)
                int("uWidth", meterWidth)
            }
            passes.dispatch(meterHeight)
        }

        timing.compute("raw.ae.calibrateEncode") {
            passes.calibrateEncode.use()
            passes.bind(passes.shaded.id, passes.rows.id, passes.calibrated.ensure(32 + cells * 32))
            with(passes.calibrateEncode) {
                GLES31.glUniformMatrix3fv(location("uMatrix"), 1, false, calibration.matrix, 0)
                val wb = calibration.whiteBalance
                floats("uWhiteBalance", wb[0], wb[1], wb[2])
                float("uShortTet", exposure.tet)
                int("uSensorRange", calibration.sensorRange)
                ints("uSize", meterWidth, meterHeight)
            }
            passes.dispatch(1)
        }

        timing.compute("raw.ae.weights") {
            passes.clipReduce.use()
            passes.bind(passes.boxes.id, passes.calibrated.id)
            passes.clipReduce.int("uBoxCount", boxes)
            passes.dispatch(1)

            passes.spatial.use()
            passes.bind(passes.metering.ensure(64 + cells * 16), passes.faceRegions.id, passes.calibrated.id)
            with(passes.spatial) {
                ints("uSize", meterWidth, meterHeight)
                ints("uFrameSize", width, height)
                int("uMeteringMode", plan.mode.ordinal)
                int("uIsolatedSpot", if (plan.mode == MeteringMode.SPOT && faceCount == 0) 1 else 0)
                floats("uWindow", (window?.center?.first ?: .5f) * scaleX - offsetX,
                    (window?.center?.second ?: .5f) * scaleY - offsetY,
                    (window?.radiusX ?: 0f) * scaleX, (window?.radiusY ?: 0f) * scaleY)
                val tuning = plan.tuning
                floats("uLocalWeights", tuning.centerWeight, tuning.spotWeight, tuning.highlightWeight, tuning.highlightLumaStrength)
                floats("uFaceFractions", tuning.faceShortFraction, tuning.faceLongFraction)
                int("uFaceCount", faceCount)
                float("uBaseTetMs", exposure.tet)
            }
            passes.dispatch(1)
        }

        passes.match(meterWidth, meterHeight, exposure.sensitivity)

        timing.compute("raw.ae.solve") {
            passes.solve.use()
            passes.bind(passes.records.id, passes.calibrated.id, passes.metering.id, passes.curves.id)
            with(passes.solve) {
                ints("uAnalysisSize", meterWidth, meterHeight)
                floats("uShotTetBounds", exposure.minimumTet, exposure.maximumTet)
                floats("uLogShotTetBounds", RawExposureUniformMath.logTet(exposure.minimumTet),
                    RawExposureUniformMath.logTet(exposure.maximumTet))
                floats("uSaturation", 1f, 1.67f)
            }
            passes.dispatch(2)
        }

        timing.compute("raw.ae.finalize") {
            val longEv = metadata.exposureCompensation + plan.tuning.longExposureTargetEv
            val shortEv = metadata.exposureCompensation + plan.tuning.shortExposureTargetEv
            val longGain = RawExposureUniformMath.compensationGain(longEv)
            val shortGain = if (shortEv == longEv) longGain else RawExposureUniformMath.compensationGain(shortEv)
            passes.finalizeExposure.use()
            passes.bind(passes.calibrated.id, passes.metering.id, passes.curves.id)
            with(passes.finalizeExposure) {
                ints("uAnalysisSize", meterWidth, meterHeight)
                floats("uShotTetBounds", exposure.minimumTet, exposure.maximumTet)
                floats("uExposureGains", shortGain, longGain)
                floats("uExposureControls", exposure.tet, baselineGain,
                    RawSceneExposureMath.normalizeConfiguredMaxHdrRatio(maxHdrRatio))
                floats("uSaturation", 1f, 1.67f)
            }
            GLES31.glBindImageTexture(0, output.id, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
            GLES31.glDispatchCompute(1, 1, 1)
            GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)
            GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
        }

        return finishDispatch(output.id)
    }

    private fun smooth(exposure: Int, tet: Float, baselineGain: Float, timestampNs: Long): Int {
        val passes = pipeline ?: return 0
        if (!display.ensure(1, 1, GLES30.GL_RGBA32F)) return 0
        timing.compute("raw.ae.smooth") {
            passes.displayExposure.use()
            passes.bind(passes.displayHistory.id)
            GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
            GLES31.glBindSampler(0, 0)
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, exposure)
            with(passes.displayExposure) {
                int("solvedExposure", 0)
                floats("uFrameExposure", tet, baselineGain)
                int("uReset", if (lastTimestampNs == 0L) 1 else 0)
                float("uMaximumEvChange", ((timestampNs - lastTimestampNs).coerceAtLeast(0L) * DISPLAY_EV_PER_NS).toFloat())
            }
            GLES31.glBindImageTexture(0, display.id, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
            GLES31.glDispatchCompute(1, 1, 1)
            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
                GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)
            GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, 0)
        }

        val texture = finishDispatch(display.id)
        if (texture != 0) lastTimestampNs = maxOf(lastTimestampNs, timestampNs)
        return texture
    }

    private fun finishDispatch(texture: Int): Int {
        for (i in 0 until STORAGE_BINDINGS) GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, i, 0)
        val error = GLES31.glGetError()
        if (error != GLES31.GL_NO_ERROR) {
            PLog.e(TAG, "RAW exposure dispatch failed, GL error 0x${error.toString(16)}")
            return 0
        }
        return texture
    }

    private fun resources(): Pipeline? {
        if (attempted) return pipeline
        attempted = true
        val count = IntArray(1)
        GLES31.glGetIntegerv(GLES31.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, count, 0)
        if (count[0] < STORAGE_BINDINGS) return null
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS, count, 0)
        if (count[0] < STORAGE_BINDINGS) return null
        val bytes = LongArray(1)
        GLES31.glGetInteger64v(GLES31.GL_MAX_SHADER_STORAGE_BLOCK_SIZE, bytes, 0)
        if (bytes[0] < RECORD_BYTES + FACTOR_BYTES) return null
        val candidate = Pipeline()
        pipeline = try {
            timing.cpu("raw.ae.init") { candidate.initialize() }
            candidate
        } catch (error: Exception) {
            PLog.e(TAG, "Unable to initialize the RAW exposure meter: ${error.message}")
            candidate.release()
            null
        }
        return pipeline
    }

    fun reset() {
        pipeline = null
        attempted = false
        output.detach()
        display.detach()
        clearHistory()
    }

    fun release() {
        pipeline?.release()
        output.release()
        display.release()
        reset()
    }

    fun clearHistory() {
        lastTimestampNs = 0L
    }

    private data class Calibration(
        val cfaBlock: Int,
        val phases: IntArray,
        val black: FloatArray,
        val whiteBalance: FloatArray,
        val matrix: FloatArray,
        val sensorRange: Int,
    )

    private data class SourceExposure(
        val tet: Float,
        val sensitivity: Float,
        val minimumTet: Float,
        val maximumTet: Float,
    )

    private fun sourceExposure(metadata: RawMetadata): SourceExposure? {
        val aperture = metadata.aperture
        val iso = metadata.iso
        val minIso = metadata.minimumSensitivityIso.takeIf { it > 0 } ?: RawSceneExposureMath.DNG_REFERENCE_SENSITIVITY_ISO
        val maxAnalog = metadata.maxAnalogSensitivity.takeIf { it >= minIso } ?: maxOf(iso, minIso)
        if (iso <= 0 || metadata.shutterSpeed <= 0L || !aperture.isFinite() || aperture <= 0f ||
            !metadata.exposureCompensation.isFinite()
        ) return null
        val analog = minOf(iso, maxAnalog).toFloat() / minIso
        val digital = maxOf(1f, iso.toFloat() / maxAnalog)
        val shutter = (metadata.shutterSpeed / 1_000_000.0).toFloat()
        val range = RawSceneExposureMath.resolveMgcShotRange(shutter, analog * digital) ?: return null
        val tet = (shutter * analog) * digital
        val sensitivity = minIso.toFloat() / (aperture * aperture)
        if (!tet.isFinite() || tet <= 0f || !sensitivity.isFinite() || sensitivity <= 0f) return null
        return SourceExposure(tet, sensitivity, range.requestMinTetMs, range.maxTetMs)
    }

    private fun calibration(metadata: RawMetadata, developedMatrix: FloatArray?): Calibration? {
        if (developedMatrix == null &&
            metadata.cfaPattern !in RawMetadata.CFA_RGGB..RawMetadata.CFA_QUAD_8X8_BGGR
        ) return null
        val pattern = RawCfaCorrection.cfaPatternBytes(RawCfaCorrection.baseBayerPattern(metadata.cfaPattern))
        val green = pattern.indices.filter { pattern[it] == 1.toByte() }
        val black = metadata.blackLevel
        if (developedMatrix == null && (black.size < 4 || (0..3).any { !black[it].isFinite() || black[it] < 0f } ||
                !metadata.whiteLevel.isFinite())
        ) return null
        val sensorRange = if (developedMatrix != null) 65535
            else (metadata.whiteLevel - maxOf(black[0], black[1], black[2], black[3])).toInt()
        if (sensorRange <= 0) return null
        val cameraMatrix = metadata.camera2ColorCorrectionTransform.takeIf {
            developedMatrix == null && metadata.camera2ColorCorrectionMode == CaptureResult.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
        }
        val gains = if (cameraMatrix == null) metadata.whiteBalanceGains else
            metadata.camera2ColorCorrectionGains ?: metadata.whiteBalanceGains
        if (gains.size < 4 || gains.take(4).any { !it.isFinite() || it <= 0f }) return null
        val wb = floatArrayOf(gains[0], (gains[1] + gains[2]) * .5f, gains[3])
        val correction = metadata.colorCorrectionMatrix
        if (cameraMatrix == null && developedMatrix == null &&
            (correction.size != 9 || !correction.all(Float::isFinite))
        ) return null
        val matrix = cameraMatrix ?: (developedMatrix?.copyOf()
            ?: DngSdkColorSpec.multiplyMatrix3x3(toSrgb, correction)).also {
            for (i in it.indices) it[i] /= wb[i % 3]
        }
        if (matrix.size != 9 || !matrix.all(Float::isFinite)) return null
        return Calibration(
            RawCfaCorrection.expandedBayerBlockSize(metadata.cfaPattern),
            intArrayOf(pattern.indexOf(0), green[0], green[1], pattern.indexOf(2)),
            if (developedMatrix != null) floatArrayOf(0f, 0f, 0f)
            else floatArrayOf(black[0], (black[1] + black[2]) * .5f, black[3]),
            wb, matrix, sensorRange,
        )
    }

    private fun boxCount(size: Int, longest: Int, period: Int): Int {
        val maximum = size / period
        val target = if (longest <= 539) size / maxOf(2, period) else 180 * size / longest
        return target.coerceIn(1, maximum)
    }

    private fun meteringArea(width: Int, height: Int, period: Int, plan: RawExposureMeteringPlan): Rect {
        val window = plan.local
        if (plan.mode != MeteringMode.SPOT || plan.faces.isNotEmpty() || window == null) {
            return Rect(0, 0, width / period * period, height / period * period)
        }
        fun start(center: Float, radius: Float, extent: Int): Int {
            val limit = extent / period * period
            val middle = minOf((center.coerceIn(0f, 1f) * extent).toInt() / period * period, limit - period)
            return minOf(middle, period * ceil((center - radius).coerceIn(0f, 1f) * extent / period).toInt())
        }
        fun end(center: Float, radius: Float, extent: Int): Int {
            val limit = extent / period * period
            val middle = minOf((center.coerceIn(0f, 1f) * extent).toInt() / period * period, limit - period)
            return maxOf(middle + period, ((center + radius).coerceIn(0f, 1f) * extent).toInt() / period * period)
        }
        val (x, y) = window.center
        return Rect(start(x, window.radiusX, width), start(y, window.radiusY, height),
            end(x, window.radiusX, width), end(y, window.radiusY, height))
    }

    private class Program(val id: Int) {
        private val locations = HashMap<String, Int>()
        fun location(name: String) = locations.getOrPut(name) { GLES31.glGetUniformLocation(id, name) }
        fun use() = GLES31.glUseProgram(id)
        fun int(name: String, value: Int) = GLES31.glUniform1i(location(name), value)
        fun ints(name: String, x: Int, y: Int) = GLES31.glUniform2i(location(name), x, y)
        fun float(name: String, value: Float) = GLES31.glUniform1f(location(name), value)
        fun floats(name: String, x: Float, y: Float) = GLES31.glUniform2f(location(name), x, y)
        fun floats(name: String, x: Float, y: Float, z: Float) = GLES31.glUniform3f(location(name), x, y, z)
        fun floats(name: String, x: Float, y: Float, z: Float, w: Float) = GLES31.glUniform4f(location(name), x, y, z, w)
    }

    private class Storage {
        var id = 0
            private set
        private var capacity = 0

        fun ensure(bytes: Int, data: Buffer? = null, immutable: Boolean = false): Int {
            if (id == 0) {
                val generated = IntArray(1)
                GLES31.glGenBuffers(1, generated, 0)
                id = generated[0]
                check(id != 0) { "Cannot allocate exposure storage buffer" }
            }
            if (capacity < bytes) {
                GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, id)
                GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes, data,
                    if (immutable) GLES31.GL_STATIC_DRAW else GLES31.GL_DYNAMIC_DRAW)
                capacity = bytes
            } else if (data != null) {
                GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, id)
                GLES31.glBufferSubData(GLES31.GL_SHADER_STORAGE_BUFFER, 0, bytes, data)
            }
            return id
        }
    }

    private inner class Pipeline {
        private val programs = ArrayList<Program>()
        private val buffers = ArrayList<Storage>()
        val boxes = storage()
        val reciprocals = storage()
        val split = storage()
        val shading = storage()
        val shaded = storage()
        val rows = storage()
        val calibrated = storage()
        val faceRegions = storage()
        val metering = storage()
        val records = storage()
        val curves = storage()
        val displayHistory = storage()
        private val samples = storage()
        private val histograms = storage()
        private val candidateRange = storage()
        private val candidateScores = storage()
        private var lastLensGrid: FloatArray? = null
        private var lensUpload = ByteBuffer.allocateDirect(0)
        private var faceUpload = ByteBuffer.allocateDirect(0)

        lateinit var bayerBoxes: Program
        lateinit var linearBoxes: Program
        lateinit var bayerSplit: Program
        lateinit var calibrateRows: Program
        lateinit var calibrateEncode: Program
        lateinit var clipReduce: Program
        lateinit var spatial: Program
        lateinit var solve: Program
        lateinit var finalizeExposure: Program
        lateinit var displayExposure: Program
        private lateinit var histogramSamples: Program
        private lateinit var weightedHistogram: Program
        private lateinit var queryDescriptor: Program
        private lateinit var findRange: Program
        private lateinit var score: Program
        private lateinit var aggregate: Program

        private fun storage() = Storage().also(buffers::add)

        private fun assetText(name: String) = assets.open("raw_exposure/$name").bufferedReader().use { it.readText() }

        private fun assetBytes(name: String, expectedSize: Int): ByteArray =
            assets.open("raw_exposure/$name").use { it.readBytes() }.also {
                check(it.size == expectedSize) { "Invalid size for $name" }
            }

        private fun uploadColorCurves() {
            val curveBytes = COLOR_CURVE_ENTRIES * Short.SIZE_BYTES
            val encoded = ByteBuffer.wrap(assetBytes("exposure_curves.bin", 2 * curveBytes))
                .order(ByteOrder.LITTLE_ENDIAN)
            val table = ByteBuffer.allocateDirect(COLOR_CURVE_ENTRIES * Float.SIZE_BYTES + curveBytes)
                .order(ByteOrder.nativeOrder())
            for (index in 0 until COLOR_CURVE_ENTRIES) {
                val code = encoded.getShort().toFloat()
                // Preserve the separate Float rounds of the reciprocal and product.
                val reciprocal = 1f / maxOf(index, 1)
                table.putFloat((code * reciprocal).coerceIn(1f, 32767f))
            }
            repeat(curveBytes / Int.SIZE_BYTES) { table.putInt(encoded.getInt()) }
            table.flip()
            curves.ensure(table.remaining(), table, immutable = true)
        }

        private fun program(name: String, vararg snippets: Pair<String, String>): Program {
            var source = assetText("$name.comp")
            for ((marker, file) in snippets) source = source.replace("/* $marker */", assetText("$file.glsl"))
            val id = RawGlesProgram.compileCompute(source, name)
            check(id != 0) { "Unable to build $name" }
            return Program(id).also(programs::add)
        }

        fun initialize() {
            val division = "DIVIDE_NORMAL" to "divide_normal"
            val sceneQ56 = "SCENE_Q56" to "scene_q56"
            bayerBoxes = program("bayer_boxes")
            linearBoxes = program("linear_boxes")
            bayerSplit = program("bayer_split")
            calibrateRows = program("calibrate_rows")
            calibrateEncode = program("calibrate_encode", division)
            clipReduce = program("clip_reduce", division)
            spatial = program("spatial_weights", division)
            histogramSamples = program("histogram_samples", "QUERY_FLOAT" to "histogram_float")
            weightedHistogram = program("weighted_histogram", "QUERY_FLOAT" to "histogram_float")
            queryDescriptor = program("query_descriptor", "QUERY_FLOAT" to "histogram_float", sceneQ56,
                "QUERY_SCENE_MATH" to "scene_math")
            findRange = program("candidate_range")
            score = program("candidate_score")
            aggregate = program("aggregate_targets", "SECONDARY_FACTOR" to "secondary_target_factor")
            val exposureSnippets = arrayOf("EXPOSURE_MATCH" to "exposure_match", "EXPOSURE_FLOAT" to "divide_normal",
                sceneQ56, "EXPOSURE_EXP_MATH" to "exposure_exp", "EXPOSURE_COLOR" to "exposure_color")
            val solveStartedAt = System.nanoTime()
            solve = program("exposure_solve", *exposureSnippets)
            finalizeExposure = program("exposure_finalize", *exposureSnippets)
            PLog.d(TAG, "RAW exposure solve and finalize programs built, took=${(System.nanoTime() - solveStartedAt) / 1_000_000}ms")
            displayExposure = program("exposure_display")
            val recordsAndFactors = ByteBuffer.allocateDirect(RECORD_BYTES + FACTOR_BYTES)
                .put(assetBytes("target_records.bin", RECORD_BYTES))
                .put(assetBytes("secondary_target_factor.bin", FACTOR_BYTES)).apply { position(0) }
            records.ensure(recordsAndFactors.capacity(), recordsAndFactors, immutable = true)
            uploadColorCurves()
            val table = ByteBuffer.allocateDirect(65_537 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            table.put(0, 0f)
            for (i in 1..65_536) table.put(i, 1f / i)
            reciprocals.ensure(65_537 * 4, table, immutable = true)
            histograms.ensure(6 * 256 * 2 * Int.SIZE_BYTES)
            candidateRange.ensure(2 * Int.SIZE_BYTES)
            candidateScores.ensure(LONG_RECORDS * 4)
            displayHistory.ensure(2 * 4)
            check(GLES31.glGetError() == GLES31.GL_NO_ERROR) { "OpenGL could not allocate exposure resources" }
        }

        fun bind(vararg names: Int) {
            names.forEachIndexed { binding, name -> GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, binding, name) }
        }

        fun dispatch(x: Int, y: Int = 1) {
            GLES31.glDispatchCompute(x, y, 1)
            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
        }

        fun updateLensGrid(grid: FloatArray) {
            if (grid.contentEquals(lastLensGrid)) return
            val bytes = grid.size * Float.SIZE_BYTES
            if (lensUpload.capacity() < bytes) lensUpload = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
            val values = lensUpload.asFloatBuffer().put(grid).apply { position(0) }
            shading.ensure(bytes, values)
            lastLensGrid = grid
        }

        fun updateFaces(faces: List<RawExposureMeteringRegion>, sx: Float, sy: Float, ox: Float, oy: Float) {
            val bytes = faces.size * 5 * Float.SIZE_BYTES
            if (bytes == 0) {
                faceRegions.ensure(4)
                return
            }
            if (faceUpload.capacity() < bytes) faceUpload = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
            val values = faceUpload.asFloatBuffer()
            for (face in faces) {
                values.put(face.left * sx - ox).put(face.top * sy - oy)
                    .put(face.right * sx - ox).put(face.bottom * sy - oy).put(face.weight)
            }
            values.position(0)
            faceRegions.ensure(bytes, values)
        }

        fun match(width: Int, height: Int, sensitivity: Float) {
            val cells = width * height
            timing.compute("raw.ae.descriptor") {
                histogramSamples.use()
                bind(samples.ensure(cells * 32), calibrated.id)
                histogramSamples.int("uWidth", width)
                histogramSamples.int("uHeight", height)
                dispatch(GlesComputeWorkGroup.linearGroupCount(cells))
                weightedHistogram.use()
                bind(samples.id, metering.id, histograms.id)
                weightedHistogram.int("uCellCount", cells)
                dispatch(1, 6)
                queryDescriptor.use()
                bind(records.id, histograms.id, calibrated.id)
                with(queryDescriptor) {
                    int("uQueryFirst", 0)
                    int("uUseCalibratedClipping", 1)
                    float("uSensitivity", sensitivity)
                    float("uInitialTarget", 0f)
                    floats("uClipped", 0f, 0f)
                    ints("uCategory", 0, 0)
                }
                dispatch(2)
            }

            timing.compute("raw.ae.match") {
                for (head in 0..1) {
                    val count = if (head == 0) SHORT_RECORDS else LONG_RECORDS
                    val offset = if (head == 0) 2 else 2 + SHORT_RECORDS
                    bind(records.id, metering.id, candidateScores.id, candidateRange.id)
                    findRange.use()
                    bindTableRange(findRange, head, count, offset)
                    dispatch(1)
                    score.use()
                    bindTableRange(score, head, count, offset)
                    score.int("uFixedQuery", 2)
                    // The score shader exits before reading records outside the GPU-selected range.
                    dispatch(GlesComputeWorkGroup.linearGroupCount(count))
                    aggregate.use()
                    aggregate.int("uMode", head)
                    aggregate.int("uTableFirst", offset)
                    aggregate.float("uModifier", 0f)
                    aggregate.int("uSecondaryFactorWordOffset", RECORD_BYTES / Int.SIZE_BYTES)
                    dispatch(1)
                }
            }
        }

        private fun bindTableRange(program: Program, head: Int, count: Int, offset: Int) {
            program.int("uMode", head)
            program.int("uQueryRecord", head)
            program.int("uTableFirst", offset)
            program.int("uCount", count)
        }

        fun release() {
            programs.forEach { GLES31.glDeleteProgram(it.id) }
            val handles = buffers.map { it.id }.filter { it != 0 }.toIntArray()
            if (handles.isNotEmpty()) GLES31.glDeleteBuffers(handles.size, handles, 0)
        }
    }

    private companion object {
        const val TAG = "RawExposureMeterGl"
        const val STORAGE_BINDINGS = 4
        const val SHORT_RECORDS = 5_008
        const val LONG_RECORDS = 23_839
        const val RECORD_BYTES = (SHORT_RECORDS + LONG_RECORDS + 2) * 88
        const val FACTOR_BYTES = 2_182_400
        const val COLOR_CURVE_ENTRIES = 4_096
        const val DISPLAY_EV_PER_NS = 6.0 / 1_000_000_000.0
        val IDENTITY_SHADING = floatArrayOf(1f, 1f, 1f, 1f)
    }
}
