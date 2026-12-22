package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.processor.GlesGpuCompletion
import com.hinnka.mycamera.processor.GlesPixelBufferTransfer
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Floating-point transport preserving the native ABI at each CPU/AOT boundary. */
internal class RawFloatTextureTransfer(private val layout: Layout = Layout.FLOAT) {
    enum class Layout(val bytesPerPixel: Int, val pixelType: Int) {
        FLOAT(16, GLES30.GL_FLOAT),
        HALF(8, GLES30.GL_HALF_FLOAT),
        RGBA8(4, GLES30.GL_UNSIGNED_BYTE),
    }

    data class ReadTiming(val submitMs: Double, val mapMs: Double)

    /** Allows read-only consumers to retain a CPU-buffer path on allocation/map exhaustion. */
    class BufferUnavailableException(message: String) : IllegalStateException(message)

    private var buffer = 0
    private var capacity = 0
    private var framebuffer = 0
    private var program = 0
    private var packRedWithOriginProgram = 0
    private var uploadProgram = 0
    private var uploadU12Program = 0
    private var initialized = false
    private var supportsCompute = false
    private var supportsComputeImageUpload = false
    private var packProgramAttempted = false
    private var packRedWithOriginAttempted = false
    private var uploadProgramAttempted = false
    private var uploadU12ProgramAttempted = false
    private var maxSsboBytes = 0L
    private var ssboOffsetAlignment = 1
    /**
     * The last upload that sources [buffer] may still be queued; storage is not reclaimed before
     * it completes. Tracked as a flag rather than a retained fence: a sync object kept alive across
     * the rest of the pipeline outlives the framebuffers and textures deleted in between, and
     * libGLES_mali then aborts on a destroyed mutex at the next glFenceSync.
     */
    private var uploadSourcesBuffer = false

    /** Allocate before producing the input so allocation/compilation cannot drain that work. */
    fun prepare(width: Int, height: Int, capacityPixels: Long = width.toLong() * height) {
        val bytes = byteCount(width, height, capacityPixels)
        initializeCapabilities()
        ensurePackProgram()
        prepareBytes(bytes)
    }

