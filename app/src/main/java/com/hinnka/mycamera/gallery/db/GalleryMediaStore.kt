package com.hinnka.mycamera.gallery.db

import android.content.Context
import android.graphics.ColorSpace
import android.graphics.Rect
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.camera.RawBlackBorderCrop
import com.hinnka.mycamera.gallery.GalleryPhotoDirectories
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.gallery.MediaMetadata
import com.hinnka.mycamera.gallery.MediaType
import com.hinnka.mycamera.hdr.HdrGainmapStrength
import com.hinnka.mycamera.lut.BaselineColorCorrectionTarget
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.HncsRenderIntent
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.raw.MonochromeOpticalFilter
import com.hinnka.mycamera.raw.MonochromeToneStyle
import com.hinnka.mycamera.raw.HncsProfileManager
import com.hinnka.mycamera.raw.LumixPhotoStyle
import com.hinnka.mycamera.raw.CanonPictureStyle
import com.hinnka.mycamera.raw.RawOutputUpscaleMode
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

object GalleryMediaStore {
    private const val TAG = "GalleryMediaStore"
    private const val PREFS_NAME = "gallery_media_store"
    private const val KEY_FILE_INDEXED = "file_indexed_v2"
    private const val BURST_DIR = "burst"
    private const val PHOTO_FILE = "original.jpg"
    private const val HIGH_QUALITY_PHOTO_FILE = "original.heic"
    private const val BAKED_PREVIEW_FILE = "preview.jpg"
    private const val VIDEO_FILE = "video.mp4"
    private const val DNG_FILE = "original.dng"
    private const val THUMBNAIL_FILE = "thumbnail.jpg"

    private val migrationMutex = Mutex()

    @Volatile
    private var migrationChecked = false

    suspend fun ensureMigrated(context: Context) {
        if (migrationChecked) return
        val appContext = context.applicationContext
        migrationMutex.withLock {
            if (migrationChecked) return
            withContext(Dispatchers.IO) {
                val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val dao = GalleryDatabase.getInstance(appContext).galleryMediaDao()
                val shouldIndex = !prefs.getBoolean(KEY_FILE_INDEXED, false) || dao.count() == 0
                if (shouldIndex) {
                    val entities = GalleryPhotoDirectories.list(appContext)
                        .mapNotNull { buildMigrateEntity(appContext, it) }
                        .toList()
                    if (entities.isNotEmpty()) dao.upsertAll(entities)
                    prefs.edit().putBoolean(KEY_FILE_INDEXED, true).apply()
                    PLog.d(TAG, "File gallery index complete: ${entities.size} records")
                }
                migrationChecked = true
            }
        }
    }

    suspend fun loadMetadata(context: Context, photoId: String): MediaMetadata? {
        ensureMigrated(context)
        return withContext(Dispatchers.IO) {
            val dao = GalleryDatabase.getInstance(context.applicationContext).galleryMediaDao()
            val entity = dao.getById(photoId) ?: return@withContext null
            entity.toMetadata()
        }
    }

    suspend fun saveMetadata(context: Context, photoId: String, metadata: MediaMetadata): Boolean {
        ensureMigrated(context)
        return withContext(Dispatchers.IO) {
            try {
                val startNs = System.nanoTime()
                val dao = GalleryDatabase.getInstance(context.applicationContext).galleryMediaDao()
                val existingDateAdded = dao.getById(photoId)?.dateAdded?.takeIf { it > 0L }
                val entity = buildEntity(
                    context.applicationContext,
                    photoId,
                    metadata,
                    existingDateAdded = existingDateAdded
                )
                val upsertStartNs = System.nanoTime()
                dao.upsert(entity)
                val totalMs = (System.nanoTime() - startNs) / 1_000_000L
                val upsertMs = (System.nanoTime() - upsertStartNs) / 1_000_000L
                if (totalMs >= 15L) {
                    PLog.d(TAG, "saveMetadata timing photo=$photoId total=${totalMs}ms upsert=${upsertMs}ms")
                }
                true
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                PLog.e(TAG, "Failed to save metadata to DB for photo: $photoId", e)
                false
            }
        }
    }

