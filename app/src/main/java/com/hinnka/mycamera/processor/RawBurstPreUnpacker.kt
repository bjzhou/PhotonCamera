package com.hinnka.mycamera.processor

import com.hinnka.mycamera.model.SafeImage
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Unpacks packed RAW10/RAW12 burst frames in parallel on CPU worker threads with an optional
 * sliding lookahead window so GPU selection/stacking never stalls on serial NEON unpacking while
 * bounding peak memory to at most the active window.
 */
internal class RawBurstPreUnpacker(
    private val images: List<SafeImage>,
    workerCount: Int = 4,
    initialWindowEnd: Int = images.size,
) : AutoCloseable {
    private val cancelled = AtomicBoolean(false)
    private val nextIndex = AtomicInteger(0)
    private val windowLock = ReentrantLock()
    private val windowCondition = windowLock.newCondition()
    private var windowEnd = initialWindowEnd.coerceIn(0, images.size)
    private val workers: List<Thread>

    init {
        val packedCount = images.count { it.isPackedRaw }
        val threadsToStart = if (packedCount > 1) {
            minOf(workerCount.coerceAtLeast(1), packedCount)
        } else {
            0
        }
        workers = List(threadsToStart) { workerId ->
            Thread(
                {
                    while (!cancelled.get()) {
                        val index = claimNextIndex()
                        if (index < 0) break
                        try {
                            images[index].preUnpackRawIfNeeded()
                        } catch (_: Throwable) {
                            // Leave validation/error reporting to the deterministic consumer path.
                        }
                    }
                },
                "RawPreUnpack-$workerId",
            ).apply {
                isDaemon = true
                start()
            }
        }
    }

    fun advanceWindow(newEndExclusive: Int) {
        if (workers.isEmpty()) return
        val clamped = newEndExclusive.coerceIn(0, images.size)
        windowLock.withLock {
            if (clamped > windowEnd) {
                windowEnd = clamped
                windowCondition.signalAll()
            }
        }
    }

    private fun claimNextIndex(): Int {
        while (true) {
            if (cancelled.get()) return -1
            val index = nextIndex.get()
            if (index >= images.size) return -1
            windowLock.withLock {
                while (!cancelled.get() && index >= windowEnd) {
                    try {
                        windowCondition.await()
                    } catch (_: InterruptedException) {
                        return -1
                    }
                }
            }
            if (cancelled.get()) return -1
            if (nextIndex.compareAndSet(index, index + 1)) {
                return index
            }
        }
    }

    override fun close() {
        cancelled.set(true)
        windowLock.withLock {
            windowCondition.signalAll()
        }
        var interrupted = false
        for (worker in workers) {
            while (worker.isAlive) {
                try {
                    worker.join()
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
        }
    }
}
