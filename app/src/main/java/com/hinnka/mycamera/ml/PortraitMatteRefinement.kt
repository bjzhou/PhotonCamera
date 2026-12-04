package com.hinnka.mycamera.ml

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Chooses a higher-resolution portrait matte crop and checks that it finds the same subject. */
internal object PortraitMatteRefinement {
    /** Pixel bounds in the original image. [right] and [bottom] are exclusive. */
    data class Crop(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top

        fun region(imageWidth: Int, imageHeight: Int): SubjectMaskRegion = SubjectMaskRegion(
            left.toFloat() / imageWidth,
            top.toFloat() / imageHeight,
            right.toFloat() / imageWidth,
            bottom.toFloat() / imageHeight,
        )
    }

    private const val CORE_ALPHA = 0.5f
    private const val MIN_CORE_FRACTION = 0.00025
    private const val SUBJECT_CONTEXT = 0.18
    private const val IMAGE_CONTEXT = 0.03
    private const val BASE_TEXEL_CONTEXT = 4
    private const val MIN_SAMPLING_GAIN = 1.2
    private const val MIN_CORE_RECALL = 0.75
    private const val MIN_CORE_PRECISION = 0.50
    private const val HEAD_SIDE_CONTEXT = 0.12
    private const val HEAD_TOP_CONTEXT = 0.66
    private const val HEAD_BOTTOM_FRACTION = 0.70
    private const val FACE_GRID_SIZE = 5
    private const val MIN_FACE_GRID_HITS = 18
    private const val DETAIL_SEAM_TEXELS = 8
    private const val CROP_EDGE_TEXELS = 4
    private const val MIN_RIDGE_ALPHA = 0.04f
    private const val MAX_RIDGE_SIDE_ALPHA = 0.35f
    private const val MIN_RIDGE_LENGTH_ALPHA = 0.55f
    private const val MIN_DETAIL_SUPPORT_ALPHA = 0.02f
    private const val MIN_LOST_RIDGE_MASS = 2.0
    private const val MAX_LOST_RIDGE_FRACTION = 0.40
    private val ridgeNormalX = intArrayOf(1, 0, 1, 1)
    private val ridgeNormalY = intArrayOf(0, 1, 1, -1)

    fun plan(base: SubjectMask, imageWidth: Int, imageHeight: Int, modelWidth: Int, modelHeight: Int): Crop? {
        require(imageWidth > 0 && imageHeight > 0 && modelWidth > 0 && modelHeight > 0)
        if (base.region != SubjectMaskRegion.FULL) return null

        var minX = base.width
        var minY = base.height
        var maxX = -1
        var maxY = -1
        var corePixels = 0
        for (index in base.values.indices) {
            if (base.values[index] < CORE_ALPHA) continue
            val x = index % base.width
            val y = index / base.width
            minX = minOf(minX, x)
            minY = minOf(minY, y)
            maxX = maxOf(maxX, x)
            maxY = maxOf(maxY, y)
            corePixels++
        }
        if (corePixels < minimumCorePixels(base.values.size)) return null

        val texelWidth = imageWidth.toDouble() / base.width
        val texelHeight = imageHeight.toDouble() / base.height
        val left = floor(minX * texelWidth).toInt()
        val top = floor(minY * texelHeight).toInt()
        val right = ceil((maxX + 1) * texelWidth).toInt().coerceAtMost(imageWidth)
        val bottom = ceil((maxY + 1) * texelHeight).toInt().coerceAtMost(imageHeight)
        val context = maxOf(
            maxOf(right - left, bottom - top) * SUBJECT_CONTEXT,
            minOf(imageWidth, imageHeight) * IMAGE_CONTEXT,
            maxOf(texelWidth, texelHeight) * BASE_TEXEL_CONTEXT,
        )
        return fitCrop(
            left - context, top - context, right + context, bottom + context,
            imageWidth, imageHeight, modelWidth, modelHeight,
        )
    }

    /** Uses the face box as an identity anchor when the whole subject fills the frame. */
    fun planHead(
        base: SubjectMask,
        imageWidth: Int,
        imageHeight: Int,
        modelWidth: Int,
        modelHeight: Int,
        face: SubjectMaskRegion,
    ): Crop? {
        require(imageWidth > 0 && imageHeight > 0 && modelWidth > 0 && modelHeight > 0)
        val anchor = upperFaceAnchor(face)
        if (base.region != SubjectMaskRegion.FULL || anchor.width * base.width < FACE_GRID_SIZE ||
            anchor.height * base.height < FACE_GRID_SIZE || !containsFaceCore(base, anchor)
        ) return null

        val width = face.width.toDouble() * imageWidth
        val height = face.height.toDouble() * imageHeight
        return fitCrop(
            face.left.toDouble() * imageWidth - width * HEAD_SIDE_CONTEXT,
            face.top.toDouble() * imageHeight - height * HEAD_TOP_CONTEXT,
            face.right.toDouble() * imageWidth + width * HEAD_SIDE_CONTEXT,
            face.top.toDouble() * imageHeight + height * HEAD_BOTTOM_FRACTION,
            imageWidth, imageHeight, modelWidth, modelHeight,
            matchModelAspect = false,
        )
    }

