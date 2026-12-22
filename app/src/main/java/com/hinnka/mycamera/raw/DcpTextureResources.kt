package com.hinnka.mycamera.raw

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Shared GPU textures for DCP/XMP HueSatMap, LookTable, RGBTable, and per-channel RGB curves. */
internal class DcpTextureResources {
    private var hueSatTextureId = 0
    private var hueSatSource: DcpHueSatMap? = null
    private var lookTableTextureId = 0
    private var lookTableSource: DcpHueSatMap? = null
    private var rgbTableTextureId = 0
    private var rgbTableSource: DcpRgbTable? = null
    private var rgbCurveTextureId = 0
    private var rgbCurveSource: DcpRgbToneCurves? = null
    private var hncsColorMapTextureId = 0
    private var hncsColorMapKey: String? = null
    private var dummyTextureId = 0
    private var dummy2DTextureId = 0

    fun ensureHueSatTexture(table: DcpHueSatMap): Int {
        if (hueSatTextureId != 0 && hueSatSource === table) return hueSatTextureId
        hueSatTextureId = uploadHueSatTexture(hueSatTextureId, table)
        hueSatSource = table
        return hueSatTextureId
    }

    fun ensureLookTableTexture(table: DcpHueSatMap): Int {
        if (lookTableTextureId != 0 && lookTableSource === table) return lookTableTextureId
        lookTableTextureId = uploadHueSatTexture(lookTableTextureId, table)
        lookTableSource = table
        return lookTableTextureId
    }

    fun ensureRgbTableTexture(table: DcpRgbTable): Int {
        if (rgbTableTextureId != 0 && rgbTableSource === table) return rgbTableTextureId
        rgbTableTextureId = uploadRgbTableTexture(rgbTableTextureId, table)
        rgbTableSource = table
        return rgbTableTextureId
    }

    fun ensureRgbCurveTexture(curves: DcpRgbToneCurves): Int {
        if (rgbCurveTextureId != 0 && rgbCurveSource === curves) return rgbCurveTextureId
        rgbCurveTextureId = uploadRgbCurveTexture(rgbCurveTextureId, curves)
        rgbCurveSource = curves
        return rgbCurveTextureId
    }

    fun ensureHncsColorMapTexture(calibration: DcpHncsColorCalibration): Int {
        if (hncsColorMapTextureId != 0 && hncsColorMapKey == calibration.sourceKey) {
            return hncsColorMapTextureId
        }
        hncsColorMapTextureId = uploadHncsColorMapTexture(hncsColorMapTextureId, calibration.colorMap)
        hncsColorMapKey = calibration.sourceKey
        return hncsColorMapTextureId
    }

