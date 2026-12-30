package com.hinnka.mycamera.raw

import android.graphics.Bitmap
import android.graphics.Rect
import com.hinnka.mycamera.hdr.RawHdrSidecarTexture

data class RawRenderPlan(
    val sceneNormalizationGain: Float,
    val sdrCurveLut: FloatArray? = null,
)

class GpuSdrTextureSource internal constructor(
    internal val textureId: Int,
    val width: Int,
    val height: Int,
) {
    @Volatile
    internal var released: Boolean = false
}

data class RawHdrRenderResult(
    val sdrBitmap: Bitmap,
    val hdrReferenceBitmap: Bitmap? = null,
    val rawInputWidth: Int = 0,
    val rawInputHeight: Int = 0,
    val outputSourceBounds: Rect? = null,
    val outputRotation: Int = 0,
    val effectiveDefaultCrop: Rect? = null,
    val hdrSidecarTexture: RawHdrSidecarTexture? = null,
    val lutAppliedInGpu: Boolean = false,
    val ungradedSdrGpuSource: GpuSdrTextureSource? = null,
)
