package com.hinnka.mycamera.camera

import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import com.hinnka.mycamera.model.SafeImage
import com.hinnka.mycamera.raw.RawWhiteLevelCorrection
import java.nio.ByteBuffer
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 预览/缓存帧的场景亮度与动态范围统计快照，用于在多帧包围曝光拍摄前动态预估超短帧和长曝光帧的目标 EV。
 */
internal data class BracketSceneStats(
    val source: Source,
    val cameraId: String,
    val capturedElapsedNs: Long,
    val exposureTimeNs: Long,
    val sensitivityIso: Int,
    val clippedFraction: Float,
    val nearClippedFraction: Float,
    val shadowFraction: Float,
    val p10Linear: Float,
    val p25Linear: Float,
    val p50Linear: Float,
    val p95Linear: Float,
    val p99Linear: Float,
    val sampleCount: Int,
) {
    enum class Source {
        RAW_PREVIEW,
        RAW_ZSL_CACHE,
        PREVIEW_HISTOGRAM,
    }
}

internal data class DynamicBracketExposurePlan(
    val shortTargetEv: Float,
    val longTargetEv: Float,
    val source: BracketSceneStats.Source?,
    val baseEv100: Float?,
    val clippedFraction: Float,
    val shadowFraction: Float,
    val p10Linear: Float,
    val p50Linear: Float,
    val p99Linear: Float,
    val reason: String,
) {
    val needsShortFrame: Boolean
        get() = shortTargetEv <= -MIN_EFFECTIVE_SHORT_EV

    val needsLongFrame: Boolean
        get() = longTargetEv >= MIN_EFFECTIVE_LONG_EV

    companion object {
        const val MIN_EFFECTIVE_SHORT_EV = 0.5f
        const val MIN_EFFECTIVE_LONG_EV = 0.4f
    }
}

internal object MultiFrameBracketExposureEstimator {
    private val LN_2 = ln(2.0)

    // 原生 RAW 网格抽样规模（48×36 = 1728 个 2×2 Bayer quad，CPU 耗时 < 0.2ms，零全图解包）
    private const val SAMPLE_GRID_X = 48
    private const val SAMPLE_GRID_Y = 36
    private const val MIN_VALID_SAMPLES = 64

    // RAW 传感器归一化线性阈值
    private const val RAW_CLIP_THRESHOLD = 0.97f
    private const val RAW_NEAR_CLIP_THRESHOLD = 0.72f
    private const val LINEAR_SHADOW_THRESHOLD = 0.03f

    // 预览直方图（sRGB 0..255）阈值
    private const val HISTOGRAM_CLIP_BIN = 251
    private const val HISTOGRAM_SIZE = 256

    // 超短帧动态预估参数
    private const val SHORT_MIN_CLIP_FRACTION = 0.0015f
    private const val SHORT_HIGHLIGHT_PRIORITY_MIN_CLIP_FRACTION = 0.0006f
    private const val SHORT_MIN_P99_TRIGGER = 0.88f
    private const val SHORT_HIGHLIGHT_PRIORITY_P99_TRIGGER = 0.78f
    private const val SENSOR_CLIP_ABOVE_MID_EV = 2.5f
    private const val DAYLIGHT_EXTERIOR_TARGET_EV100 = 14.3f
    private const val MAX_DYNAMIC_SHORT_MAGNITUDE_EV = 4.0f

    // 长曝光帧动态预估参数
    private const val LONG_TARGET_SHADOW_LINEAR = 0.075f
    private const val LONG_NO_NEED_P10_THRESHOLD = 0.085f
    private const val LONG_NO_NEED_SHADOW_FRACTION = 0.04f
    private const val MAX_DYNAMIC_LONG_EV = 3.5f

    const val MAX_STATS_AGE_NS = 1_500_000_000L

    private val srgbToLinearTable = FloatArray(HISTOGRAM_SIZE) { bin ->
        srgbToLinear(bin / 255f)
    }