    fun ensureDummyTexture(): Int {
        if (dummyTextureId != 0) return dummyTextureId
        dummyTextureId = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        val buffer = ByteBuffer.allocateDirect(4 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(floatArrayOf(0f, 1f, 1f, 1f))
                position(0)
            }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, dummyTextureId)
        configure3DTexture(linear = false)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGBA16F,
            1,
            1,
            1,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_FLOAT,
            buffer,
        )
        RawGlesProgram.logErrors("DcpTextureResources.ensureDummyTexture")
        return dummyTextureId
    }

    fun ensureDummy2DTexture(): Int {
        if (dummy2DTextureId != 0) return dummy2DTextureId
        dummy2DTextureId = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        val buffer = ByteBuffer.allocateDirect(4 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(floatArrayOf(0f, 0f, 0f, 1f))
                position(0)
            }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, dummy2DTextureId)
        configure2DTexture()
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA16F,
            1,
            1,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_FLOAT,
            buffer,
        )
        RawGlesProgram.logErrors("DcpTextureResources.ensureDummy2DTexture")
        return dummy2DTextureId
    }

    fun release() {
        intArrayOf(
            hueSatTextureId,
            lookTableTextureId,
            rgbTableTextureId,
            rgbCurveTextureId,
            hncsColorMapTextureId,
            dummyTextureId,
            dummy2DTextureId,
        )
            .filter { it != 0 }
            .forEach { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
        reset()
    }

    fun reset() {
        hueSatTextureId = 0
        hueSatSource = null
        lookTableTextureId = 0
        lookTableSource = null
        rgbTableTextureId = 0
        rgbTableSource = null
        rgbCurveTextureId = 0
        rgbCurveSource = null
        hncsColorMapTextureId = 0
        hncsColorMapKey = null
        dummyTextureId = 0
        dummy2DTextureId = 0
    }

    private fun uploadHueSatTexture(existingTextureId: Int, table: DcpHueSatMap): Int {
        val textureId = existingTextureId.takeIf { it != 0 }
            ?: IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        val rgbaValues = FloatArray(
            table.hueDivisions * table.satDivisions * table.valueDivisions * 4,
        )
        var sourceIndex = 0
        var targetIndex = 0
        while (sourceIndex < table.values.size && targetIndex < rgbaValues.size) {
            rgbaValues[targetIndex++] = table.values[sourceIndex++]
            rgbaValues[targetIndex++] = table.values[sourceIndex++]
            rgbaValues[targetIndex++] = table.values[sourceIndex++]
            rgbaValues[targetIndex++] = 1f
        }
        val buffer = ByteBuffer.allocateDirect(rgbaValues.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(rgbaValues)
                position(0)
            }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, textureId)
        configure3DTexture(linear = false)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGBA16F,
            table.satDivisions,
            table.hueDivisions,
            table.valueDivisions,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_FLOAT,
            buffer,
        )
        RawGlesProgram.logErrors("DcpTextureResources.uploadHueSatTexture")
        return textureId
    }

    private fun uploadRgbTableTexture(existingTextureId: Int, table: DcpRgbTable): Int {
        val textureId = existingTextureId.takeIf { it != 0 }
            ?: IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        val width = table.divisions
        val height = if (table.dimensions == 3) table.divisions else 1
        val depth = if (table.dimensions == 3) table.divisions else 1
        val entryCount = width * height * depth
        val rgbaValues = FloatArray(entryCount * 4)
        var sourceIndex = 0
        var targetIndex = 0
        while (sourceIndex + 2 < table.samples.size && targetIndex + 3 < rgbaValues.size) {
            rgbaValues[targetIndex++] = table.samples[sourceIndex++]
            rgbaValues[targetIndex++] = table.samples[sourceIndex++]
            rgbaValues[targetIndex++] = table.samples[sourceIndex++]
            rgbaValues[targetIndex++] = 1f
        }
        val buffer = ByteBuffer.allocateDirect(rgbaValues.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(rgbaValues)
                position(0)
            }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, textureId)
        configure3DTexture(linear = true)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGBA16F,
            width,
            height,
            depth,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_FLOAT,
            buffer,
        )
        RawGlesProgram.logErrors("DcpTextureResources.uploadRgbTableTexture")
        return textureId
    }

    private fun uploadRgbCurveTexture(existingTextureId: Int, curves: DcpRgbToneCurves): Int {
        val textureId = existingTextureId.takeIf { it != 0 }
            ?: IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        val count = curves.sampleCount
        val rgbaValues = FloatArray(count * 4)
        for (index in 0 until count) {
            val base = index * 4
            rgbaValues[base] = curves.red[index]
            rgbaValues[base + 1] = curves.green[index]
            rgbaValues[base + 2] = curves.blue[index]
            rgbaValues[base + 3] = 1f
        }
        val buffer = ByteBuffer.allocateDirect(rgbaValues.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(rgbaValues)
                position(0)
            }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        configure2DTexture()
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA16F,
            count,
            1,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_FLOAT,
            buffer,
        )
        RawGlesProgram.logErrors("DcpTextureResources.uploadRgbCurveTexture")
        return textureId
    }

    private fun uploadHncsColorMapTexture(existingTextureId: Int, colorMap: HncsColorMap): Int {
        require(colorMap.isValid) {
            "Invalid HNCS color map: ${colorMap.width}x${colorMap.height}"
        }
        val textureId = existingTextureId.takeIf { it != 0 }
            ?: IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        val rgbaValues = FloatArray(colorMap.width * colorMap.height * 4)
        var sourceIndex = 0
        var targetIndex = 0
        while (sourceIndex < colorMap.values.size) {
            rgbaValues[targetIndex++] = colorMap.values[sourceIndex++]
            rgbaValues[targetIndex++] = colorMap.values[sourceIndex++]
            rgbaValues[targetIndex++] = 0f
            rgbaValues[targetIndex++] = 1f
        }
        val buffer = ByteBuffer.allocateDirect(rgbaValues.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(rgbaValues)
                position(0)
            }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA16F,
            colorMap.width,
            colorMap.height,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_FLOAT,
            buffer,
        )
        RawGlesProgram.logErrors("DcpTextureResources.uploadHncsColorMapTexture")
        return textureId
    }

    private fun configure3DTexture(linear: Boolean) {
        val filter = if (linear) GLES30.GL_LINEAR else GLES30.GL_NEAREST
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun configure2DTexture() {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }
}
