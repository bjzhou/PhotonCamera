package com.hinnka.mycamera.ml

import android.content.Context
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.utils.PLog
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import org.tensorflow.lite.Interpreter

sealed interface DepthModelDownloadState {
    data object Missing : DepthModelDownloadState

    data class Downloading(
        val progress: Float?,
        val isInstalling: Boolean
    ) : DepthModelDownloadState

    data object Ready : DepthModelDownloadState

    data object Failed : DepthModelDownloadState
}

/** Owns download, verification, and atomic installation for each supported depth model. */
object DepthModelManager {
    private const val TAG = "DepthModelManager"
    private const val MODEL_DIRECTORY = "ml_models/depth"
    private const val DEPTH_PRO_2_DIRECTORY = "ml_models/depth_pro_2"
    private const val MODEL_FILE_NAME = "depth.tflite"
    private const val MODEL_PART_FILE_NAME = "depth.tflite.part"
    private const val DEPTH_ANYTHING_V3_PATH =
        "/litert-community/Depth-Anything-3-Small/resolve/" +
            "5cd25d936e3fde2edef68f53b4123401454ac9c8/da3_small_gpu_fp16.tflite"
    private const val DEPTH_PRO_2_PATH =
        "/Binjia/depth-pro-2-b-litert/resolve/" +
            "e0b8153f70a8e5053fa39659abe8b868c347fb95/depth_pro_2_b_504x896_fp16_weights.tflite"

    /** Identifies per-photo caches on the original DA3 path. */
    internal val OFFICIAL_MODEL_ID: Long = DepthModel.DEPTH_ANYTHING_V3.modelId

    /** Depth Anything V2 and imported models lived here before Depth Anything 3. */
    private const val LEGACY_MODEL_DIRECTORY = "ml_models/depth_anything_v2"
    /** no_backup delegate caches of former models: V2 (NNAPI) and imported FP32 models. */
    private val LEGACY_DELEGATE_CACHE_DIRECTORIES = listOf(
        "depth_estimator_delegate_cache",
        "depth_fp32_delegate_cache",
    )
    /** Holds the model id whose per-photo depth caches were last swept. */
    private const val DEPTH_CACHE_MARKER_FILE_NAME = "depth_cache_model"

    private class Installation {
        val lock = Any()
        val verificationLock = Any()
        val mutableState = MutableStateFlow<DepthModelDownloadState>(DepthModelDownloadState.Missing)
        val state = mutableState.asStateFlow()
        var initialized = false
        var operationJob: Job? = null

        @Volatile
        var revision = 0L

        // Size and modification time of the file whose SHA-256 has been verified.
        var verifiedStamp: Pair<Long, Long>? = null
    }

