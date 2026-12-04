package com.hinnka.mycamera.processor

import com.hinnka.mycamera.ml.RelativeDepthMap
import com.hinnka.mycamera.ml.SubjectMask
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Selects the in-focus disparity range from a DA3 depth map. */
internal object DepthBokehSubject {
    enum class Source { CONNECTED_FOREGROUND, DEPTH_DISTRIBUTION }

    data class Range(val minDisparity: Float, val maxDisparity: Float, val source: Source)

    data class Detection(val range: Range, val coarsePrior: SubjectMask, val focusRange: Range)

    private data class Selection(val subject: Range, val focus: Range = subject)
    private data class Split(val bin: Int, val lowerCount: Int)

    private const val BINS = 256
    private const val SPLIT_LEVELS = 3
    private const val MIN_LAYER_GAP = 0.10f
    private const val NEIGHBOR_DEPTH_GAP = 0.14f
    private const val MIN_BOUNDARY_STEP = 0.10f
    private const val MIN_SUBJECT_FRACTION = 0.008
    private const val MAX_SUBJECT_FRACTION = 0.90
    private const val MIN_STRONG_BOUNDARY_FRACTION = 0.30f
    private const val SMALL_SUBJECT_FRACTION = 0.035
    private const val SMALL_SUBJECT_BORDER_FRACTION = 0.30f
    private const val RANGE_TRIM = 0.05f
    private const val MIN_LAYER_SUPPORT = 0.08
    private val EDGE_X = intArrayOf(-1, 1, 0, 0)
    private val EDGE_Y = intArrayOf(0, 0, -1, 1)

    fun detect(depth: RelativeDepthMap): Range = detect(depth, null).focus

    fun detectWithPrior(depth: RelativeDepthMap): Detection {
        val prior = FloatArray(depth.values.size)
        val selection = detect(depth, prior)
        return Detection(selection.subject, SubjectMask(depth.width, depth.height, prior), selection.focus)
    }

    private fun detect(depth: RelativeDepthMap, prior: FloatArray?): Selection {
        require(depth.values.all { it.isFinite() && it in 0f..1f }) {
            "Automatic lens blur requires normalized DA3 disparities"
        }
        val filtered = DepthLayerMasks.median3(depth)
        val counts = IntArray(BINS)
        val bins = IntArray(filtered.values.size) { index ->
            val bin = (filtered.values[index] * (BINS - 1)).roundToInt()
            counts[bin]++
            bin
        }
        if (minOf(depth.width, depth.height) >= 12) {
            val minimumArea = maxOf(9, ceil(bins.size * MIN_SUBJECT_FRACTION).toInt())
            val splits = mutableListOf<Int>()
            findSplits(counts, minimumArea, 0, BINS - 1, SPLIT_LEVELS, splits)
            if (splits.isNotEmpty()) {
                val search = ComponentSearch(filtered, bins, minimumArea, prior)
                for (split in splits) search.scan(split)
                search.selection?.let { return it }
            }
        }
        val range = selectDepthLayer(filtered.values, counts)
        if (prior != null) fillDepthPrior(filtered.values, counts, range, prior)
        return Selection(range)
    }

    private fun connectedSelection(samples: FloatArray): Selection {
        samples.sort()
        val trim = (samples.lastIndex * RANGE_TRIM).roundToInt()
        val last = samples.lastIndex - trim
        val subject = Range(samples[trim], samples[last], Source.CONNECTED_FOREGROUND)
        val maxWidth = LensBlurFocalRange.MAX_FOCUS_WIDTH
        if (subject.maxDisparity - subject.minDisparity <= maxWidth) return Selection(subject)

        // A continuous component can cross several focus distances. Select the
        // supported focus band separately from the full subject used for matting.
        var left = trim
        var bestLeft = trim
        var bestRight = trim
        for (right in trim..last) {
            while (samples[right] - samples[left] > maxWidth) left++
            // With equal support, prefer the nearer band (larger disparity).
            if (right - left >= bestRight - bestLeft) {
                bestLeft = left
                bestRight = right
            }
        }
        val bandTrim = ((bestRight - bestLeft) * RANGE_TRIM).roundToInt()
        return Selection(
            subject,
            Range(samples[bestLeft + bandTrim], samples[bestRight - bandTrim], Source.CONNECTED_FOREGROUND),
        )
    }

