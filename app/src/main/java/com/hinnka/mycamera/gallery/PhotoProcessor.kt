package com.hinnka.mycamera.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Gainmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.Size
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.data.UserPreferencesRepository
import com.hinnka.mycamera.frame.FrameManager
import com.hinnka.mycamera.frame.FrameRenderer
import com.hinnka.mycamera.frame.FrameTemplate
import com.hinnka.mycamera.hdr.GainmapResult
import com.hinnka.mycamera.hdr.GainmapSourceSet
import com.hinnka.mycamera.hdr.HdrBuffer
import com.hinnka.mycamera.hdr.HdrBufferEncoding
import com.hinnka.mycamera.hdr.LuminanceGainMap
import com.hinnka.mycamera.hdr.LuminanceGainMapEncoding
import com.hinnka.mycamera.hdr.RawGainmapMath
import com.hinnka.mycamera.hdr.RawHdrSidecarEncoding
import com.hinnka.mycamera.hdr.RawHdrSidecarPixels
import com.hinnka.mycamera.hdr.RawHdrSidecarTexture
import com.hinnka.mycamera.hdr.SourceKind
import com.hinnka.mycamera.hdr.isEncodedSrgbFamily
import com.hinnka.mycamera.lut.ColorCorrectionPipelineResolver
import com.hinnka.mycamera.lut.LivePreviewGeometry
import com.hinnka.mycamera.lut.LutImageProcessor
import com.hinnka.mycamera.lut.LutManager
import com.hinnka.mycamera.lut.LutRenderLayer
import com.hinnka.mycamera.processor.DepthBokehProcessor
import com.hinnka.mycamera.processor.BokehStyle
import com.hinnka.mycamera.raw.RawOutputScaling
import com.hinnka.mycamera.raw.RawDigitalZoomResampling
import com.hinnka.mycamera.raw.RawDemosaicAlgorithm
import com.hinnka.mycamera.raw.RawDemosaicProcessor
import com.hinnka.mycamera.raw.RawHdrRenderResult
import com.hinnka.mycamera.raw.RawMetadata
import com.hinnka.mycamera.raw.RawPhotonHdrMetadata
import com.hinnka.mycamera.raw.RawMgcTuningSnr
import com.hinnka.mycamera.raw.RawNoiseProfileManager
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.utils.BitmapUtils
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocumentStorage
import com.hinnka.mycamera.utils.PLog
import android.net.Uri
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.raw.MgcBitmapNoiseModel
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.roundToInt

private const val RAW_HDR_REFERENCE_ASPECT_TOLERANCE = 0.0015f
private const val PHOTON_DENOISE_PREFIX = "photon_denoise_"
private const val PHOTON_DENOISE_MAX_ENTRIES = 2

internal fun supportsRawHdrSidecar(metadata: MediaMetadata): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        metadata.rawRenderingEngine.supportsHdrReference(metadata.rawToneMappingParameters) &&
        !metadata.isMirrored && !metadata.hasAiDenoisedBase &&
        metadata.computationalAperture == null && metadata.postCropRegion == null &&
        !metadata.postMirrorHorizontal &&
        PostEditGeometry.normalizeRotation(metadata.postRotationDegrees) == 0 &&
        PostEditGeometry.normalizeStraightenDegrees(metadata.postStraightenDegrees) == 0f

/**
 * 照片处理器
 *
 * 集中管理照片的 LUT、旋转、亮度和边框应用逻辑
 */
