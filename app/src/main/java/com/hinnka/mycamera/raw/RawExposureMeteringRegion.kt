package com.hinnka.mycamera.raw

import android.graphics.Rect
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.camera.RawMeteringTarget
import com.hinnka.mycamera.processor.PhotonExposureMeteringTuning
import kotlin.math.floor
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/** Weighted AE area in normalized, unrotated RAW coordinates. */
@ConsistentCopyVisibility
data class RawExposureMeteringRegion internal constructor(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val weight: Float,
) {
    internal fun inBounds(
        originX: Float,
        originY: Float,
        width: Float,
        height: Float,
    ): RawExposureMeteringRegion? {
        val localLeft = ((left - originX) / width).coerceIn(0f, 1f)
        val localTop = ((top - originY) / height).coerceIn(0f, 1f)
        val localRight = ((right - originX) / width).coerceIn(0f, 1f)
        val localBottom = ((bottom - originY) / height).coerceIn(0f, 1f)
        if (localRight <= localLeft || localBottom <= localTop) return null
        return copy(left = localLeft, top = localTop, right = localRight, bottom = localBottom)
    }

    internal fun clamped(): RawExposureMeteringRegion? {
        val l = left.coerceIn(0f, 1f)
        val t = top.coerceIn(0f, 1f)
        val r = right.coerceIn(0f, 1f)
        val b = bottom.coerceIn(0f, 1f)
        if (r <= l || b <= t) return null
        return copy(left = l, top = t, right = r, bottom = b)
    }
}

