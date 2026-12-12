package com.hinnka.mycamera.lut

import android.graphics.SurfaceTexture
import android.hardware.DataSpace
import android.os.Build

/**
 * Camera frames delivered with the BT.2100 HLG transfer function (10-bit camera streams).
 *
 * The encoding is read from each latched buffer instead of the session configuration, so frames
 * still in flight while a session is being replaced are always decoded with their own transfer.
 */
internal object HlgInputGl {
    fun isHlgFrame(surfaceTexture: SurfaceTexture): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            DataSpace.getTransfer(surfaceTexture.dataSpace) == DataSpace.TRANSFER_HLG
    }

    /**
     * Decodes an HLG signal to scene-linear BT.709 and re-encodes it with the sign-preserving sRGB
     * curve the colour pass works in. Values are not clamped: highlights above diffuse white stay
     * above 1.0 and colours outside BT.709 stay negative until the Log gamut conversion.
     *
     * The gain places BT.2408 diffuse white (75% HLG) at 1.0, which puts an 18% grey card
     * (38% HLG) at 0.18. Full-scale HLG is then 3.77, about 1.9 stops above diffuse white.
     *
     * The host declares `linearToSrgb`.
     */
    const val GLSL = """
        vec3 hlgToExtendedSrgb(vec3 signal) {
            const float a = 0.17883277;
            const float b = 0.28466892;
            const float c = 0.55991073;
            const float diffuseWhiteGain = 3.7741;
            vec3 hlg = clamp(signal, 0.0, 1.0);
            vec3 scene = mix(
                hlg * hlg / 3.0,
                (exp((hlg - c) / a) + b) / 12.0,
                step(0.5, hlg)
            );
            const mat3 bt2020ToBt709 = mat3(
                1.660491, -0.124550, -0.018151,
                -0.587641, 1.132900, -0.100579,
                -0.072850, -0.008349, 1.118730
            );
            return linearToSrgb(bt2020ToBt709 * scene * diffuseWhiteGain);
        }
    """
}
