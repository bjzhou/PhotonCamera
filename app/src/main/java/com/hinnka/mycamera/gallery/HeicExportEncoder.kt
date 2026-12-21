package com.hinnka.mycamera.gallery

import android.graphics.Bitmap
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import androidx.heifwriter.HeifWriter
import com.hinnka.mycamera.hdr.GainmapResult
import com.hinnka.mycamera.utils.PLog
import java.io.File

object HeicExportEncoder {
    private const val TAG = "HeicExportEncoder"
    const val MIME_TYPE = "image/heic"
    const val EXTENSION = "heic"
    private const val ENCODE_TIMEOUT_MS = 10_000L
    private const val HEIF_GRID_TILE_SIZE = 512
    private const val MAX_SAFE_HEIC_QUALITY = 95

    val isSupported: Boolean
        by lazy { hasHeicEncoder() }

    private fun hasHeicEncoder(): Boolean {
        return runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codecInfo ->
                codecInfo.isEncoder && supportsConstantQuality(
                    codecInfo = codecInfo,
                    mimeType = MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC,
                )
            }
        }.getOrElse { error ->
            PLog.w(TAG, "HEIC encoder capability check failed: ${error.message}")
            false
        }
    }

    private fun supportsConstantQualityForSize(width: Int, height: Int): Boolean {
        return runCatching {
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            val heicCodec = codecs.firstOrNull { codecInfo ->
                codecInfo.isEncoder && codecInfo.supportedTypes.any { type ->
                    type.equals(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC, ignoreCase = true)
                }
            }
            if (heicCodec != null) {
                val caps = heicCodec.getCapabilitiesForType(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC)
                if (caps.videoCapabilities?.isSizeSupported(width, height) == true) {
                    return@runCatching caps.encoderCapabilities?.isBitrateModeSupported(
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ
                    ) == true
                }
            }
            // HeifEncoder falls back to 512x512 tiled video/hevc when image/vnd.android.heic does
            // not support the full dimensions; require CQ support to avoid broken tiled CBR output.
            codecs.any { codecInfo ->
                codecInfo.isEncoder && supportsConstantQuality(
                    codecInfo = codecInfo,
                    mimeType = MediaFormat.MIMETYPE_VIDEO_HEVC,
                    requiredWidth = HEIF_GRID_TILE_SIZE,
                    requiredHeight = HEIF_GRID_TILE_SIZE,
                )
            }
        }.getOrElse { error ->
            PLog.w(TAG, "HEIC encoder size capability check failed: ${error.message}")
            false
        }
    }

    private fun supportsConstantQuality(
        codecInfo: MediaCodecInfo,
        mimeType: String,
        requiredWidth: Int? = null,
        requiredHeight: Int? = null,
    ): Boolean {
        val matchedType = codecInfo.supportedTypes.firstOrNull { it.equals(mimeType, ignoreCase = true) }
            ?: return false
        val caps = codecInfo.getCapabilitiesForType(matchedType)
        if (requiredWidth != null && requiredHeight != null) {
            if (caps.videoCapabilities?.isSizeSupported(requiredWidth, requiredHeight) != true) {
                return false
            }
        }
        return caps.encoderCapabilities?.isBitrateModeSupported(
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ
        ) == true
    }

    fun write(
        bitmap: Bitmap,
        outputFile: File,
        quality: Int,
        gainmapResult: GainmapResult? = null,
        exifData: ByteArray? = null,
    ): Boolean {
        if (!isSupported || bitmap.isRecycled) return false
        if (!supportsConstantQualityForSize(bitmap.width, bitmap.height)) {
            PLog.w(TAG, "Skipping HEIC export: no CQ-capable encoder for ${bitmap.width}x${bitmap.height}")
            return false
        }

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && gainmapResult != null) {
                bitmap.gainmap = gainmapResult.gainmap
            }

            val safeQuality = quality.coerceIn(1, MAX_SAFE_HEIC_QUALITY)
            HeifWriter.Builder(
                outputFile.absolutePath,
                bitmap.width,
                bitmap.height,
                HeifWriter.INPUT_MODE_BITMAP
            )
                .setQuality(safeQuality)
                .setMaxImages(1)
                .setPrimaryIndex(0)
                .setGridEnabled(true)
                .build()
                .use { writer ->
                    writer.start()
                    if (exifData != null) {
                        writer.addExifData(0, exifData, 0, exifData.size)
                    }
                    writer.addBitmap(bitmap)
                    writer.stop(ENCODE_TIMEOUT_MS)
                }

            val success = outputFile.exists() && outputFile.length() > 0L
            PLog.d(
                TAG,
                "HEIC export encode result=$success, size=${bitmap.width}x${bitmap.height}, quality=$safeQuality, gainmap=${gainmapResult != null}, exif=${exifData != null}, bytes=${outputFile.length()}"
            )
            success
        }.getOrElse { error ->
            PLog.w(TAG, "HEIC export encode failed: ${error.message}")
            outputFile.delete()
            false
        }
    }
}
