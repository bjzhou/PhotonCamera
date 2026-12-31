package com.hinnka.mycamera.gallery

import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.FileObserver
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.camera.CaptureInfo
import com.hinnka.mycamera.camera.HdrBracketConfig
import com.hinnka.mycamera.camera.MultiFrameConfig
import com.hinnka.mycamera.camera.associatedMetadataCameraId
import com.hinnka.mycamera.data.ContentRepository
import com.hinnka.mycamera.data.CustomImportManager
import com.hinnka.mycamera.data.RawTuningImagingCodec
import com.hinnka.mycamera.gallery.db.GalleryMediaStore
import com.hinnka.mycamera.hdr.GainmapResult
import com.hinnka.mycamera.hdr.GainmapSourceSet
import com.hinnka.mycamera.hdr.HdrGainmapStrength
import com.hinnka.mycamera.hdr.RawHdrSidecarTexture
import com.hinnka.mycamera.hdr.SourceKind
import com.hinnka.mycamera.hdr.UltraHdrWriter
import com.hinnka.mycamera.hdr.UnifiedGainmapProducer
import com.hinnka.mycamera.livephoto.GoogleLivePhotoCreator
import com.hinnka.mycamera.livephoto.MotionPhotoWriter
import com.hinnka.mycamera.livephoto.VivoLivePhotoCreator
import com.hinnka.mycamera.lut.BaselineColorCorrectionTarget
import com.hinnka.mycamera.lut.ChromaDenoiseDefaults
import com.hinnka.mycamera.lut.applyEffectsToVideoFile
import com.hinnka.mycamera.lut.isVideoTransformerExportSupported
import com.hinnka.mycamera.ml.DepthModel
import com.hinnka.mycamera.model.SafeImage
import com.hinnka.mycamera.processor.BokehStyle
import com.hinnka.mycamera.processor.GpuLinearRgbSource
import com.hinnka.mycamera.processor.GpuLinearRgbStorage
import com.hinnka.mycamera.processor.MgcSpatialOutputMode
import com.hinnka.mycamera.processor.MgcMergeMethod
import com.hinnka.mycamera.processor.MultiFrameStacker
import com.hinnka.mycamera.processor.PhotonImagingProfile
import com.hinnka.mycamera.processor.PhotonSensorSizeGroup
import com.hinnka.mycamera.processor.RawBurstCapture
import com.hinnka.mycamera.raw.RawNoiseProfileManager
import com.hinnka.mycamera.processor.RawStackBufferLayout
import com.hinnka.mycamera.processor.RawStackFrame
import com.hinnka.mycamera.processor.YuvHdrStackFrame
import com.hinnka.mycamera.processor.YuvHdrStackFrameRole
import com.hinnka.mycamera.raw.DngEmbeddedProfile
import com.hinnka.mycamera.raw.DngCameraRawProfileXmp
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.raw.ColorSpace as RawColorSpace
import com.hinnka.mycamera.raw.DngProfileGainTableMap
import com.hinnka.mycamera.raw.GpuDemosaicedRawSource
import com.hinnka.mycamera.raw.MgcDenoiseStrengthStore
import com.hinnka.mycamera.raw.MgcSabreGpuDenoiseMode
import com.hinnka.mycamera.raw.RawAdrcReplayCapture
import com.hinnka.mycamera.raw.RawCfaCorrection
import com.hinnka.mycamera.raw.RawDefaultCropOverride
import com.hinnka.mycamera.raw.RawDngProfilePreparation
import com.hinnka.mycamera.raw.RawDngProfilePreparationOptions
import com.hinnka.mycamera.raw.RawDngCaptureProfilePreparer
import com.hinnka.mycamera.raw.RawOutputScaling
import com.hinnka.mycamera.raw.RawDigitalZoomResampling
import com.hinnka.mycamera.raw.RawDemosaicAlgorithm
import com.hinnka.mycamera.raw.RawDemosaicProcessor
import com.hinnka.mycamera.raw.RawMetadata
import com.hinnka.mycamera.raw.RawCaptureCfaMeter
import com.hinnka.mycamera.raw.RawFastMomentsCfaMeter
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import com.hinnka.mycamera.raw.DngNoiseProfile
import com.hinnka.mycamera.raw.RawMgcTuningSnr
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawCaptureProfileCoordinator
import com.hinnka.mycamera.raw.RawGoogleLtmDehazeOptions
import com.hinnka.mycamera.raw.RawSceneExposureMath
import com.hinnka.mycamera.raw.RawPhotonHdrMetadata
import com.hinnka.mycamera.raw.RawProfileToneMapMode
import com.hinnka.mycamera.raw.SpectralFilmTuning
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocumentStorage
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.RawWhiteLevelCorrection
import com.hinnka.mycamera.utils.BitmapUtils
import com.hinnka.mycamera.utils.DngCaptureDiagnostics
import com.hinnka.mycamera.utils.DngBlackLevelPatcher
import com.hinnka.mycamera.utils.DngCfaPatternPatcher
import com.hinnka.mycamera.utils.DngWhiteLevelPatcher
import com.hinnka.mycamera.utils.LargeDirectBuffer
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.utils.RawProcessor
import com.hinnka.mycamera.utils.SuperResolutionDngWriter
import com.hinnka.mycamera.utils.YuvProcessor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.io.copyTo
import kotlin.io.deleteRecursively
import kotlin.io.extension
import kotlin.io.inputStream
import kotlin.io.walkBottomUp
import kotlin.math.roundToInt
import kotlin.system.measureTimeMillis
import kotlin.use

/**
 * 照片管理器
 *
 * 统一管理照片文件、元数据、缩略图等
 */
object GalleryManager {
    private const val TAG = "PhotoManager"
    private val metadataMutex = Mutex()
    private const val THUMBNAIL_MAX_EDGE = 512
    private const val BURST_DIR = "burst"
    private const val PHOTO_FILE = "original.jpg"
    private const val HIGH_QUALITY_PHOTO_FILE = "original.heic"
    private const val BAKED_PREVIEW_FILE = "preview.jpg"
    private const val LEGACY_JXL_FILE = "original.jxl"
    private const val INTERNAL_ORIGINAL_JPEG_QUALITY = 98
    private const val HDR_FILE = "original_hdr.bin"
    private const val VIDEO_FILE = "video.mp4"
    private const val DNG_FILE = "original.dng"
    private const val AI_DENOISE_FILE = "ai_denoise.jpg"
    private const val THUMBNAIL_FILE = "thumbnail.jpg"
    private const val BOKEH_FILE = "bokeh.jpg"
    private const val DEPTH_PRO_BOKEH_FILE = "bokeh-depth-pro-2.jpg"
    private const val PORTRAIT_BOKEH_FILE = "bokeh-portrait.jpg"
    private const val EDIT_BOKEH_FILE = "bokeh-edit.jpg"
    private const val EDIT_DEPTH_PRO_BOKEH_FILE = "bokeh-edit-depth-pro-2.jpg"
    private const val EDIT_PORTRAIT_BOKEH_FILE = "bokeh-edit-portrait.jpg"
    private const val IMPORTED_BOKEH_PREFIX = "bokeh-imported-"
    private const val IMPORTED_EDIT_BOKEH_PREFIX = "bokeh-edit-imported-"
    private const val EXTERNAL_BOKEH_EDIT_CACHE = "external-bokeh-edits"
    private const val DEPTH_CACHE_FILE = "depthmap.phdp"
    private const val DEPTH_PRO_2_CACHE_FILE = "depthmap-depth-pro-2.phdp"
    /** 8-bit depth PNG of versions before the float cache; never read any more. */
    private const val LEGACY_DEPTH_CACHE_FILE = "depthmap.png"
    private const val DETAIL_HDR_FILE = "detail_hdr.jpg"
    private const val RAW_HDR_TILE_RENDER_VERSION = 6
    private const val MULTIPLE_EXPOSURE_DIR = "multiple_exposure_sessions"
    private const val MULTIPLE_EXPOSURE_PREVIEW_FILE = "preview.jpg"
    private const val MULTIPLE_EXPOSURE_MAX_UPGRADE_EDGE = 4096
    private const val MULTIPLE_EXPOSURE_UPGRADE_SKIP_THRESHOLD = 3840
    private const val MULTIPLE_EXPOSURE_WEIGHT_SCALE = 256
    private const val MULTIPLE_EXPOSURE_MIN_OPACITY = 0.1f
    private const val MULTIPLE_EXPOSURE_MAX_OPACITY = 1.0f
    private const val MULTIPLE_EXPOSURE_STRIP_HEIGHT = 128

    private data class MultipleExposureFrameBounds(
        val file: File,
        val width: Int,
        val height: Int,
        val opacity: Float,
    )
    private const val HDR_BRACKET_FRAME_COUNT = 3
    private const val HDR_BRACKET_ZERO_INDEX = 0
    private const val HDR_BRACKET_HIGH_INDEX = 1
    private const val HDR_BRACKET_LOW_INDEX = 2
    private const val HDR_ROLE_MEASURED_PRODUCT_MIN_SPREAD = 1.10f

    private data class YuvHdrFrameSelection(
        val indexedProducts: Map<Int, Float>,
        val zeroIndices: Set<Int>,
        val highIndex: Int,
        val lowIndex: Int,
        val fusionExposureProducts: FloatArray,
    )

    data class VideoRecordInfo(
        val uri: Uri,
        val displayName: String,
        val dateTaken: Long,
        val size: Long,
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val mimeType: String?,
        val frameRate: Int?,
        val bitrate: Long?,
        val rotationDegrees: Int?,
        val hasAudio: Boolean?
    )

    data class PhotoDirectoryRecoveryResult(
        val scannedCount: Int,
        val restoredCount: Int,
        val skippedExistingCount: Int,
        val skippedUnsupportedCount: Int,
        val failedCount: Int
    )

    private data class PhotoExportDestination(
        val savePath: PhotoSavePath,
        val treeUri: String?
    )

    val processingScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    // Bound native RAW inputs to one background writer and one foreground capture.
    private val rawDngWriteSlots = Semaphore(2)
    private val rawDngWriteMutex = Mutex()
    private class DeferredRawDngWrite(
        val start: CompletableDeferred<Unit>,
        val job: Job,
        val persistsInternalDng: Boolean,
    )
    private val deferredRawDngWrites = ConcurrentHashMap<String, DeferredRawDngWrite>()
    private class PendingInternalBitmap(val bitmap: Bitmap) {
        val lock = Any()
        var recycled = false
    }
    private val pendingInternalBitmaps = ConcurrentHashMap<String, PendingInternalBitmap>()
    private val gainmapProducer = UnifiedGainmapProducer()

    @Volatile
    var hdrSdrRatio: Float = 0f
    private val detailHdrBuildJobs = ConcurrentHashMap<String, Job>()
    private val detailHdrBuildGenerations = ConcurrentHashMap<String, AtomicLong>()
    private val detailHdrPublishLock = Any()
    private val _detailHdrReadyEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val detailHdrReadyEvents: SharedFlow<String> = _detailHdrReadyEvents.asSharedFlow()

    private suspend fun resolveRawLensShadingCorrectionEnabled(
        context: Context,
        metadata: MediaMetadata?
    ): Boolean {
        return metadata?.rawLensShadingCorrectionEnabled
            ?: if (metadata?.isImported == true) {
                // Imported DNG files default to consuming their embedded residual/complete map,
                // while an explicit photo-level edit is still honored above.
                true
            } else {
                ContentRepository.getInstance(context).userPreferencesRepository
                    .latest().rawLensShadingCorrectionEnabled
            }
    }

    private suspend fun resolveRawNoiseProfileId(
        context: Context,
        metadata: MediaMetadata?,
    ): String {
        val preferences = ContentRepository.getInstance(context)
            .userPreferencesRepository
            .userPreferences
            .firstOrNull()
        return preferences?.rawNoiseProfileIdForLens(metadata?.cameraId)
            ?: RawNoiseProfileManager.DEFAULT_PROFILE_ID
    }

    private fun resolveNoiseReduction(metadata: MediaMetadata, fallback: Float): Float {
        return metadata.noiseReduction ?: (if (metadata.isImported) 0f else fallback)
    }

    private fun resolveChromaNoiseReduction(metadata: MediaMetadata, fallback: Float): Float {
        return metadata.chromaNoiseReduction ?: (if (metadata.isImported) 0f else fallback)
    }

    suspend fun saveMgcRawDngPhoto(
        context: Context,
        sourceDngFile: File,
        sourcePackage: String? = null,
        source: String? = null,
        sourceUri: Uri? = null,
        dateTaken: Long? = null,
        rotation: Int = 0,
        shouldAutoSave: Boolean = true,
        photoQuality: Int = 95,
    ): String? = withContext(Dispatchers.IO) {
        if (!sourceDngFile.exists() || sourceDngFile.length() <= 0L) {
            PLog.w(TAG, "saveMgcRawDngPhoto skipped empty source=${sourceDngFile.absolutePath}")
            return@withContext null
        }

        val repository = ContentRepository.getInstance(context)
        if (repository.getAvailableLuts().isEmpty()) {
            repository.initialize()
        }
        val preferences = repository.userPreferencesRepository.userPreferences.firstOrNull()
        val photoId = UUID.randomUUID().toString()
        val photoDir = try {
            GalleryPhotoDirectories.create(context, photoId)
        } catch (e: IOException) {
            PLog.e(TAG, "Failed to create MGC RAW photo directory", e)
            return@withContext null
        }
        val dngFile = File(photoDir, DNG_FILE)
        val tempDngFile = File(photoDir, "temp_mgc.dng")
        val rawSharpening = preferences?.rawMaxSharpening
            ?: RawSharpeningDefaults.DEFAULT_STRENGTH
        val rawNoiseReduction = preferences?.rawMaxNoiseReduction
            ?: RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH
        val rawChromaNoiseReduction = preferences?.rawMaxChromaNoiseReduction
            ?: RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH

        try {
            sourceDngFile.copyTo(tempDngFile, overwrite = true)
            if (dngFile.exists() && !dngFile.delete()) {
                PLog.w(TAG, "Unable to replace existing MGC DNG for $photoId")
            }
            if (!tempDngFile.renameTo(dngFile)) {
                tempDngFile.copyTo(dngFile, overwrite = true)
                tempDngFile.delete()
            }

            val baseMetadata = MediaMetadata.fromUri(context, Uri.fromFile(dngFile))
            val lutId = preferences?.lutId
                ?: repository.getAvailableLuts().firstOrNull { it.isDefault }?.id
            val baselineLutId = preferences?.rawBaselineLutId
            val rawToneMappingParameters =
                (preferences?.rawToneMappingParameters ?: RawToneMappingParameters.DEFAULT)
                    .withPhotonHdr(true)
            val spectralFilmStock = preferences?.rawSpectralFilmStock ?: "kodak_portra_400"
            val spectralFilmTuning = (
                preferences?.rawSpectralFilmTuningsByStock?.get(spectralFilmStock)
                    ?: SpectralFilmTuning.DEFAULT
                ).normalized()
            val rawRenderingEngine = preferences?.rawRenderingEngine ?: RawRenderingEngine.Standard
            val fotufilmDocument = FotufilmDocumentStorage.decode(preferences?.rawFotufilmDocument, "preferences")
                ?: if (rawRenderingEngine == RawRenderingEngine.Fotufilm) FotufilmDocumentStorage.defaultDocument() else null
            val resolvedDateTaken = dateTaken
                ?: baseMetadata.dateTaken
                ?: System.currentTimeMillis()
            val resolvedRotation = rotation.takeIf { it != 0 } ?: baseMetadata.rotation
            val customProperties = baseMetadata.customProperties.toMutableMap().apply {
                put("captureSource", "MGC")
                sourcePackage?.takeIf { it.isNotBlank() }?.let { put("mgcSourcePackage", it) }
                source?.takeIf { it.isNotBlank() }?.let { put("mgcSource", it) }
            }
            val metadata = baseMetadata.copy(
                lutId = lutId,
                colorRecipeParams = lutId?.let { repository.lutManager.loadColorRecipeParams(it) },
                baselineTarget = baselineLutId?.let { BaselineColorCorrectionTarget.RAW },
                baselineLutId = baselineLutId,
                baselineColorRecipeParams = baselineLutId?.let {
                    repository.lutManager.loadColorRecipeParams(it, BaselineColorCorrectionTarget.RAW)
                },
                sharpening = rawSharpening,
                noiseReduction = rawNoiseReduction,
                chromaNoiseReduction = rawChromaNoiseReduction,
                rawDcpId = preferences?.rawDcpId,
                rawCalibrationDcpId = preferences?.rawCalibrationDcpIdForLens(null),
                rawExposureCompensation = preferences?.rawExposureCompensation ?: 0f,
                rawAutoExposure = false,
                rawHighlightsAdjustment = preferences?.rawHighlightsAdjustment ?: 0f,
                rawShadowsAdjustment = preferences?.rawShadowsAdjustment ?: 0f,
                rawBlackPointCorrection = preferences?.rawBlackPointCorrection ?: 0f,
                rawWhitePointCorrection = preferences?.rawWhitePointCorrection ?: 0f,
                rawLensShadingCorrectionEnabled = repository.userPreferencesRepository.latest().rawLensShadingCorrectionEnabled,
                rawBlackLevelMode = RawCfaCorrection.MODE_DEFAULT,
                rawCustomBlackLevel = 0f,
                rawWhiteLevelMode = RawWhiteLevelCorrection.MODE_DEFAULT,
                rawCfaCorrectionMode = RawCfaCorrection.MODE_DEFAULT,
                rawRenderingEngine = rawRenderingEngine,
                rawToneMappingParameters = rawToneMappingParameters,
                dateTaken = resolvedDateTaken,
                rotation = resolvedRotation,
                sourceUri = sourceUri?.toString(),
                mimeType = "image/x-adobe-dng",
                isImported = false,
                software = baseMetadata.software ?: "MGC/libgcam",
                customProperties = customProperties,
                manualHdrEffectEnabled = preferences?.ultraHdrGainMapEnabled ?: false,
                spectralFilmStock = spectralFilmStock,
                spectralFilmPrint = preferences?.rawSpectralFilmPrint ?: "kodak_portra_endura",
                spectralFilmParameters = spectralFilmTuning.encodeParameters(),
                fotufilmDocument = FotufilmDocumentStorage.encode(fotufilmDocument),
            )

            saveMetadata(context, photoId, metadata)
            renderRawDngPhotoOutputs(
                context = context,
                photoId = photoId,
                dngFile = dngFile,
                aspectRatio = metadata.ratio ?: AspectRatio.RATIO_4_3,
                metadata = metadata,
                rotation = metadata.rotation,
                exposureBias = metadata.exposureBias,
                photoProcessor = repository.photoProcessor,
                sharpeningValue = rawSharpening,
                noiseReductionValue = rawNoiseReduction,
                chromaNoiseReductionValue = rawChromaNoiseReduction,
                photoQuality = photoQuality,
                shouldAutoSave = shouldAutoSave
            )

            if (!getPhotoFile(context, photoId).exists()) {
                PLog.e(TAG, "MGC RAW render did not produce JPEG for $photoId")
                GalleryMediaStore.deleteMedia(context, photoId)
                photoDir.deleteRecursively()
                return@withContext null
            }

            notifyPhotoLibraryChanged()
            PLog.d(TAG, "MGC RAW DNG rendered into Photon gallery photoId=$photoId")
            photoId
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to save MGC RAW DNG", e)
            GalleryMediaStore.deleteMedia(context, photoId)
            photoDir.deleteRecursively()
            null
        } finally {
            tempDngFile.delete()
        }
    }

    data class PhotoMetadataUpdate(
        val photoId: String,
        val metadata: MediaMetadata
    )

    private val _photoMetadataUpdatedEvents =
        MutableSharedFlow<PhotoMetadataUpdate>(extraBufferCapacity = 16)
    val photoMetadataUpdatedEvents: SharedFlow<PhotoMetadataUpdate> =
        _photoMetadataUpdatedEvents.asSharedFlow()

    private val _photoLibraryChangedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val photoLibraryChangedEvents: SharedFlow<Unit> = _photoLibraryChangedEvents.asSharedFlow()
    private val _systemGalleryExportedEvents = MutableSharedFlow<Uri>(extraBufferCapacity = 16)
    val systemGalleryExportedEvents: SharedFlow<Uri> = _systemGalleryExportedEvents.asSharedFlow()
    private val exportedSystemPhotoIds = ConcurrentHashMap<String, String>()
    private val _photoThumbnailUpdatedEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val photoThumbnailUpdatedEvents: SharedFlow<String> = _photoThumbnailUpdatedEvents.asSharedFlow()
    private val _preparedPhotoThumbnailEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val preparedPhotoThumbnailEvents: SharedFlow<String> = _preparedPhotoThumbnailEvents.asSharedFlow()
    private val _processingPhotos = MutableStateFlow<Map<String, ProcessingPhoto>>(emptyMap())
    val processingPhotos = _processingPhotos.asStateFlow()

    fun registerProcessingPhoto(context: Context, photoId: String, metadata: MediaMetadata, thumbnail: Bitmap?) {
        val photoDir = getPhotoDir(context, photoId)
        val photo = MediaData(
            id = photoId,
            uri = Uri.fromFile(File(photoDir, PHOTO_FILE)),
            thumbnailUri = Uri.fromFile(File(photoDir, THUMBNAIL_FILE)),
            displayName = photoId,
            dateAdded = requireNotNull(metadata.dateTaken),
            size = 0L,
            width = metadata.width,
            height = metadata.height,
            metadata = metadata,
        )
        _processingPhotos.update { it + (photoId to ProcessingPhoto(photo, thumbnail)) }
        PLog.d(TAG, "Registered processing photo: $photoId")
    }

    fun updateProcessingThumbnail(photoId: String, thumbnail: Bitmap?) {
        _processingPhotos.update { current ->
            val pending = current[photoId] ?: return@update current
            current + (photoId to pending.copy(thumbnail = thumbnail))
        }
    }

    private fun markProcessingPhotoDisplayReady(
        photoId: String,
        imageFile: File,
        metadata: MediaMetadata,
        isRawSource: Boolean = false,
        rawHdrSidecar: RawHdrSidecarTexture? = null,
        rawHdrOriginalGeneration: String? = null,
    ) {
        val liveHdrAvailable = rawHdrSidecar != null && rawHdrOriginalGeneration != null && metadata.manualHdrEffectEnabled
        // Keep the entry until capture cleanup finishes so edits/deletion cannot race writers.
        _processingPhotos.update { current ->
            val pending = current[photoId] ?: return@update current
            current + (photoId to pending.copy(
                photo = pending.photo.copy(
                    uri = Uri.fromFile(imageFile),
                    size = imageFile.length(),
                    width = metadata.width,
                    height = metadata.height,
                    metadata = metadata,
                ),
                isDisplayReady = true,
                isRawSource = isRawSource,
                rawHdrSidecar = rawHdrSidecar.takeIf { liveHdrAvailable },
                rawHdrOriginalGeneration = rawHdrOriginalGeneration.takeIf { liveHdrAvailable },
            ))
        }
        PLog.d(TAG, "Capture photo ready for display: $photoId, raw=$isRawSource, liveHdr=$liveHdrAvailable")
    }

    private suspend fun releaseProcessingRawHdrSidecar(photoId: String, texture: RawHdrSidecarTexture?) {
        if (texture == null) return
        _processingPhotos.update { current ->
            val pending = current[photoId] ?: return@update current
            if (pending.rawHdrSidecar !== texture) return@update current
            current + (photoId to pending.copy(rawHdrSidecar = null, rawHdrOriginalGeneration = null))
        }
        texture.release()
    }

    private fun loadPendingInternalBitmapCopy(photoId: String, maxEdge: Int?): Bitmap? {
        val entry = pendingInternalBitmaps[photoId] ?: return null
        synchronized(entry.lock) {
            if (entry.recycled || entry.bitmap.isRecycled) return null
            return if (maxEdge != null && maxEdge > 0) {
                createScaledThumbnail(entry.bitmap, maxEdge)
            } else {
                entry.bitmap.copy(entry.bitmap.config ?: Bitmap.Config.ARGB_8888, false)
            }
        }
    }

    private fun releasePendingInternalBitmap(photoId: String, entry: PendingInternalBitmap?) {
        if (entry == null) return
        pendingInternalBitmaps.remove(photoId, entry)
        synchronized(entry.lock) {
            if (!entry.recycled) {
                entry.recycled = true
                if (!entry.bitmap.isRecycled) entry.bitmap.recycle()
            }
        }
    }

    private suspend fun updateThumbnailFromProcessedBitmap(
        context: Context,
        photoId: String,
        processedBitmap: Bitmap,
    ) {
        try {
            val scaled = createScaledThumbnail(processedBitmap, THUMBNAIL_MAX_EDGE)
            try {
                val thumbnailFile = getThumbnailFile(context, photoId)
                generateThumbnail(scaled, thumbnailFile)
                notifyPhotoThumbnailUpdated(photoId)
                PLog.d(TAG, "Thumbnail updated from exported bitmap for photo: $photoId")
            } finally {
                if (scaled !== processedBitmap && !scaled.isRecycled) {
                    scaled.recycle()
                }
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to update thumbnail from exported bitmap for photo: $photoId", e)
        }
    }

    suspend fun finishProcessingPhoto(
        context: Context,
        photoId: String,
        saved: Boolean,
        retainInternalPhoto: Boolean = true,
    ) {
        val hadProcessingPhoto = photoId in _processingPhotos.value
        withContext(Dispatchers.IO) {
            if (!retainInternalPhoto) {
                if (!isDeferredCaptureWorkPending(photoId)) {
                    GalleryMediaStore.deleteMedia(context, photoId)
                    getPhotoDir(context, photoId).deleteRecursively()
                }
            } else if (hadProcessingPhoto && !saved && getDisplayImageFile(context, photoId) == null &&
                !isDeferredCaptureWorkPending(photoId) && getDngFile(context, photoId).length() == 0L
            ) {
                // Remove only an unsuccessful capture's empty draft; never discard saved image/RAW data.
                GalleryMediaStore.deleteMedia(context, photoId)
                getPhotoDir(context, photoId).deleteRecursively()
            }
        }
        if (hadProcessingPhoto) {
            _processingPhotos.update { it - photoId }
            PLog.d(TAG, "Finished processing photo: $photoId, saved=$saved")
            if (retainInternalPhoto) {
                notifyPhotoLibraryChanged()
            }
        }
        deferredRawDngWrites[photoId]?.start?.complete(Unit)
    }

    internal fun isDeferredCaptureWorkPending(photoId: String): Boolean = deferredRawDngWrites.containsKey(photoId)

    internal fun isDeferredRawDngPending(photoId: String): Boolean =
        deferredRawDngWrites[photoId]?.persistsInternalDng == true

    internal fun hasPublishedOrPendingInternalPhoto(context: Context, photoId: String): Boolean =
        getDisplayImageFile(context, photoId) != null || pendingInternalBitmaps.containsKey(photoId)

    internal suspend fun awaitDeferredRawDng(photoId: String) {
        deferredRawDngWrites[photoId]?.job?.join()
    }

    private fun queueCaptureDngWork(
        context: Context,
        photoId: String,
        dngFile: File,
        metadata: MediaMetadata,
        shouldExport: Boolean,
        diagnostics: CoroutineContext,
        writeInternalPhoto: (suspend () -> Boolean)? = null,
        releaseInternalPhoto: (suspend () -> Unit)? = null,
        write: (suspend () -> Boolean)?,
        releaseInput: suspend () -> Unit,
        ownsWriteSlot: Boolean = write != null,
        persistsInternalDng: Boolean = true,
        deleteDngAfterWork: Boolean = false,
        cleanupPhotoDirAfterWork: Boolean = false,
        archive: (suspend () -> Unit)?,
    ) {
        val appContext = context.applicationContext
        val start = CompletableDeferred<Unit>()
        val job = processingScope.launch(Dispatchers.IO + diagnostics, start = CoroutineStart.UNDISPATCHED) {
            var internalReleased = false
            suspend fun releaseInternalOnce() {
                if (internalReleased) return
                internalReleased = true
                releaseInternalPhoto?.invoke()
            }
            try {
                val written = try {
                    start.await()
                    if (writeInternalPhoto != null) {
                        val internalStartNs = System.nanoTime()
                        try {
                            val internalSaved = writeInternalPhoto()
                            PLog.i(
                                TAG,
                                "Deferred internal JPEG timing photo=$photoId " +
                                    "total=${(System.nanoTime() - internalStartNs) / 1_000_000}ms success=$internalSaved",
                            )
                            if (internalSaved) {
                                notifyPhotoLibraryChanged()
                            } else {
                                PLog.e(TAG, "Deferred internal JPEG write failed for photo $photoId")
                            }
                        } finally {
                            withContext(NonCancellable) { releaseInternalOnce() }
                        }
                    }
                    if (write == null) {
                        dngFile.isFile
                    } else {
                        rawDngWriteMutex.withLock {
                            val startNs = System.nanoTime()
                            PLog.i(TAG, "RAW output schedule stage=DNG_MATERIALIZATION_START photo=$photoId")
                            write().also { saved ->
                                PLog.i(
                                    TAG,
                                    "Deferred RAW DNG timing photo=$photoId " +
                                        "total=${(System.nanoTime() - startNs) / 1_000_000}ms success=$saved",
                                )
                            }
                        }
                    }
                } finally {
                    try {
                        withContext(NonCancellable) {
                            releaseInternalOnce()
                            if (write != null) releaseInput()
                        }
                    } finally {
                        if (ownsWriteSlot) {
                            rawDngWriteSlots.release()
                        }
                    }
                }
                if (written) {
                    if (persistsInternalDng && write != null) {
                        val current = loadMetadata(appContext, photoId)
                        val usesBakedExportPreview = getExistingBakedPreviewFile(appContext, photoId) != null
                        if (!usesBakedExportPreview &&
                            current?.manualHdrEffectEnabled == true && supportsRawHdrSidecar(current) &&
                            !hasRawHdrSidecar(appContext, photoId, current)
                        ) {
                            queueDetailHdrCacheBuild(appContext, photoId)
                        } else {
                            _detailHdrReadyEvents.tryEmit(photoId)
                        }
                        notifyPhotoLibraryChanged()
                    }
                    if (shouldExport && !exportDng(appContext, photoId, dngFile, metadata)) {
                        PLog.e(TAG, "RAW DNG auto-export failed for photo $photoId")
                    }
                } else if (write != null) {
                    PLog.e(TAG, "Deferred RAW DNG write failed for photo $photoId")
                }
                if (written || !persistsInternalDng) {
                    archive?.invoke()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                PLog.e(TAG, "Deferred RAW DNG allocation failed for photo $photoId", e)
            } catch (e: Exception) {
                PLog.e(TAG, "Deferred RAW DNG task failed for photo $photoId", e)
            } finally {
                if (deleteDngAfterWork) {
                    dngFile.delete()
                }
                if (cleanupPhotoDirAfterWork) {
                    GalleryMediaStore.deleteMedia(appContext, photoId)
                    getPhotoDir(appContext, photoId).deleteRecursively()
                }
            }
        }
        val pending = DeferredRawDngWrite(start, job, persistsInternalDng)
        deferredRawDngWrites[photoId] = pending
        job.invokeOnCompletion {
            deferredRawDngWrites.remove(photoId, pending)
            if (persistsInternalDng && write != null && !dngFile.isFile) {
                notifyPhotoLibraryChanged()
                _detailHdrReadyEvents.tryEmit(photoId)
            }
        }
        if (photoId !in _processingPhotos.value) start.complete(Unit)
    }
    private val hdrWorkLock = Any()
    private val hdrWorkCounts = ConcurrentHashMap<String, Int>()
    private val hdrReadyWhenIdle = mutableSetOf<String>()

    private fun notifyPhotoMetadataUpdated(photoId: String, metadata: MediaMetadata) {
        _photoMetadataUpdatedEvents.tryEmit(PhotoMetadataUpdate(photoId, metadata))
    }

    fun notifyPhotoLibraryChanged() {
        _photoLibraryChangedEvents.tryEmit(Unit)
    }

    fun notifySystemGalleryExported(uri: Uri) {
        _systemGalleryExportedEvents.tryEmit(uri)
    }

    fun consumeExportedSystemPhotoId(photoId: String): String? =
        exportedSystemPhotoIds.remove(photoId)

    fun canWriteUriDirectly(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { true } ?: false
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun createWriteRequest(context: Context, uri: Uri): android.app.PendingIntent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            MediaStore.createWriteRequest(context.contentResolver, listOf(uri))
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to create write request for $uri", e)
            null
        }
    }

    internal fun overwriteUriFromFile(context: Context, targetUri: Uri, sourceFile: File): Boolean {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) return false
        return try {
            val pfd = context.contentResolver.openFileDescriptor(targetUri, "wt")
                ?: context.contentResolver.openFileDescriptor(targetUri, "w")
                ?: return false
            pfd.use { descriptor ->
                FileOutputStream(descriptor.fileDescriptor).use { out ->
                    out.channel.truncate(0L)
                    java.io.FileInputStream(sourceFile).use { input ->
                        input.copyTo(out)
                    }
                    out.flush()
                    runCatching { descriptor.fileDescriptor.sync() }
                }
            }
            context.contentResolver.notifyChange(targetUri, null)
            true
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to overwrite target uri: $targetUri", e)
            false
        }
    }

    private fun notifyPhotoThumbnailUpdated(photoId: String) {
        _photoThumbnailUpdatedEvents.tryEmit(photoId)
    }

    private fun notifyPreparedPhotoThumbnail(photoId: String) {
        _preparedPhotoThumbnailEvents.tryEmit(photoId)
    }

    /** A photo's AI color match LUT (.plut), see [com.hinnka.mycamera.lut.PhotoColorMatch]. */
    fun getAiColorMatchFile(context: Context, photoId: String, version: Long): File =
        File(getPhotoDir(context, photoId), "$AI_COLOR_MATCH_FILE_PREFIX$version.plut")

    /**
     * Id of the [com.hinnka.mycamera.lut.ColorMatchReferenceStore] record a photo's AI color match
     * was made from, stored next to its LUT.
     */
    fun getAiColorMatchReferenceFile(context: Context, photoId: String, version: Long): File =
        File(getPhotoDir(context, photoId), "$AI_COLOR_MATCH_FILE_PREFIX$version.ref")

    /** Deletes the photo's AI color match LUTs (and their reference records) except [keepVersions]. */
    fun deleteAiColorMatchFiles(context: Context, photoId: String, keepVersions: Set<Long>) {
        getPhotoDir(context, photoId).listFiles()?.forEach { file ->
            if (!file.name.startsWith(AI_COLOR_MATCH_FILE_PREFIX)) return@forEach
            val version = file.name.removePrefix(AI_COLOR_MATCH_FILE_PREFIX)
                .substringBeforeLast('.')
                .toLongOrNull()
            if (version != null && version !in keepVersions) {
                if (!file.delete()) PLog.w(TAG, "Cannot delete AI color match file: ${file.absolutePath}")
            }
        }
    }

    private const val AI_COLOR_MATCH_FILE_PREFIX = "ai_color_match_"

    private fun getPhotoDir(context: Context, photoId: String): File =
        GalleryPhotoDirectories.resolve(context, photoId)

    private fun getMultipleExposureBaseDir(context: Context): File {
        return File(context.cacheDir, MULTIPLE_EXPOSURE_DIR)
    }

    private fun getMultipleExposureSessionDir(context: Context, sessionId: String, create: Boolean = false): File {
        val dir = File(getMultipleExposureBaseDir(context), sessionId)
        if (create && !dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private fun getMultipleExposurePreviewFile(context: Context, sessionId: String): File {
        return File(getMultipleExposureSessionDir(context, sessionId, true), MULTIPLE_EXPOSURE_PREVIEW_FILE)
    }

    fun getPhotoFile(context: Context, photoId: String): File {
        return File(getPhotoDir(context, photoId), PHOTO_FILE)
    }

    /**
     * Suspends until a prepared Photon photo publishes a non-empty internal display file.
     *
     * Capture creates an empty [PHOTO_FILE] so the pending item can enter the gallery, then
     * atomically moves the completed JPEG/HEIC into the same directory. Watching the directory
     * is required because watching the empty file itself would remain attached to the replaced
     * inode.
     */
    suspend fun awaitInternalPhotoReady(context: Context, photoId: String): Boolean {
        val photoDir = getPhotoDir(context, photoId)
        if (!photoDir.isDirectory) return false
        if (getDisplayImageFile(context, photoId) != null) return true

        return suspendCancellableCoroutine { continuation ->
            val completed = AtomicBoolean(false)
            lateinit var observer: FileObserver

            fun complete(result: Boolean) {
                if (!completed.compareAndSet(false, true)) return
                observer.stopWatching()
                continuation.resume(result)
            }

            fun completeIfReady() {
                if (getDisplayImageFile(context, photoId) != null) {
                    PLog.d(TAG, "Observed internal photo ready: $photoId")
                    complete(true)
                }
            }

            observer = object : FileObserver(
                photoDir,
                FileObserver.CREATE or
                    FileObserver.CLOSE_WRITE or
                    FileObserver.MOVED_TO or
                    FileObserver.DELETE_SELF
            ) {
                override fun onEvent(event: Int, path: String?) {
                    val eventType = event and FileObserver.ALL_EVENTS
                    if (eventType == FileObserver.DELETE_SELF) {
                        complete(false)
                        return
                    }
                    if (path != PHOTO_FILE && path != HIGH_QUALITY_PHOTO_FILE && path != BAKED_PREVIEW_FILE) return
                    if (
                        eventType == FileObserver.CREATE ||
                        eventType == FileObserver.CLOSE_WRITE ||
                        eventType == FileObserver.MOVED_TO
                    ) {
                        completeIfReady()
                    }
                }
            }

            // Start before registering cancellation/checking readiness so neither publication nor
            // an already-cancelled continuation can leave an unowned observer running.
            observer.startWatching()
            continuation.invokeOnCancellation {
                if (completed.compareAndSet(false, true)) {
                    observer.stopWatching()
                }
            }
            completeIfReady()
        }
    }

    fun getHighQualityPhotoFile(context: Context, photoId: String): File {
        return File(getPhotoDir(context, photoId), HIGH_QUALITY_PHOTO_FILE)
    }

    fun hasHighQualityPhoto(context: Context, photoId: String): Boolean {
        val file = getHighQualityPhotoFile(context, photoId)
        return file.exists() && file.length() > 0L
    }

    fun getOriginalImageFile(context: Context, photoId: String): File? {
        val highQualityFile = getHighQualityPhotoFile(context, photoId)
        if (highQualityFile.exists() && highQualityFile.length() > 0L) return highQualityFile
        val photoFile = getPhotoFile(context, photoId)
        if (photoFile.exists() && photoFile.length() > 0L) return photoFile
        return null
    }

    fun getBakedPreviewFile(context: Context, photoId: String): File {
        return File(getPhotoDir(context, photoId), BAKED_PREVIEW_FILE)
    }

    fun getExistingBakedPreviewFile(context: Context, photoId: String): File? {
        val file = getBakedPreviewFile(context, photoId)
        return file.takeIf { it.exists() && it.length() > 0L }
    }

    fun getDisplayImageFile(context: Context, photoId: String): File? {
        return getOriginalImageFile(context, photoId) ?: getExistingBakedPreviewFile(context, photoId)
    }

    fun deleteBakedPreviewFile(context: Context, photoId: String) {
        val file = getBakedPreviewFile(context, photoId)
        if (file.exists()) {
            file.delete()
        }
    }

    private fun publishBakedPreviewFromFile(context: Context, photoId: String, sourceFile: File): Boolean {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) return false
        val photoDir = getPhotoDir(context, photoId)
        if (!photoDir.exists() && !photoDir.mkdirs()) return false
        val targetFile = File(photoDir, BAKED_PREVIEW_FILE)
        val tempFile = File(photoDir, "temp_preview_${System.nanoTime()}.jpg")
        return try {
            sourceFile.inputStream().use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            }
            if (!tempFile.exists() || tempFile.length() <= 0L) {
                tempFile.delete()
                return false
            }
            val published = tempFile.renameTo(targetFile) || (
                (!targetFile.exists() || targetFile.delete()) && tempFile.renameTo(targetFile)
            )
            if (!published) {
                tempFile.delete()
            } else {
                PLog.i(TAG, "Published baked preview from export for photo=$photoId bytes=${targetFile.length()}")
            }
            published
        } catch (e: Exception) {
            tempFile.delete()
            PLog.w(TAG, "Failed to publish baked preview from file for photo=$photoId", e)
            false
        }
    }

    private fun publishBakedPreviewFromUri(context: Context, photoId: String, sourceUri: Uri): Boolean {
        val photoDir = getPhotoDir(context, photoId)
        if (!photoDir.exists() && !photoDir.mkdirs()) return false
        val targetFile = File(photoDir, BAKED_PREVIEW_FILE)
        val tempFile = File(photoDir, "temp_preview_${System.nanoTime()}.jpg")
        return try {
            val copied = context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: 0L
            if (copied <= 0L || !tempFile.exists() || tempFile.length() <= 0L) {
                tempFile.delete()
                return false
            }
            val published = tempFile.renameTo(targetFile) || (
                (!targetFile.exists() || targetFile.delete()) && tempFile.renameTo(targetFile)
            )
            if (!published) {
                tempFile.delete()
            } else {
                PLog.i(TAG, "Published baked preview from exported URI for photo=$photoId bytes=${targetFile.length()}")
            }
            published
        } catch (e: Exception) {
            tempFile.delete()
            PLog.w(TAG, "Failed to publish baked preview from URI for photo=$photoId", e)
            false
        }
    }

    private suspend fun resolveInlineRawLutStack(
        context: Context,
        photoProcessor: PhotoProcessor,
        metadata: MediaMetadata,
        shouldAutoSave: Boolean,
    ): Pair<com.hinnka.mycamera.lut.LutRenderLayer?, com.hinnka.mycamera.lut.LutRenderLayer?>? {
        if (!shouldAutoSave) return null
        if (metadata.manualHdrEffectEnabled) return null
        if ((metadata.computationalAperture ?: 0f) > 0f) return null
        if (metadata.isMirrored || metadata.hasAiDenoisedBase) return null
        val preferHeic = ContentRepository.getInstance(context)
            .userPreferencesRepository
            .userPreferences
            .firstOrNull()
            ?.useHeicExport == true
        if (preferHeic) return null
        val colorCorrection = photoProcessor.resolveColorCorrection(metadata)
        val hasBaseline = colorCorrection.baselineLayer?.let {
            it.lutConfig != null || (it.colorRecipeParams != null && !it.colorRecipeParams.copy(remarks = "").isDefault())
        } == true
        val hasCreative = colorCorrection.creativeLayer?.let {
            it.lutConfig != null || (it.colorRecipeParams != null && !it.colorRecipeParams.copy(remarks = "").isDefault())
        } == true
        if (!hasBaseline && !hasCreative) return null
        return colorCorrection.baselineLayer to colorCorrection.creativeLayer
    }

    private fun publishBakedPreviewFromBitmap(
        context: Context,
        photoId: String,
        bitmap: Bitmap,
        quality: Int,
    ): Boolean {
        if (bitmap.isRecycled) return false
        val photoDir = getPhotoDir(context, photoId)
        if (!photoDir.exists() && !photoDir.mkdirs()) return false
        val targetFile = File(photoDir, BAKED_PREVIEW_FILE)
        val tempFile = File(photoDir, "temp_preview_${System.nanoTime()}.jpg")
        return try {
            val written = FileOutputStream(tempFile).use { outputStream ->
                writeFinalJpeg(bitmap, outputStream, quality)
            }
            if (!written || !tempFile.exists() || tempFile.length() <= 0L) {
                tempFile.delete()
                return false
            }
            val published = tempFile.renameTo(targetFile) || (
                (!targetFile.exists() || targetFile.delete()) && tempFile.renameTo(targetFile)
            )
            if (!published) tempFile.delete()
            published
        } catch (e: Exception) {
            tempFile.delete()
            PLog.w(TAG, "Failed to publish baked preview from bitmap for photo=$photoId", e)
            false
        }
    }

    suspend fun ensureOriginalImageForEdit(context: Context, photoId: String): Boolean {
        if (getOriginalImageFile(context, photoId) != null) return true
        if (isDeferredCaptureWorkPending(photoId)) {
            awaitDeferredRawDng(photoId)
        }
        if (getOriginalImageFile(context, photoId) != null) return true
        val dngFile = getDngFile(context, photoId)
        if (!dngFile.isFile) return false
        val startNs = System.nanoTime()
        val decoded = refreshRawPreview(
            context = context,
            photoId = photoId,
            updateThumbnail = false,
            deleteBakedPreview = false,
        )
        decoded?.let {
            if (!it.isRecycled) it.recycle()
        }
        val ready = getOriginalImageFile(context, photoId) != null
        PLog.i(
            TAG,
            "Decoded DNG to internal original on demand photo=$photoId " +
                "ready=$ready took=${(System.nanoTime() - startNs) / 1_000_000}ms",
        )
        return ready
    }

    fun getHdrFile(context: Context, photoId: String): File {
        return File(getPhotoDir(context, photoId), HDR_FILE)
    }

    fun getDngFile(context: Context, photoId: String): File {
        return File(getPhotoDir(context, photoId), DNG_FILE)
    }

    /** 非 RAW 照片降噪基底条目所在目录（PhotoProcessor.updatePhotonDenoiseBase 管理条目）。 */
    fun getPhotonDenoiseDir(context: Context, photoId: String): File {
        return getPhotoDir(context, photoId)
    }

    fun getAiDenoiseFile(context: Context, photoId: String): File {
        return File(getPhotoDir(context, photoId), AI_DENOISE_FILE)
    }

    fun getFloatDepthFile(
        context: Context,
        photoId: String,
        model: DepthModel.Estimator = DepthModel.DEPTH_ANYTHING_V3,
    ): File = File(
        getPhotoDir(context, photoId),
        when (model) {
            DepthModel.DEPTH_ANYTHING_V3 -> DEPTH_CACHE_FILE
            DepthModel.APPLE_DEPTH_PRO_2 -> DEPTH_PRO_2_CACHE_FILE
            is DepthModel.Imported -> "depthmap-imported-${model.cacheKey}.phdp"
        },
    )

    /**
     * Removes every photo's former 8-bit depth cache and stale float caches at the original
     * DA3 path. Returns the number of removed files.
     */
    fun removeDepthCaches(context: Context, isStale: (File) -> Boolean): Int {
        var removed = 0
        GalleryPhotoDirectories.list(context).forEach { photoDir ->
            val legacy = File(photoDir, LEGACY_DEPTH_CACHE_FILE)
            if (legacy.exists() && legacy.delete()) removed++
            val cache = File(photoDir, DEPTH_CACHE_FILE)
            if (cache.exists() && isStale(cache) && cache.delete()) removed++
        }
        return removed
    }

    fun getThumbnailFile(context: Context, photoId: String): File {
        return File(getPhotoDir(context, photoId), THUMBNAIL_FILE)
    }

    private fun getBokehFile(context: Context, photoId: String, depthModel: DepthModel): File {
        val name = when (depthModel) {
            DepthModel.DEPTH_ANYTHING_V3 -> BOKEH_FILE
            DepthModel.APPLE_DEPTH_PRO_2 -> DEPTH_PRO_BOKEH_FILE
            DepthModel.PORTRAIT_MATTE -> PORTRAIT_BOKEH_FILE
            is DepthModel.Imported -> "$IMPORTED_BOKEH_PREFIX${depthModel.cacheKey}.jpg"
        }
        return File(getPhotoDir(context, photoId), name)
    }

    private fun getEditBokehFile(context: Context, photoId: String, depthModel: DepthModel): File {
        val photoDir = getPhotoDir(context, photoId)
        val directory = if (photoDir.isDirectory) photoDir
            else getExternalEditBokehDirectory(context, photoId)
        val name = when (depthModel) {
            DepthModel.DEPTH_ANYTHING_V3 -> EDIT_BOKEH_FILE
            DepthModel.APPLE_DEPTH_PRO_2 -> EDIT_DEPTH_PRO_BOKEH_FILE
            DepthModel.PORTRAIT_MATTE -> EDIT_PORTRAIT_BOKEH_FILE
            is DepthModel.Imported -> "$IMPORTED_EDIT_BOKEH_PREFIX${depthModel.cacheKey}.jpg"
        }
        return File(directory, name)
    }

    private fun getExternalEditBokehDirectory(context: Context, photoId: String): File =
        File(context.cacheDir, EXTERNAL_BOKEH_EDIT_CACHE).resolve(photoId)

    private fun bokehSettingsKey(metadata: MediaMetadata): String = with(metadata) {
        val modelKey = when (val model = bokehDepthModel) {
            is DepthModel.Imported -> model.cacheKey
            else -> model.persistedName
        }
        "photon-bokeh-v1|$modelKey|${computationalAperture?.toBits()}|" +
            "${BokehStyle.fromPersistedName(computationalBokehStyle).persistedName}|" +
            "${focusPointX?.toBits()}|${focusPointY?.toBits()}|$hasAiDenoisedBase"
    }

    private val MediaMetadata.usesAutomaticBokehFocus: Boolean
        get() = focusPointX?.isFinite() != true || focusPointY?.isFinite() != true

    private fun bokehRenderKey(metadata: MediaMetadata): String =
        previousBokehRenderKey(metadata, includeFocusVersion = true) + "|focal-layer-v4"

    private fun previousBokehRenderKey(metadata: MediaMetadata, includeFocusVersion: Boolean): String = buildString {
        append(bokehSettingsKey(metadata))
        val model = metadata.bokehDepthModel
        if (model == DepthModel.APPLE_DEPTH_PRO_2) append('|').append(model.modelId)
        if (includeFocusVersion && metadata.usesAutomaticBokehFocus) append("|auto-v2")
    }

    private fun readBokehRenderKey(file: File): String? = try {
        ExifInterface(file).getAttribute(ExifInterface.TAG_USER_COMMENT)
    } catch (_: IOException) {
        null
    }

    internal fun getCachedBokehFile(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        includeEdit: Boolean = false,
        requireCurrentRender: Boolean = false,
    ): File? {
        if ((metadata.computationalAperture ?: 0f) <= 0f) return null
        val key = bokehRenderKey(metadata)
        val original = getOriginalImageFile(context, photoId)
        val source = if (metadata.hasAiDenoisedBase) {
            getAiDenoiseFile(context, photoId).takeIf { it.isFile } ?: original
        } else original
        val sourceModifiedAt = source?.lastModified() ?: 0L
        if (includeEdit) {
            val edit = getEditBokehFile(context, photoId, metadata.bokehDepthModel)
            if (edit.isFile && edit.lastModified() >= sourceModifiedAt && readBokehRenderKey(edit) == key) return edit
        }
        val committed = getBokehFile(context, photoId, metadata.bokehDepthModel)
        if (!committed.isFile || committed.lastModified() < sourceModifiedAt) return null
        val committedKey = readBokehRenderKey(committed)
        if (committedKey == key) return committed
        // Rows written before model selection can still use their original DA3 rendition.
        if (requireCurrentRender) return null
        // Keep committed JPEGs readable after model and automatic focus updates.
        val legacyDa3 = committedKey == null && metadata.computationalDepthModel == null
        val legacyDepthPro2 = metadata.bokehDepthModel == DepthModel.APPLE_DEPTH_PRO_2 &&
            committedKey == bokehSettingsKey(metadata)
        val priorFocusKey = previousBokehRenderKey(metadata, includeFocusVersion = true)
        val legacyFocus = committedKey == priorFocusKey || committedKey == "$priorFocusKey|focal-layer-v1" ||
            committedKey == "$priorFocusKey|focal-layer-v2" || committedKey == "$priorFocusKey|focal-layer-v3" ||
            (metadata.usesAutomaticBokehFocus && committedKey == previousBokehRenderKey(metadata, includeFocusVersion = false))
        return committed.takeIf { legacyDa3 || legacyDepthPro2 || legacyFocus }
    }

    private fun isBokehFileName(name: String, forEdit: Boolean): Boolean {
        val prefix = if (forEdit) IMPORTED_EDIT_BOKEH_PREFIX else IMPORTED_BOKEH_PREFIX
        val builtIn = if (forEdit) {
            name == EDIT_BOKEH_FILE || name == EDIT_DEPTH_PRO_BOKEH_FILE || name == EDIT_PORTRAIT_BOKEH_FILE
        } else {
            name == BOKEH_FILE || name == DEPTH_PRO_BOKEH_FILE || name == PORTRAIT_BOKEH_FILE
        }
        return builtIn || (name.startsWith(prefix) && name.endsWith(".jpg"))
    }

    internal fun denoiseSourceName(file: File): String =
        if (isBokehFileName(file.name, forEdit = true) || isBokehFileName(file.name, forEdit = false)) BOKEH_FILE
        else file.name

    internal fun deleteBokehFiles(context: Context, photoId: String) {
        deleteBokehFiles(getPhotoDir(context, photoId), forEdit = false)
        deleteEditBokehFile(context, photoId)
    }

    internal fun deleteEditBokehFile(context: Context, photoId: String) {
        deleteBokehFiles(getPhotoDir(context, photoId), forEdit = true)
        val externalDirectory = getExternalEditBokehDirectory(context, photoId)
        deleteBokehFiles(externalDirectory, forEdit = true)
        externalDirectory.delete()
    }

    private fun deleteBokehFiles(directory: File, forEdit: Boolean) {
        directory.listFiles { file -> file.isFile && isBokehFileName(file.name, forEdit) }
            ?.forEach(File::delete)
    }

    internal fun publishEditBokehFile(context: Context, photoId: String, metadata: MediaMetadata): Boolean {
        val editFile = getEditBokehFile(context, photoId, metadata.bokehDepthModel)
        if (getCachedBokehFile(context, photoId, metadata, includeEdit = true) != editFile) return false
        val committed = getBokehFile(context, photoId, metadata.bokehDepthModel)
        if (!editFile.renameTo(committed)) throw IOException("Failed to publish edited bokeh for $photoId")
        return true
    }

    fun getDetailHdrFile(context: Context, photoId: String): File {
        return File(getPhotoDir(context, photoId), DETAIL_HDR_FILE)
    }

    internal fun getDetailHdrTileFile(context: Context, photoId: String, metadata: MediaMetadata): File? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            !metadata.manualHdrEffectEnabled || isHdrWorkInFlight(photoId) ||
            getDngFile(context, photoId).isFile || isDeferredRawDngPending(photoId) ||
            processingPhotos.value[photoId]?.isRawSource == true
        ) return null

        val original = getOriginalImageFile(context, photoId) ?: return null
        val detailFile = getDetailHdrFile(context, photoId)
        val generation = currentDetailHdrBuildGeneration(photoId)
        val originalStamp = RawHdrSidecarStore.originalGeneration(original) ?: return null
        val embedded = metadata.baselineLutId == null && metadata.baselineColorRecipeParams == null &&
            canReuseEmbeddedGainmap(metadata)
        val candidates = buildList {
            if (detailFile.lastModified() >= original.lastModified()) add(detailFile)
            if (embedded) add(original)
        }
        return candidates.firstOrNull { candidate ->
            val fileStamp = RawHdrSidecarStore.originalGeneration(candidate) ?: return@firstOrNull false
            hasDetailHdrGainmap(context, candidate) && !isHdrWorkInFlight(photoId) &&
                isCurrentDetailHdrBuild(photoId, generation) &&
                RawHdrSidecarStore.originalGeneration(original) == originalStamp &&
                RawHdrSidecarStore.originalGeneration(candidate) == fileStamp
        }
    }

    /** File generations distinguish a newly published RAW sidecar from DNG-only HDR sources. */
    internal fun detailHdrTileGeneration(context: Context, photoId: String, metadata: MediaMetadata): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            !metadata.manualHdrEffectEnabled || isHdrWorkInFlight(photoId)
        ) return null
        val original = getPhotoFile(context, photoId)
        val originalStamp = RawHdrSidecarStore.originalGeneration(original)
        val dngStamp = RawHdrSidecarStore.originalGeneration(getDngFile(context, photoId))
        val hasSidecar = originalStamp != null && hasRawHdrSidecar(context, photoId, metadata)
        if (!hasSidecar && dngStamp == null) return null
        val aiStamp = if (metadata.hasAiDenoisedBase) {
            RawHdrSidecarStore.originalGeneration(getAiDenoiseFile(context, photoId))
        } else {
            null
        }
        return "$RAW_HDR_TILE_RENDER_VERSION:${currentDetailHdrBuildGeneration(photoId)}:" +
            "$originalStamp:$hasSidecar:$dngStamp:$aiStamp"
    }

    internal suspend fun writeRawHdrDetailTileFile(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        output: File,
        canRender: (width: Int, height: Int, isDngFallback: Boolean) -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return@withContext false
        val generation = detailHdrTileGeneration(context, photoId, metadata) ?: return@withContext false
        val photoProcessor = ContentRepository.getInstance(context).photoProcessor
        val original = getPhotoFile(context, photoId)
        val originalBounds = bitmapFileBounds(original)
        val sidecarAvailable = hasRawHdrSidecar(context, photoId, metadata)
        val source = if (sidecarAvailable && originalBounds != null &&
            canRender(originalBounds.width, originalBounds.height, false)
        ) {
            prepareRawHdrSidecarSource(context, photoId, metadata, photoProcessor, forDetailTiles = true)
        } else {
            null
        }
        val isDngFallback = source == null
        val hdrSource = source ?: run {
            val dngFile = getDngFile(context, photoId)
            if (!dngFile.isFile || !canRenderDngDetail(dngFile, metadata, originalBounds, canRender)) {
                return@withContext false
            }
            photoProcessor.prepareUltraHdrSource(
                context, photoId, metadata,
                reuseRawSidecar = false,
                allowSdrFallback = false,
                persistBokeh = false,
                forDetailTiles = true,
            ) ?: return@withContext false
        }
        val bitmap = renderRawHdrDetailBitmap(hdrSource, photoProcessor, metadata) ?: return@withContext false
        val encoded = try {
            currentCoroutineContext().ensureActive()
            if (!canRender(bitmap.width, bitmap.height, isDngFallback) ||
                detailHdrTileGeneration(context, photoId, metadata) != generation
            ) return@withContext false
            writeDetailGainmapJpeg(bitmap, output, quality = 95)
        } finally {
            bitmap.gainmap?.gainmapContents?.recycle()
            bitmap.recycle()
        }
        currentCoroutineContext().ensureActive()
        encoded && hasDetailHdrGainmap(context, output) && detailHdrTileGeneration(context, photoId, metadata) == generation
    }

    private fun canRenderDngDetail(
        dngFile: File,
        metadata: MediaMetadata,
        originalBounds: android.util.Size?,
        canRender: (width: Int, height: Int, isDngFallback: Boolean) -> Boolean,
    ): Boolean {
        val rawSize = DngProfileGainTableMap.readRawImageSize(dngFile) ?: return false
        if (!canRender(rawSize.width, rawSize.height, true)) return false
        val physicalSize = RawDigitalZoomResampling.readPhysicalSize(metadata.customProperties)
        val scale = RawOutputScaling.read(metadata.customProperties)
        val outputWidth = MultiFrameConfig.scaledRawOutputDimension(physicalSize?.width ?: rawSize.width, scale)
        val outputHeight = MultiFrameConfig.scaledRawOutputDimension(physicalSize?.height ?: rawSize.height, scale)
        return canRender(outputWidth, outputHeight, true) &&
            (originalBounds == null || canRender(originalBounds.width, originalBounds.height, true)) &&
            (metadata.width <= 0 || metadata.height <= 0 || canRender(metadata.width, metadata.height, true))
    }

    private fun bitmapFileBounds(file: File): android.util.Size? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return if (options.outWidth > 0 && options.outHeight > 0) {
            android.util.Size(options.outWidth, options.outHeight)
        } else {
            null
        }
    }

    private fun hasDetailHdrGainmap(context: Context, file: File): Boolean {
        val sample = loadBitmap(context, Uri.fromFile(file), maxEdge = 512, preserveHdr = true) ?: return false
        return try {
            hasBitmapGainmap(sample)
        } finally {
            sample.recycle()
        }
    }

    internal fun hasRawHdrSidecar(context: Context, photoId: String, metadata: MediaMetadata): Boolean =
        supportsRawHdrSidecar(metadata) && RawHdrSidecarStore.hasMatchingSidecar(
            getPhotoFile(context, photoId), metadata, requireCurrentRgb = getDngFile(context, photoId).isFile,
        )

    internal fun rawHdrDetailGeneration(context: Context, photoId: String, metadata: MediaMetadata): String? {
        if (!supportsRawHdrSidecar(metadata)) return null
        val original = getPhotoFile(context, photoId)
        val generation = RawHdrSidecarStore.originalGeneration(original) ?: return null
        return generation.takeIf {
            getProcessingRawHdrSidecar(photoId, generation) != null ||
                RawHdrSidecarStore.hasMatchingSidecar(
                    original, metadata, requireCurrentRgb = getDngFile(context, photoId).isFile,
                )
        }
    }

    private fun getProcessingRawHdrSidecar(photoId: String, originalGeneration: String): RawHdrSidecarTexture? =
        _processingPhotos.value[photoId]?.takeIf { it.rawHdrOriginalGeneration == originalGeneration }?.rawHdrSidecar

    private suspend fun resolveRawJpegRenderSettings(
        context: Context,
        metadata: MediaMetadata,
        capturedNoiseProfileId: String? = null,
    ) = RawHdrSidecarStore.OriginalRenderSettings(
        applyLensShadingCorrection = resolveRawLensShadingCorrectionEnabled(context, metadata),
        rawNoiseProfileId = capturedNoiseProfileId ?: resolveRawNoiseProfileId(context, metadata),
        mgcSharpenAttenuationScale = null,
    )

    private suspend fun backfillRawHdrSidecar(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        dngFile: File,
        expectedGeneration: Long,
    ) {
        if (!supportsRawHdrSidecar(metadata)) return
        val original = getPhotoFile(context, photoId)
        val originalGeneration = RawHdrSidecarStore.originalGeneration(original) ?: return
        val dngGeneration = RawHdrSidecarStore.originalGeneration(dngFile) ?: return
        val settings = RawHdrSidecarStore.originalRenderSettings(originalGeneration, metadata) ?: return
        if (getProcessingRawHdrSidecar(photoId, originalGeneration) != null) return
        val originalBounds = bitmapFileBounds(original) ?: return
        val photoProcessor = ContentRepository.getInstance(context).photoProcessor
        val pixels = photoProcessor.renderRawHdrSidecarFromDng(context, dngFile, metadata, originalBounds, settings)
            ?: return

        currentCoroutineContext().ensureActive()
        val currentMetadata = loadMetadata(context, photoId) ?: return
        if (!currentMetadata.manualHdrEffectEnabled || !supportsRawHdrSidecar(currentMetadata) ||
            RawHdrSidecarStore.originalRenderSettings(originalGeneration, currentMetadata) != settings
        ) return
        val saved = RawHdrSidecarStore.write(original, pixels, currentMetadata, originalGeneration) {
            isCurrentDetailHdrBuild(photoId, expectedGeneration) &&
                RawHdrSidecarStore.originalGeneration(dngFile) == dngGeneration
        }
        PLog.d(TAG, "RAW HDR sidecar backfill: $photoId size=${pixels.width}x${pixels.height} success=$saved")
    }

    private suspend fun saveRawHdrSidecar(
        photoId: String,
        original: File,
        metadata: MediaMetadata,
        texture: RawHdrSidecarTexture?,
        originalGeneration: String?,
    ): Boolean {
        if (texture == null || originalGeneration == null) return false
        val pixels = texture.readPixels() ?: return false
        val saved = RawHdrSidecarStore.write(original, pixels, metadata, originalGeneration)
        PLog.d(TAG, "RAW HDR sidecar publish: $photoId size=${pixels.width}x${pixels.height} success=$saved")
        if (saved && metadata.manualHdrEffectEnabled && getProcessingRawHdrSidecar(photoId, originalGeneration) == null) {
            _detailHdrReadyEvents.tryEmit(photoId)
        }
        return saved
    }

    internal suspend fun prepareRawHdrSidecarSource(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        photoProcessor: PhotoProcessor,
        maxEdge: Int? = null,
        maxByteCount: Long? = null,
        allowProcessingTexture: Boolean = false,
        forDetailTiles: Boolean = false,
    ): GainmapSourceSet? = withContext(Dispatchers.IO) {
        if (!supportsRawHdrSidecar(metadata)) return@withContext null
        val original = getPhotoFile(context, photoId)
        val generation = RawHdrSidecarStore.originalGeneration(original) ?: return@withContext null
        val pixels = RawHdrSidecarStore.read(
            original, metadata, requireCurrentRgb = getDngFile(context, photoId).isFile,
        )
        val texture = if (pixels == null && allowProcessingTexture) getProcessingRawHdrSidecar(photoId, generation) else null
        if (pixels == null && texture == null) return@withContext null
        val sdr = loadBitmap(context, Uri.fromFile(original), maxEdge, maxByteCount = maxByteCount)
            ?: return@withContext null
        var source: GainmapSourceSet? = null
        try {
            if (RawHdrSidecarStore.originalGeneration(original) != generation) return@withContext null
            source = photoProcessor.prepareRawHdrSidecarSource(
                sdr, metadata, texture = texture, pixels = pixels, allowScaledTexture = allowProcessingTexture,
                forDetailTiles = forDetailTiles,
            )
            source
        } finally {
            if (source?.sdrBase !== sdr) sdr.recycle()
        }
    }

    internal suspend fun buildRawHdrDetailBitmap(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        maxEdge: Int,
        maxByteCount: Long,
        renderDngFallback: Boolean = false,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || !metadata.manualHdrEffectEnabled) {
            return null
        }
        val photoProcessor = ContentRepository.getInstance(context).photoProcessor
        val source = if (renderDngFallback) {
            val dngFile = getDngFile(context, photoId)
            if (!dngFile.isFile) return null
            if (supportsRawHdrSidecar(metadata)) {
                prepareAndPersistRawHdrSidecarFallback(
                    context, photoId, metadata, dngFile, photoProcessor, maxEdge, maxByteCount,
                )
            } else {
                null
            } ?: photoProcessor.prepareUltraHdrSource(context, photoId, metadata, reuseRawSidecar = false)
        } else {
            prepareRawHdrSidecarSource(
                context, photoId, metadata, photoProcessor, maxEdge, maxByteCount, allowProcessingTexture = true,
            ) ?: prepareRawHdrSidecarSource(
                context, photoId, metadata, photoProcessor, maxEdge, maxByteCount,
            )
        } ?: return null
        val bitmap = renderRawHdrDetailBitmap(source, photoProcessor, metadata, maxEdge, maxByteCount)
        if (bitmap != null || source.rawHdrSidecarTexture == null) return bitmap

        // The capture can publish its file and release the texture while the preview's LUT is running.
        val stored = prepareRawHdrSidecarSource(context, photoId, metadata, photoProcessor, maxEdge, maxByteCount)
            ?: return null
        return renderRawHdrDetailBitmap(stored, photoProcessor, metadata, maxEdge, maxByteCount)
    }

    /**
     * Generates and persists the 2x2 RGB_F16 RAW HDR sidecar once when viewing a RAW photo whose
     * sidecar is missing or outdated, then builds the gainmap source directly from those pixels so
     * subsequent gallery switches avoid re-decoding the DNG.
     */
    private suspend fun prepareAndPersistRawHdrSidecarFallback(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        dngFile: File,
        photoProcessor: PhotoProcessor,
        maxEdge: Int,
        maxByteCount: Long,
    ): GainmapSourceSet? {
        val original = getPhotoFile(context, photoId)
        val originalGeneration = RawHdrSidecarStore.originalGeneration(original) ?: return null
        val originalBounds = bitmapFileBounds(original) ?: return null
        val settings = RawHdrSidecarStore.originalRenderSettings(originalGeneration, metadata)
        val pixels = photoProcessor.renderRawHdrSidecarFromDng(
            context, dngFile, metadata, originalBounds, settings,
        ) ?: return null
        val saved = RawHdrSidecarStore.write(original, pixels, metadata, originalGeneration)
        PLog.d(
            TAG,
            "RAW HDR sidecar fallback persist: $photoId size=${pixels.width}x${pixels.height} saved=$saved",
        )
        val sdr = loadBitmap(context, Uri.fromFile(original), maxEdge, maxByteCount = maxByteCount)
            ?: return null
        var source: GainmapSourceSet? = null
        try {
            source = photoProcessor.prepareRawHdrSidecarSource(sdr, metadata, pixels = pixels)
            return source
        } finally {
            if (source?.sdrBase !== sdr) sdr.recycle()
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun renderRawHdrDetailBitmap(
        source: GainmapSourceSet,
        photoProcessor: PhotoProcessor,
        metadata: MediaMetadata,
        maxEdge: Int? = null,
        maxByteCount: Long? = null,
    ): Bitmap? {
        var output: Bitmap? = null
        var result: GainmapResult? = null
        var framed: PhotoProcessor.HdrFrameOutput? = null
        var outputGainmap: Gainmap? = null
        try {
            result = gainmapProducer.build(source, HdrGainmapStrength.coerce(metadata.hdrEffectStrength)) ?: return null
            val rendered = photoProcessor.applyFrameForHdrOutput(source.sdrBase, metadata, result)
            framed = rendered
            val gainmap = rendered.gainmapResult?.gainmap ?: return null
            val sdrIsHalfFloat = rendered.bitmap.config == Bitmap.Config.RGBA_F16
            val target = calculateBitmapDecodeTarget(
                rendered.bitmap.width,
                rendered.bitmap.height,
                maxEdge,
                maxByteCount,
                assumedBytesPerPixel = 4,
            )
            val bitmap = if (rendered.bitmap.width == target.width &&
                rendered.bitmap.height == target.height &&
                !sdrIsHalfFloat
            ) {
                rendered.bitmap
            } else {
                val targetColorSpace = if (
                    rendered.bitmap.colorSpace?.id == ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB).id
                ) {
                    ColorSpace.get(ColorSpace.Named.SRGB)
                } else {
                    rendered.bitmap.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
                }
                Bitmap.createBitmap(
                    target.width,
                    target.height,
                    Bitmap.Config.ARGB_8888,
                    false,
                    targetColorSpace,
                ).also { scaled ->
                    Canvas(scaled).drawBitmap(
                        rendered.bitmap,
                        null,
                        Rect(0, 0, target.width, target.height),
                        Paint(Paint.FILTER_BITMAP_FLAG),
                    )
                }
            }
            val scaledGainmap = if (bitmap === rendered.bitmap) {
                gainmap
            } else {
                val contents = gainmap.gainmapContents
                val gainWidth = ((target.width.toLong() * contents.width + rendered.bitmap.width - 1) /
                    rendered.bitmap.width).toInt()
                val gainHeight = ((target.height.toLong() * contents.height + rendered.bitmap.height - 1) /
                    rendered.bitmap.height).toInt()
                val scaledContents = Bitmap.createScaledBitmap(contents, gainWidth, gainHeight, true)
                photoProcessor.copyGainmapWithContents(gainmap, scaledContents)
            }
            bitmap.gainmap = scaledGainmap
            outputGainmap = scaledGainmap
            output = bitmap
            return bitmap
        } finally {
            source.lutLuminanceGainMap?.bitmap?.recycle()
            source.referenceBitmap?.takeIf { it !== source.sdrBase }?.recycle()
            if (source.sdrBase !== output) source.sdrBase.recycle()
            framed?.bitmap?.takeIf { it !== output && it !== source.sdrBase }?.recycle()
            result?.gainmap?.gainmapContents?.let {
                if (it !== outputGainmap?.gainmapContents) it.recycle()
            }
            framed?.gainmapResult?.gainmap?.gainmapContents?.let {
                if (it !== outputGainmap?.gainmapContents && it !== result?.gainmap?.gainmapContents) it.recycle()
            }
        }
    }

    private fun beginHdrWork(photoId: String) {
        synchronized(hdrWorkLock) {
            hdrWorkCounts[photoId] = (hdrWorkCounts[photoId] ?: 0) + 1
        }
    }

    private fun endHdrWork(photoId: String, notifyReady: Boolean = false) {
        val ready = synchronized(hdrWorkLock) {
            if (notifyReady) hdrReadyWhenIdle.add(photoId)
            val nextCount = (hdrWorkCounts[photoId] ?: 1) - 1
            if (nextCount > 0) {
                hdrWorkCounts[photoId] = nextCount
                false
            } else {
                hdrWorkCounts.remove(photoId)
                hdrReadyWhenIdle.remove(photoId)
            }
        }
        if (ready) _detailHdrReadyEvents.tryEmit(photoId)
    }

    fun isHdrWorkInFlight(photoId: String): Boolean {
        return (hdrWorkCounts[photoId] ?: 0) > 0
    }

    private fun currentDetailHdrBuildGeneration(photoId: String): Long {
        return detailHdrBuildGenerations[photoId]?.get() ?: 0L
    }

    private fun nextDetailHdrBuildGeneration(photoId: String): Long {
        return detailHdrBuildGenerations.getOrPut(photoId) { AtomicLong(0L) }.incrementAndGet()
    }

    private fun isCurrentDetailHdrBuild(photoId: String, generation: Long): Boolean {
        return currentDetailHdrBuildGeneration(photoId) == generation
    }

    private suspend fun awaitDetailHdrBuildIdle(photoId: String) {
        val existingJob = detailHdrBuildJobs[photoId] ?: return
        if (existingJob.isCompleted) return
        PLog.d(TAG, "Waiting for detail HDR build before RAW refresh: $photoId")
        existingJob.join()
    }

    fun deleteDetailHdrFile(context: Context, photoId: String) {
        val detailFile = getDetailHdrFile(context, photoId)
        val photoDir = getPhotoDir(context, photoId)
        val stableTimestamp = getOriginalImageFile(context, photoId)?.lastModified()
        synchronized(detailHdrPublishLock) {
            val generation = nextDetailHdrBuildGeneration(photoId)
            if (detailFile.exists()) {
                detailFile.delete()
            }
            stableTimestamp?.let { photoDir.setLastModified(it) }
            PLog.d(TAG, "Invalidated detail HDR cache: $photoId generation=$generation")
        }
    }

    private fun deleteDetailHdrFileIfCurrent(
        context: Context,
        photoId: String,
        expectedGeneration: Long,
    ): Boolean {
        val detailFile = getDetailHdrFile(context, photoId)
        val photoDir = getPhotoDir(context, photoId)
        val stableTimestamp = getOriginalImageFile(context, photoId)?.lastModified()
        return synchronized(detailHdrPublishLock) {
            if (!isCurrentDetailHdrBuild(photoId, expectedGeneration)) {
                PLog.d(
                    TAG,
                    "Skip stale detail HDR delete: $photoId expected=$expectedGeneration current=${currentDetailHdrBuildGeneration(photoId)}"
                )
                return@synchronized false
            }
            val generation = nextDetailHdrBuildGeneration(photoId)
            if (detailFile.exists()) {
                detailFile.delete()
            }
            stableTimestamp?.let { photoDir.setLastModified(it) }
            PLog.d(TAG, "Deleted detail HDR cache from current build: $photoId generation=$generation")
            true
        }
    }

    private fun publishDetailHdrFileIfCurrent(
        context: Context,
        photoId: String,
        tempFile: File,
        stableTimestamp: Long?,
        expectedGeneration: Long,
    ): Boolean {
        val photoDir = getPhotoDir(context, photoId)
        val detailFile = getDetailHdrFile(context, photoId)
        return synchronized(detailHdrPublishLock) {
            if (!isCurrentDetailHdrBuild(photoId, expectedGeneration)) {
                tempFile.delete()
                stableTimestamp?.let { photoDir.setLastModified(it) }
                PLog.d(
                    TAG,
                    "Discarded stale detail HDR build: $photoId expected=$expectedGeneration current=${currentDetailHdrBuildGeneration(photoId)}"
                )
                return@synchronized false
            }

            if (detailFile.exists()) {
                detailFile.delete()
            }
            val published = tempFile.renameTo(detailFile)
            if (!published) {
                tempFile.delete()
            }
            stableTimestamp?.let { photoDir.setLastModified(it) }
            published
        }
    }

    fun getVideoFile(context: Context, photoId: String): File {
        return File(getPhotoDir(context, photoId), VIDEO_FILE)
    }

    private fun getExistingMediaFile(context: Context, photoId: String): File? {
        getDisplayImageFile(context, photoId)?.let { return it }
        val videoFile = getVideoFile(context, photoId)
        if (videoFile.exists()) return videoFile
        return null
    }

    private fun readVideoRecordInfo(context: Context, uri: Uri): VideoRecordInfo? {
        return try {
            val projection = arrayOf(
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.MIME_TYPE
            )
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val displayName = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME))
                val dateTaken = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)) * 1000L
                val size = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE))
                val width = cursor.getInt(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH))
                val height = cursor.getInt(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT))
                val durationMs = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION))
                val mimeType = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE))

                var frameRate: Int? = null
                var bitrate: Long? = null
                var rotationDegrees: Int? = null
                var hasAudio: Boolean? = null
                var resolvedWidth = width
                var resolvedHeight = height
                var resolvedDurationMs = durationMs

                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    resolvedWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                        ?.toIntOrNull()
                        ?.takeIf { it > 0 } ?: resolvedWidth
                    resolvedHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        ?.toIntOrNull()
                        ?.takeIf { it > 0 } ?: resolvedHeight
                    resolvedDurationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L } ?: resolvedDurationMs
                    frameRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                        ?.toFloatOrNull()?.roundToInt()
                    if (frameRate == null) {
                        val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                            ?.toLongOrNull()
                        if (frameCount != null && resolvedDurationMs > 0L) {
                            frameRate = ((frameCount * 1000f) / resolvedDurationMs).roundToInt().takeIf { it > 0 }
                        }
                    }
                    bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                    rotationDegrees = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
                    hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)?.let {
                        it == "yes" || it == "true" || it == "1"
                    }
                } catch (e: Exception) {
                    PLog.w(TAG, "Video retriever metadata unavailable for $uri: ${e.message}")
                } finally {
                    retriever.release()
                }

                VideoRecordInfo(
                    uri = uri,
                    displayName = displayName,
                    dateTaken = dateTaken,
                    size = size,
                    width = resolvedWidth,
                    height = resolvedHeight,
                    durationMs = resolvedDurationMs,
                    mimeType = mimeType,
                    frameRate = frameRate,
                    bitrate = bitrate,
                    rotationDegrees = rotationDegrees,
                    hasAudio = hasAudio
                )
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to read video record info: $uri", e)
            null
        }
    }

    private fun saveVideoThumbnail(context: Context, uri: Uri, outputFile: File): Boolean {
        return try {
            val retriever = MediaMetadataRetriever()
            val bitmap = try {
                retriever.setDataSource(context, uri)
                retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally {
                retriever.release()
            } ?: return false

            val thumbnail = createScaledThumbnail(bitmap, THUMBNAIL_MAX_EDGE)

            FileOutputStream(outputFile).use { out ->
                thumbnail.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            if (thumbnail != bitmap) {
                bitmap.recycle()
            }
            thumbnail.recycle()
            true
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to save video thumbnail for $uri", e)
            false
        }
    }

    private fun createScaledThumbnail(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val largestEdge = maxOf(bitmap.width, bitmap.height)
        if (largestEdge <= maxEdge) {
            return bitmap
        }

        val scale = maxEdge.toFloat() / largestEdge.toFloat()
        val targetWidth = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }

    private fun hasBitmapGainmap(bitmap: Bitmap?): Boolean {
        if (bitmap == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        return try {
            val hasGainmap = bitmap.javaClass.getMethod("hasGainmap")
            hasGainmap.invoke(bitmap) as? Boolean ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private fun canReuseEmbeddedGainmap(metadata: MediaMetadata): Boolean {
        return EmbeddedGainmapReusePolicy.canReuse(metadata)
    }

    private fun isColorGainmap(gainmap: Gainmap?): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            gainmap != null &&
            gainmap.gainmapContents.config != Bitmap.Config.ALPHA_8

    private fun isRawColorGainmap(result: GainmapResult?): Boolean =
        result?.sourceKind == SourceKind.RAW && isColorGainmap(result.gainmap)

    private fun writeDetailGainmapJpeg(
        bitmap: Bitmap,
        outputFile: File,
        quality: Int,
        gainmapResult: GainmapResult? = null,
    ): Boolean {
        val effectiveGainmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            gainmapResult?.gainmap ?: bitmap.gainmap
        } else {
            null
        }
        if (isColorGainmap(effectiveGainmap) && Jpeg444ExportEncoder.isSupported) {
            val resultForEncoder = gainmapResult ?: GainmapResult(
                gainmap = checkNotNull(effectiveGainmap),
                sourceKind = SourceKind.RAW,
            )
            if (Jpeg444ExportEncoder.write(
                    bitmap = bitmap,
                    outputFile = outputFile,
                    quality = quality,
                    gainmapResult = resultForEncoder,
                    captureInfo = null,
                    use444Base = false,
                )
            ) {
                return true
            }
            PLog.w(TAG, "4:4:4 RGB gainmap detail JPEG failed, falling back to Android JPEG")
        }
        return FileOutputStream(outputFile).use { outputStream ->
            writeFinalJpeg(bitmap, outputStream, quality, gainmapResult)
        }
    }

    private fun writeFinalJpeg(
        bitmap: Bitmap,
        outputStream: FileOutputStream,
        quality: Int,
        gainmapResult: GainmapResult? = null,
    ): Boolean {
        var success = false
        val elapsed = measureTimeMillis {
            success = UltraHdrWriter.writeJpeg(
                UltraHdrWriter.Request(
                    bitmap = bitmap,
                    outputStream = outputStream,
                    quality = quality,
                    gainmap = gainmapResult?.gainmap,
                )
            )
        }
        PLog.d(
            TAG,
            "writeFinalJpeg took ${elapsed}ms, size=${bitmap.width}x${bitmap.height}, gainmap=${gainmapResult != null}, success=$success"
        )
        return success
    }

    private fun writeExportJpeg(
        bitmap: Bitmap,
        outputFile: File,
        quality: Int,
        captureInfo: CaptureInfo,
        gainmapResult: GainmapResult? = null,
        preferJpeg444: Boolean = false,
    ): Boolean {
        if (isRawColorGainmap(gainmapResult)) {
            // Keep the gain samples full resolution in color and write EXIF before MPF offsets.
            return Jpeg444ExportEncoder.write(
                bitmap, outputFile, quality, gainmapResult, captureInfo, use444Base = preferJpeg444,
            )
        }
        if (Jpeg444ExportEncoder.isSupported) {
            val encoded = Jpeg444ExportEncoder.write(
                bitmap = bitmap,
                outputFile = outputFile,
                quality = quality,
                gainmapResult = gainmapResult,
                captureInfo = captureInfo,
                use444Base = preferJpeg444,
            )
            if (encoded) {
                return true
            }
            PLog.w(
                TAG,
                if (preferJpeg444) "JPEG 4:4:4 export failed, falling back to standard JPEG"
                else "Native EXIF-first JPEG export failed, falling back to Android JPEG",
            )
        }

        val encoded = FileOutputStream(outputFile).use { outputStream ->
            writeFinalJpeg(
                bitmap = bitmap,
                outputStream = outputStream,
                quality = quality,
                gainmapResult = gainmapResult,
            )
        }
        if (encoded) {
            ExifWriter.writeExif(outputFile, captureInfo)
        }
        return encoded
    }

    private fun deleteDeprecatedJxlStorage(photoDir: File) {
        File(photoDir, LEGACY_JXL_FILE).takeIf { it.exists() }?.delete()
        File(photoDir, HDR_FILE).takeIf { it.exists() }?.delete()
    }

    private fun writeInternalOriginalPhoto(photoDir: File, bitmap: Bitmap, jpegQuality: Int): File? {
        deleteDeprecatedJxlStorage(photoDir)
        if (bitmap.isRecycled) return null
        val heicFile = File(photoDir, HIGH_QUALITY_PHOTO_FILE)
        val jpegFile = File(photoDir, PHOTO_FILE)
        val targetQuality = maxOf(jpegQuality.coerceIn(1, 100), INTERNAL_ORIGINAL_JPEG_QUALITY)
        val tempJpegFile = File(photoDir, "temp_original_${System.nanoTime()}.jpg")

        val jpegSaved = (Jpeg444ExportEncoder.isSupported && Jpeg444ExportEncoder.write(
            bitmap = bitmap,
            outputFile = tempJpegFile,
            quality = targetQuality,
        )) || FileOutputStream(tempJpegFile).use { outputStream ->
            writeFinalJpeg(bitmap, outputStream, targetQuality)
        }
        if (!jpegSaved || !tempJpegFile.exists() || tempJpegFile.length() <= 0L) {
            tempJpegFile.delete()
            jpegFile.takeIf { it.exists() && it.length() == 0L }?.delete()
            return null
        }

        val moved = tempJpegFile.renameTo(jpegFile) || (
            (!jpegFile.exists() || jpegFile.delete()) && tempJpegFile.renameTo(jpegFile)
        )
        if (!moved) {
            tempJpegFile.delete()
            return null
        }
        heicFile.takeIf { it.exists() }?.delete()
        return jpegFile
    }

    suspend fun buildDetailHdrCache(
        context: Context,
        photoId: String,
        metadata: MediaMetadata? = null,
        sharpening: Float = 0f,
        noiseReduction: Float = 0f,
        chromaNoiseReduction: Float = 0f,
        quality: Int = 92,
        preparedUltraHdrSource: GainmapSourceSet? = null,
        preparedGainmapResult: GainmapResult? = null,
        expectedGeneration: Long = currentDetailHdrBuildGeneration(photoId),
    ): Boolean = withContext(Dispatchers.IO) {
        var notifyReady = false
        beginHdrWork(photoId)
        try {
            val resolvedMetadata = metadata ?: loadMetadata(context, photoId) ?: return@withContext false
            if (!isCurrentDetailHdrBuild(photoId, expectedGeneration)) return@withContext false
            if (!resolvedMetadata.manualHdrEffectEnabled) {
                deleteDetailHdrFileIfCurrent(context, photoId, expectedGeneration)
                return@withContext false
            }
            val sidecarAvailable = hasRawHdrSidecar(context, photoId, resolvedMetadata)
            val dngFile = getDngFile(context, photoId)
            val dngAvailable = dngFile.isFile
            if (sidecarAvailable || dngAvailable || isDeferredRawDngPending(photoId) ||
                processingPhotos.value[photoId]?.isRawSource == true
            ) {
                notifyReady = sidecarAvailable || dngAvailable ||
                    rawHdrDetailGeneration(context, photoId, resolvedMetadata) != null
                if (!sidecarAvailable && dngAvailable) {
                    try {
                        backfillRawHdrSidecar(context, photoId, resolvedMetadata, dngFile, expectedGeneration)
                    } catch (e: OutOfMemoryError) {
                        PLog.w(TAG, "RAW HDR sidecar backfill allocation failed for photo $photoId", e)
                    }
                }
                return@withContext notifyReady && isCurrentDetailHdrBuild(photoId, expectedGeneration)
            }
            val photoDir = getPhotoDir(context, photoId)
            val stableTimestamp = getOriginalImageFile(context, photoId)?.lastModified()
            val tempFile = File(
                getDetailHdrFile(context, photoId).parentFile,
                "detail_hdr_temp_${expectedGeneration}_${System.nanoTime()}.jpg"
            )

            val photoProcessor = ContentRepository.getInstance(context).photoProcessor
            val ultraHdrSource = preparedUltraHdrSource ?: photoProcessor.prepareUltraHdrSource(
                context = context,
                photoId = photoId,
                metadata = resolvedMetadata,
                sharpening = sharpening,
                noiseReduction = noiseReduction,
                chromaNoiseReduction = chromaNoiseReduction
            )
            if (preparedUltraHdrSource != null) {
                PLog.d(TAG, "buildDetailHdrCache reusing prepared HDR source for $photoId")
            }

            if (ultraHdrSource == null) {
                deleteDetailHdrFileIfCurrent(context, photoId, expectedGeneration)
                return@withContext false
            }

            val gainmapResult = preparedGainmapResult ?: gainmapProducer.build(
                ultraHdrSource,
                HdrGainmapStrength.coerce(resolvedMetadata.hdrEffectStrength)
            )
            if (preparedGainmapResult != null) {
                PLog.d(TAG, "buildDetailHdrCache reused prepared gainmap for $photoId")
            }
            if (!isCurrentDetailHdrBuild(photoId, expectedGeneration)) {
                tempFile.delete()
                stableTimestamp?.let { photoDir.setLastModified(it) }
                PLog.d(
                    TAG,
                    "Aborting stale detail HDR build before frame: $photoId expected=$expectedGeneration current=${currentDetailHdrBuildGeneration(photoId)}"
                )
                return@withContext false
            }
            val hdrOutput = photoProcessor.applyFrameForHdrOutput(
                input = ultraHdrSource.sdrBase,
                metadata = resolvedMetadata,
                gainmapResult = gainmapResult
            )
            try {
                if (!writeDetailGainmapJpeg(hdrOutput.bitmap, tempFile, quality, hdrOutput.gainmapResult)) {
                    tempFile.delete()
                    return@withContext false
                }
            } finally {
                if (hdrOutput.bitmap !== ultraHdrSource.sdrBase && !hdrOutput.bitmap.isRecycled) {
                    hdrOutput.bitmap.recycle()
                }
            }

            if (!publishDetailHdrFileIfCurrent(
                    context = context,
                    photoId = photoId,
                    tempFile = tempFile,
                    stableTimestamp = stableTimestamp,
                    expectedGeneration = expectedGeneration
                )
            ) {
                return@withContext false
            }
            notifyReady = true
            PLog.d(
                TAG,
                "buildDetailHdrCache success: $photoId, source=${ultraHdrSource.sourceKind}, gainmap=${hdrOutput.gainmapResult != null}"
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to build detail HDR cache for $photoId", e)
            false
        } finally {
            endHdrWork(photoId, notifyReady && isCurrentDetailHdrBuild(photoId, expectedGeneration))
        }
    }

    fun queueDetailHdrCacheBuild(
        context: Context,
        photoId: String,
        metadata: MediaMetadata? = null,
        sharpening: Float = 0f,
        noiseReduction: Float = 0f,
        chromaNoiseReduction: Float = 0f
    ) {
        val job = synchronized(detailHdrPublishLock) {
            val existingJob = detailHdrBuildJobs[photoId]
            val generation = nextDetailHdrBuildGeneration(photoId)
            beginHdrWork(photoId)
            val queuedJob = processingScope.launch(start = CoroutineStart.LAZY) {
                existingJob?.join()
                buildDetailHdrCache(
                    context = context,
                    photoId = photoId,
                    metadata = metadata,
                    sharpening = sharpening,
                    noiseReduction = noiseReduction,
                    chromaNoiseReduction = chromaNoiseReduction,
                    expectedGeneration = generation,
                )
            }
            detailHdrBuildJobs[photoId] = queuedJob
            queuedJob.invokeOnCompletion {
                detailHdrBuildJobs.remove(photoId, queuedJob)
                endHdrWork(photoId)
            }
            PLog.d(TAG, "Queued detail HDR build: $photoId generation=$generation")
            queuedJob
        }
        job.start()
    }

    private suspend fun resolvePhotoExportDestination(context: Context): PhotoExportDestination {
        val preferences = ContentRepository.getInstance(context)
            .userPreferencesRepository
            .userPreferences
            .firstOrNull()
        val savePath = preferences?.photoSavePath ?: PhotoSavePath.DCIM_PHOTON
        val treeUri = preferences?.photoSaveTreeUri?.takeIf { it.isNotBlank() }
        return if (savePath == PhotoSavePath.EXTERNAL_TREE && treeUri != null) {
            PhotoExportDestination(savePath, treeUri)
        } else {
            if (savePath == PhotoSavePath.EXTERNAL_TREE) {
                PLog.w(TAG, "Photo external save path selected without tree URI, falling back to MediaStore")
            }
            PhotoExportDestination(PhotoSavePath.DCIM_PHOTON, null)
        }
    }

    private fun createPhotoExportUri(
        context: Context,
        destination: PhotoExportDestination,
        collectionUri: Uri,
        displayName: String,
        mimeType: String,
        dateTaken: Long?,
    ): Uri? {
        return if (destination.savePath == PhotoSavePath.EXTERNAL_TREE) {
            createPhotoExportTreeUri(context, destination.treeUri, displayName, mimeType)
        } else {
            val relativePath = destination.savePath.relativePath ?: PhotoSavePath.DCIM_PHOTON.relativePath
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                dateTaken?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            context.contentResolver.insert(collectionUri, contentValues)
        }
    }

    private fun publishPhotoExportUri(
        context: Context,
        destination: PhotoExportDestination,
        uri: Uri,
    ): Boolean {
        if (destination.savePath == PhotoSavePath.EXTERNAL_TREE) return true

        return try {
            val updatedRows = context.contentResolver.update(
                uri,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                },
                null,
                null,
            )
            if (updatedRows <= 0) {
                PLog.e(TAG, "Failed to publish MediaStore export: no row updated for $uri")
                false
            } else {
                true
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to publish MediaStore export: $uri", e)
            false
        }
    }

    private fun createPhotoExportTreeUri(
        context: Context,
        treeUriString: String?,
        displayName: String,
        mimeType: String
    ): Uri? {
        if (treeUriString.isNullOrBlank()) return null
        return try {
            val treeUri = Uri.parse(treeUriString)
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocumentId)
            DocumentsContract.createDocument(context.contentResolver, parentUri, mimeType, displayName)
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to create photo export document: $displayName", e)
            null
        }
    }

    private fun discardPhotoExportUri(context: Context, uri: Uri) {
        runCatching {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
                context.contentResolver.delete(uri, null, null)
            }
        }.onFailure {
            PLog.w(TAG, "Failed to discard photo export URI $uri: ${it.message}")
        }
    }

    private fun writeToPhotoExportUri(
        context: Context,
        uri: Uri,
        write: (OutputStream) -> Unit
    ): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { output ->
                write(output)
            } ?: return false
            true
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to write photo export URI: $uri", e)
            false
        }
    }

    private fun exportFileToConfiguredPhotoStorage(
        context: Context,
        destination: PhotoExportDestination,
        collectionUri: Uri,
        displayName: String,
        mimeType: String,
        sourceFile: File,
        dateTaken: Long?,
    ): Uri? {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            PLog.e(TAG, "Cannot export missing or empty file: ${sourceFile.absolutePath}")
            return null
        }
        val uri = createPhotoExportUri(
            context = context,
            destination = destination,
            collectionUri = collectionUri,
            displayName = displayName,
            mimeType = mimeType,
            dateTaken = dateTaken,
        )
            ?: run {
                PLog.e(TAG, "Failed to create export URI for $displayName")
                return null
            }
        val written = writeToPhotoExportUri(context, uri) { output ->
            sourceFile.inputStream().use { input ->
                input.copyTo(output)
            }
        }
        if (!written) {
            discardPhotoExportUri(context, uri)
            return null
        }
        if (!publishPhotoExportUri(context, destination, uri)) {
            discardPhotoExportUri(context, uri)
            return null
        }
        PLog.d(TAG, "Published photo export: uri=$uri, mimeType=$mimeType, bytes=${sourceFile.length()}")
        return uri
    }

    private fun exportBytesToConfiguredPhotoStorage(
        context: Context,
        destination: PhotoExportDestination,
        collectionUri: Uri,
        displayName: String,
        mimeType: String,
        data: ByteArray,
        dateTaken: Long?,
    ): Uri? {
        val uri = createPhotoExportUri(
            context = context,
            destination = destination,
            collectionUri = collectionUri,
            displayName = displayName,
            mimeType = mimeType,
            dateTaken = dateTaken,
        )
            ?: run {
                PLog.e(TAG, "Failed to create export URI for $displayName")
                return null
            }
        val written = writeToPhotoExportUri(context, uri) { output ->
            output.write(data)
        }
        if (!written) {
            discardPhotoExportUri(context, uri)
            return null
        }
        if (!publishPhotoExportUri(context, destination, uri)) {
            discardPhotoExportUri(context, uri)
            return null
        }
        PLog.d(TAG, "Published photo export: uri=$uri, mimeType=$mimeType, bytes=${data.size}")
        return uri
    }

    private fun exportJpegToMediaStoreDirect(
        context: Context,
        photoId: String,
        destination: PhotoExportDestination,
        displayName: String,
        dateTaken: Long,
        bitmap: Bitmap,
        quality: Int,
        captureInfo: CaptureInfo,
        gainmapResult: GainmapResult?,
        use444Base: Boolean,
        saveBakedPreview: Boolean,
        fallbackFile: File,
        onBakedPreviewSaved: (() -> Unit)? = null,
    ): Uri? {
        val mimeType = "image/jpeg"
        val uri = createPhotoExportUri(
            context = context,
            destination = destination,
            collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            displayName = displayName,
            mimeType = mimeType,
            dateTaken = dateTaken,
        ) ?: return null
        var published = false
        var tempPreviewFile: File? = null
        var bakedPreviewPublishedFromDualWrite = false
        try {
            var encoded = false
            val useDualWritePreview = saveBakedPreview && gainmapResult == null
            val previewDir = if (useDualWritePreview) {
                getPhotoDir(context, photoId).apply { mkdirs() }
            } else {
                null
            }
            if (previewDir != null) {
                tempPreviewFile = File(previewDir, "temp_preview_${System.nanoTime()}.jpg")
            }
            val elapsed = measureTimeMillis {
                val descriptor = context.contentResolver.openFileDescriptor(uri, "w") ?: return null
                encoded = descriptor.use { primaryPfd ->
                    val previewTarget = tempPreviewFile
                    if (previewTarget != null) {
                        val previewMode = android.os.ParcelFileDescriptor.MODE_WRITE_ONLY or
                            android.os.ParcelFileDescriptor.MODE_CREATE or
                            android.os.ParcelFileDescriptor.MODE_TRUNCATE
                        android.os.ParcelFileDescriptor.open(previewTarget, previewMode).use { previewPfd ->
                            Jpeg444ExportEncoder.write(
                                bitmap = bitmap,
                                outputFd = primaryPfd.fd,
                                cacheDir = context.cacheDir,
                                quality = quality,
                                gainmapResult = null,
                                captureInfo = captureInfo,
                                use444Base = use444Base,
                                secondaryOutputFd = previewPfd.fd,
                            )
                        }
                    } else {
                        Jpeg444ExportEncoder.write(
                            bitmap = bitmap,
                            outputFd = primaryPfd.fd,
                            cacheDir = context.cacheDir,
                            quality = quality,
                            gainmapResult = gainmapResult,
                            captureInfo = captureInfo,
                            use444Base = use444Base,
                        )
                    }
                }
            }
            PLog.d(
                TAG,
                "exportPhoto direct JPEG ${if (use444Base) "4:4:4" else "4:2:0"} " +
                    "encode and write took ${elapsed}ms, dualPreview=${tempPreviewFile != null}, success=$encoded",
            )
            if (!encoded) {
                tempPreviewFile?.delete()
                tempPreviewFile = null
                PLog.w(
                    TAG,
                    "Direct native JPEG ${if (use444Base) "4:4:4" else "4:2:0"} export failed, falling back to standard JPEG",
                )
                if (!writeExportJpeg(bitmap, fallbackFile, quality, captureInfo, gainmapResult, preferJpeg444 = false)) {
                    return null
                }
                val output = context.contentResolver.openOutputStream(uri, "wt") ?: return null
                output.use { stream -> fallbackFile.inputStream().use { it.copyTo(stream) } }
            }
            published = publishPhotoExportUri(context, destination, uri)
            if (!published) return null
            tempPreviewFile?.let { staged ->
                if (staged.exists() && staged.length() > 0L) {
                    val targetPreview = getBakedPreviewFile(context, photoId)
                    val renamed = staged.renameTo(targetPreview) || (
                        (!targetPreview.exists() || targetPreview.delete()) && staged.renameTo(targetPreview)
                    )
                    if (renamed) {
                        bakedPreviewPublishedFromDualWrite = true
                        PLog.i(
                            TAG,
                            "Published baked preview via direct dual-write for photo=$photoId bytes=${targetPreview.length()}",
                        )
                        onBakedPreviewSaved?.invoke()
                    } else {
                        staged.delete()
                    }
                } else {
                    staged.delete()
                }
                tempPreviewFile = null
            }
            if (saveBakedPreview && !bakedPreviewPublishedFromDualWrite) {
                val previewSaved = if (fallbackFile.exists() && fallbackFile.length() > 0L) {
                    publishBakedPreviewFromFile(context, photoId, fallbackFile)
                } else {
                    publishBakedPreviewFromUri(context, photoId, uri)
                }
                if (previewSaved) {
                    onBakedPreviewSaved?.invoke()
                }
            }
            PLog.d(TAG, "Published photo export: uri=$uri, mimeType=$mimeType")
            return uri
        } catch (error: Exception) {
            PLog.e(TAG, "Failed to write JPEG export: $uri", error)
            return null
        } finally {
            tempPreviewFile?.delete()
            if (!published) discardPhotoExportUri(context, uri)
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun exportPhoto(
        context: Context,
        id: String,
        bitmap: Bitmap? = null,
        photoProcessor: PhotoProcessor,
        metadata: MediaMetadata,
        sharpeningValue: Float?,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int = 95,
        suffix: String? = null,
        preparedUltraHdrSource: GainmapSourceSet? = null,
        preparedGainmapResult: GainmapResult? = null,
        preferHeicExport: Boolean? = null,
        preferJpeg444Export: Boolean? = null,
        bitmapComputationalBokehApplied: Boolean = false,
        bitmapIsRenderedRaw: Boolean = false,
        bitmapLutApplied: Boolean = false,
        bitmapIsBurstFrame: Boolean = false,
        saveBakedPreview: Boolean = false,
        onBakedPreviewSaved: (() -> Unit)? = null,
        deferExportedUriPersist: ((Uri) -> Unit)? = null,
        onProcessedBitmap: (suspend (Bitmap) -> Unit)? = null,
        overwriteTargetUri: Uri? = null,
    ): Boolean {
        if (bitmapIsBurstFrame && bitmap == null) return false
        if (bitmap == null && getOriginalImageFile(context, id) == null && getDngFile(context, id).isFile) {
            if (!ensureOriginalImageForEdit(context, id)) {
                PLog.e(TAG, "exportPhoto failed to decode DNG for $id")
                return false
            }
        }
        return withContext(Dispatchers.IO) {
            val resources = ExportPhotoResources(
                tempExportFile = File(context.cacheDir, "temp_export_${System.nanoTime()}.jpg"),
            )
            try {
                exportPhotoBody(
                    resources = resources,
                    context = context,
                    id = id,
                    bitmap = bitmap,
                    photoProcessor = photoProcessor,
                    metadata = metadata,
                    sharpeningValue = sharpeningValue,
                    noiseReductionValue = noiseReductionValue,
                    chromaNoiseReductionValue = chromaNoiseReductionValue,
                    photoQuality = photoQuality,
                    suffix = suffix,
                    preparedUltraHdrSource = preparedUltraHdrSource,
                    preparedGainmapResult = preparedGainmapResult,
                    preferHeicExport = preferHeicExport,
                    preferJpeg444Export = preferJpeg444Export,
                    bitmapComputationalBokehApplied = bitmapComputationalBokehApplied,
                    bitmapIsRenderedRaw = bitmapIsRenderedRaw,
                    bitmapLutApplied = bitmapLutApplied,
                    bitmapIsBurstFrame = bitmapIsBurstFrame,
                    saveBakedPreview = saveBakedPreview,
                    onBakedPreviewSaved = onBakedPreviewSaved,
                    deferExportedUriPersist = deferExportedUriPersist,
                    onProcessedBitmap = onProcessedBitmap,
                    overwriteTargetUri = overwriteTargetUri,
                )
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to export photo", e)
                false
            } finally {
                resources.release(bitmap)
            }
        }
    }

    private class ExportPhotoResources(
        val tempExportFile: File,
        var ownedRawHdrSource: GainmapSourceSet? = null,
        var burstFrameBokeh: Bitmap? = null,
        var burstFrameOutput: Bitmap? = null,
    ) {
        fun release(bitmap: Bitmap?) {
            ownedRawHdrSource?.let { source ->
                source.lutLuminanceGainMap?.bitmap?.takeUnless { it.isRecycled }?.recycle()
                source.referenceBitmap?.takeIf { it !== bitmap && it !== source.sdrBase && !it.isRecycled }?.recycle()
                if (source.sdrBase !== bitmap && !source.sdrBase.isRecycled) source.sdrBase.recycle()
            }
            burstFrameOutput?.takeIf { it !== bitmap && it !== burstFrameBokeh && !it.isRecycled }?.recycle()
            burstFrameBokeh?.takeIf { it !== bitmap && !it.isRecycled }?.recycle()
            tempExportFile.delete()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun exportPhotoBody(
        resources: ExportPhotoResources,
        context: Context,
        id: String,
        bitmap: Bitmap?,
        photoProcessor: PhotoProcessor,
        metadata: MediaMetadata,
        sharpeningValue: Float?,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int,
        suffix: String?,
        preparedUltraHdrSource: GainmapSourceSet?,
        preparedGainmapResult: GainmapResult?,
        preferHeicExport: Boolean?,
        preferJpeg444Export: Boolean?,
        bitmapComputationalBokehApplied: Boolean,
        bitmapIsRenderedRaw: Boolean,
        bitmapLutApplied: Boolean,
        bitmapIsBurstFrame: Boolean,
        saveBakedPreview: Boolean,
        onBakedPreviewSaved: (() -> Unit)?,
        deferExportedUriPersist: ((Uri) -> Unit)?,
        onProcessedBitmap: (suspend (Bitmap) -> Unit)?,
        overwriteTargetUri: Uri?,
    ): Boolean {
                val hasEncodingOverride =
                    preferHeicExport != null || preferJpeg444Export != null
                val exportPreferences = if (!hasEncodingOverride) {
                    ContentRepository.getInstance(context)
                        .userPreferencesRepository
                        .userPreferences
                        .firstOrNull()
                } else {
                    null
                }
                val overwriteTargetMime = overwriteTargetUri?.let {
                    context.contentResolver.getType(it)
                }
                val shouldPreferHeic = if (overwriteTargetUri != null) {
                    (overwriteTargetMime == HeicExportEncoder.MIME_TYPE ||
                        overwriteTargetMime == "image/heif") &&
                        HeicExportEncoder.isSupported
                } else if (hasEncodingOverride) {
                    preferHeicExport == true
                } else {
                    exportPreferences?.useHeicExport ?: false
                }
                val shouldPreferJpeg444 = if (hasEncodingOverride) {
                    preferHeicExport != true && preferJpeg444Export == true
                } else {
                    (exportPreferences?.useJpeg444Export ?: false) && !shouldPreferHeic
                }
                val exportDestination = resolvePhotoExportDestination(context)
                val renderBurstFrameBokeh = bitmap != null && bitmapIsBurstFrame &&
                    (metadata.computationalAperture ?: 0f) > 0f
                val exportInputBitmap = if (renderBurstFrameBokeh) {
                    renderAndSaveBokehPhoto(context, null, metadata, checkNotNull(bitmap))
                        .also { resources.burstFrameBokeh = it }
                } else {
                    bitmap
                }

                if (
                    !shouldPreferHeic &&
                    !shouldPreferJpeg444 &&
                    exportInputBitmap == null &&
                    canReuseEmbeddedGainmap(metadata)
                ) {
                    val embeddedBitmap = loadOriginalBitmap(context, id)
                    if (embeddedBitmap != null && hasBitmapGainmap(embeddedBitmap)) {
                        PLog.d(TAG, "Reusing embedded gainmap for export: $id")
                        return exportBitmapToMediaStore(
                            context = context,
                            id = id,
                            bitmap = embeddedBitmap,
                            metadata = metadata,
                            photoQuality = photoQuality,
                            suffix = suffix,
                            destination = exportDestination,
                            overwriteTargetUri = overwriteTargetUri,
                        )
                    }
                }

                var ultraHdrSource = preparedUltraHdrSource
                if (ultraHdrSource == null) {
                    val ultraHdrPrepareElapsed = measureTimeMillis {
                        ultraHdrSource = if (renderBurstFrameBokeh) {
                            photoProcessor.prepareUltraHdrSourceFromProcessedSdr(
                                context, id, checkNotNull(exportInputBitmap), metadata, sharpeningValue ?: 0f,
                            ).also { resources.burstFrameOutput = it?.sdrBase }
                        } else {
                            photoProcessor.prepareUltraHdrSource(
                                context = context,
                                photoId = id,
                                metadata = metadata,
                                sharpening = sharpeningValue,
                                noiseReduction = noiseReductionValue,
                                chromaNoiseReduction = chromaNoiseReductionValue
                            )
                        }
                    }
                    resources.ownedRawHdrSource = ultraHdrSource?.takeIf { it.sourceKind == SourceKind.RAW }
                    PLog.d(TAG, "prepareUltraHdrSource took ${ultraHdrPrepareElapsed}ms")
                } else {
                    PLog.d(TAG, "prepareUltraHdrSource reused in-memory source for export: $id")
                }
                val isRawPhoto = bitmapIsRenderedRaw || getDngFile(context, id).exists()
                val bitmapPostMetadata = if (isRawPhoto) {
                    metadata.copy(
                        sharpening = 0f,
                        noiseReduction = 0f,
                        chromaNoiseReduction = 0f
                    )
                } else {
                    metadata
                }
                val bitmapSharpeningValue = if (isRawPhoto) 0f else sharpeningValue ?: 0f
                var gainmapResult: GainmapResult? = preparedGainmapResult
                if (preparedGainmapResult == null) {
                    val gainmapElapsed = measureTimeMillis {
                        gainmapResult = ultraHdrSource?.let {
                            gainmapProducer.build(it, HdrGainmapStrength.coerce(metadata.hdrEffectStrength))
                        }
                    }
                    PLog.d(TAG, "gainmapProducer.build took ${gainmapElapsed}ms, enabled=${gainmapResult != null}")
                } else {
                    PLog.d(TAG, "gainmapProducer.build reused prepared result, enabled=true")
                }

                // 读取照片
                val sourceBitmap = ultraHdrSource
                    ?.takeUnless { it.sourceKind == SourceKind.SDR_BITMAP && metadata.hasEmbeddedGainmap }
                    ?.sdrBase
                val processedBitmap = (sourceBitmap ?: if (metadata.hasAiDenoisedBase && !renderBurstFrameBokeh) {
                    photoProcessor.process(
                        context, id, metadata,
                        sharpeningValue, noiseReductionValue, chromaNoiseReductionValue
                    )
                } else exportInputBitmap?.let {
                    photoProcessor.processBitmap(
                        context = context,
                        photoId = id,
                        input = exportInputBitmap,
                        metadata = bitmapPostMetadata,
                        sharpening = bitmapSharpeningValue,
                        useComputationalAperture = !bitmapComputationalBokehApplied && !renderBurstFrameBokeh,
                        applyLutStack = !bitmapLutApplied,
                    )
                } ?: photoProcessor.process(
                    context, id, metadata,
                    sharpeningValue, noiseReductionValue, chromaNoiseReductionValue
                )) ?: return false
                if (renderBurstFrameBokeh && resources.burstFrameOutput == null) resources.burstFrameOutput = processedBitmap

                PLog.d(
                    TAG,
                    "processedBitmap = ${processedBitmap.colorSpace?.name}, ultraHdrSource=${ultraHdrSource?.sourceKind}, gainmap=${gainmapResult != null}"
                )

                val hdrOutput = sourceBitmap?.let {
                    photoProcessor.applyFrameForHdrOutput(
                        input = it,
                        metadata = metadata,
                        gainmapResult = gainmapResult
                    )
                }
                val outputBitmap = hdrOutput?.bitmap ?: processedBitmap
                val outputGainmapResult = hdrOutput?.gainmapResult ?: gainmapResult
                onProcessedBitmap?.invoke(outputBitmap)

                val videoFile = File(getPhotoDir(context, id), VIDEO_FILE)
                val isLivePhoto = videoFile.exists()

                // 保存到指定目录
                val date = metadata.dateTaken ?: System.currentTimeMillis()

                val lutName =
                    metadata.lutId?.let { ContentRepository.getInstance(context).lutManager.getLutInfo(it)?.getName() }
                var withSuffix = suffix?.let { "_$it" } ?: ""
                lutName?.let {
                    withSuffix += ".$lutName"
                }

                val baseFilename =
                    "PhotonCamera_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(date))}$withSuffix"

                // HeifWriter draws the base bitmap only; it cannot store our RGB auxiliary image.
                if (shouldPreferHeic && !isLivePhoto && !isRawColorGainmap(outputGainmapResult)) {
                    val heicExported = exportEncodedPhotoToMediaStore(
                        context = context,
                        id = id,
                        bitmap = outputBitmap,
                        metadata = metadata,
                        photoQuality = photoQuality,
                        baseFilename = baseFilename,
                        extension = HeicExportEncoder.EXTENSION,
                        mimeType = HeicExportEncoder.MIME_TYPE,
                        gainmapResult = outputGainmapResult,
                        destination = exportDestination,
                        overwriteTargetUri = overwriteTargetUri,
                    )
                    if (heicExported) {
                        if (outputBitmap !== bitmap) outputBitmap.recycle()
                        return true
                    }
                    PLog.w(TAG, "HEIC export unavailable or failed, falling back to JPEG for photo $id")
                }

                val filename = "$baseFilename.jpg"
                val captureInfo = metadata.toCaptureInfo().copy(
                    imageWidth = outputBitmap.width,
                    imageHeight = outputBitmap.height
                )
                val directJpeg = overwriteTargetUri == null && !isLivePhoto &&
                    exportDestination.savePath != PhotoSavePath.EXTERNAL_TREE && Jpeg444ExportEncoder.isSupported
                if (!directJpeg) {
                    var jpegEncoded = false
                    val exportWriteElapsed = measureTimeMillis {
                        jpegEncoded = writeExportJpeg(
                            bitmap = outputBitmap,
                            outputFile = resources.tempExportFile,
                            quality = photoQuality,
                            captureInfo = captureInfo,
                            gainmapResult = if (isLivePhoto) null else outputGainmapResult,
                            preferJpeg444 = shouldPreferJpeg444,
                        )
                    }
                    PLog.d(
                        TAG,
                        "exportPhoto JPEG encode took ${exportWriteElapsed}ms, " +
                            "jpeg444=$shouldPreferJpeg444, success=$jpegEncoded"
                    )
                    if (!jpegEncoded) {
                        if (outputBitmap !== processedBitmap && !outputBitmap.isRecycled) {
                            outputBitmap.recycle()
                        }
                        if (processedBitmap !== bitmap && !processedBitmap.isRecycled) {
                            processedBitmap.recycle()
                        }
                        return false
                    }
                }

                var directBakedPreviewNotified = false
                val uri = if (directJpeg) {
                    exportJpegToMediaStoreDirect(
                        context = context,
                        photoId = id,
                        destination = exportDestination,
                        displayName = filename,
                        dateTaken = date,
                        bitmap = outputBitmap,
                        quality = photoQuality,
                        captureInfo = captureInfo,
                        gainmapResult = outputGainmapResult,
                        use444Base = shouldPreferJpeg444,
                        saveBakedPreview = saveBakedPreview,
                        fallbackFile = resources.tempExportFile,
                        onBakedPreviewSaved = {
                            directBakedPreviewNotified = true
                            onBakedPreviewSaved?.invoke()
                        },
                    )
                } else if (isLivePhoto) {
                    val preferences = exportPreferences ?: ContentRepository.getInstance(context)
                        .userPreferencesRepository.latest()
                    val creator = MotionPhotoWriter.getCreator(context, preferences.livePhotoFormat)
                    val tempMotionPhotoFile = File(context.cacheDir, "temp_motion_${System.nanoTime()}.jpg")
                    val tempMotionVideoFile = if (creator is VivoLivePhotoCreator) {
                        File(context.cacheDir, "${tempMotionPhotoFile.nameWithoutExtension}.mp4")
                    } else null
                    var tempProcessedVideoFile: File? = null
                    try {
                        PLog.d(
                            TAG,
                            "Attempting to create Motion Photo for export: JPEG=${resources.tempExportFile.length()}, Video=${videoFile.length()}"
                        )

                        // 重新从磁盘加载最新元数据，以获取可能刚写回的 presentationTimestampUs
                        val latestMetadata = loadMetadata(context, id) ?: metadata

                        var finalVideoPath = videoFile.absolutePath
                        if (latestMetadata.applyEffectsToVideo && isVideoTransformerExportSupported()) {
                            val lutId = latestMetadata.lutId
                            val colorRecipeParams = latestMetadata.colorRecipeParams
                            PLog.d(TAG, "exportPhoto: applyEffectsToVideo is true. lutId: $lutId, colorRecipe: ${colorRecipeParams != null}")

                            val lutConfig = if (lutId != null) {
                                ContentRepository.getInstance(context).lutManager.loadLut(lutId)
                            } else {
                                null
                            }

                            val processedFile = File(context.cacheDir, "temp_processed_video_${System.nanoTime()}.mp4")
                            val success = applyEffectsToVideoFile(
                                context = context,
                                inputUri = Uri.fromFile(videoFile),
                                outputFile = processedFile,
                                lutConfig = lutConfig,
                                recipeParams = colorRecipeParams
                            )
                            if (success && processedFile.exists() && processedFile.length() > 0) {
                                tempProcessedVideoFile = processedFile
                                finalVideoPath = processedFile.absolutePath
                                PLog.d(TAG, "exportPhoto: Successfully processed video effects. Size: ${processedFile.length()}")
                            } else {
                                processedFile.delete()
                                PLog.e(TAG, "exportPhoto: Failed to apply video effects, falling back to original video")
                            }
                        } else if (latestMetadata.applyEffectsToVideo) {
                            PLog.w(
                                TAG,
                                "exportPhoto: Skipping video effects because Media3 Transformer requires Android 12/API 31"
                            )
                        }

                        val success = MotionPhotoWriter.write(
                            resources.tempExportFile.absolutePath,
                            finalVideoPath,
                            tempMotionPhotoFile.absolutePath,
                            latestMetadata.presentationTimestampUs ?: 0L,
                            livePhotoCreator = creator,
                        )

                        PLog.d(TAG, "MotionPhotoWriter result: $success")
                        val photoExportFile = if (success) {
                            PLog.d(TAG, "Exported Live Photo successfully: ${tempMotionPhotoFile.length()} bytes")
                            tempMotionPhotoFile
                        } else {
                            PLog.w(TAG, "Motion Photo synthesis failed, falling back to JPEG")
                            resources.tempExportFile
                        }

                        val exportedPhotoUri = if (overwriteTargetUri != null) {
                            if (overwriteUriFromFile(context, overwriteTargetUri, photoExportFile)) {
                                overwriteTargetUri
                            } else {
                                null
                            }
                        } else {
                            exportFileToConfiguredPhotoStorage(
                                context = context,
                                destination = exportDestination,
                                collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                                displayName = if (success && creator is GoogleLivePhotoCreator) {
                                    "$baseFilename.${UUID.randomUUID().toString().take(8)}_MP.jpg"
                                } else {
                                    filename
                                },
                                mimeType = "image/jpeg",
                                sourceFile = photoExportFile,
                                dateTaken = date,
                            )
                        }

                        if (overwriteTargetUri == null && success && exportedPhotoUri != null && tempMotionVideoFile?.exists() == true) {
                            exportFileToConfiguredPhotoStorage(
                                context = context,
                                destination = exportDestination,
                                collectionUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                                displayName = "$baseFilename.mp4",
                                mimeType = "video/mp4",
                                sourceFile = tempMotionVideoFile,
                                dateTaken = date,
                            )?.let { videoUri ->
                                updateMetadata(context, id) { current ->
                                    current.copy(exportedUris = current.exportedUris + videoUri.toString())
                                }
                            }
                        }

                        exportedPhotoUri
                    } finally {
                        tempMotionPhotoFile.delete()
                        tempMotionVideoFile?.delete()
                        tempProcessedVideoFile?.delete()
                    }
                } else if (overwriteTargetUri != null) {
                    if (overwriteUriFromFile(context, overwriteTargetUri, resources.tempExportFile)) {
                        overwriteTargetUri
                    } else {
                        null
                    }
                } else {
                    exportFileToConfiguredPhotoStorage(
                        context = context,
                        destination = exportDestination,
                        collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        displayName = filename,
                        mimeType = "image/jpeg",
                        sourceFile = resources.tempExportFile,
                        dateTaken = date,
                    )
                }

                uri?.let {
                    it.lastPathSegment?.takeIf { segment -> segment.isNotBlank() }?.let { systemId ->
                        exportedSystemPhotoIds[id] = systemId
                    }
                    notifySystemGalleryExported(it)
                    if (overwriteTargetUri == null) {
                        if (saveBakedPreview && !directBakedPreviewNotified) {
                            val previewSaved = if (directJpeg) {
                                publishBakedPreviewFromUri(context, id, it)
                            } else {
                                publishBakedPreviewFromFile(context, id, resources.tempExportFile)
                            }
                            if (previewSaved) {
                                onBakedPreviewSaved?.invoke()
                            }
                        }
                        if (deferExportedUriPersist != null) {
                            deferExportedUriPersist.invoke(uri)
                            PLog.d(TAG, "Exported URI deferred to capture metadata save: $uri for photo $id")
                        } else {
                            // Save exported URI to metadata
                            updateMetadata(context, id) { current ->
                                current.copy(
                                    exportedUris = current.exportedUris + uri.toString()
                                )
                            }
                            PLog.d(TAG, "Exported URI saved: $uri for photo $id")
                        }
                    }

                    if (outputBitmap !== processedBitmap && !outputBitmap.isRecycled) {
                        outputBitmap.recycle()
                    }
                    return true
                }

                if (outputBitmap !== processedBitmap && !outputBitmap.isRecycled) {
                    outputBitmap.recycle()
                }
                if (processedBitmap !== bitmap) processedBitmap.recycle()

        return false
    }

    private suspend fun exportBitmapToMediaStore(
        context: Context,
        id: String,
        bitmap: Bitmap,
        metadata: MediaMetadata,
        photoQuality: Int,
        suffix: String?,
        destination: PhotoExportDestination,
        overwriteTargetUri: Uri? = null,
    ): Boolean {
        val tempExportFile = File(context.cacheDir, "temp_export_${System.nanoTime()}.jpg")
        try {
            val date = metadata.dateTaken ?: System.currentTimeMillis()
            val lutName =
                metadata.lutId?.let { ContentRepository.getInstance(context).lutManager.getLutInfo(it)?.getName() }
            var withSuffix = suffix?.let { "_$it" } ?: ""
            lutName?.let { withSuffix += ".$it" }
            val filename =
                "PhotonCamera_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(date))}$withSuffix.jpg"

            FileOutputStream(tempExportFile).use { outputStream ->
                writeFinalJpeg(bitmap, outputStream, photoQuality)
            }
            ExifWriter.writeExif(
                tempExportFile, metadata.toCaptureInfo().copy(
                    imageWidth = bitmap.width,
                    imageHeight = bitmap.height
                )
            )
            val uri = if (overwriteTargetUri != null) {
                if (overwriteUriFromFile(context, overwriteTargetUri, tempExportFile)) {
                    overwriteTargetUri
                } else {
                    null
                }
            } else {
                exportFileToConfiguredPhotoStorage(
                    context = context,
                    destination = destination,
                    collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    displayName = filename,
                    mimeType = "image/jpeg",
                    sourceFile = tempExportFile,
                    dateTaken = date,
                )
            } ?: return false

            uri.lastPathSegment?.takeIf { segment -> segment.isNotBlank() }?.let { systemId ->
                exportedSystemPhotoIds[id] = systemId
            }
            notifySystemGalleryExported(uri)
            if (overwriteTargetUri == null) {
                updateMetadata(context, id) { current ->
                    current.copy(
                        exportedUris = current.exportedUris + uri.toString()
                    )
                }
            }
            PLog.d(TAG, "Exported embedded-gainmap URI saved: $uri for photo $id")
            return true
        } finally {
            tempExportFile.delete()
        }
    }

    private suspend fun exportEncodedPhotoToMediaStore(
        context: Context,
        id: String,
        bitmap: Bitmap,
        metadata: MediaMetadata,
        photoQuality: Int,
        baseFilename: String,
        extension: String,
        mimeType: String,
        gainmapResult: GainmapResult? = null,
        destination: PhotoExportDestination,
        overwriteTargetUri: Uri? = null,
    ): Boolean {
        val tempExportFile = File(context.cacheDir, "temp_export_${System.nanoTime()}.$extension")
        try {
            val captureInfo = metadata.toCaptureInfo().copy(
                imageWidth = bitmap.width,
                imageHeight = bitmap.height
            )
            val exifData = if (mimeType == HeicExportEncoder.MIME_TYPE) {
                ExifWriter.buildExifBlock(context.cacheDir, captureInfo) ?: return false
            } else {
                null
            }
            val encoded = when (mimeType) {
                HeicExportEncoder.MIME_TYPE -> HeicExportEncoder.write(
                    bitmap = bitmap,
                    outputFile = tempExportFile,
                    quality = photoQuality,
                    gainmapResult = gainmapResult,
                    exifData = exifData
                )
                else -> false
            }
            if (!encoded) return false

            val filename = "$baseFilename.$extension"
            val dateTaken = metadata.dateTaken ?: System.currentTimeMillis()
            val uri = if (overwriteTargetUri != null) {
                if (overwriteUriFromFile(context, overwriteTargetUri, tempExportFile)) {
                    overwriteTargetUri
                } else {
                    null
                }
            } else {
                exportFileToConfiguredPhotoStorage(
                    context = context,
                    destination = destination,
                    collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    displayName = filename,
                    mimeType = mimeType,
                    sourceFile = tempExportFile,
                    dateTaken = dateTaken,
                )
            } ?: return false

            uri.lastPathSegment?.takeIf { segment -> segment.isNotBlank() }?.let { systemId ->
                exportedSystemPhotoIds[id] = systemId
            }
            notifySystemGalleryExported(uri)
            if (overwriteTargetUri == null) {
                updateMetadata(context, id) { current ->
                    current.copy(
                        exportedUris = current.exportedUris + uri.toString()
                    )
                }
            }
            PLog.d(TAG, "Exported $mimeType URI saved: $uri for photo $id")
            return true
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to export encoded photo as $mimeType", e)
            return false
        } finally {
            tempExportFile.delete()
        }
    }

    suspend fun exportDng(
        context: Context,
        photoId: String,
        data: ByteArray,
        metadata: MediaMetadata,
    ): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val dateTaken = metadata.dateTaken ?: System.currentTimeMillis()
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                    .format(Date(dateTaken))
                val dngFilename = "PhotonCamera_${timestamp}.dng"
                val destination = resolvePhotoExportDestination(context)
                val uri = exportBytesToConfiguredPhotoStorage(
                    context = context,
                    destination = destination,
                    collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    displayName = dngFilename,
                    mimeType = "image/x-adobe-dng",
                    data = data,
                    dateTaken = dateTaken,
                ) ?: return@withContext false

                PLog.d(TAG, "DNG exported: $uri")

                updateMetadata(context, photoId) { current ->
                    current.copy(
                        exportedUris = current.exportedUris + uri.toString()
                    )
                }
                PLog.d(TAG, "Exported URI saved: $uri")
                true
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to export DNG", e)
                false
            }
        }

    suspend fun exportDng(
        context: Context,
        photoId: String,
        sourceFile: File,
        metadata: MediaMetadata,
    ): Boolean =
        withContext(Dispatchers.IO) {
            try {
                if (!sourceFile.exists() || sourceFile.length() <= 0L) {
                    PLog.w(TAG, "Skipping DNG export because source file is missing or empty: ${sourceFile.absolutePath}")
                    return@withContext false
                }

                val dateTaken = metadata.dateTaken ?: System.currentTimeMillis()
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                    .format(Date(dateTaken))
                val dngFilename = "PhotonCamera_${timestamp}.dng"
                val destination = resolvePhotoExportDestination(context)
                val uri = exportFileToConfiguredPhotoStorage(
                    context = context,
                    destination = destination,
                    collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    displayName = dngFilename,
                    mimeType = "image/x-adobe-dng",
                    sourceFile = sourceFile,
                    dateTaken = dateTaken,
                ) ?: return@withContext false

                PLog.d(TAG, "DNG exported from file: $uri")

                updateMetadata(context, photoId) { current ->
                    current.copy(
                        exportedUris = current.exportedUris + uri.toString()
                    )
                }
                PLog.d(TAG, "Exported URI saved: $uri")
                true
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to export DNG", e)
                false
            }
        }

    suspend fun preparePhoto(
        context: Context,
        metadata: MediaMetadata,
        captureResult: CaptureResult?,
        thumbnail: Bitmap?,
        useLivePhoto: Boolean,
        superResolutionScale: Float,
        includeCropRegionInOutputSize: Boolean = true,
        photoId: String? = null,
        outputDimensionsFinal: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        try {
            val photoId = photoId ?: UUID.randomUUID().toString()
            val photoDir = GalleryPhotoDirectories.create(context, photoId)
            val photoFile = File(photoDir, PHOTO_FILE)
            val videoFile = File(photoDir, VIDEO_FILE)
            val thumbnailFile = File(photoDir, THUMBNAIL_FILE)

            val metadataWithInfo = if (outputDimensionsFinal) {
                metadata.copy(cropRegion = null)
            } else {
                var cropRegion = resolveCaptureCropRegion(
                    captureResult = captureResult,
                    imageWidth = metadata.width,
                    imageHeight = metadata.height
                )
                if (includeCropRegionInOutputSize) {
                    PLog.i(
                        TAG,
                        "RAW_CROP_TRACE stage=PREPARE_RESULT image=${metadata.width}x${metadata.height} " +
                            "scalerCrop=${captureResult?.get(CaptureResult.SCALER_CROP_REGION)} " +
                            "zoomRatio=${captureResult?.get(CaptureResult.CONTROL_ZOOM_RATIO)} " +
                            "distortionMode=${captureResult?.get(CaptureResult.DISTORTION_CORRECTION_MODE)} " +
                            "legacyDerivedCrop=$cropRegion"
                    )
                }
                if (superResolutionScale > 1.0f && cropRegion != null) {
                    cropRegion = Rect(
                        (cropRegion.left * superResolutionScale).roundToInt(),
                        (cropRegion.top * superResolutionScale).roundToInt(),
                        (cropRegion.right * superResolutionScale).roundToInt(),
                        (cropRegion.bottom * superResolutionScale).roundToInt()
                    )
                }
                if (cropRegion != null && !includeCropRegionInOutputSize) {
                    PLog.d(TAG, "Ignoring capture crop region for output sizing: $cropRegion")
                }
                val effectiveCropRegion = cropRegion?.takeIf { includeCropRegionInOutputSize }
                val dimensions = BitmapUtils.calculateProcessedRect(
                    metadata.width,
                    metadata.height,
                    metadata.ratio,
                    effectiveCropRegion,
                    metadata.rotation
                )
                metadata.copy(
                    width = dimensions.width(),
                    height = dimensions.height(),
                    cropRegion = effectiveCropRegion,
                )
            }
            val photoCreated = photoFile.createNewFile()
            var videoCreated = false
            var metadataSaved = false
            try {
                if (!photoCreated && !photoFile.isFile) {
                    throw IOException("Invalid gallery photo file: ${photoFile.absolutePath}")
                }
                if (useLivePhoto) {
                    videoCreated = videoFile.createNewFile()
                    if (!videoCreated && !videoFile.isFile) {
                        throw IOException("Invalid gallery video file: ${videoFile.absolutePath}")
                    }
                }
                metadataSaved = saveMetadata(context, photoId, metadataWithInfo)
                if (!metadataSaved) return@withContext null
            } finally {
                if (!metadataSaved) {
                    if (videoCreated) videoFile.delete()
                    if (photoCreated) photoFile.delete()
                }
            }
            val photoUri = Uri.fromFile(photoFile)
            val thumbnailUri = Uri.fromFile(thumbnailFile)
            _processingPhotos.update { current ->
                val pending = current[photoId] ?: return@update current
                if (pending.photo.uri == photoUri) return@update current
                current + (photoId to pending.copy(
                    photo = pending.photo.copy(uri = photoUri, thumbnailUri = thumbnailUri)
                ))
            }

            // The preview bitmap is the UI placeholder shown while the final image is being
            // processed. For flash captures it must not participate in RAW scene exposure,
            // but it should still be published immediately and replaced by the rendered result.
            if (thumbnail != null && !thumbnail.isRecycled) {
                generateThumbnail(thumbnail, thumbnailFile)
                if (thumbnailFile.length() > 0L) notifyPreparedPhotoThumbnail(photoId)
            } else {
                PLog.d(TAG, "Thumbnail unavailable: $thumbnail")
            }
            photoId
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            PLog.e(TAG, "Failed to prepare photo", e)
            null
        }
    }

    private fun resolveCaptureCropRegion(
        captureResult: CaptureResult?,
        imageWidth: Int,
        imageHeight: Int
    ): Rect? {
        if (captureResult == null) return null

        val scalerCropRegion = captureResult.get(CaptureResult.SCALER_CROP_REGION)
        val zoomRatio = captureResult.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: 1f
        if (zoomRatio <= 1f) {
            return scalerCropRegion
        }

        // CONTROL_ZOOM_RATIO keeps SCALER_CROP_REGION at active-array size. RAW output still
        // needs an equivalent crop region so the software demosaic path matches the preview FOV.
        val baseRegion = scalerCropRegion ?: Rect(
            0,
            0,
            imageWidth.coerceAtLeast(1),
            imageHeight.coerceAtLeast(1)
        )
        if (baseRegion.width() <= 0 || baseRegion.height() <= 0) return scalerCropRegion

        val cropWidth = (baseRegion.width() / zoomRatio).roundToInt().coerceAtLeast(1)
        val cropHeight = (baseRegion.height() / zoomRatio).roundToInt().coerceAtLeast(1)
        val cropLeft = baseRegion.left + (baseRegion.width() - cropWidth) / 2
        val cropTop = baseRegion.top + (baseRegion.height() - cropHeight) / 2
        return Rect(
            cropLeft,
            cropTop,
            cropLeft + cropWidth,
            cropTop + cropHeight
        )
    }

    private fun Rect.hasSameBounds(other: Rect): Boolean {
        return left == other.left && top == other.top && right == other.right && bottom == other.bottom
    }

    suspend fun saveVideo(
        context: Context,
        photoId: String,
        livePhotoVideoDeferred: Deferred<Pair<File, Long>?>? = null
    ) {
        val photoDir = getPhotoDir(context, photoId)
        val videoFile = File(photoDir, VIDEO_FILE)
        val livePhotoResult = livePhotoVideoDeferred?.await()
        livePhotoResult?.first?.let { cacheVideoFile ->
            if (cacheVideoFile.exists()) {
                try {
                    if (!photoDir.isDirectory) throw IOException("Gallery photo directory unavailable: $photoDir")
                    cacheVideoFile.copyTo(videoFile, overwrite = true)
                    cacheVideoFile.delete()

                    // 更新元数据以包含时间戳
                    val currentMeta = loadMetadata(context, photoId) ?: return
                    saveMetadata(context, photoId, currentMeta.copy(presentationTimestampUs = livePhotoResult.second))
                } catch (e: Exception) {
                    PLog.e(TAG, "Failed to move video file", e)
                }
                PLog.d(TAG, "Motion Photo synthesized for $photoId with TS: ${livePhotoResult.second}")
            }
        }
    }

    suspend fun saveBokehPhoto(
        context: Context,
        photoId: String,
        bitmap: Bitmap,
        metadata: MediaMetadata,
        forEdit: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        val bokehFile = if (forEdit) getEditBokehFile(context, photoId, metadata.bokehDepthModel)
            else getBokehFile(context, photoId, metadata.bokehDepthModel)
        val directory = checkNotNull(bokehFile.parentFile)
        if (forEdit && !directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Failed to create bokeh preview directory for $photoId")
        }
        // Detail previews can read this file while capture post-processing continues.
        val tempFile = File.createTempFile("bokeh_", ".jpg", directory)
        try {
            val compressionStartedAt = SystemClock.elapsedRealtime()
            val written = FileOutputStream(tempFile).use { outputStream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, outputStream)
            }
            if (!written) throw IOException("Failed to encode bokeh JPEG for $photoId")
            val compressedAt = SystemClock.elapsedRealtime()
            ExifInterface(tempFile).apply {
                setAttribute(ExifInterface.TAG_USER_COMMENT, bokehRenderKey(metadata))
                saveAttributes()
            }
            currentCoroutineContext().ensureActive()
            if (!tempFile.renameTo(bokehFile)) {
                throw IOException("Failed to publish bokeh JPEG for $photoId")
            }
            if (forEdit) {
                PLog.d(TAG, "Bokeh edit cache written: model=${metadata.bokehDepthModel} photo=$photoId " +
                    "jpeg=${compressedAt - compressionStartedAt}ms exifAndPublish=${SystemClock.elapsedRealtime() - compressedAt}ms")
            }
        } finally {
            tempFile.delete()
        }
    }

    private suspend fun renderAndSaveBokehPhoto(
        context: Context,
        photoId: String?,
        metadata: MediaMetadata,
        bitmap: Bitmap,
        forEdit: Boolean = false,
    ): Bitmap {
        val aperture = metadata.computationalAperture ?: 0f
        if (aperture <= 0f) {
            if (photoId != null) deleteBokehFiles(context, photoId)
            return bitmap
        }
        val focusPointX = metadata.focusPointX
        val focusPointY = metadata.focusPointY
        val renderStartedAt = SystemClock.elapsedRealtime()
        val bokeh = ContentRepository.getInstance(context).depthBokehProcessor.applyHighQualityBokeh(
            context,
            photoId,
            bitmap,
            focusPointX,
            focusPointY,
            aperture,
            BokehStyle.fromPersistedName(metadata.computationalBokehStyle),
            depthModel = metadata.bokehDepthModel,
        )
        if (forEdit) {
            PLog.d(TAG, "Bokeh edit render finished: model=${metadata.bokehDepthModel} photo=$photoId " +
                "render=${SystemClock.elapsedRealtime() - renderStartedAt}ms output=${bokeh !== bitmap}")
        }
        if (photoId == null || bokeh === bitmap) return bokeh
        try {
            saveBokehPhoto(context, photoId, bokeh, metadata, forEdit)
        } catch (error: Throwable) {
            if (bokeh !== bitmap) bokeh.recycle()
            throw error
        }
        return bokeh
    }

    private suspend fun finishBokehCapture(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        bitmap: Bitmap,
        photoProcessor: PhotoProcessor,
        shouldAutoSave: Boolean,
        photoQuality: Int,
        retainInternalPhoto: Boolean = true,
        suffix: String? = null,
    ) {
        val bokehBitmap = renderAndSaveBokehPhoto(context, photoId, metadata, bitmap)
        var hdrSource: GainmapSourceSet? = null
        var gainmapResult: GainmapResult? = null
        try {
            val sharpening = metadata.sharpening ?: 0f
            hdrSource = photoProcessor.prepareUltraHdrSourceFromProcessedSdr(
                context, photoId, bokehBitmap, metadata, sharpening,
            )
            gainmapResult = hdrSource?.let {
                gainmapProducer.build(it, HdrGainmapStrength.coerce(metadata.hdrEffectStrength))
            }
            if (retainInternalPhoto) {
                buildDetailHdrCache(
                    context = context,
                    photoId = photoId,
                    metadata = metadata,
                    sharpening = sharpening,
                    preparedUltraHdrSource = hdrSource,
                    preparedGainmapResult = gainmapResult,
                )
                updateThumbnail(context, photoId, photoProcessor, metadata, bokehBitmap)
            }
            if (shouldAutoSave || !retainInternalPhoto) {
                exportPhoto(
                    context = context,
                    id = photoId,
                    bitmap = bokehBitmap,
                    photoProcessor = photoProcessor,
                    metadata = metadata,
                    sharpeningValue = sharpening,
                    noiseReductionValue = metadata.noiseReduction ?: 0f,
                    chromaNoiseReductionValue = metadata.chromaNoiseReduction ?: 0f,
                    photoQuality = photoQuality,
                    suffix = suffix,
                    preparedUltraHdrSource = hdrSource,
                    preparedGainmapResult = gainmapResult,
                    bitmapComputationalBokehApplied = true,
                )
            }
        } finally {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                gainmapResult?.gainmap?.gainmapContents?.let { contents ->
                    if (!contents.isRecycled) contents.recycle()
                }
            }
            hdrSource?.sdrBase?.takeIf { it !== bitmap && it !== bokehBitmap && !it.isRecycled }?.recycle()
            if (bokehBitmap !== bitmap && !bokehBitmap.isRecycled) bokehBitmap.recycle()
        }
    }

    suspend fun generateBokehPhoto(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        bitmap: Bitmap,
        forEdit: Boolean = false,
    ): Boolean {
        val bokeh = renderAndSaveBokehPhoto(context, photoId, metadata, bitmap, forEdit)
        if (bokeh === bitmap) return false
        if (!bokeh.isRecycled) bokeh.recycle()
        return true
    }

    suspend fun saveYuvPhoto(
        context: Context,
        photoId: String,
        image: SafeImage,
        rotation: Int,
        aspectRatio: AspectRatio,
        shouldAutoSave: Boolean = true,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int = 95,
        retainInternalPhoto: Boolean = true,
    ): Boolean = withContext(Dispatchers.IO) {
        beginHdrWork(photoId)
        var previewBitmap: Bitmap? = null
        var bokehBitmap: Bitmap? = null
        var preparedUltraHdrSource: GainmapSourceSet? = null
        try {
            val photoDir = getPhotoDir(context, photoId)

            deleteDeprecatedJxlStorage(photoDir)

            val metadata = loadMetadata(context, photoId) ?: return@withContext false

            PLog.d(TAG, "saveYuvPhoto: ${metadata.width} ${metadata.height} ${metadata.colorSpace.name}")

            var processedPreview: Bitmap? = null
            val nativeProcessElapsed = measureTimeMillis {
                processedPreview = image.use {
                    YuvProcessor.processAndToBitmap(it.image, aspectRatio, rotation)
                }
            }
            PLog.d(TAG, "saveYuvPhoto processAndToBitmap took ${nativeProcessElapsed}ms, success=${processedPreview != null}")

            previewBitmap = processedPreview ?: return@withContext false

            if (metadata.isMirrored) {
                val sourcePreview = checkNotNull(previewBitmap)
                val mirroredPreview = BitmapUtils.flipHorizontal(sourcePreview)
                if (mirroredPreview !== sourcePreview && !sourcePreview.isRecycled) {
                    sourcePreview.recycle()
                }
                previewBitmap = mirroredPreview
            }

            if (retainInternalPhoto) {
                val originalFile = writeInternalOriginalPhoto(photoDir, checkNotNull(previewBitmap), photoQuality)
                    ?: return@withContext false
                PLog.d(TAG, "saveYuvPhoto internal original saved=${originalFile.name}")
                markProcessingPhotoDisplayReady(photoId, originalFile, metadata)
            }
            bokehBitmap = renderAndSaveBokehPhoto(context, photoId, metadata, checkNotNull(previewBitmap))

            preparedUltraHdrSource = photoProcessor.prepareUltraHdrSourceFromProcessedSdr(
                context = context,
                photoId = photoId,
                processedSdr = checkNotNull(bokehBitmap),
                metadata = metadata,
                sharpening = sharpeningValue,
            )
            val preparedGainmapResult = preparedUltraHdrSource?.let { source ->
                gainmapProducer.build(source, HdrGainmapStrength.coerce(metadata.hdrEffectStrength))
            }
            if (retainInternalPhoto) {
                if (preparedUltraHdrSource != null) {
                    PLog.d(TAG, "saveYuvPhoto reusing one in-memory bokeh/HDR source: $photoId")
                    buildDetailHdrCache(
                        context = context,
                        photoId = photoId,
                        metadata = metadata,
                        sharpening = sharpeningValue,
                        noiseReduction = noiseReductionValue,
                        chromaNoiseReduction = chromaNoiseReductionValue,
                        preparedUltraHdrSource = preparedUltraHdrSource,
                        preparedGainmapResult = preparedGainmapResult,
                    )
                } else {
                    deleteDetailHdrFile(context, photoId)
                }
                if ((metadata.computationalAperture ?: 0f) > 0f) {
                    updateThumbnail(context, photoId, photoProcessor, metadata, bokehBitmap)
                }
            }
            val exported = if (shouldAutoSave || !retainInternalPhoto) {
                exportPhoto(
                    context = context,
                    id = photoId,
                    bitmap = bokehBitmap,
                    photoProcessor = photoProcessor,
                    metadata = metadata,
                    sharpeningValue = sharpeningValue,
                    noiseReductionValue = noiseReductionValue,
                    chromaNoiseReductionValue = chromaNoiseReductionValue,
                    photoQuality = photoQuality,
                    preparedUltraHdrSource = preparedUltraHdrSource,
                    preparedGainmapResult = preparedGainmapResult,
                    bitmapComputationalBokehApplied = true,
                )
            } else {
                true
            }
            if (retainInternalPhoto) true else exported
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to savePhoto", e)
            false
        } finally {
            preparedUltraHdrSource?.referenceBitmap?.let { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            preparedUltraHdrSource?.lutLuminanceGainMap?.bitmap?.let { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            preparedUltraHdrSource?.sdrBase?.let { bitmap ->
                if (bitmap !== bokehBitmap && bitmap !== previewBitmap && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
            bokehBitmap?.let { bitmap ->
                if (bitmap !== previewBitmap && !bitmap.isRecycled) bitmap.recycle()
            }
            previewBitmap?.let { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
            endHdrWork(photoId)
        }
    }

    suspend fun saveRawPhoto(
        context: Context,
        photoId: String,
        image: SafeImage,
        thumbnail: Bitmap?,
        rotation: Int,
        aspectRatio: AspectRatio,
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult?,
        shouldAutoSave: Boolean = true,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int = 95,
        exposureBias: Float? = null,
        captureExposureCompensationEv: Float = 0f,
        exportDngWithRawExport: Boolean = false,
        retainInternalRaw: Boolean = true,
        retainInternalPhoto: Boolean = true,
        rawNoiseProfileId: String? = null,
        imagingTuningJson: String? = null,
    ): Boolean = withContext(Dispatchers.IO + DngCaptureDiagnostics.context(photoId)) {
        val diagnostics = DngCaptureDiagnostics.currentContext()
        rawDngWriteSlots.acquire()
        val resources = SaveRawPhotoResources()
        DngCaptureDiagnostics.put("pipeline", "SINGLE_FRAME_RAW")
        DngCaptureDiagnostics.put("capture.sourceSize", "${image.width}x${image.height}")
        DngCaptureDiagnostics.put("capture.rotation", rotation)
        DngCaptureDiagnostics.put("capture.frameCount", 1)
        try {
            saveRawPhotoBody(
                resources = resources,
                diagnostics = diagnostics,
                context = context,
                photoId = photoId,
                image = image,
                thumbnail = thumbnail,
                rotation = rotation,
                aspectRatio = aspectRatio,
                characteristics = characteristics,
                captureResult = captureResult,
                shouldAutoSave = shouldAutoSave || !retainInternalPhoto,
                photoProcessor = photoProcessor,
                sharpeningValue = sharpeningValue,
                noiseReductionValue = noiseReductionValue,
                chromaNoiseReductionValue = chromaNoiseReductionValue,
                photoQuality = photoQuality,
                exposureBias = exposureBias,
                captureExposureCompensationEv = captureExposureCompensationEv,
                exportDngWithRawExport = exportDngWithRawExport,
                retainInternalRaw = retainInternalPhoto && retainInternalRaw,
                retainInternalPhoto = retainInternalPhoto,
                rawNoiseProfileId = rawNoiseProfileId,
                imagingTuningJson = imagingTuningJson,
            )
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to savePhoto", e)
            false
        } finally {
            releaseSaveRawPhotoResources(photoId, image, resources)
        }
    }

    private class SaveRawPhotoResources(
        var ownsDngWriteSlot: Boolean = true,
        var rawBufferToRelease: ByteBuffer? = null,
        var preparedDemosaicSourceToRelease: GpuDemosaicedRawSource? = null,
        var singleRawUngradedGpuSourceToRelease: com.hinnka.mycamera.raw.GpuSdrTextureSource? = null,
        var hdrSidecarTexture: RawHdrSidecarTexture? = null,
        var pendingInternalToRelease: PendingInternalBitmap? = null,
    )

    private suspend fun releaseSaveRawPhotoResources(
        photoId: String,
        image: SafeImage,
        resources: SaveRawPhotoResources,
    ) {
        try {
            withContext(NonCancellable) {
                releaseProcessingRawHdrSidecar(photoId, resources.hdrSidecarTexture)
                releasePendingInternalBitmap(photoId, resources.pendingInternalToRelease)
                RawDemosaicProcessor.getInstance().releaseGpuSdrTextureSource(resources.singleRawUngradedGpuSourceToRelease)
                RawDemosaicProcessor.getInstance().releaseGpuDemosaicedRawSource(resources.preparedDemosaicSourceToRelease)
            }
        } finally {
            image.close()
            LargeDirectBuffer.free(resources.rawBufferToRelease)
            if (resources.ownsDngWriteSlot) rawDngWriteSlots.release()
        }
    }

    private suspend fun saveRawPhotoBody(
        resources: SaveRawPhotoResources,
        diagnostics: CoroutineContext,
        context: Context,
        photoId: String,
        image: SafeImage,
        thumbnail: Bitmap?,
        rotation: Int,
        aspectRatio: AspectRatio,
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult?,
        shouldAutoSave: Boolean,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int,
        exposureBias: Float?,
        captureExposureCompensationEv: Float,
        exportDngWithRawExport: Boolean,
        retainInternalRaw: Boolean,
        retainInternalPhoto: Boolean,
        rawNoiseProfileId: String?,
        imagingTuningJson: String?,
    ): Boolean {
            val photoDir = getPhotoDir(context, photoId)

            // 预先准备所有文件路径
            val photoFile = File(photoDir, PHOTO_FILE)
            val dngFile = File(photoDir, DNG_FILE)
            val tempDngFile = File(photoDir, "temp.dng")
            val tempFile = File(photoDir, "temp.jpg")

            val metadata = loadMetadata(context, photoId)
            if (metadata == null) {
                PLog.e(TAG, "saveRawPhoto aborted: metadata unavailable for $photoId")
                image.close()
                return false
            }

            val resolvedCaptureResult = captureResult
            DngCaptureDiagnostics.put("capture.cameraId", metadata.cameraId)
            if (resolvedCaptureResult == null) {
                PLog.e(TAG, "saveRawPhoto aborted: captureResult unavailable for $photoId")
                image.close()
                return false
            }
            val mainFlashFired = didMainFlashFire(resolvedCaptureResult)
            val dngThumbnail = thumbnail.takeUnless { mainFlashFired }
            val sourceRawWidth = image.width
            val sourceRawHeight = image.height
            if (mainFlashFired && thumbnail != null) {
                PLog.i(
                    TAG,
                    "RAW flash capture: ignoring the unflashed preview thumbnail for " +
                        "DNG embedding and capture-scene exposure estimation"
                )
            }

            val captureInfo = metadata.toCaptureInfo()
            val configuredCfa = RawCfaCorrection.patternFromMode(metadata.rawCfaCorrectionMode)
            val physicalRawCrop = RawProcessor.resolveCameraRawPhysicalCrop(
                width = sourceRawWidth,
                height = sourceRawHeight,
                characteristics = characteristics,
                captureResult = resolvedCaptureResult,
                cfaPeriod = configuredCfa?.let { RawCfaCorrection.repeatPatternDim(it)[0] } ?: 2,
            )
            val rawWidth = physicalRawCrop.width
            val rawHeight = physicalRawCrop.height
            val rawDngDefaultCrop = physicalRawCrop.outputBounds
            val blackBorderDefaultCrop = RawDefaultCropOverride.resolveRawBlackBorderDefaultCrop(
                width = rawWidth,
                height = rawHeight,
                rawBlackBorderCrop = metadata.rawBlackBorderCrop,
                metadataDefaultCrop = rawDngDefaultCrop,
            ) ?: rawDngDefaultCrop
            val processingRawBounds = RawDefaultCropOverride.resolveOutputSourceBounds(
                width = rawWidth,
                height = rawHeight,
                aspectRatio = aspectRatio,
                // CaptureResult's zoom crop has already been physically removed above.
                userCrop = null,
                metadataDefaultCrop = blackBorderDefaultCrop,
            )
            val captureProperties = RawDigitalZoomResampling.resolveCaptureProperties(
                metadata.customProperties, physicalRawCrop, metadata.rawBlackBorderCrop,
            )
            var updatedMetadata: MediaMetadata = metadata.copy(
                cropRegion = null,
                customProperties = if (imagingTuningJson == null) captureProperties else RawMgcTuningSnr.write(
                    captureProperties,
                    sharpen = null,
                    denoise = null,
                    imagingTuningJson = imagingTuningJson,
                ),
            )
            val rawSharpening = updatedMetadata.sharpening
                ?: RawSharpeningDefaults.normalize(sharpeningValue)
            val rawNoiseReduction = resolveNoiseReduction(updatedMetadata, noiseReductionValue)
            val rawChromaNoiseReduction = updatedMetadata.chromaNoiseReduction
                ?: ChromaDenoiseDefaults.forRawCapture(chromaNoiseReductionValue)
            val captureImagingTuning = imagingTuningJson?.let { json ->
                runCatching { RawTuningImagingCodec.parse(json) }.getOrElse { error ->
                    PLog.w(TAG, "Failed to read the capture imaging tuning", error)
                    null
                }
            }
            val sourceRawMetadata = RawMetadata.create(
                width = sourceRawWidth,
                height = sourceRawHeight,
                characteristics = characteristics,
                captureResult = resolvedCaptureResult,
                userExposureBias = exposureBias,
                captureExposureCompensationEv = captureExposureCompensationEv,
                sourceFormat = image.sourceFormat,
            ).let(physicalRawCrop::rebase).copy(
                exposureCompensation = captureExposureCompensationEv,
                photonImagingTuning = captureImagingTuning,
            )
            val rawBuffer = image.use {
                RawProcessor.copyRawSensorImageToContiguousBuffer(
                    image = image,
                    sourceBounds = physicalRawCrop.sourceBounds,
                )
            } ?: return false
            resources.rawBufferToRelease = rawBuffer
            val processor = RawDemosaicProcessor.getInstance()
            val profileOptions = rawDngProfilePreparationOptions(
                context = context,
                metadata = metadata,
                width = rawWidth,
                height = rawHeight,
                defaultCrop = processingRawBounds,
                cropRegion = null,
                aspectRatio = aspectRatio,
                rotation = rotation,
                capturePreviewThumbnail = dngThumbnail,
                viewfinderMirroredHorizontally = characteristics.get(
                    CameraCharacteristics.LENS_FACING,
                ) == CameraCharacteristics.LENS_FACING_FRONT,
                viewfinderPreviewToCaptureRotationDegrees =
                    viewfinderPreviewToCaptureRotationDegrees(rotation, characteristics),
            )
            val preparedProfile = RawProcessor.prepareRawDngProfile(
                rawBuffer = rawBuffer,
                width = rawWidth,
                height = rawHeight,
                characteristics = characteristics,
                captureResult = resolvedCaptureResult,
                captureExposureCompensationEv = captureExposureCompensationEv,
                cfaPattern = sourceRawMetadata.cfaPattern,
                blackLevel = sourceRawMetadata.blackLevel,
                whiteLevel = sourceRawMetadata.whiteLevel.toInt(),
                valueDomain = RawProcessor.RawBufferValueDomain.SENSOR,
                blackLevelMode = metadata.rawBlackLevelMode,
                customBlackLevel = metadata.rawCustomBlackLevel,
                whiteLevelMode = metadata.rawWhiteLevelMode,
                customWhiteLevel = metadata.rawCustomWhiteLevel,
                cfaCorrectionMode = metadata.rawCfaCorrectionMode,
                options = profileOptions,
                defaultCrop = processingRawBounds,
                physicalRawCrop = physicalRawCrop,
                imagingTuning = captureImagingTuning,
            ) ?: return false
            resources.preparedDemosaicSourceToRelease = preparedProfile.gpuDemosaicedRawSource
            updatedMetadata = updatedMetadata.copy(
                customProperties = RawPhotonHdrMetadata.write(
                    updatedMetadata.customProperties,
                    preparedProfile.hdrRatio,
                    preparedProfile.finalShortGain,
                ),
            )

            val jpegRenderSettings = resolveRawJpegRenderSettings(
                context,
                updatedMetadata,
                capturedNoiseProfileId = rawNoiseProfileId,
            )
            val shouldExportDng = shouldAutoSave && exportDngWithRawExport
            val shouldProduceDng = retainInternalRaw || shouldExportDng
            val targetDngFile = if (retainInternalRaw) dngFile else File(photoDir, "temp_export_raw.dng")
            val fallbackDngFile = if (retainInternalRaw) dngFile else File(photoDir, "temp_render_raw.dng")
            var singleRawDngPreview: SuperResolutionDngWriter.EncodedDngPreview? = null
            var singleRawUngradedGpuSource: com.hinnka.mycamera.raw.GpuSdrTextureSource? = null
            var singleRawUngradedPendingBitmap: PendingInternalBitmap? = null
            suspend fun persistDng(outputDngFile: File = targetDngFile): Boolean {
                return try {
                    val originalWasMissing = retainInternalPhoto && (!photoFile.exists() || photoFile.length() == 0L)
                    var requestedOriginalWithDng = false
                    val previewForDng = singleRawDngPreview ?: singleRawUngradedGpuSource?.let { source ->
                        singleRawUngradedGpuSource = null
                        val originalOutput = photoFile.takeIf { originalWasMissing && !updatedMetadata.isMirrored }
                        requestedOriginalWithDng = originalOutput != null
                        processor.materializeGpuSdrTextureToDngPreview(
                            source = source,
                            rotationDegrees = rotation,
                            originalJpegOutputFile = originalOutput,
                            originalQuality = photoQuality,
                        )
                    } ?: singleRawUngradedPendingBitmap?.let { pending ->
                        singleRawUngradedPendingBitmap = null
                        val originalOutput = photoFile.takeIf { originalWasMissing }
                        requestedOriginalWithDng = originalOutput != null
                        try {
                            synchronized(pending.lock) {
                                if (!pending.recycled && !pending.bitmap.isRecycled) {
                                    SuperResolutionDngWriter.buildSensorOrientedPreviewJpeg(
                                        displayBitmap = pending.bitmap,
                                        rotationDegrees = rotation,
                                        originalJpegOutputFile = originalOutput,
                                        originalQuality = photoQuality,
                                    )
                                } else {
                                    null
                                }
                            }
                        } finally {
                            releasePendingInternalBitmap(photoId, pending)
                        }
                    }
                    if (requestedOriginalWithDng && photoFile.exists() && photoFile.length() > 0L) {
                        updateMetadata(context.applicationContext, photoId) { current ->
                            RawHdrSidecarStore.recordOriginalSource(photoFile, current, jpegRenderSettings)
                        }
                        PLog.i(
                            TAG,
                            "RAW output schedule stage=ORIGINAL_JPEG_PUBLISHED_WITH_DNG photo=$photoId bytes=${photoFile.length()}",
                        )
                    }
                    val written = FileOutputStream(tempDngFile).use { outputStream ->
                        RawProcessor.saveRawBufferToDng(
                            rawBuffer = rawBuffer.duplicate(),
                            width = rawWidth,
                            height = rawHeight,
                            characteristics = characteristics,
                            captureResult = resolvedCaptureResult,
                            outputStream = outputStream,
                            rotation = rotation,
                            thumbnail = dngThumbnail,
                            encodedPreview = previewForDng,
                            cfaPattern = sourceRawMetadata.cfaPattern,
                            blackLevel = sourceRawMetadata.blackLevel,
                            whiteLevel = sourceRawMetadata.whiteLevel.toInt(),
                            valueDomain = RawProcessor.RawBufferValueDomain.SENSOR,
                            blackLevelMode = metadata.rawBlackLevelMode,
                            customBlackLevel = metadata.rawCustomBlackLevel,
                            whiteLevelMode = metadata.rawWhiteLevelMode,
                            customWhiteLevel = metadata.rawCustomWhiteLevel,
                            cfaCorrectionMode = metadata.rawCfaCorrectionMode,
                            effectiveFocalLengthMm = captureInfo.focalLength,
                            effectiveFocalLength35mm = captureInfo.focalLength35mm,
                            captureInfo = captureInfo,
                            dngProfilePreparationOptions = profileOptions,
                            defaultCrop = processingRawBounds,
                            preparedDngProfile = preparedProfile,
                            physicalRawCrop = physicalRawCrop,
                        )
                    }
                    if (!written || tempDngFile.length() <= 0L) return false
                    patchSavedDngCorrections(tempDngFile, metadata)
                    if (!tempDngFile.renameTo(outputDngFile)) {
                        throw IOException("Failed to publish capture DNG for $photoId")
                    }
                    true
                } catch (e: OutOfMemoryError) {
                    PLog.e(TAG, "RAW DNG allocation failed for photo $photoId", e)
                    false
                } finally {
                    tempDngFile.delete()
                }
            }

            val inlineLutStack = resolveInlineRawLutStack(
                context = context,
                photoProcessor = photoProcessor,
                metadata = updatedMetadata,
                shouldAutoSave = shouldAutoSave,
            )
            suspend fun renderPersistedDng(sourceDngFile: File = fallbackDngFile) = processor.processForHdrSources(
                context,
                sourceDngFile.absolutePath,
                includeHdrReference = updatedMetadata.manualHdrEffectEnabled && shouldAutoSave,
                includeHdrSidecar = updatedMetadata.manualHdrEffectEnabled && supportsRawHdrSidecar(updatedMetadata),
                photonHdrRatio = preparedProfile.hdrRatio,
                photonSourceToShortGain = preparedProfile.finalShortGain,
                aspectRatio = aspectRatio,
                cropRegion = null,
                rotation = rotation,
                exposureBias = exposureBias ?: 0f,
                rawExposureCompensation = updatedMetadata.rawExposureCompensation ?: 0f,
                rawAutoExposure = updatedMetadata.rawAutoExposure == true,
                rawMeteringMode = updatedMetadata.rawMeteringModeOverride,
                capturedRawMeteringMode = updatedMetadata.capturedRawMeteringMode,
                rawHighlightsAdjustment = updatedMetadata.rawHighlightsAdjustment ?: 0f,
                rawShadowsAdjustment = updatedMetadata.rawShadowsAdjustment ?: 0f,
                rawBlackPointCorrection = updatedMetadata.rawBlackPointCorrection ?: 0f,
                rawWhitePointCorrection = updatedMetadata.rawWhitePointCorrection ?: 0f,
                applyLensShadingCorrection = jpegRenderSettings.applyLensShadingCorrection,
                mgcTuningSnr = RawMgcTuningSnr.read(updatedMetadata.customProperties),
                rawBlackLevelMode = updatedMetadata.rawBlackLevelMode,
                rawCustomBlackLevel = updatedMetadata.rawCustomBlackLevel,
                rawWhiteLevelMode = updatedMetadata.rawWhiteLevelMode,
                rawCustomWhiteLevel = updatedMetadata.rawCustomWhiteLevel,
                sharpeningValue = rawSharpening,
                denoiseValue = rawNoiseReduction,
                chromaDenoiseValue = rawChromaNoiseReduction,
                rawDcpId = updatedMetadata.rawDcpId,
                rawCalibrationDcpId = updatedMetadata.rawCalibrationDcpId,
                rawEmbeddedDngProfileId = updatedMetadata.rawEmbeddedDngProfileId,
                rawNoiseProfileId = jpegRenderSettings.rawNoiseProfileId,
                rawHncsProfileId = updatedMetadata.rawHncsProfileId,
                rawHncsRenderIntent = updatedMetadata.rawHncsRenderIntent,
                rawHncsFilmCurveMode = updatedMetadata.rawHncsFilmCurveMode,
                rawRenderingEngine = updatedMetadata.rawRenderingEngine,
                rawToneMappingParameters = updatedMetadata.rawToneMappingParameters,
                rawCfaCorrectionMode = updatedMetadata.rawCfaCorrectionMode,
                rawBlackBorderCrop = updatedMetadata.rawBlackBorderCrop,
                rawOutputScale = RawOutputScaling.read(updatedMetadata.customProperties),
                rawOutputUpscaleMode = updatedMetadata.rawOutputUpscaleMode,
                rawDemosaicAlgorithm = RawDemosaicAlgorithm.readCaptureProperty(updatedMetadata.customProperties),
                rawPhysicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(updatedMetadata.customProperties),
                spectralFilmStock = updatedMetadata.spectralFilmStock,
                spectralFilmPrint = updatedMetadata.spectralFilmPrint,
                spectralFilmTuning = updatedMetadata.decodeSpectralFilmTuning(),
                fotufilmDocument = FotufilmDocumentStorage.decode(updatedMetadata.fotufilmDocument, "photo metadata"),
                inlineLutBaselineLayer = inlineLutStack?.first.takeIf { retainInternalRaw },
                inlineLutCreativeLayer = inlineLutStack?.second.takeIf { retainInternalRaw },
                onMetadata = { raw -> updatedMetadata = updatedMetadata.merge(raw) },
            )

            val directBufferCompatible = RawProcessor.canRenderDngBufferDirectly(
                width = rawWidth,
                height = rawHeight,
                characteristics = characteristics,
            )
            val renderMetadata = if (directBufferCompatible) {
                RawProcessor.buildCfaDngRenderMetadata(
                    width = rawWidth,
                    height = rawHeight,
                    characteristics = characteristics,
                    captureResult = resolvedCaptureResult,
                    sourceMetadata = sourceRawMetadata,
                    defaultCrop = processingRawBounds,
                    rotation = rotation,
                    profilePreparation = preparedProfile,
                    blackLevelMode = metadata.rawBlackLevelMode,
                    customBlackLevel = metadata.rawCustomBlackLevel,
                    whiteLevelMode = metadata.rawWhiteLevelMode,
                    customWhiteLevel = metadata.rawCustomWhiteLevel,
                    cfaCorrectionMode = metadata.rawCfaCorrectionMode,
                )
            } else {
                null
            }
            val embeddedRenderPlan = renderMetadata?.let { preparedMetadata ->
                SuperResolutionDngWriter.resolveEmbeddedRenderPlan(
                    characteristics = characteristics,
                    captureResult = resolvedCaptureResult,
                    metadata = preparedMetadata,
                    imageLayout = SuperResolutionDngWriter.ImageLayout.CFA,
                    // Mirror the profile which saveRawBufferToDng will serialize. Passing null
                    // here made the first in-memory render resolve DefaultBlackRender=Auto even
                    // though its final metadata already contained a ProfileGainTableMap and the
                    // persisted DNG correctly wrote DefaultBlackRender=None.
                    profileGainTableMap = preparedMetadata.profileGainTableMap,
                    profileToneCurve = null,
                )
            }
            val inMemoryResult = if (renderMetadata != null && embeddedRenderPlan != null) {
                processor.processDngBufferForHdrSources(
                    context = context,
                    includeHdrReference = updatedMetadata.manualHdrEffectEnabled && shouldAutoSave,
                    includeHdrSidecar = updatedMetadata.manualHdrEffectEnabled && supportsRawHdrSidecar(updatedMetadata),
                    photonHdrRatio = preparedProfile.hdrRatio,
                    photonSourceToShortGain = preparedProfile.finalShortGain,
                    rawData = rawBuffer.duplicate(),
                    width = rawWidth,
                    height = rawHeight,
                    rowStride = rawWidth * Short.SIZE_BYTES,
                    samplesPerPixel = 1,
                    gpuDemosaicedRawSource = preparedProfile.gpuDemosaicedRawSource,
                    metadata = renderMetadata,
                    aspectRatio = aspectRatio,
                    cropRegion = null,
                    rotation = rotation,
                    exposureBias = exposureBias ?: 0f,
                    rawExposureCompensation = updatedMetadata.rawExposureCompensation ?: 0f,
                    rawHighlightsAdjustment = updatedMetadata.rawHighlightsAdjustment ?: 0f,
                    rawShadowsAdjustment = updatedMetadata.rawShadowsAdjustment ?: 0f,
                    rawBlackPointCorrection = updatedMetadata.rawBlackPointCorrection ?: 0f,
                    rawWhitePointCorrection = updatedMetadata.rawWhitePointCorrection ?: 0f,
                    applyLensShadingCorrection = jpegRenderSettings.applyLensShadingCorrection,
                    mgcTuningSnr = RawMgcTuningSnr.read(updatedMetadata.customProperties),
                    rawBlackLevelMode = updatedMetadata.rawBlackLevelMode,
                    rawCustomBlackLevel = updatedMetadata.rawCustomBlackLevel,
                    rawWhiteLevelMode = updatedMetadata.rawWhiteLevelMode,
                    rawCustomWhiteLevel = updatedMetadata.rawCustomWhiteLevel,
                    sharpeningValue = rawSharpening,
                    denoiseValue = rawNoiseReduction,
                    chromaDenoiseValue = rawChromaNoiseReduction,
                    rawDcpId = updatedMetadata.rawDcpId,
                rawCalibrationDcpId = updatedMetadata.rawCalibrationDcpId,
                    rawEmbeddedDngProfileId = updatedMetadata.rawEmbeddedDngProfileId,
                    rawNoiseProfileId = jpegRenderSettings.rawNoiseProfileId,
                    rawHncsProfileId = updatedMetadata.rawHncsProfileId,
                    rawHncsRenderIntent = updatedMetadata.rawHncsRenderIntent,
                    rawHncsFilmCurveMode = updatedMetadata.rawHncsFilmCurveMode,
                    embeddedDngRenderPlan = embeddedRenderPlan,
                    rawRenderingEngine = updatedMetadata.rawRenderingEngine,
                    rawToneMappingParameters = updatedMetadata.rawToneMappingParameters,
                    rawCfaCorrectionMode = updatedMetadata.rawCfaCorrectionMode,
                    rawBlackBorderCrop = updatedMetadata.rawBlackBorderCrop,
                    rawOutputScale = RawOutputScaling.read(updatedMetadata.customProperties),
                    rawOutputUpscaleMode = updatedMetadata.rawOutputUpscaleMode,
                    rawDemosaicAlgorithm = RawDemosaicAlgorithm.readCaptureProperty(updatedMetadata.customProperties),
                    rawPhysicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(updatedMetadata.customProperties),
                    spectralFilmStock = updatedMetadata.spectralFilmStock,
                    spectralFilmPrint = updatedMetadata.spectralFilmPrint,
                    spectralFilmTuning = updatedMetadata.decodeSpectralFilmTuning(),
                    fotufilmDocument = FotufilmDocumentStorage.decode(updatedMetadata.fotufilmDocument, "photo metadata"),
                    inlineLutBaselineLayer = inlineLutStack?.first,
                    inlineLutCreativeLayer = inlineLutStack?.second,
                    retainUngradedSdrGpuTexture = inlineLutStack != null,
                    onMetadata = { raw -> updatedMetadata = updatedMetadata.merge(raw) },
                )
            } else {
                null
            }
            val rawResult = if (inMemoryResult != null) {
                PLog.i(TAG, "Single-frame RAW rendered from memory before DNG persistence")
                inMemoryResult
            } else {
                PLog.w(TAG, "Single-frame in-memory RAW render unavailable; using persisted DNG fallback")
                // A source that was not adopted by the direct render has no role in the
                // persisted-DNG fallback. Release it before decoding to avoid keeping two
                // full-resolution RGBA16F demosaics alive at the same time.
                processor.releaseGpuDemosaicedRawSource(resources.preparedDemosaicSourceToRelease)
                resources.preparedDemosaicSourceToRelease = null
                if (!persistDng(fallbackDngFile)) return false
                val fallbackResult = renderPersistedDng(fallbackDngFile)
                if (!retainInternalRaw && (fallbackResult == null || !shouldExportDng)) {
                    fallbackDngFile.delete()
                }
                fallbackResult ?: return false
            }
            resources.hdrSidecarTexture = rawResult.hdrSidecarTexture
            var bitmap = rawResult.sdrBitmap

            if (updatedMetadata.isMirrored) {
                val mirrored = BitmapUtils.flipHorizontal(bitmap)
                if (mirrored !== bitmap && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
                bitmap = mirrored
            }
            updatedMetadata = updatedMetadata.copy(
                width = bitmap.width,
                height = bitmap.height,
                sharpening = if (retainInternalRaw) rawSharpening else 0f,
                noiseReduction = if (retainInternalRaw) updatedMetadata.noiseReduction else 0f,
                chromaNoiseReduction = if (retainInternalRaw) rawChromaNoiseReduction else 0f,
            )
            val lutAppliedInGpu = rawResult.lutAppliedInGpu
            singleRawUngradedGpuSource = rawResult.ungradedSdrGpuSource
            resources.singleRawUngradedGpuSourceToRelease = rawResult.ungradedSdrGpuSource
            val pendingInternal = if (!retainInternalPhoto || lutAppliedInGpu) null else PendingInternalBitmap(bitmap).also {
                pendingInternalBitmaps[photoId] = it
                resources.pendingInternalToRelease = it
            }
            val coalesceCaptureMetadataSave = retainInternalPhoto && shouldAutoSave && !File(photoDir, VIDEO_FILE).exists()
            if (retainInternalPhoto && !coalesceCaptureMetadataSave) {
                saveMetadata(context, photoId, updatedMetadata)
            }

            val bokehBitmap = renderAndSaveBokehPhoto(context, photoId, updatedMetadata, bitmap)
            val preparedUltraHdrSource = if (updatedMetadata.manualHdrEffectEnabled && shouldAutoSave) {
                photoProcessor.prepareUltraHdrSourceFromRawResult(
                    context = context,
                    photoId = photoId,
                    rawResult = rawResult,
                    metadata = updatedMetadata,
                    sharpening = sharpeningValue,
                    noiseReduction = noiseReductionValue,
                    chromaNoiseReduction = chromaNoiseReductionValue,
                    applyMirror = true,
                    preparedSdrBitmap = bokehBitmap,
                    preparedGuideBitmap = bitmap,
                )
            } else {
                null
            }
            val preparedGainmapResult = preparedUltraHdrSource?.let { source ->
                var result: GainmapResult? = null
                val gainmapElapsed = measureTimeMillis {
                    result = gainmapProducer.build(source, HdrGainmapStrength.coerce(updatedMetadata.hdrEffectStrength))
                }
                PLog.d(TAG, "saveRawPhoto prepared gainmap for reuse, took=${gainmapElapsed}ms")
                result
            }
            var thumbnailUpdatedFromExport = false
            var bakedPreviewSaved = false
            var deferredExportedUri: Uri? = null
            var jpegExported = false
            if (shouldAutoSave) {
                jpegExported = exportPhoto(
                    context,
                    photoId,
                    bitmap,
                    photoProcessor,
                    updatedMetadata,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQuality,
                    preparedUltraHdrSource = preparedUltraHdrSource,
                    preparedGainmapResult = preparedGainmapResult,
                    bitmapIsRenderedRaw = true,
                    bitmapLutApplied = lutAppliedInGpu,
                    saveBakedPreview = retainInternalPhoto,
                    onBakedPreviewSaved = if (retainInternalPhoto) {
                        { bakedPreviewSaved = true }
                    } else {
                        null
                    },
                    deferExportedUriPersist = if (coalesceCaptureMetadataSave) {
                        { uri -> deferredExportedUri = uri }
                    } else {
                        null
                    },
                    onProcessedBitmap = if (retainInternalPhoto) {
                        { exportedBitmap ->
                            updateThumbnailFromProcessedBitmap(context, photoId, exportedBitmap)
                            thumbnailUpdatedFromExport = true
                        }
                    } else {
                        null
                    },
                )
                if (!jpegExported) {
                    PLog.e(TAG, "RAW JPEG auto-export failed for photo $photoId")
                }
            }
            if (coalesceCaptureMetadataSave) {
                deferredExportedUri?.let { uri ->
                    updatedMetadata = updatedMetadata.copy(
                        exportedUris = updatedMetadata.exportedUris + uri.toString(),
                    )
                }
                saveMetadata(context, photoId, updatedMetadata)
            }
            if (retainInternalPhoto && lutAppliedInGpu && !bakedPreviewSaved) {
                val fallbackPreview = photoProcessor.processBitmap(
                    context = context,
                    photoId = photoId,
                    input = bitmap,
                    metadata = updatedMetadata.copy(sharpening = 0f, noiseReduction = 0f, chromaNoiseReduction = 0f),
                    sharpening = 0f,
                    useComputationalAperture = false,
                    applyLutStack = false,
                )
                try {
                    bakedPreviewSaved = publishBakedPreviewFromBitmap(context, photoId, fallbackPreview, photoQuality)
                    if (!thumbnailUpdatedFromExport) {
                        updateThumbnailFromProcessedBitmap(context, photoId, fallbackPreview)
                        thumbnailUpdatedFromExport = true
                    }
                } finally {
                    if (fallbackPreview !== bitmap && !fallbackPreview.isRecycled) fallbackPreview.recycle()
                }
            }
            if (retainInternalPhoto && !thumbnailUpdatedFromExport) {
                if (lutAppliedInGpu) {
                    updateThumbnailFromProcessedBitmap(context, photoId, bitmap)
                } else {
                    updateThumbnail(context, photoId, photoProcessor, updatedMetadata, bitmap)
                }
            }
            rawResult.hdrReferenceBitmap?.takeIf { it !== preparedUltraHdrSource?.referenceBitmap }?.recycle()
            preparedUltraHdrSource?.referenceBitmap?.let {
                if (!it.isRecycled) {
                    it.recycle()
                }
            }
            preparedUltraHdrSource?.lutLuminanceGainMap?.bitmap?.let {
                if (!it.isRecycled) {
                    it.recycle()
                }
            }
            preparedUltraHdrSource?.sdrBase?.let {
                if (it !== bitmap && it !== bokehBitmap && !it.isRecycled) {
                    it.recycle()
                }
            }
            if (bokehBitmap !== bitmap && !bokehBitmap.isRecycled) {
                bokehBitmap.recycle()
            }

            val willWriteDngDeferred = inMemoryResult != null && shouldProduceDng
            val queueDngFile = if (inMemoryResult == null && !retainInternalRaw) fallbackDngFile else targetDngFile
            if (!retainInternalPhoto) {
                releaseProcessingRawHdrSidecar(photoId, resources.hdrSidecarTexture)
                resources.hdrSidecarTexture = null
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
                if (willWriteDngDeferred || (shouldExportDng && queueDngFile.isFile)) {
                    queueCaptureDngWork(
                        context = context,
                        photoId = photoId,
                        dngFile = queueDngFile,
                        metadata = updatedMetadata,
                        shouldExport = shouldExportDng,
                        diagnostics = diagnostics,
                        writeInternalPhoto = null,
                        releaseInternalPhoto = null,
                        write = if (willWriteDngDeferred) {
                            { persistDng(targetDngFile) }
                        } else {
                            null
                        },
                        releaseInput = {
                            processor.releaseGpuSdrTextureSource(singleRawUngradedGpuSource)
                            singleRawUngradedGpuSource = null
                            LargeDirectBuffer.free(rawBuffer)
                        },
                        ownsWriteSlot = true,
                        persistsInternalDng = false,
                        deleteDngAfterWork = true,
                        cleanupPhotoDirAfterWork = true,
                        archive = null,
                    )
                    if (willWriteDngDeferred) {
                        resources.singleRawUngradedGpuSourceToRelease = null
                        resources.rawBufferToRelease = null
                    }
                    resources.ownsDngWriteSlot = false
                }
                return jpegExported
            }
            val deferOriginalIntoDng = willWriteDngDeferred &&
                (bakedPreviewSaved || lutAppliedInGpu) &&
                !(resources.hdrSidecarTexture != null && !retainInternalRaw)
            var ungradedGpuForInternal: com.hinnka.mycamera.raw.GpuSdrTextureSource? = null
            if (deferOriginalIntoDng) {
                // Reusing the exported JPEG as preview avoids foreground double-encoding;
                // internal original.jpg is written in the background alongside DNG IFD0 preview.
                releaseProcessingRawHdrSidecar(photoId, resources.hdrSidecarTexture)
                resources.hdrSidecarTexture = null
                if (pendingInternal != null) {
                    if (!lutAppliedInGpu) {
                        singleRawUngradedPendingBitmap = pendingInternal
                    } else {
                        releasePendingInternalBitmap(photoId, pendingInternal)
                        resources.pendingInternalToRelease = null
                    }
                } else if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            } else if (pendingInternal == null) {
                // Inline GPU LUT without deferred DNG write: materialize ungraded GPU texture to original.jpg.
                releaseProcessingRawHdrSidecar(photoId, resources.hdrSidecarTexture)
                resources.hdrSidecarTexture = null
                ungradedGpuForInternal = singleRawUngradedGpuSource
                singleRawUngradedGpuSource = null
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            } else if (!bakedPreviewSaved && !photoFile.exists()) {
                photoFile.createNewFile()
            }

            val archive = if (RawAdrcReplayCapture.isEnabled()) {
                val snapshot = RawAdrcReplayCapture.takePreparedSnapshot()
                val archiveMetadata = updatedMetadata
                suspend {
                    RawAdrcReplayCapture.captureIfEnabled(
                        context = context,
                        captureId = photoId,
                        captureType = "SINGLE_RAW",
                        mediaMetadata = archiveMetadata,
                        rawMetadata = renderMetadata ?: sourceRawMetadata,
                        dngFile = queueDngFile,
                        sdrJpegFile = getDisplayImageFile(context, photoId) ?: photoFile,
                        viewfinderBitmap = dngThumbnail,
                        rotation = rotation,
                        viewfinderRotationDegrees = viewfinderPreviewToCaptureRotationDegrees(
                            rotation,
                            characteristics,
                        ),
                        viewfinderMirroredHorizontally = characteristics.get(
                            CameraCharacteristics.LENS_FACING,
                        ) == CameraCharacteristics.LENS_FACING_FRONT,
                        rendererBaselineExposureEv = preparedProfile.baselineExposureEv,
                        statsBounds = profileOptions.statsBounds,
                        snapshot = snapshot,
                    )
                }
            } else {
                null
            }
            val appContext = context.applicationContext
            val sidecarTextureForDeferred = resources.hdrSidecarTexture
            val deferredMetadataSnapshot = updatedMetadata
            val writeInternalPhoto: (suspend () -> Boolean)?
            val releaseInternalPhoto: (suspend () -> Unit)?
            when {
                deferOriginalIntoDng -> {
                    writeInternalPhoto = null
                    releaseInternalPhoto = null
                }
                pendingInternal != null -> {
                    writeInternalPhoto = {
                        val jpegWritten = FileOutputStream(tempFile).use { outputStream ->
                            writeFinalJpeg(pendingInternal.bitmap, outputStream, photoQuality)
                        }
                        if (!jpegWritten) {
                            tempFile.delete()
                            false
                        } else {
                            val hdrSidecarGeneration = sidecarTextureForDeferred?.let {
                                RawHdrSidecarStore.originalGeneration(tempFile)
                            }
                            if (!tempFile.renameTo(photoFile)) {
                                tempFile.delete()
                                false
                            } else {
                                val latestMetadata = updateMetadata(appContext, photoId) { current ->
                                    RawHdrSidecarStore.recordOriginalSource(photoFile, current, jpegRenderSettings)
                                } ?: RawHdrSidecarStore.recordOriginalSource(photoFile, deferredMetadataSnapshot, jpegRenderSettings)
                                PLog.i(TAG, "RAW output schedule stage=SDR_JPEG_PUBLISHED photo=$photoId")
                                val sidecarSaved = saveRawHdrSidecar(
                                    photoId, photoFile, latestMetadata, sidecarTextureForDeferred, hdrSidecarGeneration,
                                )
                                if (willWriteDngDeferred && singleRawDngPreview == null) {
                                    synchronized(pendingInternal.lock) {
                                        if (!pendingInternal.recycled && !pendingInternal.bitmap.isRecycled) {
                                            singleRawDngPreview = SuperResolutionDngWriter.buildSensorOrientedPreviewJpeg(
                                                displayBitmap = pendingInternal.bitmap,
                                                rotationDegrees = rotation,
                                            )
                                        }
                                    }
                                }
                                if (!sidecarSaved && latestMetadata.manualHdrEffectEnabled) {
                                    _detailHdrReadyEvents.tryEmit(photoId)
                                }
                                true
                            }
                        }
                    }
                    releaseInternalPhoto = {
                        releaseProcessingRawHdrSidecar(photoId, sidecarTextureForDeferred)
                        releasePendingInternalBitmap(photoId, pendingInternal)
                    }
                }
                ungradedGpuForInternal != null -> {
                    val gpuSource = ungradedGpuForInternal
                    writeInternalPhoto = {
                        val written = processor.materializeGpuSdrTextureToJpeg(
                            source = gpuSource,
                            outputFile = photoFile,
                            quality = photoQuality,
                        )
                        if (written && photoFile.exists() && photoFile.length() > 0L) {
                            updateMetadata(appContext, photoId) { current ->
                                RawHdrSidecarStore.recordOriginalSource(photoFile, current, jpegRenderSettings)
                            }
                            PLog.i(
                                TAG,
                                "RAW output schedule stage=ORIGINAL_JPEG_PUBLISHED photo=$photoId bytes=${photoFile.length()}",
                            )
                        }
                        written
                    }
                    releaseInternalPhoto = {
                        processor.releaseGpuSdrTextureSource(gpuSource)
                    }
                }
                else -> {
                    writeInternalPhoto = null
                    releaseInternalPhoto = null
                }
            }
            queueCaptureDngWork(
                context = context,
                photoId = photoId,
                dngFile = queueDngFile,
                metadata = deferredMetadataSnapshot,
                shouldExport = shouldExportDng,
                diagnostics = diagnostics,
                writeInternalPhoto = writeInternalPhoto,
                releaseInternalPhoto = releaseInternalPhoto,
                write = if (willWriteDngDeferred) {
                    { persistDng(targetDngFile) }
                } else {
                    null
                },
                releaseInput = {
                    releasePendingInternalBitmap(photoId, singleRawUngradedPendingBitmap)
                    singleRawUngradedPendingBitmap = null
                    processor.releaseGpuSdrTextureSource(singleRawUngradedGpuSource)
                    singleRawUngradedGpuSource = null
                    LargeDirectBuffer.free(rawBuffer)
                },
                ownsWriteSlot = true,
                persistsInternalDng = retainInternalRaw,
                deleteDngAfterWork = !retainInternalRaw,
                archive = archive,
            )
            resources.pendingInternalToRelease = null
            resources.hdrSidecarTexture = null
            resources.singleRawUngradedGpuSourceToRelease = null
            if (willWriteDngDeferred) {
                resources.rawBufferToRelease = null
            }
            resources.ownsDngWriteSlot = false
            return hasPublishedOrPendingInternalPhoto(context, photoId)

    }

    /**
     * 保存新拍摄的照片
     *
     * @param context Context
     * @param image 原始 Image (YUV420 或 RAW_SENSOR)
     * @param metadata 编辑元数据（LUT、边框等）
     */
    suspend fun savePhoto(
        context: Context,
        photoId: String,
        image: SafeImage,
        thumbnail: Bitmap? = null,
        rotation: Int,
        aspectRatio: AspectRatio,
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult?,
        shouldAutoSave: Boolean = true,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int = 95,
        exposureBias: Float? = null,
        captureExposureCompensationEv: Float = 0f,
        exportDngWithRawExport: Boolean = false,
        retainInternalRaw: Boolean = true,
        retainInternalPhoto: Boolean = true,
        rawNoiseProfileId: String? = null,
        imagingTuningJson: String? = null,
    ): Boolean {
        // 根据图像格式处理
        return when (val format = image.format) {
            ImageFormat.YUV_420_888, ImageFormat.YCBCR_P010, ImageFormat.NV21 -> {
                saveYuvPhoto(
                    context,
                    photoId,
                    image,
                    rotation,
                    aspectRatio,
                    shouldAutoSave,
                    photoProcessor,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQuality,
                    retainInternalPhoto = retainInternalPhoto,
                )
            }

            ImageFormat.RAW_SENSOR, ImageFormat.RAW10, ImageFormat.RAW12 -> {
                saveRawPhoto(
                    context,
                    photoId,
                    image,
                    thumbnail,
                    rotation,
                    aspectRatio,
                    characteristics,
                    captureResult,
                    shouldAutoSave,
                    photoProcessor,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQuality = photoQuality,
                    exposureBias = exposureBias,
                    captureExposureCompensationEv = captureExposureCompensationEv,
                    exportDngWithRawExport = exportDngWithRawExport,
                    retainInternalRaw = retainInternalRaw,
                    retainInternalPhoto = retainInternalPhoto,
                    rawNoiseProfileId = rawNoiseProfileId,
                    imagingTuningJson = imagingTuningJson,
                )
            }

            else -> {
                PLog.e(TAG, "Unsupported image format: $format")
                false
            }
        }
    }

    suspend fun saveBitmapPhoto(
        context: Context,
        photoId: String,
        bitmap: Bitmap,
        shouldAutoSave: Boolean = true,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int = 95,
        retainInternalPhoto: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        try {
            val photoDir = getPhotoDir(context, photoId)
            val photoFile = File(photoDir, PHOTO_FILE)
            val tempFile = File(photoDir, "temp.jpg")
            val metadata = loadMetadata(context, photoId) ?: return@withContext

            if (retainInternalPhoto) {
                val jpegWritten = FileOutputStream(tempFile).use { outputStream ->
                    writeFinalJpeg(bitmap, outputStream, photoQuality)
                }
                if (!jpegWritten || !tempFile.renameTo(photoFile)) {
                    tempFile.delete()
                    throw IOException("Failed to publish final bitmap JPEG for $photoId")
                }
                markProcessingPhotoDisplayReady(photoId, photoFile, metadata)
            }
            if ((metadata.computationalAperture ?: 0f) > 0f) {
                finishBokehCapture(
                    context, photoId, metadata, bitmap, photoProcessor,
                    shouldAutoSave || !retainInternalPhoto, photoQuality,
                    retainInternalPhoto = retainInternalPhoto,
                )
                return@withContext
            }
            if (retainInternalPhoto) {
                buildDetailHdrCache(
                    context = context,
                    photoId = photoId,
                    metadata = metadata,
                    sharpening = sharpeningValue,
                    noiseReduction = noiseReductionValue,
                    chromaNoiseReduction = chromaNoiseReductionValue
                )
                updateThumbnail(context, photoId, photoProcessor, metadata, bitmap)
            }

            if (shouldAutoSave || !retainInternalPhoto) {
                exportPhoto(
                    context,
                    photoId,
                    bitmap,
                    photoProcessor,
                    metadata,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQuality
                )
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to save bitmap photo", e)
        } finally {
            if (!retainInternalPhoto) {
                GalleryMediaStore.deleteMedia(context, photoId)
                getPhotoDir(context, photoId).deleteRecursively()
            }
        }
    }

    suspend fun saveMultipleExposureFrame(
        context: Context,
        sessionId: String,
        frameIndex: Int,
        image: SafeImage,
        rotation: Int,
        aspectRatio: AspectRatio,
        shouldMirror: Boolean,
        photoQuality: Int = 95
    ): File? = withContext(Dispatchers.IO) {
        try {
            val sessionDir = getMultipleExposureSessionDir(context, sessionId, true)
            val frameFile = File(sessionDir, String.format(Locale.US, "frame_%02d.jpg", frameIndex))
            val previewBitmap = image.use {
                YuvProcessor.processAndToBitmap(it.image, aspectRatio, rotation)
            }
            val finalBitmap = if (shouldMirror) {
                BitmapUtils.flipHorizontal(previewBitmap)
            } else {
                previewBitmap
            }
            PLog.d(
                TAG,
                "Multiple exposure frame=$frameIndex session=$sessionId rotation=$rotation " +
                    "mirror=$shouldMirror output=${finalBitmap.width}x${finalBitmap.height}"
            )
            FileOutputStream(frameFile).use { outputStream ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, photoQuality, outputStream)
            }
            if (finalBitmap !== previewBitmap) {
                previewBitmap.recycle()
            }
            finalBitmap.recycle()
            frameFile
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to save multiple exposure frame", e)
            null
        }
    }

    fun getMultipleExposureFrameFiles(context: Context, sessionId: String): List<File> {
        val dir = getMultipleExposureSessionDir(context, sessionId)
        return dir.listFiles { file ->
            file.isFile && file.name.startsWith("frame_") && file.extension.equals(
                "jpg",
                ignoreCase = true
            )
        }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    suspend fun composeMultipleExposurePreview(
        context: Context,
        sessionId: String,
        frameOpacities: List<Float> = emptyList(),
        maxEdge: Int = 1440,
        photoQuality: Int = 85
    ): Bitmap? = withContext(Dispatchers.IO) {
        val frameFiles = getMultipleExposureFrameFiles(context, sessionId)
        val result = composeWeightedBitmap(frameFiles, frameOpacities, maxEdge) ?: return@withContext null
        try {
            FileOutputStream(getMultipleExposurePreviewFile(context, sessionId)).use { outputStream ->
                result.compress(Bitmap.CompressFormat.JPEG, photoQuality, outputStream)
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to save multiple exposure preview", e)
        }
        result
    }

    suspend fun composeMultipleExposurePhoto(
        context: Context,
        sessionId: String,
        frameOpacities: List<Float> = emptyList()
    ): Bitmap? = withContext(Dispatchers.IO) {
        composeWeightedBitmap(getMultipleExposureFrameFiles(context, sessionId), frameOpacities, null)
    }

    suspend fun composeHdrBracketPhoto(
        images: List<SafeImage>,
        captureResults: List<CaptureResult?> = emptyList(),
        zeroEvFrameCount: Int = (images.size - 2).coerceAtLeast(1),
        rotation: Int,
        aspectRatio: AspectRatio,
        shouldMirror: Boolean,
        useSuperResolution: Boolean = false,
        colorSpace: ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB),
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (images.size < 3) {
            images.forEach { it.close() }
            PLog.w(TAG, "HDR bracket composition requires at least 3 images, got ${images.size}")
            return@withContext null
        }

        try {
            if (useSuperResolution) {
                PLog.w(TAG, "HDR bracket Mertens fusion uses 0EV stacking without super resolution")
            }
            val frameSelection = buildYuvHdrFrameSelection(
                captureResults = captureResults,
                frameCount = images.size,
            )
            val hdrStackResult = processHdrBracketYuvFrames(
                images = images,
                frameSelection = frameSelection,
                rotation = rotation,
                aspectRatio = aspectRatio,
                shouldMirror = shouldMirror,
                colorSpace = colorSpace,
            )
            hdrStackResult
        } catch (e: Exception) {
            images.forEach { it.close() }
            PLog.e(TAG, "Failed to compose HDR bracket photo", e)
            null
        }
    }

    private fun buildYuvHdrFrameSelection(
        captureResults: List<CaptureResult?>,
        frameCount: Int,
    ): YuvHdrFrameSelection {
        val measuredProducts = (0 until frameCount).associateWith { index ->
            captureExposureProduct(captureResults.getOrNull(index))
        }
        val measuredValues = measuredProducts.values
            .filterNotNull()
            .filter { it.isFinite() && it > 0f }
        val measuredSpread = if (measuredValues.size >= HDR_BRACKET_FRAME_COUNT) {
            val minProduct = measuredValues.minOrNull() ?: 1f
            val maxProduct = measuredValues.maxOrNull() ?: 1f
            maxProduct / minProduct.coerceAtLeast(1e-6f)
        } else {
            1f
        }
        val useMeasuredProductsForRoles = measuredSpread > HDR_ROLE_MEASURED_PRODUCT_MIN_SPREAD
        val indexedProducts = (0 until frameCount).associateWith { index ->
            measuredProducts[index]
                ?.takeIf { it.isFinite() && it > 0f }
                ?: fallbackHdrExposureProduct(index)
        }
        val roleProducts = (0 until frameCount).associateWith { index ->
            if (useMeasuredProductsForRoles) {
                indexedProducts[index] ?: fallbackHdrExposureProduct(index)
            } else {
                fallbackHdrExposureProduct(index)
            }
        }
        val orderedForRoles = roleProducts.entries.sortedWith(
            compareBy<Map.Entry<Int, Float>> { it.value }.thenBy { it.key }
        )
        val lowIndex = orderedForRoles.firstOrNull()?.key ?: HDR_BRACKET_LOW_INDEX.coerceAtMost(frameCount - 1)
        val highIndex = orderedForRoles
            .asReversed()
            .firstOrNull { it.key != lowIndex }
            ?.key
            ?: HDR_BRACKET_HIGH_INDEX.coerceAtMost(frameCount - 1)
        val sideIndices = setOf(highIndex, lowIndex)
        val zeroIndices = (0 until frameCount)
            .filter { it !in sideIndices }
            .toSet()
            .ifEmpty { setOf(HDR_BRACKET_ZERO_INDEX.coerceAtMost(frameCount - 1)) }
        val zeroProduct = zeroIndices
            .mapNotNull { indexedProducts[it] }
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?.toFloat()
            ?.takeIf { it.isFinite() && it > 0f }
            ?: 1f
        val fusionExposureProducts = floatArrayOf(
            zeroProduct,
            indexedProducts[highIndex]
                ?.takeIf { it.isFinite() && it > 0f }
                ?: zeroProduct * fallbackHdrExposureProduct(HDR_BRACKET_HIGH_INDEX),
            indexedProducts[lowIndex]
                ?.takeIf { it.isFinite() && it > 0f }
                ?: zeroProduct * fallbackHdrExposureProduct(HDR_BRACKET_LOW_INDEX),
        )

        return YuvHdrFrameSelection(
            indexedProducts = indexedProducts,
            zeroIndices = zeroIndices,
            highIndex = highIndex,
            lowIndex = lowIndex,
            fusionExposureProducts = fusionExposureProducts,
        )
    }

    private fun captureExposureProduct(result: CaptureResult?): Float? {
        val exposureTime = result?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            ?.takeIf { it > 0L }
            ?: return null
        val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            ?.takeIf { it > 0 }
            ?: return null
        val product = exposureTime.toDouble() * iso.toDouble()
        return product.toFloat().takeIf { it.isFinite() && it > 0f }
    }

    private fun fallbackHdrExposureProduct(index: Int): Float {
        return when {
            index == HDR_BRACKET_HIGH_INDEX -> Math.pow(
                2.0,
                HdrBracketConfig.YUV_LONG_EV.toDouble(),
            ).toFloat()
            index == HDR_BRACKET_LOW_INDEX -> Math.pow(
                2.0,
                HdrBracketConfig.YUV_SHORT_EV.toDouble(),
            ).toFloat()
            else -> 1f
        }
    }

    private fun processHdrBracketYuvFrames(
        images: List<SafeImage>,
        frameSelection: YuvHdrFrameSelection,
        rotation: Int,
        aspectRatio: AspectRatio,
        shouldMirror: Boolean,
        colorSpace: ColorSpace,
    ): Bitmap {
        val stackResult = MultiFrameStacker.processHdrBurstYuv(
            frames = buildYuvHdrStackFrames(
                images = images,
                frameSelection = frameSelection,
            ),
            fusionExposureProducts = frameSelection.fusionExposureProducts,
            rotation = rotation,
            aspectRatio = aspectRatio,
            colorSpace = colorSpace,
        ) ?: throw IllegalStateException("Failed to stack and compose aligned HDR YUV frames")

        return mirrorBitmapIfNeeded(stackResult, shouldMirror)
    }

    private fun buildYuvHdrStackFrames(
        images: List<SafeImage>,
        frameSelection: YuvHdrFrameSelection,
    ): List<YuvHdrStackFrame> {
        return images.mapIndexed { index, image ->
            val role = when {
                index == frameSelection.highIndex -> YuvHdrStackFrameRole.HIGH_EV
                index == frameSelection.lowIndex -> YuvHdrStackFrameRole.LOW_EV
                index in frameSelection.zeroIndices -> YuvHdrStackFrameRole.ZERO_EV
                else -> YuvHdrStackFrameRole.ZERO_EV
            }
            YuvHdrStackFrame(
                image = image,
                exposureProduct = frameSelection.indexedProducts[index] ?: 1f,
                role = role,
            )
        }
    }

    private fun mirrorBitmapIfNeeded(bitmap: Bitmap, shouldMirror: Boolean): Bitmap {
        if (!shouldMirror) return bitmap
        return BitmapUtils.flipHorizontal(bitmap).also {
            bitmap.recycle()
        }
    }

    fun removeLastMultipleExposureFrame(context: Context, sessionId: String): Boolean {
        val lastFrame = getMultipleExposureFrameFiles(context, sessionId).lastOrNull() ?: return false
        return runCatching { lastFrame.delete() }.getOrDefault(false)
    }

    fun clearMultipleExposureSession(context: Context, sessionId: String) {
        runCatching {
            deleteEmptyDirs(getMultipleExposureSessionDir(context, sessionId))
            getMultipleExposureSessionDir(context, sessionId).deleteRecursively()
        }.onFailure {
            PLog.e(TAG, "Failed to clear multiple exposure session", it)
        }
    }

    private fun composeWeightedBitmap(
        frameFiles: List<File>,
        frameOpacities: List<Float>,
        maxEdge: Int?
    ): Bitmap? {
        if (frameFiles.isEmpty()) return null

        val frameBounds = frameFiles.mapIndexedNotNull { index, file ->
            val opacity = frameOpacities.getOrNull(index)
                ?.coerceIn(MULTIPLE_EXPOSURE_MIN_OPACITY, MULTIPLE_EXPOSURE_MAX_OPACITY)
                ?: MULTIPLE_EXPOSURE_MAX_OPACITY
            readMultipleExposureFrameBounds(file, opacity)
        }
        if (frameBounds.isEmpty()) return null

        val (targetWidth, targetHeight) = resolveMultipleExposureCanvasSize(frameBounds, maxEdge)
        val quantizedWeights = quantizeMultipleExposureWeights(frameBounds.map { it.opacity })
        val pixelCount = targetWidth * targetHeight
        val accumBuffer = LargeDirectBuffer.allocate(pixelCount.toLong() * 6L, "multiple exposure accum")
            ?: return null

        var alignedBitmap: Bitmap? = null
        var alignedCanvas: Canvas? = null
        val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val drawMatrix = Matrix()
        val stripRowsMax = minOf(MULTIPLE_EXPOSURE_STRIP_HEIGHT, targetHeight)
        val stripPixels = IntArray(targetWidth * stripRowsMax)
        val stripAccum = ShortArray(targetWidth * stripRowsMax * 3)

        try {
            val accumShorts = accumBuffer.asShortBuffer()
            var blendedCount = 0
            var totalWeightSum = 0

            frameBounds.forEachIndexed { index, bounds ->
                val decoded = decodeMultipleExposureFrameForCanvas(bounds, targetWidth, targetHeight)
                    ?: return@forEachIndexed
                val weightQ = quantizedWeights[index]
                try {
                    val frameBitmap = if (
                        decoded.width == targetWidth &&
                        decoded.height == targetHeight &&
                        decoded.config == Bitmap.Config.ARGB_8888
                    ) {
                        decoded
                    } else {
                        val canvasBitmap = alignedBitmap ?: createBitmap(
                            targetWidth,
                            targetHeight,
                            Bitmap.Config.ARGB_8888
                        ).also {
                            alignedBitmap = it
                            alignedCanvas = Canvas(it)
                        }
                        val scale = maxOf(
                            targetWidth.toFloat() / decoded.width.toFloat(),
                            targetHeight.toFloat() / decoded.height.toFloat()
                        )
                        val dx = (targetWidth - decoded.width * scale) * 0.5f
                        val dy = (targetHeight - decoded.height * scale) * 0.5f
                        drawMatrix.reset()
                        drawMatrix.setScale(scale, scale)
                        drawMatrix.postTranslate(dx, dy)
                        alignedCanvas?.drawBitmap(decoded, drawMatrix, drawPaint)
                        canvasBitmap
                    }

                    val isFirstFrame = blendedCount == 0
                    var y = 0
                    while (y < targetHeight) {
                        val rows = minOf(stripRowsMax, targetHeight - y)
                        val count = rows * targetWidth
                        val accumOffset = y * targetWidth * 3
                        val accumLength = count * 3
                        frameBitmap.getPixels(stripPixels, 0, targetWidth, 0, y, targetWidth, rows)
                        if (isFirstFrame) {
                            var aIdx = 0
                            for (i in 0 until count) {
                                val pixel = stripPixels[i]
                                stripAccum[aIdx] = (((pixel ushr 16) and 0xFF) * weightQ).toShort()
                                stripAccum[aIdx + 1] = (((pixel ushr 8) and 0xFF) * weightQ).toShort()
                                stripAccum[aIdx + 2] = ((pixel and 0xFF) * weightQ).toShort()
                                aIdx += 3
                            }
                        } else {
                            accumShorts.position(accumOffset)
                            accumShorts.get(stripAccum, 0, accumLength)
                            var aIdx = 0
                            for (i in 0 until count) {
                                val pixel = stripPixels[i]
                                val r = (stripAccum[aIdx].toInt() and 0xFFFF) + ((pixel ushr 16) and 0xFF) * weightQ
                                val g = (stripAccum[aIdx + 1].toInt() and 0xFFFF) + ((pixel ushr 8) and 0xFF) * weightQ
                                val b = (stripAccum[aIdx + 2].toInt() and 0xFFFF) + (pixel and 0xFF) * weightQ
                                stripAccum[aIdx] = r.toShort()
                                stripAccum[aIdx + 1] = g.toShort()
                                stripAccum[aIdx + 2] = b.toShort()
                                aIdx += 3
                            }
                        }
                        accumShorts.position(accumOffset)
                        accumShorts.put(stripAccum, 0, accumLength)
                        y += rows
                    }

                    blendedCount++
                    totalWeightSum += weightQ
                } finally {
                    decoded.recycle()
                }
            }

            if (blendedCount == 0 || totalWeightSum <= 0) return null

            PLog.d(
                TAG,
                "Multiple exposure compose: frames=$blendedCount/${frameBounds.size} " +
                    "target=${targetWidth}x${targetHeight} maxEdge=$maxEdge weights=${quantizedWeights.joinToString()}"
            )

            return createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888).also { output ->
                val halfWeight = totalWeightSum ushr 1
                val useFastShift = totalWeightSum == MULTIPLE_EXPOSURE_WEIGHT_SCALE
                var y = 0
                while (y < targetHeight) {
                    val rows = minOf(stripRowsMax, targetHeight - y)
                    val count = rows * targetWidth
                    val accumOffset = y * targetWidth * 3
                    val accumLength = count * 3
                    accumShorts.position(accumOffset)
                    accumShorts.get(stripAccum, 0, accumLength)
                    var aIdx = 0
                    if (useFastShift) {
                        for (i in 0 until count) {
                            val r = (((stripAccum[aIdx].toInt() and 0xFFFF) + 128) ushr 8).coerceIn(0, 255)
                            val g = (((stripAccum[aIdx + 1].toInt() and 0xFFFF) + 128) ushr 8).coerceIn(0, 255)
                            val b = (((stripAccum[aIdx + 2].toInt() and 0xFFFF) + 128) ushr 8).coerceIn(0, 255)
                            stripPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                            aIdx += 3
                        }
                    } else {
                        for (i in 0 until count) {
                            val r = (((stripAccum[aIdx].toInt() and 0xFFFF) + halfWeight) / totalWeightSum).coerceIn(0, 255)
                            val g = (((stripAccum[aIdx + 1].toInt() and 0xFFFF) + halfWeight) / totalWeightSum).coerceIn(0, 255)
                            val b = (((stripAccum[aIdx + 2].toInt() and 0xFFFF) + halfWeight) / totalWeightSum).coerceIn(0, 255)
                            stripPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                            aIdx += 3
                        }
                    }
                    output.setPixels(stripPixels, 0, targetWidth, 0, y, targetWidth, rows)
                    y += rows
                }
            }
        } finally {
            alignedBitmap?.recycle()
            LargeDirectBuffer.free(accumBuffer)
        }
    }

    private fun quantizeMultipleExposureWeights(opacities: List<Float>): IntArray {
        val count = opacities.size
        if (count <= 0) return IntArray(0)
        if (count == 1) return intArrayOf(MULTIPLE_EXPOSURE_WEIGHT_SCALE)

        val totalOpacity = opacities.sumOf {
            it.coerceIn(MULTIPLE_EXPOSURE_MIN_OPACITY, MULTIPLE_EXPOSURE_MAX_OPACITY).toDouble()
        }.coerceAtLeast(1e-6)
        val exactWeights = DoubleArray(count) { i ->
            opacities[i].coerceIn(MULTIPLE_EXPOSURE_MIN_OPACITY, MULTIPLE_EXPOSURE_MAX_OPACITY)
                .toDouble() / totalOpacity * MULTIPLE_EXPOSURE_WEIGHT_SCALE
        }
        val quantized = IntArray(count) { i -> exactWeights[i].toInt().coerceAtLeast(1) }
        var diff = MULTIPLE_EXPOSURE_WEIGHT_SCALE - quantized.sum()

        if (diff > 0) {
            val order = (0 until count).sortedByDescending { exactWeights[it] - quantized[it] }
            var idx = 0
            while (diff > 0) {
                quantized[order[idx % count]]++
                diff--
                idx++
            }
        } else if (diff < 0) {
            val order = (0 until count).sortedBy { exactWeights[it] - quantized[it] }
            while (diff < 0) {
                var reduced = false
                for (i in order) {
                    if (quantized[i] > 1) {
                        quantized[i]--
                        diff++
                        reduced = true
                        if (diff == 0) break
                    }
                }
                if (!reduced) break
            }
        }
        return quantized
    }

    private fun readMultipleExposureFrameBounds(
        file: File,
        opacity: Float
    ): MultipleExposureFrameBounds? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) {
            PLog.w(TAG, "Skipping unreadable multiple exposure frame: ${file.name}")
            return null
        }
        return MultipleExposureFrameBounds(file, options.outWidth, options.outHeight, opacity)
    }

    private fun resolveMultipleExposureCanvasSize(
        frameBounds: List<MultipleExposureFrameBounds>,
        maxEdge: Int?
    ): Pair<Int, Int> {
        val first = frameBounds.first()
        val firstLongEdge = maxOf(first.width, first.height).coerceAtLeast(1)
        val targetLongEdge = if (maxEdge != null) {
            minOf(firstLongEdge, maxEdge.coerceAtLeast(2))
        } else {
            val maxFrameLongEdge = frameBounds.maxOf { maxOf(it.width, it.height) }
            when {
                maxFrameLongEdge <= firstLongEdge -> firstLongEdge
                maxFrameLongEdge <= MULTIPLE_EXPOSURE_MAX_UPGRADE_EDGE -> maxFrameLongEdge
                firstLongEdge < MULTIPLE_EXPOSURE_UPGRADE_SKIP_THRESHOLD -> MULTIPLE_EXPOSURE_MAX_UPGRADE_EDGE
                else -> firstLongEdge
            }
        }

        if (targetLongEdge == firstLongEdge) {
            return first.width to first.height
        }

        val scale = targetLongEdge.toDouble() / firstLongEdge.toDouble()
        val targetWidth = alignMultipleExposureDimension((first.width * scale).roundToInt())
        val targetHeight = alignMultipleExposureDimension((first.height * scale).roundToInt())
        return targetWidth to targetHeight
    }

    private fun alignMultipleExposureDimension(value: Int): Int {
        val clamped = value.coerceAtLeast(2)
        return (clamped + 1) and 1.inv()
    }

    private fun decodeMultipleExposureFrameForCanvas(
        bounds: MultipleExposureFrameBounds,
        targetWidth: Int,
        targetHeight: Int
    ): Bitmap? {
        val coverScale = maxOf(
            targetWidth.toFloat() / bounds.width.toFloat(),
            targetHeight.toFloat() / bounds.height.toFloat()
        )
        val sampleSize = if (coverScale > 0f && coverScale < 0.5f) {
            Integer.highestOneBit((1f / coverScale).toInt().coerceAtLeast(1))
        } else {
            1
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(bounds.file.absolutePath, options)
    }

    suspend fun saveYuvStackedPhoto(
        context: Context,
        photoId: String,
        images: List<SafeImage>,
        rotation: Int,
        aspectRatio: AspectRatio,
        shouldAutoSave: Boolean = true,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int = 95,
        useSuperResolution: Boolean = false,
        superResolutionScale: Float = 1.0f,
        retainInternalPhoto: Boolean = true,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val photoDir = getPhotoDir(context, photoId)
            val metadata = loadMetadata(context, photoId) ?: return@withContext false

            deleteDeprecatedJxlStorage(photoDir)

            var result = MultiFrameStacker.processBurst(
                images = images,
                rotation = rotation,
                aspectRatio = aspectRatio,
                outputScale = if (useSuperResolution) superResolutionScale else 1f,
                colorSpace = ColorSpace.get(metadata.colorSpace),
            )

            if (result == null) return@withContext false

            if (metadata.isMirrored) {
                result = BitmapUtils.flipHorizontal(result)
            }

            val previewBitmap = result

            try {
                if (retainInternalPhoto) {
                    val originalFile = writeInternalOriginalPhoto(photoDir, previewBitmap, photoQuality) ?: return@withContext false
                    PLog.d(TAG, "saveYuvStackedPhoto internal original saved=${originalFile.name}")
                    markProcessingPhotoDisplayReady(photoId, originalFile, metadata)
                }
                if ((metadata.computationalAperture ?: 0f) > 0f) {
                    finishBokehCapture(
                        context, photoId, metadata, previewBitmap, photoProcessor,
                        shouldAutoSave || !retainInternalPhoto, photoQuality,
                        retainInternalPhoto = retainInternalPhoto,
                    )
                    return@withContext true
                }
                // Auto Save
                val exported = if (shouldAutoSave || !retainInternalPhoto) {
                    val latestMetadata = loadMetadata(context, photoId) ?: metadata
                    exportPhoto(
                        context,
                        photoId,
                        previewBitmap,
                        photoProcessor,
                        latestMetadata,
                        sharpeningValue,
                        noiseReductionValue,
                        chromaNoiseReductionValue,
                        photoQuality
                    )
                } else {
                    true
                }
                if (retainInternalPhoto) true else exported
            } finally {
                if (!previewBitmap.isRecycled) previewBitmap.recycle()
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to savePhoto", e)
            false
        }
    }

    suspend fun saveRawStackedPhoto(
        context: Context,
        photoId: String,
        images: List<SafeImage>,
        rotation: Int,
        aspectRatio: AspectRatio,
        characteristics: CameraCharacteristics?,
        captureResult: CaptureResult?,
        shouldAutoSave: Boolean = true,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int = 95,
        useSuperResolution: Boolean = false,
        superResolutionScale: Float = 1.0f,
        exposureBias: Float? = null,
        captureExposureCompensationEv: Float = 0f,
        exportDngWithRawExport: Boolean = false,
        retainInternalRaw: Boolean = true,
        retainInternalPhoto: Boolean = true,
        capturePreviewThumbnail: Bitmap? = null,
        frameExposureProducts: List<Double?> = emptyList(),
        frameFocusDistances: List<Float?> = emptyList(),
        rawStackFrames: List<RawStackFrame> = emptyList(),
        rawMaxHdrFusionEnabled: Boolean = true,
        rawNoiseProfileId: String,
        imagingTuning: PhotonImagingProfile,
        imagingTuningJson: String,
    ): Boolean = withContext(Dispatchers.IO + DngCaptureDiagnostics.context(photoId)) {
        val diagnostics = DngCaptureDiagnostics.currentContext()
        rawDngWriteSlots.acquire()
        val resources = SaveRawStackedPhotoResources()
        DngCaptureDiagnostics.put("pipeline", MgcMergeMethod.SABRE.name)
        DngCaptureDiagnostics.put("capture.frameCount", images.size)
        DngCaptureDiagnostics.put("capture.rotation", rotation)
        DngCaptureDiagnostics.put("capture.hdrFusionEnabled", rawMaxHdrFusionEnabled)
        DngCaptureDiagnostics.put("capture.requestedOutputScale", superResolutionScale)
        try {
            saveRawStackedPhotoBody(
                resources = resources,
                diagnostics = diagnostics,
                context = context,
                photoId = photoId,
                images = images,
                rotation = rotation,
                aspectRatio = aspectRatio,
                characteristics = characteristics,
                captureResult = captureResult,
                shouldAutoSave = shouldAutoSave || !retainInternalPhoto,
                photoProcessor = photoProcessor,
                sharpeningValue = sharpeningValue,
                noiseReductionValue = noiseReductionValue,
                chromaNoiseReductionValue = chromaNoiseReductionValue,
                photoQuality = photoQuality,
                useSuperResolution = useSuperResolution,
                superResolutionScale = superResolutionScale,
                exposureBias = exposureBias,
                captureExposureCompensationEv = captureExposureCompensationEv,
                exportDngWithRawExport = exportDngWithRawExport,
                retainInternalRaw = retainInternalPhoto && retainInternalRaw,
                retainInternalPhoto = retainInternalPhoto,
                capturePreviewThumbnail = capturePreviewThumbnail,
                frameExposureProducts = frameExposureProducts,
                frameFocusDistances = frameFocusDistances,
                rawStackFrames = rawStackFrames,
                rawMaxHdrFusionEnabled = rawMaxHdrFusionEnabled,
                rawNoiseProfileId = rawNoiseProfileId,
                imagingTuning = imagingTuning,
                imagingTuningJson = imagingTuningJson,
            )
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to savePhoto", e)
            false
        } finally {
            releaseSaveRawStackedPhotoResources(photoId, resources)
        }
    }

    private class SaveRawStackedPhotoResources(
        var ownsDngWriteSlot: Boolean = true,
        var stackProcessor: RawDemosaicProcessor? = null,
        var gpuSourceToRelease: GpuLinearRgbSource? = null,
        var stackedUngradedGpuSourceToRelease: com.hinnka.mycamera.raw.GpuSdrTextureSource? = null,
        var hdrSidecarTexture: RawHdrSidecarTexture? = null,
        var pendingInternalToRelease: PendingInternalBitmap? = null,
        var releaseStackCpuBuffer: (() -> Unit)? = null,
    )

    private suspend fun releaseSaveRawStackedPhotoResources(
        photoId: String,
        resources: SaveRawStackedPhotoResources,
    ) {
        try {
            withContext(NonCancellable) {
                releaseProcessingRawHdrSidecar(photoId, resources.hdrSidecarTexture)
                releasePendingInternalBitmap(photoId, resources.pendingInternalToRelease)
                resources.releaseStackCpuBuffer?.invoke()
                resources.stackProcessor?.releaseGpuSdrTextureSource(resources.stackedUngradedGpuSourceToRelease)
                resources.stackProcessor?.releaseGpuLinearRgbSource(resources.gpuSourceToRelease)
            }
        } finally {
            if (resources.ownsDngWriteSlot) rawDngWriteSlots.release()
        }
    }

    private suspend fun saveRawStackedPhotoBody(
        resources: SaveRawStackedPhotoResources,
        diagnostics: CoroutineContext,
        context: Context,
        photoId: String,
        images: List<SafeImage>,
        rotation: Int,
        aspectRatio: AspectRatio,
        characteristics: CameraCharacteristics?,
        captureResult: CaptureResult?,
        shouldAutoSave: Boolean,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int,
        useSuperResolution: Boolean,
        superResolutionScale: Float,
        exposureBias: Float?,
        captureExposureCompensationEv: Float,
        exportDngWithRawExport: Boolean,
        retainInternalRaw: Boolean,
        retainInternalPhoto: Boolean,
        capturePreviewThumbnail: Bitmap?,
        frameExposureProducts: List<Double?>,
        frameFocusDistances: List<Float?>,
        rawStackFrames: List<RawStackFrame>,
        rawMaxHdrFusionEnabled: Boolean,
        rawNoiseProfileId: String,
        imagingTuning: PhotonImagingProfile,
        imagingTuningJson: String,
    ): Boolean {
        var deferredDngWrite: (suspend () -> Boolean)? = null
        var stackedDngPreview: SuperResolutionDngWriter.EncodedDngPreview? = null
        var stackedUngradedGpuSource: com.hinnka.mycamera.raw.GpuSdrTextureSource? = null
        var stackedUngradedPendingBitmap: PendingInternalBitmap? = null
            val photoDir = getPhotoDir(context, photoId)

            // 预先准备所有文件路径
            val photoFile = File(photoDir, PHOTO_FILE)
            val dngFile = File(photoDir, DNG_FILE)
            val tempFile = File(photoDir, "temp.jpg")

            val metadata = loadMetadata(context, photoId) ?: return false

            characteristics ?: return false
            captureResult ?: return false

            val firstImageWidth = images[0].width
            val firstImageHeight = images[0].height
            DngCaptureDiagnostics.put("capture.cameraId", metadata.cameraId)
            DngCaptureDiagnostics.put("capture.rawMetadataCameraId", characteristics.associatedMetadataCameraId())
            DngCaptureDiagnostics.put("capture.sourceSize", "${firstImageWidth}x$firstImageHeight")
            val configuredCfa = RawCfaCorrection.patternFromMode(metadata.rawCfaCorrectionMode)

            val physicalRawCrop = RawProcessor.resolveCameraRawPhysicalCrop(
                width = firstImageWidth,
                height = firstImageHeight,
                characteristics = characteristics,
                captureResult = captureResult,
                cfaPeriod = configuredCfa?.let { RawCfaCorrection.repeatPatternDim(it)[0] } ?: 2,
            )

            val captureRawMetadata = RawMetadata.create(
                width = firstImageWidth,
                height = firstImageHeight,
                characteristics = characteristics,
                captureResult = captureResult,
                userExposureBias = exposureBias,
                captureExposureCompensationEv = captureExposureCompensationEv,
                colorSpace = RawDemosaicProcessor.getInstance().getRawColorSpace(),
                sourceFormat = images[0].sourceFormat,
            ).let(physicalRawCrop::rebase).copy(
                exposureCompensation = captureExposureCompensationEv,
            )
            val measuredSensorSizeGroup = PhotonSensorSizeGroup.fromPhysicalSize(
                widthMm = captureRawMetadata.sensorPhysicalWidthMm,
                heightMm = captureRawMetadata.sensorPhysicalHeightMm,
            )
            val photonSensorSizeGroup = measuredSensorSizeGroup ?: PhotonSensorSizeGroup.LARGE
            DngCaptureDiagnostics.put("capture.photonSensorSizeGroup", photonSensorSizeGroup.name)
            DngCaptureDiagnostics.put("capture.photonSensorSizeGroupFallback", measuredSensorSizeGroup == null)
            DngCaptureDiagnostics.put("capture.sensorPhysicalWidthMm", captureRawMetadata.sensorPhysicalWidthMm)
            DngCaptureDiagnostics.put("capture.sensorPhysicalHeightMm", captureRawMetadata.sensorPhysicalHeightMm)
            val noiseProfileManager = ContentRepository.getInstance(context).rawNoiseProfileManager
            val noiseProfileSelection = noiseProfileManager.resolveSelection(
                requestedId = rawNoiseProfileId,
            )
            val rawMetadata = captureRawMetadata.withNoiseProfileSelection(noiseProfileSelection).copy(
                photonSensorSizeGroup = photonSensorSizeGroup,
                photonImagingTuning = imagingTuning,
            )
            val captureRawDefaultCrop = physicalRawCrop.outputBounds
            val captureBlackBorderCrop =
                RawDefaultCropOverride.resolveRawBlackBorderDefaultCrop(
                    width = physicalRawCrop.width,
                    height = physicalRawCrop.height,
                    rawBlackBorderCrop = metadata.rawBlackBorderCrop,
                    metadataDefaultCrop = captureRawDefaultCrop,
                ) ?: captureRawDefaultCrop
            val captureProcessingBounds = RawDefaultCropOverride.resolveOutputSourceBounds(
                width = physicalRawCrop.width,
                height = physicalRawCrop.height,
                aspectRatio = aspectRatio,
                userCrop = null,
                metadataDefaultCrop = captureBlackBorderCrop,
            )
            val stackBlackLevel = RawProcessor.resolveBlackLevelForMode(
                defaultBlackLevel = rawMetadata.blackLevel,
                blackLevelMode = metadata.rawBlackLevelMode,
                customBlackLevel = metadata.rawCustomBlackLevel
            )
            if (!rawMetadata.blackLevel.contentEquals(stackBlackLevel)) {
                PLog.d(
                    TAG,
                    "RAW stack black level override mode=${metadata.rawBlackLevelMode} value=${stackBlackLevel.joinToString()}"
                )
            }
            val stackWhiteLevel = RawProcessor.resolveWhiteLevelForMode(
                defaultWhiteLevel = rawMetadata.whiteLevel,
                whiteLevelMode = metadata.rawWhiteLevelMode,
                customWhiteLevel = metadata.rawCustomWhiteLevel
            ).toInt()
            if (stackWhiteLevel != rawMetadata.whiteLevel.toInt()) {
                PLog.d(TAG, "RAW stack white level override mode=${metadata.rawWhiteLevelMode} value=$stackWhiteLevel")
            }
            val stackCfaPattern = RawProcessor.resolveCfaPatternForMode(
                defaultCfaPattern = rawMetadata.cfaPattern,
                cfaCorrectionMode = metadata.rawCfaCorrectionMode
            )
            if (stackCfaPattern != rawMetadata.cfaPattern) {
                PLog.d(
                    TAG,
                    "RAW stack CFA override mode=${metadata.rawCfaCorrectionMode} cfa=${rawMetadata.cfaPattern}->$stackCfaPattern"
                )
            }

            val rawStackOutputScale = if (useSuperResolution) {
                MultiFrameConfig.normalizeOutputScale(superResolutionScale)
            } else {
                1f
            }
            val applyRawLensShading = resolveRawLensShadingCorrectionEnabled(context, metadata)
            val captureExposureMode = metadata.rawToneMappingParameters.adaptiveExposureMode
            var selectedCaptureCfaMeter: RawCaptureCfaMeter? = null
            val prepareBaseFrame: ((RawStackFrame) -> Boolean)? = if (
                captureExposureMode.generatesProfileGainTableMap &&
                    stackCfaPattern in RawMetadata.CFA_RGGB..RawMetadata.CFA_QUAD_8X8_BGGR
            ) {
                val meteringBounds = Rect(captureProcessingBounds).apply {
                    offset(physicalRawCrop.sourceBounds.left, physicalRawCrop.sourceBounds.top)
                }
                val meteringCrop = physicalRawCrop.withSourceBounds(meteringBounds)
                val prepare: (RawStackFrame) -> Boolean = prepare@{ frame ->
                    val baseCaptureResult = frame.captureResult ?: captureResult.takeIf {
                        frame.frameNumber < 0 || it.frameNumber == frame.frameNumber
                    } ?: return@prepare false
                    val image = frame.image
                    val plane = image.planes.singleOrNull() ?: return@prepare false
                    val pixelStride = plane.pixelStride
                    if (pixelStride <= 0 || pixelStride % Short.SIZE_BYTES != 0 ||
                        plane.rowStride % Short.SIZE_BYTES != 0
                    ) {
                        return@prepare false
                    }
                    val frameMetadata = RawMetadata.create(
                        width = image.width,
                        height = image.height,
                        characteristics = frame.captureCharacteristics ?: characteristics,
                        captureResult = baseCaptureResult,
                        userExposureBias = exposureBias,
                        captureExposureCompensationEv = captureExposureCompensationEv,
                        colorSpace = RawColorSpace.ProPhoto,
                        sourceFormat = image.sourceFormat,
                        includeLensShadingMap = applyRawLensShading,
                    ).let(meteringCrop::rebase)
                    val meteringMetadata = frameMetadata.copy(
                        cfaPattern = stackCfaPattern,
                        photonImagingTuning = imagingTuning,
                        blackLevel = RawProcessor.resolveBlackLevelForMode(
                            frameMetadata.blackLevel, metadata.rawBlackLevelMode, metadata.rawCustomBlackLevel,
                        ),
                        whiteLevel = RawProcessor.resolveWhiteLevelForMode(
                            frameMetadata.whiteLevel, metadata.rawWhiteLevelMode, metadata.rawCustomWhiteLevel,
                        ),
                        iso = frame.sensitivityIso.takeIf { it > 0 } ?: frameMetadata.iso,
                        shutterSpeed = frame.exposureTimeNs.takeIf { it > 0 } ?: frameMetadata.shutterSpeed,
                        minimumSensitivityIso = frame.minimumSensitivityIso.takeIf { it > 0 }
                            ?: frameMetadata.minimumSensitivityIso,
                    )
                    val samples = plane.buffer.duplicate().order(ByteOrder.nativeOrder())
                    samples.rewind()
                    selectedCaptureCfaMeter = RawFastMomentsCfaMeter.prepare(
                        samples = samples,
                        width = image.width,
                        height = image.height,
                        sourceBounds = meteringBounds,
                        metadata = meteringMetadata,
                        frameNumber = baseCaptureResult.frameNumber,
                        rowStrideBytes = plane.rowStride,
                        columnStrideBytes = pixelStride,
                        cfaOriginX = physicalRawCrop.activeSourceBounds.left,
                        cfaOriginY = physicalRawCrop.activeSourceBounds.top,
                    )
                    selectedCaptureCfaMeter != null
                }
                prepare
            } else null
            val effectiveRawStackFrames = if (rawStackFrames.size == images.size &&
                rawStackFrames.indices.all { rawStackFrames[it].image === images[it] }
            ) {
                if (!RawProcessor.isBlackLevelOverrideMode(metadata.rawBlackLevelMode)) {
                    rawStackFrames
                } else {
                    // A configured override is authoritative for every frame in the burst.
                    rawStackFrames.map { frame ->
                        frame.copy(dynamicBlackLevelByCfaPosition = null)
                    }
                }
            } else {
                images.mapIndexed { index, image ->
                    RawStackFrame(
                        image = image,
                        exposureTimeNs = rawMetadata.shutterSpeed,
                        sensitivityIso = rawMetadata.iso,
                        minimumSensitivityIso = rawMetadata.minimumSensitivityIso,
                        maximumAnalogSensitivityIso = rawMetadata.maxAnalogSensitivity,
                        exposureProduct = frameExposureProducts.getOrNull(index)
                            ?.takeIf { it.isFinite() && it > 0.0 }
                            ?: 1.0,
                        focusDistanceDiopters = frameFocusDistances.getOrNull(index)
                            ?.takeIf { it.isFinite() }
                            ?: Float.NaN,
                        // The stacker resolves Camera2 versus calibrated profiles itself so that a
                        // canonical profile is never reinterpreted as CFA-phase-ordered Camera2.
                        channelNoiseProfile = captureRawMetadata.channelNoiseProfile
                            .takeIf { it.size >= 8 },
                    )
                }
            }
            val processor = RawDemosaicProcessor.getInstance()
            resources.stackProcessor = processor
            DngCaptureDiagnostics.put("merge.outputMode", MgcSpatialOutputMode.RGB.name)
            DngCaptureDiagnostics.put("merge.outputScale", rawStackOutputScale)
            DngCaptureDiagnostics.put("merge.blackLevel", stackBlackLevel.contentToString())
            DngCaptureDiagnostics.put("merge.whiteLevel", stackWhiteLevel)
            DngCaptureDiagnostics.put("merge.cfaPattern", stackCfaPattern)
            DngCaptureDiagnostics.put("merge.noiseProfileId", noiseProfileSelection.id)
            DngCaptureDiagnostics.put("merge.whiteBalance", rawMetadata.whiteBalanceGains.contentToString())
            effectiveRawStackFrames.forEachIndexed { index, frame ->
                val key = "frame.$index"
                DngCaptureDiagnostics.put("$key.sensorTimestampNs", frame.sensorTimestampNs)
                DngCaptureDiagnostics.put("$key.frameNumber", frame.frameNumber)
                DngCaptureDiagnostics.put("$key.role", frame.role.name)
                DngCaptureDiagnostics.put("$key.exposureTimeNs", frame.exposureTimeNs)
                DngCaptureDiagnostics.put("$key.iso", frame.sensitivityIso)
                DngCaptureDiagnostics.put("$key.exposureProduct", frame.exposureProduct)
                DngCaptureDiagnostics.put("$key.desiredExposureProduct", frame.desiredExposureProduct)
                DngCaptureDiagnostics.put("$key.focusDistanceDiopters", frame.focusDistanceDiopters)
                DngCaptureDiagnostics.put("$key.rollingShutterSkewNs", frame.rollingShutterSkewNs)
                val cameraPlane = frame.image.image.planes.firstOrNull()
                DngCaptureDiagnostics.put("$key.format", frame.image.sourceFormat)
                DngCaptureDiagnostics.put("$key.rowStride", cameraPlane?.rowStride)
                DngCaptureDiagnostics.put("$key.pixelStride", cameraPlane?.pixelStride)
                DngCaptureDiagnostics.put("$key.blackLevel", frame.dynamicBlackLevelByCfaPosition?.contentToString())
                DngCaptureDiagnostics.put("$key.noiseProfile", frame.channelNoiseProfile?.contentToString())
            }
            RawBurstCapture.captureIfEnabled(
                context = context,
                captureId = photoId,
                frames = effectiveRawStackFrames,
                sourceBounds = physicalRawCrop.sourceBounds,
                cfaPattern = stackCfaPattern,
                whiteLevel = stackWhiteLevel,
                blackLevel = stackBlackLevel,
                whiteBalanceGains = rawMetadata.whiteBalanceGains,
                cameraWhite = rawMetadata.cameraWhite,
                noiseProfileSelection = noiseProfileSelection,
                lensShading = rawMetadata.lensShadingMap,
                lensShadingWidth = rawMetadata.lensShadingMapWidth,
                lensShadingHeight = rawMetadata.lensShadingMapHeight,
                applyLensShadingCorrection = applyRawLensShading,
                enableHdrFusion = rawMaxHdrFusionEnabled,
                photonSensorSizeGroup = photonSensorSizeGroup,
                imagingTuningJson = imagingTuningJson,
                cameraId = metadata.cameraId,
                rawMetadataCameraId = characteristics.associatedMetadataCameraId(),
            )
            val rawStackResult = processor.runStackingOnGlContext {
                MultiFrameStacker.processBurstRaw(
                    frames = effectiveRawStackFrames,
                    cfaPattern = stackCfaPattern,
                    masterBlackLevel = stackBlackLevel,
                    whiteLevel = stackWhiteLevel,
                    whiteBalanceGains = rawMetadata.whiteBalanceGains,
                    noiseProfileSelection = noiseProfileSelection,
                    lensShading = rawMetadata.lensShadingMap,
                    lensShadingWidth = rawMetadata.lensShadingMapWidth,
                    lensShadingHeight = rawMetadata.lensShadingMapHeight,
                    applyLensShadingCorrection = applyRawLensShading,
                    sourceBounds = physicalRawCrop.sourceBounds,
                    useCurrentGlContext = true,
                    exportGpuLinearRgbSource = true,
                    gpuLinearRgbStorage = GpuLinearRgbStorage.RGBA16UI,
                    enableHdrFusion = rawMaxHdrFusionEnabled,
                    imagingTuning = imagingTuning,
                    monochromeMode = metadata.isMonochromeCapture,
                    prepareBaseFrame = prepareBaseFrame,
                )
            }

            val finalStackResult = rawStackResult ?: return false
            selectedCaptureCfaMeter = selectedCaptureCfaMeter
                ?.withExposureNormalizationScale(finalStackResult.exposureNormalizationScale)
            DngCaptureDiagnostics.put("merge.mergedFrameCount", finalStackResult.mergedFrameCount)
            DngCaptureDiagnostics.put("merge.outputSize", "${finalStackResult.width}x${finalStackResult.height}")
            DngCaptureDiagnostics.put("merge.exposureNormalizationScale", finalStackResult.exposureNormalizationScale)
            DngCaptureDiagnostics.put("merge.baselineExposureEv", finalStackResult.baselineExposureEv)
            DngCaptureDiagnostics.put("merge.tuningSnr", finalStackResult.mgcDenoiseTuningSnr)
            DngCaptureDiagnostics.put("sharpen.tuningSnr", finalStackResult.mgcSharpenTuningSnr)
            DngCaptureDiagnostics.put("capture.aeBaseFrameNumber", selectedCaptureCfaMeter?.frameNumber)
            DngCaptureDiagnostics.put("merge.readNoise", finalStackResult.mgcDenoiseReadNoise?.contentToString())
            DngCaptureDiagnostics.put("merge.shotNoise", finalStackResult.mgcDenoiseShotNoise?.contentToString())
            resources.gpuSourceToRelease = finalStackResult.gpuLinearRgbSource
            fun releaseInitialFusedBuffer() {
                val buffer = finalStackResult.fusedBayerBuffer ?: return
                finalStackResult.fusedBayerBuffer = null
                if (finalStackResult.fusedBayerUsesNativeAllocator) {
                    LargeDirectBuffer.free(buffer)
                    PLog.d(TAG, "Released initial stacked RAW CPU buffer")
                }
            }
            resources.releaseStackCpuBuffer = ::releaseInitialFusedBuffer

            val mergeInputSamples = finalStackResult.inputColStepSamples ?: 3
            val mergeInputRowStepSamples = finalStackResult.inputRowStepSamples
                ?: finalStackResult.width * mergeInputSamples
            val reconstructedQuad = RawMetadata.isQuadBayer(stackCfaPattern)
            val mergeOutputMetadata = rawMetadata.copy(
                width = finalStackResult.width,
                height = finalStackResult.height,
                cfaPattern = if (reconstructedQuad) {
                    RawCfaCorrection.baseBayerPattern(stackCfaPattern)
                } else {
                    rawMetadata.cfaPattern
                },
                blackLevel = if (finalStackResult.isNormalizedSensorData) {
                    finalStackResult.blackLevel.copyOf()
                } else {
                    stackBlackLevel.copyOf()
                },
                whiteLevel = if (finalStackResult.isNormalizedSensorData) {
                    65535f
                } else {
                    stackWhiteLevel.toFloat()
                },
                frameCount = finalStackResult.mergedFrameCount,
                mgcDenoiseCorrelation = finalStackResult.mgcDenoiseCorrelation,
                mgcDenoiseReadNoise = finalStackResult.mgcDenoiseReadNoise,
                mgcDenoiseShotNoise = finalStackResult.mgcDenoiseShotNoise,
                mgcSpatialStrengthMap = finalStackResult.mgcSpatialStrengthMap,
                mgcDenoiseTuningSnr = finalStackResult.mgcDenoiseTuningSnr,
                mgcSharpenTuningSnr = finalStackResult.mgcSharpenTuningSnr,
                mgcSharpenAttenuationScale =
                    finalStackResult.mgcSharpenAttenuationScale,
                captureCfaMeter = selectedCaptureCfaMeter,
            )
            // Never bake denoise into the LinearRaw DNG: hand off un-denoised normalized pixels
            // and apply multi-frame MGC denoise non-destructively during RAW development and edit.
            DngCaptureDiagnostics.put("denoise.mode", MgcSabreGpuDenoiseMode.BYPASS_DEFAULT_DENOISE.name)
            DngCaptureDiagnostics.put("denoise.requested", false)
            DngCaptureDiagnostics.put("denoise.lumaStrength", noiseReductionValue)
            DngCaptureDiagnostics.put("denoise.chromaStrength", chromaNoiseReductionValue)
            val defaultDenoised = processor.processMgcSabreGpuLinearRgb(
                rawData = finalStackResult.fusedBayerBuffer,
                width = finalStackResult.width,
                height = finalStackResult.height,
                rowStride = mergeInputRowStepSamples * Short.SIZE_BYTES,
                samplesPerPixel = mergeInputSamples,
                gpuLinearRgbSource = finalStackResult.gpuLinearRgbSource,
                metadata = mergeOutputMetadata,
                sourcePixelsIncludeLensShadingCorrection =
                    finalStackResult.lensShadingCorrectionApplied,
                applyLensShadingCorrection = applyRawLensShading,
                mode = MgcSabreGpuDenoiseMode.BYPASS_DEFAULT_DENOISE,
                lumaStrengthScale = 0f,
                chromaStrengthScale = 0f,
            )
            if (defaultDenoised == null) {
                PLog.e(
                    TAG,
                    "RAW stack aborted: MGC Sabre processing did not produce a GPU LinearRaw source",
                )
                return false
            }
            val defaultDenoisedGpuSource = defaultDenoised.gpuLinearRgbSource
            releaseInitialFusedBuffer()
            resources.gpuSourceToRelease = defaultDenoisedGpuSource
            if (finalStackResult.gpuLinearRgbSource?.textureId !=
                defaultDenoisedGpuSource.textureId
            ) {
                processor.releaseGpuLinearRgbSource(finalStackResult.gpuLinearRgbSource)
            }
            val lscForDenoise = mergeOutputMetadata.takeIf { defaultDenoised.pixelsIncludeLensShadingCorrection }
            val stackedRawMetadata = mergeOutputMetadata.copy(
                blackLevel = FloatArray(4),
                whiteLevel = 65535f,
                frameCount = 1,
                lensShadingMap = lscForDenoise?.lensShadingMap,
                lensShadingMapWidth = lscForDenoise?.lensShadingMapWidth ?: 0,
                lensShadingMapHeight = lscForDenoise?.lensShadingMapHeight ?: 0,
                lensShadingMapGrid = lscForDenoise?.lensShadingMapGrid,
                mgcDenoiseReadNoise = null,
                mgcDenoiseShotNoise = null,
            )

            val stackedMetadata = metadata
                .withNormalizedRawLevelCorrectionsCleared("MGC un-denoised RAW stack")
                .copy(
                    cropRegion = null,
                    rawCfaCorrectionMode = if (reconstructedQuad) null else metadata.rawCfaCorrectionMode,
                    customProperties = RawOutputScaling.write(
                        RawDigitalZoomResampling.resolveCaptureProperties(
                            metadata.customProperties, physicalRawCrop, metadata.rawBlackBorderCrop,
                        ),
                        rawStackOutputScale,
                        metadata.rawOutputUpscaleMode,
                    ),
                    // Denoise is applied non-destructively at RAW develop time, never baked into DNG.
                    rawDenoiseValue = null,
                    rawChromaDenoiseValue = null,
                )

            var updatedMetadata: MediaMetadata = stackedMetadata
            val jpegRenderSettings = resolveRawJpegRenderSettings(
                context,
                stackedMetadata,
                capturedNoiseProfileId = noiseProfileSelection.id,
            )
            val rawSharpening = updatedMetadata.sharpening
                ?: RawSharpeningDefaults.normalize(sharpeningValue)
            val rawNoiseReduction = resolveNoiseReduction(updatedMetadata, noiseReductionValue)
            val rawChromaNoiseReduction = updatedMetadata.chromaNoiseReduction
                ?: ChromaDenoiseDefaults.forRawCapture(chromaNoiseReductionValue)
            var adrcReplayRawMeta: RawMetadata = rawMetadata
            var adrcReplayBaselineEv: Float = finalStackResult.baselineExposureEv ?: 0f
            var adrcReplayStatsBounds: Rect? = null
            val rawResult = try {
                val imageLayout = SuperResolutionDngWriter.ImageLayout.LINEAR_RAW_RGB
                val inputSamplesPerPixel = 3
                val inputRowStepSamples = finalStackResult.width * inputSamplesPerPixel
                val dngDefaultCrop = RawDefaultCropOverride.scaleToSize(
                    crop = captureProcessingBounds,
                    sourceWidth = physicalRawCrop.width,
                    sourceHeight = physicalRawCrop.height,
                    targetWidth = finalStackResult.width,
                    targetHeight = finalStackResult.height,
                ) ?: Rect(0, 0, finalStackResult.width and -2, finalStackResult.height and -2)
                val profileOptions = rawDngProfilePreparationOptions(
                    context = context,
                    metadata = stackedMetadata,
                    width = finalStackResult.width,
                    height = finalStackResult.height,
                    defaultCrop = dngDefaultCrop,
                    cropRegion = null,
                    aspectRatio = aspectRatio,
                    rotation = rotation,
                    capturePreviewThumbnail = capturePreviewThumbnail,
                    viewfinderMirroredHorizontally = characteristics.get(
                        CameraCharacteristics.LENS_FACING,
                    ) == CameraCharacteristics.LENS_FACING_FRONT,
                    viewfinderPreviewToCaptureRotationDegrees =
                        viewfinderPreviewToCaptureRotationDegrees(rotation, characteristics),
                )
                // The written pixels are the merge output: their DNG NoiseProfile is the merge's
                // output noise model, not the reference frame's single-frame Camera2 model.
                val mergedNoiseProfile = DngNoiseProfile.fromMergedModel(
                    read = mergeOutputMetadata.mgcDenoiseReadNoise,
                    shot = mergeOutputMetadata.mgcDenoiseShotNoise,
                )
                val profileStartMs = System.currentTimeMillis()
                val dngProfilePreparation = RawProcessor.prepareRawDngProfile(
                    rawBuffer = null,
                    gpuLinearRgbSource = defaultDenoisedGpuSource,
                    width = finalStackResult.width,
                    height = finalStackResult.height,
                    characteristics = characteristics,
                    captureResult = captureResult,
                    captureExposureCompensationEv = captureExposureCompensationEv,
                    cfaPattern = mergeOutputMetadata.cfaPattern,
                    blackLevel = FloatArray(4),
                    whiteLevel = 65535,
                    valueDomain = RawProcessor.RawBufferValueDomain.NORMALIZED_SENSOR_RANGE,
                    cfaCorrectionMode = stackedMetadata.rawCfaCorrectionMode,
                    baselineExposureEv = finalStackResult.baselineExposureEv,
                    imageLayout = imageLayout,
                    inputRowStepSamples = inputRowStepSamples,
                    inputColStepSamples = inputSamplesPerPixel,
                    pixelsIncludeLensShadingCorrection =
                        defaultDenoised.pixelsIncludeLensShadingCorrection,
                    options = profileOptions,
                    defaultCrop = dngDefaultCrop,
                    physicalRawCrop = physicalRawCrop,
                    noiseProfile = mergedNoiseProfile,
                    captureCfaMeter = selectedCaptureCfaMeter,
                    imagingTuning = imagingTuning,
                )
                if (dngProfilePreparation == null) {
                    PLog.e(TAG, "Failed to prepare shared RAW render/DNG profile")
                    null
                } else {
                adrcReplayBaselineEv = dngProfilePreparation.baselineExposureEv
                adrcReplayStatsBounds = profileOptions.statsBounds
                updatedMetadata = updatedMetadata.copy(
                    customProperties = RawMgcTuningSnr.write(
                        RawPhotonHdrMetadata.write(
                            updatedMetadata.customProperties,
                            dngProfilePreparation.hdrRatio,
                            dngProfilePreparation.finalShortGain,
                        ),
                        sharpen = finalStackResult.mgcSharpenTuningSnr,
                        denoise = finalStackResult.mgcDenoiseTuningSnr,
                        photonSensorSizeGroup = photonSensorSizeGroup,
                        imagingTuningJson = imagingTuningJson,
                        sharpenAttenuationScale = finalStackResult.mgcSharpenAttenuationScale,
                        sharpenUsesFinishSnr = mergeOutputMetadata.resolvedPhotonImagingTuning
                            .sharpen.v25Nodes != null,
                    ),
                )
                val profileElapsedMs = System.currentTimeMillis() - profileStartMs
                val shouldExportDng = shouldAutoSave && exportDngWithRawExport
                val shouldProduceDng = retainInternalRaw || shouldExportDng
                val targetDngFile = if (retainInternalRaw) dngFile else File(photoDir, "temp_export_raw.dng")
                val fallbackDngFile = if (retainInternalRaw) dngFile else File(photoDir, "temp_render_raw.dng")

                suspend fun materializeAndPersistDng(
                    outputDngFile: File = targetDngFile,
                    writeMgcStrengthStore: Boolean = retainInternalRaw,
                ): Boolean {
                    if (writeMgcStrengthStore) {
                        MgcDenoiseStrengthStore.write(
                            photoDir = photoDir,
                            strengthMap = finalStackResult.mgcSpatialStrengthMap,
                            lensShadingMap = lscForDenoise?.lensShadingMap,
                            lensShadingMapWidth = lscForDenoise?.lensShadingMapWidth ?: 0,
                            lensShadingMapHeight = lscForDenoise?.lensShadingMapHeight ?: 0,
                            lensShadingMapGrid = lscForDenoise?.lensShadingMapGrid,
                        )
                    }
                    val originalWasMissing = retainInternalPhoto && (!photoFile.exists() || photoFile.length() == 0L)
                    var requestedOriginalWithDng = false
                    val previewForDng = stackedDngPreview ?: stackedUngradedGpuSource?.let { source ->
                        stackedUngradedGpuSource = null
                        val originalOutput = photoFile.takeIf { originalWasMissing && !updatedMetadata.isMirrored }
                        requestedOriginalWithDng = originalOutput != null
                        processor.materializeGpuSdrTextureToDngPreview(
                            source = source,
                            rotationDegrees = rotation,
                            originalJpegOutputFile = originalOutput,
                            originalQuality = photoQuality,
                        )
                    } ?: stackedUngradedPendingBitmap?.let { pending ->
                        stackedUngradedPendingBitmap = null
                        val originalOutput = photoFile.takeIf { originalWasMissing }
                        requestedOriginalWithDng = originalOutput != null
                        try {
                            synchronized(pending.lock) {
                                if (!pending.recycled && !pending.bitmap.isRecycled) {
                                    SuperResolutionDngWriter.buildSensorOrientedPreviewJpeg(
                                        displayBitmap = pending.bitmap,
                                        rotationDegrees = rotation,
                                        originalJpegOutputFile = originalOutput,
                                        originalQuality = photoQuality,
                                    )
                                } else {
                                    null
                                }
                            }
                        } finally {
                            releasePendingInternalBitmap(photoId, pending)
                        }
                    }
                    if (requestedOriginalWithDng && photoFile.exists() && photoFile.length() > 0L) {
                        val originalRenderSettings = jpegRenderSettings.copy(
                            mgcSharpenAttenuationScale = finalStackResult.mgcSharpenAttenuationScale,
                        )
                        updateMetadata(context.applicationContext, photoId) { current ->
                            RawHdrSidecarStore.recordOriginalSource(photoFile, current, originalRenderSettings)
                        }
                        PLog.i(
                            TAG,
                            "RAW output schedule stage=ORIGINAL_JPEG_PUBLISHED_WITH_DNG photo=$photoId bytes=${photoFile.length()}",
                        )
                    }
                    val dngBuffer = processor.materializeGpuLinearRgbSource(
                        defaultDenoisedGpuSource,
                    ) ?: return false
                    return try {
                        trySaveStackedRawDng(
                            context = context,
                            photoId = photoId,
                            dngFile = outputDngFile,
                            fusedBayerBuffer = dngBuffer,
                            width = finalStackResult.width,
                            height = finalStackResult.height,
                            rawMetadata = stackedRawMetadata,
                            stackBlackLevel = FloatArray(4),
                            stackWhiteLevel = 65535,
                            isNormalizedSensorData = true,
                            characteristics = characteristics,
                            captureResult = captureResult,
                            rotation = rotation,
                            aspectRatio = aspectRatio,
                            capturePreviewThumbnail = capturePreviewThumbnail,
                            thumbnail = null,
                            encodedPreview = previewForDng,
                            metadata = stackedMetadata,
                            imageLayout = imageLayout,
                            compression = SuperResolutionDngWriter.Compression.JPEG_LOSSLESS,
                            inputRowStepSamples = inputRowStepSamples,
                            inputColStepSamples = inputSamplesPerPixel,
                            pixelsIncludeLensShadingCorrection =
                                defaultDenoised.pixelsIncludeLensShadingCorrection,
                            baselineExposureEv = finalStackResult.baselineExposureEv,
                            preparedDngProfile = dngProfilePreparation,
                            preparedProfileOptions = profileOptions,
                            defaultCrop = dngDefaultCrop,
                            noiseProfile = mergedNoiseProfile,
                        )
                    } finally {
                        LargeDirectBuffer.free(dngBuffer)
                    }
                }

                suspend fun renderPersistedDng(sourceDngFile: File = fallbackDngFile) = processor.processForHdrSources(
                    context,
                    sourceDngFile.absolutePath,
                    includeHdrReference = updatedMetadata.manualHdrEffectEnabled && shouldAutoSave,
                    includeHdrSidecar = updatedMetadata.manualHdrEffectEnabled && supportsRawHdrSidecar(updatedMetadata),
                    photonHdrRatio = dngProfilePreparation.hdrRatio,
                    photonSourceToShortGain = dngProfilePreparation.finalShortGain,
                    aspectRatio = aspectRatio,
                    cropRegion = updatedMetadata.cropRegion,
                    rotation = rotation,
                    exposureBias = exposureBias ?: 0f,
                    rawExposureCompensation = updatedMetadata.rawExposureCompensation ?: 0f,
                    rawMeteringMode = updatedMetadata.rawMeteringModeOverride,
                    capturedRawMeteringMode = updatedMetadata.capturedRawMeteringMode,
                    rawHighlightsAdjustment = updatedMetadata.rawHighlightsAdjustment ?: 0f,
                    rawShadowsAdjustment = updatedMetadata.rawShadowsAdjustment ?: 0f,
                    rawBlackPointCorrection = updatedMetadata.rawBlackPointCorrection ?: 0f,
                    rawWhitePointCorrection = updatedMetadata.rawWhitePointCorrection ?: 0f,
                    applyLensShadingCorrection = jpegRenderSettings.applyLensShadingCorrection,
                    mgcTuningSnr = RawMgcTuningSnr.read(updatedMetadata.customProperties),
                    rawBlackLevelMode = updatedMetadata.rawBlackLevelMode,
                    rawCustomBlackLevel = updatedMetadata.rawCustomBlackLevel,
                    rawWhiteLevelMode = updatedMetadata.rawWhiteLevelMode,
                    rawCustomWhiteLevel = updatedMetadata.rawCustomWhiteLevel,
                    sharpeningValue = rawSharpening,
                    processLocalMgcSharpenTuningSnr = finalStackResult.mgcSharpenTuningSnr,
                    processLocalMgcSharpenAttenuationScale =
                        finalStackResult.mgcSharpenAttenuationScale,
                    denoiseValue = rawNoiseReduction,
                    chromaDenoiseValue = rawChromaNoiseReduction,
                    rawDcpId = updatedMetadata.rawDcpId,
                rawCalibrationDcpId = updatedMetadata.rawCalibrationDcpId,
                    rawEmbeddedDngProfileId = updatedMetadata.rawEmbeddedDngProfileId,
                    rawNoiseProfileId = jpegRenderSettings.rawNoiseProfileId,
                    rawHncsProfileId = updatedMetadata.rawHncsProfileId,
                    rawHncsRenderIntent = updatedMetadata.rawHncsRenderIntent,
                    rawHncsFilmCurveMode = updatedMetadata.rawHncsFilmCurveMode,
                    rawRenderingEngine = updatedMetadata.rawRenderingEngine,
                    rawToneMappingParameters = updatedMetadata.rawToneMappingParameters,
                    rawCfaCorrectionMode = updatedMetadata.rawCfaCorrectionMode,
                    rawBlackBorderCrop = updatedMetadata.rawBlackBorderCrop,
                    rawOutputScale = RawOutputScaling.read(updatedMetadata.customProperties),
                    rawOutputUpscaleMode = updatedMetadata.rawOutputUpscaleMode,
                    rawDemosaicAlgorithm = RawDemosaicAlgorithm.readCaptureProperty(updatedMetadata.customProperties),
                    rawPhysicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(updatedMetadata.customProperties),
                    spectralFilmStock = updatedMetadata.spectralFilmStock,
                    spectralFilmPrint = updatedMetadata.spectralFilmPrint,
                    spectralFilmTuning = updatedMetadata.decodeSpectralFilmTuning(),
                    fotufilmDocument = FotufilmDocumentStorage.decode(updatedMetadata.fotufilmDocument, "photo metadata"),
                    onMetadata = { raw -> updatedMetadata = updatedMetadata.merge(raw) },
                )

                val directBufferCompatible =
                    RawProcessor.canRenderDngBufferDirectly(
                        width = finalStackResult.width,
                        height = finalStackResult.height,
                        characteristics = characteristics,
                    )
                val renderMetadata = if (directBufferCompatible) {
                    RawProcessor.buildLinearDngRenderMetadata(
                        width = finalStackResult.width,
                        height = finalStackResult.height,
                        characteristics = characteristics,
                        captureResult = captureResult,
                        baseMetadata = stackedRawMetadata,
                        defaultCrop = dngDefaultCrop,
                        rotation = rotation,
                        profilePreparation = dngProfilePreparation,
                        noiseProfile = mergedNoiseProfile,
                    )
                } else {
                    null
                }
                if (renderMetadata != null) {
                    adrcReplayRawMeta = renderMetadata
                }
                val embeddedRenderPlan = renderMetadata?.let { preparedMetadata ->
                    SuperResolutionDngWriter.resolveEmbeddedRenderPlan(
                        characteristics = characteristics,
                        captureResult = captureResult,
                        metadata = preparedMetadata,
                        imageLayout = imageLayout,
                        // Use the final prepared profile for the pre-persistence render as well as
                        // for DNG serialization, so both paths resolve the same black-render mode.
                        profileGainTableMap = preparedMetadata.profileGainTableMap,
                        profileToneCurve = null,
                    )
                }
                val canBypassDngPixels = directBufferCompatible &&
                    renderMetadata != null && embeddedRenderPlan != null
                val inlineLutStack = resolveInlineRawLutStack(
                    context = context,
                    photoProcessor = photoProcessor,
                    metadata = updatedMetadata,
                    shouldAutoSave = shouldAutoSave,
                )

                if (canBypassDngPixels) {
                    val renderStartMs = System.currentTimeMillis()
                    val inMemoryResult = processor.processDngBufferForHdrSources(
                        context = context,
                        includeHdrReference = updatedMetadata.manualHdrEffectEnabled && shouldAutoSave,
                        includeHdrSidecar = updatedMetadata.manualHdrEffectEnabled && supportsRawHdrSidecar(updatedMetadata),
                        photonHdrRatio = dngProfilePreparation.hdrRatio,
                        photonSourceToShortGain = dngProfilePreparation.finalShortGain,
                        rawData = null,
                        width = finalStackResult.width,
                        height = finalStackResult.height,
                        rowStride = inputRowStepSamples * Short.SIZE_BYTES,
                        samplesPerPixel = inputSamplesPerPixel,
                        gpuLinearRgbSource = defaultDenoisedGpuSource,
                        metadata = checkNotNull(renderMetadata),
                        aspectRatio = aspectRatio,
                        cropRegion = updatedMetadata.cropRegion,
                        rotation = rotation,
                        exposureBias = exposureBias ?: 0f,
                        rawExposureCompensation = updatedMetadata.rawExposureCompensation ?: 0f,
                        rawAutoExposure = updatedMetadata.rawAutoExposure == true,
                        rawMeteringMode = updatedMetadata.rawMeteringModeOverride,
                        capturedRawMeteringMode = updatedMetadata.capturedRawMeteringMode,
                        rawHighlightsAdjustment = updatedMetadata.rawHighlightsAdjustment ?: 0f,
                        rawShadowsAdjustment = updatedMetadata.rawShadowsAdjustment ?: 0f,
                        rawBlackPointCorrection = updatedMetadata.rawBlackPointCorrection ?: 0f,
                        rawWhitePointCorrection = updatedMetadata.rawWhitePointCorrection ?: 0f,
                        applyLensShadingCorrection = jpegRenderSettings.applyLensShadingCorrection,
                        mgcTuningSnr = RawMgcTuningSnr.read(updatedMetadata.customProperties),
                        rawBlackLevelMode = updatedMetadata.rawBlackLevelMode,
                        rawCustomBlackLevel = updatedMetadata.rawCustomBlackLevel,
                        rawWhiteLevelMode = updatedMetadata.rawWhiteLevelMode,
                        rawCustomWhiteLevel = updatedMetadata.rawCustomWhiteLevel,
                        sharpeningValue = rawSharpening,
                        denoiseValue = rawNoiseReduction,
                        chromaDenoiseValue = rawChromaNoiseReduction,
                        rawDcpId = updatedMetadata.rawDcpId,
                rawCalibrationDcpId = updatedMetadata.rawCalibrationDcpId,
                        rawEmbeddedDngProfileId = updatedMetadata.rawEmbeddedDngProfileId,
                        rawNoiseProfileId = jpegRenderSettings.rawNoiseProfileId,
                        rawHncsProfileId = updatedMetadata.rawHncsProfileId,
                        rawHncsRenderIntent = updatedMetadata.rawHncsRenderIntent,
                        rawHncsFilmCurveMode = updatedMetadata.rawHncsFilmCurveMode,
                        embeddedDngRenderPlan = checkNotNull(embeddedRenderPlan),
                        rawRenderingEngine = updatedMetadata.rawRenderingEngine,
                        rawToneMappingParameters = updatedMetadata.rawToneMappingParameters,
                        rawCfaCorrectionMode = updatedMetadata.rawCfaCorrectionMode,
                        rawBlackBorderCrop = updatedMetadata.rawBlackBorderCrop,
                        rawOutputScale = RawOutputScaling.read(updatedMetadata.customProperties),
                        rawOutputUpscaleMode = updatedMetadata.rawOutputUpscaleMode,
                        rawPhysicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(updatedMetadata.customProperties),
                        spectralFilmStock = updatedMetadata.spectralFilmStock,
                        spectralFilmPrint = updatedMetadata.spectralFilmPrint,
                        spectralFilmTuning = updatedMetadata.decodeSpectralFilmTuning(),
                        fotufilmDocument = FotufilmDocumentStorage.decode(updatedMetadata.fotufilmDocument, "photo metadata"),
                        inlineLutBaselineLayer = inlineLutStack?.first,
                        inlineLutCreativeLayer = inlineLutStack?.second,
                        retainUngradedSdrGpuTexture = inlineLutStack != null,
                        onMetadata = { raw -> updatedMetadata = updatedMetadata.merge(raw) },
                    )
                    val renderCompletedMs = System.currentTimeMillis()
                    PLog.i(
                        TAG,
                        "RAW GPU handoff timing profile=${profileElapsedMs}ms " +
                            "render=${renderCompletedMs - renderStartMs}ms " +
                            "cpuMaterializationBeforeRender=false",
                    )
                    if (inMemoryResult != null) {
                        if (shouldProduceDng) {
                            deferredDngWrite = {
                                materializeAndPersistDng(
                                    outputDngFile = targetDngFile,
                                    writeMgcStrengthStore = retainInternalRaw,
                                )
                            }
                        }
                        inMemoryResult
                    } else {
                        PLog.w(TAG, "In-memory LinearRaw render failed; using persisted DNG fallback")
                        if (!materializeAndPersistDng(outputDngFile = fallbackDngFile, writeMgcStrengthStore = true)) {
                            PLog.e(TAG, "Failed to persist stacked RAW DNG for render fallback")
                            if (!retainInternalRaw) {
                                MgcDenoiseStrengthStore.delete(photoDir)
                                fallbackDngFile.delete()
                            }
                            null
                        } else {
                            @Suppress("ExplicitGarbageCollectionCall")
                            System.gc()
                            val fallbackRendered = renderPersistedDng(fallbackDngFile)
                            if (!retainInternalRaw) {
                                MgcDenoiseStrengthStore.delete(photoDir)
                                if (fallbackRendered == null || !shouldExportDng) {
                                    fallbackDngFile.delete()
                                }
                            }
                            fallbackRendered
                        }
                    }
                } else {
                    PLog.w(
                        TAG,
                        "RAW_LINEAR_DNG_BYPASS unavailable layout=LINEAR_RGB " +
                            "normalized=true " +
                            "bufferCompatible=$directBufferCompatible embeddedProfile=${embeddedRenderPlan != null}; " +
                            "using persisted DNG"
                    )
                    if (!materializeAndPersistDng(outputDngFile = fallbackDngFile, writeMgcStrengthStore = true)) {
                        PLog.e(TAG, "Failed to persist stacked RAW DNG before rendering preview")
                        if (!retainInternalRaw) {
                            MgcDenoiseStrengthStore.delete(photoDir)
                            fallbackDngFile.delete()
                        }
                        null
                    } else {
                        @Suppress("ExplicitGarbageCollectionCall")
                        System.gc()
                        val fallbackRendered = renderPersistedDng(fallbackDngFile)
                        if (!retainInternalRaw) {
                            MgcDenoiseStrengthStore.delete(photoDir)
                            if (fallbackRendered == null || !shouldExportDng) {
                                fallbackDngFile.delete()
                            }
                        }
                        fallbackRendered
                    }
                }

                }
            } finally {
                releaseInitialFusedBuffer()
            } ?: return false
            resources.hdrSidecarTexture = rawResult.hdrSidecarTexture
            var bitmap = rawResult.sdrBitmap
            if (updatedMetadata.isMirrored) {
                val mirrored = BitmapUtils.flipHorizontal(bitmap)
                if (mirrored !== bitmap && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
                bitmap = mirrored
            }
            updatedMetadata = updatedMetadata.copy(
                width = bitmap.width,
                height = bitmap.height,
                sharpening = if (retainInternalRaw) rawSharpening else 0f,
                noiseReduction = if (retainInternalRaw) updatedMetadata.noiseReduction else 0f,
                chromaNoiseReduction = if (retainInternalRaw) rawChromaNoiseReduction else 0f,
            )
            val lutAppliedInGpu = rawResult.lutAppliedInGpu
            stackedUngradedGpuSource = rawResult.ungradedSdrGpuSource
            resources.stackedUngradedGpuSourceToRelease = rawResult.ungradedSdrGpuSource
            val pendingInternal = if (!retainInternalPhoto || lutAppliedInGpu) null else PendingInternalBitmap(bitmap).also {
                pendingInternalBitmaps[photoId] = it
                resources.pendingInternalToRelease = it
            }
            val coalesceCaptureMetadataSave = retainInternalPhoto && shouldAutoSave && !File(photoDir, VIDEO_FILE).exists()
            if (retainInternalPhoto && !coalesceCaptureMetadataSave) {
                saveMetadata(context, photoId, updatedMetadata)
            }

            val bokehBitmap = renderAndSaveBokehPhoto(context, photoId, updatedMetadata, bitmap)

            val preparedUltraHdrSource = if (updatedMetadata.manualHdrEffectEnabled && shouldAutoSave) {
                photoProcessor.prepareUltraHdrSourceFromRawResult(
                    context = context,
                    photoId = photoId,
                    rawResult = rawResult,
                    metadata = updatedMetadata,
                    sharpening = sharpeningValue,
                    noiseReduction = noiseReductionValue,
                    chromaNoiseReduction = chromaNoiseReductionValue,
                    applyMirror = true,
                    preparedSdrBitmap = bokehBitmap,
                    preparedGuideBitmap = bitmap,
                )
            } else {
                null
            }
            val preparedGainmapResult = preparedUltraHdrSource?.let { source ->
                var result: GainmapResult? = null
                val gainmapElapsed = measureTimeMillis {
                    result = gainmapProducer.build(source, HdrGainmapStrength.coerce(updatedMetadata.hdrEffectStrength))
                }
                PLog.d(TAG, "saveRawStackedPhoto prepared gainmap for reuse, took=${gainmapElapsed}ms")
                result
            }
            var thumbnailUpdatedFromExport = false
            var bakedPreviewSaved = false
            var deferredExportedUri: Uri? = null
            var jpegExported = false
            // Auto Save
            if (shouldAutoSave) {
                jpegExported = exportPhoto(
                    context,
                    photoId,
                    bitmap,
                    photoProcessor,
                    updatedMetadata,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQuality,
                    preparedUltraHdrSource = preparedUltraHdrSource,
                    preparedGainmapResult = preparedGainmapResult,
                    bitmapIsRenderedRaw = true,
                    bitmapLutApplied = lutAppliedInGpu,
                    saveBakedPreview = retainInternalPhoto,
                    onBakedPreviewSaved = if (retainInternalPhoto) {
                        { bakedPreviewSaved = true }
                    } else {
                        null
                    },
                    deferExportedUriPersist = if (coalesceCaptureMetadataSave) {
                        { uri -> deferredExportedUri = uri }
                    } else {
                        null
                    },
                    onProcessedBitmap = if (retainInternalPhoto) {
                        { exportedBitmap ->
                            updateThumbnailFromProcessedBitmap(context, photoId, exportedBitmap)
                            thumbnailUpdatedFromExport = true
                        }
                    } else {
                        null
                    },
                )
                if (!jpegExported) {
                    PLog.e(TAG, "Stacked RAW JPEG auto-export failed for photo $photoId")
                }
            }
            if (coalesceCaptureMetadataSave) {
                deferredExportedUri?.let { uri ->
                    updatedMetadata = updatedMetadata.copy(
                        exportedUris = updatedMetadata.exportedUris + uri.toString(),
                    )
                }
                saveMetadata(context, photoId, updatedMetadata)
            }
            if (retainInternalPhoto && lutAppliedInGpu && !bakedPreviewSaved) {
                val fallbackPreview = photoProcessor.processBitmap(
                    context = context,
                    photoId = photoId,
                    input = bitmap,
                    metadata = updatedMetadata.copy(sharpening = 0f, noiseReduction = 0f, chromaNoiseReduction = 0f),
                    sharpening = 0f,
                    useComputationalAperture = false,
                    applyLutStack = false,
                )
                try {
                    bakedPreviewSaved = publishBakedPreviewFromBitmap(context, photoId, fallbackPreview, photoQuality)
                    if (!thumbnailUpdatedFromExport) {
                        updateThumbnailFromProcessedBitmap(context, photoId, fallbackPreview)
                        thumbnailUpdatedFromExport = true
                    }
                } finally {
                    if (fallbackPreview !== bitmap && !fallbackPreview.isRecycled) fallbackPreview.recycle()
                }
            }
            if (retainInternalPhoto && !thumbnailUpdatedFromExport) {
                if (lutAppliedInGpu) {
                    updateThumbnailFromProcessedBitmap(context, photoId, bitmap)
                } else {
                    updateThumbnail(context, photoId, photoProcessor, updatedMetadata, bitmap)
                }
            }

            rawResult.hdrReferenceBitmap?.takeIf { it !== preparedUltraHdrSource?.referenceBitmap }?.recycle()
            preparedUltraHdrSource?.referenceBitmap?.let {
                if (!it.isRecycled) {
                    it.recycle()
                }
            }
            preparedUltraHdrSource?.lutLuminanceGainMap?.bitmap?.let {
                if (!it.isRecycled) {
                    it.recycle()
                }
            }
            preparedUltraHdrSource?.sdrBase?.let {
                if (it !== bitmap && it !== bokehBitmap && !it.isRecycled) {
                    it.recycle()
                }
            }
            if (bokehBitmap !== bitmap && !bokehBitmap.isRecycled) {
                bokehBitmap.recycle()
            }

            val shouldExportDng = shouldAutoSave && exportDngWithRawExport
            val queueDngFile = when {
                retainInternalRaw -> dngFile
                deferredDngWrite != null -> File(photoDir, "temp_export_raw.dng")
                else -> File(photoDir, "temp_render_raw.dng")
            }
            if (!retainInternalPhoto) {
                releaseProcessingRawHdrSidecar(photoId, resources.hdrSidecarTexture)
                resources.hdrSidecarTexture = null
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
                if (deferredDngWrite != null || (shouldExportDng && queueDngFile.isFile)) {
                    queueCaptureDngWork(
                        context = context,
                        photoId = photoId,
                        dngFile = queueDngFile,
                        metadata = updatedMetadata,
                        shouldExport = shouldExportDng,
                        diagnostics = diagnostics,
                        writeInternalPhoto = null,
                        releaseInternalPhoto = null,
                        write = deferredDngWrite,
                        releaseInput = {
                            processor.releaseGpuSdrTextureSource(stackedUngradedGpuSource)
                            stackedUngradedGpuSource = null
                            processor.releaseGpuLinearRgbSource(defaultDenoisedGpuSource)
                        },
                        ownsWriteSlot = true,
                        persistsInternalDng = false,
                        deleteDngAfterWork = true,
                        cleanupPhotoDirAfterWork = true,
                        archive = null,
                    )
                    if (deferredDngWrite != null) {
                        resources.stackedUngradedGpuSourceToRelease = null
                        resources.gpuSourceToRelease = null
                    }
                    resources.ownsDngWriteSlot = false
                }
                return jpegExported
            }
            val deferOriginalIntoDng = deferredDngWrite != null &&
                (bakedPreviewSaved || lutAppliedInGpu) &&
                !(resources.hdrSidecarTexture != null && !retainInternalRaw)
            var ungradedGpuForInternal: com.hinnka.mycamera.raw.GpuSdrTextureSource? = null
            if (deferOriginalIntoDng) {
                // Reusing the exported JPEG as preview avoids foreground double-encoding;
                // internal original.jpg is written in the background alongside DNG IFD0 preview.
                releaseProcessingRawHdrSidecar(photoId, resources.hdrSidecarTexture)
                resources.hdrSidecarTexture = null
                if (pendingInternal != null) {
                    if (!lutAppliedInGpu) {
                        stackedUngradedPendingBitmap = pendingInternal
                    } else {
                        releasePendingInternalBitmap(photoId, pendingInternal)
                        resources.pendingInternalToRelease = null
                    }
                } else if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            } else if (pendingInternal == null) {
                // Inline GPU LUT without deferred DNG write: materialize ungraded GPU texture to original.jpg.
                releaseProcessingRawHdrSidecar(photoId, resources.hdrSidecarTexture)
                resources.hdrSidecarTexture = null
                ungradedGpuForInternal = stackedUngradedGpuSource
                stackedUngradedGpuSource = null
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            } else if (!bakedPreviewSaved && !photoFile.exists()) {
                photoFile.createNewFile()
            }

            val archive = if (RawAdrcReplayCapture.isEnabled()) {
                val snapshot = RawAdrcReplayCapture.takePreparedSnapshot()
                val archiveMetadata = updatedMetadata
                suspend {
                    RawAdrcReplayCapture.captureIfEnabled(
                        context = context,
                        captureId = photoId,
                        captureType = "MULTI_FRAME_RAW",
                        mediaMetadata = archiveMetadata,
                        rawMetadata = adrcReplayRawMeta,
                        dngFile = queueDngFile,
                        sdrJpegFile = getDisplayImageFile(context, photoId) ?: photoFile,
                        viewfinderBitmap = capturePreviewThumbnail,
                        rotation = rotation,
                        viewfinderRotationDegrees = viewfinderPreviewToCaptureRotationDegrees(rotation, characteristics),
                        viewfinderMirroredHorizontally = characteristics.get(
                            CameraCharacteristics.LENS_FACING,
                        ) == CameraCharacteristics.LENS_FACING_FRONT,
                        rendererBaselineExposureEv = adrcReplayBaselineEv,
                        statsBounds = adrcReplayStatsBounds,
                        snapshot = snapshot,
                    )
                }
            } else {
                null
            }
            val appContext = context.applicationContext
            val sidecarTextureForDeferred = resources.hdrSidecarTexture
            val deferredMetadataSnapshot = updatedMetadata
            val deferredRenderSettings = jpegRenderSettings.copy(
                mgcSharpenAttenuationScale = finalStackResult.mgcSharpenAttenuationScale
                    .takeIf { deferredDngWrite != null },
            )
            val writeInternalPhoto: (suspend () -> Boolean)?
            val releaseInternalPhoto: (suspend () -> Unit)?
            when {
                deferOriginalIntoDng -> {
                    writeInternalPhoto = null
                    releaseInternalPhoto = null
                }
                pendingInternal != null -> {
                    writeInternalPhoto = {
                        val jpegWritten = FileOutputStream(tempFile).use { outputStream ->
                            writeFinalJpeg(pendingInternal.bitmap, outputStream, photoQuality)
                        }
                        if (!jpegWritten) {
                            tempFile.delete()
                            false
                        } else {
                            val hdrSidecarGeneration = sidecarTextureForDeferred?.let {
                                RawHdrSidecarStore.originalGeneration(tempFile)
                            }
                            if (!tempFile.renameTo(photoFile)) {
                                tempFile.delete()
                                false
                            } else {
                                val latestMetadata = updateMetadata(appContext, photoId) { current ->
                                    RawHdrSidecarStore.recordOriginalSource(photoFile, current, deferredRenderSettings)
                                } ?: RawHdrSidecarStore.recordOriginalSource(photoFile, deferredMetadataSnapshot, deferredRenderSettings)
                                PLog.i(TAG, "RAW output schedule stage=SDR_JPEG_PUBLISHED photo=$photoId")
                                val sidecarSaved = saveRawHdrSidecar(
                                    photoId, photoFile, latestMetadata, sidecarTextureForDeferred, hdrSidecarGeneration,
                                )
                                if (deferredDngWrite != null && stackedDngPreview == null) {
                                    synchronized(pendingInternal.lock) {
                                        if (!pendingInternal.recycled && !pendingInternal.bitmap.isRecycled) {
                                            stackedDngPreview = SuperResolutionDngWriter.buildSensorOrientedPreviewJpeg(
                                                displayBitmap = pendingInternal.bitmap,
                                                rotationDegrees = rotation,
                                            )
                                        }
                                    }
                                }
                                if (!sidecarSaved && latestMetadata.manualHdrEffectEnabled && dngFile.isFile) {
                                    _detailHdrReadyEvents.tryEmit(photoId)
                                }
                                true
                            }
                        }
                    }
                    releaseInternalPhoto = {
                        releaseProcessingRawHdrSidecar(photoId, sidecarTextureForDeferred)
                        releasePendingInternalBitmap(photoId, pendingInternal)
                    }
                }
                ungradedGpuForInternal != null -> {
                    val gpuSource = ungradedGpuForInternal
                    writeInternalPhoto = {
                        val written = processor.materializeGpuSdrTextureToJpeg(
                            source = gpuSource,
                            outputFile = photoFile,
                            quality = photoQuality,
                        )
                        if (written && photoFile.exists() && photoFile.length() > 0L) {
                            updateMetadata(appContext, photoId) { current ->
                                RawHdrSidecarStore.recordOriginalSource(photoFile, current, deferredRenderSettings)
                            }
                            PLog.i(
                                TAG,
                                "RAW output schedule stage=ORIGINAL_JPEG_PUBLISHED photo=$photoId bytes=${photoFile.length()}",
                            )
                        }
                        written
                    }
                    releaseInternalPhoto = {
                        processor.releaseGpuSdrTextureSource(gpuSource)
                    }
                }
                else -> {
                    writeInternalPhoto = null
                    releaseInternalPhoto = null
                }
            }
            queueCaptureDngWork(
                context = context,
                photoId = photoId,
                dngFile = queueDngFile,
                metadata = deferredMetadataSnapshot,
                shouldExport = shouldExportDng,
                diagnostics = diagnostics,
                writeInternalPhoto = writeInternalPhoto,
                releaseInternalPhoto = releaseInternalPhoto,
                write = deferredDngWrite,
                releaseInput = {
                    releasePendingInternalBitmap(photoId, stackedUngradedPendingBitmap)
                    stackedUngradedPendingBitmap = null
                    processor.releaseGpuSdrTextureSource(stackedUngradedGpuSource)
                    stackedUngradedGpuSource = null
                    processor.releaseGpuLinearRgbSource(defaultDenoisedGpuSource)
                },
                ownsWriteSlot = true,
                persistsInternalDng = retainInternalRaw,
                deleteDngAfterWork = !retainInternalRaw,
                archive = archive,
            )
            resources.pendingInternalToRelease = null
            resources.hdrSidecarTexture = null
            resources.stackedUngradedGpuSourceToRelease = null
            if (deferredDngWrite != null) {
                resources.gpuSourceToRelease = null
            }
            resources.ownsDngWriteSlot = false
            return hasPublishedOrPendingInternalPhoto(context, photoId)


    }

    private fun MediaMetadata.withNormalizedRawLevelCorrectionsCleared(source: String): MediaMetadata {
        val hasLevelOverride = rawBlackLevelMode != null ||
                rawCustomBlackLevel != null ||
                rawWhiteLevelMode != null ||
                rawCustomWhiteLevel != null
        if (!hasLevelOverride) {
            return this
        }
        PLog.d(
            TAG,
            "$source DNG stores normalized RAW values; clearing metadata black/white level overrides"
        )
        return copy(
            rawBlackLevelMode = null,
            rawCustomBlackLevel = null,
            rawWhiteLevelMode = null,
            rawCustomWhiteLevel = null
        )
    }

    private suspend fun renderRawDngPhotoOutputs(
        context: Context,
        photoId: String,
        dngFile: File,
        aspectRatio: AspectRatio,
        metadata: MediaMetadata,
        rotation: Int,
        exposureBias: Float?,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int,
        shouldAutoSave: Boolean,
        capturePreviewThumbnail: Bitmap? = null,
    ) {
        val photoDir = getPhotoDir(context, photoId)
        val photoFile = File(photoDir, PHOTO_FILE)
        val tempFile = File(photoDir, "temp.jpg")
        var updatedMetadata: MediaMetadata = metadata
        val rawSharpening = updatedMetadata.sharpening
            ?: RawSharpeningDefaults.normalize(sharpeningValue)
        val rawNoiseReduction = resolveNoiseReduction(updatedMetadata, noiseReductionValue)
        val rawChromaNoiseReduction = updatedMetadata.chromaNoiseReduction
            ?: ChromaDenoiseDefaults.forRawCapture(chromaNoiseReductionValue)
        val jpegRenderSettings = resolveRawJpegRenderSettings(context, updatedMetadata)
        val rawResult = RawDemosaicProcessor.getInstance().processForHdrSources(
            context,
            dngFile.absolutePath,
            includeHdrReference = updatedMetadata.manualHdrEffectEnabled && shouldAutoSave,
            includeHdrSidecar = updatedMetadata.manualHdrEffectEnabled && supportsRawHdrSidecar(updatedMetadata),
            photonHdrRatio = RawPhotonHdrMetadata.read(updatedMetadata.customProperties),
            photonSourceToShortGain = RawPhotonHdrMetadata.readFinalShortGain(updatedMetadata.customProperties),
            aspectRatio = aspectRatio,
            cropRegion = updatedMetadata.cropRegion,
            rotation = rotation,
            exposureBias = exposureBias ?: 0f,
            rawExposureCompensation = updatedMetadata.rawExposureCompensation ?: 0f,
            rawAutoExposure = updatedMetadata.rawAutoExposure == true,
            rawMeteringMode = updatedMetadata.rawMeteringModeOverride,
            capturedRawMeteringMode = updatedMetadata.capturedRawMeteringMode,
            rawHighlightsAdjustment = updatedMetadata.rawHighlightsAdjustment ?: 0f,
            rawShadowsAdjustment = updatedMetadata.rawShadowsAdjustment ?: 0f,
            rawBlackPointCorrection = updatedMetadata.rawBlackPointCorrection ?: 0f,
            rawWhitePointCorrection = updatedMetadata.rawWhitePointCorrection ?: 0f,
            applyLensShadingCorrection = jpegRenderSettings.applyLensShadingCorrection,
            mgcTuningSnr = RawMgcTuningSnr.read(updatedMetadata.customProperties),
            rawBlackLevelMode = updatedMetadata.rawBlackLevelMode,
            rawCustomBlackLevel = updatedMetadata.rawCustomBlackLevel,
            rawWhiteLevelMode = updatedMetadata.rawWhiteLevelMode,
            rawCustomWhiteLevel = updatedMetadata.rawCustomWhiteLevel,
            sharpeningValue = rawSharpening,
            denoiseValue = rawNoiseReduction,
            chromaDenoiseValue = rawChromaNoiseReduction,
            rawDcpId = updatedMetadata.rawDcpId,
            rawEmbeddedDngProfileId = updatedMetadata.rawEmbeddedDngProfileId,
            rawNoiseProfileId = jpegRenderSettings.rawNoiseProfileId,
            rawHncsProfileId = updatedMetadata.rawHncsProfileId,
            rawHncsRenderIntent = updatedMetadata.rawHncsRenderIntent,
            rawHncsFilmCurveMode = updatedMetadata.rawHncsFilmCurveMode,
            rawRenderingEngine = updatedMetadata.rawRenderingEngine,
            rawToneMappingParameters = updatedMetadata.rawToneMappingParameters,
            rawCfaCorrectionMode = updatedMetadata.rawCfaCorrectionMode,
            rawBlackBorderCrop = updatedMetadata.rawBlackBorderCrop,
            rawOutputScale = RawOutputScaling.read(updatedMetadata.customProperties),
            rawOutputUpscaleMode = updatedMetadata.rawOutputUpscaleMode,
            rawDemosaicAlgorithm = RawDemosaicAlgorithm.readCaptureProperty(updatedMetadata.customProperties),
            rawPhysicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(updatedMetadata.customProperties),
            spectralFilmStock = updatedMetadata.spectralFilmStock,
            spectralFilmPrint = updatedMetadata.spectralFilmPrint,
            spectralFilmTuning = updatedMetadata.decodeSpectralFilmTuning(),
            fotufilmDocument = FotufilmDocumentStorage.decode(updatedMetadata.fotufilmDocument, "photo metadata"),
            onMetadata = { raw ->
                updatedMetadata = updatedMetadata.merge(raw)
            }
        ) ?: return
        val hdrSidecarTexture = rawResult.hdrSidecarTexture
        try {
            var bitmap = rawResult.sdrBitmap

            if (updatedMetadata.isMirrored) {
                val mirrored = BitmapUtils.flipHorizontal(bitmap)
                if (mirrored !== bitmap && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
                bitmap = mirrored
            }
            updatedMetadata = updatedMetadata.copy(
                width = bitmap.width,
                height = bitmap.height,
                sharpening = rawSharpening,
                chromaNoiseReduction = rawChromaNoiseReduction
            )

            val jpegWritten = FileOutputStream(tempFile).use { outputStream ->
                writeFinalJpeg(bitmap, outputStream, photoQuality)
            }
            val hdrSidecarGeneration = hdrSidecarTexture?.let { RawHdrSidecarStore.originalGeneration(tempFile) }
            if (!jpegWritten || !tempFile.renameTo(photoFile)) {
                tempFile.delete()
                throw IOException("Failed to publish final RAW JPEG for $photoId")
            }
            updatedMetadata = RawHdrSidecarStore.recordOriginalSource(photoFile, updatedMetadata, jpegRenderSettings)
            saveMetadata(context, photoId, updatedMetadata)
            markProcessingPhotoDisplayReady(
                photoId, photoFile, updatedMetadata, isRawSource = true,
                rawHdrSidecar = hdrSidecarTexture, rawHdrOriginalGeneration = hdrSidecarGeneration,
            )
            val bokehBitmap = renderAndSaveBokehPhoto(context, photoId, updatedMetadata, bitmap)

            val preparedUltraHdrSource = if (updatedMetadata.manualHdrEffectEnabled && shouldAutoSave) {
                photoProcessor.prepareUltraHdrSourceFromRawResult(
                    context = context,
                    photoId = photoId,
                    rawResult = rawResult,
                    metadata = updatedMetadata,
                    sharpening = sharpeningValue,
                    noiseReduction = noiseReductionValue,
                    chromaNoiseReduction = chromaNoiseReductionValue,
                    applyMirror = true,
                    preparedSdrBitmap = bokehBitmap,
                    preparedGuideBitmap = bitmap,
                )
            } else {
                null
            }
            val preparedGainmapResult = preparedUltraHdrSource?.let { source ->
                var result: GainmapResult? = null
                val gainmapElapsed = measureTimeMillis {
                    result = gainmapProducer.build(source, HdrGainmapStrength.coerce(updatedMetadata.hdrEffectStrength))
                }
                PLog.d(TAG, "renderRawDngPhotoOutputs prepared gainmap for reuse, took=${gainmapElapsed}ms")
                result
            }

            updateThumbnail(context, photoId, photoProcessor, updatedMetadata, bitmap)
            if (shouldAutoSave) {
                exportPhoto(
                    context,
                    photoId,
                    bitmap,
                    photoProcessor,
                    updatedMetadata,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQuality,
                    preparedUltraHdrSource = preparedUltraHdrSource,
                    preparedGainmapResult = preparedGainmapResult,
                    bitmapIsRenderedRaw = true,
                )
            }
            rawResult.hdrReferenceBitmap?.takeIf { it !== preparedUltraHdrSource?.referenceBitmap }?.recycle()
            preparedUltraHdrSource?.referenceBitmap?.let {
                if (!it.isRecycled) {
                    it.recycle()
                }
            }
            preparedUltraHdrSource?.lutLuminanceGainMap?.bitmap?.let {
                if (!it.isRecycled) {
                    it.recycle()
                }
            }
            preparedUltraHdrSource?.sdrBase?.let {
                if (it !== bitmap && it !== bokehBitmap && !it.isRecycled) {
                    it.recycle()
                }
            }
            if (bokehBitmap !== bitmap && !bokehBitmap.isRecycled) {
                bokehBitmap.recycle()
            }
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
            val sidecarSaved = saveRawHdrSidecar(photoId, photoFile, updatedMetadata, hdrSidecarTexture, hdrSidecarGeneration)
            if (!sidecarSaved && updatedMetadata.manualHdrEffectEnabled) _detailHdrReadyEvents.tryEmit(photoId)
        } finally {
            withContext(NonCancellable) { releaseProcessingRawHdrSidecar(photoId, hdrSidecarTexture) }
        }
    }

    private fun RawStackBufferLayout.toDngImageLayout(): SuperResolutionDngWriter.ImageLayout =
        when (this) {
            RawStackBufferLayout.CFA -> SuperResolutionDngWriter.ImageLayout.CFA
            RawStackBufferLayout.LINEAR_RGB -> SuperResolutionDngWriter.ImageLayout.LINEAR_RAW_RGB
        }

    private fun RawStackBufferLayout.toDngCompression(): SuperResolutionDngWriter.Compression =
        when (this) {
            RawStackBufferLayout.CFA -> SuperResolutionDngWriter.Compression.UNCOMPRESSED
            RawStackBufferLayout.LINEAR_RGB -> SuperResolutionDngWriter.Compression.JPEG_LOSSLESS
        }

    private suspend fun trySaveStackedRawDng(
        context: Context,
        photoId: String,
        dngFile: File,
        fusedBayerBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rawMetadata: RawMetadata,
        stackBlackLevel: FloatArray,
        stackWhiteLevel: Int,
        isNormalizedSensorData: Boolean,
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult,
        captureMetadataResult: CaptureResult? = null,
        rotation: Int,
        aspectRatio: AspectRatio?,
        capturePreviewThumbnail: Bitmap?,
        thumbnail: Bitmap?,
        encodedPreview: SuperResolutionDngWriter.EncodedDngPreview? = null,
        metadata: MediaMetadata,
        baselineExposureEv: Float? = null,
        profileGainTableMap: DngProfileGainTableMap? = null,
        imageLayout: SuperResolutionDngWriter.ImageLayout = SuperResolutionDngWriter.ImageLayout.CFA,
        compression: SuperResolutionDngWriter.Compression = SuperResolutionDngWriter.Compression.UNCOMPRESSED,
        inputRowStepSamples: Int? = null,
        inputColStepSamples: Int? = null,
        pixelsIncludeLensShadingCorrection: Boolean = false,
        preparedDngProfile: RawDngProfilePreparation? = null,
        preparedProfileOptions: RawDngProfilePreparationOptions? = null,
        defaultCrop: Rect? = null,
        noiseProfile: FloatArray? = null,
    ): Boolean {
        val tempDngFile = File(dngFile.parentFile, "temp_stacked.dng")
        val captureInfo = metadata.toCaptureInfo()
        val rawDngDefaultCrop = RawProcessor.resolveCameraRawDefaultCrop(
            width = width,
            height = height,
            characteristics = characteristics,
            captureResult = captureResult,
        )
        val writtenRawDngDefaultCrop = defaultCrop
            ?: RawDefaultCropOverride.resolveRawBlackBorderDefaultCrop(
                width = width,
                height = height,
                rawBlackBorderCrop = metadata.rawBlackBorderCrop,
                metadataDefaultCrop = rawDngDefaultCrop,
            ) ?: rawDngDefaultCrop
        return try {
            val dngWritten = FileOutputStream(tempDngFile).use { outputStream ->
                RawProcessor.saveRawBufferToDng(
                    rawBuffer = fusedBayerBuffer,
                    width = width,
                    height = height,
                    characteristics = characteristics,
                    captureResult = captureResult,
                    captureMetadataResult = captureMetadataResult,
                    effectiveFocalLengthMm = captureInfo.focalLength,
                    effectiveFocalLength35mm = captureInfo.focalLength35mm,
                    captureInfo = captureInfo,
                    outputStream = outputStream,
                    rotation = rotation,
                    thumbnail = thumbnail,
                    encodedPreview = encodedPreview,
                    cfaPattern = rawMetadata.cfaPattern,
                    blackLevel = stackBlackLevel,
                    whiteLevel = stackWhiteLevel,
                    valueDomain = if (isNormalizedSensorData) {
                        RawProcessor.RawBufferValueDomain.NORMALIZED_SENSOR_RANGE
                    } else {
                        RawProcessor.RawBufferValueDomain.SENSOR
                    },
                    blackLevelMode = null,
                    customBlackLevel = null,
                    cfaCorrectionMode = metadata.rawCfaCorrectionMode,
                    baselineExposureEv = baselineExposureEv,
                    profileGainTableMap = profileGainTableMap,
                    profileName = null,
                    profileToneCurve = null,
                    imageLayout = imageLayout,
                    compression = compression,
                    inputRowStepSamples = inputRowStepSamples,
                    inputColStepSamples = inputColStepSamples,
                    pixelsIncludeLensShadingCorrection =
                        pixelsIncludeLensShadingCorrection,
                    noiseProfile = noiseProfile,
                    dngProfilePreparationOptions = preparedProfileOptions
                        ?: rawDngProfilePreparationOptions(
                            context = context,
                            metadata = metadata,
                            width = width,
                            height = height,
                            defaultCrop = rawDngDefaultCrop,
                            aspectRatio = aspectRatio,
                            rotation = rotation,
                            capturePreviewThumbnail = capturePreviewThumbnail,
                            viewfinderMirroredHorizontally = characteristics.get(
                                CameraCharacteristics.LENS_FACING,
                            ) == CameraCharacteristics.LENS_FACING_FRONT,
                            viewfinderPreviewToCaptureRotationDegrees =
                                viewfinderPreviewToCaptureRotationDegrees(
                                    rotation,
                                    characteristics,
                                ),
                        ),
                    // Serialize the resolved Camera2/ISZ crop through the standard DNG tags.
                    defaultCrop = writtenRawDngDefaultCrop,
                    preparedDngProfile = preparedDngProfile,
                )
            }
            if (!dngWritten || tempDngFile.length() <= 0L) return false
            if (!tempDngFile.renameTo(dngFile)) {
                throw IOException("Failed to publish stacked DNG for $photoId")
            }
            true
        } catch (e: OutOfMemoryError) {
            PLog.e(TAG, "Stacked RAW DNG allocation failed for photo $photoId", e)
            false
        } finally {
            tempDngFile.delete()
        }
    }

    fun patchDngCorrections(context: Context, photoId: String, metadata: MediaMetadata): Boolean {
        val dngFile = getDngFile(context, photoId)
        if (!dngFile.exists() || dngFile.length() <= 0L) {
            return false
        }
        return patchSavedDngCorrections(dngFile, metadata)
    }

    private fun patchSavedDngCorrections(dngFile: File, metadata: MediaMetadata): Boolean {
        val patched = DngBlackLevelPatcher.patchFromMode(
            file = dngFile,
            mode = metadata.rawBlackLevelMode,
            customBlackLevel = metadata.rawCustomBlackLevel
        )
        if (patched) {
            PLog.d(TAG, "Applied DNG BlackLevel correction (${metadata.rawBlackLevelMode}) to ${dngFile.name}")
        }
        val whitePatched = DngWhiteLevelPatcher.patchFromMode(
            file = dngFile,
            mode = metadata.rawWhiteLevelMode,
            customWhiteLevel = metadata.rawCustomWhiteLevel
        )
        if (whitePatched) {
            PLog.d(TAG, "Applied DNG WhiteLevel correction (${metadata.rawWhiteLevelMode}) to ${dngFile.name}")
        }
        val cfaPatched = DngCfaPatternPatcher.patchFromMode(
            file = dngFile,
            mode = metadata.rawCfaCorrectionMode
        )
        if (cfaPatched) {
            PLog.d(TAG, "Applied DNG CFA correction (${metadata.rawCfaCorrectionMode}) to ${dngFile.name}")
        }
        return patched || whitePatched || cfaPatched
    }


    /**
     * 保存堆栈合成后的照片
     */
    suspend fun saveStackedPhoto(
        context: Context,
        photoId: String,
        images: List<SafeImage>,
        rotation: Int,
        aspectRatio: AspectRatio,
        characteristics: CameraCharacteristics?,
        captureResult: CaptureResult?,
        shouldAutoSave: Boolean = true,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int = 95,
        useSuperResolution: Boolean = false,
        superResolutionScale: Float = 1.0f,
        exposureBias: Float? = null,
        captureExposureCompensationEv: Float = 0f,
        exportDngWithRawExport: Boolean = false,
        retainInternalRaw: Boolean = true,
        retainInternalPhoto: Boolean = true,
        capturePreviewThumbnail: Bitmap? = null,
        frameExposureProducts: List<Double?> = emptyList(),
        frameFocusDistances: List<Float?> = emptyList(),
        rawStackFrames: List<RawStackFrame> = emptyList(),
        rawMaxHdrFusionEnabled: Boolean = true,
        rawNoiseProfileId: String,
        imagingTuning: PhotonImagingProfile,
        imagingTuningJson: String,
    ): Boolean = withContext(Dispatchers.IO) {
        when (val format = images[0].format) {
            ImageFormat.YUV_420_888, ImageFormat.YCBCR_P010, ImageFormat.NV21 -> {
                saveYuvStackedPhoto(
                    context,
                    photoId,
                    images,
                    rotation,
                    aspectRatio,
                    shouldAutoSave,
                    photoProcessor,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQuality,
                    useSuperResolution,
                    superResolutionScale,
                    retainInternalPhoto = retainInternalPhoto,
                )
            }

            ImageFormat.RAW_SENSOR, ImageFormat.RAW10, ImageFormat.RAW12 -> {
                saveRawStackedPhoto(
                    context,
                    photoId,
                    images,
                    rotation,
                    aspectRatio,
                    characteristics,
                    captureResult,
                    shouldAutoSave,
                    photoProcessor,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQuality,
                    useSuperResolution,
                    superResolutionScale = superResolutionScale,
                    exposureBias = exposureBias,
                    captureExposureCompensationEv = captureExposureCompensationEv,
                    exportDngWithRawExport = exportDngWithRawExport,
                    retainInternalRaw = retainInternalRaw,
                    retainInternalPhoto = retainInternalPhoto,
                    capturePreviewThumbnail = capturePreviewThumbnail,
                    frameExposureProducts = frameExposureProducts,
                    frameFocusDistances = frameFocusDistances,
                    rawStackFrames = rawStackFrames,
                    rawMaxHdrFusionEnabled = rawMaxHdrFusionEnabled,
                    rawNoiseProfileId = rawNoiseProfileId,
                    imagingTuning = imagingTuning,
                    imagingTuningJson = imagingTuningJson,
                )
            }

            else -> {
                PLog.e(TAG, "Unsupported image format: $format")
                false
            }
        }
    }

    private suspend fun rawDngProfilePreparationOptions(
        context: Context,
        metadata: MediaMetadata,
        width: Int,
        height: Int,
        defaultCrop: Rect?,
        cropRegion: Rect? = metadata.cropRegion,
        aspectRatio: AspectRatio?,
        rotation: Int,
        capturePreviewThumbnail: Bitmap?,
        viewfinderMirroredHorizontally: Boolean,
        viewfinderPreviewToCaptureRotationDegrees: Int,
    ): RawDngProfilePreparationOptions {
        val preferences = ContentRepository.getInstance(context).userPreferencesRepository.userPreferences.firstOrNull()
        val mlAeMaxHdrRatio = preferences?.mlAeMaxHdrRatio ?: RawSceneExposureMath.FAST_MOMENTS_MAX_HDR_RATIO
        val googleLtmDehazeOptions = preferences?.googleLtmDehazeOptions ?: RawGoogleLtmDehazeOptions.DEFAULT
        val exposureMode = if (metadata.isMonochromeCapture) {
            RawAdaptiveExposureMode.OFF
        } else {
            metadata.rawToneMappingParameters.adaptiveExposureMode
        }
        val generatePhotonPgtm = exposureMode.generatesProfileGainTableMap
        val autoExposureEnabled = exposureMode == RawAdaptiveExposureMode.OFF &&
            (metadata.rawAutoExposure == true || metadata.isMonochromeCapture)
        val blackBorderDefaultCrop =
            RawDefaultCropOverride.resolveRawBlackBorderDefaultCrop(
                width = width,
                height = height,
                rawBlackBorderCrop = metadata.rawBlackBorderCrop,
                metadataDefaultCrop = defaultCrop,
            )
        val statsBounds = RawDefaultCropOverride.resolveOutputSourceBounds(
            width = width,
            height = height,
            aspectRatio = aspectRatio,
            userCrop = cropRegion,
            metadataDefaultCrop = blackBorderDefaultCrop ?: defaultCrop,
        ).takeUnless { it.hasSameBounds(Rect(0, 0, width, height)) }
        val captureProfilePreparer = if (generatePhotonPgtm || autoExposureEnabled) {
            RawDngCaptureProfilePreparer { input ->
                RawCaptureProfileCoordinator.prepareCaptureProfile(
                    renderer = RawDemosaicProcessor.getInstance(),
                    context = context,
                    input = input,
                    mode = exposureMode,
                    autoExposureEnabled = autoExposureEnabled,
                    aspectRatio = aspectRatio,
                    cropRegion = cropRegion,
                    rotation = rotation,
                    statsBounds = statsBounds,
                    rawBlackPointCorrection = metadata.rawBlackPointCorrection ?: 0f,
                    rawWhitePointCorrection = metadata.rawWhitePointCorrection ?: 0f,
                    applyLensShadingCorrection = resolveRawLensShadingCorrectionEnabled(
                        context,
                        metadata,
                    ),
                    rawBlackBorderCrop = metadata.rawBlackBorderCrop,
                    rawNoiseProfileId = resolveRawNoiseProfileId(context, metadata),
                    maxHdrRatio = mlAeMaxHdrRatio,
                    googleLtmDehazeOptions = googleLtmDehazeOptions,
                    rawDemosaicAlgorithm = RawDemosaicAlgorithm.readCaptureProperty(metadata.customProperties),
                    monochromeMode = metadata.isMonochromeCapture,
                    monochromeFilter = metadata.monochromeOpticalFilter,
                    monochromeToneStyle = metadata.monochromeToneStyle,
                )
            }
        } else {
            null
        }
        PLog.i(
            TAG,
            "RAW_ADAPTIVE_EXPOSURE stage=DNG_PREPARE mode=$exposureMode " +
                "autoExposure=$autoExposureEnabled " +
                "curve=DEFAULT blackBorderDefaultCrop=$blackBorderDefaultCrop " +
                "photonPgtm=$generatePhotonPgtm processingBounds=$statsBounds " +
                "additionalExposureEv=${metadata.rawExposureCompensation ?: 0f}"
        )
        return RawDngProfilePreparationOptions(
            adaptiveExposureMode = exposureMode,
            autoExposureEnabled = autoExposureEnabled,
            statsBounds = statsBounds,
            captureProfilePreparer = captureProfilePreparer,
        )
    }

    private fun didMainFlashFire(captureResult: CaptureResult?): Boolean {
        val flashState = captureResult?.get(CaptureResult.FLASH_STATE)
        if (flashState != CaptureResult.FLASH_STATE_FIRED &&
            flashState != CaptureResult.FLASH_STATE_PARTIAL
        ) {
            return false
        }

        val aeMode = captureResult.get(CaptureResult.CONTROL_AE_MODE)
        val flashMode = captureResult.get(CaptureResult.FLASH_MODE)
        return flashMode == CameraMetadata.FLASH_MODE_SINGLE ||
            aeMode == CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH ||
            aeMode == CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH ||
            aeMode == CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE
    }

    /**
     * 保存连拍照片
     */
    suspend fun saveBurstPhoto(
        context: Context,
        photoId: String,
        image: SafeImage,
        shouldAutoSave: Boolean = true,
        photoProcessor: PhotoProcessor,
        photoQuality: Int = 95,
        retainInternalPhoto: Boolean = true,
        frameSuffix: String? = null,
    ) {
        val photoDir = getPhotoDir(context, photoId)
        val mainPhotoFile = File(photoDir, PHOTO_FILE)
        val metadata = loadMetadata(context, photoId) ?: run {
            image.close()
            return
        }
        val sharpeningValue = metadata.sharpening ?: 0f
        val noiseReductionValue = metadata.noiseReduction ?: 0f
        val chromaNoiseReductionValue = metadata.chromaNoiseReduction ?: 0f

        if (!retainInternalPhoto) {
            val tempFrameFile = File(photoDir, "burst_export_${System.nanoTime()}.jpg")
            var frameBitmap: Bitmap? = null
            try {
                val saved = image.use {
                    YuvProcessor.processAndSave(it, metadata.rotation, tempFrameFile.absolutePath)
                }
                if (!saved || !tempFrameFile.exists()) {
                    PLog.e(TAG, "YuvProcessor failed to process burst photo for direct export: $photoId")
                    return
                }
                frameBitmap = BitmapFactory.decodeFile(tempFrameFile.absolutePath) ?: return
                if ((metadata.computationalAperture ?: 0f) > 0f) {
                    finishBokehCapture(
                        context, photoId, metadata, frameBitmap, photoProcessor,
                        shouldAutoSave = true, photoQuality = photoQuality,
                        retainInternalPhoto = false, suffix = frameSuffix,
                    )
                } else {
                    exportPhoto(
                        context,
                        photoId,
                        frameBitmap,
                        photoProcessor,
                        metadata,
                        sharpeningValue,
                        noiseReductionValue,
                        chromaNoiseReductionValue,
                        photoQuality,
                        suffix = frameSuffix,
                    )
                }
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to export burst photo directly", e)
            } finally {
                frameBitmap?.takeIf { !it.isRecycled }?.recycle()
                tempFrameFile.delete()
            }
            return
        }

        val burstDir = File(photoDir, BURST_DIR)
        if (!burstDir.exists()) {
            burstDir.mkdir()
        }
        try {
            val photoFile = File(burstDir, System.currentTimeMillis().toString() + ".jpg")

            val saved = image.use {
                YuvProcessor.processAndSave(
                    image, metadata.rotation, photoFile.absolutePath
                )
            }
            if (!saved || !photoFile.exists()) {
                PLog.e(TAG, "YuvProcessor failed to process and save burst photo for $photoId")
                return
            }
            if (!mainPhotoFile.exists() || mainPhotoFile.length() == 0L) {
                withContext(Dispatchers.IO) {
                    try {
                        if (photoFile.exists()) {
                            photoFile.copyTo(mainPhotoFile, overwrite = true)
                            if ((metadata.computationalAperture ?: 0f) > 0f) {
                                val bitmap = loadOriginalBitmap(context, photoId) ?: return@withContext
                                try {
                                    finishBokehCapture(
                                        context, photoId, metadata, bitmap, photoProcessor, shouldAutoSave, photoQuality,
                                    )
                                } finally {
                                    if (!bitmap.isRecycled) bitmap.recycle()
                                }
                                return@withContext
                            }
                            updateThumbnail(context, photoId, photoProcessor, metadata)
                            if (shouldAutoSave) {
                                exportPhoto(
                                    context,
                                    photoId,
                                    null,
                                    photoProcessor,
                                    metadata,
                                    sharpeningValue,
                                    noiseReductionValue,
                                    chromaNoiseReductionValue,
                                    photoQuality
                                )
                            }
                        } else {
                            PLog.e(TAG, "Burst photo file does not exist during copy: ${photoFile.absolutePath}")
                        }
                    } catch (e: Exception) {
                        PLog.e(TAG, "Failed to copy burst photo", e)
                    }
                }
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to savePhoto", e)
        }
    }

    /**
     * The captured preview bitmap is rotated from the already display-oriented preview, while
     * [rotation] also contains the sensor orientation. Removing that sensor component recovers
     * the exact clockwise rotation applied by CameraViewModel to the matching thumbnail.
     */
    private fun viewfinderPreviewToCaptureRotationDegrees(
        rotation: Int,
        characteristics: CameraCharacteristics,
    ): Int = Math.floorMod(
        rotation - (characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0),
        360,
    )

    suspend fun saveBitmapBurstPhoto(
        context: Context,
        photoId: String,
        bitmap: Bitmap,
        shouldAutoSave: Boolean = true,
        photoProcessor: PhotoProcessor,
        sharpeningValue: Float,
        noiseReductionValue: Float,
        chromaNoiseReductionValue: Float,
        photoQuality: Int = 95
    ) = withContext(Dispatchers.IO) {
        val photoDir = getPhotoDir(context, photoId)
        val mainPhotoFile = File(photoDir, PHOTO_FILE)
        val burstDir = File(photoDir, BURST_DIR)
        if (!burstDir.exists()) {
            burstDir.mkdir()
        }
        try {
            val photoFile = File(burstDir, System.currentTimeMillis().toString() + ".jpg")
            val metadata = loadMetadata(context, photoId) ?: return@withContext

            FileOutputStream(photoFile).use { outputStream ->
                writeFinalJpeg(bitmap, outputStream, photoQuality)
            }

            if (!mainPhotoFile.exists() || mainPhotoFile.length() == 0L) {
                FileOutputStream(mainPhotoFile).use { outputStream ->
                    writeFinalJpeg(bitmap, outputStream, photoQuality)
                }
                if (shouldAutoSave) {
                    exportPhoto(
                        context,
                        photoId,
                        bitmap,
                        photoProcessor,
                        metadata,
                        sharpeningValue,
                        noiseReductionValue,
                        chromaNoiseReductionValue,
                        photoQuality
                    )
                }
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to save bitmap burst photo", e)
        }
    }

    /**
     * 获取指定照片的连拍照片文件列表
     */
    fun getBurstPhotos(context: Context, photoId: String): List<File> {
        val burstDir = File(getPhotoDir(context, photoId), BURST_DIR)
        return if (burstDir.exists()) {
            burstDir.listFiles()?.toList()?.sortedBy { it.lastModified() } ?: emptyList()
        } else {
            emptyList()
        }
    }

    /**
     * 将连拍照片设为主图并重新生成缩略图
     */
    suspend fun setMainBurstPhoto(context: Context, photoId: String, burstFile: File): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val photoDir = getPhotoDir(context, photoId)
                val mainPhotoFile = File(photoDir, PHOTO_FILE)
                val thumbnailFile = File(photoDir, THUMBNAIL_FILE)

                if (burstFile.exists()) {
                    deleteBakedPreviewFile(context, photoId)
                    burstFile.copyTo(mainPhotoFile, overwrite = true)
                    val metadata = loadMetadata(context, photoId)
                    if (metadata != null && (metadata.computationalAperture ?: 0f) > 0f) {
                        deleteBokehFiles(context, photoId)
                        deleteDetailHdrFile(context, photoId)
                        photoDir.listFiles { file -> file.name.endsWith(".phdp") }?.forEach { it.delete() }
                        val bitmap = loadOriginalBitmap(context, photoId) ?: return@withContext false
                        try {
                            finishBokehCapture(
                                context, photoId, metadata, bitmap, ContentRepository.getInstance(context).photoProcessor,
                                shouldAutoSave = false, photoQuality = 95,
                            )
                        } finally {
                            if (!bitmap.isRecycled) bitmap.recycle()
                        }
                    } else {
                        generateThumbnail(burstFile, thumbnailFile)
                    }
                    true
                } else {
                    false
                }
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to set main burst photo", e)
                false
            }
        }
    }

    /**
     * 检查是否有连拍照片
     */
    fun hasBurstPhotos(context: Context, photoId: String): Boolean {
        val burstDir = File(getPhotoDir(context, photoId), BURST_DIR)
        return burstDir.exists() && (burstDir.listFiles()?.isNotEmpty() == true)
    }

    /**
     * 生成 512 缩略图
     */
    private suspend fun generateThumbnail(bitmap: Bitmap, targetFile: File) {
        withContext(Dispatchers.IO) {
            try {
                // 生成适合预览和 widget 的小尺寸缩略图
                val thumbnail = createScaledThumbnail(bitmap, THUMBNAIL_MAX_EDGE)
                FileOutputStream(targetFile).use { out ->
                    thumbnail.compress(Bitmap.CompressFormat.JPEG, 80, out)
                }
                if (thumbnail != bitmap) {
                    thumbnail.recycle()
                }
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to generate thumbnail", e)
            }
        }
    }

    /**
     * 生成缩略图
     */
    private fun generateThumbnail(sourceFile: File, targetFile: File) {
        try {
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(sourceFile.absolutePath, options)

            // 计算缩放比例，缩略图大小不超过 THUMBNAIL_MAX_EDGE
            val targetSize = THUMBNAIL_MAX_EDGE
            options.inSampleSize = calculateInSampleSize(options, targetSize, targetSize)
            options.inJustDecodeBounds = false

            val bitmap = BitmapFactory.decodeFile(sourceFile.absolutePath, options)

            if (bitmap != null) {
                FileOutputStream(targetFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
                }
                bitmap.recycle()
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to generate thumbnail", e)
        }
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val (height: Int, width: Int) = options.outHeight to options.outWidth
        var inSampleSize = 1

        if (height > reqHeight || width > reqWidth) {
            val halfHeight: Int = height / 2
            val halfWidth: Int = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    /**
     * 获取所有照片 ID 列表（按时间降序）
     */
    fun getPhotoIds(context: Context): List<String> {
        return runBlocking {
            GalleryMediaStore.getPhotoIds(context)
        }
    }

    /**
     * 为直接传入的系统 URI 创建删除请求（用于 Android 11+）
     */
    fun createSystemDeleteRequest(context: Context, uri: Uri): PendingIntent? {
        if (uri.scheme != "content") {
            PLog.w(TAG, "createSystemDeleteRequest: URI scheme must be content, but was ${uri.scheme}")
            return null
        }
        return try {
            MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to create system delete request for $uri", e)
            null
        }
    }

    private fun isMediaStoreItemUri(uri: Uri): Boolean {
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return false
        return runCatching {
            ContentUris.parseId(uri)
            true
        }.getOrDefault(false)
    }

    private fun deleteDocumentExportUri(context: Context, uri: Uri): Boolean {
        return runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.onSuccess { deleted ->
            if (deleted) {
                PLog.d(TAG, "Deleted exported document URI: $uri")
            } else {
                PLog.w(TAG, "Document provider refused to delete exported URI: $uri")
            }
        }.onFailure { e ->
            PLog.w(TAG, "Failed to delete exported document URI: $uri", e)
        }.getOrDefault(false)
    }

    private fun collectExportedDeleteUriStrings(metadata: MediaMetadata?): List<String> {
        return buildList {
            addAll(metadata?.exportedUris ?: emptyList())
            val sourceUri = metadata?.sourceUri
            val shouldDeleteSourceUri = metadata != null &&
                !metadata.isImported &&
                !sourceUri.isNullOrBlank() &&
                metadata.mediaType == MediaType.VIDEO
            if (shouldDeleteSourceUri) {
                add(sourceUri)
            }
        }
    }

    private fun parseDeleteUris(uriStrings: Collection<String>, logContext: String): List<Uri> {
        return uriStrings.mapNotNull { uriString ->
            try {
                Uri.parse(uriString)
            } catch (e: Exception) {
                PLog.e(TAG, "Invalid delete URI for $logContext: $uriString", e)
                null
            }
        }
    }

    private fun deleteDocumentExportUris(
        context: Context,
        uris: Collection<Uri>,
        logContext: String
    ): Int {
        var deletedCount = 0
        uris.distinctBy { it.toString() }.forEach { uri ->
            if (uri.scheme == "content" &&
                !isMediaStoreItemUri(uri) &&
                DocumentsContract.isDocumentUri(context, uri)
            ) {
                if (deleteDocumentExportUri(context, uri)) {
                    deletedCount++
                }
            }
        }
        if (deletedCount > 0) {
            PLog.d(TAG, "Deleted $deletedCount exported document URIs for $logContext")
        }
        return deletedCount
    }

    private fun createMediaStoreDeleteRequest(
        context: Context,
        uris: Collection<Uri>,
        logContext: String
    ): PendingIntent? {
        if (uris.isEmpty()) return null

        val mediaStoreUris = mutableListOf<Uri>()
        uris.distinctBy { it.toString() }.forEach { uri ->
            when {
                isMediaStoreItemUri(uri) -> mediaStoreUris.add(uri)
                uri.scheme == "content" && DocumentsContract.isDocumentUri(context, uri) -> {
                    PLog.d(TAG, "Skipping document URI in MediaStore delete request for $logContext: $uri")
                }
                uri.scheme == "content" -> {
                    PLog.w(TAG, "Ignoring non-MediaStore delete URI for $logContext: $uri")
                }
                else -> {
                    PLog.w(TAG, "Ignoring non-content delete URI for $logContext: $uri")
                }
            }
        }

        if (mediaStoreUris.isEmpty()) {
            return null
        }

        return try {
            MediaStore.createDeleteRequest(context.contentResolver, mediaStoreUris)
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to create MediaStore delete request for $logContext", e)
            null
        }
    }

    fun createDeleteRequest(context: Context, uris: Collection<Uri>): PendingIntent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            PLog.w(TAG, "createDeleteRequest requires Android 11+")
            return null
        }
        return createMediaStoreDeleteRequest(context, uris, "exported media")
    }

    suspend fun deleteExportedDocumentUris(context: Context, photoId: String): Int {
        return withContext(Dispatchers.IO) {
            val metadata = loadMetadata(context, photoId)
            val uris = parseDeleteUris(collectExportedDeleteUriStrings(metadata), "photo: $photoId")
            deleteDocumentExportUris(context, uris, "photo: $photoId")
        }
    }

    /**
     * 创建删除系统相册照片的请求（弹出确认对话框）
     *
     * 仅适用于 Android 11+ (API 30+)
     * 返回 PendingIntent，需要在 Activity 中通过 startIntentSenderForResult 启动
     */
    fun createDeleteRequest(
        context: Context,
        photoId: String,
        metadata: MediaMetadata?
    ): PendingIntent? {
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                PLog.w(TAG, "createDeleteRequest requires Android 11+")
                return null
            }

            // Photon 列表项已携带完整元数据，直接使用当前快照，避免在删除交互中
            // 同步等待 Room 查询或 metadataMutex（例如导出正在写入元数据时）。
            val exportedUris = collectExportedDeleteUriStrings(metadata)

            if (exportedUris.isEmpty()) {
                PLog.d(TAG, "No exported URIs to delete for photo: $photoId")
                return null
            }

            // 将字符串 URI 转换为 Uri 对象列表，并过滤非法 URI
            val uriList = parseDeleteUris(exportedUris, "photo: $photoId")

            if (uriList.isEmpty()) {
                return null
            }

            // 创建删除请求（会弹出系统确认对话框）
            createMediaStoreDeleteRequest(context, uriList, "photo: $photoId")
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to create delete request for photo: $photoId", e)
            null
        }
    }

    /**
     * 删除照片及其所有相关文件
     */
    suspend fun deletePhoto(
        context: Context,
        photoId: String
    ): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                awaitDeferredRawDng(photoId)
                val photoDir = getPhotoDir(context, photoId)
                if (photoDir.exists()) {
                    photoDir.deleteRecursively()
                }
                GalleryMediaStore.deleteMedia(context, photoId)
                PLog.d(TAG, "Photo deleted: $photoId")
                true
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to delete photo: $photoId", e)
                false
            }
        }
    }

    fun deleteEmptyDirs(root: File) {
        if (!root.exists() || !root.isDirectory) return
        root.walkBottomUp().forEach { file ->
            if (file.isDirectory && file != root) {
                val contents = file.listFiles()
                if (contents != null && contents.isEmpty()) {
                    val deleted = file.delete()
                    if (deleted) {
                        // PLog.d(TAG, "已清理空文件夹: ${file.absolutePath}")
                    } else {
                        PLog.e(TAG, "无法删除文件夹 (可能权限不足): ${file.absolutePath}")
                    }
                }
            }
        }
    }

    /**
     * 仅删除应用内部的照片，不删除系统相册中的导出照片
     */
    suspend fun deletePhotoOnly(context: Context, photoId: String): Boolean {
        return deletePhoto(context, photoId)
    }

    /**
     * 加载元数据
     */
    suspend fun loadMetadata(context: Context, photoId: String): MediaMetadata? {
        return metadataMutex.withLock {
            loadMetadataInternal(context, photoId)
        }
    }

    private suspend fun loadMetadataInternal(context: Context, photoId: String): MediaMetadata? {
        return GalleryMediaStore.loadMetadata(context, photoId)
    }

    /**
     * 保存元数据
     */
    suspend fun saveMetadata(context: Context, photoId: String, metadata: MediaMetadata): Boolean {
        return metadataMutex.withLock {
            saveMetadataInternal(context, photoId, metadata).also { saved ->
                if (saved) notifyPhotoMetadataUpdated(photoId, metadata)
            }
        }
    }

    private suspend fun saveMetadataInternal(context: Context, photoId: String, metadata: MediaMetadata): Boolean {
        return GalleryMediaStore.saveMetadata(context, photoId, metadata)
    }

    /**
     * 扫描 App 私有照片目录，将文件存在但数据库缺失的记录补回图库数据库。
     *
     * 不覆盖已有数据库记录，只为缺失的 photoId 重建最小可用元数据。
     */
    suspend fun recoverPrivatePhotoDirectoryToDatabase(context: Context): PhotoDirectoryRecoveryResult {
        return PrivatePhotoDirectoryRecovery.recover(context)
    }

    /**
     * 原子地更新元数据
     */
    suspend fun updateMetadata(
        context: Context,
        photoId: String,
        update: (MediaMetadata) -> MediaMetadata
    ): MediaMetadata? {
        return metadataMutex.withLock {
            GalleryMediaStore.updateMetadata(context, photoId, update).also { updated ->
                if (updated != null) notifyPhotoMetadataUpdated(photoId, updated)
            }
        }
    }

    suspend fun recordVideoCapture(
        context: Context,
        uri: Uri,
        photoId: String = UUID.randomUUID().toString()
    ): String? = withContext(Dispatchers.IO) {
        val info = readVideoRecordInfo(context, uri) ?: return@withContext null
        val metadata = MediaMetadata(
            mediaType = MediaType.VIDEO,
            dateTaken = info.dateTaken,
            width = info.width,
            height = info.height,
            sourceUri = uri.toString(),
            mimeType = info.mimeType,
            durationMs = info.durationMs,
            frameRate = info.frameRate,
            bitrate = info.bitrate,
            rotationDegrees = info.rotationDegrees,
            hasAudio = info.hasAudio,
            videoWidth = info.width,
            videoHeight = info.height,
            captureMode = "video"
        )
        val dir = try {
            GalleryPhotoDirectories.create(context, photoId)
        } catch (e: IOException) {
            PLog.e(TAG, "Failed to create video thumbnail directory for $uri", e)
            null
        }
        val thumbnailSaved = dir != null && saveVideoThumbnail(context, uri, File(dir, THUMBNAIL_FILE))
        if (!thumbnailSaved) {
            PLog.w(TAG, "Video thumbnail not generated for $uri")
        }
        val metadataSaved = saveMetadata(context, photoId, metadata)
        if (!metadataSaved) {
            dir?.deleteRecursively()
            return@withContext null
        }
        dir?.setLastModified(info.dateTaken)
        notifyPhotoLibraryChanged()
        photoId
    }

    suspend fun loadBitmap(
        context: Context,
        photoId: String,
        maxEdge: Int? = null,
        preserveHdr: Boolean = false,
        metadata: MediaMetadata? = null,
    ): Bitmap? {
        val resolvedMetadata = metadata ?: loadMetadata(context, photoId)
        resolvedMetadata?.let { getCachedBokehFile(context, photoId, it) }?.let { bokehFile ->
            loadBitmap(context, Uri.fromFile(bokehFile), maxEdge, preserveHdr)?.let { return it }
        }
        loadOriginalBitmap(context, photoId, maxEdge, preserveHdr)?.let { return it }
        getExistingBakedPreviewFile(context, photoId)?.let { previewFile ->
            loadBitmap(context, Uri.fromFile(previewFile), maxEdge, preserveHdr)?.let { return it }
        }
        val thumbnailFile = getThumbnailFile(context, photoId)
        if (thumbnailFile.exists()) {
            return loadBitmap(context, Uri.fromFile(thumbnailFile), maxEdge, preserveHdr)
        }
        return null
    }

    fun loadOriginalBitmap(
        context: Context,
        photoId: String,
        maxEdge: Int? = null,
        preserveHdr: Boolean = false
    ): Bitmap? {
        loadPendingInternalBitmapCopy(photoId, maxEdge)?.let { return it }
        val highQualityFile = getHighQualityPhotoFile(context, photoId)
        if (highQualityFile.exists() && highQualityFile.length() > 0L) {
            loadBitmap(context, Uri.fromFile(highQualityFile), maxEdge, preserveHdr)?.let { return it }
            PLog.w(TAG, "Failed to decode internal HEIC, falling back to JPEG for $photoId")
        }
        val photoFile = getPhotoFile(context, photoId)
        if (!photoFile.exists() || photoFile.length() <= 0L) {
            return null
        }
        return loadBitmap(context, Uri.fromFile(photoFile), maxEdge, preserveHdr)
    }

    suspend fun updateThumbnail(
        context: Context,
        photoId: String,
        photoProcessor: PhotoProcessor,
        metadata: MediaMetadata? = null,
        inputBitmap: Bitmap? = null
    ) {
        withContext(Dispatchers.IO) {
            try {
                val resolvedMetadata = metadata ?: loadMetadata(context, photoId) ?: return@withContext
                // Use provided bitmap or load from disk if unavailable
                val originalBitmap = inputBitmap?.let {
                    createScaledThumbnail(it, THUMBNAIL_MAX_EDGE)
                } ?: loadBitmap(context, photoId, maxEdge = THUMBNAIL_MAX_EDGE, metadata = resolvedMetadata)
                    ?: return@withContext

                // 应用所有效果（LUT、虚化、裁切、边框等）到缩略图尺寸的位图
                val thumbnailMetadata = resolvedMetadata.copy(
                    noiseReduction = 0f,
                    chromaNoiseReduction = 0f
                )
                val processedBitmap = photoProcessor.processBitmap(
                    context = context,
                    photoId = photoId,
                    input = originalBitmap,
                    metadata = thumbnailMetadata,
                    sharpening = 0f,
                    useComputationalAperture = false
                )

                val thumbnailFile = getThumbnailFile(context, photoId)
                generateThumbnail(processedBitmap, thumbnailFile)
                notifyPhotoThumbnailUpdated(photoId)

                if (processedBitmap !== originalBitmap) {
                    processedBitmap.recycle()
                }
                // Only recycle originalBitmap if it was newly loaded or scaled
                if (originalBitmap !== inputBitmap) {
                    originalBitmap.recycle()
                }
                PLog.d(TAG, "Thumbnail updated for photo: $photoId")
            } catch (e: CancellationException) {
                PLog.w(TAG, "Failed to update thumbnail for photo: $photoId", e)
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to update thumbnail for photo: $photoId", e)
            }
        }
    }

    fun loadBitmap(
        context: Context,
        uri: Uri,
        maxEdge: Int? = null,
        preserveHdr: Boolean = false,
        maxByteCount: Long? = null,
    ): Bitmap? {
        var infoMimeType: String? = null
        val source = ImageDecoder.createSource(context.contentResolver, uri)

        val bitmap = runCatching {
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                if (preserveHdr) {
                    decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
                } else {
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                // 记录原始信息
                infoMimeType = info.mimeType

                val target = calculateBitmapDecodeTarget(
                    sourceWidth = info.size.width,
                    sourceHeight = info.size.height,
                    maxEdge = maxEdge,
                    maxByteCount = maxByteCount,
                    // HDR-capable hardware bitmaps may use RGBA_F16. Budget for the largest
                    // Canvas-visible pixel format before allocating the decode target.
                    assumedBytesPerPixel = if (preserveHdr) 8 else 4,
                )
                if (target.width != info.size.width || target.height != info.size.height) {
                    decoder.setTargetSize(target.width, target.height)
                }
            }
        }.getOrNull() ?: return null
        val decodedBitmap = bitmap.ensurePreviewCompatibleConfig(preserveHdr)
        if (maxByteCount != null && decodedBitmap.byteCount.toLong() > maxByteCount) {
            PLog.e(
                TAG,
                "Rejecting oversized decoded bitmap: uri=$uri " +
                    "size=${decodedBitmap.width}x${decodedBitmap.height} " +
                    "config=${decodedBitmap.config} bytes=${decodedBitmap.byteCount} " +
                    "limit=$maxByteCount preserveHdr=$preserveHdr"
            )
            decodedBitmap.recycle()
            return null
        }
        val isRaw = infoMimeType?.let {
            it.contains("dng", ignoreCase = true) ||
                it.contains("raw", ignoreCase = true) ||
                it.contains("tiff", ignoreCase = true)
        } == true || GalleryRawSource.isImportable(uri.lastPathSegment, context.contentResolver.getType(uri))

        if (!isRaw) return decodedBitmap

        return try {
            val (orientation, exifWidth, exifHeight) = context.contentResolver.openInputStream(uri)?.use { input ->
                val exif = ExifInterface(input)
                val orient = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
                val rawW = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                    .takeIf { it > 0 }
                    ?: exif.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0)
                val rawH = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                    .takeIf { it > 0 }
                    ?: exif.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0)
                Triple(orient, rawW, rawH)
            } ?: return decodedBitmap

            if (orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED) {
                return decodedBitmap
            }

            // ImageDecoder (API 28+) applies EXIF orientation to both ImageInfo.size and the
            // decoded Bitmap. Only rotate manually when the codec left a 90°/270° RAW unrotated
            // compared against its pre-rotation EXIF/file pixel dimensions.
            val rotationSwapsSize = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
            if (!rotationSwapsSize) {
                return decodedBitmap
            }

            val (preRotationW, preRotationH) = if (exifWidth > 0 && exifHeight > 0) {
                exifWidth to exifHeight
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, bounds)
                }
                bounds.outWidth to bounds.outHeight
            }

            val alreadyHandled = if (preRotationW > 0 && preRotationH > 0 && preRotationW != preRotationH) {
                (decodedBitmap.width > decodedBitmap.height) != (preRotationW > preRotationH)
            } else {
                true
            }

            if (alreadyHandled) {
                decodedBitmap
            } else {
                val softwareBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    decodedBitmap.config == Bitmap.Config.HARDWARE
                ) {
                    decodedBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return decodedBitmap
                } else {
                    decodedBitmap
                }
                val rotated = rotateImageIfRequired(softwareBitmap, orientation)
                if (softwareBitmap !== decodedBitmap && softwareBitmap !== rotated && !softwareBitmap.isRecycled) {
                    softwareBitmap.recycle()
                }
                if (rotated !== decodedBitmap && !decodedBitmap.isRecycled) {
                    decodedBitmap.recycle()
                }
                rotated
            }
        } catch (e: Exception) {
            decodedBitmap
        }
    }

    private fun Bitmap.ensurePreviewCompatibleConfig(preserveHdr: Boolean): Bitmap {
        if (preserveHdr || config == Bitmap.Config.ARGB_8888) return this
        return copy(Bitmap.Config.ARGB_8888, false) ?: this
    }

    private fun detectEmbeddedGainmap(context: Context, photoFile: File): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || !photoFile.exists()) return false
        // Use a small maxEdge for performance; gainmap detection works on downsampled bitmaps.
        return hasBitmapGainmap(loadBitmap(context, Uri.fromFile(photoFile), maxEdge = 512, preserveHdr = true))
    }

    private suspend fun MediaMetadata.withImportedRawToneMapPreference(
        context: Context,
        isDng: Boolean,
        dngFile: File,
    ): MediaMetadata {
        val globalToneMappingParameters = ContentRepository.getInstance(context)
            .userPreferencesRepository
            .userPreferences
            .firstOrNull()
            ?.rawToneMappingParameters
            ?.normalized()
            ?: rawToneMappingParameters.normalized()
        if (!isDng) {
            return copy(
                rawAutoExposure = false,
                rawToneMappingParameters = globalToneMappingParameters.withPhotonHdr(false),
            )
        }

        // The primary profile is read first, followed by its alternate profiles.
        val embeddedProfiles = DngEmbeddedProfile.readAllFrom(dngFile)
        val embeddedProfile = embeddedProfiles.firstOrNull {
            it.hasProfileGainTableMap || it.profile?.toneCurve?.isValid == true
        } ?: embeddedProfiles.firstOrNull()
        val importedHdrProperties = if (embeddedProfile?.isPhotonHdr == true && embeddedProfile.hasProfileGainTableMap) {
            val summary = runCatching {
                DngCameraRawProfileXmp.readSceneExposureSummary(
                    ExifInterface(dngFile).getAttribute(ExifInterface.TAG_XMP),
                )
            }.getOrNull()
            RawPhotonHdrMetadata.restoreFromSummary(customProperties, summary)
        } else {
            customProperties
        }
        val importedToneMappingParameters = globalToneMappingParameters
            .withAdaptiveExposureMode(RawAdaptiveExposureMode.OFF)
            .withProfileToneMapMode(
                if (embeddedProfile != null) RawProfileToneMapMode.Profile else RawProfileToneMapMode.Default,
            )
        PLog.d(
            TAG,
            "Applying tone defaults to imported DNG: " +
                "profile=${importedToneMappingParameters.profileToneMapMode} " +
                "embeddedProfile=${embeddedProfile?.profileName ?: "none"} " +
                "embeddedPgtm=${embeddedProfile?.hasProfileGainTableMap == true} " +
                "adaptiveExposure=${importedToneMappingParameters.adaptiveExposureMode}"
        )
        return copy(
            rawEmbeddedDngProfileId = embeddedProfile?.id,
            rawAutoExposure = false,
            rawToneMappingParameters = importedToneMappingParameters,
            customProperties = importedHdrProperties,
        )
    }


    /**
     * 从系统相册导入照片
     */
    suspend fun importPhoto(
        context: Context,
        uri: Uri,
        lutId: String?,
        computationalAperture: Float? = null,
        photoId: String? = null,
        videoUri: Uri? = null,
        deferRawPreview: Boolean = false,
        bokehStyle: BokehStyle = BokehStyle.NATURAL,
    ): String? {
        return withContext(Dispatchers.IO) {
            try {
                val mimeType = context.contentResolver.getType(uri)?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                val fileName = CustomImportManager.resolveDisplayFileName(context, uri)
                val isRaw = GalleryRawSource.isImportable(fileName, mimeType)
                val metadata = MediaMetadata.fromUri(context, uri).copy(
                    lutId = lutId,
                    computationalAperture = computationalAperture,
                    computationalBokehStyle = bokehStyle.persistedName,
                    sourceUri = uri.toString()
                )
                if (mimeType == "application/octet-stream" && !isRaw && metadata.mimeType?.startsWith("image/") != true) {
                    PLog.w(TAG, "Unsupported imported media: $uri")
                    return@withContext null
                }

                val existingPhotoId = photoId
                val photoId = existingPhotoId ?: UUID.randomUUID().toString()
                val photoDir = if (existingPhotoId == null) {
                    GalleryPhotoDirectories.create(context, photoId)
                } else {
                    getPhotoDir(context, photoId).also {
                        if (!it.isDirectory) throw IOException("Gallery photo directory unavailable: $it")
                    }
                }
                val photoFile = File(photoDir, PHOTO_FILE)
                val dngFile = File(photoDir, DNG_FILE)
                val thumbnailFile = File(photoDir, THUMBNAIL_FILE)

                if (photoFile.exists()) {
                    val bakPhotoFile = File(photoDir, "original.${photoFile.lastModified()}.jpg")
                    photoFile.renameTo(bakPhotoFile)
                }

                if (dngFile.exists()) {
                    val bakPhotoFile = File(photoDir, "original.${photoFile.lastModified()}.dng")
                    dngFile.renameTo(bakPhotoFile)
                }

                val isVideo = mimeType?.startsWith("video/") == true

                if (isVideo) {
                    val info = readVideoRecordInfo(context, uri) ?: return@withContext null
                    val videoMetadata = MediaMetadata(
                        mediaType = MediaType.VIDEO,
                        dateTaken = info.dateTaken,
                        width = info.width,
                        height = info.height,
                        sourceUri = uri.toString(),
                        mimeType = info.mimeType,
                        durationMs = info.durationMs,
                        frameRate = info.frameRate,
                        bitrate = info.bitrate,
                        rotationDegrees = info.rotationDegrees,
                        hasAudio = info.hasAudio,
                        videoWidth = info.width,
                        videoHeight = info.height,
                        captureMode = "video",
                        isImported = true
                    )
                    val thumbnailSaved = saveVideoThumbnail(context, uri, thumbnailFile)
                    if (!thumbnailSaved) {
                        PLog.w(TAG, "Video thumbnail not generated for imported video $uri")
                    }
                    val metadataSaved = saveMetadata(context, photoId, videoMetadata)
                    if (!metadataSaved) {
                        photoDir.deleteRecursively()
                        return@withContext null
                    }
                    notifyPhotoLibraryChanged()
                    return@withContext photoId
                }

                if (isRaw) {
                    val isDng = GalleryRawSource.isDng(fileName, mimeType)
                    // --- RAW 处理逻辑 ---
                    // 1. 复制 RAW 文件
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(dngFile).use { output ->
                            input.copyTo(output)
                        }
                    }

                    val rawSharpening = metadata.sharpening ?: RawSharpeningDefaults.DEFAULT_STRENGTH
                    var updatedMetadata: MediaMetadata = metadata
                        .withImportedRawToneMapPreference(context, isDng, dngFile)
                        .let { rawMetadata ->
                            rawMetadata.copy(
                                sharpening = rawSharpening,
                                chromaNoiseReduction = rawMetadata.chromaNoiseReduction
                                    ?: ChromaDenoiseDefaults.RAW_CAPTURE_DEFAULT_STRENGTH
                            )
                        }
                    if (deferRawPreview) {
                        val metadataSaved = saveMetadata(context, photoId, updatedMetadata)
                        if (!metadataSaved) {
                            photoDir.deleteRecursively()
                            return@withContext null
                        }
                    } else {
                        // 3. 处理 RAW 以生成 JPEG 预览
                        val rawNoiseReduction = resolveNoiseReduction(updatedMetadata, 0f)
                        val rawChromaNoiseReduction = updatedMetadata.chromaNoiseReduction
                            ?: ChromaDenoiseDefaults.RAW_CAPTURE_DEFAULT_STRENGTH
                        val processedBitmap = RawDemosaicProcessor.getInstance().process(
                            context,
                            dngFile.absolutePath, null, null, 0,
                            rawExposureCompensation = updatedMetadata.rawExposureCompensation ?: 0f,
                            rawAutoExposure = updatedMetadata.rawAutoExposure == true,
                            rawMeteringMode = updatedMetadata.rawMeteringModeOverride,
                            capturedRawMeteringMode = updatedMetadata.capturedRawMeteringMode,
                            rawHighlightsAdjustment = updatedMetadata.rawHighlightsAdjustment ?: 0f,
                            rawShadowsAdjustment = updatedMetadata.rawShadowsAdjustment ?: 0f,
                            rawBlackPointCorrection = updatedMetadata.rawBlackPointCorrection ?: 0f,
                            rawWhitePointCorrection = updatedMetadata.rawWhitePointCorrection ?: 0f,
                            applyLensShadingCorrection = resolveRawLensShadingCorrectionEnabled(context, updatedMetadata),
                            mgcTuningSnr = RawMgcTuningSnr.read(updatedMetadata.customProperties),
                            rawBlackLevelMode = updatedMetadata.rawBlackLevelMode,
                            rawCustomBlackLevel = updatedMetadata.rawCustomBlackLevel,
                            rawWhiteLevelMode = updatedMetadata.rawWhiteLevelMode,
                            rawCustomWhiteLevel = updatedMetadata.rawCustomWhiteLevel,
                            sharpeningValue = rawSharpening,
                            denoiseValue = rawNoiseReduction,
                            chromaDenoiseValue = rawChromaNoiseReduction,
                            rawDcpId = updatedMetadata.rawDcpId,
                rawCalibrationDcpId = updatedMetadata.rawCalibrationDcpId,
                            rawEmbeddedDngProfileId = updatedMetadata.rawEmbeddedDngProfileId,
                            rawNoiseProfileId = resolveRawNoiseProfileId(context, updatedMetadata),
                            rawHncsProfileId = updatedMetadata.rawHncsProfileId,
                            rawHncsRenderIntent = updatedMetadata.rawHncsRenderIntent,
                            rawHncsFilmCurveMode = updatedMetadata.rawHncsFilmCurveMode,
                            rawRenderingEngine = updatedMetadata.rawRenderingEngine,
                            rawToneMappingParameters = updatedMetadata.rawToneMappingParameters,
                            photonHdrRatio = RawPhotonHdrMetadata.read(updatedMetadata.customProperties),
                            photonSourceToShortGain = RawPhotonHdrMetadata.readFinalShortGain(updatedMetadata.customProperties),
                            rawCfaCorrectionMode = updatedMetadata.rawCfaCorrectionMode,
                            rawBlackBorderCrop = updatedMetadata.rawBlackBorderCrop,
                            rawOutputScale = RawOutputScaling.read(updatedMetadata.customProperties),
                            rawOutputUpscaleMode = updatedMetadata.rawOutputUpscaleMode,
                            rawDemosaicAlgorithm = RawDemosaicAlgorithm.readCaptureProperty(updatedMetadata.customProperties),
                            rawPhysicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(updatedMetadata.customProperties),
                            spectralFilmStock = updatedMetadata.spectralFilmStock,
                            spectralFilmPrint = updatedMetadata.spectralFilmPrint,
                            spectralFilmTuning = updatedMetadata.decodeSpectralFilmTuning(),
                            fotufilmDocument = FotufilmDocumentStorage.decode(updatedMetadata.fotufilmDocument, "photo metadata"),
                            onMetadata = { raw ->
                                updatedMetadata = updatedMetadata.merge(raw)
                            }
                        )

                        if (processedBitmap != null) {
                            // 保存为 original.jpg
                            FileOutputStream(photoFile).use { out ->
                                processedBitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                            }

                            // 生成缩略图
                            generateThumbnail(processedBitmap, thumbnailFile)

                            // 更新元数据
                            updatedMetadata = updatedMetadata.copy(
                                width = processedBitmap.width,
                                height = processedBitmap.height,
                                rotation = 0,
                                chromaNoiseReduction = rawChromaNoiseReduction
                            )
                            saveMetadata(context, photoId, updatedMetadata)
//                        if (updatedMetadata.computationalAperture != null) {
//                            generateBokehPhoto(context, photoId, updatedMetadata, processedBitmap)
//                        }

                            processedBitmap.recycle()
                        } else {
                            // 降级：如果 RAW 处理失败，尝试直接解码（某些 DNG 包含内置预览图）
                            // 传递元数据确保旋转信息被正确处理
                            tempImportJpeg(uri, context, updatedMetadata, photoFile, thumbnailFile)
                        }
                    }
                    if (!deferRawPreview && photoFile.exists()) {
                        syncImportedRawMetadataToOriginalJpeg(
                            context = context,
                            photoId = photoId,
                            photoFile = photoFile,
                        )
                    }
                } else {
                    // --- 常规 JPEG 处理逻辑 ---
                    // 传递元数据确保旋转信息被正确处理
                    tempImportJpeg(uri, context, metadata, photoFile, thumbnailFile)
                    val hasEmbeddedGainmap = detectEmbeddedGainmap(context, photoFile)
                    updateMetadata(context, photoId) { current ->
                        current.copy(
                            hasEmbeddedGainmap = hasEmbeddedGainmap,
                            manualHdrEffectEnabled = hasEmbeddedGainmap
                        )
                    }
//                    if (metadata.computationalAperture != null) {
//                        val bitmap = BitmapFactory.decodeFile(photoFile.absolutePath)
//                        if (bitmap != null) {
//                            generateBokehPhoto(context, photoId, metadata, bitmap)
//                            bitmap.recycle()
//                        }
//                    }
                }

                // If a separate video URI is provided (e.g. Vivo Live Photo), copy it directly to videoFile
                var hasVideo = false
                if (videoUri != null) {
                    val videoFile = File(photoDir, VIDEO_FILE)
                    try {
                        context.contentResolver.openInputStream(videoUri)?.use { input ->
                            FileOutputStream(videoFile).use { output ->
                                input.copyTo(output)
                            }
                        }
                        PLog.d(TAG, "Successfully copied separate video from $videoUri for Vivo Live Photo: $photoId")
                        hasVideo = true
                        updateMetadata(context, photoId) { current ->
                            current.copy(presentationTimestampUs = 0)
                        }
                    } catch (e: Exception) {
                        PLog.e(TAG, "Failed to copy separate video from $videoUri", e)
                    }
                }

                // Check for Motion Photo after import
                if (!hasVideo && photoFile.exists() && MotionPhotoWriter.isMotionPhoto(photoFile.absolutePath)) {
                    val videoFile = File(photoDir, VIDEO_FILE)
                    if (MotionPhotoWriter.extractVideo(photoFile.absolutePath, videoFile.absolutePath)) {
                        PLog.d(TAG, "Extracted video from imported Motion Photo: $photoId")
                        val timestampUs = MotionPhotoWriter.getPresentationTimestampUs(photoFile.absolutePath)
                        updateMetadata(context, photoId) { current ->
                            current.copy(presentationTimestampUs = timestampUs)
                        }
                    }
                }

                if (!(isRaw && deferRawPreview)) {
                    val importedMetadata = loadMetadata(context, photoId) ?: metadata
                    queueDetailHdrCacheBuild(
                        context = context,
                        photoId = photoId,
                        metadata = importedMetadata,
                        sharpening = importedMetadata.sharpening ?: 0f,
                        noiseReduction = importedMetadata.noiseReduction ?: 0f,
                        chromaNoiseReduction = importedMetadata.chromaNoiseReduction ?: 0f
                    )
                }

                PLog.d(TAG, "Photo imported: $photoId (isRaw: $isRaw)")
                photoId
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to import photo", e)
                null
            }
        }
    }

    suspend fun refreshRawPreview(
        context: Context,
        photoId: String,
        forceRegeneratePhotonPgtm: Boolean = false,
        refreshLegacyExposure: Boolean = false,
        updateThumbnail: Boolean = true,
        deleteBakedPreview: Boolean = true,
    ): Bitmap? {
        return withContext(Dispatchers.IO) {
            var hdrSidecarTexture: RawHdrSidecarTexture? = null
            try {
                awaitDetailHdrBuildIdle(photoId)

                val photoDir = getPhotoDir(context, photoId)
                val photoFile = File(photoDir, PHOTO_FILE)
                val tempPhotoFile = File(photoDir, "raw_refresh_temp.jpg")
                val dngFile = File(photoDir, DNG_FILE)
                val thumbnailFile = File(photoDir, THUMBNAIL_FILE)

                if (!dngFile.exists()) return@withContext null
                // 2. 读取元数据以获取旋转信息
                val metadata = loadMetadata(context, photoId)

                // 3. 处理 RAW 以生成 JPEG 预览
                var updatedMetadata = metadata
                val rawMetadata = updatedMetadata ?: MediaMetadata()
                val jpegRenderSettings = resolveRawJpegRenderSettings(context, rawMetadata)
                val rawNoiseReduction = resolveNoiseReduction(rawMetadata, 0f)
                val rawChromaNoiseReduction = rawMetadata.chromaNoiseReduction
                    ?: ChromaDenoiseDefaults.RAW_CAPTURE_DEFAULT_STRENGTH
                val rawResult = RawDemosaicProcessor.getInstance().processForHdrSources(
                    context,
                    dngFile.absolutePath, metadata?.ratio, metadata?.cropRegion, 0,
                    includeHdrReference = false,
                    includeHdrSidecar = rawMetadata.manualHdrEffectEnabled && supportsRawHdrSidecar(rawMetadata),
                    exposureBias = rawMetadata.exposureBias ?: 0f,
                    rawExposureCompensation = updatedMetadata?.rawExposureCompensation ?: 0f,
                    rawAutoExposure = updatedMetadata?.rawAutoExposure == true,
                    rawMeteringMode = updatedMetadata?.rawMeteringModeOverride,
                    capturedRawMeteringMode = updatedMetadata?.capturedRawMeteringMode,
                    rawHighlightsAdjustment = updatedMetadata?.rawHighlightsAdjustment ?: 0f,
                    rawShadowsAdjustment = updatedMetadata?.rawShadowsAdjustment ?: 0f,
                    rawBlackPointCorrection = updatedMetadata?.rawBlackPointCorrection ?: 0f,
                    rawWhitePointCorrection = updatedMetadata?.rawWhitePointCorrection ?: 0f,
                    applyLensShadingCorrection = jpegRenderSettings.applyLensShadingCorrection,
                    mgcTuningSnr = RawMgcTuningSnr.read(rawMetadata.customProperties),
                    rawBlackLevelMode = updatedMetadata?.rawBlackLevelMode,
                    rawCustomBlackLevel = updatedMetadata?.rawCustomBlackLevel,
                    rawWhiteLevelMode = updatedMetadata?.rawWhiteLevelMode,
                    rawCustomWhiteLevel = updatedMetadata?.rawCustomWhiteLevel,
                    sharpeningValue = updatedMetadata?.sharpening
                        ?: RawSharpeningDefaults.DEFAULT_STRENGTH,
                    denoiseValue = rawNoiseReduction,
                    chromaDenoiseValue = rawChromaNoiseReduction,
                    rawDcpId = updatedMetadata?.rawDcpId,
                    rawCalibrationDcpId = updatedMetadata?.rawCalibrationDcpId,
                    rawEmbeddedDngProfileId = updatedMetadata?.rawEmbeddedDngProfileId,
                    rawNoiseProfileId = jpegRenderSettings.rawNoiseProfileId,
                    rawHncsProfileId = updatedMetadata?.rawHncsProfileId,
                    rawHncsRenderIntent = updatedMetadata?.rawHncsRenderIntent
                        ?: MediaMetadata().rawHncsRenderIntent,
                    rawHncsFilmCurveMode = updatedMetadata?.rawHncsFilmCurveMode
                        ?: MediaMetadata().rawHncsFilmCurveMode,
                    rawRenderingEngine = updatedMetadata?.rawRenderingEngine ?: MediaMetadata().rawRenderingEngine,
                    rawToneMappingParameters = updatedMetadata?.rawToneMappingParameters ?: MediaMetadata().rawToneMappingParameters,
                    forceRegeneratePhotonPgtm = forceRegeneratePhotonPgtm,
                    refreshLegacyExposure = refreshLegacyExposure,
                    photonHdrRatio = RawPhotonHdrMetadata.read(
                        rawMetadata.customProperties,
                    ),
                    photonSourceToShortGain = RawPhotonHdrMetadata.readFinalShortGain(
                        rawMetadata.customProperties,
                    ),
                    rawCfaCorrectionMode = updatedMetadata?.rawCfaCorrectionMode,
                    rawBlackBorderCrop = rawMetadata.rawBlackBorderCrop,
                    rawOutputScale = RawOutputScaling.read(rawMetadata.customProperties),
                    rawOutputUpscaleMode = rawMetadata.rawOutputUpscaleMode,
                    rawDemosaicAlgorithm = RawDemosaicAlgorithm.readCaptureProperty(rawMetadata.customProperties),
                    rawPhysicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(rawMetadata.customProperties),
                    spectralFilmStock = updatedMetadata?.spectralFilmStock,
                    spectralFilmPrint = updatedMetadata?.spectralFilmPrint,
                    spectralFilmTuning = updatedMetadata?.decodeSpectralFilmTuning() ?: SpectralFilmTuning.DEFAULT,
                    fotufilmDocument = FotufilmDocumentStorage.decode(updatedMetadata?.fotufilmDocument, "photo metadata"),
                    onMetadata = { raw ->
                        updatedMetadata = updatedMetadata?.merge(raw) ?: MediaMetadata().merge(raw)
                    }
                )
                hdrSidecarTexture = rawResult?.hdrSidecarTexture
                // 拍摄生成的 DNG 记录旋转，自拍镜像在生成成片时应用。
                val processedBitmap = rawResult?.sdrBitmap?.let { bitmap ->
                    mirrorBitmapIfNeeded(bitmap, rawMetadata.isMirrored)
                }

                if (processedBitmap != null) {
                    // 先写临时文件再替换，避免详情页或 HDR 任务读到半写入的 original.jpg。
                    val encoded = FileOutputStream(tempPhotoFile).use { out ->
                        processedBitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                    }
                    val hdrSidecarGeneration = hdrSidecarTexture?.let {
                        RawHdrSidecarStore.originalGeneration(tempPhotoFile)
                    }
                    if (!encoded || !tempPhotoFile.renameTo(photoFile)) {
                        tempPhotoFile.delete()
                        return@withContext null
                    }
                    if (deleteBakedPreview) {
                        deleteBakedPreviewFile(context, photoId)
                    }
                    deleteDetailHdrFile(context, photoId)
                    // 刷新 RAW 后，AI 降噪结果已失效，清理之
                    getAiDenoiseFile(context, photoId).takeIf { it.exists() }?.delete()

                    updatedMetadata?.let {
                        val finalMetadata = RawHdrSidecarStore.recordOriginalSource(
                            photoFile, it.copy(
                                width = processedBitmap.width,
                                height = processedBitmap.height,
                                hasAiDenoisedBase = false,
                                chromaNoiseReduction = rawChromaNoiseReduction,
                            ), jpegRenderSettings,
                        )
                        generateBokehPhoto(context, photoId, finalMetadata, processedBitmap.copy(Bitmap.Config.ARGB_8888, true))
                        saveMetadata(context, photoId, finalMetadata)
                        val sidecarSaved = saveRawHdrSidecar(
                            photoId, photoFile, finalMetadata, hdrSidecarTexture, hdrSidecarGeneration,
                        )
                        if (!sidecarSaved && finalMetadata.manualHdrEffectEnabled) {
                            queueDetailHdrCacheBuild(
                                context = context,
                                photoId = photoId,
                                metadata = finalMetadata,
                                sharpening = finalMetadata.sharpening ?: 0f,
                                noiseReduction = finalMetadata.noiseReduction ?: 0f,
                                chromaNoiseReduction = finalMetadata.chromaNoiseReduction ?: 0f
                            )
                        }
                    }
                    // 生成缩略图
                    if (updateThumbnail) {
                        generateThumbnail(processedBitmap, thumbnailFile)
                    }
                }
                processedBitmap
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to refresh RAW preview", e)
                File(getPhotoDir(context, photoId), "raw_refresh_temp.jpg").takeIf { it.exists() }?.delete()
                null
            } finally {
                withContext(NonCancellable) { hdrSidecarTexture?.release() }
            }
        }
    }

    private suspend fun tempImportJpeg(
        uri: Uri,
        context: Context,
        metadata: MediaMetadata,
        photoFile: File,
        thumbnailFile: File
    ) {
        val photoDir = photoFile.parentFile ?: return
        val tempFile = File(photoDir, "temp.jpg")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                input.copyTo(output)
            }
        }

        var updatedMetadata = metadata

        val exif = ExifInterface(tempFile)
        val orientation = exif.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )

        if (orientation != ExifInterface.ORIENTATION_NORMAL &&
            orientation != ExifInterface.ORIENTATION_UNDEFINED
        ) {
            val bitmap = BitmapFactory.decodeFile(tempFile.absolutePath)
            if (bitmap != null) {
                val rotatedBitmap = rotateImageIfRequired(bitmap, orientation)
                FileOutputStream(photoFile).use { out ->
                    rotatedBitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)
                }
                val newExif = ExifInterface(photoFile)
                newExif.setAttribute(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL.toString()
                )
                newExif.saveAttributes()

                updatedMetadata = metadata.copy(
                    width = rotatedBitmap.width,
                    height = rotatedBitmap.height,
                    rotation = 0,
                )

                if (rotatedBitmap != bitmap) {
                    rotatedBitmap.recycle()
                }
                bitmap.recycle()
            } else {
                tempFile.copyTo(photoFile, overwrite = true)
            }
        } else {
            tempFile.renameTo(photoFile)
        }

        if (tempFile.exists()) {
            tempFile.delete()
        }

        saveMetadata(context, photoDir.name, updatedMetadata)
        generateThumbnail(photoFile, thumbnailFile)
    }

    private suspend fun syncImportedRawMetadataToOriginalJpeg(
        context: Context,
        photoId: String,
        photoFile: File,
    ) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(photoFile.absolutePath, options)
        val outputWidth = options.outWidth
        val outputHeight = options.outHeight
        if (outputWidth <= 0 || outputHeight <= 0) {
            PLog.w(TAG, "Unable to read imported RAW original.jpg dimensions: ${photoFile.absolutePath}")
            return
        }
        updateMetadata(context, photoId) { current ->
            current.copy(
                width = outputWidth,
                height = outputHeight,
                rotation = 0,
            )
        }
        PLog.i(
            TAG,
            "RAW_CROP_TRACE stage=IMPORT_METADATA originalJpeg=${outputWidth}x$outputHeight " +
                "photoId=$photoId"
        )
    }

    /**
     * 根据 EXIF 方向信息旋转图片
     */
    internal fun rotateImageIfRequired(img: Bitmap, orientation: Int): Bitmap {
        return when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> {
                rotateImage(img, 90f)
            }

            ExifInterface.ORIENTATION_ROTATE_180 -> {
                rotateImage(img, 180f)
            }

            ExifInterface.ORIENTATION_ROTATE_270 -> {
                rotateImage(img, 270f)
            }

            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
                flipImage(img, horizontal = true, vertical = false)
            }

            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                flipImage(img, horizontal = false, vertical = true)
            }

            ExifInterface.ORIENTATION_TRANSPOSE -> {
                // 先水平翻转，再旋转 270 度
                val flipped = flipImage(img, horizontal = true, vertical = false)
                val rotated = rotateImage(flipped, 270f)
                if (flipped != img) flipped.recycle()
                rotated
            }

            ExifInterface.ORIENTATION_TRANSVERSE -> {
                // 先垂直翻转，再旋转 270 度
                val flipped = flipImage(img, horizontal = false, vertical = true)
                val rotated = rotateImage(flipped, 270f)
                if (flipped != img) flipped.recycle()
                rotated
            }

            else -> img
        }
    }

    /**
     * 旋转图片
     */
    internal fun rotateImage(img: Bitmap, degree: Float): Bitmap {
        val matrix = Matrix()
        matrix.postRotate(degree)
        return Bitmap.createBitmap(img, 0, 0, img.width, img.height, matrix, false)
    }

    /**
     * 翻转图片
     */
    internal fun flipImage(img: Bitmap, horizontal: Boolean, vertical: Boolean): Bitmap {
        val matrix = Matrix()
        matrix.postScale(
            if (horizontal) -1f else 1f,
            if (vertical) -1f else 1f
        )
        return Bitmap.createBitmap(img, 0, 0, img.width, img.height, matrix, false)
    }
}
