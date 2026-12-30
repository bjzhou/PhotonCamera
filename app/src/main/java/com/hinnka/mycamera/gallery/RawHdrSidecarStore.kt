package com.hinnka.mycamera.gallery

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.util.Base64
import com.hinnka.mycamera.hdr.RawHdrSidecarEncoding
import com.hinnka.mycamera.hdr.RawHdrSidecarPixels
import com.hinnka.mycamera.raw.RawCaptureExposureCompensationMetadata
import com.hinnka.mycamera.raw.RawDemosaicAlgorithm
import com.hinnka.mycamera.raw.RawDigitalZoomResampling
import com.hinnka.mycamera.raw.RawMgcTuningSnr
import com.hinnka.mycamera.raw.RawOutputScaling
import com.hinnka.mycamera.raw.RawPhotonHdrMetadata
import com.hinnka.mycamera.utils.PLog
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

internal object RawHdrSidecarStore {
    private const val TAG = "RawHdrSidecarStore"
    private const val FILE_NAME = "raw_hdr_sidecar.bin"
    private const val ORIGINAL_SOURCE = "rawJpegSource"
    private const val ORIGINAL_LENS_SHADING = "rawJpegLensShading"
    private const val ORIGINAL_NOISE_PROFILE = "rawJpegNoiseProfile"
    private const val ORIGINAL_MGC_SHARPEN_ATTENUATION = "rawJpegMgcSharpenAttenuation"
    private const val MAGIC = 0x50485244 // PHRD
    private const val LUMINANCE_VERSION = 1
    private const val INDEPENDENT_RGB_VERSION = 2
    private const val RECOVERED_INDEPENDENT_RGB_VERSION = 3
    private const val SHOULDER_EXTENDED_RGB_VERSION = 4
    private const val RATIO_RGB_VERSION = 5
    private const val NATIVE_LINEAR_RGB_VERSION = 6
    private const val RGB_VERSION = 7
    private const val FINGERPRINT_BYTES = 32
    private const val HEADER_BYTES = 8L + 5 * 8 + 4 * 4 + FINGERPRINT_BYTES
    private const val BUFFER_BYTES = 64 * 1024
    private const val MAX_PAYLOAD_BYTES = 128L * 1024 * 1024
    private const val MAX_GZIP_OVERHEAD = 1024L * 1024

    fun originalGeneration(originalFile: File): String? = originalFile.stamp()?.generationKey()

    data class OriginalRenderSettings(
        val applyLensShadingCorrection: Boolean,
        val rawNoiseProfileId: String,
        val mgcSharpenAttenuationScale: Float?,
    )

    fun recordOriginalSource(
        originalFile: File,
        metadata: MediaMetadata,
        settings: OriginalRenderSettings,
    ): MediaMetadata {
        val generation = originalGeneration(originalFile) ?: return metadata
        val properties = metadata.customProperties.toMutableMap()
        properties[ORIGINAL_SOURCE] = originalSourceKey(generation, metadata)
        properties[ORIGINAL_LENS_SHADING] = settings.applyLensShadingCorrection.toString()
        properties[ORIGINAL_NOISE_PROFILE] = settings.rawNoiseProfileId
        properties.remove(ORIGINAL_MGC_SHARPEN_ATTENUATION)
        settings.mgcSharpenAttenuationScale?.let { properties[ORIGINAL_MGC_SHARPEN_ATTENUATION] = it.toString() }
        return metadata.copy(customProperties = properties)
    }

    fun originalRenderSettings(generation: String, metadata: MediaMetadata): OriginalRenderSettings? {
        val properties = metadata.customProperties
        val sourceKey = properties[ORIGINAL_SOURCE] ?: return null
        // RAW edits can update metadata while the JPEG still contains the earlier SDR rendering.
        if (sourceKey != originalSourceKey(generation, metadata)) return null
        return OriginalRenderSettings(
            applyLensShadingCorrection = properties[ORIGINAL_LENS_SHADING]?.toBooleanStrictOrNull() ?: return null,
            rawNoiseProfileId = properties[ORIGINAL_NOISE_PROFILE] ?: return null,
            mgcSharpenAttenuationScale = properties[ORIGINAL_MGC_SHARPEN_ATTENUATION]?.toFloatOrNull(),
        )
    }

    private fun originalSourceKey(generation: String, metadata: MediaMetadata): String =
        "$generation:${Base64.encodeToString(sourceFingerprint(metadata), Base64.NO_WRAP)}"

