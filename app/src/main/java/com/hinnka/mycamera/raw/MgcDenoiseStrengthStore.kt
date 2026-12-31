package com.hinnka.mycamera.raw

import com.hinnka.mycamera.utils.PLog
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Persists per-capture multi-frame Sabre denoise context alongside an un-denoised LinearRaw DNG
 * so both capture-time development and later Gallery editing use the exact same spatial coverage
 * strength map and lens-shading noise scaling without baking denoise into the DNG.
 */
internal object MgcDenoiseStrengthStore {
    private const val TAG = "MgcDenoiseStrengthStore"
    private const val FILE_NAME = "mgc_denoise_context.bin"
    private const val MAGIC = 0x4D474344 // "MGCD"
    private const val VERSION = 1
    private const val IO_BUFFER_BYTES = 64 * 1024

    data class ContextData(
        val strengthMap: MgcSpatialStrengthMap?,
        val lensShadingMap: FloatArray?,
        val lensShadingMapWidth: Int,
        val lensShadingMapHeight: Int,
        val lensShadingMapGrid: FloatArray?,
    )

    fun delete(photoDir: File) {
        File(photoDir, FILE_NAME).delete()
    }

    fun write(
        photoDir: File,
        strengthMap: MgcSpatialStrengthMap?,
        lensShadingMap: FloatArray?,
        lensShadingMapWidth: Int,
        lensShadingMapHeight: Int,
        lensShadingMapGrid: FloatArray?,
    ) {
        val validLsc = lensShadingMap != null &&
            lensShadingMapWidth > 0 &&
            lensShadingMapHeight > 0 &&
            lensShadingMap.size.toLong() == lensShadingMapWidth.toLong() * lensShadingMapHeight * 4L &&
            lensShadingMap.all { it.isFinite() && it > 0f }
        if (strengthMap == null && !validLsc) return

        val startNs = System.nanoTime()
        val grid = if (validLsc) {
            lensShadingMapGrid?.takeIf { it.isNotEmpty() && it.all(Float::isFinite) }
        } else {
            null
        }
        val strengthCount = strengthMap?.q8?.size ?: 0
        val lscCount = if (validLsc) lensShadingMap.size else 0
        val gridCount = grid?.size ?: 0
        val payloadBytes = Int.SIZE_BYTES * 7 +
            strengthCount * Short.SIZE_BYTES +
            lscCount * Float.SIZE_BYTES +
            gridCount * Float.SIZE_BYTES

        val payload = ByteArray(payloadBytes)
        val buffer = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        buffer.putInt(MAGIC)
        buffer.putInt(VERSION)
        if (strengthMap != null) {
            buffer.putInt(strengthMap.width)
            buffer.putInt(strengthMap.height)
            buffer.asShortBuffer().put(strengthMap.q8)
            buffer.position(buffer.position() + strengthCount * Short.SIZE_BYTES)
        } else {
            buffer.putInt(0)
            buffer.putInt(0)
        }
        if (validLsc) {
            buffer.putInt(lensShadingMapWidth)
            buffer.putInt(lensShadingMapHeight)
            buffer.asFloatBuffer().put(lensShadingMap)
            buffer.position(buffer.position() + lscCount * Float.SIZE_BYTES)
            buffer.putInt(gridCount)
            if (grid != null) {
                buffer.asFloatBuffer().put(grid)
                buffer.position(buffer.position() + gridCount * Float.SIZE_BYTES)
            }
        } else {
            buffer.putInt(0)
            buffer.putInt(0)
            buffer.putInt(0)
        }

        val target = File(photoDir, FILE_NAME)
        val temp = File(photoDir, "$FILE_NAME.tmp")
        try {
            val fileOut = BufferedOutputStream(FileOutputStream(temp), IO_BUFFER_BYTES)
            object : GZIPOutputStream(fileOut, IO_BUFFER_BYTES) {
                init {
                    def.setLevel(Deflater.BEST_SPEED)
                }
            }.use { gzip ->
                gzip.write(payload)
            }
            if (target.exists() && !target.delete()) {
                PLog.w(TAG, "Unable to replace existing denoise context at ${target.absolutePath}")
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            PLog.d(
                TAG,
                "Persisted multi-frame denoise context rawBytes=$payloadBytes " +
                    "compressedBytes=${target.length()} tookMs=${(System.nanoTime() - startNs) / 1_000_000L}",
            )
        } catch (error: Exception) {
            temp.delete()
            PLog.w(TAG, "Failed to persist multi-frame denoise context", error)
        }
    }

    fun read(photoDir: File?, fullWidth: Int, fullHeight: Int): ContextData? {
        if (photoDir == null || fullWidth <= 0 || fullHeight <= 0) return null
        val file = File(photoDir, FILE_NAME)
        if (!file.exists() || !file.canRead()) return null
        return try {
            val gzipIn = GZIPInputStream(
                BufferedInputStream(FileInputStream(file), IO_BUFFER_BYTES),
                IO_BUFFER_BYTES,
            )
            DataInputStream(BufferedInputStream(gzipIn, IO_BUFFER_BYTES)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
                val strengthWidth = input.readInt()
                val strengthHeight = input.readInt()
                val expectedStrengthWidth = (fullWidth + 3) / 4
                val expectedStrengthHeight = (fullHeight + 3) / 4
                val strengthMap = if (strengthWidth > 0 && strengthHeight > 0) {
                    val count = strengthWidth.toLong() * strengthHeight.toLong()
                    if (count <= 0L || count > 64L * 1024L * 1024L) return null
                    val rawBytes = ByteArray(count.toInt() * Short.SIZE_BYTES)
                    input.readFully(rawBytes)
                    if (strengthWidth == expectedStrengthWidth && strengthHeight == expectedStrengthHeight) {
                        val q8 = ShortArray(count.toInt())
                        ByteBuffer.wrap(rawBytes).order(ByteOrder.BIG_ENDIAN).asShortBuffer().get(q8)
                        MgcSpatialStrengthMap(strengthWidth, strengthHeight, q8)
                    } else {
                        null
                    }
                } else {
                    null
                }
                val lscWidth = input.readInt()
                val lscHeight = input.readInt()
                val lscMap = if (lscWidth > 0 && lscHeight > 0) {
                    val count = lscWidth.toLong() * lscHeight.toLong() * 4L
                    if (count <= 0L || count > 1024L * 1024L) return null
                    val rawBytes = ByteArray(count.toInt() * Float.SIZE_BYTES)
                    input.readFully(rawBytes)
                    val values = FloatArray(count.toInt())
                    ByteBuffer.wrap(rawBytes).order(ByteOrder.BIG_ENDIAN).asFloatBuffer().get(values)
                    values.takeIf { arr -> arr.all { it.isFinite() && it > 0f } }
                } else {
                    null
                }
                val gridSize = input.readInt()
                val lscGrid = if (gridSize > 0) {
                    if (gridSize > 64) return null
                    val rawBytes = ByteArray(gridSize * Float.SIZE_BYTES)
                    input.readFully(rawBytes)
                    val values = FloatArray(gridSize)
                    ByteBuffer.wrap(rawBytes).order(ByteOrder.BIG_ENDIAN).asFloatBuffer().get(values)
                    values.takeIf { it.all(Float::isFinite) }
                } else {
                    null
                }
                if (strengthMap == null && lscMap == null) null else ContextData(
                    strengthMap = strengthMap,
                    lensShadingMap = lscMap,
                    lensShadingMapWidth = if (lscMap != null) lscWidth else 0,
                    lensShadingMapHeight = if (lscMap != null) lscHeight else 0,
                    lensShadingMapGrid = if (lscMap != null) lscGrid else null,
                )
            }
        } catch (error: Exception) {
            PLog.w(TAG, "Failed to read multi-frame denoise context from ${file.absolutePath}", error)
            null
        }
    }
}