    private fun selectDepthLayer(disparities: FloatArray, counts: IntArray): Range {
        val minimumSupport = maxOf(1, ceil(disparities.size * MIN_LAYER_SUPPORT).toInt())
        val split = bestSplit(counts, minimumSupport, 0, BINS - 1, minGap = 0f)
        val first = split?.lowerCount ?: 0
        val span = disparities.lastIndex - first
        // The central part of the near layer gives a focus range on continuous depth ramps.
        // When the histogram cannot split, use supported depths above the full-frame median.
        val lowPercentile = if (split != null) 0.35 else 0.60
        val highPercentile = if (split != null) 0.65 else 0.80
        val sorted = disparities.sortedArray()
        return Range(
            sorted[first + (span * lowPercentile).roundToInt()],
            sorted[first + (span * highPercentile).roundToInt()],
            Source.DEPTH_DISTRIBUTION,
        )
    }

    private fun fillDepthPrior(disparities: FloatArray, counts: IntArray, range: Range, prior: FloatArray) {
        val first = counts.indexOfFirst { it > 0 }
        val last = counts.indexOfLast { it > 0 }
        if (first == last) return
        val span = (last - first).toFloat() / (BINS - 1)
        val margin = maxOf((range.maxDisparity - range.minDisparity) * 0.35f, span * 0.075f)
        var subjectPixels = 0
        for (index in disparities.indices) {
            val value = disparities[index]
            val distance = maxOf(range.minDisparity - value, value - range.maxDisparity, 0f)
            val alpha = (1f - distance / margin).coerceAtLeast(0f)
            prior[index] = alpha
            if (alpha > 0f) subjectPixels++
        }
        // A prior that covers every pixel conveys no silhouette to the matting model.
        if (subjectPixels == disparities.size) prior.fill(0f)
    }

    /** Split both depth groups so a small object nearer than the subject cannot hide its depth mode. */
    private fun findSplits(
        counts: IntArray,
        minimumArea: Int,
        first: Int,
        last: Int,
        levels: Int,
        splits: MutableList<Int>,
    ) {
        if (levels == 0 || last <= first) return
        val split = bestSplit(counts, minimumArea, first, last, MIN_LAYER_GAP)?.bin ?: return
        splits.add(split)
        findSplits(counts, minimumArea, first, split, levels - 1, splits)
        findSplits(counts, minimumArea, split + 1, last, levels - 1, splits)
    }

    private fun bestSplit(counts: IntArray, minimumArea: Int, first: Int, last: Int, minGap: Float): Split? {
        var totalCount = 0
        var totalDepth = 0.0
        for (bin in first..last) {
            totalCount += counts[bin]
            totalDepth += bin.toDouble() * counts[bin]
        }
        if (totalCount < 2 * minimumArea) return null

        var lowerCount = 0
        var lowerDepth = 0.0
        var bestScore = 0.0
        var bestLowerCount = 0
        var firstBest = -1
        var lastBest = -1
        for (bin in first until last) {
            lowerCount += counts[bin]
            lowerDepth += bin.toDouble() * counts[bin]
            val upperCount = totalCount - lowerCount
            if (lowerCount < minimumArea || upperCount < minimumArea) continue
            val gap = (totalDepth - lowerDepth) / upperCount - lowerDepth / lowerCount
            if (gap < minGap * (BINS - 1)) continue
            val score = lowerCount.toDouble() * upperCount * gap * gap
            if (score > bestScore) {
                bestScore = score
                bestLowerCount = lowerCount
                firstBest = bin
                lastBest = bin
            } else if (score == bestScore && bin == lastBest + 1 && counts[bin] == 0) {
                lastBest = bin
            }
        }
        return if (firstBest < 0) null else Split((firstBest + lastBest) / 2, bestLowerCount)
    }

