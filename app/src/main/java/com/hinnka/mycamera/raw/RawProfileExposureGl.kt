package com.hinnka.mycamera.raw

import android.opengl.GLES30
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow

object RawProfileExposureGl {
    /**
     * Resolves the engine pre-exposure offset (relative to source DNG BaselineExposure) when
     * ML AE auto-exposure is active with dynamic range optimization disabled.
     *
     * Engines that already include the standard +0.7 EV pre-exposure (AgX, Fotufilm, Spektrafilm,
     * DarktableSigmoid, DarktableFilmic) replace +0.7 EV with the ML AE long exposure result;
     * engines without it (Standard, HNCS, Lumix, Canon, Leica, OppoMaster, Monochrome) apply
     * `longEv - 0.7 EV`.
     */
    fun resolvePreExposureEv(
        engineDefaultEv: Float,
        autoExposureLongEv: Float?,
    ): Float {
        val longEv = autoExposureLongEv?.takeIf(Float::isFinite) ?: return engineDefaultEv
        return longEv - RAW_RENDERING_ENGINE_DEFAULT_EXPOSURE_EV + engineDefaultEv
    }

    /**
     * Converts ML AE's physical long gain (which includes source BaselineExposure) into an EV
     * offset relative to source BaselineExposure.
     */
    fun longExposureEvFromGain(
        longGain: Float,
        sourceBaselineEv: Float,
    ): Float? {
        if (!longGain.isFinite() || longGain <= 0f) return null
        val ev = log2(longGain) - DngBaselineExposure.sanitize(sourceBaselineEv)
        return ev.takeIf(Float::isFinite)
    }

    data class Uniforms(
        val exposureEv: Float,
        val useRamp: Boolean,
        val linearGain: Float,
        val rampSlope: Float,
        val supportOverrange: Boolean,
        val toneEnabled: Boolean,
        val toneSlope: Float,
        val toneA: Float,
        val toneB: Float,
        val toneC: Float
    ) {
        companion object {
            val NEUTRAL = Uniforms(
                exposureEv = 0f,
                useRamp = false,
                linearGain = 1f,
                rampSlope = 1f,
                supportOverrange = false,
                toneEnabled = false,
                toneSlope = 1f,
                toneA = 0f,
                toneB = 1f,
                toneC = 0f
            )
        }
    }

    fun compute(
        profileExposureCompensation: Float,
        dngBaselineExposure: Float = 0f,
        dcpBaselineExposureOffset: Float = 0f,
        supportOverrange: Boolean = false,
        useRamp: Boolean
    ): Uniforms {
        val exposureEv = profileExposureCompensation + dngBaselineExposure + dcpBaselineExposureOffset
        val linearGain = 2.0f.pow(exposureEv)
        if (!useRamp) {
            return Uniforms(
                exposureEv = exposureEv,
                useRamp = false,
                linearGain = linearGain,
                rampSlope = 1f,
                supportOverrange = false,
                toneEnabled = false,
                toneSlope = 1f,
                toneA = 0f,
                toneB = 1f,
                toneC = 0f
            )
        }

        val white = 2.0.pow(-max(0.0, exposureEv.toDouble()))
        val slope = (1.0 / white).takeIf { it.isFinite() && it > 0.0 && it <= Float.MAX_VALUE } ?: 0.0

        if (exposureEv >= 0f) {
            return Uniforms(
                exposureEv = exposureEv,
                useRamp = true,
                linearGain = linearGain,
                rampSlope = slope.toFloat(),
                supportOverrange = supportOverrange,
                toneEnabled = false,
                toneSlope = 1f,
                toneA = 0f,
                toneB = 1f,
                toneC = 0f
            )
        }

        val toneSlope = 2.0f.pow(exposureEv)
        val toneA = (16f / 9f) * (1f - toneSlope)
        val toneB = toneSlope - 0.5f * toneA
        val toneC = 1f - toneA - toneB
        return Uniforms(
            exposureEv = exposureEv,
            useRamp = true,
            linearGain = linearGain,
            rampSlope = slope.toFloat(),
            supportOverrange = supportOverrange,
            toneEnabled = true,
            toneSlope = toneSlope,
            toneA = toneA,
            toneB = toneB,
            toneC = toneC
        )
    }

    fun bindUniforms(program: Int, exposure: Uniforms) {
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uProfileExposureLinearGain"),
            exposure.linearGain
        )
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uProfileExposureRampEnabled"),
            if (exposure.useRamp) 1 else 0
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uProfileExposureRampSlope"),
            exposure.rampSlope
        )
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uProfileExposureSupportOverrange"),
            if (exposure.supportOverrange) 1 else 0
        )
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uProfileExposureToneEnabled"),
            if (exposure.toneEnabled) 1 else 0
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uProfileExposureToneSlope"),
            exposure.toneSlope
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uProfileExposureToneA"),
            exposure.toneA
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uProfileExposureToneB"),
            exposure.toneB
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uProfileExposureToneC"),
            exposure.toneC
        )
    }
}