class PhotoProcessor(
    private val lutManager: LutManager,
    private val lutImageProcessor: LutImageProcessor,
    private val frameManager: FrameManager,
    private val frameRenderer: FrameRenderer,
    private val depthBokehProcessor: DepthBokehProcessor,
    private val userPreferencesRepository: UserPreferencesRepository,
) {
    private val colorCorrectionPipelineResolver = ColorCorrectionPipelineResolver(lutManager)
    private val photonDenoiseBaseMutex = Mutex()
    private val photonDenoiseSourceCrc = java.util.concurrent.ConcurrentHashMap<String, Long>()

    data class HdrFrameOutput(
        val bitmap: Bitmap,
        val gainmapResult: GainmapResult?,
    )

    private data class ResolvedFrame(
        val template: FrameTemplate,
        val metadata: MediaMetadata,
    )

    private suspend fun resolveRawLensShadingCorrectionEnabled(metadata: MediaMetadata): Boolean {
        return metadata.rawLensShadingCorrectionEnabled
            ?: if (metadata.isImported) {
                // Imported DNG files default to consuming their embedded residual/complete map,
                // while an explicit photo-level edit is still honored above.
                true
            } else {
                userPreferencesRepository.latest().rawLensShadingCorrectionEnabled
            }
    }

    /**
     * 非 RAW 照片的降噪基底（对应 RAW 烘焙进 original.jpg 的降噪）：对 [source] 全分辨率跑一次
     * Bitmap 降噪（LutImageProcessor.applyBitmapDenoise）并持久化，预览/导出直接加载基底并以 0 强度走 LUT。
     *
     * 每个条目以源文件内容与强度为 key，最多保留 [PHOTON_DENOISE_MAX_ENTRIES] 个、按最近使用淘汰：
     * 已保存的强度与编辑中（未保存）的强度各占一个条目，互不覆盖。真正开始重建前调用 [onBuild]。
     * 两个强度都为 0 时无需基底，返回 false；否则返回是否新建了条目。
     */
    suspend fun updatePhotonDenoiseBase(
        context: Context,
        photoId: String,
        source: File,
        noiseReduction: Float,
        chromaNoiseReduction: Float,
        sensorIso: Int?,
        onBuild: () -> Unit = {},
    ): Boolean {
        val luma = DenoiseStrength.clamp(noiseReduction)
        val chroma = DenoiseStrength.clamp(chromaNoiseReduction)
        if (luma <= 0f && chroma <= 0f) return false
        val dir = GalleryManager.getPhotonDenoiseDir(context, photoId)
        photonDenoiseBaseMutex.withLock {
            val key = withContext(Dispatchers.IO) { photonDenoiseKey(source, luma, chroma, sensorIso) }
            if (withContext(Dispatchers.IO) { findPhotonDenoiseEntry(dir, key)?.touch() } != null) return false
            onBuild()
            val input = GalleryManager.loadBitmap(context, Uri.fromFile(source)) ?: return false
            val denoised = try {
                lutImageProcessor.applyBitmapDenoise(input, luma, chroma, sensorIso)
            } catch (e: Throwable) {
                input.recycle()
                throw e
            }
            input.recycle()
            if (denoised === input) return false
            val written = withContext(Dispatchers.IO) {
                val entry = PhotonDenoiseEntry.of(dir, key)
                val tmp = File(dir, "${entry.image.name}.tmp")
                try {
                    tmp.outputStream().use { denoised.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                } finally {
                    denoised.recycle()
                }
                entry.keyFile.delete()
                (tmp.renameTo(entry.image) || run { tmp.delete(); false }).also {
                    if (it) {
                        entry.keyFile.writeText(key)
                        prunePhotonDenoiseEntries(dir)
                    }
                }
            }
            if (written) PLog.d("PhotoProcessor", "Photon denoise base rebuilt: $photoId luma=$luma chroma=$chroma")
            return written
        }
    }

    /**
     * 加载 [source] 在给定强度下的降噪基底，没有时返回 null（不降噪）。只读取：基底只在
     * 编辑页降噪滑块松手时由 [updatePhotonDenoiseBase] 生成，其他入口从不跑降噪。
     */
    suspend fun loadPhotonDenoiseBase(
        context: Context,
        photoId: String,
        source: File,
        noiseReduction: Float,
        chromaNoiseReduction: Float,
        sensorIso: Int?,
        maxEdge: Int? = null,
    ): Bitmap? {
        return withPhotonDenoiseBase(context, photoId, source, noiseReduction, chromaNoiseReduction, sensorIso) {
            GalleryManager.loadBitmap(context, Uri.fromFile(it), maxEdge)
        }
    }

    internal suspend fun <T> withPhotonDenoiseBase(
        context: Context,
        photoId: String,
        source: File,
        noiseReduction: Float,
        chromaNoiseReduction: Float,
        sensorIso: Int?,
        use: suspend (File) -> T,
    ): T? {
        val luma = DenoiseStrength.clamp(noiseReduction)
        val chroma = DenoiseStrength.clamp(chromaNoiseReduction)
        if (luma <= 0f && chroma <= 0f) return null
        val dir = GalleryManager.getPhotonDenoiseDir(context, photoId)
        return photonDenoiseBaseMutex.withLock {
            withContext(Dispatchers.IO) {
                findPhotonDenoiseEntry(dir, photonDenoiseKey(source, luma, chroma, sensorIso))?.touch()?.let {
                    use(it.image)
                }
            }
        }
    }

    private class PhotonDenoiseEntry(val image: File, val keyFile: File) {
        fun touch() = apply { image.setLastModified(System.currentTimeMillis()) }

        companion object {
            fun of(dir: File, key: String): PhotonDenoiseEntry {
                val stem = "$PHOTON_DENOISE_PREFIX${Integer.toHexString(key.hashCode())}"
                return PhotonDenoiseEntry(File(dir, "$stem.jpg"), File(dir, "$stem.key"))
            }
        }
    }

    private fun findPhotonDenoiseEntry(dir: File, key: String): PhotonDenoiseEntry? =
        PhotonDenoiseEntry.of(dir, key).takeIf {
            it.image.exists() && it.keyFile.exists() && it.keyFile.readText() == key
        }

    private fun prunePhotonDenoiseEntries(dir: File) {
        val files = dir.listFiles { file -> file.name.startsWith(PHOTON_DENOISE_PREFIX) } ?: return
        val stems = files.groupBy { it.nameWithoutExtension }
        stems.entries
            .sortedByDescending { (_, group) -> group.firstOrNull { it.extension == "jpg" }?.lastModified() ?: 0L }
            .drop(PHOTON_DENOISE_MAX_ENTRIES)
            .forEach { (_, group) -> group.forEach(File::delete) }
        // 旧版单槽基底
        File(dir, "photon_denoise.jpg").delete()
        File(dir, "photon_denoise.key").delete()
    }

    /**
     * 源文件以内容 CRC32 标识（按路径、修改时间、大小缓存）：bokeh.jpg 等派生文件会被原样重写，
     * 只看修改时间会让内容未变的基底失效。
     */
    private fun photonDenoiseKey(source: File, luma: Float, chroma: Float, sensorIso: Int?): String {
        val stamp = "${source.absolutePath}|${source.lastModified()}|${source.length()}"
        val crc = photonDenoiseSourceCrc[stamp] ?: CRC32().run {
            source.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    update(buffer, 0, read)
                }
            }
            value
        }.also {
            if (photonDenoiseSourceCrc.size > 64) photonDenoiseSourceCrc.clear()
            photonDenoiseSourceCrc[stamp] = it
        }
        // The noise model signature retires bases built by another denoiser or calibration.
        val model = MgcBitmapNoiseModel.cacheSignature(sensorIso)
        val sourceName = GalleryManager.denoiseSourceName(source)
        return "v3|$sourceName|${source.length()}|$crc|$luma|$chroma|$model"
    }

    private fun resolveNoiseReduction(metadata: MediaMetadata, fallback: Float): Float {
        return metadata.noiseReduction ?: (if (metadata.isImported) 0f else fallback)
    }

    private fun resolveChromaNoiseReduction(metadata: MediaMetadata, fallback: Float): Float {
        return metadata.chromaNoiseReduction ?: (if (metadata.isImported) 0f else fallback)
    }

    suspend fun prepareUltraHdrSource(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        sharpening: Float? = null,
        noiseReduction: Float = 0f,
        chromaNoiseReduction: Float = 0f,
        reuseRawSidecar: Boolean = true,
        allowSdrFallback: Boolean = true,
        persistBokeh: Boolean = true,
        forDetailTiles: Boolean = false,
    ): GainmapSourceSet? {
        if (!metadata.manualHdrEffectEnabled) {
            return null
        }

        if (reuseRawSidecar) {
            GalleryManager.prepareRawHdrSidecarSource(context, photoId, metadata, this)?.let { return it }
        }
        var source: GainmapSourceSet? = null

        val dngFile = GalleryManager.getDngFile(context, photoId)
        if (dngFile.exists()) {
            if (!metadata.rawRenderingEngine.supportsHdrReference(metadata.rawToneMappingParameters)) {
                return null
            }
            source = processDngForUltraHdr(
                context = context,
                photoId = photoId,
                dngPath = dngFile.absolutePath,
                metadata = metadata,
                sharpening = sharpening ?: RawSharpeningDefaults.DEFAULT_STRENGTH,
                noiseReduction = noiseReduction,
                chromaNoiseReduction = chromaNoiseReduction,
                persistBokeh = persistBokeh,
                forDetailTiles = forDetailTiles,
            )
            // Pro-mode RAW must never silently fabricate an empirical SDR-estimated gainmap.
            if (source == null) return null
        }

        if (source == null && !allowSdrFallback) return null
        if (source == null) {
            if (GalleryManager.getOriginalImageFile(context, photoId) != null) {
                if (EmbeddedGainmapReusePolicy.canReuse(metadata)) {
                    val bitmap = GalleryManager.loadBitmap(context, photoId, preserveHdr = true, metadata = metadata)
                    if (bitmap != null) {
                        source = GainmapSourceSet(
                            sdrBase = bitmap,
                            sourceKind = SourceKind.SDR_BITMAP,
                            confidence = 1.0f,
                            displayHdrSdrRatio = readDisplayHdrSdrRatio()
                        )
                    }
                } else if (metadata.hasEmbeddedGainmap) {
                    PLog.d("PhotoProcessor", "Skip embedded gainmap reuse after edits: $photoId")
                }
            }
        }

        // If source was generated from DNG, and we have an AI denoised base, replace the sdrBase.
        // The AI base is persisted in ai_denoise.jpg so exports and HDR gainmaps never rerun the slow model.
        if (source != null && metadata.hasAiDenoisedBase) {
            val aiFile = GalleryManager.getAiDenoiseFile(context, photoId)
            if (aiFile.exists()) {
                // Luma noise reduction after AI denoise, as in [processBitmapSource].
                val bitmap = loadPhotonDenoiseBase(
                    context, photoId, aiFile, resolveNoiseReduction(metadata, 0f), 0f, metadata.iso
                ) ?: BitmapFactory.decodeFile(aiFile.absolutePath)
                if (bitmap != null) {
                    val finalSharpening = metadata.sharpening ?: if (metadata.isImported) 0f else sharpening ?: 0f

                    var lutLuminanceGainBitmap: Bitmap? = null
                    val sdrBitmap = processBitmap(
                        context = context,
                        photoId = photoId,
                        input = bitmap,
                        metadata = metadata,
                        sharpening = finalSharpening,
                        useComputationalAperture = true,
                        applyFrameWatermark = false,
                        onLutLuminanceGainMap = if (source.hdrColorReference == null) {
                            { lutLuminanceGainBitmap = it }
                        } else null,
                        lutLuminanceGainDownsample = RawGainmapMath.DOWNSAMPLE,
                        persistBokeh = persistBokeh,
                        forDetailTiles = forDetailTiles,
                    )
                    lutLuminanceGainBitmap = lutLuminanceGainBitmap?.let {
                        applyPostEditGeometry(it, metadata, "ai_lut_luminance_gain")
                    }
                    lutLuminanceGainBitmap = lutLuminanceGainBitmap?.let {
                        alignLutLuminanceGainMapToSdr(sdrBitmap, it)
                    }
                    val previousSdrBase = source.sdrBase
                    val previousLutLuminanceGainMap = source.lutLuminanceGainMap?.bitmap
                    source = source.copy(
                        sdrBase = sdrBitmap,
                        lutLuminanceGainMap = lutLuminanceGainBitmap?.let {
                            LuminanceGainMap(it, LuminanceGainMapEncoding.LINEAR_RATIO)
                        },
                    )
                    if (previousLutLuminanceGainMap?.isRecycled == false) {
                        previousLutLuminanceGainMap.recycle()
                    }
                    if (!previousSdrBase.isRecycled) previousSdrBase.recycle()
                }
            }
        }

        if (source != null) {
            return source
        }


        val fallbackFile = if (metadata.hasAiDenoisedBase) {
            GalleryManager.getAiDenoiseFile(context, photoId).takeIf { it.exists() }
        } else {
            GalleryManager.getOriginalImageFile(context, photoId)
        }
        val sdrBitmap = fallbackFile?.let { file ->
            processBitmapSource(context, photoId, file, metadata, sharpening ?: 0f, applyFrameWatermark = false) {
                if (metadata.hasAiDenoisedBase) BitmapFactory.decodeFile(file.absolutePath)
                else GalleryManager.loadOriginalBitmap(context, photoId)
            }
        }
        if (sdrBitmap != null) {
            return GainmapSourceSet(
                sdrBase = sdrBitmap,
                hdrReference = null,
                sourceKind = SourceKind.SDR_BITMAP,
                confidence = 0.35f,
                displayHdrSdrRatio = readDisplayHdrSdrRatio()
            )
        }

        return null
    }

    /**
     * Builds the SDR-backed HDR source from an in-memory capture result that has
     * already received computational bokeh. This keeps detail-HDR generation and
     * export on the same pixels without running the full-resolution bokeh pass again.
     */
    suspend fun prepareUltraHdrSourceFromProcessedSdr(
        context: Context,
        photoId: String,
        processedSdr: Bitmap,
        metadata: MediaMetadata,
        sharpening: Float = 0f,
    ): GainmapSourceSet? {
        if (!metadata.manualHdrEffectEnabled) return null

        val sdrBase = processBitmap(
            context = context,
            photoId = photoId,
            input = processedSdr,
            metadata = metadata,
            sharpening = sharpening,
            useComputationalAperture = false,
            applyFrameWatermark = false,
        )
        return GainmapSourceSet(
            sdrBase = sdrBase,
            hdrReference = null,
            sourceKind = SourceKind.SDR_BITMAP,
            confidence = 0.35f,
            displayHdrSdrRatio = readDisplayHdrSdrRatio(),
        )
    }

    private fun readDisplayHdrSdrRatio(): Float = GalleryManager.hdrSdrRatio

    internal suspend fun prepareRawHdrSidecarSource(
        sdrBitmap: Bitmap,
        metadata: MediaMetadata,
        texture: RawHdrSidecarTexture? = null,
        pixels: RawHdrSidecarPixels? = null,
        allowScaledTexture: Boolean = false,
        forDetailTiles: Boolean = false,
    ): GainmapSourceSet? {
        if (!supportsRawHdrSidecar(metadata) || (texture == null && pixels == null)) return null
        if (!allowScaledTexture && texture != null &&
            (texture.sdrWidth != sdrBitmap.width || texture.sdrHeight != sdrBitmap.height)
        ) return null
        val colorCorrection = resolveColorCorrection(metadata)
        if ((pixels?.encoding ?: texture?.encoding) == RawHdrSidecarEncoding.RGB_F16) {
            val referencePixels = pixels ?: texture?.readPixels() ?: return null
            val reference = referencePixels.toRgbBitmap() ?: return null
            var sdr = sdrBitmap
            var success = false
            try {
                sdr = lutImageProcessor.applyLutStack(
                    sdrBitmap, colorCorrection.baselineLayer, colorCorrection.creativeLayer, forDetailTiles,
                )
                val hdrLutStack = lutImageProcessor.prepareHdrLutStack(
                    colorCorrection.baselineLayer, colorCorrection.creativeLayer,
                )
                return GainmapSourceSet(
                    sdrBase = sdr,
                    sourceKind = SourceKind.RAW,
                    displayHdrSdrRatio = readDisplayHdrSdrRatio(),
                    rawHdrSidecarTexture = texture,
                    rawHdrSidecarPixels = pixels,
                    hdrColorReference = HdrBuffer(
                        reference, HdrBufferEncoding.LINEAR_SRGB,
                        requiresExposureMatch = referencePixels.requiresExposureMatch,
                        lutStack = hdrLutStack,
                        hasColorLook = true,
                    ),
                ).also { success = true }
            } finally {
                if (!success) {
                    if (sdr !== sdrBitmap) sdr.recycle()
                    reference.recycle()
                }
            }
        }
        val rendered = lutImageProcessor.applyLutStackWithLuminanceGain(
            sdrBitmap,
            colorCorrection.baselineLayer,
            colorCorrection.creativeLayer,
            luminanceGainDownsample = RawGainmapMath.DOWNSAMPLE,
            forDetailTiles = forDetailTiles,
        )
        val luminanceGain = rendered.luminanceGainMap
        if (luminanceGain == null || !rendered.bitmap.colorSpace.isEncodedSrgbFamily()) {
            luminanceGain?.recycle()
            if (rendered.bitmap !== sdrBitmap) rendered.bitmap.recycle()
            return null
        }
        return GainmapSourceSet(
            sdrBase = rendered.bitmap,
            lutLuminanceGainMap = LuminanceGainMap(luminanceGain, LuminanceGainMapEncoding.LINEAR_RATIO),
            sourceKind = SourceKind.RAW,
            confidence = 0.8f,
            displayHdrSdrRatio = readDisplayHdrSdrRatio(),
            rawHdrSidecarTexture = texture,
            rawHdrSidecarPixels = pixels,
        )
    }

    suspend fun prepareUltraHdrSourceFromRawResult(
        context: Context,
        photoId: String?,
        rawResult: RawHdrRenderResult,
        metadata: MediaMetadata,
        sharpening: Float = 0f,
        noiseReduction: Float = 0f,
        chromaNoiseReduction: Float = 0f,
        applyMirror: Boolean = false,
        preparedSdrBitmap: Bitmap? = null,
        preparedGuideBitmap: Bitmap? = null,
        persistBokeh: Boolean = true,
        forDetailTiles: Boolean = false,
    ): GainmapSourceSet? = withContext(Dispatchers.IO) {
        rawResult.hdrSidecarTexture?.let {
            prepareRawHdrSidecarSource(
                preparedSdrBitmap ?: preparedGuideBitmap ?: rawResult.sdrBitmap,
                metadata,
                texture = it,
                forDetailTiles = forDetailTiles,
            )?.let { prepared -> return@withContext prepared }
        }
        val rawReference = rawResult.hdrReferenceBitmap ?: return@withContext null
        val colorCorrection = resolveColorCorrection(metadata)
        val owned = mutableSetOf<Bitmap>()
        var result: GainmapSourceSet? = null
        fun retain(bitmap: Bitmap): Bitmap {
            if (bitmap !== rawResult.sdrBitmap &&
                bitmap !== rawReference &&
                bitmap !== preparedSdrBitmap &&
                bitmap !== preparedGuideBitmap
            ) {
                owned.add(bitmap)
            }
            return bitmap
        }
        fun releaseOwned(bitmap: Bitmap) {
            if (owned.remove(bitmap) && !bitmap.isRecycled) bitmap.recycle()
        }
        fun replace(previous: Bitmap, next: Bitmap): Bitmap {
            if (previous !== next) releaseOwned(previous)
            return retain(next)
        }
        try {
            val mirror = applyMirror && metadata.isMirrored
            val needsGuide = preparedSdrBitmap == null || metadata.computationalAperture != null
            val guide: Bitmap? = if (needsGuide) {
                preparedGuideBitmap
                    ?: if (mirror) retain(BitmapUtils.flipHorizontal(rawResult.sdrBitmap)) else rawResult.sdrBitmap
            } else {
                preparedGuideBitmap
            }
            var sdr = preparedSdrBitmap ?: checkNotNull(guide)
            var hdr = retain(normalizeRawHdrReferenceForGainmap(rawResult, guide ?: sdr, rawReference))
            if (mirror) hdr = replace(hdr, BitmapUtils.flipHorizontal(hdr))

            metadata.computationalAperture?.let { aperture ->
                val bokehGuide = checkNotNull(guide)
                suspend fun renderBokeh(input: Bitmap): Bitmap = retain(depthBokehProcessor.applyHighQualityBokeh(
                    context, photoId, input, metadata.focusPointX, metadata.focusPointY, aperture,
                    BokehStyle.fromPersistedName(metadata.computationalBokehStyle),
                    depthModel = metadata.bokehDepthModel,
                    guideImage = bokehGuide,
                ))
                if (preparedSdrBitmap == null) {
                    sdr = renderBokeh(bokehGuide)
                    if (persistBokeh && photoId != null && sdr !== bokehGuide) {
                        GalleryManager.saveBokehPhoto(context, photoId, sdr, metadata)
                    }
                }
                hdr = replace(hdr, renderBokeh(hdr))
            }
            if (guide != null && guide !== sdr) releaseOwned(guide)
            hdr = replace(hdr, alignHdrReferenceSizeToSdr(sdr, hdr, "raw_pre_crop"))
            sdr = replace(sdr, lutImageProcessor.applyLutStack(
                sdr, colorCorrection.baselineLayer, colorCorrection.creativeLayer, forDetailTiles,
            ))
            val gradedHdr = lutImageProcessor.applyHdrLutStack(
                hdr, colorCorrection.baselineLayer, colorCorrection.creativeLayer,
            )
            hdr = replace(hdr, gradedHdr)
            sdr = replace(sdr, applyPostEditGeometry(sdr, metadata, "raw_sdr", recycleIntermediates = true))
            hdr = replace(hdr, applyPostEditGeometry(hdr, metadata, "raw_hdr", recycleIntermediates = true))
            hdr = replace(hdr, alignHdrReferenceSizeToSdr(sdr, hdr, "raw_post_crop"))
            result = GainmapSourceSet(
                sdrBase = sdr,
                sourceKind = SourceKind.RAW,
                displayHdrSdrRatio = readDisplayHdrSdrRatio(),
                hdrColorReference = HdrBuffer(hdr, HdrBufferEncoding.LINEAR_SRGB, hasColorLook = true),
            )
            result
        } finally {
            for (bitmap in owned) {
                if (bitmap !== result?.sdrBase && bitmap !== result?.referenceBitmap && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun normalizeRawHdrReferenceForGainmap(
        rawResult: RawHdrRenderResult,
        sdrBitmap: Bitmap,
        hdrReferenceBitmap: Bitmap,
    ): Bitmap {
        val hdr = hdrReferenceBitmap
        if (hdr.width == sdrBitmap.width && hdr.height == sdrBitmap.height) {
            return hdr
        }

        val cropped = cropFullRawHdrReferenceToOutput(rawResult, hdr)
        val aligned = cropped?.let { candidate ->
            alignHdrReferenceSizeToSdr(sdrBitmap, candidate, "raw_output_bounds").also { aligned ->
                if (aligned !== candidate && candidate !== hdr && !candidate.isRecycled) {
                    candidate.recycle()
                }
            }
        } ?: alignHdrReferenceSizeToSdr(sdrBitmap, hdr, "raw_size_fallback")

        PLog.w(
            "PhotoProcessor",
            "RAW HDR reference size normalized for gainmap: " +
                "sdr=${sdrBitmap.width}x${sdrBitmap.height}, " +
                "hdr=${hdr.width}x${hdr.height}, " +
                "raw=${rawResult.rawInputWidth}x${rawResult.rawInputHeight}, " +
                "bounds=${rawResult.outputSourceBounds}, " +
                "effectiveDefaultCrop=${rawResult.effectiveDefaultCrop}, " +
                "result=${aligned.width}x${aligned.height}"
        )
        return aligned
    }

    private fun cropFullRawHdrReferenceToOutput(
        rawResult: RawHdrRenderResult,
        hdrReferenceBitmap: Bitmap,
    ): Bitmap? {
        val rawWidth = rawResult.rawInputWidth.takeIf { it > 0 } ?: return null
        val rawHeight = rawResult.rawInputHeight.takeIf { it > 0 } ?: return null
        if (hdrReferenceBitmap.width != rawWidth || hdrReferenceBitmap.height != rawHeight) {
            return null
        }
        val sourceBounds = rawResult.outputSourceBounds ?: return null
        val safeBounds = Rect(sourceBounds)
        if (!safeBounds.intersect(Rect(0, 0, rawWidth, rawHeight)) || safeBounds.isEmpty) {
            return null
        }
        val cropped = Bitmap.createBitmap(
            hdrReferenceBitmap,
            safeBounds.left,
            safeBounds.top,
            safeBounds.width(),
            safeBounds.height()
        )
        val rotated = rotateBitmapForRawOutput(cropped, rawResult.outputRotation)
        if (rotated !== cropped && !cropped.isRecycled) {
            cropped.recycle()
        }
        return rotated
    }

    private fun rotateBitmapForRawOutput(input: Bitmap, rotation: Int): Bitmap {
        val normalized = ((rotation % 360) + 360) % 360
        if (normalized == 0) return input
        val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
        return Bitmap.createBitmap(input, 0, 0, input.width, input.height, matrix, true)
    }

    private fun alignHdrReferenceSizeToSdr(
        sdrBitmap: Bitmap,
        hdrReferenceBitmap: Bitmap,
        label: String,
    ): Bitmap {
        val aspectAligned = cropHdrReferenceToSdrAspect(sdrBitmap, hdrReferenceBitmap, label)
        if (aspectAligned.width == sdrBitmap.width && aspectAligned.height == sdrBitmap.height) {
            return aspectAligned
        }
        PLog.w(
            "PhotoProcessor",
            "Scaling RAW HDR reference for gainmap ($label): " +
                "hdr=${aspectAligned.width}x${aspectAligned.height}, " +
                "sdr=${sdrBitmap.width}x${sdrBitmap.height}"
        )
        val scaled = Bitmap.createScaledBitmap(aspectAligned, sdrBitmap.width, sdrBitmap.height, true)
        if (aspectAligned !== hdrReferenceBitmap && !aspectAligned.isRecycled) {
            aspectAligned.recycle()
        }
        return scaled
    }

    private fun alignLutLuminanceGainMapToSdr(sdrBitmap: Bitmap, gainMap: Bitmap): Bitmap {
        val targetWidth = ((sdrBitmap.width + RawGainmapMath.DOWNSAMPLE - 1) /
            RawGainmapMath.DOWNSAMPLE).coerceAtLeast(1)
        val targetHeight = ((sdrBitmap.height + RawGainmapMath.DOWNSAMPLE - 1) /
            RawGainmapMath.DOWNSAMPLE).coerceAtLeast(1)
        if (gainMap.width == targetWidth && gainMap.height == targetHeight) return gainMap

        PLog.d(
            "PhotoProcessor",
            "Align LUT luminance sidecar ${gainMap.width}x${gainMap.height} -> " +
                "${targetWidth}x$targetHeight"
        )
        val aligned = Bitmap.createScaledBitmap(gainMap, targetWidth, targetHeight, true)
        if (aligned !== gainMap && !gainMap.isRecycled) gainMap.recycle()
        return aligned
    }

    private fun cropHdrReferenceToSdrAspect(
        sdrBitmap: Bitmap,
        hdrReferenceBitmap: Bitmap,
        label: String,
    ): Bitmap {
        if (sdrBitmap.width <= 0 || sdrBitmap.height <= 0 ||
            hdrReferenceBitmap.width <= 0 || hdrReferenceBitmap.height <= 0
        ) {
            return hdrReferenceBitmap
        }

        val targetAspect = sdrBitmap.width.toFloat() / sdrBitmap.height.toFloat()
        val sourceAspect = hdrReferenceBitmap.width.toFloat() / hdrReferenceBitmap.height.toFloat()
        val aspectError = abs(sourceAspect - targetAspect) / targetAspect
        if (aspectError <= RAW_HDR_REFERENCE_ASPECT_TOLERANCE) {
            return hdrReferenceBitmap
        }

        val cropWidth: Int
        val cropHeight: Int
        if (sourceAspect > targetAspect) {
            cropHeight = hdrReferenceBitmap.height
            cropWidth = (cropHeight * targetAspect).roundToInt()
                .coerceIn(1, hdrReferenceBitmap.width)
        } else {
            cropWidth = hdrReferenceBitmap.width
            cropHeight = (cropWidth / targetAspect).roundToInt()
                .coerceIn(1, hdrReferenceBitmap.height)
        }

        if (cropWidth == hdrReferenceBitmap.width && cropHeight == hdrReferenceBitmap.height) {
            return hdrReferenceBitmap
        }

        val left = (hdrReferenceBitmap.width - cropWidth).coerceAtLeast(0) / 2
        val top = (hdrReferenceBitmap.height - cropHeight).coerceAtLeast(0) / 2
        PLog.w(
            "PhotoProcessor",
            "Cropping RAW HDR reference to SDR aspect ($label): " +
                "hdr=${hdrReferenceBitmap.width}x${hdrReferenceBitmap.height}, " +
                "sdr=${sdrBitmap.width}x${sdrBitmap.height}, " +
                "crop=${left},${top},${cropWidth}x${cropHeight}"
        )
        return Bitmap.createBitmap(hdrReferenceBitmap, left, top, cropWidth, cropHeight)
    }

    suspend fun process(
        context: Context, photoId: String, metadata: MediaMetadata,
        sharpening: Float? = null,
        noiseReduction: Float = 0f,
        chromaNoiseReduction: Float = 0f,
        onRawMetadata: ((RawMetadata) -> Unit)? = null
    ): Bitmap? {
        val dngFile = GalleryManager.getDngFile(context, photoId)

        if (metadata.hasAiDenoisedBase) {
            val aiFile = GalleryManager.getAiDenoiseFile(context, photoId)
            if (aiFile.exists()) {
                return processBitmapSource(context, photoId, aiFile, metadata, sharpening ?: 0f) {
                    GalleryManager.loadBitmap(context, Uri.fromFile(aiFile))
                }
            }
            return null
        }

        if (dngFile.exists()) {
            return processDng(
                context,
                photoId,
                dngFile.absolutePath,
                metadata,
                sharpening ?: RawSharpeningDefaults.DEFAULT_STRENGTH,
                noiseReduction,
                chromaNoiseReduction,
                onRawMetadata
            )
        } else {
            val originalFile = GalleryManager.getOriginalImageFile(context, photoId) ?: return null
            return processBitmapSource(context, photoId, originalFile, metadata, sharpening ?: 0f) {
                GalleryManager.loadOriginalBitmap(context, photoId)
            }
        }
    }

    /**
     * [processBitmap] of a non-RAW source file (original or AI base): the Photon denoise base of the
     * saved strengths replaces it when one exists, otherwise the photo renders without denoise.
     * With a computational aperture the preview uses the selected model's bokeh rendition. The export uses it
     * as is instead of re-running the bokeh pass on the undenoised source.
     */
    private suspend fun processBitmapSource(
        context: Context,
        photoId: String,
        source: File,
        metadata: MediaMetadata,
        sharpening: Float,
        applyFrameWatermark: Boolean = true,
        loadSource: () -> Bitmap?,
    ): Bitmap? {
        val bokehFile = GalleryManager.getCachedBokehFile(context, photoId, metadata)
        val base = loadPhotonDenoiseBase(
            context = context,
            photoId = photoId,
            source = bokehFile ?: source,
            noiseReduction = resolveNoiseReduction(metadata, 0f),
            // With an AI denoised base, color noise was reduced before AI denoise; only luma remains.
            chromaNoiseReduction = if (metadata.hasAiDenoisedBase) 0f else resolveChromaNoiseReduction(metadata, 0f),
            sensorIso = metadata.iso,
        )
        return processBitmap(
            context = context,
            photoId = photoId,
            input = base ?: loadSource() ?: return null,
            metadata = metadata,
            sharpening = sharpening,
            useComputationalAperture = base == null || bokehFile == null,
            applyFrameWatermark = applyFrameWatermark,
        )
    }

    private suspend fun processDngForUltraHdr(
        context: Context,
        photoId: String?,
        dngPath: String,
        metadata: MediaMetadata,
        sharpening: Float,
        noiseReduction: Float = 0f,
        chromaNoiseReduction: Float = 0f,
        persistBokeh: Boolean = true,
        forDetailTiles: Boolean = false,
    ): GainmapSourceSet? = withContext(Dispatchers.IO) {
        val rawSharpening = metadata.sharpening
            ?: if (metadata.isImported) RawSharpeningDefaults.DEFAULT_STRENGTH else sharpening
        val rawResult = renderDngForHdrSources(
            context = context,
            dngPath = dngPath,
            metadata = metadata,
            rawSharpening = rawSharpening,
            rawNoiseReduction = resolveNoiseReduction(metadata, noiseReduction),
            rawChromaNoiseReduction = resolveChromaNoiseReduction(metadata, chromaNoiseReduction),
            includeHdrReference = true,
        ) ?: return@withContext null
        var prepared: GainmapSourceSet? = null
        try {
            prepared = prepareUltraHdrSourceFromRawResult(
                context = context,
                photoId = photoId,
                rawResult = rawResult,
                metadata = metadata,
                sharpening = rawSharpening,
                noiseReduction = noiseReduction,
                chromaNoiseReduction = chromaNoiseReduction,
                applyMirror = true,
                persistBokeh = persistBokeh,
                forDetailTiles = forDetailTiles,
            )
            prepared
        } finally {
            if (rawResult.sdrBitmap !== prepared?.sdrBase && !rawResult.sdrBitmap.isRecycled) {
                rawResult.sdrBitmap.recycle()
            }
            rawResult.hdrReferenceBitmap?.let {
                if (it !== prepared?.referenceBitmap && !it.isRecycled) it.recycle()
            }
        }
    }

    internal suspend fun renderRawHdrSidecarFromDng(
        context: Context,
        dngFile: File,
        metadata: MediaMetadata,
        originalBounds: Size,
        settings: RawHdrSidecarStore.OriginalRenderSettings? = null,
    ): RawHdrSidecarPixels? {
        val rawResult = renderDngForHdrSources(
            context = context,
            dngPath = dngFile.absolutePath,
            metadata = metadata,
            rawSharpening = metadata.sharpening ?: RawSharpeningDefaults.DEFAULT_STRENGTH,
            rawNoiseReduction = resolveNoiseReduction(metadata, 0f),
            rawChromaNoiseReduction = resolveChromaNoiseReduction(metadata, 0f),
            includeHdrReference = false,
            includeHdrSidecar = true,
            originalRenderSettings = settings,
        ) ?: return null
        val texture = rawResult.hdrSidecarTexture
        try {
            rawResult.sdrBitmap.recycle()
            if (texture == null || texture.sdrWidth != originalBounds.width || texture.sdrHeight != originalBounds.height) {
                return null
            }
            return texture.readPixels()
        } finally {
            if (texture != null) withContext(NonCancellable) { texture.release() }
        }
    }

    private suspend fun renderDngForHdrSources(
        context: Context,
        dngPath: String,
        metadata: MediaMetadata,
        rawSharpening: Float,
        rawNoiseReduction: Float,
        rawChromaNoiseReduction: Float,
        includeHdrReference: Boolean,
        originalRenderSettings: RawHdrSidecarStore.OriginalRenderSettings? = null,
        includeHdrSidecar: Boolean = originalRenderSettings != null,
    ): RawHdrRenderResult? = RawDemosaicProcessor.getInstance().processForHdrSources(
        context = context,
        dngFilePath = dngPath,
        includeHdrReference = includeHdrReference,
        includeHdrSidecar = includeHdrSidecar,
        photonHdrRatio = RawPhotonHdrMetadata.read(metadata.customProperties),
        photonSourceToShortGain = RawPhotonHdrMetadata.readFinalShortGain(metadata.customProperties),
        aspectRatio = resolveRawAspectRatio(metadata),
        cropRegion = metadata.cropRegion,
        rotation = metadata.rotation,
        exposureBias = metadata.exposureBias ?: 0f,
        rawExposureCompensation = metadata.rawExposureCompensation ?: 0f,
        rawAutoExposure = metadata.rawAutoExposure == true,
        rawMeteringMode = metadata.rawMeteringModeOverride,
        capturedRawMeteringMode = metadata.capturedRawMeteringMode,
        rawHighlightsAdjustment = metadata.rawHighlightsAdjustment ?: 0f,
        rawShadowsAdjustment = metadata.rawShadowsAdjustment ?: 0f,
        rawBlackPointCorrection = metadata.rawBlackPointCorrection ?: 0f,
        rawWhitePointCorrection = metadata.rawWhitePointCorrection ?: 0f,
        applyLensShadingCorrection = originalRenderSettings?.applyLensShadingCorrection
            ?: resolveRawLensShadingCorrectionEnabled(metadata),
        mgcTuningSnr = RawMgcTuningSnr.read(metadata.customProperties),
        processLocalMgcSharpenAttenuationScale = originalRenderSettings?.mgcSharpenAttenuationScale,
        rawBlackLevelMode = metadata.rawBlackLevelMode,
        rawCustomBlackLevel = metadata.rawCustomBlackLevel,
        rawWhiteLevelMode = metadata.rawWhiteLevelMode,
        rawCustomWhiteLevel = metadata.rawCustomWhiteLevel,
        sharpeningValue = rawSharpening,
        denoiseValue = rawNoiseReduction,
        chromaDenoiseValue = rawChromaNoiseReduction,
        rawDcpId = metadata.rawDcpId,
        rawCalibrationDcpId = metadata.rawCalibrationDcpId,
        rawEmbeddedDngProfileId = metadata.rawEmbeddedDngProfileId,
        rawNoiseProfileId = originalRenderSettings?.rawNoiseProfileId ?: resolveRawNoiseProfileId(metadata),
        rawHncsProfileId = metadata.rawHncsProfileId,
        rawHncsRenderIntent = metadata.rawHncsRenderIntent,
        rawHncsFilmCurveMode = metadata.rawHncsFilmCurveMode,
        rawRenderingEngine = metadata.rawRenderingEngine,
        rawToneMappingParameters = metadata.rawToneMappingParameters,
        rawCfaCorrectionMode = metadata.rawCfaCorrectionMode,
        rawBlackBorderCrop = metadata.rawBlackBorderCrop,
        rawOutputScale = RawOutputScaling.read(metadata.customProperties),
        rawOutputUpscaleMode = metadata.rawOutputUpscaleMode,
        rawDemosaicAlgorithm = RawDemosaicAlgorithm.readCaptureProperty(metadata.customProperties),
        rawPhysicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(metadata.customProperties),
        spectralFilmStock = metadata.spectralFilmStock,
        spectralFilmPrint = metadata.spectralFilmPrint,
        spectralFilmTuning = metadata.decodeSpectralFilmTuning(),
        fotufilmDocument = FotufilmDocumentStorage.decode(metadata.fotufilmDocument, "photo metadata"),
    )

    /** RAW development of [dngPath] to the base image (before bokeh, LUTs, geometry and frame). */
    private suspend fun developDng(
        context: Context,
        dngPath: String,
        metadata: MediaMetadata,
        sharpening: Float,
        noiseReduction: Float,
        chromaNoiseReduction: Float,
        onRawMetadata: ((RawMetadata) -> Unit)? = null,
    ): Bitmap? {
        val cropRegion = metadata.cropRegion
        val embeddedHdrRatio = if (metadata.rawEmbeddedDngProfileId != null || metadata.rawAutoExposure == true) {
            RawPhotonHdrMetadata.read(metadata.customProperties)
        } else {
            null
        }
        val embeddedSourceToShortGain = if (metadata.rawAutoExposure == true) {
            RawPhotonHdrMetadata.readFinalShortGain(metadata.customProperties)
        } else {
            null
        }
        return RawDemosaicProcessor.getInstance().process(
            context,
            dngPath,
            resolveRawAspectRatio(metadata),
            cropRegion,
            metadata.rotation,
            metadata.exposureBias ?: 0f,
            rawExposureCompensation = metadata.rawExposureCompensation ?: 0f,
            rawAutoExposure = metadata.rawAutoExposure == true,
            rawMeteringMode = metadata.rawMeteringModeOverride,
            capturedRawMeteringMode = metadata.capturedRawMeteringMode,
            rawHighlightsAdjustment = metadata.rawHighlightsAdjustment ?: 0f,
            rawShadowsAdjustment = metadata.rawShadowsAdjustment ?: 0f,
            rawBlackPointCorrection = metadata.rawBlackPointCorrection ?: 0f,
            rawWhitePointCorrection = metadata.rawWhitePointCorrection ?: 0f,
            applyLensShadingCorrection = resolveRawLensShadingCorrectionEnabled(metadata),
            mgcTuningSnr = RawMgcTuningSnr.read(metadata.customProperties),
            rawBlackLevelMode = metadata.rawBlackLevelMode,
            rawCustomBlackLevel = metadata.rawCustomBlackLevel,
            rawWhiteLevelMode = metadata.rawWhiteLevelMode,
            rawCustomWhiteLevel = metadata.rawCustomWhiteLevel,
            sharpeningValue = sharpening,
            denoiseValue = noiseReduction,
            chromaDenoiseValue = chromaNoiseReduction,
            rawDcpId = metadata.rawDcpId,
        rawCalibrationDcpId = metadata.rawCalibrationDcpId,
            rawEmbeddedDngProfileId = metadata.rawEmbeddedDngProfileId,
            rawNoiseProfileId = resolveRawNoiseProfileId(metadata),
            rawHncsProfileId = metadata.rawHncsProfileId,
            rawHncsRenderIntent = metadata.rawHncsRenderIntent,
            rawHncsFilmCurveMode = metadata.rawHncsFilmCurveMode,
            rawRenderingEngine = metadata.rawRenderingEngine,
            rawToneMappingParameters = metadata.rawToneMappingParameters,
            photonHdrRatio = embeddedHdrRatio,
            photonSourceToShortGain = embeddedSourceToShortGain,
            rawCfaCorrectionMode = metadata.rawCfaCorrectionMode,
            rawBlackBorderCrop = metadata.rawBlackBorderCrop,
            rawOutputScale = RawOutputScaling.read(metadata.customProperties),
            rawOutputUpscaleMode = metadata.rawOutputUpscaleMode,
            rawDemosaicAlgorithm = RawDemosaicAlgorithm.readCaptureProperty(metadata.customProperties),
            rawPhysicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(metadata.customProperties),
            spectralFilmStock = metadata.spectralFilmStock,
            spectralFilmPrint = metadata.spectralFilmPrint,
            spectralFilmTuning = metadata.decodeSpectralFilmTuning(),
            fotufilmDocument = FotufilmDocumentStorage.decode(metadata.fotufilmDocument, "photo metadata"),
            onMetadata = onRawMetadata
        )
    }

    /**
     * The input of AI denoise for [photoId]: the base image with only color noise reduction
     * ([chromaNoiseReduction]) applied, no luma noise reduction and no sharpening. FFDNet is trained
     * on white noise and keeps large color blotches as image content, so they are removed first.
     * RAW photos are developed with the current RAW settings; other photos use the original image
     * ([loadFallback] when the photo has no original file).
     */
    suspend fun renderAiDenoiseInput(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        chromaNoiseReduction: Float,
        loadFallback: () -> Bitmap?,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val chroma = DenoiseStrength.clamp(chromaNoiseReduction)
        val dngFile = GalleryManager.getDngFile(context, photoId)
        if (dngFile.exists()) {
            return@withContext developDng(context, dngFile.absolutePath, metadata, 0f, 0f, chroma)
        }
        val original = GalleryManager.loadOriginalBitmap(context, photoId) ?: loadFallback() ?: return@withContext null
        if (chroma <= 0f) return@withContext original
        val denoised = try {
            lutImageProcessor.applyBitmapDenoise(original, 0f, chroma, metadata.iso)
        } catch (e: Throwable) {
            original.recycle()
            throw e
        }
        if (denoised !== original) original.recycle()
        denoised
    }

    /**
     * @param dngPath dng 文件路径
     * @param metadata 照片元数据（包含编辑配置和拍摄信息）
     * @param sharpening 锐化强度
     * @param noiseReduction 降噪强度
     * @param chromaNoiseReduction 减少杂色强度
     * @return 处理后的 Bitmap
     */
    suspend fun processDng(
        context: Context,
        photoId: String?,
        dngPath: String,
        metadata: MediaMetadata,
        sharpening: Float = RawSharpeningDefaults.DEFAULT_STRENGTH,
        noiseReduction: Float = 0f,
        chromaNoiseReduction: Float = 0f,
        onRawMetadata: ((RawMetadata) -> Unit)? = null
    ): Bitmap? = withContext(Dispatchers.IO) {
        var result: Bitmap?

        val finalSharpening = metadata.sharpening
            ?: if (metadata.isImported) RawSharpeningDefaults.DEFAULT_STRENGTH else sharpening
        val finalNoiseReduction = resolveNoiseReduction(metadata, noiseReduction)
        val finalChromaNoiseReduction = resolveChromaNoiseReduction(metadata, chromaNoiseReduction)

        // 1. 应用 LUT
        val colorCorrection = resolveColorCorrection(metadata)

        val bitmap = developDng(
            context, dngPath, metadata, finalSharpening, finalNoiseReduction, finalChromaNoiseReduction, onRawMetadata
        )

        result = bitmap?.let {
            var b = it

            metadata.computationalAperture?.let { aperture ->
                b = depthBokehProcessor.applyHighQualityBokeh(
                    context, photoId, b,
                    metadata.focusPointX, metadata.focusPointY, aperture,
                    BokehStyle.fromPersistedName(metadata.computationalBokehStyle),
                    depthModel = metadata.bokehDepthModel,
                )
                if (photoId != null && b !== it) GalleryManager.saveBokehPhoto(context, photoId, b, metadata)
            }

            lutImageProcessor.applyLutStack(
                b,
                colorCorrection.baselineLayer,
                colorCorrection.creativeLayer
            )
        }

        result ?: return@withContext null

        result = applyPostEditGeometry(result, metadata, "dng")
        result = applyFrame(result, metadata)

        result
    }

    /**
     * @param input 输入 Bitmap
     * @param metadata 照片元数据（包含编辑配置和拍摄信息）
     * @param sharpening 锐化强度
     * @return 处理后的 Bitmap
     *
     * 不做降噪：非 RAW 照片的降噪只来自滑块松手时生成的降噪基底（[loadPhotonDenoiseBase]），
     * 由调用方作为 [input] 传入；RAW 的降噪在 RAW 开发中完成。
     */
    suspend fun processBitmap(
        context: Context,
        photoId: String?,
        input: Bitmap,
        metadata: MediaMetadata,
        sharpening: Float = 0f,
        useComputationalAperture: Boolean = false,
        applyFrameWatermark: Boolean = true,
        applyLutStack: Boolean = true,
        onLutLuminanceGainMap: ((Bitmap?) -> Unit)? = null,
        lutLuminanceGainDownsample: Int = 1,
        persistBokeh: Boolean = true,
        forDetailTiles: Boolean = false,
    ): Bitmap = withContext(Dispatchers.IO) {
        var result = input
        fun replaceBitmap(next: Bitmap) {
            val previous = result
            result = next
            if (forDetailTiles && previous !== input && previous !== next) previous.recycle()
        }

        try {
            val colorCorrection = if (applyLutStack) resolveColorCorrection(metadata) else null
            if (useComputationalAperture) {
                metadata.computationalAperture?.let { aperture ->
                    val unblurred = result
                    replaceBitmap(depthBokehProcessor.applyHighQualityBokeh(
                        context, photoId, result,
                        metadata.focusPointX, metadata.focusPointY, aperture,
                        BokehStyle.fromPersistedName(metadata.computationalBokehStyle),
                        depthModel = metadata.bokehDepthModel,
                    ))
                    if (persistBokeh && photoId != null && result !== unblurred) {
                        GalleryManager.saveBokehPhoto(context, photoId, result, metadata)
                    }
                }
            }

            if (colorCorrection != null) {
                if (onLutLuminanceGainMap != null) {
                    val lutStackResult = lutImageProcessor.applyLutStackWithLuminanceGain(
                        result,
                        colorCorrection.baselineLayer,
                        colorCorrection.creativeLayer,
                        luminanceGainDownsample = lutLuminanceGainDownsample,
                        forDetailTiles = forDetailTiles,
                    )
                    replaceBitmap(lutStackResult.bitmap)
                    onLutLuminanceGainMap(lutStackResult.luminanceGainMap)
                } else {
                    replaceBitmap(lutImageProcessor.applyLutStack(
                        result,
                        colorCorrection.baselineLayer,
                        colorCorrection.creativeLayer,
                        forDetailTiles = forDetailTiles,
                    ))
                }
            }

            replaceBitmap(applyPostEditGeometry(result, metadata, "bitmap", recycleIntermediates = forDetailTiles))
            if (applyFrameWatermark) replaceBitmap(applyFrame(result, metadata))
            result
        } catch (error: Throwable) {
            if (forDetailTiles && result !== input) result.recycle()
            throw error
        }
    }

    internal suspend fun detailTileTextureLimit(): Int = lutImageProcessor.detailTileTextureLimit()

    internal suspend fun releaseDetailTileRenderBuffers() = lutImageProcessor.releaseDetailTileRenderBuffers()

    suspend fun applyFrameForHdrOutput(
        input: Bitmap,
        metadata: MediaMetadata,
        gainmapResult: GainmapResult?,
    ): HdrFrameOutput = withContext(Dispatchers.IO) {
        val resolvedFrame = resolveFrame(input, metadata) ?: return@withContext HdrFrameOutput(input, gainmapResult)
        val framedBitmap = frameRenderer.render(input, resolvedFrame.template, resolvedFrame.metadata)
        if (framedBitmap === input) {
            return@withContext HdrFrameOutput(input, gainmapResult)
        }

        val framedGainmapResult = frameGainmapResult(
            input = input,
            template = resolvedFrame.template,
            metadata = resolvedFrame.metadata,
            framedSdr = framedBitmap,
            gainmapResult = gainmapResult
        )
        HdrFrameOutput(framedBitmap, framedGainmapResult)
    }


    private fun applyPostEditGeometry(
        input: Bitmap,
        metadata: MediaMetadata,
        label: String = "bitmap",
        recycleIntermediates: Boolean = false,
    ): Bitmap {
        var result = input
        fun replaceBitmap(next: Bitmap) {
            val previous = result
            result = next
            if (recycleIntermediates && previous !== input && previous !== next) previous.recycle()
        }
        try {
            val rotation = PostEditGeometry.normalizeRotation(metadata.postRotationDegrees).toFloat()
            replaceBitmap(BitmapUtils.rotate(result, rotation))
            if (metadata.postMirrorHorizontal) replaceBitmap(BitmapUtils.flipHorizontal(result))
            val straighten = PostEditGeometry.normalizeStraightenDegrees(metadata.postStraightenDegrees)
            replaceBitmap(BitmapUtils.rotate(result, straighten))
            replaceBitmap(applyCrop(result, metadata, label))
            return result
        } catch (error: Throwable) {
            if (recycleIntermediates && result !== input) result.recycle()
            throw error
        }
    }

    private suspend fun resolveRawNoiseProfileId(metadata: MediaMetadata): String =
        userPreferencesRepository.userPreferences.firstOrNull()
            ?.rawNoiseProfileIdForLens(metadata.cameraId)
            ?: RawNoiseProfileManager.DEFAULT_PROFILE_ID

    private fun applyCrop(input: Bitmap, metadata: MediaMetadata, label: String = "bitmap"): Bitmap {
        val cropRegion = metadata.postCropRegion ?: return input
        if (cropRegion.width() <= 0 || cropRegion.height() <= 0) return input

        val baseWidth = metadata.width.takeIf { it > 0 } ?: input.width
        val baseHeight = metadata.height.takeIf { it > 0 } ?: input.height
        val (sourceWidth, sourceHeight) = PostEditGeometry.editedDimensions(
            baseWidth,
            baseHeight,
            metadata.postRotationDegrees,
            metadata.postStraightenDegrees
        )
        val mappedCropRegion = mapPostCropRegionToInput(cropRegion, sourceWidth, sourceHeight, input.width, input.height)
        if (mappedCropRegion.isEmpty) return input

        val safeLeft = mappedCropRegion.left
        val safeTop = mappedCropRegion.top
        val safeRight = mappedCropRegion.right
        val safeBottom = mappedCropRegion.bottom

        val safeWidth = safeRight - safeLeft
        val safeHeight = safeBottom - safeTop

        if (safeWidth <= 0 || safeHeight <= 0 || (safeWidth == input.width && safeHeight == input.height)) {
            return input
        }

        val cropped = Bitmap.createBitmap(input, safeLeft, safeTop, safeWidth, safeHeight)
        if (input != cropped && !input.isRecycled) {
            // NOTE: processBitmap assigns 'result', so we can recycle the old one if it is not the original source
            // Wait, input might be the original bitmap passed to processBitmap?
            // If it is the original, we should NOT recycle it because it may still be needed/managed outside.
        }
        return cropped
    }

    private fun mapPostCropRegionToInput(
        cropRegion: android.graphics.Rect,
        sourceWidth: Int,
        sourceHeight: Int,
        inputWidth: Int,
        inputHeight: Int
    ): android.graphics.Rect {
        val scaleX = inputWidth.toFloat() / sourceWidth.toFloat()
        val scaleY = inputHeight.toFloat() / sourceHeight.toFloat()

        return android.graphics.Rect(
            (cropRegion.left * scaleX).roundToInt().coerceIn(0, inputWidth),
            (cropRegion.top * scaleY).roundToInt().coerceIn(0, inputHeight),
            (cropRegion.right * scaleX).roundToInt().coerceIn(0, inputWidth),
            (cropRegion.bottom * scaleY).roundToInt().coerceIn(0, inputHeight)
        )
    }

    private fun resolveRawAspectRatio(metadata: MediaMetadata): AspectRatio? {
        val storedRatio = metadata.ratio ?: return null
        val metadataAspect = metadata.width.takeIf { it > 0 }?.let { width ->
            metadata.height.takeIf { it > 0 }?.let { height ->
                width.toFloat() / height.toFloat()
            }
        } ?: return storedRatio
        val metadataIsLandscape = metadata.width >= metadata.height
        val storedAspect = storedRatio.getValue(metadataIsLandscape)

        if (abs(storedAspect - metadataAspect) <= 0.01f) {
            return storedRatio
        }

        return AspectRatio.entries.minBy { ratio ->
            abs(ratio.getValue(metadataIsLandscape) - metadataAspect)
        }
    }

    internal suspend fun resolveColorCorrection(metadata: MediaMetadata) =
        colorCorrectionPipelineResolver.resolveFromMetadata(metadata)

    internal suspend fun uploadLivePreviewSource(sourceKey: String, bitmap: Bitmap): Boolean =
        lutImageProcessor.uploadLivePreviewSource(sourceKey, bitmap)

    internal suspend fun isPhotoDependentFrame(frameId: String?): Boolean {
        val id = frameId ?: return false
        return frameManager.loadTemplate(id)?.layout?.effectiveBackgroundType?.usesPhoto == true
    }

    internal suspend fun uploadLivePreviewFrameOverlay(
        overlayKey: String,
        sourceBitmap: Bitmap,
        metadata: MediaMetadata,
    ): Boolean = withContext(Dispatchers.IO) {
        if (lutImageProcessor.hasLivePreviewFrameOverlay(overlayKey)) {
            return@withContext true
        }
        val geometryBitmap = applyPostEditGeometry(
            sourceBitmap,
            metadata,
            "liveFrameOverlay",
            recycleIntermediates = true,
        )
        var coloredBitmap: Bitmap? = null
        var overlayBitmap: Bitmap? = null
        try {
            val resolvedFrame = resolveFrame(geometryBitmap, metadata) ?: return@withContext false
            val overlayInput = if (resolvedFrame.template.layout.effectiveBackgroundType.usesPhoto) {
                val colorCorrection = resolveColorCorrection(metadata)
                lutImageProcessor.applyLutStack(
                    geometryBitmap,
                    colorCorrection.baselineLayer,
                    colorCorrection.creativeLayer,
                    forDetailTiles = false,
                ).also { colored ->
                    if (colored !== geometryBitmap) coloredBitmap = colored
                }
            } else {
                geometryBitmap
            }
            val result = frameRenderer.renderOverlay(
                originalBitmap = overlayInput,
                template = resolvedFrame.template,
                metadata = resolvedFrame.metadata,
            ) ?: return@withContext false
            overlayBitmap = result.overlayBitmap
            lutImageProcessor.uploadLivePreviewFrameOverlay(
                overlayKey = overlayKey,
                overlayBitmap = result.overlayBitmap,
                photoRectNormalized = result.photoRectNormalized,
            )
        } finally {
            overlayBitmap?.takeUnless { it.isRecycled }?.recycle()
            coloredBitmap?.takeUnless { it.isRecycled }?.recycle()
            if (geometryBitmap !== sourceBitmap && !geometryBitmap.isRecycled) {
                geometryBitmap.recycle()
            }
        }
    }

    internal suspend fun clearLivePreviewFrameOverlay() =
        lutImageProcessor.clearLivePreviewFrameOverlay()

    internal suspend fun renderLivePreviewToSurface(
        surfaceTexture: SurfaceTexture,
        surfaceWidth: Int,
        surfaceHeight: Int,
        sourceKey: String,
        baselineLayer: LutRenderLayer?,
        creativeLayer: LutRenderLayer?,
        geometry: LivePreviewGeometry,
        frameOverlayKey: String? = null,
        showOrigin: Boolean = false,
    ): Boolean = lutImageProcessor.renderLivePreviewToSurface(
        surfaceTexture = surfaceTexture,
        surfaceWidth = surfaceWidth,
        surfaceHeight = surfaceHeight,
        sourceKey = sourceKey,
        baselineLayer = baselineLayer,
        creativeLayer = creativeLayer,
        geometry = geometry,
        frameOverlayKey = frameOverlayKey,
        showOrigin = showOrigin,
    )

    internal suspend fun detachLivePreviewSurface(surfaceTexture: SurfaceTexture? = null) =
        lutImageProcessor.detachLivePreviewSurface(surfaceTexture)

    internal suspend fun releaseLivePreviewResources() =
        lutImageProcessor.releaseLivePreviewResources()

    private suspend fun applyFrame(
        input: Bitmap,
        metadata: MediaMetadata,
    ): Bitmap {
        val resolvedFrame = resolveFrame(input, metadata) ?: return input
        return frameRenderer.render(input, resolvedFrame.template, resolvedFrame.metadata)
    }

    private suspend fun resolveFrame(
        input: Bitmap,
        metadata: MediaMetadata,
    ): ResolvedFrame? {
        val frameId = metadata.frameId ?: return null
        val template = frameManager.loadTemplate(frameId) ?: return null
        val customProperties = frameManager.loadCustomProperties(frameId)
        val finalMetadata = metadata.copy(
            deviceModel = metadata.deviceModel ?: Build.MODEL,
            brand = metadata.brand ?: Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
            dateTaken = metadata.dateTaken ?: System.currentTimeMillis(),
            width = if (metadata.width > 0) metadata.width else input.width,
            height = if (metadata.height > 0) metadata.height else input.height,
            customProperties = metadata.customProperties.ifEmpty { customProperties }
        )
        return ResolvedFrame(
            template = template,
            metadata = frameManager.resolveFrameLocation(template, finalMetadata),
        )
    }

    private fun frameGainmapResult(
        input: Bitmap,
        template: FrameTemplate,
        metadata: MediaMetadata,
        framedSdr: Bitmap,
        gainmapResult: GainmapResult?,
    ): GainmapResult? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || gainmapResult == null) {
            return gainmapResult
        }

        val sourceGainmap = gainmapResult.gainmap
        val sourceContents = sourceGainmap.getGainmapContents()
        val framedContents = frameRenderer.renderGainmapContents(input, sourceGainmap, template, metadata, framedSdr)
        if (framedContents === sourceContents) {
            return gainmapResult
        }

        return gainmapResult.copy(
            gainmap = copyGainmapWithContents(sourceGainmap, framedContents)
        )
    }

    internal fun copyGainmapWithContents(source: Gainmap, contents: Bitmap): Gainmap {
        val copy = Gainmap(contents)
        source.getRatioMin().also { copy.setRatioMin(it[0], it[1], it[2]) }
        source.getRatioMax().also { copy.setRatioMax(it[0], it[1], it[2]) }
        source.getGamma().also { copy.setGamma(it[0], it[1], it[2]) }
        source.getEpsilonSdr().also { copy.setEpsilonSdr(it[0], it[1], it[2]) }
        source.getEpsilonHdr().also { copy.setEpsilonHdr(it[0], it[1], it[2]) }
        copy.setMinDisplayRatioForHdrTransition(source.getMinDisplayRatioForHdrTransition())
        copy.setDisplayRatioForFullHdr(source.getDisplayRatioForFullHdr())
        return copy
    }
}
