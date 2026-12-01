package com.hinnka.mycamera.camera

import android.os.Build

/** Viewfinder input for standard RAW photo sessions. */
enum class RawPreviewStream {
    RAW,
    YUV;

    companion object {
        val deviceDefault: RawPreviewStream
            get() = RAW
    }
}