    private fun fitCrop(
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
        imageWidth: Int,
        imageHeight: Int,
        modelWidth: Int,
        modelHeight: Int,
        matchModelAspect: Boolean = true,
    ): Crop? {
        val requiredWidth = ceil(right - left).toInt().coerceIn(minOf(modelWidth, imageWidth), imageWidth)
        val requiredHeight = ceil(bottom - top).toInt().coerceIn(minOf(modelHeight, imageHeight), imageHeight)
        // Match the model's aspect ratio where the original image allows it.
        val modelScale = maxOf(requiredWidth.toDouble() / modelWidth, requiredHeight.toDouble() / modelHeight)
        val width = if (matchModelAspect) ceil(modelWidth * modelScale).toInt().coerceIn(requiredWidth, imageWidth)
            else requiredWidth
        val height = if (matchModelAspect) ceil(modelHeight * modelScale).toInt().coerceIn(requiredHeight, imageHeight)
            else requiredHeight
        val (baseX, baseY) = samplingRate(imageWidth, imageHeight, modelWidth, modelHeight)
        val (detailX, detailY) = samplingRate(width, height, modelWidth, modelHeight)
        if (minOf(detailX / baseX, detailY / baseY) < MIN_SAMPLING_GAIN) return null

        // Shift the complete context window at a true image edge.
        val cropLeft = floor((left + right - width) * 0.5).toInt().coerceIn(0, imageWidth - width)
        val cropTop = floor((top + bottom - height) * 0.5).toInt().coerceIn(0, imageHeight - height)
        return Crop(cropLeft, cropTop, cropLeft + width, cropTop + height)
    }

    fun accepts(full: SubjectMask, detail: SubjectMask): Boolean {
        if (full.region != SubjectMaskRegion.FULL || detail.region == SubjectMaskRegion.FULL ||
            detail.touchesInteriorCropBoundary()
        ) return false

        // Each pass is evaluated at its own grid's texel centers. Recall makes
        // sure the crop retained the first subject; precision rejects new foreground elsewhere.
        val stable = stableRegion(detail) ?: return false
        return coreAgreement(full, detail) >= MIN_CORE_RECALL &&
            coreAgreement(detail, full) >= MIN_CORE_PRECISION && retainsFineSupport(full, detail, stable)
    }

    fun acceptsHead(full: SubjectMask, detail: SubjectMask, face: SubjectMaskRegion): Boolean {
        val anchor = upperFaceAnchor(face)
        if (full.region != SubjectMaskRegion.FULL || detail.region == SubjectMaskRegion.FULL ||
            cutsHeadAtCropEdge(detail, anchor.bottom) || !containsFaceCore(full, anchor) ||
            !containsFaceCore(detail, anchor)
        ) return false

        val stable = stableRegion(detail) ?: return false
        if (stable.left > anchor.left || stable.top > anchor.top ||
            stable.right < anchor.right || stable.bottom < anchor.bottom
        ) return false
        return coreAgreement(full, detail, stable) >= MIN_CORE_RECALL &&
            coreAgreement(detail, full, stable) >= MIN_CORE_PRECISION && retainsFineSupport(full, detail, stable)
    }

    private fun upperFaceAnchor(face: SubjectMaskRegion): SubjectMaskRegion = SubjectMaskRegion(
        face.left + 0.2f * face.width,
        face.top + 0.2f * face.height,
        face.left + 0.8f * face.width,
        face.top + 0.62f * face.height,
    )

    private fun containsFaceCore(mask: SubjectMask, anchor: SubjectMaskRegion): Boolean {
        var hits = 0
        for (y in 0 until FACE_GRID_SIZE) {
            val v = anchor.top + anchor.height * (y + 0.5f) / FACE_GRID_SIZE
            for (x in 0 until FACE_GRID_SIZE) {
                val u = anchor.left + anchor.width * (x + 0.5f) / FACE_GRID_SIZE
                if (mask.isSubjectAt(u, v)) hits++
            }
        }
        return hits >= MIN_FACE_GRID_HITS
    }

    private fun cutsHeadAtCropEdge(mask: SubjectMask, headBottom: Float): Boolean {
        val region = mask.region
        for (y in 0 until mask.height) {
            val v = region.top + (y + 0.5f) / mask.height * region.height
            val checksSides = v <= headBottom
            for (x in 0 until mask.width) {
                val topEdge = region.top > 0f && y < CROP_EDGE_TEXELS
                val sideEdge = checksSides && ((region.left > 0f && x < CROP_EDGE_TEXELS) ||
                    (region.right < 1f && x >= mask.width - CROP_EDGE_TEXELS))
                // The shoulders may continue into the seams below the face.
                if ((topEdge || sideEdge) && mask.values[y * mask.width + x] >= CORE_ALPHA) return true
            }
        }
        return false
    }