    fun write(
        originalFile: File,
        pixels: RawHdrSidecarPixels,
        metadata: MediaMetadata,
        expectedOriginalGeneration: String? = null,
        isCurrent: () -> Boolean = { true },
    ): Boolean {
        val original = originalFile.stamp() ?: return false
        if (expectedOriginalGeneration != null && original.generationKey() != expectedOriginalGeneration) return false
        val size = Geometry(pixels.width, pixels.height, pixels.sdrWidth, pixels.sdrHeight)
        if (size.payloadBytes(pixels.encoding) != pixels.bytes.size) return false
        val sidecar = sidecarFile(originalFile)
        var tempFile: File? = null
        return try {
            val temp = File.createTempFile("raw_hdr_sidecar_", ".tmp", sidecar.parentFile)
            tempFile = temp
            DataOutputStream(temp.outputStream().buffered(BUFFER_BYTES)).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(when (pixels.encoding) {
                    RawHdrSidecarEncoding.LUMINANCE_F16 -> LUMINANCE_VERSION
                    RawHdrSidecarEncoding.RGB_F16 -> RGB_VERSION
                })
                original.write(output)
                size.write(output)
                output.write(sourceFingerprint(metadata))
                val compressed = object : GZIPOutputStream(output, BUFFER_BYTES) {
                    init {
                        def.setLevel(Deflater.BEST_SPEED)
                    }
                }
                compressed.use { it.write(pixels.bytes) }
            }
            if (originalFile.stamp() != original || !isCurrent()) return false
            Os.rename(temp.absolutePath, sidecar.absolutePath)
            true
        } catch (error: IOException) {
            PLog.w(TAG, "Failed to write RAW HDR sidecar for ${originalFile.parentFile?.name}", error)
            false
        } catch (error: ErrnoException) {
            PLog.w(TAG, "Failed to publish RAW HDR sidecar for ${originalFile.parentFile?.name}", error)
            false
        } finally {
            tempFile?.delete()
            if (originalFile.stamp() == original) sidecar.parentFile?.setLastModified(original.modifiedMillis())
        }
    }

    fun read(originalFile: File, metadata: MediaMetadata, requireCurrentRgb: Boolean = false): RawHdrSidecarPixels? =
        withMatchingSidecar(originalFile, metadata, logReadFailure = true) { header, input ->
            if (requireCurrentRgb && header.version != RGB_VERSION) return@withMatchingSidecar null
            val bytes = ByteArray(header.payloadBytes)
            GZIPInputStream(input, BUFFER_BYTES).use { compressed ->
                DataInputStream(compressed).readFully(bytes)
                if (compressed.read() != -1) return@withMatchingSidecar null
            }
            RawHdrSidecarPixels(
                width = header.geometry.width,
                height = header.geometry.height,
                sdrWidth = header.geometry.sdrWidth,
                sdrHeight = header.geometry.sdrHeight,
                bytes = bytes,
                encoding = header.encoding,
                requiresExposureMatch = header.version == INDEPENDENT_RGB_VERSION ||
                    header.version == RECOVERED_INDEPENDENT_RGB_VERSION,
            )
        }

    fun hasMatchingSidecar(originalFile: File, metadata: MediaMetadata, requireCurrentRgb: Boolean = false): Boolean =
        withMatchingSidecar(originalFile, metadata) { header, _ ->
            !requireCurrentRgb || header.version == RGB_VERSION
        } == true

    private inline fun <T> withMatchingSidecar(
        originalFile: File,
        metadata: MediaMetadata,
        logReadFailure: Boolean = false,
        read: (Header, DataInputStream) -> T?,
    ): T? {
        val sidecar = sidecarFile(originalFile)
        if (!sidecar.isFile) return null
        val original = originalFile.stamp() ?: return null
        return try {
            FileInputStream(sidecar).use { file ->
                val sidecarStamp = Os.fstat(file.fd).toFileStamp() ?: return null
                DataInputStream(file.buffered(BUFFER_BYTES)).use { input ->
                    val header = readHeader(input, original, metadata, sidecarStamp.size) ?: return null
                    val result = read(header, input) ?: return null
                    result.takeIf { originalFile.stamp() == original }
                }
            }
        } catch (_: FileNotFoundException) {
            null
        } catch (error: IOException) {
            if (logReadFailure) {
                PLog.w(TAG, "Failed to read RAW HDR sidecar for ${originalFile.parentFile?.name}", error)
            }
            null
        } catch (_: ErrnoException) {
            null
        }
    }

    private fun readHeader(
        input: DataInputStream,
        original: FileStamp,
        metadata: MediaMetadata,
        fileSize: Long,
    ): Header? {
        val compressedSize = fileSize - HEADER_BYTES
        if (compressedSize < 18 || input.readInt() != MAGIC) return null
        val version = input.readInt()
        val encoding = when (version) {
            LUMINANCE_VERSION -> RawHdrSidecarEncoding.LUMINANCE_F16
            INDEPENDENT_RGB_VERSION, RECOVERED_INDEPENDENT_RGB_VERSION, SHOULDER_EXTENDED_RGB_VERSION,
            RATIO_RGB_VERSION, NATIVE_LINEAR_RGB_VERSION, RGB_VERSION -> RawHdrSidecarEncoding.RGB_F16
            else -> return null
        }
        val storedOriginal = FileStamp(input.readLong(), input.readLong(), input.readLong(), input.readLong(), input.readLong())
        if (storedOriginal != original) return null
        val geometry = Geometry(input.readInt(), input.readInt(), input.readInt(), input.readInt())
        val payloadBytes = geometry.payloadBytes(encoding) ?: return null
        if (compressedSize > payloadBytes + MAX_GZIP_OVERHEAD) return null
        val fingerprint = ByteArray(FINGERPRINT_BYTES)
        input.readFully(fingerprint)
        if (!fingerprint.contentEquals(sourceFingerprint(metadata))) return null
        return Header(geometry, payloadBytes, encoding, version)
    }

    private fun sidecarFile(originalFile: File): File = File(originalFile.parentFile, FILE_NAME)

    private fun File.stamp(): FileStamp? = try {
        Os.stat(absolutePath).toFileStamp()
    } catch (_: ErrnoException) {
        null
    }

    private fun StructStat.toFileStamp(): FileStamp? {
        if (!OsConstants.S_ISREG(st_mode) || st_size <= 0) return null
        return FileStamp(st_dev, st_ino, st_size, st_mtim.tv_sec, st_mtim.tv_nsec)
    }

    private data class FileStamp(
        val device: Long,
        val inode: Long,
        val size: Long,
        val modifiedSeconds: Long,
        val modifiedNanoseconds: Long,
    ) {
        fun write(output: DataOutputStream) {
            output.writeLong(device)
            output.writeLong(inode)
            output.writeLong(size)
            output.writeLong(modifiedSeconds)
            output.writeLong(modifiedNanoseconds)
        }

        fun generationKey(): String = "$device:$inode:$size:$modifiedSeconds:$modifiedNanoseconds"

        fun modifiedMillis(): Long = modifiedSeconds * 1000 + modifiedNanoseconds / 1_000_000
    }

    private data class Geometry(val width: Int, val height: Int, val sdrWidth: Int, val sdrHeight: Int) {
        fun payloadBytes(encoding: RawHdrSidecarEncoding): Int? {
            if (sdrWidth <= 0 || sdrHeight <= 0 ||
                width != ceilHalf(sdrWidth) || height != ceilHalf(sdrHeight)
            ) return null
            if (width.toLong() * height > MAX_PAYLOAD_BYTES / 2) return null
            return (encoding.packedWidth(width).toLong() * height * 4)
                .takeIf { it in 1..MAX_PAYLOAD_BYTES }
                ?.toInt()
        }

        fun write(output: DataOutputStream) {
            output.writeInt(width)
            output.writeInt(height)
            output.writeInt(sdrWidth)
            output.writeInt(sdrHeight)
        }

        private fun ceilHalf(value: Int): Int = value / 2 + value % 2
    }

    private data class Header(
        val geometry: Geometry,
        val payloadBytes: Int,
        val encoding: RawHdrSidecarEncoding,
        val version: Int,
    )

    private fun sourceFingerprint(metadata: MediaMetadata): ByteArray = with(metadata) {
        val physicalOutputSize = RawDigitalZoomResampling.readPhysicalSize(customProperties)
        val mgcTuning = RawMgcTuningSnr.read(customProperties)
        val fields = listOf(
            width, height, ratio?.name, rotation, isMirrored, colorSpace.name, cameraId,
            cropRegion?.left, cropRegion?.top, cropRegion?.right, cropRegion?.bottom,
            rawBlackBorderCrop.leftPx, rawBlackBorderCrop.topPx, rawBlackBorderCrop.rightPx, rawBlackBorderCrop.bottomPx,
            rawOutputUpscaleMode.name, RawOutputScaling.read(customProperties),
            RawDemosaicAlgorithm.readCaptureProperty(customProperties).name,
            physicalOutputSize?.width, physicalOutputSize?.height,
            exposureBias, rawExposureCompensation, rawAutoExposure, rawMeteringModeOverride?.name, capturedRawMeteringMode?.name, rawHighlightsAdjustment,
            rawShadowsAdjustment, rawBlackPointCorrection, rawWhitePointCorrection,
            RawCaptureExposureCompensationMetadata.read(customProperties),
            rawBlackLevelMode, rawCustomBlackLevel, rawWhiteLevelMode, rawCustomWhiteLevel,
            rawLensShadingCorrectionEnabled, rawCfaCorrectionMode,
            sharpening, noiseReduction, chromaNoiseReduction, captureNoiseReductionLevel,
            rawDenoiseValue, rawChromaDenoiseValue, mgcTuning?.sharpen, mgcTuning?.denoise,
            rawRenderingEngine.name, rawToneMappingParameters.normalized(),
            rawDcpId, rawEmbeddedDngProfileId, rawHncsProfileId,
            rawHncsRenderIntent.name, rawHncsFilmCurveMode.name,
            RawPhotonHdrMetadata.read(customProperties), RawPhotonHdrMetadata.readFinalShortGain(customProperties),
            spectralFilmStock, spectralFilmPrint, spectralFilmParameters, fotufilmDocument,
        ) + listOfNotNull(
            mgcTuning?.photonSensorSizeGroup?.name,
            mgcTuning?.imagingTuningJson,
            mgcTuning?.sharpenAttenuationScale,
            mgcTuning?.sharpenUsesFinishSnr?.takeIf { it },
        )
        val values = buildString {
            for (field in fields) {
                val text = field?.toString()
                append(text?.length ?: -1)
                append(':')
                append(text.orEmpty())
            }
        }
        MessageDigest.getInstance("SHA-256").digest(values.toByteArray(Charsets.UTF_8))
    }
}
