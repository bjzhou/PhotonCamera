package com.hinnka.mycamera.raw

/**
 * Coordinates native HDR-reference rendering through the selected engine's own HDR tone path.
 *
 * Stage 1 aligns the uncompressed linear scene to the LTM/HDRNet anchor via ShadowLevelMatching
 * (strictly linear gain outside shadows); Stage 2 runs the engine's native HDR curve/LUT/HLG LUT
 * and outputs extended linear sRGB directly.
 */
internal class RawHdrReferencePass(
    private val engineTonePass: RawEngineTonePass,
) {
    data class Input(
        val engineInput: RawEngineTonePass.Input,
        val enableShadowMatch: Boolean,
        val coordinateInput: RawEngineTonePass.HdrCoordinateInput? = null,
        val shadowMatchGain: Float? = null,
    )

    data class Output(val textureId: Int, val width: Int, val height: Int)

    fun initialize(): Boolean = true

    fun render(input: Input): Output? {
        return engineTonePass.renderHdrReference(
            input = input.engineInput,
            enableShadowMatch = input.enableShadowMatch,
            coordinateInput = input.coordinateInput,
            shadowMatchGain = input.shadowMatchGain,
        )?.let { Output(it.textureId, it.width, it.height) }
    }

    fun release() = Unit
}
