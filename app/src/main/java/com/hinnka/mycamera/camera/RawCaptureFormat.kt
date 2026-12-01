package com.hinnka.mycamera.camera

import android.graphics.ImageFormat

/** Preferred RAW output for standard Professional mode capture and RAW viewfinder. */
enum class RawCaptureFormat(internal val imageFormat: Int?) {
    AUTO(null),
    RAW12(ImageFormat.RAW12),
    RAW10(ImageFormat.RAW10),
    RAW_SENSOR(ImageFormat.RAW_SENSOR);

    internal companion object {
        val automaticOrder = entries.mapNotNull { it.imageFormat }
    }
}