    private fun prepareBytes(bytes: Int) {
        require(bytes > 0)
        if (buffer == 0) {
            val names = IntArray(1)
            GLES30.glGenBuffers(1, names, 0)
            buffer = names[0]
            check(buffer != 0) { "Unable to allocate float transfer buffer" }
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer)
        try {
            if (capacity < bytes) {
                awaitPendingUpload()
                GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, bytes, null, GLES30.GL_STREAM_COPY)
                val error = GLES30.glGetError()
                if (error == GLES30.GL_OUT_OF_MEMORY) {
                    throw BufferUnavailableException("Unable to allocate $bytes transfer bytes")
                }
                check(error == GLES30.GL_NO_ERROR) {
                    "allocate float transfer: GL error 0x${error.toString(16)}"
                }
                capacity = bytes
            }
        } finally {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        }
    }

    /**
     * Compactly reads back only the R channel of an RGBA32F texture together with the full RGBA
     * value at texel (0, 0) as a 4-float header. Cuts SSBO and CPU mapped readback traffic by 4×
     * compared to reading RGBA32F and extracting stride-4 in Kotlin.
     */
    fun readRedWithOriginHeader(
        texture: Int,
        width: Int,
        height: Int,
        label: String,
        outHeader: FloatArray,
        outValues: FloatArray,
        logTag: String = TAG,
    ): Boolean {
        val pixelCountLong = width.toLong() * height
        require(width > 0 && height > 0 && pixelCountLong in 1L..Int.MAX_VALUE.toLong())
        val pixelCount = pixelCountLong.toInt()
        require(outHeader.size >= 4 && outValues.size >= pixelCount)

        val packedBytesLong = (pixelCountLong + 4L) * Float.SIZE_BYTES
        initializeCapabilities()
        ensurePackRedWithOriginProgram()
        if (packRedWithOriginProgram != 0 && packedBytesLong <= maxSsboBytes && packedBytesLong <= Int.MAX_VALUE) {
            val packedBytes = packedBytesLong.toInt()
            val start = System.nanoTime()
            prepareBytes(packedBytes)
            val allocationMs = elapsedMs(start)
            val transferStart = System.nanoTime()
            try {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer)
                GLES31.glUseProgram(packRedWithOriginProgram)
                GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
                GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, texture)
                GLES31.glUniform1i(GLES31.glGetUniformLocation(packRedWithOriginProgram, "uInput"), 0)
                GLES31.glUniform2i(GLES31.glGetUniformLocation(packRedWithOriginProgram, "uSize"), width, height)
                GLES31.glBindBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, 0, buffer, 0, packedBytes)
                GLES31.glDispatchCompute((width + 7) / 8, (height + 7) / 8, 1)
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
                checkGl("read compact red float texture")
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                val submitMs = elapsedMs(transferStart)

                val mapStart = System.nanoTime()
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer)
                val mapped = GLES30.glMapBufferRange(
                    GLES30.GL_PIXEL_PACK_BUFFER, 0, packedBytes, GLES30.GL_MAP_READ_BIT,
                ) as? ByteBuffer
                if (mapped == null) {
                    val error = GLES30.glGetError()
                    check(error == GLES30.GL_NO_ERROR || error == GLES30.GL_OUT_OF_MEMORY) {
                        "map compact red transfer: GL error 0x${error.toString(16)}"
                    }
                    throw BufferUnavailableException("Unable to map $packedBytes compact red transfer bytes")
                }
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                val mapMs = elapsedMs(mapStart)

                val nativeStart = System.nanoTime()
                var nativeMs = 0.0
                var unmapMs = 0.0
                val valid = try {
                    val ordered = mapped.order(ByteOrder.nativeOrder())
                    if (nativeAvailable) {
                        copyPackedRedWithOriginHeaderNative(ordered, pixelCount, outHeader, outValues)
                    } else {
                        val floats = ordered.asFloatBuffer()
                        for (i in 0 until 4) outHeader[i] = floats[pixelCount + i]
                        if (outHeader[3] == 1f) {
                            floats.position(0)
                            floats.get(outValues, 0, pixelCount)
                            true
                        } else {
                            false
                        }
                    }
                } finally {
                    nativeMs = elapsedMs(nativeStart)
                    val unmapStart = System.nanoTime()
                    GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer)
                    check(GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)) {
                        "Invalid compact red transfer mapping"
                    }
                    unmapMs = elapsedMs(unmapStart)
                }
                PLog.i(
                    logTag,
                    "$label layout=RED_FLOAT size=${width}x$height inputBytes=$packedBytes capacityBytes=$capacity " +
                        "transfer=SSBO_RED stripeRows=$height maxSsboBytes=$maxSsboBytes " +
                        "allocationMs=$allocationMs upstreamGpuWaitMs=0 transferSubmitMs=$submitMs " +
                        "mapMs=$mapMs nativeMs=$nativeMs unmapMs=$unmapMs totalCpuMs=${elapsedMs(start)}",
                )
                return valid
            } finally {
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            }
        }

        // GLES 3.0 or block-size fallback: read full RGBA32F and extract R channel in native C++.
        var valid = false
        read(texture, width, height, label = label, writable = false, logTag = logTag) { bytes ->
            valid = if (nativeAvailable) {
                extractRgbaRedWithOriginHeaderNative(bytes, pixelCount, outHeader, outValues)
            } else {
                val floats = bytes.asFloatBuffer()
                for (i in 0 until 4) outHeader[i] = floats[i]
                if (outHeader[3] == 1f) {
                    for (i in 0 until pixelCount) outValues[i] = floats[i * 4]
                    true
                } else {
                    false
                }
            }
        }
        return valid
    }

    fun read(texture: Int, width: Int, height: Int, capacityPixels: Long = width.toLong() * height,
             label: String,
             writable: Boolean = true,
             beforeMap: (() -> Unit)? = null,
             logTag: String = TAG,
             consume: (ByteBuffer) -> Unit): ReadTiming {
        val start = System.nanoTime()
        val inputBytes = width.toLong() * height * layout.bytesPerPixel
        val bytes = byteCount(width, height, capacityPixels)
        prepare(width, height, capacityPixels)
        val allocationMs = elapsedMs(start)
        val stripeRows = if (program != 0) {
            RawFloatTransferLayout.stripeRows(width, height, maxSsboBytes, ssboOffsetAlignment,
                layout.bytesPerPixel)
        } else 0
        // Compute packing stays in the producer's queue; map is the only required CPU wait.
        // Retain the separate upstream timing only for the synchronous framebuffer fallback.
        val upstreamWaitMs = if (stripeRows == 0) {
            GlesGpuCompletion.awaitSubmittedWork("MGC float $label", checkGlError = ::checkGl)
        } else 0L
        val transferStart = System.nanoTime()
        try {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer)
            if (stripeRows > 0) {
                GLES31.glUseProgram(program)
                GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
                GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, texture)
                GLES31.glUniform1i(GLES31.glGetUniformLocation(program, "uInput"), 0)
                // Bind only the input region, independent of the larger native output capacity.
                // Disjoint ranges can be submitted together; map once at the CPU boundary.
                dispatchStripes(program, width, height, stripeRows)
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
            } else {
                if (framebuffer == 0) {
                    val names = IntArray(1)
                    GLES30.glGenFramebuffers(1, names, 0)
                    framebuffer = names[0]
                }
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, framebuffer)
                GLES30.glFramebufferTexture2D(GLES30.GL_READ_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                    GLES30.GL_TEXTURE_2D, texture, 0)
                check(GLES30.glCheckFramebufferStatus(GLES30.GL_READ_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE)
                GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
                GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
                GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
                GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, layout.pixelType, 0)
            }
            checkGl("read float texture")
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            if (beforeMap != null) {
                // Submit before CPU-only parameter preparation to allow useful overlap.
                GLES30.glFlush()
            }
            val submitMs = elapsedMs(transferStart)
            beforeMap?.invoke()
            val mapStart = System.nanoTime()
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer)
            val access = GLES30.GL_MAP_READ_BIT or (if (writable) GLES30.GL_MAP_WRITE_BIT else 0)
            val mapped = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER,
                0, bytes, access) as? ByteBuffer
            if (mapped == null) {
                val error = GLES30.glGetError()
                check(error == GLES30.GL_NO_ERROR || error == GLES30.GL_OUT_OF_MEMORY) {
                    "map float transfer: GL error 0x${error.toString(16)}"
                }
                throw BufferUnavailableException("Unable to map $bytes transfer bytes")
            }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            val mapMs = elapsedMs(mapStart)
            val nativeStart = System.nanoTime()
            var nativeMs = 0.0
            var unmapMs = 0.0
            try {
                consume(mapped.order(ByteOrder.nativeOrder()))
            } finally {
                nativeMs = elapsedMs(nativeStart)
                val unmapStart = System.nanoTime()
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer)
                check(GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)) { "Invalid float transfer mapping" }
                unmapMs = elapsedMs(unmapStart)
            }
            PLog.i(logTag, "$label layout=$layout size=${width}x$height inputBytes=$inputBytes capacityBytes=$bytes " +
                "transfer=${if (stripeRows > 0) "SSBO" else "PBO"} stripeRows=$stripeRows " +
                "maxSsboBytes=$maxSsboBytes allocationMs=$allocationMs upstreamGpuWaitMs=$upstreamWaitMs " +
                "transferSubmitMs=$submitMs mapMs=$mapMs nativeMs=$nativeMs unmapMs=$unmapMs " +
                "totalCpuMs=${elapsedMs(start)}")
            return ReadTiming(submitMs, mapMs)
        } finally {
            if (stripeRows > 0) {
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            if (framebuffer != 0) {
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, framebuffer)
                GLES30.glFramebufferTexture2D(GLES30.GL_READ_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                    GLES30.GL_TEXTURE_2D, 0, 0)
            }
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
        }
    }

    /** The destination uses immutable RGBA16F storage for write-only image access. */
    fun upload(texture: Int, width: Int, height: Int) {
        require(width > 0 && height > 0 && width.toLong() * height * layout.bytesPerPixel <= capacity)
        val start = System.nanoTime()
        initializeCapabilities()
        ensureUploadProgram()
        val stripeRows = if (uploadProgram != 0) {
            RawFloatTransferLayout.stripeRows(width, height, maxSsboBytes, ssboOffsetAlignment,
                layout.bytesPerPixel)
        } else 0
        uploadSourcesBuffer = true
        if (stripeRows > 0) {
            try {
                // Unmap made the CPU writes visible. Avoid the driver's GL_FLOAT -> RGBA16F
                // pixel-unpack path, which can block for hundreds of ms at some image sizes.
                GLES31.glUseProgram(uploadProgram)
                GLES31.glBindImageTexture(0, texture, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
                dispatchStripes(uploadProgram, width, height, stripeRows)
                // SHADER_STORAGE orders the next read()'s pack writes after these buffer reads.
                GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
                    GLES31.GL_FRAMEBUFFER_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                    GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
                checkGl("upload float texture via image store")
            } finally {
                GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
            }
        } else {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
            val uploaded = when (layout) {
                Layout.FLOAT -> nativeUpload(buffer, texture, width, height)
                Layout.HALF -> GlesPixelBufferTransfer.uploadRgba16fPboToTexture(buffer, texture, width, height)
                Layout.RGBA8 -> error("RGBA8 upload is unsupported by RawFloatTextureTransfer")
            }
            check(uploaded) { "Float PBO upload failed" }
        }
        // Mali drivers may reclaim a deleted/respecified buffer while queued work still sources it,
        // leaving stale blocks in the destination texture. The storage owner completes this
        // consumer before deleting or reallocating the buffer (see awaitPendingUpload).
        PLog.i(TAG, "upload layout=$layout size=${width}x$height transfer=${if (stripeRows > 0) "SSBO_IMAGE" else "PBO"} " +
            "stripeRows=$stripeRows uploadSubmitMs=${elapsedMs(start)}")
    }

    /** Whether [uploadU12Rgb] can expand the mapped buffer's interleaved U12 RGB on the GPU. */
    fun supportsU12RgbUpload(width: Int, height: Int): Boolean {
        initializeCapabilities()
        ensureUploadU12Program()
        return uploadU12Program != 0 &&
            RawFloatTransferLayout.stripeRows(width, height, maxSsboBytes, ssboOffsetAlignment,
                U12_RGB_BYTES_PER_PIXEL) > 0
    }

    /**
     * Uploads interleaved uint16 RGB (U12 range, as written by the MGC 16-bit AOTs) from the
     * transfer buffer into immutable RGBA16F storage, expanding to [0, 1] in the shader. This
     * moves 6 instead of 16 bytes per pixel and skips the CPU float conversion.
     */
    fun uploadU12Rgb(texture: Int, width: Int, height: Int) {
        require(width > 0 && height > 0 && width.toLong() * height * U12_RGB_BYTES_PER_PIXEL <= capacity)
        initializeCapabilities()
        ensureUploadU12Program()
        val stripeRows = RawFloatTransferLayout.stripeRows(width, height, maxSsboBytes, ssboOffsetAlignment,
            U12_RGB_BYTES_PER_PIXEL)
        check(uploadU12Program != 0 && stripeRows > 0) { "U12 RGB upload requires compute image store" }
        val start = System.nanoTime()
        uploadSourcesBuffer = true
        try {
            GLES31.glUseProgram(uploadU12Program)
            GLES31.glBindImageTexture(0, texture, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
            dispatchStripes(uploadU12Program, width, height, stripeRows, U12_RGB_BYTES_PER_PIXEL)
            GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
                GLES31.GL_FRAMEBUFFER_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
            checkGl("upload U12 RGB texture via image store")
        } finally {
            GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
            GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
        }
        PLog.i(TAG, "upload layout=U12_RGB size=${width}x$height transfer=SSBO_IMAGE " +
            "stripeRows=$stripeRows uploadSubmitMs=${elapsedMs(start)}")
    }

    private fun dispatchStripes(
        computeProgram: Int,
        width: Int,
        height: Int,
        stripeRows: Int,
        bytesPerPixel: Int = layout.bytesPerPixel,
    ) {
        GLES31.glUniform2i(GLES31.glGetUniformLocation(computeProgram, "uSize"), width, height)
        val rowOffsetLocation = GLES31.glGetUniformLocation(computeProgram, "uRowOffset")
        val rowsLocation = GLES31.glGetUniformLocation(computeProgram, "uRows")
        val rowBytes = width * bytesPerPixel
        for (row in 0 until height step stripeRows) {
            val rows = minOf(stripeRows, height - row)
            GLES31.glUniform1i(rowOffsetLocation, row)
            GLES31.glUniform1i(rowsLocation, rows)
            // Word-addressed layouts need whole 32-bit words; the extra bytes stay in the buffer.
            val rangeBytes = minOf((rows * rowBytes + 3) and 3.inv(), capacity - row * rowBytes)
            GLES31.glBindBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, 0, buffer,
                row * rowBytes, rangeBytes)
            GLES31.glDispatchCompute((width + 7) / 8, (rows + 7) / 8, 1)
        }
    }

    private fun byteCount(width: Int, height: Int, capacityPixels: Long): Int {
        require(width > 0 && height > 0 && capacityPixels >= width.toLong() * height &&
            capacityPixels <= Int.MAX_VALUE / layout.bytesPerPixel)
        return (capacityPixels * layout.bytesPerPixel).toInt()
    }

    /** Completes a queued upload with a fence that is created and deleted at this boundary. */
    private fun awaitPendingUpload() {
        if (!uploadSourcesBuffer) return
        uploadSourcesBuffer = false
        GlesGpuCompletion.awaitSubmittedWork("float transfer upload", checkGlError = {})
    }

    fun releaseBuffers() {
        try {
            awaitPendingUpload()
        } finally {
            if (buffer != 0) GLES30.glDeleteBuffers(1, intArrayOf(buffer), 0)
            if (framebuffer != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
            buffer = 0; framebuffer = 0; capacity = 0
        }
    }

    fun release() {
        releaseBuffers()
        if (program != 0) GLES30.glDeleteProgram(program)
        if (packRedWithOriginProgram != 0) GLES30.glDeleteProgram(packRedWithOriginProgram)
        if (uploadProgram != 0) GLES30.glDeleteProgram(uploadProgram)
        if (uploadU12Program != 0) GLES30.glDeleteProgram(uploadU12Program)
        program = 0; packRedWithOriginProgram = 0; uploadProgram = 0; uploadU12Program = 0
        initialized = false; supportsCompute = false; supportsComputeImageUpload = false
        packProgramAttempted = false; packRedWithOriginAttempted = false
        uploadProgramAttempted = false; uploadU12ProgramAttempted = false
        maxSsboBytes = 0L; ssboOffsetAlignment = 1
    }

    private fun initializeCapabilities() {
        if (initialized) return
        initialized = true
        val major = IntArray(1); val minor = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0)
        GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
        if (major[0] > 3 || major[0] == 3 && minor[0] >= 1) {
            supportsCompute = true
            val limit = LongArray(1)
            GLES31.glGetInteger64v(GLES31.GL_MAX_SHADER_STORAGE_BLOCK_SIZE, limit, 0)
            maxSsboBytes = limit[0]
            val alignment = IntArray(1)
            GLES31.glGetIntegerv(GLES31.GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT, alignment, 0)
            check(alignment[0] > 0) { "Invalid SSBO offset alignment: ${alignment[0]}" }
            ssboOffsetAlignment = alignment[0]
            val imageUnits = IntArray(1)
            val computeImages = IntArray(1)
            GLES31.glGetIntegerv(GLES31.GL_MAX_IMAGE_UNITS, imageUnits, 0)
            GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_IMAGE_UNIFORMS, computeImages, 0)
            supportsComputeImageUpload = imageUnits[0] > 0 && computeImages[0] > 0
        }
    }

    private fun ensurePackProgram() {
        if (!supportsCompute || packProgramAttempted) return
        packProgramAttempted = true
        val shader = when (layout) {
            Layout.HALF -> PACK_HALF
            Layout.FLOAT -> PACK
            Layout.RGBA8 -> PACK_RGBA8
        }
        program = RawGlesProgram.compileCompute(shader, "Mgc${layout}Transfer")
    }

    private fun ensurePackRedWithOriginProgram() {
        if (!supportsCompute || packRedWithOriginAttempted) return
        packRedWithOriginAttempted = true
        packRedWithOriginProgram = RawGlesProgram.compileCompute(
            PACK_RED_WITH_ORIGIN, "MgcRedFloatTransfer")
    }

    private fun ensureUploadProgram() {
        if (!supportsComputeImageUpload || uploadProgramAttempted || layout == Layout.RGBA8) return
        uploadProgramAttempted = true
        uploadProgram = RawGlesProgram.compileCompute(
            if (layout == Layout.HALF) UNPACK_HALF else UNPACK, "Mgc${layout}Upload")
    }

    private fun ensureUploadU12Program() {
        if (!supportsComputeImageUpload || uploadU12ProgramAttempted) return
        uploadU12ProgramAttempted = true
        uploadU12Program = RawGlesProgram.compileCompute(UNPACK_U12_RGB, "MgcU12RgbUpload")
    }

    private external fun nativeUpload(pbo: Int, texture: Int, width: Int, height: Int): Boolean
    private external fun copyPackedRedWithOriginHeaderNative(
        mappedBuffer: ByteBuffer,
        pixelCount: Int,
        outHeader: FloatArray,
        outValues: FloatArray,
    ): Boolean
    private external fun extractRgbaRedWithOriginHeaderNative(
        mappedBuffer: ByteBuffer,
        pixelCount: Int,
        outHeader: FloatArray,
        outValues: FloatArray,
    ): Boolean

    companion object {
        private const val TAG = "RawFloatTextureTransfer"
        private const val U12_RGB_BYTES_PER_PIXEL = 6
        private val nativeAvailable = runCatching {
            System.loadLibrary("my-native-lib")
        }.isSuccess
        private fun elapsedMs(start: Long) = (System.nanoTime() - start) / 1_000_000.0
        private fun checkGl(label: String) {
            val error = GLES30.glGetError()
            check(error == GLES30.GL_NO_ERROR) { "$label: GL error 0x${error.toString(16)}" }
        }
        internal val PACK_RED_WITH_ORIGIN = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x = 8, local_size_y = 8) in;
            uniform highp sampler2D uInput;
            uniform ivec2 uSize;
            layout(std430, binding = 0) writeonly buffer Pixels { float values[]; };
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (p.x >= uSize.x || p.y >= uSize.y) return;
                vec4 texel = texelFetch(uInput, p, 0);
                values[p.y * uSize.x + p.x] = texel.r;
                if (p.x == 0 && p.y == 0) {
                    int base = uSize.x * uSize.y;
                    values[base] = texel.r;
                    values[base + 1] = texel.g;
                    values[base + 2] = texel.b;
                    values[base + 3] = texel.a;
                }
            }
        """.trimIndent()
        internal val PACK = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x = 8, local_size_y = 8) in;
            uniform highp sampler2D uInput;
            uniform ivec2 uSize;
            uniform int uRowOffset;
            uniform int uRows;
            layout(std430, binding = 0) writeonly buffer Pixels { vec4 pixels[]; };
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (p.x >= uSize.x || p.y >= uRows) return;
                pixels[p.y * uSize.x + p.x] = texelFetch(uInput, p + ivec2(0, uRowOffset), 0);
            }
        """.trimIndent()

        internal val UNPACK = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(std430, binding = 0) readonly buffer Pixels { vec4 pixels[]; };
            layout(rgba16f, binding = 0) writeonly uniform highp image2D uOutput;
            uniform ivec2 uSize;
            uniform int uRowOffset;
            uniform int uRows;
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (p.x >= uSize.x || p.y >= uRows) return;
                vec4 value = pixels[p.y * uSize.x + p.x];
                imageStore(uOutput, p + ivec2(0, uRowOffset), value);
            }
        """.trimIndent()

        // Interleaved little-endian uint16 RGB, three samples per pixel; matches the CPU
        // SharpenRgbToFloatRgba boundary (clamp to 4095, divide by 4095, alpha 1).
        internal val UNPACK_U12_RGB = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(std430, binding = 0) readonly buffer Pixels { uint words[]; };
            layout(rgba16f, binding = 0) writeonly uniform highp image2D uOutput;
            uniform ivec2 uSize;
            uniform int uRowOffset;
            uniform int uRows;
            uint sample16(uint index) {
                uint word = words[index >> 1u];
                return (index & 1u) == 0u ? (word & 0xffffu) : (word >> 16u);
            }
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (p.x >= uSize.x || p.y >= uRows) return;
                uint base = uint(p.y * uSize.x + p.x) * 3u;
                uvec3 rgb = min(uvec3(sample16(base), sample16(base + 1u), sample16(base + 2u)), uvec3(4095u));
                imageStore(uOutput, p + ivec2(0, uRowOffset), vec4(vec3(rgb) / 4095.0, 1.0));
            }
        """.trimIndent()

        // Two little-endian words per pixel retain the RGBA16F ABI without expanding to Float32.
        internal val PACK_HALF = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x = 8, local_size_y = 8) in;
            uniform highp sampler2D uInput;
            uniform ivec2 uSize;
            uniform int uRowOffset;
            uniform int uRows;
            layout(std430, binding = 0) writeonly buffer Pixels { uvec2 pixels[]; };
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (p.x >= uSize.x || p.y >= uRows) return;
                vec4 value = texelFetch(uInput, p + ivec2(0, uRowOffset), 0);
                pixels[p.y * uSize.x + p.x] = uvec2(packHalf2x16(value.rg), packHalf2x16(value.ba));
            }
        """.trimIndent()

        // One little-endian uint32 per pixel matching Bitmap.Config.ARGB_8888 / GL_RGBA + GL_UNSIGNED_BYTE.
        internal val PACK_RGBA8 = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x = 8, local_size_y = 8) in;
            uniform highp sampler2D uInput;
            uniform ivec2 uSize;
            uniform int uRowOffset;
            uniform int uRows;
            layout(std430, binding = 0) writeonly buffer Pixels { uint pixels[]; };
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (p.x >= uSize.x || p.y >= uRows) return;
                vec4 value = clamp(texelFetch(uInput, p + ivec2(0, uRowOffset), 0), 0.0, 1.0);
                pixels[p.y * uSize.x + p.x] = packUnorm4x8(value);
            }
        """.trimIndent()

        internal val UNPACK_HALF = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(std430, binding = 0) readonly buffer Pixels { uvec2 pixels[]; };
            layout(rgba16f, binding = 0) writeonly uniform highp image2D uOutput;
            uniform ivec2 uSize;
            uniform int uRowOffset;
            uniform int uRows;
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (p.x >= uSize.x || p.y >= uRows) return;
                uvec2 encoded = pixels[p.y * uSize.x + p.x];
                vec4 value = vec4(unpackHalf2x16(encoded.x), unpackHalf2x16(encoded.y));
                imageStore(uOutput, p + ivec2(0, uRowOffset), value);
            }
        """.trimIndent()
    }
}