    /**
     * 直接从预览或 ZSL 缓存的 RAW SafeImage 原始平面抽样统计线性亮度分布（不触发 RAW10/12 全图解包）。
     */
    fun analyzeRawImage(
        image: SafeImage,
        result: CaptureResult,
        characteristics: CameraCharacteristics,
        cameraId: String,
        source: BracketSceneStats.Source,
        capturedElapsedNs: Long,
        levelOverrides: RawPreviewLevelOverrides? = null,
        blackBorderCrop: RawBlackBorderCrop? = null,
    ): BracketSceneStats? {
        val format = image.sourceFormat
        if (format != ImageFormat.RAW_SENSOR && format != ImageFormat.RAW10 && format != ImageFormat.RAW12) {
            return null
        }
        val width = image.width
        val height = image.height
        if (width < 8 || height < 8) return null

        val rawPlanes = runCatching { image.image.planes }.getOrNull() ?: return null
        if (rawPlanes.isEmpty()) return null
        val plane = rawPlanes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride.coerceAtLeast(1)
        val bufferLimit = buffer.limit()
        if (rowStride <= 0 || bufferLimit <= 0) return null

        val blackLevels = resolveBlackLevels(result, characteristics, levelOverrides)
        val blackAvg = (blackLevels[0] + blackLevels[1] + blackLevels[2] + blackLevels[3]) * 0.25f
        val whiteLevel = resolveWhiteLevel(format, result, characteristics, levelOverrides)
        val sensorRange = whiteLevel - blackAvg
        if (!sensorRange.isFinite() || sensorRange <= 1f) return null
        val invRange = 1f / sensorRange

        val bounds = resolveSamplingBounds(width, height, result, characteristics, blackBorderCrop)
        val roiWidth = bounds.width()
        val roiHeight = bounds.height()
        if (roiWidth < 4 || roiHeight < 4) return null

        val cols = minOf(SAMPLE_GRID_X, roiWidth / 2)
        val rows = minOf(SAMPLE_GRID_Y, roiHeight / 2)
        val totalCapacity = cols * rows
        if (totalCapacity < MIN_VALID_SAMPLES) return null

        val meanSamples = FloatArray(totalCapacity)
        val peakSamples = FloatArray(totalCapacity)
        var count = 0
        var clippedCount = 0
        var nearClippedCount = 0
        var shadowCount = 0

        val maxRow = height - 2
        val maxCol = width - 2
        val xAlignMask = if (format == ImageFormat.RAW10) 3.inv() else 1.inv()

        for (ry in 0 until rows) {
            val rawY = bounds.top + ((ry.toLong() * (roiHeight - 2)) / maxOf(1, rows - 1)).toInt()
            val y = (rawY and 1.inv()).coerceIn(0, maxRow)
            val row0 = y * rowStride
            val row1 = (y + 1) * rowStride
            for (rx in 0 until cols) {
                val rawX = bounds.left + ((rx.toLong() * (roiWidth - 2)) / maxOf(1, cols - 1)).toInt()
                val x = (rawX and xAlignMask).coerceIn(0, maxCol)
                val q = sampleBayerQuad(
                    format = format,
                    buffer = buffer,
                    bufferLimit = bufferLimit,
                    row0 = row0,
                    row1 = row1,
                    x = x,
                    pixelStride = pixelStride,
                ) ?: continue

                val v0 = ((q[0] - blackLevels[0]) * invRange).coerceIn(0f, 1f)
                val v1 = ((q[1] - blackLevels[1]) * invRange).coerceIn(0f, 1f)
                val v2 = ((q[2] - blackLevels[2]) * invRange).coerceIn(0f, 1f)
                val v3 = ((q[3] - blackLevels[3]) * invRange).coerceIn(0f, 1f)

                val peak = maxOf(maxOf(v0, v1), maxOf(v2, v3))
                val mean = (v0 + v1 + v2 + v3) * 0.25f

                meanSamples[count] = mean
                peakSamples[count] = peak
                count++
                if (peak >= RAW_CLIP_THRESHOLD) clippedCount++
                if (peak >= RAW_NEAR_CLIP_THRESHOLD) nearClippedCount++
                if (mean < LINEAR_SHADOW_THRESHOLD) shadowCount++
            }
        }
        if (count < MIN_VALID_SAMPLES) return null

        val sortedMeans = meanSamples.copyOf(count).also { it.sort() }
        val sortedPeaks = peakSamples.copyOf(count).also { it.sort() }
        val invCount = 1f / count.toFloat()

        return BracketSceneStats(
            source = source,
            cameraId = cameraId,
            capturedElapsedNs = capturedElapsedNs,
            exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L,
            sensitivityIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0,
            clippedFraction = clippedCount * invCount,
            nearClippedFraction = nearClippedCount * invCount,
            shadowFraction = shadowCount * invCount,
            p10Linear = percentileSorted(sortedMeans, 0.10f),
            p25Linear = percentileSorted(sortedMeans, 0.25f),
            p50Linear = percentileSorted(sortedMeans, 0.50f),
            p95Linear = percentileSorted(sortedPeaks, 0.95f),
            p99Linear = percentileSorted(sortedPeaks, 0.99f),
            sampleCount = count,
        )
    }