    suspend fun updateMetadata(
        context: Context,
        photoId: String,
        update: (MediaMetadata) -> MediaMetadata
    ): MediaMetadata? {
        ensureMigrated(context)
        return withContext(Dispatchers.IO) {
            try {
                val startNs = System.nanoTime()
                val dao = GalleryDatabase.getInstance(context.applicationContext).galleryMediaDao()
                val existing = dao.getById(photoId) ?: return@withContext null
                val updated = update(existing.toMetadata())
                val entity = buildEntity(
                    context.applicationContext,
                    photoId,
                    updated,
                    existingDateAdded = existing.dateAdded.takeIf { it > 0L }
                )
                val upsertStartNs = System.nanoTime()
                dao.upsert(entity)
                val totalMs = (System.nanoTime() - startNs) / 1_000_000L
                val upsertMs = (System.nanoTime() - upsertStartNs) / 1_000_000L
                if (totalMs >= 15L) {
                    PLog.d(TAG, "updateMetadata timing photo=$photoId total=${totalMs}ms upsert=${upsertMs}ms")
                }
                updated
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                PLog.e(TAG, "Failed to update metadata in DB for photo: $photoId", e)
                null
            }
        }
    }

    suspend fun deleteMedia(context: Context, photoId: String) {
        ensureMigrated(context)
        withContext(Dispatchers.IO) {
            GalleryDatabase.getInstance(context.applicationContext).galleryMediaDao().deleteById(photoId)
        }
    }

    suspend fun queryPhotos(context: Context, offset: Int, limit: Int): List<MediaData> {
        ensureMigrated(context)
        return withContext(Dispatchers.IO) {
            val dao = GalleryDatabase.getInstance(context.applicationContext).galleryMediaDao()
            val list = dao.queryPage(offset, limit)
            val result = list.mapNotNull { entity ->
                entity.toMediaData(context.applicationContext, entity.toMetadata())
            }
            result
        }
    }

    suspend fun queryLatestPhoto(context: Context): MediaData? {
        ensureMigrated(context)
        return withContext(Dispatchers.IO) {
            val dao = GalleryDatabase.getInstance(context.applicationContext).galleryMediaDao()
            dao.queryPage(offset = 0, limit = 1).firstNotNullOfOrNull { entity ->
                entity.toMediaData(context.applicationContext, entity.toMetadata())
            }
        }
    }

    suspend fun getPhotoData(context: Context, photoId: String): MediaData? {
        ensureMigrated(context)
        return withContext(Dispatchers.IO) {
            val dao = GalleryDatabase.getInstance(context.applicationContext).galleryMediaDao()
            val entity = dao.getById(photoId) ?: return@withContext null
            entity.toMediaData(context.applicationContext, entity.toMetadata())
        }
    }

    suspend fun getPhotoIds(context: Context): List<String> {
        ensureMigrated(context)
        return withContext(Dispatchers.IO) {
            GalleryDatabase.getInstance(context.applicationContext).galleryMediaDao().getIds()
        }
    }

    private fun buildMigrateEntity(context: Context, photoDir: File): GalleryMediaEntity? {
        val metadataFile = File(photoDir, "metadata.json")
        if (!metadataFile.exists()) return null
        val content = metadataFile.readText()
        val metadata = MediaMetadata.fromLegacyJson(content) ?: return null
        return buildEntity(context, photoDir.name, metadata, photoDir = photoDir)
    }

