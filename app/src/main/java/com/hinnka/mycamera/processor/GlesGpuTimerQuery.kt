package com.hinnka.mycamera.processor

/** Thin optional bridge for GL_EXT_disjoint_timer_query on the current EGL context. */
internal object GlesGpuTimerQuery {
    private val adreno840 = Regex("Adreno(?: \\(TM\\))? 840\\b", RegexOption.IGNORE_CASE)

    init {
        System.loadLibrary("my-native-lib")
    }

    /** Returns the timer counter width, or 0 when the extension is unavailable. */
    external fun counterBits(): Int

    /** Returns the GPU timestamp counter width, or 0 when the driver has no usable counter. */
    external fun timestampCounterBits(): Int

    /** Queues a GPU completion timestamp and returns its query id, or 0 when unavailable. */
    external fun timestamp(): Int

    /** Begins a non-blocking elapsed-time query and returns its id, or 0 when unavailable. */
    external fun begin(): Int

    /** Ends the active elapsed-time query, if any. */
    external fun end()

    /** Returns the timer result in nanoseconds, or -1 while the query is unavailable/not ready. */
    external fun poll(query: Int): Long

    /** Returns the current GPU disjoint flag. */
    external fun isDisjoint(): Boolean

    /** Deletes a query object. */
    external fun delete(query: Int)

    /** Adreno 840 can return near-zero elapsed times for compute with disjoint=false. */
    fun hasReliableComputeElapsedTime(renderer: String): Boolean = !adreno840.containsMatchIn(renderer)
}
