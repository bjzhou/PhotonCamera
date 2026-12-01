package com.hinnka.mycamera.processor

import android.opengl.GLES30
import com.hinnka.mycamera.BuildConfig
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.utils.SystemPropertiesUtil

/** Opt-in isolation of each dispatch or draw, including compute on drivers with unreliable timer queries. */
internal class BokehPassTiming private constructor() {
    private class Sample(var calls: Int = 0, var submitNs: Long = 0, var wallNs: Long = 0)

    private val samples = mutableMapOf<String, Sample>()
    private var radixTiles = 0
    private var medianTiles = 0

    fun measure(label: String, submit: () -> Unit) {
        GLES30.glFinish()
        val start = System.nanoTime()
        submit()
        val submitted = System.nanoTime()
        GLES30.glFinish()
        val end = System.nanoTime()
        val sample = samples.getOrPut(label) { Sample() }
        sample.calls++
        sample.submitNs += submitted - start
        sample.wallNs += end - start
    }

    fun recordMedianTiles(radix: Int, total: Int) {
        radixTiles += radix
        medianTiles += total
    }

    fun report() {
        PLog.d(TAG, "Lens blur profiling: mode=isolated-completion radixTiles=$radixTiles/$medianTiles")
        for ((label, sample) in samples.entries.sortedByDescending { it.value.wallNs }) {
            PLog.d(
                TAG,
                "Lens blur pass: $label calls=${sample.calls} submit=${sample.submitNs / 1_000_000}ms " +
                    "completion=${sample.wallNs / 1_000_000}ms",
            )
        }
    }

    companion object {
        private const val TAG = "OglBokehProcessor"

        fun create(): BokehPassTiming? =
            if (BuildConfig.DEBUG && SystemPropertiesUtil.get("debug.photon.bokeh.timing") == "true") {
                BokehPassTiming()
            } else {
                null
            }
    }
}