    private fun buildEntity(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        existingDateAdded: Long? = null,
        photoDir: File = GalleryPhotoDirectories.resolve(context, photoId),
    ): GalleryMediaEntity {
        val photoFile = File(photoDir, PHOTO_FILE)
        val thumbnailFile = File(photoDir, THUMBNAIL_FILE)
        val videoFile = File(photoDir, VIDEO_FILE)
        val dngFile = File(photoDir, DNG_FILE)
        val highQualityPhotoFile = File(photoDir, HIGH_QUALITY_PHOTO_FILE)
        val bakedPreviewFile = File(photoDir, BAKED_PREVIEW_FILE)
        val displayFile = photoFile.takeIf { it.exists() && it.length() > 0L }
            ?: highQualityPhotoFile.takeIf { it.exists() && it.length() > 0L }
            ?: bakedPreviewFile.takeIf { it.exists() && it.length() > 0L }
            ?: photoFile.takeIf { it.exists() }
            ?: highQualityPhotoFile.takeIf { it.exists() }
        val originalFile = dngFile.takeIf { it.exists() }
            ?: highQualityPhotoFile.takeIf { it.exists() && it.length() > 0L }
            ?: photoFile.takeIf { it.exists() && it.length() > 0L }
            ?: bakedPreviewFile.takeIf { it.exists() && it.length() > 0L }
            ?: photoFile
        val sourceOnlySize = if (displayFile == null) {
            metadata.sourceUri?.let { runCatching { queryContentSize(context, Uri.parse(it)) }.getOrNull() } ?: 0L
        } else {
            0L
        }
        val isVideo = metadata.mediaType == MediaType.VIDEO
        val initialDateAdded = if (isVideo) {
            photoDir.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
        } else {
            originalFile.lastModified().takeIf { originalFile.exists() && it > 0L }
                ?: photoDir.lastModified().takeIf { it > 0L }
                ?: System.currentTimeMillis()
        }
        val dateAdded = existingDateAdded ?: initialDateAdded
        return GalleryMediaEntity(
            id = photoId,
            mediaType = metadata.mediaType.name,
            dateAdded = dateAdded,
            size = displayFile?.length() ?: sourceOnlySize,
            photoPath = photoFile.absolutePath,
            thumbnailPath = thumbnailFile.absolutePath,
            videoPath = videoFile.absolutePath,
            dngPath = dngFile.absolutePath,
            yuvPath = highQualityPhotoFile.absolutePath,
            hasOriginal = displayFile != null,
            hasThumbnail = thumbnailFile.exists(),
            hasVideo = videoFile.exists(),
            hasDng = dngFile.exists(),
            hasYuv = highQualityPhotoFile.exists(),
            isBurstPhoto = hasBurstPhotos(photoDir),
            updatedAt = System.currentTimeMillis(),
            version = metadata.version,
            lutId = metadata.lutId,
            tonemapMode = metadata.tonemapMode,
            colorRecipeParams = metadata.colorRecipeParams,
            photoColorRecipeEdits = metadata.photoColorRecipeEdits,
            baselineTarget = metadata.baselineTarget?.name,
            baselineLutId = metadata.baselineLutId,
            baselineColorRecipeParams = metadata.baselineColorRecipeParams,
            sharpening = metadata.sharpening,
            noiseReduction = metadata.noiseReduction,
            chromaNoiseReduction = metadata.chromaNoiseReduction,
            captureNoiseReductionLevel = metadata.captureNoiseReductionLevel,
            rawDenoiseValue = metadata.rawDenoiseValue,
            rawChromaDenoiseValue = metadata.rawChromaDenoiseValue,
            rawExposureCompensation = metadata.rawExposureCompensation,
            rawAutoExposure = metadata.rawAutoExposure == true &&
                metadata.rawToneMappingParameters.adaptiveExposureMode == RawAdaptiveExposureMode.OFF,
            rawAutoExposureMode = metadata.rawToneMappingParameters.adaptiveExposureMode.persistedValue,
            rawMeteringMode = metadata.rawMeteringMode?.name,
            rawHighlightsAdjustment = metadata.rawHighlightsAdjustment,
            rawShadowsAdjustment = metadata.rawShadowsAdjustment,
            rawBlackPointCorrection = metadata.rawBlackPointCorrection,
            rawWhitePointCorrection = metadata.rawWhitePointCorrection,
            rawLensShadingCorrectionEnabled = metadata.rawLensShadingCorrectionEnabled,
            rawDcpId = metadata.rawDcpId,
            rawCalibrationDcpId = metadata.rawCalibrationDcpId,
            rawEmbeddedDngProfileId = metadata.rawEmbeddedDngProfileId,
            rawHncsProfileId = metadata.rawHncsProfileId,
            rawHncsRenderIntent = metadata.rawHncsRenderIntent.assetValue,
            rawHncsFilmCurveMode = metadata.rawHncsFilmCurveMode.persistedValue,
            rawColorEngine = metadata.rawRenderingEngine.name,
            rawOutputUpscaleMode = metadata.rawOutputUpscaleMode.name,
            rawAgxBlackRelativeExposure = metadata.rawToneMappingParameters.agxBlackRelativeExposure,
            rawAgxWhiteRelativeExposure = metadata.rawToneMappingParameters.agxWhiteRelativeExposure,
            rawAgxToe = metadata.rawToneMappingParameters.agxToe,
            rawAgxShoulder = metadata.rawToneMappingParameters.agxShoulder,
            rawFilmicBlackRelativeExposure = metadata.rawToneMappingParameters.filmicBlackRelativeExposure,
            rawFilmicWhiteRelativeExposure = metadata.rawToneMappingParameters.filmicWhiteRelativeExposure,
            legacyPhotonToneMap = false,
            rawProfileToneMap = metadata.rawToneMappingParameters.useProfileToneMap,
            rawOppoMasterToneMap = false,
            rawFilmToneMap = metadata.rawToneMappingParameters.useFilmToneMap,
            rawLumixPhotoStyle = metadata.rawToneMappingParameters.lumixPhotoStyle.assetName,
            rawCanonPictureStyle = metadata.rawToneMappingParameters.canonPictureStyle.persistedValue,
            rawCanonExposureCompensationEv = RawToneMappingParameters.normalizeCanonExposureCompensation(
                metadata.rawToneMappingParameters.canonExposureCompensationEv
            ),
            rawLumixColorMatchingEnabled = metadata.rawToneMappingParameters.lumixColorMatchingEnabled,
            rawHncsColorMatchingEnabled = metadata.rawToneMappingParameters.hncsColorMatchingEnabled,
            rawCanonUseR5ColorMatrix = metadata.rawToneMappingParameters.canonUseR5ColorMatrix,
            rawLeicaUseM9ColorMatrix = metadata.rawToneMappingParameters.leicaUseM9ColorMatrix,
            rawOppoMasterVignetteEnabled = metadata.rawToneMappingParameters.oppoMasterVignetteEnabled,
            rawPhotonHdr = metadata.rawToneMappingParameters.usePhotonHdr,
            rawAppleProRawToneMap = false,
            frameId = metadata.frameId,
            width = metadata.width,
            height = metadata.height,
            ratio = metadata.ratio?.name,
            cropLeft = metadata.cropRegion?.left,
            cropTop = metadata.cropRegion?.top,
            cropRight = metadata.cropRegion?.right,
            cropBottom = metadata.cropRegion?.bottom,
            rotation = metadata.rotation,
            deviceModel = metadata.deviceModel,
            brand = metadata.brand,
            dateTaken = metadata.dateTaken,
            location = metadata.location,
            latitude = metadata.latitude,
            longitude = metadata.longitude,
            altitude = metadata.altitude,
            iso = metadata.iso,
            shutterSpeed = metadata.shutterSpeed,
            focalLength = metadata.focalLength,
            focalLength35mm = metadata.focalLength35mm,
            aperture = metadata.aperture,
            exposureBias = metadata.exposureBias,
            isImported = metadata.isImported,
            sourceUri = metadata.sourceUri,
            mimeType = metadata.mimeType ?: if (isVideo) null else "image/jpeg",
            durationMs = metadata.durationMs,
            frameRate = metadata.frameRate,
            bitrate = metadata.bitrate,
            rotationDegrees = metadata.rotationDegrees,
            hasAudio = metadata.hasAudio,
            videoWidth = metadata.videoWidth,
            videoHeight = metadata.videoHeight,
            customProperties = GalleryDelimitedCodec.encodeMap(metadata.customProperties),
            exportedUris = GalleryDelimitedCodec.encodeList(metadata.exportedUris),
            computationalAperture = metadata.computationalAperture,
            computationalBokehStyle = metadata.computationalBokehStyle,
            computationalDepthModel = metadata.computationalDepthModel,
            focusPointX = metadata.focusPointX,
            focusPointY = metadata.focusPointY,
            postCropLeft = metadata.postCropRegion?.left,
            postCropTop = metadata.postCropRegion?.top,
            postCropRight = metadata.postCropRegion?.right,
            postCropBottom = metadata.postCropRegion?.bottom,
            postRotationDegrees = metadata.postRotationDegrees,
            postStraightenDegrees = metadata.postStraightenDegrees,
            postMirrorHorizontal = metadata.postMirrorHorizontal,
            presentationTimestampUs = metadata.presentationTimestampUs,
            droMode = metadata.droMode,
            software = metadata.software,
            isMirrored = metadata.isMirrored,
            colorSpace = metadata.colorSpace.name,
            manualHdrEffectEnabled = metadata.manualHdrEffectEnabled,
            hdrEffectStrength = metadata.hdrEffectStrength,
            hasEmbeddedGainmap = metadata.hasEmbeddedGainmap,
            dynamicRangeProfile = metadata.dynamicRangeProfile,
            captureMode = metadata.captureMode,
            multipleExposureFrameCount = metadata.multipleExposureFrameCount,
            hasAiDenoisedBase = metadata.hasAiDenoisedBase,
            aiDenoiseStrength = metadata.aiDenoiseStrength,
            rawBlackLevelMode = metadata.rawBlackLevelMode,
            rawCustomBlackLevel = metadata.rawCustomBlackLevel,
            rawWhiteLevelMode = metadata.rawWhiteLevelMode,
            rawCustomWhiteLevel = metadata.rawCustomWhiteLevel,
            rawCfaCorrectionMode = metadata.rawCfaCorrectionMode,
            rawBlackBorderCropLeftPx = metadata.rawBlackBorderCrop.leftPx,
            rawBlackBorderCropTopPx = metadata.rawBlackBorderCrop.topPx,
            rawBlackBorderCropRightPx = metadata.rawBlackBorderCrop.rightPx,
            rawBlackBorderCropBottomPx = metadata.rawBlackBorderCrop.bottomPx,
            rawDROEnabled = false,
            cameraId = metadata.cameraId,
            applyEffectsToVideo = metadata.applyEffectsToVideo,
            spectralFilmEnabled = false,
            spectralFilmStock = metadata.spectralFilmStock,
            spectralFilmPrint = metadata.spectralFilmPrint,
            spectralFilmParameters = metadata.spectralFilmParameters,
            fotufilmDocument = metadata.fotufilmDocument
        )
    }