    /**
     * 当 RAW 预览未启用或缓存不可用时，由预览 256-bin 直方图反推线性亮度统计。
     */
    fun analyzePreviewHistogram(
        histogram: IntArray,
        cameraId: String,
        capturedElapsedNs: Long,
        exposureTimeNs: Long,
        sensitivityIso: Int,
    ): BracketSceneStats? {
        if (histogram.size < HISTOGRAM_SIZE) return null
        var total = 0L
        for (i in 0 until HISTOGRAM_SIZE) {
            val c = histogram[i]
            if (c > 0) total += c
        }
        if (total < MIN_VALID_SAMPLES) return null

        var clipped = 0L
        var nearClipped = 0L
        var shadow = 0L
        for (i in 0 until HISTOGRAM_SIZE) {
            val c = histogram[i].coerceAtLeast(0).toLong()
            if (c == 0L) continue
            val linear = srgbToLinearTable[i]
            if (i >= HISTOGRAM_CLIP_BIN) clipped += c
            if (linear >= RAW_NEAR_CLIP_THRESHOLD) nearClipped += c
            if (linear < LINEAR_SHADOW_THRESHOLD) shadow += c
        }
        val invTotal = 1f / total.toFloat()

        return BracketSceneStats(
            source = BracketSceneStats.Source.PREVIEW_HISTOGRAM,
            cameraId = cameraId,
            capturedElapsedNs = capturedElapsedNs,
            exposureTimeNs = exposureTimeNs,
            sensitivityIso = sensitivityIso,
            clippedFraction = clipped * invTotal,
            nearClippedFraction = nearClipped * invTotal,
            shadowFraction = shadow * invTotal,
            p10Linear = histogramLinearPercentile(histogram, total, 0.10),
            p25Linear = histogramLinearPercentile(histogram, total, 0.25),
            p50Linear = histogramLinearPercentile(histogram, total, 0.50),
            p95Linear = histogramLinearPercentile(histogram, total, 0.95),
            p99Linear = histogramLinearPercentile(histogram, total, 0.99),
            sampleCount = total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    /**
     * 基于场景统计与基准曝光参数，动态预估超短帧和长曝光帧的目标 EV 偏移。
     */
    fun estimate(
        stats: BracketSceneStats?,
        baseIso: Int?,
        baseExposureTimeNs: Long?,
        aperture: Float?,
        meteringMode: MeteringMode,
    ): DynamicBracketExposurePlan {
        val baseEv100 = computeBaseEv100(baseIso, baseExposureTimeNs, aperture)
        if (stats == null) {
            return DynamicBracketExposurePlan(
                shortTargetEv = MultiFrameConfig.DEFAULT_SHORT_FRAME_EXPOSURE_EV,
                longTargetEv = MultiFrameConfig.LONG_FRAME_EXPOSURE_EV.toFloat(),
                source = null,
                baseEv100 = baseEv100,
                clippedFraction = 0f,
                shadowFraction = 0f,
                p10Linear = 0f,
                p50Linear = 0f,
                p99Linear = 0f,
                reason = "fallback_no_scene_stats",
            )
        }

        // 若预览统计帧与当前锁定拍摄基准曝光存在差异，先把线性统计对齐到拍摄曝光域
        val exposureScale = resolveExposureScale(stats, baseIso, baseExposureTimeNs)
        val p10 = (stats.p10Linear * exposureScale).coerceIn(0f, 1f)
        val p25 = (stats.p25Linear * exposureScale).coerceIn(0f, 1f)
        val p50 = (stats.p50Linear * exposureScale).coerceIn(0f, 1f)
        val p95 = (stats.p95Linear * exposureScale).coerceIn(0f, 1f)
        val p99 = (stats.p99Linear * exposureScale).coerceIn(0f, 1f)
        val clipped = adjustClippedFraction(stats.clippedFraction, stats.nearClippedFraction, exposureScale)
        val shadow = adjustShadowFraction(stats.shadowFraction, exposureScale)

        val shortEv = estimateShortFrameEv(
            clippedFraction = clipped,
            nearClippedFraction = stats.nearClippedFraction,
            p50Linear = p50,
            p95Linear = p95,
            p99Linear = p99,
            baseEv100 = baseEv100,
            meteringMode = meteringMode,
            fromRaw = stats.source != BracketSceneStats.Source.PREVIEW_HISTOGRAM,
        )
        val longEv = estimateLongFrameEv(
            shadowFraction = shadow,
            p10Linear = p10,
            p25Linear = p25,
            p50Linear = p50,
            clippedFraction = clipped,
            baseEv100 = baseEv100,
            meteringMode = meteringMode,
        )

        val reason = buildString {
            append(if (shortEv <= -DynamicBracketExposurePlan.MIN_EFFECTIVE_SHORT_EV) "short=active" else "short=skip")
            append(',')
            append(if (longEv >= DynamicBracketExposurePlan.MIN_EFFECTIVE_LONG_EV) "long=active" else "long=skip")
        }

        return DynamicBracketExposurePlan(
            shortTargetEv = shortEv,
            longTargetEv = longEv,
            source = stats.source,
            baseEv100 = baseEv100,
            clippedFraction = clipped,
            shadowFraction = shadow,
            p10Linear = p10,
            p50Linear = p50,
            p99Linear = p99,
            reason = reason,
        )
    }

    private fun estimateShortFrameEv(
        clippedFraction: Float,
        nearClippedFraction: Float,
        p50Linear: Float,
        p95Linear: Float,
        p99Linear: Float,
        baseEv100: Float?,
        meteringMode: MeteringMode,
        fromRaw: Boolean,
    ): Float {
        val highlightPriority = meteringMode == MeteringMode.HIGHLIGHT_PRIORITY
        val minClipTrigger = if (highlightPriority) {
            SHORT_HIGHLIGHT_PRIORITY_MIN_CLIP_FRACTION
        } else {
            SHORT_MIN_CLIP_FRACTION
        }
        val minP99Trigger = if (highlightPriority) {
            SHORT_HIGHLIGHT_PRIORITY_P99_TRIGGER
        } else {
            SHORT_MIN_P99_TRIGGER
        }

        // 无显著高光溢出且 P99 远未触顶：跳过超短帧，将帧名额留给普通帧降噪
        if (clippedFraction < minClipTrigger && p99Linear < minP99Trigger) {
            return 0f
        }

        // 1. 基于高光饱和占比的基础压曝需求（面积越大说明越可能是大片天空/窗景而非点光源）
        val areaMagnitudeEv = when {
            clippedFraction < minClipTrigger -> {
                // 尚未显著削波但 P99 逼近饱和，给轻度安全保护
                val t = ((p99Linear - minP99Trigger) / (1f - minP99Trigger)).coerceIn(0f, 1f)
                0.7f + 0.6f * t
            }
            clippedFraction < 0.008f -> {
                val t = ((clippedFraction - minClipTrigger) / (0.008f - minClipTrigger)).coerceIn(0f, 1f)
                1.2f + 0.7f * t
            }
            clippedFraction < 0.03f -> {
                val t = ((clippedFraction - 0.008f) / (0.03f - 0.008f)).coerceIn(0f, 1f)
                1.9f + 0.8f * t
            }
            clippedFraction < 0.10f -> {
                val t = ((clippedFraction - 0.03f) / (0.10f - 0.03f)).coerceIn(0f, 1f)
                2.7f + 0.7f * t
            }
            else -> 3.4f
        }

        // 2. 基于绝对亮度 EV100 的大光比窗景/强逆光物理缺口修正：
        // 当画面主体较暗（室内/阴影，baseEv100 处于 5.5..11.8）且存在成片高光削波时，
        // 削波后的传感器像素已丢失上限信息，需依据晴天户外高光亮度（~EV100 14.3）补足余量。
        var daylightBoostEv = 0f
        if (baseEv100 != null && clippedFraction >= 0.005f) {
            val clipEv100 = baseEv100 + SENSOR_CLIP_ABOVE_MID_EV
            val daylightGap = (DAYLIGHT_EXTERIOR_TARGET_EV100 - clipEv100).coerceIn(0f, 3.6f)
            // 仅在白天室内/阴影逆光区间（baseEv100 >= 5.5）启用，避免夜景路灯点光源被过度压暗
            val daylightWindowWeight = smoothStep(4.8f, 7.0f, baseEv100) *
                (1f - smoothStep(11.5f, 13.2f, baseEv100))
            // 暗主体 + 成片亮高光，确认是强逆光/窗景反差
            val contrastWeight = smoothStep(0.005f, 0.020f, clippedFraction) *
                (0.45f + 0.55f * (1f - smoothStep(0.04f, 0.16f, p50Linear)))
            val targetFromDaylight = daylightGap * daylightWindowWeight * contrastWeight
            daylightBoostEv = (targetFromDaylight - areaMagnitudeEv).coerceAtLeast(0f) * 0.85f
        }

        // 3. 大面积高亮过渡带（P95 已接近饱和）与高光优先测光偏好
        val broadHighlightBoost = if (p95Linear >= 0.85f && nearClippedFraction >= 0.06f) 0.25f else 0f
        val modeBoost = if (highlightPriority) 0.35f else 0f
        // YUV 直方图因 ISP 局部色调压缩会低估 RAW 实际溢出幅度，轻微补偿
        val domainBoost = if (!fromRaw && clippedFraction >= 0.008f) 0.25f else 0f

        val rawMagnitude = areaMagnitudeEv + daylightBoostEv + broadHighlightBoost + modeBoost + domainBoost
        // 极暗夜景场景限制超短帧最大倍率，防止 Bento collar 区域信噪比过低
        val maxAllowedMagnitude = if (baseEv100 != null && baseEv100 < 4.5f) {
            2.5f
        } else {
            MAX_DYNAMIC_SHORT_MAGNITUDE_EV
        }

        val clampedMagnitude = rawMagnitude.coerceIn(0f, maxAllowedMagnitude)
        if (clampedMagnitude < DynamicBracketExposurePlan.MIN_EFFECTIVE_SHORT_EV) {
            return 0f
        }
        return -quantizeTenth(clampedMagnitude)
    }

    private fun estimateLongFrameEv(
        shadowFraction: Float,
        p10Linear: Float,
        p25Linear: Float,
        p50Linear: Float,
        clippedFraction: Float,
        baseEv100: Float?,
        meteringMode: MeteringMode,
    ): Float {
        // 几乎无暗部且 P10 信号充沛：跳过长曝光帧，把名额还给正常帧提升整体信噪比
        if (p10Linear >= LONG_NO_NEED_P10_THRESHOLD && shadowFraction < LONG_NO_NEED_SHADOW_FRACTION) {
            return 0f
        }

        // 1. 暗部提亮需求：将暗部代表亮度（P10/P25 加权）抬升至低读取噪声安全平台
        val shadowRepresentative = (p10Linear * 0.7f + p25Linear * 0.3f).coerceAtLeast(0.0025f)
        val rawShadowNeedEv = (ln((LONG_TARGET_SHADOW_LINEAR / shadowRepresentative).toDouble()) / LN_2)
            .toFloat()
            .coerceAtLeast(0f)
        val shadowAreaWeight = smoothStep(0.02f, 0.28f, shadowFraction)
        var targetEv = rawShadowNeedEv * (0.35f + 0.65f * shadowAreaWeight)

        // 2. 高反差场景（同时存在暗部和过曝高光，或高光优先压低了基准曝光）需要更多暗部动态范围补偿
        if (clippedFraction >= 0.005f && shadowFraction >= 0.15f) {
            targetEv += 0.35f
        }
        if (meteringMode == MeteringMode.HIGHLIGHT_PRIORITY && shadowFraction >= 0.12f) {
            targetEv += 0.30f
        }

        // 3. 中灰饱和上限：避免长帧把主体中灰大片拍爆导致 Sabre 融合权重全部被拒
        val midtoneCeilingEv = (ln((0.88 / p50Linear.coerceAtLeast(0.02f).toDouble())) / LN_2)
            .toFloat()
            .coerceIn(1.0f, MAX_DYNAMIC_LONG_EV)
        targetEv = minOf(targetEv, midtoneCeilingEv)

        // 4. 明亮顺光且几乎无暗部时收紧上限
        if (baseEv100 != null && baseEv100 >= 12.5f && shadowFraction < 0.12f) {
            targetEv = minOf(targetEv, 1.5f)
        }

        val clamped = targetEv.coerceIn(0f, MAX_DYNAMIC_LONG_EV)
        if (clamped < DynamicBracketExposurePlan.MIN_EFFECTIVE_LONG_EV) {
            return 0f
        }
        return quantizeTenth(clamped)
    }

    private fun computeBaseEv100(iso: Int?, exposureTimeNs: Long?, aperture: Float?): Float? {
        if (iso == null || iso <= 0 || exposureTimeNs == null || exposureTimeNs <= 0L) return null
        val fNumber = aperture?.takeIf { it.isFinite() && it > 0f } ?: return null
        val exposureSeconds = exposureTimeNs.toDouble() / 1_000_000_000.0
        val isoScale = iso.toDouble() / 100.0
        val value = (fNumber.toDouble() * fNumber.toDouble()) / (exposureSeconds * isoScale)
        if (!value.isFinite() || value <= 0.0) return null
        return (ln(value) / LN_2).toFloat()
    }

    private fun resolveExposureScale(
        stats: BracketSceneStats,
        baseIso: Int?,
        baseExposureTimeNs: Long?,
    ): Float {
        if (stats.source == BracketSceneStats.Source.PREVIEW_HISTOGRAM) return 1f
        if (stats.sensitivityIso <= 0 || stats.exposureTimeNs <= 0L) return 1f
        if (baseIso == null || baseIso <= 0 || baseExposureTimeNs == null || baseExposureTimeNs <= 0L) return 1f
        val statsProduct = stats.sensitivityIso.toDouble() * stats.exposureTimeNs.toDouble()
        val baseProduct = baseIso.toDouble() * baseExposureTimeNs.toDouble()
        val ratio = (baseProduct / statsProduct).toFloat()
        return if (ratio.isFinite() && ratio > 0f) ratio.coerceIn(0.25f, 4.0f) else 1f
    }

    private fun adjustClippedFraction(
        clippedFraction: Float,
        nearClippedFraction: Float,
        exposureScale: Float,
    ): Float {
        if (exposureScale in 0.95f..1.05f) return clippedFraction
        return if (exposureScale > 1.05f) {
            val extra = ((exposureScale - 1f) / 0.4f).coerceIn(0f, 1f)
            (clippedFraction + (nearClippedFraction - clippedFraction).coerceAtLeast(0f) * extra)
                .coerceIn(0f, 1f)
        } else {
            (clippedFraction * exposureScale).coerceIn(0f, 1f)
        }
    }

    private fun adjustShadowFraction(shadowFraction: Float, exposureScale: Float): Float {
        if (exposureScale in 0.95f..1.05f) return shadowFraction
        return (shadowFraction / exposureScale).coerceIn(0f, 1f)
    }

    private fun resolveBlackLevels(
        result: CaptureResult,
        characteristics: CameraCharacteristics,
        overrides: RawPreviewLevelOverrides?,
    ): FloatArray {
        overrides?.black?.takeIf { it.isFinite() && it >= 0f }?.let { black ->
            return floatArrayOf(black, black, black, black)
        }
        result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.takeIf { it.size >= 4 }?.let { dyn ->
            if (dyn.all { it.isFinite() && it >= 0f }) {
                return floatArrayOf(dyn[0], dyn[1], dyn[2], dyn[3])
            }
        }
        characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { pattern ->
            val values = IntArray(4)
            pattern.copyTo(values, 0)
            return FloatArray(4) { values[it].coerceAtLeast(0).toFloat() }
        }
        return floatArrayOf(0f, 0f, 0f, 0f)
    }

    private fun resolveWhiteLevel(
        format: Int,
        result: CaptureResult,
        characteristics: CameraCharacteristics,
        overrides: RawPreviewLevelOverrides?,
    ): Float {
        overrides?.white?.takeIf { it.isFinite() && it > 0f }?.let { return it }
        val packedMax = RawWhiteLevelCorrection.packedWhiteLevelMaximum(format)?.toFloat()
        val reported = result.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)?.takeIf { it > 0 }?.toFloat()
            ?: characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)?.takeIf { it > 0 }?.toFloat()
        return when {
            packedMax != null && reported != null -> minOf(packedMax, reported)
            packedMax != null -> packedMax
            reported != null -> reported
            else -> 65535f
        }
    }

