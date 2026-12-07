package com.hinnka.mycamera.raw

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.lut.VideoRenderTiming
import com.hinnka.mycamera.lut.compute
import com.hinnka.mycamera.lut.cpu
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.utils.PLog
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels

/** Resolves the synthetic exposure curves for the current GPU-metered short/long pair. */
internal class RawGoogleLtmPlanGl(private val timing: VideoRenderTiming? = null) {
    data class Prepared(val curves: Int, val parameters: Int)

    private val knots = RawGlesTexture()
    private val bank = RawGlesTexture()
    private val curves = RawGlesTexture()
    private val parameters = RawGlesTexture()
    private var program = 0

    fun prepare(context: Context, exposure: Int): Prepared? {
        if (program == 0) {
            program = timing.cpu("raw.ltm.plan.init") {
                RawGlesProgram.compileCompute(PLAN_SHADER, "GOOGLE_LTM_PLAN")
            }
        }
        if (program == 0 || !curves.ensure(4096, MAX_EXPOSURES + 1, GLES30.GL_RGBA32F) || !ensureBank(context) ||
            !parameters.ensure(1, 1, GLES30.GL_RGBA32F)
        ) return null
        GLES31.glUseProgram(program)
        bind(program, "uExposure", 0, exposure)
        bind(program, "uKnots", 1, knots.id)
        bind(program, "uBank", 2, bank.id)
        GLES31.glBindImageTexture(0, curves.id, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA32F)
        GLES31.glBindImageTexture(1, parameters.id, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA32F)
        timing.compute("raw.ltm.plan") {
            GLES31.glDispatchCompute(
                GlesComputeWorkGroup.imageGroupCount(4096), GlesComputeWorkGroup.imageGroupCount(MAX_EXPOSURES), 1,
            )
            GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)
        }
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA32F)
        GLES31.glBindImageTexture(1, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA32F)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        return if (checkGl("curve plan")) Prepared(curves.id, parameters.id) else null
    }

    private fun ensureBank(context: Context): Boolean {
        if (bank.id != 0) return true
        return timing.cpu("raw.ltm.curveBank.init") {
            try {
                val loaded = context.assets.open(ASSET).use(::uploadBank)
                if (!loaded) clearBank()
                loaded
            } catch (error: IOException) {
                PLog.e("RawGoogleLtmGl", "Google LTM curve bank could not be loaded", error)
                clearBank()
                false
            }
        }
    }

    private fun uploadBank(stream: InputStream): Boolean {
        // Little-endian header, RGBA32F knot metadata, packed RGBA16I curve rows and the shared S16 end-gamma row.
        val header = readDirect(stream, 4 * Int.SIZE_BYTES)
        val version = header.int
        val knotCount = header.int
        val width = header.int
        val height = header.int
        if (version != BANK_VERSION || knotCount !in 2..512 || width != ROW_WIDTH * 2 || height !in 1..2048) {
            throw IOException("Invalid LTM curve bank header")
        }
        if (!knots.ensure(knotCount, 1, GLES30.GL_RGBA32F) || !bank.ensure(width, height, GLES30.GL_RGBA16I)) return false
        val knotData = readDirect(stream, knotCount * 4 * Float.SIZE_BYTES)
        val bankData = readDirect(stream, width * height * 4 * Short.SIZE_BYTES)
        val endGamma = readDirect(stream, 4096 * Short.SIZE_BYTES).asShortBuffer()
        upload(knots.id, knotCount, 1, GLES30.GL_RGBA, knotData.asFloatBuffer())
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bank.id)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, width, height, GLES30.GL_RGBA_INTEGER, GLES30.GL_SHORT, bankData,
        )
        val gammaRow = directFloats(4096 * 4)
        for (index in 0 until 4096) gammaRow.put(index * 4, endGamma[index].toFloat())
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, curves.id)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, MAX_EXPOSURES, 4096, 1, GLES30.GL_RGBA, GLES30.GL_FLOAT, gammaRow,
        )
        return checkGl("curve bank upload")
    }

    private fun clearBank() {
        knots.release()
        bank.release()
    }

    fun release() {
        clearBank()
        curves.release()
        parameters.release()
        if (program != 0) GLES31.glDeleteProgram(program)
        program = 0
    }

    private fun readDirect(stream: InputStream, bytes: Int): ByteBuffer {
        val data = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val channel = Channels.newChannel(stream)
        while (data.hasRemaining()) {
            if (channel.read(data) < 0) throw IOException("Truncated LTM curve bank")
        }
        data.flip()
        return data
    }

    private companion object {
        // The Android asset merger expands the checked-in .bin.gz to this name.
        const val ASSET = "mgc_ltm/curve_bank.bin"
        const val BANK_VERSION = 5
        const val ROW_WIDTH = 513
        const val MAX_EXPOSURES = 11
        const val TILE = GlesComputeWorkGroup.IMAGE_TILE_SIZE

        // Bank knots sample the optimized tone/weight curves for ratio*1.75 and Bento factor 1.
        // Knots on both sides of every integer exposure-count boundary keep separate topologies.
        val PLAN_SHADER = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=$TILE, local_size_y=$TILE) in;
            layout(rgba32f, binding=0) writeonly uniform highp image2D uCurves;
            layout(rgba32f, binding=1) writeonly uniform highp image2D uParameters;
            uniform highp sampler2D uExposure;
            uniform highp sampler2D uKnots;
            uniform highp isampler2D uBank;
            ${RawGoogleLtmExposureShader.GLSL}
            shared vec4 a;
            shared vec4 b;
            shared float blend;

            vec4 knot(int index) {
                return texelFetch(uKnots, ivec2(index, 0), 0);
            }

            vec4 readCurve(int key, int row) {
                int i = key / 8;
                int offset = (row % 2) * $ROW_WIDTH;
                vec4 v0 = vec4(texelFetch(uBank, ivec2(offset + i, row / 2), 0));
                vec4 v1 = vec4(texelFetch(uBank, ivec2(offset + i + 1, row / 2), 0));
                return mix(v0, v1, float(key - i * 8) / float(min(8, 4095 - i * 8)));
            }

            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (gl_LocalInvocationIndex == 0u) {
                    vec4 exposure = texelFetch(uExposure, ivec2(0), 0);
                    float ratio = ltmExposureRatio(exposure.rb);
                    bool valid = ratio > 0.0;
                    int low = 0;
                    int high = textureSize(uKnots, 0).x - 1;
                    ratio = valid ? clamp(ratio, 1.0, 20.0) : 1.0;
                    while (high - low > 1) {
                        int middle = (low + high) / 2;
                        if (knot(middle).x <= ratio) low = middle;
                        else high = middle;
                    }
                    a = knot(low);
                    b = knot(high);
                    if (ratio >= b.x) a = b;
                    if (a.y != b.y || b.x <= a.x) b = a;
                    blend = b.x > a.x ? (ratio - a.x) / (b.x - a.x) : 0.0;
                    if (all(equal(gl_WorkGroupID.xy, uvec2(0)))) {
                        imageStore(uParameters, ivec2(0), vec4(a.y, mix(a.z, b.z, blend), valid ? 1.0 : 0.0, 0.0));
                    }
                }
                barrier();
                if (p.y >= int(a.y)) return;
                vec4 v0 = readCurve(p.x, int(a.w) + p.y);
                vec4 v1 = readCurve(p.x, int(b.w) + p.y);
                imageStore(uCurves, p, round(mix(v0, v1, blend)));
            }
        """.trimIndent()
    }
}