/** Frame-specific RAW coordinates before applying the current software crop. */
@ConsistentCopyVisibility
data class RawExposureMeteringContext internal constructor(
    internal val mode: MeteringMode = MeteringMode.SYSTEM_DEFAULT,
    internal val target: RawMeteringTarget = RawMeteringTarget.DEFAULT,
    internal val center: Pair<Float, Float>? = null,
    internal val region: RawExposureMeteringRegion? = null,
    internal val eye: Pair<Float, Float>? = null,
    internal val faces: List<RawExposureMeteringRegion> = emptyList(),
) {
    internal fun withModeOverride(mode: MeteringMode): RawExposureMeteringContext {
        return copy(
            mode = mode,
            target = RawMeteringTarget.DEFAULT,
            center = null,
            region = null,
            eye = null,
        )
    }

    internal fun inSamplingArea(area: PhotonPgtmSamplingArea): RawExposureMeteringContext {
        if (area == PhotonPgtmSamplingArea.FULL) return this
        val left = area.originH.toFloat()
        val top = area.originV.toFloat()
        val width = area.extentH.toFloat()
        val height = area.extentV.toFloat()
        fun map(point: Pair<Float, Float>?): Pair<Float, Float>? {
            if (point == null) return null
            val x = (point.first - left) / width
            val y = (point.second - top) / height
            return if (x in 0f..1f && y in 0f..1f) x to y else null
        }
        return copy(
            center = map(center),
            region = region?.inBounds(left, top, width, height),
            eye = map(eye),
            // Keep the full face center and size when only part of its box is visible.
            faces = faces.mapNotNull { face ->
                val mapped = face.copy(
                    left = (face.left - left) / width,
                    top = (face.top - top) / height,
                    right = (face.right - left) / width,
                    bottom = (face.bottom - top) / height,
                )
                mapped.takeIf { it.right > 0f && it.bottom > 0f && it.left < 1f && it.top < 1f }
            },
        )
    }

    internal fun resolve(width: Int, height: Int, tuning: PhotonExposureMeteringTuning): RawExposureMeteringPlan {
        // Average metering strictly evaluates the full frame without subject or point bias.
        if (mode == MeteringMode.AVERAGE) {
            return RawExposureMeteringPlan(
                mode = mode,
                target = RawMeteringTarget.DEFAULT,
                local = null,
                faces = emptyList(),
                tuning = tuning,
                primaryFace = null,
                faceBlendWeight = 0f,
            )
        }
        val activeEye = eye?.takeIf { (x, y) -> x in 0f..1f && y in 0f..1f }
        val eyeTargetUnavailable = target == RawMeteringTarget.EYE && activeEye == null
        val resolvedTarget = when {
            activeEye != null -> RawMeteringTarget.EYE
            !eyeTargetUnavailable -> target
            mode == MeteringMode.CENTER_WEIGHTED || mode == MeteringMode.SPOT -> RawMeteringTarget.CENTER
            else -> RawMeteringTarget.DEFAULT
        }
        val hasExplicitTarget = resolvedTarget == RawMeteringTarget.TOUCH || resolvedTarget == RawMeteringTarget.INDEPENDENT
        val localPoint = activeEye ?: center.takeUnless { eyeTargetUnavailable }
        val point = localPoint ?: (0.5f to 0.5f)
        val aspect = width.toFloat() / minOf(width, height).coerceAtLeast(1)
        val verticalAspect = height.toFloat() / minOf(width, height).coerceAtLeast(1)
        val localRegion = region.takeUnless { eyeTargetUnavailable }
        val regionWidth = localRegion?.let { (it.right - it.left) * 0.5f } ?: TOUCH_DEFAULT_HALF_EXTENT
        val regionHeight = localRegion?.let { (it.bottom - it.top) * 0.5f } ?: TOUCH_DEFAULT_HALF_EXTENT
        val local = when (mode) {
            MeteringMode.SPOT -> {
                val halfSide = tuning.spotSizeFraction * 0.5f
                RawExposureMeteringWindow(
                    point,
                    (halfSide / aspect).coerceAtLeast(java.lang.Float.MIN_NORMAL),
                    (halfSide / verticalAspect).coerceAtLeast(java.lang.Float.MIN_NORMAL),
                )
            }
            MeteringMode.CENTER_WEIGHTED -> RawExposureMeteringWindow(
                point,
                CENTER_WEIGHTED_HALF_EXTENT,
                CENTER_WEIGHTED_HALF_EXTENT,
            )
            MeteringMode.SYSTEM_DEFAULT -> localPoint
                ?.takeIf { hasExplicitTarget }
                ?.let {
                    RawExposureMeteringWindow(
                        it,
                        maxOf(regionWidth, TOUCH_DEFAULT_HALF_EXTENT),
                        maxOf(regionHeight, TOUCH_DEFAULT_HALF_EXTENT),
                    )
                }
            MeteringMode.HIGHLIGHT_PRIORITY,
            MeteringMode.AVERAGE -> null
        }

        val meteredFaces = if (mode == MeteringMode.SYSTEM_DEFAULT && !hasExplicitTarget && tuning.faceLongFraction > 0f) {
            if (activeEye == null) {
                faces
            } else {
                val (x, y) = activeEye
                faces.asSequence()
                    .filter { x in it.left..it.right && y in it.top..it.bottom }
                    .minByOrNull { (it.right - it.left) * (it.bottom - it.top) }
                    ?.let(::listOf)
                    .orEmpty()
            }
        } else {
            emptyList()
        }

        val (primaryFace, faceBlendWeight) = selectPrimaryFace(meteredFaces, tuning.faceLongFraction)
        return RawExposureMeteringPlan(
            mode = mode,
            target = resolvedTarget,
            local = local,
            faces = meteredFaces,
            tuning = tuning,
            primaryFace = primaryFace,
            faceBlendWeight = faceBlendWeight,
        )
    }

    private companion object {
        // 45% edge length (~20% frame area) focuses on the central subject while avoiding dark frame borders.
        const val CENTER_WEIGHTED_HALF_EXTENT = 0.225f
        const val TOUCH_DEFAULT_HALF_EXTENT = 0.25f
        const val FACE_FADE_MIN_EXTENT = 0.03f
        const val FACE_FADE_MAX_EXTENT = 0.08f

        fun selectPrimaryFace(
            faces: List<RawExposureMeteringRegion>,
            maxFraction: Float,
        ): Pair<RawExposureMeteringRegion?, Float> {
            if (faces.isEmpty() || maxFraction <= 0f) return null to 0f
            var bestFace: RawExposureMeteringRegion? = null
            var bestScore = 0f
            for (face in faces) {
                val clamped = face.clamped() ?: continue
                val confidence = clamped.weight.coerceIn(0f, 1f)
                if (confidence <= 0f) continue
                val area = (clamped.right - clamped.left) * (clamped.bottom - clamped.top)
                val cx = (clamped.left + clamped.right) * 0.5f
                val cy = (clamped.top + clamped.bottom) * 0.5f
                val dist = hypot((cx - 0.5f).toDouble(), (cy - 0.5f).toDouble()).toFloat() / 0.70710677f
                val centerBias = (1f - 0.3f * dist.coerceIn(0f, 1f))
                val score = area * confidence * centerBias
                if (score > bestScore) {
                    bestScore = score
                    bestFace = clamped
                }
            }
            val face = bestFace ?: return null to 0f
            val area = (face.right - face.left) * (face.bottom - face.top)
            val extent = sqrt(area.coerceAtLeast(0f))
            val t = ((extent - FACE_FADE_MIN_EXTENT) / (FACE_FADE_MAX_EXTENT - FACE_FADE_MIN_EXTENT))
                .coerceIn(0f, 1f)
            val areaFade = t * t * (3f - 2f * t)
            val weight = (maxFraction * face.weight.coerceIn(0f, 1f) * areaFade).coerceIn(0f, 1f)
            return if (weight > 1e-4f) face to weight else null to 0f
        }
    }
}

