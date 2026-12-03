package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.PhotonSensorSizeGroup

/**
 * The MGC tuning coordinates a merged capture was rendered with. A merged DNG carries the merge
 * output noise model, so re-measuring SNR from it yields the merged SNR; the sharpen curve is
 * indexed by the reference frame's SNR and the denoise curve by the merge output SNR, which only
 * the capture knows. Gallery metadata persists the SNRs and sensor-size group for later renders.
 */
data class RawMgcTuningSnr(
    val sharpen: Float?,
    val denoise: Float?,
    val photonSensorSizeGroup: PhotonSensorSizeGroup? = null,
) {
    companion object {
        private const val SHARPEN_PROPERTY = "mgcSharpenTuningSnr"
        private const val DENOISE_PROPERTY = "mgcDenoiseTuningSnr"
        private const val SENSOR_SIZE_GROUP_PROPERTY = "photonSensorSizeGroup"

        fun write(
            properties: Map<String, String>,
            sharpen: Float?,
            denoise: Float?,
            photonSensorSizeGroup: PhotonSensorSizeGroup? = null,
        ): Map<String, String> = properties.toMutableMap().apply {
            remove(SHARPEN_PROPERTY)
            remove(DENOISE_PROPERTY)
            remove(SENSOR_SIZE_GROUP_PROPERTY)
            sharpen?.takeIf { it.isFinite() && it >= 0f }?.let { put(SHARPEN_PROPERTY, it.toString()) }
            denoise?.takeIf { it.isFinite() && it >= 0f }?.let { put(DENOISE_PROPERTY, it.toString()) }
            photonSensorSizeGroup?.let { put(SENSOR_SIZE_GROUP_PROPERTY, it.name) }
        }

        fun read(properties: Map<String, String>): RawMgcTuningSnr? {
            fun value(key: String) = properties[key]?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
            val sharpen = value(SHARPEN_PROPERTY)
            val denoise = value(DENOISE_PROPERTY)
            val groupName = properties[SENSOR_SIZE_GROUP_PROPERTY]
            val group = PhotonSensorSizeGroup.entries.firstOrNull { it.name == groupName }
            if (sharpen == null && denoise == null && group == null) return null
            return RawMgcTuningSnr(sharpen, denoise, group)
        }
    }
}
