package com.hinnka.mycamera.ml

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

object SharedDepthEstimator {
    private const val TAG = "SharedDepthEstimator"
    private val mutex = Mutex()
    private val estimatorDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SharedDepthEstimator").apply {
            isDaemon = true
        }
    }.asCoroutineDispatcher()

    @Volatile
    private var estimator: DepthEstimator? = null
    private var estimatorModel: DepthModel? = null
    private var estimatorInstallationRevision = -1L

    suspend fun prewarm(context: Context, model: DepthModel = DepthModel.DEPTH_ANYTHING_V3) {
        if (!DepthModelManager.isInstalled(context, model)) {
            throw IllegalStateException("Depth model $model is not installed")
        }
        withEstimator(context, model) { }
    }

    suspend fun estimateDepth(
        context: Context,
        inputBitmap: Bitmap,
        model: DepthModel = DepthModel.DEPTH_ANYTHING_V3,
    ): RelativeDepthMap? {
        if (!DepthModelManager.isInstalled(context, model)) {
            return null
        }
        return try {
            withEstimator(context, model) { estimator ->
                estimator.estimateDepth(inputBitmap)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            PLog.e(TAG, "Depth model $model inference is unavailable", e)
            null
        }
    }

    private suspend fun <T> withEstimator(
        context: Context,
        model: DepthModel,
        block: (DepthEstimator) -> T
    ): T = withContext(estimatorDispatcher) {
        mutex.withLock {
            val currentRevision = DepthModelManager.installationRevision(model)
            // Keep one live interpreter so switching photos does not retain both model graphs.
            if (estimatorModel != model || estimatorInstallationRevision != currentRevision) {
                estimator?.let { previous ->
                    val releaseStarted = SystemClock.elapsedRealtime()
                    previous.close()
                    PLog.d(TAG, "Released depth model $estimatorModel for $model in " +
                        "${SystemClock.elapsedRealtime() - releaseStarted}ms")
                }
                estimator = null
            }
            val resolved = estimator ?: DepthEstimator(context.applicationContext, model).also { created ->
                if (!created.isReady) {
                    created.close()
                    throw IllegalStateException("Depth model $model interpreter initialization failed")
                }
                estimator = created
                estimatorModel = model
                estimatorInstallationRevision = currentRevision
            }
            block(resolved)
        }
    }

    suspend fun close() {
        withContext(estimatorDispatcher) {
            mutex.withLock {
                closeEstimator()
            }
        }
    }

    internal suspend fun uninstall(model: DepthModel.Imported, removeInstallation: () -> Unit) {
        withContext(estimatorDispatcher) {
            mutex.withLock {
                if (estimatorModel == model) closeEstimator()
                removeInstallation()
            }
        }
    }

    private fun closeEstimator() {
        val previous = estimator
        estimator = null
        estimatorModel = null
        estimatorInstallationRevision = -1L
        previous?.close()
    }
}
