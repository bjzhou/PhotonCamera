package com.hinnka.mycamera.lut

import android.opengl.GLES30
import com.hinnka.mycamera.BuildConfig
import com.hinnka.mycamera.camera.PreviewRawGpuBenchmarkResult
import com.hinnka.mycamera.processor.GlesGpuTimerQuery
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.utils.SystemPropertiesUtil
import java.util.Locale
import java.util.concurrent.atomic.AtomicLongArray

internal enum class PreviewRenderRequest(val logKey: String) {
    RAW("raw"),
    YUV("yuv"),
    OES("oes"),
    SHARED_RGB("sharedRgb"),
    STABILIZATION("stabilization"),
    SETTINGS("settings"),
    CAPTURE("capture"),
    SURFACE("surface"),
    EXPLICIT("explicit"),
    UNCHANGED_SETTINGS("unchangedSettings"),
}

/** Opt-in, context-local diagnostics. GPU results are polled, never awaited. */
internal class VideoRenderTiming private constructor(private val role: String, val diagnosticsEnabled: Boolean = true) {
    private class Stats {
        val cpu = ArrayList<Long>()
        val gpu = ArrayList<Long>()
        var unreliableCompute = false
        var rejected = 0
        var rejectedMaxNs = 0L
        var rejectedLifetimeMaxNs = 0L
    }
    private data class Query(val id: Int, val stage: String, val startNs: Long)

    private val session = java.lang.Long.toString(System.nanoTime(), 36)
    private val stats = linkedMapOf<String, Stats>()
    private val pending = ArrayList<Query>()
    // Requests can arrive from the UI, the camera, or the GL thread, including before EGL exists.
    private val previewRequests = if (role == "viewfinder") AtomicLongArray(PreviewRenderRequest.entries.size) else null
    private var active: Query? = null
    private var contextReady = false
    private var timerBits = 0
    private var unreliableCompute = false
    private var wrapNs = Long.MAX_VALUE
    private var frame = 0L
    private var rawFrame = 0L
    private var hasRawInput = false
    private var sampledFrame = false
    private var frameStartNs = 0L
    private var windowStartNs = 0L
    private var window = 0
    private var disjointInWindow = false
    private var discarded = 0
    private var skipped = 0
    private var rawBenchmark: RawPreviewGpuBenchmark? = null

    val isGpuTimingActive: Boolean
        get() = diagnosticsEnabled || rawBenchmark != null

    fun measureRawPreview(render: () -> Boolean): PreviewRawGpuBenchmarkResult {
        val benchmark = RawPreviewGpuBenchmark()
        // Both samplers consume the context's disjoint flag. Resume diagnostics on the next frame.
        discarded += pending.size
        pending.forEach { GlesGpuTimerQuery.delete(it.id) }
        pending.clear()
        rawBenchmark = benchmark
        try {
            return benchmark.measure(render)
        } finally {
            rawBenchmark = null
        }
    }

    fun beginFrame() {
        if (!contextReady) {
            contextReady = true
            timerBits = GlesGpuTimerQuery.counterBits()
            val renderer = GLES30.glGetString(GLES30.GL_RENDERER).orEmpty()
            // Adreno 840 can return near-zero elapsed times for compute with disjoint=false.
            unreliableCompute = !GlesGpuTimerQuery.hasReliableComputeElapsedTime(renderer)
            wrapNs = if (timerBits in 1..62) 1L shl timerBits else Long.MAX_VALUE
            if (timerBits > 0) GlesGpuTimerQuery.isDisjoint()
            PLog.i(TAG, "session=$session role=$role begin timerBits=$timerBits gpuEvery=$GPU_SAMPLE_INTERVAL " +
                "cpuScopes=inclusive cpuGpu=overlap gpuResults=delayed " +
                "gpu=$renderer driver=${GLES30.glGetString(GLES30.GL_VERSION)}")
        }
        collectReady()
        frameStartNs = System.nanoTime()
        if (windowStartNs == 0L) windowStartNs = frameStartNs
        hasRawInput = false
        sampledFrame = frame++ % GPU_SAMPLE_INTERVAL == 0L
    }

