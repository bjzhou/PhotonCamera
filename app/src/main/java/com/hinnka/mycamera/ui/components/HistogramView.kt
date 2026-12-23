package com.hinnka.mycamera.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

private const val HISTOGRAM_CURVE_SAMPLES = 64
private const val HISTOGRAM_HEADROOM_SCALE = 1.08f
private val HISTOGRAM_SMOOTH_KERNEL = floatArrayOf(1f, 6f, 15f, 20f, 15f, 6f, 1f)

/**
 * 实时直方图组件（连续曲线样式）
 *
 * 纵轴以内部有效亮度桶（1..254）为归一化基准，避免死黑（0）或死白（255）单桶裁切尖峰压扁主体分布，
 * 并在左右边缘保留裁切溢出指示。
 *
 * @param histogram 直方图数据 (256个灰度值)
 * @param modifier 修饰符
 */
@Composable
fun HistogramView(
    histogram: IntArray?,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .width(120.dp)
            .height(36.dp)
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.45f))
            .border(
                width = 0.5.dp,
                color = Color.White.copy(alpha = 0.16f),
                shape = shape,
            )
            .padding(horizontal = 4.dp, vertical = 4.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (histogram == null || histogram.size < 3) return@Canvas

            val width = size.width
            val height = size.height
            if (width <= 0f || height <= 0f) return@Canvas

            // 曝光分档参考线（1/4, 1/2, 3/4）
            val guideColor = Color.White.copy(alpha = 0.10f)
            val guideStroke = 0.5.dp.toPx()
            for (quarter in 1..3) {
                val gx = width * (quarter / 4f)
                drawLine(
                    color = guideColor,
                    start = Offset(gx, 0f),
                    end = Offset(gx, height),
                    strokeWidth = guideStroke,
                )
            }

            val lastIndex = histogram.lastIndex
            val shadowClipCount = histogram[0].coerceAtLeast(0).toFloat()
            val highlightClipCount = histogram[lastIndex].coerceAtLeast(0).toFloat()

            // 仅对内部桶 1..254 做平滑，避免 bin 0 / bin 255 裁切尖峰向相邻桶泄漏
            val smoothed = smoothInteriorBins(histogram)
            val curveSamples = sampleCurveBins(smoothed, HISTOGRAM_CURVE_SAMPLES)

            var interiorPeak = 0f
            for (value in curveSamples) {
                if (value > interiorPeak) interiorPeak = value
            }
            val clipPeak = maxOf(shadowClipCount, highlightClipCount)
            val referencePeak = if (interiorPeak > 0f) interiorPeak else clipPeak
            if (referencePeak <= 0f) return@Canvas

            val effectiveScale = referencePeak * HISTOGRAM_HEADROOM_SCALE
            val strokePx = 1.25.dp.toPx()
            val drawableHeight = (height - strokePx).coerceAtLeast(1f)
            val baselineY = height

            // 当画面存在内部亮度分布时绘制主连续曲线
            if (interiorPeak > 0f) {
                val sampleCount = curveSamples.size
                val xs = FloatArray(sampleCount)
                val ys = FloatArray(sampleCount)
                val stepX = width / (sampleCount - 1).coerceAtLeast(1)
                for (i in 0 until sampleCount) {
                    val normalized = (curveSamples[i] / effectiveScale).coerceIn(0f, 1f)
                    xs[i] = i * stepX
                    ys[i] = baselineY - normalized * drawableHeight
                }

                val strokePath = Path().apply {
                    moveTo(xs[0], ys[0])
                    if (sampleCount == 2) {
                        lineTo(xs[1], ys[1])
                    } else {
                        for (i in 1 until sampleCount - 1) {
                            val midX = (xs[i] + xs[i + 1]) * 0.5f
                            val midY = (ys[i] + ys[i + 1]) * 0.5f
                            quadraticTo(xs[i], ys[i], midX, midY)
                        }
                        lineTo(xs[sampleCount - 1], ys[sampleCount - 1])
                    }
                }

                val fillPath = Path().apply {
                    addPath(strokePath)
                    lineTo(width, baselineY)
                    lineTo(0f, baselineY)
                    close()
                }

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.42f),
                            Color.White.copy(alpha = 0.12f),
                        ),
                        startY = 0f,
                        endY = baselineY,
                    ),
                    style = Fill,
                )
                drawPath(
                    path = strokePath,
                    color = Color.White.copy(alpha = 0.92f),
                    style = Stroke(
                        width = strokePx,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }

            // 暗部/高光裁切边缘指示：仅当存在死黑或过曝像素时在左右端点绘制，不挤压主体高度
            val clipStrokePx = 1.5.dp.toPx()
            if (shadowClipCount > 0f) {
                val shadowNorm = (shadowClipCount / effectiveScale).coerceIn(0f, 1f)
                val topY = baselineY - shadowNorm * drawableHeight
                val isClamped = shadowClipCount > referencePeak
                drawLine(
                    color = if (isClamped) Color.White.copy(alpha = 0.95f) else Color.White.copy(alpha = 0.55f),
                    start = Offset(clipStrokePx * 0.5f, baselineY),
                    end = Offset(clipStrokePx * 0.5f, topY),
                    strokeWidth = clipStrokePx,
                    cap = StrokeCap.Round,
                )
            }
            if (highlightClipCount > 0f) {
                val highlightNorm = (highlightClipCount / effectiveScale).coerceIn(0f, 1f)
                val topY = baselineY - highlightNorm * drawableHeight
                val isClamped = highlightClipCount > referencePeak
                drawLine(
                    color = if (isClamped) Color(0xFFFFD54F).copy(alpha = 0.95f) else Color.White.copy(alpha = 0.55f),
                    start = Offset(width - clipStrokePx * 0.5f, baselineY),
                    end = Offset(width - clipStrokePx * 0.5f, topY),
                    strokeWidth = clipStrokePx,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

private fun smoothInteriorBins(histogram: IntArray): FloatArray {
    val interiorCount = (histogram.size - 2).coerceAtLeast(1)
    val smoothed = FloatArray(interiorCount)
    val radius = HISTOGRAM_SMOOTH_KERNEL.size / 2
    for (i in 0 until interiorCount) {
        var weightedSum = 0f
        var weightSum = 0f
        for (k in HISTOGRAM_SMOOTH_KERNEL.indices) {
            val neighbor = i + k - radius
            if (neighbor !in 0 until interiorCount) continue
            val weight = HISTOGRAM_SMOOTH_KERNEL[k]
            weightedSum += histogram[neighbor + 1].coerceAtLeast(0) * weight
            weightSum += weight
        }
        smoothed[i] = if (weightSum > 0f) weightedSum / weightSum else 0f
    }
    return smoothed
}

private fun sampleCurveBins(smoothedInterior: FloatArray, sampleCount: Int): FloatArray {
    val count = sampleCount.coerceAtLeast(2)
    val raw = FloatArray(count)
    val sourceSize = smoothedInterior.size
    for (i in 0 until count) {
        val start = (i.toFloat() * sourceSize / count).toInt().coerceIn(0, sourceSize - 1)
        val end = (((i + 1).toFloat() * sourceSize / count).toInt()).coerceIn(start + 1, sourceSize)
        var sum = 0f
        for (j in start until end) {
            sum += smoothedInterior[j]
        }
        raw[i] = sum / (end - start)
    }
    // 再做一次轻度 3 点平滑以消除分桶边界阶梯
    val result = FloatArray(count)
    result[0] = raw[0] * 0.75f + raw[1] * 0.25f
    result[count - 1] = raw[count - 1] * 0.75f + raw[count - 2] * 0.25f
    for (i in 1 until count - 1) {
        result[i] = raw[i - 1] * 0.25f + raw[i] * 0.5f + raw[i + 1] * 0.25f
    }
    return result
}
