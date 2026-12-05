package com.hinnka.mycamera.camera

import android.hardware.camera2.CaptureRequest

enum class RawMeteringTarget {
    DEFAULT,
    CENTER,
    TOUCH,
    INDEPENDENT,
    HIGHLIGHT,
}

/** Software metering intent for one submitted request. Geometry is local to the unrotated 3A array. */
internal data class RawMeteringRequest(
    val mode: MeteringMode,
    val target: RawMeteringTarget,
    val area: CameraCoordinateRect? = null,
    val centerX: Int? = null,
    val centerY: Int? = null,
    val coordinateWidth: Int? = null,
    val coordinateHeight: Int? = null,
    val eyeFocusActive: Boolean = false,
    /** The last submitted eye AF target in the request's 3A array, normalized before RAW cropping. */
    val eyeCenter: Pair<Float, Float>? = null,
)

internal data class RawMeteredRequestTag(
    val metering: RawMeteringRequest,
    val operation: Any?,
)

internal val CaptureRequest.rawMeteringRequest: RawMeteringRequest?
    get() = (tag as? RawMeteredRequestTag)?.metering

internal val CaptureRequest.operationTag: Any?
    get() = when (val requestTag = tag) {
        is RawMeteredRequestTag -> requestTag.operation
        else -> requestTag
    }