    private fun stableRegion(mask: SubjectMask): SubjectMaskRegion? {
        val region = mask.region
        val insetX = DETAIL_SEAM_TEXELS * region.width / mask.width
        val insetY = DETAIL_SEAM_TEXELS * region.height / mask.height
        val left = if (region.left > 0f) region.left + insetX else region.left
        val top = if (region.top > 0f) region.top + insetY else region.top
        val right = if (region.right < 1f) region.right - insetX else region.right
        val bottom = if (region.bottom < 1f) region.bottom - insetY else region.bottom
        return if (left < right && top < bottom) SubjectMaskRegion(left, top, right, bottom) else null
    }

    /** Rejects only substantial loss of narrow, continuous soft strands outside the seam. */
    private fun retainsFineSupport(full: SubjectMask, detail: SubjectMask, stable: SubjectMaskRegion): Boolean {
        val texelX = 1f / full.width
        val texelY = 1f / full.height
        var supportedAlpha = 0.0
        var lostAlpha = 0.0
        for (y in 1 until full.height - 1) {
            val v = (y + 0.5f) * texelY
            if (v < stable.top || v > stable.bottom) continue
            for (x in 1 until full.width - 1) {
                val u = (x + 0.5f) * texelX
                val index = y * full.width + x
                val alpha = full.values[index]
                if (u < stable.left || u > stable.right || alpha < MIN_RIDGE_ALPHA || alpha >= CORE_ALPHA) continue
                var isRidge = false
                var retained = false
                for (direction in ridgeNormalX.indices) {
                    val dx = ridgeNormalX[direction]
                    val dy = ridgeNormalY[direction]
                    val normal = dy * full.width + dx
                    val tangent = dx * full.width - dy
                    val sides = maxOf(full.values[index - normal], full.values[index + normal])
                    val along = minOf(full.values[index - tangent], full.values[index + tangent])
                    // A silhouette shoulder has support on one normal side. A narrow strand
                    // drops on both sides and remains visible along its tangent.
                    if (sides > alpha * MAX_RIDGE_SIDE_ALPHA || along < alpha * MIN_RIDGE_LENGTH_ALPHA) continue
                    isRidge = true
                    if (detailSupportsRidge(detail, u, v, dx * texelX, dy * texelY)) {
                        retained = true
                        break
                    }
                }
                if (!isRidge) continue
                supportedAlpha += alpha
                if (!retained) lostAlpha += alpha
            }
        }
        return lostAlpha < MIN_LOST_RIDGE_MASS || lostAlpha < supportedAlpha * MAX_LOST_RIDGE_FRACTION
    }

    private fun detailSupportsRidge(mask: SubjectMask, u: Float, v: Float, dx: Float, dy: Float): Boolean {
        // Search a single full-pass texel either way along the normal. Step at
        // the finer mask's sampling rate so a shifted thin strand remains valid.
        val steps = maxOf(1, ceil(maxOf(
            abs(dx) * mask.width / mask.region.width,
            abs(dy) * mask.height / mask.region.height,
        )).toInt())
        for (step in -steps..steps) {
            val offset = step.toFloat() / steps
            if (mask.sample(u + dx * offset, v + dy * offset) >= MIN_DETAIL_SUPPORT_ALPHA) return true
        }
        return false
    }

    private fun coreAgreement(
        source: SubjectMask,
        reference: SubjectMask,
        stable: SubjectMaskRegion = SubjectMaskRegion.FULL,
    ): Double {
        var area = 0
        var overlap = 0
        val region = source.region
        for (y in 0 until source.height) {
            val v = region.top + (y + 0.5f) / source.height * region.height
            if (v < stable.top || v > stable.bottom) continue
            for (x in 0 until source.width) {
                if (source.values[y * source.width + x] < CORE_ALPHA) continue
                val u = region.left + (x + 0.5f) / source.width * region.width
                if (u < stable.left || u > stable.right) continue
                area++
                if (reference.isSubjectAt(u, v)) overlap++
            }
        }
        return if (area >= minimumCorePixels(source.values.size)) overlap.toDouble() / area else 0.0
    }

    private fun minimumCorePixels(pixels: Int): Int = maxOf(9, ceil(pixels * MIN_CORE_FRACTION).toInt())

    private fun samplingRate(width: Int, height: Int, modelWidth: Int, modelHeight: Int): Pair<Double, Double> {
        val scale = minOf(modelWidth.toFloat() / width, modelHeight.toFloat() / height)
        val tensorWidth = (width * scale).roundToInt().coerceIn(1, modelWidth)
        val tensorHeight = (height * scale).roundToInt().coerceIn(1, modelHeight)
        // Upsampling a bitmap cannot create more independent original pixels.
        return minOf(tensorWidth.toDouble() / width, 1.0) to minOf(tensorHeight.toDouble() / height, 1.0)
    }
}
