package com.hinnka.mycamera.raw

import com.hinnka.mycamera.camera.MeteringMode

/** Metering mode active at capture time, stored in [com.hinnka.mycamera.gallery.MediaMetadata.customProperties]. */
internal object RawCaptureMeteringModeMetadata {
    const val CAPTURE_PROPERTY_KEY = "captureRawMeteringMode"

    fun read(properties: Map<String, String>): MeteringMode? =
        properties[CAPTURE_PROPERTY_KEY]?.let { name ->
            MeteringMode.entries.firstOrNull { it.name == name }
        }

    fun write(
        properties: Map<String, String>,
        mode: MeteringMode,
    ): Map<String, String> = properties + (CAPTURE_PROPERTY_KEY to mode.name)
}
