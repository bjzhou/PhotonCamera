package com.hinnka.mycamera.raw

import com.hinnka.mycamera.utils.PLog
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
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

    data class ContextData(
        val strengthMap: MgcSpatialStrengthMap?,
        val lensShadingMap: FloatArray?,
        val lensShadingMapWidth: Int,
        val lensShadingMapHeight: Int,
        val lensShadingMapGrid: FloatArray?,
    )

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

        val target = File(photoDir, FILE_NAME)
        val temp = File(photoDir, "$FILE_NAME.tmp")
        try {
            DataOutputStream(GZIPOutputStream(BufferedOutputStream(FileOutputStream(temp)))).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                if (strengthMap != null) {
                    out.writeInt(strengthMap.width)
                    out.writeInt(strengthMap.height)
                    for (value in strengthMap.q8) {
                        out.writeShort(value.toInt() and 0xFFFF)
                    }
                } else {
                    out.writeInt(0)
                    out.writeInt(0)
                }
                if (validLsc) {
                    out.writeInt(lensShadingMapWidth)
                    out.writeInt(lensShadingMapHeight)
                    for (value in lensShadingMap) {
                        out.writeFloat(value)
                    }
                    val grid = lensShadingMapGrid?.takeIf { it.isNotEmpty() && it.all(Float::isFinite) }
                    out.writeInt(grid?.size ?: 0)
                    if (grid != null) {
                        for (value in grid) {
                            out.writeFloat(value)
                        }
                    }
                } else {
                    out.writeInt(0)
                    out.writeInt(0)
                    out.writeInt(0)
                }
            }
            if (target.exists() && !target.delete()) {
                PLog.w(TAG, "Unable to replace existing denoise context at ${target.absolutePath}")
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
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
            DataInputStream(GZIPInputStream(BufferedInputStream(FileInputStream(file)))).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
                val strengthWidth = input.readInt()
                val strengthHeight = input.readInt()
                val expectedStrengthWidth = (fullWidth + 3) / 4
                val expectedStrengthHeight = (fullHeight + 3) / 4
                val strengthMap = if (strengthWidth > 0 && strengthHeight > 0) {
                    val count = strengthWidth.toLong() * strengthHeight.toLong()
                    if (count <= 0L || count > 64L * 1024L * 1024L) return null
                    val q8 = ShortArray(count.toInt()) { input.readShort() }
                    if (strengthWidth == expectedStrengthWidth && strengthHeight == expectedStrengthHeight) {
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
                    FloatArray(count.toInt()) { input.readFloat() }.takeIf { values ->
                        values.all { it.isFinite() && it > 0f }
                    }
                } else {
                    null
                }
                val gridSize = input.readInt()
                val lscGrid = if (gridSize > 0) {
                    if (gridSize > 64) return null
                    FloatArray(gridSize) { input.readFloat() }.takeIf { it.all(Float::isFinite) }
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