    private fun resolveSamplingBounds(
        width: Int,
        height: Int,
        result: CaptureResult,
        characteristics: CameraCharacteristics,
        blackBorderCrop: RawBlackBorderCrop?,
    ): Rect {
        var left = 0
        var top = 0
        var right = width
        var bottom = height

        if (blackBorderCrop != null && blackBorderCrop.hasCrop) {
            left = maxOf(left, blackBorderCrop.leftPx.coerceAtLeast(0))
            top = maxOf(top, blackBorderCrop.topPx.coerceAtLeast(0))
            right = minOf(right, width - blackBorderCrop.rightPx.coerceAtLeast(0))
            bottom = minOf(bottom, height - blackBorderCrop.bottomPx.coerceAtLeast(0))
        }

        val activeArray = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val scalerCrop = result.get(CaptureResult.SCALER_CROP_REGION)
        if (activeArray != null && scalerCrop != null &&
            activeArray.width() > 0 && activeArray.height() > 0 &&
            scalerCrop.width() > 0 && scalerCrop.height() > 0 &&
            (scalerCrop.width() < activeArray.width() || scalerCrop.height() < activeArray.height())
        ) {
            val sx = width.toFloat() / activeArray.width().toFloat()
            val sy = height.toFloat() / activeArray.height().toFloat()
            val cropL = ((scalerCrop.left - activeArray.left) * sx).roundToInt()
            val cropT = ((scalerCrop.top - activeArray.top) * sy).roundToInt()
            val cropR = ((scalerCrop.right - activeArray.left) * sx).roundToInt()
            val cropB = ((scalerCrop.bottom - activeArray.top) * sy).roundToInt()
            if (cropR - cropL >= 8 && cropB - cropT >= 8) {
                left = maxOf(left, cropL)
                top = maxOf(top, cropT)
                right = minOf(right, cropR)
                bottom = minOf(bottom, cropB)
            }
        }

        left = (left and 1.inv()).coerceIn(0, width - 2)
        top = (top and 1.inv()).coerceIn(0, height - 2)
        right = right.coerceIn(left + 2, width)
        bottom = bottom.coerceIn(top + 2, height)
        return Rect(left, top, right, bottom)
    }