    private class ComponentSearch(
        depth: RelativeDepthMap,
        private val bins: IntArray,
        private val minimumArea: Int,
        private val prior: FloatArray?,
    ) {
        private val width = depth.width
        private val height = depth.height
        private val values = depth.values
        private val labels = IntArray(values.size)
        private val queue = IntArray(values.size)
        private val boundaryReach = (minOf(width, height) / 128).coerceIn(1, 3)
        private var bestScore = 0f
        var selection: Selection? = null
            private set

        fun scan(split: Int) {
            labels.fill(0)
            for (start in values.indices) {
                if (bins[start] <= split || labels[start] != 0) continue
                val label = start + 1
                val area = collect(start, label, split)
                val areaFraction = area.toDouble() / values.size
                if (area < minimumArea || areaFraction > MAX_SUBJECT_FRACTION) continue
                val componentScore = scoreComponent(label, area)
                if (componentScore <= bestScore) continue
                val candidate = connectedSelection(FloatArray(area) { values[queue[it]] })
                // A wide component can join separate surfaces. The pixels outside the
                // usable focus range should not make that component a stronger candidate.
                val score = if (candidate.focus == candidate.subject) componentScore else
                    minOf(componentScore, scoreComponent(label, area, candidate.focus))
                if (score > bestScore) {
                    selection = candidate
                    if (prior != null) {
                        prior.fill(0f)
                        for (index in 0 until area) prior[queue[index]] = 1f
                    }
                    bestScore = score
                }
            }
        }

        private fun collect(start: Int, label: Int, split: Int): Int {
            queue[0] = start
            labels[start] = label
            var read = 0
            var size = 1
            while (read < size) {
                val pixel = queue[read++]
                val x = pixel % width
                val y = pixel / width
                for (ny in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
                    for (nx in maxOf(0, x - 1)..minOf(width - 1, x + 1)) {
                        val neighbor = ny * width + nx
                        if (labels[neighbor] != 0 || bins[neighbor] <= split) continue
                        if (abs(values[pixel] - values[neighbor]) > NEIGHBOR_DEPTH_GAP) continue
                        labels[neighbor] = label
                        queue[size++] = neighbor
                    }
                }
            }
            return size
        }

        private fun scoreComponent(label: Int, area: Int, focus: Range? = null): Float {
            var supportedArea = 0
            var imageEdges = 0
            var boundaryEdges = 0
            var strongEdges = 0
            for (i in 0 until area) {
                val pixel = queue[i]
                if (!isCandidatePixel(pixel, label, focus)) continue
                supportedArea++
                val x = pixel % width
                val y = pixel / width
                for (edge in EDGE_X.indices) {
                    val dx = EDGE_X[edge]
                    val dy = EDGE_Y[edge]
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until width || ny !in 0 until height) {
                        imageEdges++
                        continue
                    }
                    val neighbor = ny * width + nx
                    if (isCandidatePixel(neighbor, label, focus)) continue
                    boundaryEdges++
                    // Only transitions to farther surfaces support a foreground subject.
                    if (values[neighbor] >= values[pixel]) continue
                    val inside = pixelAt(x - dx * (boundaryReach - 1), y - dy * (boundaryReach - 1))
                    val outside = pixelAt(x + dx * boundaryReach, y + dy * boundaryReach)
                    val near = if (isCandidatePixel(inside, label, focus)) values[inside] else values[pixel]
                    val far = if (!isCandidatePixel(outside, label, focus)) values[outside] else values[neighbor]
                    if (near - far >= MIN_BOUNDARY_STEP) strongEdges++
                }
            }
            if (supportedArea < minimumArea || boundaryEdges == 0 ||
                strongEdges < maxOf(4f, 0.35f * sqrt(supportedArea.toFloat()))
            ) return 0f
            val boundarySupport = strongEdges.toFloat() / boundaryEdges
            val borderFraction = imageEdges.toFloat() / (imageEdges + boundaryEdges)
            if (boundarySupport < MIN_STRONG_BOUNDARY_FRACTION ||
                supportedArea.toDouble() / values.size < SMALL_SUBJECT_FRACTION &&
                borderFraction > SMALL_SUBJECT_BORDER_FRACTION
            ) return 0f
            return supportedArea * boundarySupport * (1f - 0.35f * borderFraction)
        }

        private fun isCandidatePixel(pixel: Int, label: Int, focus: Range?): Boolean =
            labels[pixel] == label && (focus == null || values[pixel] in focus.minDisparity..focus.maxDisparity)

        private fun pixelAt(x: Int, y: Int): Int =
            y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)
    }
}
