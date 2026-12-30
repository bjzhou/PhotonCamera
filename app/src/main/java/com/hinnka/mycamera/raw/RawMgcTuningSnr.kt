package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.PhotonSensorSizeGroup

/**
 * The tuning coordinates and imaging settings selected at capture. V25 sharpens using FinishRaw
 * SNR. Legacy custom curves used the reference-frame SNR, which has its own property key.
 */
data class RawMgcTuningSnr(
    val sharpen: Float?,
    val denoise: Float?,
    val photonSensorSizeGroup: PhotonSensorSizeGroup? = null,
    val imagingTuningJson: String? = null,
    val sharpenAttenuationScale: Float? = null,
    val sharpenUsesFinishSnr: Boolean = false,
) {
    val isMergedCapture: Boolean
        get() = sharpen != null || denoise != null || photonSensorSizeGroup != null

    companion object {
        private const val SHARPEN_PROPERTY = "mgcSharpenTuningSnr"
        private const val FINISH_SHARPEN_PROPERTY = "mgcFinishSharpenTuningSnr"
        private const val DENOISE_PROPERTY = "mgcDenoiseTuningSnr"
        private const val EFFECTIVE_DENOISE_SNR_PROPERTY = "mgcEffectiveDenoiseTuningSnr"
        private const val SENSOR_SIZE_GROUP_PROPERTY = "photonSensorSizeGroup"
        private const val IMAGING_TUNING_PROPERTY = "photonRawImagingTuning"
        private const val SHARPEN_ATTENUATION_PROPERTY = "mgcSharpenAttenuationScale"
        private val TUNING_PROPERTIES = setOf(
            SHARPEN_PROPERTY,
            FINISH_SHARPEN_PROPERTY,
            DENOISE_PROPERTY,
            SENSOR_SIZE_GROUP_PROPERTY,
            IMAGING_TUNING_PROPERTY,
            SHARPEN_ATTENUATION_PROPERTY,
        )

        // All per-photo capture/source properties stored in MediaMetadata.customProperties.
        // Never transferred across photos when copying/pasting edit settings or saving frame fields.
        private val PRESERVED_CAPTURE_PROPERTIES = TUNING_PROPERTIES + setOf(
            EFFECTIVE_DENOISE_SNR_PROPERTY,
            "photonHdrNetRatio",
            "photonHdrNetRatioContract",
            "photonHdrNetSourceToShortGain",
            "photonHdrNetSourceToShortGainContract",
            "captureAeExposureCompensationEv",
            RawCaptureMeteringModeMetadata.CAPTURE_PROPERTY_KEY,
            "rawDigitalZoomResamplingEnabled",
            "rawPhysicalOutputWidth",
            "rawPhysicalOutputHeight",
            "rawDisplayOutputScale",
            "rawDisplayOutputUpscaleMode",
            RawDemosaicAlgorithm.CAPTURE_PROPERTY_KEY,
            "rawJpegSource",
            "rawJpegLensShading",
            "rawJpegNoiseProfile",
            "rawJpegMgcSharpenAttenuation",
            "captureSource",
            "mgcSourcePackage",
            "mgcSource",
        )

        internal fun stripCaptureProperties(
            properties: Map<String, String>,
        ): Map<String, String> = properties - PRESERVED_CAPTURE_PROPERTIES

        internal fun preserveCaptureProperties(
            original: Map<String, String>,
            edited: Map<String, String>,
        ): Map<String, String> =
            (edited - PRESERVED_CAPTURE_PROPERTIES) + original.filterKeys { it in PRESERVED_CAPTURE_PROPERTIES }

        fun write(
            properties: Map<String, String>,
            sharpen: Float?,
            denoise: Float?,
            photonSensorSizeGroup: PhotonSensorSizeGroup? = null,
            imagingTuningJson: String? = null,
            sharpenAttenuationScale: Float? = null,
            sharpenUsesFinishSnr: Boolean = false,
        ): Map<String, String> = properties.toMutableMap().apply {
            keys.removeAll(TUNING_PROPERTIES)
            val sharpenKey = if (sharpenUsesFinishSnr) FINISH_SHARPEN_PROPERTY else SHARPEN_PROPERTY
            sharpen?.takeIf { it.isFinite() && it >= 0f }?.let { put(sharpenKey, it.toString()) }
            denoise?.takeIf { it.isFinite() && it >= 0f }?.let { put(DENOISE_PROPERTY, it.toString()) }
            photonSensorSizeGroup?.let { put(SENSOR_SIZE_GROUP_PROPERTY, it.name) }
            imagingTuningJson?.takeIf(String::isNotBlank)?.let { put(IMAGING_TUNING_PROPERTY, it) }
            sharpenAttenuationScale?.takeIf { it.isFinite() && it >= 0f }
                ?.let { put(SHARPEN_ATTENUATION_PROPERTY, it.toString()) }
        }

        fun writeEffectiveDenoiseSnr(
            properties: Map<String, String>,
            snr: Float?,
        ): Map<String, String> {
            val validSnr = snr?.takeIf { it.isFinite() && it >= 0f } ?: return properties
            return properties.toMutableMap().apply {
                put(EFFECTIVE_DENOISE_SNR_PROPERTY, validSnr.toString())
            }
        }

        fun writeImagingTuning(
            properties: Map<String, String>,
            imagingTuningJson: String?,
        ): Map<String, String> {
            val valid = imagingTuningJson?.takeIf(String::isNotBlank)
            val current = properties[IMAGING_TUNING_PROPERTY]?.takeIf(String::isNotBlank)
            if (valid == current) return properties
            return properties.toMutableMap().apply {
                if (valid == null) remove(IMAGING_TUNING_PROPERTY)
                else put(IMAGING_TUNING_PROPERTY, valid)
            }
        }

        fun readDenoiseSnr(properties: Map<String, String>): Float? {
            fun value(key: String) = properties[key]?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
            return value(EFFECTIVE_DENOISE_SNR_PROPERTY) ?: value(DENOISE_PROPERTY)
        }

        fun read(properties: Map<String, String>): RawMgcTuningSnr? {
            fun value(key: String) = properties[key]?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
            val finishSharpen = value(FINISH_SHARPEN_PROPERTY)
            val sharpen = finishSharpen ?: value(SHARPEN_PROPERTY)
            val denoise = value(DENOISE_PROPERTY)
            val groupName = properties[SENSOR_SIZE_GROUP_PROPERTY]
            val group = PhotonSensorSizeGroup.entries.firstOrNull { it.name == groupName }
            val imagingTuningJson = properties[IMAGING_TUNING_PROPERTY]?.takeIf(String::isNotBlank)
            if (sharpen == null && denoise == null && group == null && imagingTuningJson == null) return null
            return RawMgcTuningSnr(
                sharpen = sharpen,
                denoise = denoise,
                photonSensorSizeGroup = group,
                imagingTuningJson = imagingTuningJson,
                sharpenAttenuationScale = value(SHARPEN_ATTENUATION_PROPERTY),
                sharpenUsesFinishSnr = finishSharpen != null,
            )
        }
    }
}