    private val installations = DepthModel.entries.associateWith { Installation() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .build()

    internal fun installationRevision(model: DepthModel): Long = installations.getValue(model).revision

    val state: StateFlow<DepthModelDownloadState> = installations.getValue(DepthModel.DEPTH_ANYTHING_V3).state

    fun observe(context: Context, model: DepthModel = DepthModel.DEPTH_ANYTHING_V3): StateFlow<DepthModelDownloadState> {
        val installation = installations.getValue(model)
        initialize(context.applicationContext, model, installation)
        return installation.state
    }

    fun isInstalled(context: Context, model: DepthModel = DepthModel.DEPTH_ANYTHING_V3): Boolean {
        val appContext = context.applicationContext
        initialize(appContext, model, installations.getValue(model))
        return installedModelFileOrNull(appContext, model) != null
    }

    /** Checks the size and header of the installed file without reading its contents. */
    fun installedModelFileOrNull(context: Context, model: DepthModel = DepthModel.DEPTH_ANYTHING_V3): File? {
        return modelFile(context.applicationContext, model).takeIf { hasModelHeader(it, model) }
    }

    /**
     * The installed model after its SHA-256 matched the official model, hashed once per
     * installed file. A mismatching file is removed and the state returns to missing.
     * Must not run on the main thread.
     */
    internal fun requireVerifiedModelFile(context: Context, model: DepthModel = DepthModel.DEPTH_ANYTHING_V3): File {
        val appContext = context.applicationContext
        val installation = installations.getValue(model)
        initialize(appContext, model, installation)
        // Hashing takes a separate lock so that UI calls of [isInstalled] never wait for it.
        synchronized(installation.verificationLock) {
            val modelFile = installedModelFileOrNull(appContext, model)
                ?: throw IllegalStateException("Depth model $model is not installed")
            val stamp = modelFile.length() to modelFile.lastModified()
            if (installation.verifiedStamp == stamp) return modelFile
            if (sha256(modelFile) != model.sha256) {
                PLog.w(TAG, "Removing depth model $model after checksum verification failed")
                modelFile.deleteIfExistsOrLog()
                installation.verifiedStamp = null
                installation.revision++
                installation.mutableState.value = DepthModelDownloadState.Missing
                throw IllegalStateException("The installed depth model failed verification")
            }
            installation.verifiedStamp = stamp
            return modelFile
        }
    }

    fun download(context: Context, source: HfModelSource, model: DepthModel = DepthModel.DEPTH_ANYTHING_V3) {
        val appContext = context.applicationContext
        val installation = installations.getValue(model)
        initialize(appContext, model, installation)
        synchronized(installation.lock) {
            if (installedModelFileOrNull(appContext, model) != null) {
                installation.mutableState.value = DepthModelDownloadState.Ready
                return
            }
            if (installation.operationJob?.isActive == true) {
                return
            }
            HfModelSource.remember(appContext, source)

            installation.mutableState.value = DepthModelDownloadState.Downloading(
                progress = 0f,
                isInstalling = false
            )
            val newJob = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    downloadAndInstall(appContext, source, model, installation)
                    installation.mutableState.value = DepthModelDownloadState.Ready
                } catch (e: Exception) {
                    PLog.w(TAG, "Failed to download or install depth model $model from ${source.host}", e)
                    installation.mutableState.value = DepthModelDownloadState.Failed
                }
            }
            installation.operationJob = newJob
            newJob.invokeOnCompletion {
                synchronized(installation.lock) {
                    if (installation.operationJob === newJob) {
                        installation.operationJob = null
                    }
                }
            }
            newJob.start()
        }
    }

    private fun initialize(context: Context, model: DepthModel, installation: Installation) {
        synchronized(installation.lock) {
            if (installation.initialized) {
                return
            }
            if (model == DepthModel.DEPTH_ANYTHING_V3) removeLegacyModels(context)
            installation.mutableState.value = if (installedModelFileOrNull(context, model) != null) {
                DepthModelDownloadState.Ready
            } else {
                DepthModelDownloadState.Missing
            }
            installation.initialized = true
        }
        if (model == DepthModel.DEPTH_ANYTHING_V3) {
            scope.launch { purgeForeignDepthCaches(context) }
        }
    }

    /**
     * Cleans legacy model directories and files in the original DA3 installation path.
     */
    private fun removeLegacyModels(context: Context) {
        val legacyDirectory = File(context.filesDir, LEGACY_MODEL_DIRECTORY)
        if (legacyDirectory.exists() && !legacyDirectory.deleteRecursively()) {
            PLog.w(TAG, "Cannot remove legacy depth model directory: ${legacyDirectory.absolutePath}")
        }
        val da3 = DepthModel.DEPTH_ANYTHING_V3
        val installed = modelFile(context, da3)
        if (installed.exists() && !hasModelHeader(installed, da3)) {
            PLog.d(TAG, "Removing a depth model that is not the official model")
            installed.deleteIfExistsOrLog()
        }
        modelDirectory(context, da3).listFiles()?.forEach { file ->
            if (file.name != MODEL_FILE_NAME && file.name != MODEL_PART_FILE_NAME) {
                if (!file.deleteRecursively()) PLog.w(TAG, "Cannot remove ${file.absolutePath}")
            }
        }
        for (name in LEGACY_DELEGATE_CACHE_DIRECTORIES) {
            val directory = File(context.noBackupFilesDir, name)
            if (directory.exists() && !directory.deleteRecursively()) {
                PLog.w(TAG, "Cannot remove legacy delegate cache: ${directory.absolutePath}")
            }
        }
    }

    /**
     * Removes obsolete per-photo depth caches once per DA3 revision. Caches read
     * later are still checked against their selected model id.
     */
    private fun purgeForeignDepthCaches(context: Context) {
        val marker = File(context.noBackupFilesDir, DEPTH_CACHE_MARKER_FILE_NAME)
        val modelId = OFFICIAL_MODEL_ID.toString()
        try {
            if (marker.isFile && marker.readText() == modelId) return
            val removed = GalleryManager.removeDepthCaches(context) { file ->
                DepthModel.entries.none { RelativeDepthMapFile.isFromModel(file, it.modelId) }
            }
            marker.writeText(modelId)
            PLog.d(TAG, "Removed $removed depth caches of former depth models")
        } catch (e: Exception) {
            PLog.w(TAG, "Cannot remove depth caches of former depth models", e)
        }
    }

    private fun downloadAndInstall(context: Context, source: HfModelSource, model: DepthModel, installation: Installation) {
        val modelDirectory = modelDirectory(context, model)
        if (!modelDirectory.isDirectory && !modelDirectory.mkdirs()) {
            throw IOException("Cannot create depth model directory: ${modelDirectory.absolutePath}")
        }

        val modelPartFile = File(modelDirectory, MODEL_PART_FILE_NAME)
        modelPartFile.deleteIfExistsOrThrow()

        try {
            val path = when (model) {
                DepthModel.DEPTH_ANYTHING_V3 -> DEPTH_ANYTHING_V3_PATH
                DepthModel.APPLE_DEPTH_PRO_2 -> DEPTH_PRO_2_PATH
            }
            downloadModel(source.url(path), modelPartFile, model, installation)
            installation.mutableState.value = DepthModelDownloadState.Downloading(
                progress = 1f,
                isInstalling = true
            )
            validateModel(modelPartFile, model)
            val destination = modelFile(context, model)
            synchronized(installation.verificationLock) {
                installAtomically(modelPartFile, destination)
                installation.verifiedStamp = destination.length() to destination.lastModified()
                installation.revision++
            }
            PLog.d(TAG, "Depth model $model installed: ${destination.absolutePath}")
        } finally {
            modelPartFile.deleteIfExistsOrLog()
        }
    }

    private fun downloadModel(url: String, target: File, model: DepthModel, installation: Installation) {
        val request = Request.Builder()
            .url(url)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Model download failed with HTTP ${response.code}")
            }
            val body = response.body ?: throw IOException("Model download response has no body")
            val totalBytes = model.sizeBytes
            var downloadedBytes = 0L
            var lastPublishedBytes = 0L

            body.byteStream().use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) {
                            break
                        }
                        downloadedBytes += read
                        if (downloadedBytes > totalBytes) {
                            throw IOException("Model download exceeds the expected size")
                        }
                        output.write(buffer, 0, read)
                        if (downloadedBytes - lastPublishedBytes >= PROGRESS_UPDATE_BYTES) {
                            publishDownloadProgress(installation, downloadedBytes, totalBytes)
                            lastPublishedBytes = downloadedBytes
                        }
                    }
                    output.fd.sync()
                }
            }
            publishDownloadProgress(installation, downloadedBytes, totalBytes)
            if (downloadedBytes != totalBytes) {
                throw IOException(
                    "Incomplete model: downloaded=$downloadedBytes expected=$totalBytes"
                )
            }
        }
    }

    private fun publishDownloadProgress(installation: Installation, downloadedBytes: Long, totalBytes: Long) {
        installation.mutableState.value = DepthModelDownloadState.Downloading(
            progress = (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f),
            isInstalling = false
        )
    }

    private fun validateModel(file: File, model: DepthModel) {
        if (!hasModelHeader(file, model)) {
            throw IOException("Depth model $model has an invalid size or TFLite header")
        }
        if (sha256(file) != model.sha256) {
            throw IOException("Depth model checksum mismatch")
        }
        try {
            Interpreter(file).use { inspectDepthModelContract(it, model) }
        } catch (e: Exception) {
            throw IOException("TFLite model is incompatible with the depth pipeline", e)
        }
    }

    private fun installAtomically(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private fun hasModelHeader(file: File, model: DepthModel): Boolean =
        file.isFile && file.length() == model.sizeBytes && hasTfliteHeader(file)

    private fun hasTfliteHeader(file: File): Boolean {
        val header = ByteArray(TFLITE_HEADER_SIZE)
        return runCatching {
            FileInputStream(file).use { input ->
                input.read(header) == header.size
            } && header.copyOfRange(4, 8).contentEquals(TFLITE_FILE_IDENTIFIER)
        }.getOrDefault(false)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }
    }

    private fun modelDirectory(context: Context, model: DepthModel): File = File(context.filesDir, when (model) {
        DepthModel.DEPTH_ANYTHING_V3 -> MODEL_DIRECTORY
        DepthModel.APPLE_DEPTH_PRO_2 -> DEPTH_PRO_2_DIRECTORY
    })

    private fun modelFile(context: Context, model: DepthModel): File = File(modelDirectory(context, model), MODEL_FILE_NAME)

    private fun File.deleteIfExistsOrThrow() {
        if (exists() && !delete()) {
            throw IOException("Cannot remove stale temporary file: $absolutePath")
        }
    }

    private fun File.deleteIfExistsOrLog() {
        if (exists() && !delete()) {
            PLog.w(TAG, "Cannot remove temporary file: $absolutePath")
        }
    }

    private const val DEFAULT_BUFFER_SIZE = 64 * 1024
    private const val PROGRESS_UPDATE_BYTES = 256 * 1024L
    private const val TFLITE_HEADER_SIZE = 8
    private val TFLITE_FILE_IDENTIFIER =
        "TFL3".toByteArray(StandardCharsets.US_ASCII)
}
