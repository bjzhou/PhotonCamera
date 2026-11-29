package com.hinnka.mycamera.hdr

import com.hinnka.mycamera.raw.RawDemosaicProcessor

/** A view of the RAW HDR luma grid owned by the RAW renderer's EGL context. */
class RawHdrSidecarTexture internal constructor(
    val width: Int,
    val height: Int,
    val sdrWidth: Int,
    val sdrHeight: Int,
    internal val textureId: Int,
    private val owner: RawDemosaicProcessor,
) {
    /** Runs [block] with the owner context current. The texture ID is valid only inside the block. */
    suspend fun <T> withTexture(block: (Int) -> T): T = owner.withHdrSidecarTexture(this, block)

    suspend fun readPixels(): RawHdrSidecarPixels? = withTexture { owner.readHdrSidecarPixels(this) }

    suspend fun release() = owner.releaseHdrSidecarTexture(this)
}

/**
 * Packed RGBA8 rows. The bottom GL row is the first Bitmap row. Each texel stores two IEEE half
 * floats (low and high bytes in RG, then BA). The unused pair in an odd-width row is zero.
 */
data class RawHdrSidecarPixels(
    val width: Int,
    val height: Int,
    val sdrWidth: Int,
    val sdrHeight: Int,
    val bytes: ByteArray,
)
