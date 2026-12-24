package com.hinnka.mycamera.lut

import android.hardware.DataSpace
import android.media.Image
import android.opengl.GLES30
import android.opengl.GLES31
import android.opengl.Matrix
import android.os.Build
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Converts one YUV_420_888 preview image into an RGBA8 texture with the image's own YCbCr matrix
 * and range, in the MGC output layout (buffer row 0 at the top framebuffer row).
 *
 * Uploads the Y, Cb and Cr planes exposed by the CPU-readable camera ImageReader. The planes
 * provide the channel order and strides used for conversion in both the viewfinder and YUV video.
 */
internal class PreviewYuvRenderer(private val tag: String, private val timing: VideoRenderTiming? = null) {
    private var planeProgram: Program? = null
    private var hasReportedPlaneLayout = false
    private var lastReportedStreamId = 0
    private var lastReportedImageWidth = 0
    private var lastReportedImageHeight = 0
    private var lastReportedOutputWidth = 0
    private var lastReportedOutputHeight = 0
    private var lastReportedYRowStride = 0
    private var lastReportedYPixelStride = 0
    private var lastReportedYLimit = 0
    private var lastReportedCbRowStride = 0
    private var lastReportedCbPixelStride = 0
    private var lastReportedCbLimit = 0
    private var lastReportedCrRowStride = 0
    private var lastReportedCrPixelStride = 0
    private var lastReportedCrLimit = 0
    private var lastReportedDataSpace = 0
    private var lastReportedCropLeft = 0
    private var lastReportedCropTop = 0
    private var lastReportedCropRight = 0
    private var lastReportedCropBottom = 0

    private val planeTextureIds = IntArray(3)
    private val planeWidths = IntArray(3)
    private var planeHeight = 0
    private var outputTextureId = 0
    private var outputFramebufferId = 0
    private var outputWidth = 0
    private var outputHeight = 0
    private var quadBufferId = 0

    private val conversion = FloatArray(9)
    private val offset = FloatArray(3)

    /** Borrows [image] until its planes have been uploaded. The caller retains ownership. */
    fun render(
        image: Image,
        width: Int = image.width,
        height: Int = image.height,
        streamId: Int = 0,
    ): Int {
        try {
            if (image.width <= 0 || image.height <= 0) return 0
            require(width > 0 && height > 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
            if (!ensureTarget(width, height)) return 0
            val dataSpace = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) image.dataSpace else 0
            resolveConversion(dataSpace)
            return if (drawPlanes(image, dataSpace, streamId)) outputTextureId else 0
        } catch (error: IllegalStateException) {
            // The reader may be torn down while a frame is still queued for the GL thread.
            PLog.w(tag, "Preview YUV frame revoked: ${error.message}")
            return 0
        }
    }