internal data class RawExposureMeteringWindow(val center: Pair<Float, Float>, val radiusX: Float, val radiusY: Float)

internal data class RawExposureMeteringPlan(
    val mode: MeteringMode,
    val target: RawMeteringTarget,
    val local: RawExposureMeteringWindow?,
    val faces: List<RawExposureMeteringRegion>,
    val tuning: PhotonExposureMeteringTuning,
    val primaryFace: RawExposureMeteringRegion? = null,
    val faceBlendWeight: Float = 0f,
) {
    /** Pixel bounds inside [fullBounds] for the primary Fast Moments metering pass. */
    internal fun meteringPixelBounds(fullBounds: Rect): Rect {
        val window = local ?: return Rect(fullBounds)
        if (window.radiusX <= 0f || window.radiusY <= 0f) return Rect(fullBounds)
        val normLeft = (window.center.first - window.radiusX).coerceIn(0f, 1f)
        val normTop = (window.center.second - window.radiusY).coerceIn(0f, 1f)
        val normRight = (window.center.first + window.radiusX).coerceIn(0f, 1f)
        val normBottom = (window.center.second + window.radiusY).coerceIn(0f, 1f)
        return normalizedToPixels(fullBounds, normLeft, normTop, normRight, normBottom)
    }

    /** Pixel bounds inside [fullBounds] for the auxiliary primary-face long metering pass, if active. */
    internal fun facePixelBounds(fullBounds: Rect): Rect? {
        val face = primaryFace?.takeIf { faceBlendWeight > 0f } ?: return null
        return normalizedToPixels(fullBounds, face.left, face.top, face.right, face.bottom)
    }

    private companion object {
        fun normalizedToPixels(fullBounds: Rect, left: Float, top: Float, right: Float, bottom: Float): Rect {
            val width = fullBounds.width().coerceAtLeast(1)
            val height = fullBounds.height().coerceAtLeast(1)
            var pxLeft = fullBounds.left + floor(left * width).toInt()
            var pxTop = fullBounds.top + floor(top * height).toInt()
            var pxRight = fullBounds.left + ceil(right * width).toInt()
            var pxBottom = fullBounds.top + ceil(bottom * height).toInt()
            pxLeft = pxLeft.coerceIn(fullBounds.left, fullBounds.right - 1)
            pxTop = pxTop.coerceIn(fullBounds.top, fullBounds.bottom - 1)
            pxRight = pxRight.coerceIn(pxLeft + 1, fullBounds.right)
            pxBottom = pxBottom.coerceIn(pxTop + 1, fullBounds.bottom)
            return Rect(pxLeft, pxTop, pxRight, pxBottom)
        }
    }
}