    /** Sample distinct incoming RAW frames even when UI redraws trigger additional GL frames. */
    fun beginRawInput() {
        hasRawInput = true
        sampledFrame = rawFrame++ % GPU_SAMPLE_INTERVAL == 0L
    }

    fun endFrame() {
        val elapsed = System.nanoTime() - frameStartNs
        recordCpu("frame.total", elapsed)
        if (hasRawInput) recordCpu("raw.frame.input", elapsed)
        collectReady()
        if (System.nanoTime() - windowStartNs >= 2_000_000_000L) report()
    }

    fun recordCpu(stage: String, ns: Long) {
        stats.getOrPut(stage) { Stats() }.cpu += ns
    }

    fun recordPreviewRequest(reason: PreviewRenderRequest) {
        previewRequests?.incrementAndGet(reason.ordinal)
    }

    fun beginGpu(stage: String, compute: Boolean) {
        rawBenchmark?.let {
            it.beginPass(compute)
            return
        }
        if (!diagnosticsEnabled) return
        check(active == null) { "Nested video GPU timing: ${active?.stage} / $stage" }
        if (timerBits == 0) return
        if (compute && unreliableCompute) {
            stats.getOrPut(stage) { Stats() }.unreliableCompute = true
            return
        }
        if (!sampledFrame) return
        if (pending.size >= 24) {
            skipped++
            return
        }
        val start = System.nanoTime()
        val id = GlesGpuTimerQuery.begin()
        if (id != 0) active = Query(id, stage, start) else skipped++
    }

    fun endGpu() {
        rawBenchmark?.let {
            it.endPass()
            return
        }
        active?.let {
            GlesGpuTimerQuery.end()
            pending += it
            active = null
        }
    }

    private fun invalidateDisjoint() {
        disjointInWindow = true
        stats.values.forEach { it.gpu.clear() }
        discarded += pending.size
        pending.forEach { GlesGpuTimerQuery.delete(it.id) }
        pending.clear()
    }