    private fun drawPlanes(image: Image, dataSpace: Int, streamId: Int): Boolean {
        val planes = image.planes
        if (planes.size < 3) return false
        val width = image.width
        val height = image.height
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val cbStep = planes[1].pixelStride
        val crStep = planes[2].pixelStride
        val widths = intArrayOf(
            width,
            (chromaWidth - 1) * cbStep + 1,
            (chromaWidth - 1) * crStep + 1,
        )
        if (!ensurePlaneTextures(widths, height, chromaHeight)) return false
        for (index in 0..2) {
            val uploadHeight = if (index == 0) height else chromaHeight
            if (!uploadPlane(index, planes[index], planeTextureIds[index], widths[index], uploadHeight)) {
                return false
            }
        }
        val program = planeProgram ?: buildProgram()?.also { planeProgram = it } ?: return false
        timing.gpu("yuv.draw") {
            beginDraw(program)
            for (index in 0..2) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + index)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, planeTextureIds[index])
                GLES30.glUniform1i(program.samplers[index], index)
            }
            GLES30.glUniform2i(program.imageSizeLocation, width, height)
            GLES30.glUniform2i(program.chromaStepLocation, cbStep, crStep)
            drawQuad(program)
        }
        for (index in 2 downTo 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + index)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        endDraw()
        reportPlaneLayoutIfChanged(image, planes, dataSpace, streamId)
        return true
    }

    private fun reportPlaneLayoutIfChanged(
        image: Image,
        planes: Array<Image.Plane>,
        dataSpace: Int,
        streamId: Int,
    ) {
        val yPlane = planes[0]
        val cbPlane = planes[1]
        val crPlane = planes[2]
        val imageWidth = image.width
        val imageHeight = image.height
        val yRow = yPlane.rowStride
        val yPx = yPlane.pixelStride
        val yLim = yPlane.buffer.limit()
        val cbRow = cbPlane.rowStride
        val cbPx = cbPlane.pixelStride
        val cbLim = cbPlane.buffer.limit()
        val crRow = crPlane.rowStride
        val crPx = crPlane.pixelStride
        val crLim = crPlane.buffer.limit()
        val crop = image.cropRect
        if (hasReportedPlaneLayout &&
            lastReportedStreamId == streamId &&
            lastReportedImageWidth == imageWidth &&
            lastReportedImageHeight == imageHeight &&
            lastReportedOutputWidth == outputWidth &&
            lastReportedOutputHeight == outputHeight &&
            lastReportedYRowStride == yRow &&
            lastReportedYPixelStride == yPx &&
            lastReportedYLimit == yLim &&
            lastReportedCbRowStride == cbRow &&
            lastReportedCbPixelStride == cbPx &&
            lastReportedCbLimit == cbLim &&
            lastReportedCrRowStride == crRow &&
            lastReportedCrPixelStride == crPx &&
            lastReportedCrLimit == crLim &&
            lastReportedDataSpace == dataSpace &&
            lastReportedCropLeft == crop.left &&
            lastReportedCropTop == crop.top &&
            lastReportedCropRight == crop.right &&
            lastReportedCropBottom == crop.bottom
        ) {
            return
        }
        hasReportedPlaneLayout = true
        lastReportedStreamId = streamId
        lastReportedImageWidth = imageWidth
        lastReportedImageHeight = imageHeight
        lastReportedOutputWidth = outputWidth
        lastReportedOutputHeight = outputHeight
        lastReportedYRowStride = yRow
        lastReportedYPixelStride = yPx
        lastReportedYLimit = yLim
        lastReportedCbRowStride = cbRow
        lastReportedCbPixelStride = cbPx
        lastReportedCbLimit = cbLim
        lastReportedCrRowStride = crRow
        lastReportedCrPixelStride = crPx
        lastReportedCrLimit = crLim
        lastReportedDataSpace = dataSpace
        lastReportedCropLeft = crop.left
        lastReportedCropTop = crop.top
        lastReportedCropRight = crop.right
        lastReportedCropBottom = crop.bottom

        val hwInfo = image.hardwareBuffer?.use { buffer ->
            "hw=${buffer.width}x${buffer.height} fmt=0x${buffer.format.toString(16)} usage=0x${buffer.usage.toString(16)}"
        } ?: "hw=null"
        PLog.i(
            tag,
            "Preview YUV conversion path: PLANES image=${imageWidth}x$imageHeight out=${outputWidth}x$outputHeight " +
                "yRow=$yRow yPx=$yPx yLim=$yLim " +
                "cbRow=$cbRow cbPx=$cbPx cbLim=$cbLim " +
                "crRow=$crRow crPx=$crPx crLim=$crLim " +
                "crop=${crop.left},${crop.top}-${crop.right},${crop.bottom} " +
                "dataSpace=0x${dataSpace.toString(16)} $hwInfo"
        )
    }

    private fun beginDraw(program: Program) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outputFramebufferId)
        GLES30.glViewport(0, 0, outputWidth, outputHeight)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(program.id)
        GLES30.glUniformMatrix3fv(program.conversionLocation, 1, false, conversion, 0)
        GLES30.glUniform3fv(program.offsetLocation, 1, offset, 0)
    }

    private fun endDraw() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES31.glMemoryBarrier(GLES31.GL_FRAMEBUFFER_BARRIER_BIT or GLES31.GL_TEXTURE_FETCH_BARRIER_BIT)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun drawQuad(program: Program) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadBufferId)
        GLES30.glEnableVertexAttribArray(program.positionLocation)
        GLES30.glVertexAttribPointer(program.positionLocation, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(program.texCoordLocation)
        GLES30.glVertexAttribPointer(program.texCoordLocation, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(program.positionLocation)
        GLES30.glDisableVertexAttribArray(program.texCoordLocation)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /**
     * Fills [conversion] and [offset] so that rgb = conversion * (yuv - offset) for normalized
     * 8-bit samples. Camera2 YUV_420_888 is JFIF (BT.601 full range) when the dataspace is absent.
     */
    private fun resolveConversion(dataSpace: Int) {
        var kr = 0.299f
        var kb = 0.114f
        var limited = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && dataSpace != 0) {
            when (DataSpace.getStandard(dataSpace)) {
                DataSpace.STANDARD_BT709 -> { kr = 0.2126f; kb = 0.0722f }
                DataSpace.STANDARD_BT2020,
                DataSpace.STANDARD_BT2020_CONSTANT_LUMINANCE -> { kr = 0.2627f; kb = 0.0593f }
            }
            limited = DataSpace.getRange(dataSpace) == DataSpace.RANGE_LIMITED
        }
        val kg = 1f - kr - kb
        val yScale = if (limited) 255f / 219f else 1f
        val cScale = if (limited) 255f / 224f else 1f
        val crToR = 2f * (1f - kr) * cScale
        val cbToB = 2f * (1f - kb) * cScale
        val cbToG = -kb * 2f * (1f - kb) / kg * cScale
        val crToG = -kr * 2f * (1f - kr) / kg * cScale
        // Column-major: columns are the Y, Cb and Cr contributions.
        conversion[0] = yScale; conversion[1] = yScale; conversion[2] = yScale
        conversion[3] = 0f; conversion[4] = cbToG; conversion[5] = cbToB
        conversion[6] = crToR; conversion[7] = crToG; conversion[8] = 0f
        offset[0] = if (limited) 16f / 255f else 0f
        offset[1] = 128f / 255f
        offset[2] = 128f / 255f
    }

    private fun ensureTarget(width: Int, height: Int): Boolean {
        if (outputTextureId != 0 && outputWidth == width && outputHeight == height) return true
        releaseTarget()
        if (quadBufferId == 0) {
            val quad = ByteBuffer.allocateDirect(QUAD.size * 4).order(ByteOrder.nativeOrder())
                .asFloatBuffer().put(QUAD).also { it.position(0) }
            val ids = IntArray(1)
            GLES30.glGenBuffers(1, ids, 0)
            quadBufferId = ids[0]
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadBufferId)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, QUAD.size * 4, quad, GLES30.GL_STATIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        }
        outputTextureId = createTexture(width, height, GLES30.GL_RGBA8, GLES30.GL_RGBA)
        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        outputFramebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outputFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            outputTextureId,
            0,
        )
        val complete = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (!complete) {
            PLog.e(tag, "Cannot allocate preview YUV output ${width}x$height")
            releaseTarget()
            return false
        }
        outputWidth = width
        outputHeight = height
        return true
    }

    private fun ensurePlaneTextures(widths: IntArray, height: Int, chromaHeight: Int): Boolean {
        if (planeTextureIds[0] != 0 && widths.contentEquals(planeWidths) && planeHeight == height) return true
        releasePlaneTextures()
        for (index in 0..2) {
            val textureHeight = if (index == 0) height else chromaHeight
            planeTextureIds[index] = createTexture(widths[index], textureHeight, GLES30.GL_R8, GLES30.GL_RED)
            planeWidths[index] = widths[index]
        }
        planeHeight = height
        return planeTextureIds.all { it != 0 }
    }

    private fun uploadPlane(planeIndex: Int, plane: Image.Plane, textureId: Int, width: Int, height: Int): Boolean {
        val buffer = plane.buffer.duplicate().apply { position(0) }
        val required = (height - 1).toLong() * plane.rowStride + width
        if (plane.rowStride < width || required > buffer.limit()) {
            PLog.w(
                tag,
                "Invalid preview YUV plane[$planeIndex] size=${width}x$height row=${plane.rowStride} " +
                    "pixel=${plane.pixelStride} limit=${buffer.limit()} required=$required"
            )
            return false
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, plane.rowStride)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, width, height, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buffer)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return true
    }

    private fun createTexture(width: Int, height: Int, internalFormat: Int, format: Int): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internalFormat, width, height, 0, format, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    private fun buildProgram(): Program? {
        val vertexShader = GlUtils.compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fragmentShader = GlUtils.compileShader(GLES30.GL_FRAGMENT_SHADER, PLANE_FRAGMENT_SHADER)
        if (vertexShader == 0 || fragmentShader == 0) {
            if (vertexShader != 0) GLES30.glDeleteShader(vertexShader)
            if (fragmentShader != 0) GLES30.glDeleteShader(fragmentShader)
            return null
        }
        val id = GlUtils.linkProgram(vertexShader, fragmentShader)
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)
        if (id == 0) return null
        return Program(
            id = id,
            positionLocation = GLES30.glGetAttribLocation(id, "aPosition"),
            texCoordLocation = GLES30.glGetAttribLocation(id, "aTexCoord"),
            samplers = intArrayOf(
                GLES30.glGetUniformLocation(id, "uInput"),
                GLES30.glGetUniformLocation(id, "uCb"),
                GLES30.glGetUniformLocation(id, "uCr"),
            ),
            conversionLocation = GLES30.glGetUniformLocation(id, "uYuvToRgb"),
            offsetLocation = GLES30.glGetUniformLocation(id, "uYuvOffset"),
            imageSizeLocation = GLES30.glGetUniformLocation(id, "uImageSize"),
            chromaStepLocation = GLES30.glGetUniformLocation(id, "uChromaStep"),
        )
    }

    private fun releaseTarget() {
        if (outputTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(outputTextureId), 0)
        if (outputFramebufferId != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(outputFramebufferId), 0)
        outputTextureId = 0
        outputFramebufferId = 0
        outputWidth = 0
        outputHeight = 0
    }

    private fun releasePlaneTextures() {
        val ids = planeTextureIds.filter { it != 0 }.toIntArray()
        if (ids.isNotEmpty()) GLES30.glDeleteTextures(ids.size, ids, 0)
        planeTextureIds.fill(0)
        planeWidths.fill(0)
        planeHeight = 0
    }

    /** Must run on the GL thread with the owning context current. */
    fun release() {
        releaseTarget()
        releasePlaneTextures()
        if (quadBufferId != 0) GLES30.glDeleteBuffers(1, intArrayOf(quadBufferId), 0)
        planeProgram?.let { GLES30.glDeleteProgram(it.id) }
        resetAfterContextLoss()
    }

    /** Forgets GL names without deleting them; the context that owned them is gone. */
    fun resetAfterContextLoss() {
        planeProgram = null
        hasReportedPlaneLayout = false
        lastReportedStreamId = 0
        lastReportedImageWidth = 0
        lastReportedImageHeight = 0
        lastReportedOutputWidth = 0
        lastReportedOutputHeight = 0
        lastReportedYRowStride = 0
        lastReportedYPixelStride = 0
        lastReportedYLimit = 0
        lastReportedCbRowStride = 0
        lastReportedCbPixelStride = 0
        lastReportedCbLimit = 0
        lastReportedCrRowStride = 0
        lastReportedCrPixelStride = 0
        lastReportedCrLimit = 0
        lastReportedDataSpace = 0
        lastReportedCropLeft = 0
        lastReportedCropTop = 0
        lastReportedCropRight = 0
        lastReportedCropBottom = 0
        planeTextureIds.fill(0)
        planeWidths.fill(0)
        planeHeight = 0
        outputTextureId = 0
        outputFramebufferId = 0
        outputWidth = 0
        outputHeight = 0
        quadBufferId = 0
    }

    private class Program(
        val id: Int,
        val positionLocation: Int,
        val texCoordLocation: Int,
        val samplers: IntArray,
        val conversionLocation: Int,
        val offsetLocation: Int,
        val imageSizeLocation: Int,
        val chromaStepLocation: Int,
    )

    private companion object {
        // Triangle strip: clip position, then source texture coordinate. Buffer row 0 lands on
        // the top framebuffer row, matching the MGC output that the presentation matrix targets.
        val QUAD = floatArrayOf(
            -1f, -1f, 0f, 1f,
            1f, -1f, 1f, 1f,
            -1f, 1f, 0f, 0f,
            1f, 1f, 1f, 0f,
        )

        val VERTEX_SHADER = """
            #version 300 es
            in vec4 aPosition;
            in vec2 aTexCoord;
            out vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """.trimIndent()

        val PLANE_FRAGMENT_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;
            uniform highp sampler2D uInput;
            uniform highp sampler2D uCb;
            uniform highp sampler2D uCr;
            uniform ivec2 uImageSize;
            uniform ivec2 uChromaStep;
            uniform mat3 uYuvToRgb;
            uniform vec3 uYuvOffset;
            in vec2 vTexCoord;
            out vec4 fragColor;
            void main() {
                ivec2 p = clamp(ivec2(vTexCoord * vec2(uImageSize)), ivec2(0), uImageSize - 1);
                ivec2 c = p / 2;
                vec3 yuv = vec3(
                    texelFetch(uInput, p, 0).r,
                    texelFetch(uCb, ivec2(c.x * uChromaStep.x, c.y), 0).r,
                    texelFetch(uCr, ivec2(c.x * uChromaStep.y, c.y), 0).r
                );
                fragColor = vec4(clamp(uYuvToRgb * (yuv - uYuvOffset), 0.0, 1.0), 1.0);
            }
        """.trimIndent()
    }
}

/**
 * Maps natural-orientation output coordinates to the camera-layout YUV texture: the sensor
 * rotation of [resolveMgcEisPresentationMatrix], plus the horizontal mirror Camera2 applies to
 * front-camera preview streams.
 */
internal fun resolvePreviewYuvPresentationMatrix(
    sensorOrientationDegrees: Int,
    frontFacing: Boolean,
): FloatArray? {
    val rotation = resolveMgcEisPresentationMatrix(sensorOrientationDegrees) ?: return null
    if (!frontFacing) return rotation
    val mirror = FloatArray(16).also {
        Matrix.setIdentityM(it, 0)
        it[0] = -1f
        it[12] = 1f
    }
    return FloatArray(16).also { Matrix.multiplyMM(it, 0, rotation, 0, mirror, 0) }
}
