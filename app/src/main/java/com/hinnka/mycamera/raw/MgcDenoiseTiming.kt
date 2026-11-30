package com.hinnka.mycamera.raw

import android.os.Debug
import com.hinnka.mycamera.processor.GlesGpuCompletion

/** Capture-local diagnostic scopes. GPU boundaries include the wall time of fence submission and wait. */
internal class MgcDenoiseTiming(val enabled: Boolean) {
    private val fields = if (enabled) ArrayList<String>() else null

    inline fun <T> measure(stage: String, trackThreadCpu: Boolean = false, block: () -> T): T {
        if (!enabled) return block()
        val startNs = System.nanoTime()
        val cpuStartNs = if (trackThreadCpu) Debug.threadCpuTimeNanos() else -1L
        try {
            return block()
        } finally {
            val cpuEndNs = if (cpuStartNs >= 0L) Debug.threadCpuTimeNanos() else -1L
            record(stage, System.nanoTime() - startNs)
            if (cpuStartNs >= 0L && cpuEndNs >= cpuStartNs) {
                record("${stage}Cpu", cpuEndNs - cpuStartNs)
            }
        }
    }

    fun awaitGpu(stage: String, checkGlError: (String) -> Unit) {
        if (!enabled) return
        measure(stage) { GlesGpuCompletion.awaitSubmittedWork("MGC denoise $stage", checkGlError) }
    }

    fun logFields(): String = fields?.joinToString(" ").orEmpty()

    private fun record(stage: String, elapsedNs: Long) {
        fields?.add("${stage}Ms=${elapsedNs / 1_000_000L}")
    }
}
