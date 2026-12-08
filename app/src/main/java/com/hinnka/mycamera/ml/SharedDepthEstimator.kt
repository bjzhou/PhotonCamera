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

    private var estimator: DepthEstimator? = null
    private var estimatorInstallationRevision = -1L

    /** The initialized interpreter's model, without loading an interpreter or waiting for inference. */
    @Volatile
    var loadedModel: DepthModel.Estimator? = null
        private set

    suspend fun prewarm(context: Context, model: DepthModel.Estimator = DepthModel.DEPTH_ANYTHING_V3) {
        if (!DepthModelManager.isInstalled(context, model)) {
            throw IllegalStateException("Depth model $model is not installed")
        }
        withEstimator(context, model) { }
    }

    suspend fun estimateDepth(
        context: Context,
        inputBitmap: Bitmap,
        model: DepthModel.Estimator = DepthModel.DEPTH_ANYTHING_V3,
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
        model: DepthModel.Estimator,
        block: (DepthEstimator) -> T
    ): T = withContext(estimatorDispatcher) {
        mutex.withLock {
            val currentRevision = DepthModelManager.installationRevision(model)
            // Keep one live interpreter so switching photos does not retain both model graphs.
            if (loadedModel != model || estimatorInstallationRevision != currentRevision) {
                loadedModel?.let { previousModel ->
                    val releaseStarted = SystemClock.elapsedRealtime()
                    closeEstimator()
                    PLog.d(TAG, "Released depth model $previousModel for $model in " +
                        "${SystemClock.elapsedRealtime() - releaseStarted}ms")
                }
            }
            val resolved = estimator ?: DepthEstimator(context.applicationContext, model).also { created ->
                if (!created.isReady) {
                    created.close()
                    throw IllegalStateException("Depth model $model interpreter initialization failed")
                }
                estimator = created
                estimatorInstallationRevision = currentRevision
                loadedModel = model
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
                if (loadedModel == model) closeEstimator()
                removeInstallation()
            }
        }
    }

    private fun closeEstimator() {
        val previous = estimator
        loadedModel = null
        estimator = null
        estimatorInstallationRevision = -1L
        previous?.close()
    }
}
