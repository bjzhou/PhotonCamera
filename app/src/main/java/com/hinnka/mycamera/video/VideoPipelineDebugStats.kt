package com.hinnka.mycamera.video

/**
 * Live video pipeline diagnostics for the in-app debug overlay.
 *
 * Refreshed about once per second while recording by [VideoRecorder]; `null` when not recording.
 * Frame-rate values are measured over a sliding one-second window, so they reflect what the
 * encoder actually receives rather than the requested rate.
 */
data class VideoPipelineDebugStats(
    val requestedFps: Int,
    val incomingFps: Float,
    val acceptedFps: Float,
    val renderedFps: Float,
    val pendingFrames: Int,
    val avgRenderMs: Float,
    val maxRenderMs: Float,
    /** Camera input transfer curve observed on the stream, e.g. "HLG 10-bit" or "SDR". */
    val inputTransfer: String,
    /** Pixel format of the EGL surface feeding the encoder, e.g. "RGB10_A2" or "RGBA8888". */
    val encoderSurface: String,
    /** Encoder bit-depth profile actually configured, e.g. "HEVC Main10"; "8-bit" when none. */
    val encoderProfile: String,
)