    private fun sampleBayerQuad(
        format: Int,
        buffer: ByteBuffer,
        bufferLimit: Int,
        row0: Int,
        row1: Int,
        x: Int,
        pixelStride: Int,
    ): IntArray? = when (format) {
        ImageFormat.RAW10 -> {
            val byteCol = (x ushr 2) * 5
            val o0 = row0 + byteCol
            val o1 = row1 + byteCol
            if (o0 < 0 || o1 + 4 >= bufferLimit) {
                null
            } else {
                val b00 = buffer.get(o0).toInt() and 0xFF
                val b01 = buffer.get(o0 + 1).toInt() and 0xFF
                val lsb0 = buffer.get(o0 + 4).toInt() and 0xFF
                val b10 = buffer.get(o1).toInt() and 0xFF
                val b11 = buffer.get(o1 + 1).toInt() and 0xFF
                val lsb1 = buffer.get(o1 + 4).toInt() and 0xFF
                intArrayOf(
                    (b00 shl 2) or (lsb0 and 0x03),
                    (b01 shl 2) or ((lsb0 ushr 2) and 0x03),
                    (b10 shl 2) or (lsb1 and 0x03),
                    (b11 shl 2) or ((lsb1 ushr 2) and 0x03),
                )
            }
        }
        ImageFormat.RAW12 -> {
            val byteCol = (x ushr 1) * 3
            val o0 = row0 + byteCol
            val o1 = row1 + byteCol
            if (o0 < 0 || o1 + 2 >= bufferLimit) {
                null
            } else {
                val b00 = buffer.get(o0).toInt() and 0xFF
                val b01 = buffer.get(o0 + 1).toInt() and 0xFF
                val lsb0 = buffer.get(o0 + 2).toInt() and 0xFF
                val b10 = buffer.get(o1).toInt() and 0xFF
                val b11 = buffer.get(o1 + 1).toInt() and 0xFF
                val lsb1 = buffer.get(o1 + 2).toInt() and 0xFF
                intArrayOf(
                    (b00 shl 4) or (lsb0 and 0x0F),
                    (b01 shl 4) or ((lsb0 ushr 4) and 0x0F),
                    (b10 shl 4) or (lsb1 and 0x0F),
                    (b11 shl 4) or ((lsb1 ushr 4) and 0x0F),
                )
            }
        }
        ImageFormat.RAW_SENSOR -> {
            val stride = if (pixelStride >= 2) pixelStride else 2
            val o00 = row0 + x * stride
            val o01 = o00 + stride
            val o10 = row1 + x * stride
            val o11 = o10 + stride
            if (o00 < 0 || o11 + 1 >= bufferLimit) {
                null
            } else {
                intArrayOf(
                    readU16Le(buffer, o00),
                    readU16Le(buffer, o01),
                    readU16Le(buffer, o10),
                    readU16Le(buffer, o11),
                )
            }
        }
        else -> null
    }

    private fun readU16Le(buffer: ByteBuffer, offset: Int): Int {
        val lo = buffer.get(offset).toInt() and 0xFF
        val hi = buffer.get(offset + 1).toInt() and 0xFF
        return lo or (hi shl 8)
    }

    private fun percentileSorted(sorted: FloatArray, quantile: Float): Float {
        if (sorted.isEmpty()) return 0f
        val index = ((sorted.size - 1) * quantile.coerceIn(0f, 1f)).roundToInt()
            .coerceIn(0, sorted.lastIndex)
        return sorted[index]
    }

    private fun histogramLinearPercentile(histogram: IntArray, total: Long, quantile: Double): Float {
        val target = (total * quantile.coerceIn(0.0, 1.0)).coerceAtLeast(1.0)
        var cumulative = 0L
        for (bin in 0 until HISTOGRAM_SIZE) {
            cumulative += histogram[bin].coerceAtLeast(0).toLong()
            if (cumulative >= target) {
                return srgbToLinearTable[bin]
            }
        }
        return 1f
    }

    private fun srgbToLinear(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.04045f) {
            c / 12.92f
        } else {
            ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
        }
    }

    private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun quantizeTenth(ev: Float): Float = (ev * 10f).roundToInt() / 10f
}