    private fun GalleryMediaEntity.toMediaData(context: Context, metadata: MediaMetadata): MediaData? {
        val photoDir = GalleryPhotoDirectories.resolve(context, id)
        val photoFile = File(photoDir, PHOTO_FILE)
        val thumbnailFile = File(photoDir, THUMBNAIL_FILE)
        val videoFile = File(photoDir, VIDEO_FILE)
        val dngFile = File(photoDir, DNG_FILE)
        val highQualityPhotoFile = File(photoDir, HIGH_QUALITY_PHOTO_FILE)
        val bakedPreviewFile = File(photoDir, BAKED_PREVIEW_FILE)
        val thumbnailUri = when {
            thumbnailFile.exists() -> Uri.fromFile(thumbnailFile)
            sourceUri != null -> sourceUri.toUri()
            else -> return null
        }
        val resolvedType = runCatching { MediaType.valueOf(mediaType) }.getOrDefault(MediaType.IMAGE)
        if (resolvedType == MediaType.VIDEO) {
            val resolvedSourceUri = sourceUri?.let(Uri::parse) ?: return null
            return MediaData(
                id = id,
                uri = resolvedSourceUri,
                thumbnailUri = thumbnailUri,
                displayName = resolvedSourceUri.lastPathSegment ?: "video_$id",
                dateAdded = dateAdded,
                size = size,
                width = videoWidth ?: width,
                height = videoHeight ?: height,
                mediaType = MediaType.VIDEO,
                mimeType = mimeType,
                durationMs = durationMs,
                sourceUri = resolvedSourceUri,
                metadata = metadata
            )
        }

        val displayFile = photoFile.takeIf { it.exists() && it.length() > 0L }
            ?: highQualityPhotoFile.takeIf { it.exists() && it.length() > 0L }
            ?: bakedPreviewFile.takeIf { it.exists() && it.length() > 0L }
            ?: photoFile.takeIf { it.exists() }
            ?: highQualityPhotoFile.takeIf { it.exists() }
        if (displayFile == null) {
            val resolvedSourceUri = sourceUri?.let(Uri::parse) ?: return null
            return MediaData(
                id = id,
                uri = resolvedSourceUri,
                thumbnailUri = thumbnailUri,
                displayName = resolvedSourceUri.lastPathSegment ?: "image_$id",
                dateAdded = dateAdded,
                size = size,
                width = width,
                height = height,
                mediaType = MediaType.IMAGE,
                mimeType = mimeType ?: "image/jpeg",
                sourceUri = resolvedSourceUri,
                isBurstPhoto = hasBurstPhotos(photoDir),
                metadata = metadata
            )
        }
        return MediaData(
            id = id,
            uri = Uri.fromFile(displayFile),
            thumbnailUri = thumbnailUri,
            displayName = displayFile.name,
            dateAdded = dateAdded,
            size = displayFile.length(),
            width = width,
            height = height,
            mediaType = MediaType.IMAGE,
            mimeType = mimeType ?: if (displayFile.extension.equals("heic", ignoreCase = true)) "image/heic" else "image/jpeg",
            sourceUri = sourceUri?.let(Uri::parse),
            isMotionPhoto = videoFile.exists(),
            isBurstPhoto = hasBurstPhotos(photoDir),
            metadata = metadata
        )
    }

