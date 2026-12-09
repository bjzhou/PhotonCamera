package com.hinnka.mycamera.lut

import android.opengl.GLES30
import com.hinnka.mycamera.camera.PreviewRawGpuBenchmarkResult
import com.hinnka.mycamera.processor.GlesGpuTimerQuery

/** Measures GPU work in the instrumented RAW preview passes on the owning GL thread. */
internal class RawPreviewGpuBenchmark {
    private data class Pass(val startQuery: Int, val endQuery: Int, val compute: Boolean)

    private class Measurement(val counterBits: Int, val timestamp: Boolean) {
        private val method = if (timestamp) "timestamp" else "elapsed"
        private val passes = ArrayList<Pass>()
        private var openQuery = 0
        private var openCompute = false
        private var queryFailed = false

        fun beginPass(compute: Boolean) {
            check(openQuery == 0) { "Nested RAW preview GPU benchmark pass" }
            openCompute = compute
            openQuery = if (timestamp) GlesGpuTimerQuery.timestamp() else GlesGpuTimerQuery.begin()
            if (openQuery == 0) queryFailed = true
        }

        fun endPass() {
            if (openQuery == 0) return
            val endQuery = if (timestamp) {
                GlesGpuTimerQuery.timestamp().also { if (it == 0) queryFailed = true }
            } else {
                GlesGpuTimerQuery.end()
                openQuery
            }
            passes += Pass(openQuery, endQuery, openCompute)
            openQuery = 0
        }

        fun result(status: String, durationNs: Long? = null) =
            PreviewRawGpuBenchmarkResult(durationNs, status, method, passes.size)

        fun read(submittedAtNs: Long): PreviewRawGpuBenchmarkResult {
            if (queryFailed || openQuery != 0) return result("query-failed")
            if (passes.isEmpty()) return result("no-passes")
            // Submit and wait once across the frame. Waiting per pass changes GPU scheduling.
            val fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            if (fence == 0L) return result("fence-failed")
            val wait = try {
                GLES30.glClientWaitSync(fence, GLES30.GL_SYNC_FLUSH_COMMANDS_BIT, QUERY_TIMEOUT_NS)
            } finally {
                GLES30.glDeleteSync(fence)
            }
            when (wait) {
                GLES30.GL_ALREADY_SIGNALED, GLES30.GL_CONDITION_SATISFIED -> Unit
                GLES30.GL_TIMEOUT_EXPIRED -> return result("timeout")
                else -> return result("fence-failed")
            }

            if (GlesGpuTimerQuery.isDisjoint()) return result("disjoint")
            val lifetimeNs = System.nanoTime() - submittedAtNs
            if (counterBits <= 62 && lifetimeNs >= (1L shl counterBits)) return result("counter-wrap")
            val mask = if (counterBits < Long.SIZE_BITS) (1L shl counterBits) - 1 else -1L
            var totalNs = 0L
            var demosaicMeasured = false
            for (pass in passes) {
                val end = GlesGpuTimerQuery.poll(pass.endQuery)
                if (end == -1L) return result("query-not-ready")
                val durationNs = if (timestamp) {
                    val start = GlesGpuTimerQuery.poll(pass.startQuery)
                    if (start == -1L) return result("query-not-ready")
                    (end - start) and mask
                } else {
                    end
                }
                if (durationNs < 0L || durationNs > lifetimeNs - totalNs) return result("invalid-duration")
                if (pass.compute && !demosaicMeasured) {
                    // Demosaic is the first dispatch and must take measurable GPU time.
                    if (durationNs == 0L) return result("invalid-demosaic-duration")
                    demosaicMeasured = true
                }
                totalNs += durationNs
            }
            if (GlesGpuTimerQuery.isDisjoint()) return result("disjoint")
            if (!demosaicMeasured) return result("missing-demosaic-timing")
            return result("valid", totalNs)
        }

        fun release() {
            if (openQuery != 0) GlesGpuTimerQuery.delete(openQuery)
            for (pass in passes) {
                GlesGpuTimerQuery.delete(pass.startQuery)
                if (timestamp) GlesGpuTimerQuery.delete(pass.endQuery)
            }
        }
    }

    private var active: Measurement? = null

    fun measure(render: () -> Boolean): PreviewRawGpuBenchmarkResult {
        check(active == null) { "RAW preview GPU benchmark already running" }
        val elapsedBits = GlesGpuTimerQuery.counterBits()
        val hasElapsedCounter = elapsedBits in VALID_COUNTER_BITS
        val renderer = GLES30.glGetString(GLES30.GL_RENDERER).orEmpty()
        // Elapsed queries track the scoped workload even on tiled GPUs whose timestamps
        // have framebuffer granularity. Use timestamps when compute elapsed time is unreliable.
        val measurement = if (hasElapsedCounter && GlesGpuTimerQuery.hasReliableComputeElapsedTime(renderer)) {
            Measurement(elapsedBits, timestamp = false)
        } else {
            val timestampBits = GlesGpuTimerQuery.timestampCounterBits()
            if (timestampBits !in VALID_COUNTER_BITS) {
                return if (hasElapsedCounter) PreviewRawGpuBenchmarkResult(null, "unreliable-compute", "elapsed")
                else PreviewRawGpuBenchmarkResult(null, "unsupported")
            }
            Measurement(timestampBits, timestamp = true)
        }
        GlesGpuTimerQuery.isDisjoint() // Discard events preceding this trial.
        val submittedAtNs = System.nanoTime()
        active = measurement
        try {
            if (!render()) return measurement.result("render-failed")
            return measurement.read(submittedAtNs)
        } finally {
            active = null
            measurement.release()
        }
    }

    fun beginPass(compute: Boolean) {
        active?.beginPass(compute)
    }

    fun endPass() {
        active?.endPass()
    }

    private companion object {
        val VALID_COUNTER_BITS = 30..Long.SIZE_BITS
        const val QUERY_TIMEOUT_NS = 250_000_000L
    }
}