    private fun collectReady() {
        if (timerBits == 0) return
        if (GlesGpuTimerQuery.isDisjoint()) invalidateDisjoint()
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            val query = iterator.next()
            val ns = GlesGpuTimerQuery.poll(query.id)
            if (ns < 0) continue
            val lifetime = System.nanoTime() - query.startNs
            val values = stats.getOrPut(query.stage) { Stats() }
            if (lifetime >= wrapNs) discarded++
            else if (ns > lifetime) {
                // GPU execution cannot outlast submission-to-ready CPU time. Reject
                // inconsistent results even with disjoint=false, preserving the evidence.
                discarded++
                values.rejected++
                values.rejectedMaxNs = maxOf(values.rejectedMaxNs, ns)
                values.rejectedLifetimeMaxNs = maxOf(values.rejectedLifetimeMaxNs, lifetime)
            } else if (!disjointInWindow) values.gpu += ns
            GlesGpuTimerQuery.delete(query.id)
            iterator.remove()
        }
        if (GlesGpuTimerQuery.isDisjoint()) invalidateDisjoint()
    }

    private fun report() {
        val now = System.nanoTime()
        val spanMs = ms(now - windowStartNs)
        previewRequests?.let { requests ->
            val counts = LongArray(requests.length()) { requests.getAndSet(it, 0) }
            val submitted = counts.sum() - counts[PreviewRenderRequest.UNCHANGED_SETTINGS.ordinal]
            val breakdown = PreviewRenderRequest.entries.joinToString(" ") {
                "${it.logKey}=${counts[it.ordinal]}"
            }
            PLog.i(TAG, "session=$session role=$role window=$window event=previewRequests spanMs=$spanMs " +
                "draws=${stats["frame.total"]?.cpu?.size ?: 0} rawInputDraws=${stats["raw.frame.input"]?.cpu?.size ?: 0} " +
                "requested=$submitted $breakdown")
        }
        val status = when {
            timerBits == 0 -> "unsupported"
            disjointInWindow -> "disjoint"
            else -> "valid"
        }
        for ((stage, values) in stats) {
            val stageStatus = when {
                values.unreliableCompute -> "unreliable-compute"
                status == "valid" && values.rejected > 0 -> "invalid-lifetime"
                else -> status
            }
            PLog.i(TAG, "session=$session role=$role window=$window stage=$stage " +
                "spanMs=$spanMs ${summary("cpu", values.cpu)} " +
                "${summary("gpu", values.gpu)} gpuStatus=$stageStatus pending=${pending.size} " +
                "gpuRejected=${values.rejected} gpuRejectedMaxMs=${ms(values.rejectedMaxNs)} " +
                "gpuLifetimeMaxMs=${ms(values.rejectedLifetimeMaxNs)} " +
                "discarded=$discarded skipped=$skipped")
        }
        stats.clear()
        window++
        windowStartNs = now
        disjointInWindow = false
        discarded = 0
        skipped = 0
    }

    /** Call with the owning GL context current, before EGL teardown. Adds no GPU wait. */
    fun closeGl() {
        if (!contextReady) return
        check(active == null)
        collectReady()
        if (stats.isNotEmpty()) report()
        pending.forEach { GlesGpuTimerQuery.delete(it.id) }
        pending.clear()
        contextReady = false
    }

    /** Old query names belong to the lost context and must not be deleted in the new one. */
    fun resetAfterContextLoss() {
        active = null
        pending.clear()
        stats.clear()
        contextReady = false
        rawFrame = 0L
        windowStartNs = 0L
        disjointInWindow = false
        discarded = 0
        skipped = 0
    }

    private fun summary(prefix: String, values: List<Long>): String {
        if (values.isEmpty()) return "${prefix}N=0 ${prefix}AvgMs=NA ${prefix}P95Ms=NA ${prefix}MaxMs=NA"
        val sorted = values.sorted()
        return "${prefix}N=${values.size} ${prefix}AvgMs=${ms(values.sum() / values.size)} " +
            "${prefix}P95Ms=${ms(sorted[((values.size * 95 + 99) / 100 - 1).coerceAtLeast(0)])} " +
            "${prefix}MaxMs=${ms(sorted.last())}"
    }

    private fun ms(ns: Long) = String.format(Locale.US, "%.3f", ns / 1_000_000.0)

    companion object {
        private const val TAG = "VideoTiming"
        private const val GPU_SAMPLE_INTERVAL = 10L

        /** Runtime override set by the in-app video pipeline debug toggle. */
        @Volatile
        var globalDiagnosticsEnabled = false

        fun create(role: String): VideoRenderTiming? =
            if (BuildConfig.DEBUG &&
                (SystemPropertiesUtil.get("debug.photon.video.timing") == "true" || globalDiagnosticsEnabled)
            ) {
                VideoRenderTiming(role)
            } else null

        fun forRawPreviewBenchmark() = VideoRenderTiming("viewfinder", diagnosticsEnabled = false)
    }
}

internal inline fun <T> VideoRenderTiming?.cpu(stage: String, block: () -> T): T {
    if (this == null || !diagnosticsEnabled) return block()
    val start = System.nanoTime()
    try { return block() } finally { recordCpu(stage, System.nanoTime() - start) }
}

internal inline fun <T> VideoRenderTiming?.gpu(stage: String, block: () -> T): T =
    timeGpu(stage, compute = false, block)

internal inline fun <T> VideoRenderTiming?.compute(stage: String, block: () -> T): T =
    timeGpu(stage, compute = true, block)

private inline fun <T> VideoRenderTiming?.timeGpu(stage: String, compute: Boolean, block: () -> T): T {
    if (this == null || !isGpuTimingActive) return block()
    beginGpu(stage, compute)
    val start = if (diagnosticsEnabled) System.nanoTime() else 0L
    try { return block() } finally {
        val elapsed = if (diagnosticsEnabled) System.nanoTime() - start else 0L
        endGpu()
        if (diagnosticsEnabled) recordCpu(stage, elapsed)
    }
}
