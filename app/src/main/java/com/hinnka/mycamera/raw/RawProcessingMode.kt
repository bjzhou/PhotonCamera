package com.hinnka.mycamera.raw

/**
 * Professional-mode RAW capture and processing strategy.
 *
 * - [HIGH_QUALITY]: Multi-frame RAW burst alignment and Sabre fusion (minimum 2 frames).
 * - [FAST]: Single-frame RAW capture and development.
 */
enum class RawProcessingMode {
    HIGH_QUALITY,
    FAST;

    val isMultiFrame: Boolean
        get() = this == HIGH_QUALITY

    val isSingleFrame: Boolean
        get() = this == FAST

    companion object {
        val DEFAULT: RawProcessingMode = HIGH_QUALITY

        fun fromName(name: String?): RawProcessingMode =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
