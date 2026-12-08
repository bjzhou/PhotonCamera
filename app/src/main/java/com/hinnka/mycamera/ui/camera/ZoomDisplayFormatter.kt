package com.hinnka.mycamera.ui.camera

import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.camera.LensType
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 格式化变焦倍率显示。
 */
internal fun formatZoomRatioLabel(ratio: Float): String {
    val roundedToTenth = (ratio * 10).roundToInt() / 10f
    return if (roundedToTenth < 10f) {
        String.format(Locale.US, "%.1fx", roundedToTenth)
    } else {
        "${ratio.roundToInt()}x"
    }
}

internal fun zoomRatioToFocalLength(zoomRatio: Float, mainCamera: CameraInfo?): String {
    val camera = mainCamera?.takeIf { it.focalLength35mmEquivalent > 0f }
        ?: return (23f * zoomRatio).toInt().toString()
    val baseZoom = if (camera.lensType == LensType.FRONT) camera.frontDisplayZoomBase() else 1f
    return (camera.focalLength35mmEquivalent * (zoomRatio / baseZoom)).roundToInt().toString()
}

internal fun CameraInfo.frontDisplayZoomBase(): Float = displayIntrinsicZoomRatio.takeIf { it > 0f } ?: 1f

internal fun CameraInfo.frontDisplayZoomRange(): ClosedFloatingPointRange<Float> {
    val baseZoom = frontDisplayZoomBase()
    return (minZoom * baseZoom)..(maxZoom * baseZoom)
}
