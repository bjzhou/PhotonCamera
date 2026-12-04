package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.PhotonSensorSizeGroup

/**
 * The MGC tuning coordinates and imaging settings selected at capture. A merged DNG carries the merge
 * output noise model, so re-measuring SNR from it yields the merged SNR; the sharpen curve is
 * indexed by the reference frame's SNR and the denoise curve by the merge output SNR.
 */
data class RawMgcTuningSnr(
    val sharpen: Float?,
    val denoise: Float?,
    val photonSensorSizeGroup: PhotonSensorSizeGroup? = null,
    val imagingTuningJson: String? = null,
    val sharpenAttenuationScale: Float? = null,
) {
    val isMergedCapture: Boolean
        get() = sharpen != null || denoise != null || photonSensorSizeGroup != null

    companion object {
        private const val SHARPEN_PROPERTY = "mgcSharpenTuningSnr"
        private const val DENOISE_PROPERTY = "mgcDenoiseTuningSnr"
        private const val SENSOR_SIZE_GROUP_PROPERTY = "photonSensorSizeGroup"
        private const val IMAGING_TUNING_PROPERTY = "photonRawImagingTuning"
        private const val SHARPEN_ATTENUATION_PROPERTY = "mgcSharpenAttenuationScale"
        private val CAPTURE_PROPERTIES = setOf(
            SHARPEN_PROPERTY,
            DENOISE_PROPERTY,
            SENSOR_SIZE_GROUP_PROPERTY,
            IMAGING_TUNING_PROPERTY,
            SHARPEN_ATTENUATION_PROPERTY,
        )

        internal fun preserveCaptureProperties(
            original: Map<String, String>,
            edited: Map<String, String>,
        ): Map<String, String> =
            (edited - CAPTURE_PROPERTIES) + original.filterKeys { it in CAPTURE_PROPERTIES }

        fun write(
            properties: Map<String, String>,
            sharpen: Float?,
            denoise: Float?,
            photonSensorSizeGroup: PhotonSensorSizeGroup? = null,
            imagingTuningJson: String? = null,
            sharpenAttenuationScale: Float? = null,
        ): Map<String, String> = properties.toMutableMap().apply {
            keys.removeAll(CAPTURE_PROPERTIES)
            sharpen?.takeIf { it.isFinite() && it >= 0f }?.let { put(SHARPEN_PROPERTY, it.toString()) }
            denoise?.takeIf { it.isFinite() && it >= 0f }?.let { put(DENOISE_PROPERTY, it.toString()) }
            photonSensorSizeGroup?.let { put(SENSOR_SIZE_GROUP_PROPERTY, it.name) }
            imagingTuningJson?.takeIf(String::isNotBlank)?.let { put(IMAGING_TUNING_PROPERTY, it) }
            sharpenAttenuationScale?.takeIf { it.isFinite() && it >= 0f }
                ?.let { put(SHARPEN_ATTENUATION_PROPERTY, it.toString()) }
        }

        fun read(properties: Map<String, String>): RawMgcTuningSnr? {
            fun value(key: String) = properties[key]?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
            val sharpen = value(SHARPEN_PROPERTY)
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
            )
        }
    }
}
