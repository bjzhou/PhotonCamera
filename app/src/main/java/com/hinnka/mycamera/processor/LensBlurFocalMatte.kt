package com.hinnka.mycamera.processor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.Rect
import com.hinnka.mycamera.ml.RelativeDepthMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Refines the focal trimap along depth discontinuities using local RGB matting. */
internal object LensBlurFocalMatte {
    /**
     * [pixels] holds RGBA8 sharp alpha, out-of-focus lens depth, boundary weight, and opacity.
     * [guideRgb] holds the original image colors on the same grid for joint upsampling.
     */
    data class Result(val width: Int, val height: Int, val pixels: ByteArray, val guideRgb: IntArray)

    private const val COARSE_GRID_LONG_EDGE = 320f
    private const val FOCAL_SEED = 1
    private const val NEAR_SEED = 2
    private const val FAR_SEED = 3
    private const val COLOR_NOISE = 4f * 4f
    private const val COLOR_DISTANCE_SCALE = 24f * 24f
    private val neighborX = intArrayOf(-1, 1, 0, 0)
    private val neighborY = intArrayOf(0, 0, -1, 1)

    fun estimate(image: Bitmap, depth: RelativeDepthMap, focalRange: LensBlurFocalRange): Result? {
        val trimap = buildTrimap(depth, focalRange) ?: return null
        val size = depth.width * depth.height
        val rgb = IntArray(size)
        val drawable = if (image.config == Bitmap.Config.HARDWARE) {
            checkNotNull(image.copy(Bitmap.Config.ARGB_8888, false)) { "Cannot read focal matte color guide" }
        } else image
        val resized = Bitmap.createBitmap(
            depth.width, depth.height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB),
        )
        try {
            Canvas(resized).drawBitmap(drawable, null, Rect(0, 0, depth.width, depth.height), Paint(Paint.FILTER_BITMAP_FLAG))
            resized.getPixels(rgb, 0, depth.width, 0, 0, depth.width, depth.height)
        } finally {
            resized.recycle()
            if (drawable !== image) drawable.recycle()
        }
        return solve(rgb, trimap, depth.width, depth.height)
    }

    /** Image-aligned ARGB pixels at the same grid as the supplied depth. */
    fun estimate(rgb: IntArray, depth: RelativeDepthMap, focalRange: LensBlurFocalRange): Result? {
        require(rgb.size == depth.values.size)
        val trimap = buildTrimap(depth, focalRange) ?: return null
        return solve(rgb, trimap, depth.width, depth.height)
    }

    private class Trimap(
        val depths: FloatArray,
        val coarse: FloatArray,
        val labels: ByteArray,
        val unknown: IntArray,
        val count: Int,
        val radius: Int,
    )

    private fun buildTrimap(depth: RelativeDepthMap, range: LensBlurFocalRange): Trimap? {
        val width = depth.width
        val height = depth.height
        val lensDepth = FloatArray(depth.values.size) { LensBlurFocalRange.lensDepth(depth.values[it]) }
        val radius = (max(width, height) / COARSE_GRID_LONG_EDGE).roundToInt().coerceAtLeast(1)
        val labels = ByteArray(lensDepth.size) { pixel ->
            when {
                lensDepth[pixel] < range.lowerFull -> NEAR_SEED.toByte()
                lensDepth[pixel] > range.upperFull -> FAR_SEED.toByte()
                else -> FOCAL_SEED.toByte()
            }
        }
        val distance = IntArray(labels.size) { -1 }
        val unknown = IntArray(labels.size)
        var count = 0

        fun addUnknown(pixel: Int, edgeDistance: Int) {
            if (distance[pixel] < 0) {
                distance[pixel] = edgeDistance
                unknown[count++] = pixel
            }
        }

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val p = row + x
                val inFocus = labels[p].toInt() == FOCAL_SEED
                if (x + 1 < width && (labels[p + 1].toInt() == FOCAL_SEED) != inFocus &&
                    isDepthEdge(
                        lensDepth, p, p + 1,
                        row + (x - radius).coerceAtLeast(0), row + minOf(x + 1 + radius, width - 1),
                    )
                ) {
                    addUnknown(p, 0)
                    addUnknown(p + 1, 0)
                }
                if (y + 1 < height && (labels[p + width].toInt() == FOCAL_SEED) != inFocus &&
                    isDepthEdge(
                        lensDepth, p, p + width,
                        (y - radius).coerceAtLeast(0) * width + x, minOf(y + 1 + radius, height - 1) * width + x,
                    )
                ) {
                    addUnknown(p, 0)
                    addUnknown(p + width, 0)
                }
            }
        }
        if (count == 0) return null

        var head = 0
        while (head < count) {
            val p = unknown[head++]
            labels[p] = 0
            val nextDistance = distance[p] + 1
            if (nextDistance >= radius) continue
            val x = p % width
            val y = p / width
            for (edge in neighborX.indices) {
                val nx = x + neighborX[edge]
                val ny = y + neighborY[edge]
                if (nx !in 0 until width || ny !in 0 until height) continue
                addUnknown(ny * width + nx, nextDistance)
            }
        }
        val coarse = DepthLayerMasks.focalLayerMask(depth, range).values
        return Trimap(lensDepth, coarse, labels, unknown, count, radius)
    }

    private fun isDepthEdge(depth: FloatArray, left: Int, right: Int, outsideLeft: Int, outsideRight: Int): Boolean {
        val step = abs(depth[left] - depth[right])
        val span = abs(depth[outsideLeft] - depth[outsideRight])
        val padding = DepthLayerMasks.FOCAL_FLOOD_PADDING
        // Keep a smooth depth ramp on the optical CoC path, even where it crosses the focus range.
        return step >= padding || (span >= 2 * padding && step >= 0.25f * span)
    }

    private fun solve(rgb: IntArray, trimap: Trimap, width: Int, height: Int): Result? {
        val output = ByteArray(rgb.size * 4)
        for (p in rgb.indices) {
            val channel = p * 4
            output[channel] = unorm8(trimap.coarse[p])
            output[channel + 1] = unorm8(trimap.depths[p])
            output[channel + 3] = 255.toByte()
        }
        val radius = 2 * trimap.radius + 1
        val radiusSquared = radius * radius
        val seeds = Array(4) { Samples() }
        var refined = false
        for (i in 0 until trimap.count) {
            val p = trimap.unknown[i]
            val x = p % width
            val y = p / width
            val color = rgb[p]
            val r = (color ushr 16) and 255
            val g = (color ushr 8) and 255
            val b = color and 255
            seeds.forEach(Samples::reset)
            for (ny in maxOf(y - radius, 0)..minOf(y + radius, height - 1)) {
                val dy = ny - y
                for (nx in maxOf(x - radius, 0)..minOf(x + radius, width - 1)) {
                    val dx = nx - x
                    val distance = dx * dx + dy * dy
                    if (distance > radiusSquared) continue
                    val sample = ny * width + nx
                    val label = trimap.labels[sample].toInt()
                    if (label == 0) continue
                    val sampleColor = rgb[sample]
                    val sr = (sampleColor ushr 16) and 255
                    val sg = (sampleColor ushr 8) and 255
                    val sb = sampleColor and 255
                    val dr = r - sr
                    val dg = g - sg
                    val db = b - sb
                    val colorDistance = dr * dr + dg * dg + db * db
                    val weight = 1f / ((1 + distance) * (1f + colorDistance / COLOR_DISTANCE_SCALE))
                    seeds[label].add(sr, sg, sb, trimap.depths[sample], weight)
                }
            }
            val foreground = seeds[FOCAL_SEED]
            val near = seeds[NEAR_SEED]
            val far = seeds[FAR_SEED]
            val background = if (near.weight >= far.weight) near else far
            if (foreground.weight == 0f || background.weight == 0f) continue
            val bgRed = background.red / background.weight
            val bgGreen = background.green / background.weight
            val bgBlue = background.blue / background.weight
            val redAxis = foreground.red / foreground.weight - bgRed
            val greenAxis = foreground.green / foreground.weight - bgGreen
            val blueAxis = foreground.blue / foreground.weight - bgBlue
            val separation = redAxis * redAxis + greenAxis * greenAxis + blueAxis * blueAxis
            val denominator = separation + COLOR_NOISE
            val confidence = unorm8(separation / denominator)
            if (confidence == 0.toByte()) continue
            // Solve I = alpha * F + (1 - alpha) * B with the coarse depth prior
            // anchoring the fit when the two local color distributions are alike.
            val projection = (r - bgRed) * redAxis + (g - bgGreen) * greenAxis + (b - bgBlue) * blueAxis
            val prior = COLOR_NOISE * trimap.coarse[p]
            val opacity = (projection + prior) / denominator
            val channel = p * 4
            output[channel] = unorm8(opacity)
            output[channel + 1] = unorm8(background.depth / background.weight)
            output[channel + 2] = confidence
            refined = true
        }
        return if (refined) Result(width, height, output, rgb) else null
    }

    private class Samples {
        var red = 0f
        var green = 0f
        var blue = 0f
        var depth = 0f
        var weight = 0f

        fun add(r: Int, g: Int, b: Int, sampleDepth: Float, sampleWeight: Float) {
            red += r * sampleWeight
            green += g * sampleWeight
            blue += b * sampleWeight
            depth += sampleDepth * sampleWeight
            weight += sampleWeight
        }

        fun reset() {
            red = 0f
            green = 0f
            blue = 0f
            depth = 0f
            weight = 0f
        }
    }

    private fun unorm8(value: Float): Byte = (value.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
}
