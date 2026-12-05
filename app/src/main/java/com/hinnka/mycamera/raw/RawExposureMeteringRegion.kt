package com.hinnka.mycamera.raw

import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.camera.RawMeteringTarget
import com.hinnka.mycamera.processor.PhotonExposureMeteringTuning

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
        val point = center ?: (0.5f to 0.5f)
        val aspect = width.toFloat() / minOf(width, height).coerceAtLeast(1)
        val verticalAspect = height.toFloat() / minOf(width, height).coerceAtLeast(1)
        val regionWidth = region?.let { (it.right - it.left) * 0.5f } ?: 0.2f
        val regionHeight = region?.let { (it.bottom - it.top) * 0.5f } ?: 0.2f
        val local = when (mode) {
            MeteringMode.SPOT -> {
                val halfSide = tuning.spotSizeFraction * 0.5f
                RawExposureMeteringWindow(point, halfSide / aspect, halfSide / verticalAspect)
            }
            MeteringMode.CENTER_WEIGHTED -> RawExposureMeteringWindow(point, regionWidth, regionHeight)
            MeteringMode.HIGHLIGHT_PRIORITY -> if (target == RawMeteringTarget.HIGHLIGHT && center != null) {
                RawExposureMeteringWindow(point, regionWidth, regionHeight)
            } else null
            MeteringMode.SYSTEM_DEFAULT, MeteringMode.AVERAGE -> null
        }
        val meteredFaces = if (mode == MeteringMode.SYSTEM_DEFAULT && target != RawMeteringTarget.TOUCH) {
            val selected = eye?.let { (x, y) ->
                faces.filter { x in it.left..it.right && y in it.top..it.bottom }
                    .minByOrNull { (it.right - it.left) * (it.bottom - it.top) }
            }
            if (selected == null) faces else listOf(selected)
        } else emptyList()
        return RawExposureMeteringPlan(mode, target, local, meteredFaces, aspect, verticalAspect, tuning)
    }
}

internal data class RawExposureMeteringWindow(val center: Pair<Float, Float>, val radiusX: Float, val radiusY: Float)

internal data class RawExposureMeteringPlan(
    val mode: MeteringMode,
    val target: RawMeteringTarget,
    val local: RawExposureMeteringWindow?,
    val faces: List<RawExposureMeteringRegion>,
    val aspectX: Float,
    val aspectY: Float,
    val tuning: PhotonExposureMeteringTuning,
)
