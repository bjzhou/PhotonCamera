package com.hinnka.mycamera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.os.SystemClock
import com.hinnka.mycamera.model.SafeImage
import java.util.concurrent.atomic.AtomicReference

internal data class RawPreviewLevelOverrides(val black: Float?, val white: Float?)

internal class PreviewRawFrame(
    val image: SafeImage,
    val result: CaptureResult,
    val characteristics: CameraCharacteristics,
    val timestampNs: Long,
    val sessionGeneration: Long,
    val cameraId: String,
    val cfaPatternOverride: Int?,
    val levelOverrides: RawPreviewLevelOverrides?,
    val rawBlackBorderCrop: RawBlackBorderCrop?,
    val exposureCompensationEv: Float,
    val lensShadingCorrectionEnabled: Boolean,
) : AutoCloseable {
    override fun close() = image.close()
}

/** Transfers the latest RAW preview lease from the camera handler to the GL thread. */
class PreviewRawFrameChannel {
    internal class RenderProgress(val sessionGeneration: Long) {
        @Volatile
        var lastRenderedAtMs: Long = -1L
            private set

        @Volatile
        var reconfiguredAtMs: Long = -1L
            private set

        @Volatile
        var failure: String? = null
            private set

        fun noteRenderedFrame() {
            failure = null
            lastRenderedAtMs = SystemClock.uptimeMillis()
            reconfiguredAtMs = -1L
        }

        fun noteReconfigured() {
            failure = null
            reconfiguredAtMs = SystemClock.uptimeMillis()
        }

        fun noteFailure(reason: String) {
            if (failure == null) failure = reason
        }
    }

    private val latest = AtomicReference<PreviewRawFrame?>(null)
    private val listener = AtomicReference<(() -> Unit)?>(null)
    @Volatile
    internal var renderProgress: RenderProgress? = null
        private set

    internal fun startMonitoring(sessionGeneration: Long) {
        renderProgress = RenderProgress(sessionGeneration)
    }

    internal fun stopMonitoring() {
        renderProgress = null
    }

    internal fun isMonitoring(sessionGeneration: Long): Boolean =
        isActive && renderProgress?.sessionGeneration == sessionGeneration

    internal fun noteRenderedFrame(sessionGeneration: Long) {
        renderProgress?.takeIf { it.sessionGeneration == sessionGeneration }?.noteRenderedFrame()
    }

    internal fun noteRenderReconfigured() {
        renderProgress?.noteReconfigured()
    }

    internal fun noteRenderFailure(sessionGeneration: Long, reason: String) {
        renderProgress?.takeIf { it.sessionGeneration == sessionGeneration }?.noteFailure(reason)
    }

    @Volatile
    var isActive: Boolean = false
        internal set(value) {
            if (field == value) return
            field = value
            onFrameAvailable?.invoke()
        }

    var onFrameAvailable: (() -> Unit)?
        get() = listener.get()
        set(value) {
            listener.set(value)
            if (value != null && (isActive || latest.get() != null)) value()
        }

    internal fun clearListener(expected: () -> Unit): Boolean = listener.compareAndSet(expected, null)

    internal fun publish(frame: PreviewRawFrame) {
        latest.getAndSet(frame)?.close()
        onFrameAvailable?.invoke()
    }

    /** The caller owns the returned frame and must close it. */
    internal fun take(): PreviewRawFrame? = latest.getAndSet(null)

    internal fun discard() {
        latest.getAndSet(null)?.close()
    }
}