    private fun GalleryMediaEntity.toMetadata(): MediaMetadata {
        val decodedCustomProperties = GalleryDelimitedCodec.decodeMap(customProperties)
        val isMonochromeMode = MonochromeConfig.isMonochromeCaptureMode(captureMode)
        val monochromeFilter = MonochromeOpticalFilter.fromId(
            decodedCustomProperties[MonochromeConfig.CUSTOM_PROPERTY_FILTER],
        )
        val monochromeToneStyle = MonochromeToneStyle.fromId(
            decodedCustomProperties[MonochromeConfig.CUSTOM_PROPERTY_CURVE],
        )
        val rawExposureMode = if (isMonochromeMode) {
            RawAdaptiveExposureMode.OFF
        } else {
            RawAdaptiveExposureMode.parsePersistedValue(rawAutoExposureMode)
        }
        val isGoogleLtmMode = rawExposureMode == RawAdaptiveExposureMode.GOOGLE_LTM
        val isQualcommAdrcMode = rawExposureMode == RawAdaptiveExposureMode.QUALCOMM_ADRC
        val resolvedRawAutoExposure = if (isMonochromeMode) {
            rawAutoExposure != false
        } else {
            rawAutoExposure == true && rawExposureMode == RawAdaptiveExposureMode.OFF
        }
        return MediaMetadata(
            version = version.takeIf { it > 0 } ?: MediaMetadata().version,
            mediaType = runCatching { MediaType.valueOf(mediaType) }.getOrDefault(MediaType.IMAGE),
            lutId = lutId,
            tonemapMode = tonemapMode,
            colorRecipeParams = colorRecipeParams,
            photoColorRecipeEdits = photoColorRecipeEdits,
            baselineTarget = baselineTarget?.let { runCatching { BaselineColorCorrectionTarget.valueOf(it) }.getOrNull() },
            baselineLutId = baselineLutId,
            baselineColorRecipeParams = baselineColorRecipeParams,
            sharpening = sharpening,
            noiseReduction = noiseReduction,
            chromaNoiseReduction = chromaNoiseReduction,
            captureNoiseReductionLevel = captureNoiseReductionLevel,
            rawDenoiseValue = rawDenoiseValue,
            rawChromaDenoiseValue = rawChromaDenoiseValue,
            rawExposureCompensation = rawExposureCompensation,
            rawAutoExposure = resolvedRawAutoExposure,
            rawMeteringMode = rawMeteringMode?.let {
                runCatching { MeteringMode.valueOf(it) }.getOrNull()
            },
            rawHighlightsAdjustment = rawHighlightsAdjustment,
            rawShadowsAdjustment = rawShadowsAdjustment,
            rawBlackPointCorrection = rawBlackPointCorrection,
            rawWhitePointCorrection = rawWhitePointCorrection,
            rawLensShadingCorrectionEnabled = rawLensShadingCorrectionEnabled,
            rawDcpId = rawDcpId,
            rawCalibrationDcpId = rawCalibrationDcpId,
            rawEmbeddedDngProfileId = rawEmbeddedDngProfileId,
            rawHncsProfileId = HncsProfileManager.DEFAULT_PROFILE_ID,
            rawHncsRenderIntent = HncsRenderIntent.Standard,
            rawHncsFilmCurveMode = HncsFilmCurveMode.fromPersistedValue(
                rawHncsFilmCurveMode
            ),
            rawRenderingEngine = RawRenderingEngine.fromPersistedName(
                rawColorEngine,
                fallback = RawRenderingEngine.Standard
            ),
            rawOutputUpscaleMode = RawOutputUpscaleMode.fromName(rawOutputUpscaleMode),
            rawToneMappingParameters = RawToneMappingParameters(
                agxBlackRelativeExposure = rawAgxBlackRelativeExposure,
                agxWhiteRelativeExposure = rawAgxWhiteRelativeExposure,
                agxToe = rawAgxToe,
                agxShoulder = rawAgxShoulder,
                filmicBlackRelativeExposure = rawFilmicBlackRelativeExposure,
                filmicWhiteRelativeExposure = rawFilmicWhiteRelativeExposure,
                useProfileToneMap = rawProfileToneMap,
                useFilmToneMap = rawFilmToneMap,
                lumixPhotoStyle = LumixPhotoStyle.fromPersistedValue(rawLumixPhotoStyle),
                canonPictureStyle = CanonPictureStyle.fromPersistedValue(rawCanonPictureStyle),
                canonExposureCompensationEv = rawCanonExposureCompensationEv,
                lumixColorMatchingEnabled = rawLumixColorMatchingEnabled,
                hncsColorMatchingEnabled = rawHncsColorMatchingEnabled,
                canonUseR5ColorMatrix = rawCanonUseR5ColorMatrix,
                leicaUseM9ColorMatrix = rawLeicaUseM9ColorMatrix,
                oppoMasterVignetteEnabled = rawOppoMasterVignetteEnabled,
                useGoogleLtm = isGoogleLtmMode,
                useQualcommAdrc = isQualcommAdrcMode,
                usePhotonHdr = !isGoogleLtmMode && !isQualcommAdrcMode &&
                    (rawExposureMode == RawAdaptiveExposureMode.HDR_NET || rawPhotonHdr || legacyPhotonToneMap),
                monochromeMode = isMonochromeMode,
                monochromeFilter = monochromeFilter,
                monochromeToneStyle = monochromeToneStyle,
            ).normalized(),
            frameId = frameId,
            width = width,
            height = height,
            ratio = ratio?.let { runCatching { AspectRatio.valueOf(it) }.getOrNull() },
            cropRegion = rectOrNull(cropLeft, cropTop, cropRight, cropBottom),
            rotation = rotation,
            deviceModel = deviceModel,
            brand = brand,
            dateTaken = dateTaken,
            location = location,
            latitude = latitude,
            longitude = longitude,
            altitude = altitude,
            iso = iso,
            shutterSpeed = shutterSpeed,
            focalLength = focalLength,
            focalLength35mm = focalLength35mm,
            aperture = aperture,
            exposureBias = exposureBias,
            isImported = isImported,
            sourceUri = sourceUri,
            mimeType = mimeType,
            durationMs = durationMs,
            frameRate = frameRate,
            bitrate = bitrate,
            rotationDegrees = rotationDegrees,
            hasAudio = hasAudio,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            customProperties = decodedCustomProperties,
            exportedUris = GalleryDelimitedCodec.decodeList(exportedUris),
            computationalAperture = computationalAperture,
            computationalBokehStyle = computationalBokehStyle,
            computationalDepthModel = computationalDepthModel,
            focusPointX = focusPointX,
            focusPointY = focusPointY,
            postCropRegion = rectOrNull(postCropLeft, postCropTop, postCropRight, postCropBottom),
            postRotationDegrees = postRotationDegrees,
            postStraightenDegrees = postStraightenDegrees,
            postMirrorHorizontal = postMirrorHorizontal,
            presentationTimestampUs = presentationTimestampUs,
            droMode = droMode,
            software = software,
            isMirrored = isMirrored,
            colorSpace = runCatching { ColorSpace.Named.valueOf(colorSpace) }.getOrDefault(ColorSpace.Named.SRGB),
            manualHdrEffectEnabled = manualHdrEffectEnabled,
            hdrEffectStrength = HdrGainmapStrength.coerce(hdrEffectStrength),
            hasEmbeddedGainmap = hasEmbeddedGainmap,
            dynamicRangeProfile = dynamicRangeProfile,
            captureMode = captureMode,
            multipleExposureFrameCount = multipleExposureFrameCount,
            hasAiDenoisedBase = hasAiDenoisedBase,
            aiDenoiseStrength = aiDenoiseStrength,
            rawBlackLevelMode = rawBlackLevelMode,
            rawCustomBlackLevel = rawCustomBlackLevel,
            rawWhiteLevelMode = rawWhiteLevelMode,
            rawCustomWhiteLevel = rawCustomWhiteLevel,
            rawCfaCorrectionMode = rawCfaCorrectionMode,
            rawBlackBorderCrop = RawBlackBorderCrop(
                leftPx = rawBlackBorderCropLeftPx,
                topPx = rawBlackBorderCropTopPx,
                rightPx = rawBlackBorderCropRightPx,
                bottomPx = rawBlackBorderCropBottomPx
            ),
            cameraId = cameraId,
            applyEffectsToVideo = applyEffectsToVideo,
            spectralFilmStock = spectralFilmStock,
            spectralFilmPrint = spectralFilmPrint,
            spectralFilmParameters = spectralFilmParameters,
            fotufilmDocument = fotufilmDocument
        )
    }

    private fun rectOrNull(left: Int?, top: Int?, right: Int?, bottom: Int?): Rect? {
        if (left == null || top == null || right == null || bottom == null) return null
        return Rect(left, top, right, bottom)
    }

    private fun hasBurstPhotos(photoDir: File): Boolean {
        val burstDir = File(photoDir, BURST_DIR)
        return burstDir.exists() && (burstDir.listFiles()?.isNotEmpty() == true)
    }

    private fun queryContentSize(context: Context, uri: Uri): Long {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeColumn >= 0 && cursor.moveToFirst()) {
                return cursor.getLong(sizeColumn)
            }
        }
        return context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            descriptor.statSize
        } ?: 0L
    }
}
