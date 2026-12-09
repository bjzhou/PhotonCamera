package com.hinnka.mycamera.camera

/** Viewfinder input for standard RAW photo sessions. */
enum class RawPreviewStream {
    AUTO,
    RAW,
    YUV;

    companion object {
        val deviceDefault: RawPreviewStream
            get() = AUTO
    }
}
