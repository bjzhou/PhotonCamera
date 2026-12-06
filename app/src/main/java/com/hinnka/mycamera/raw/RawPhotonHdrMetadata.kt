package com.hinnka.mycamera.raw

/** Captured exposure gains shared by gallery metadata and embedded Photon XMP. */
internal object RawPhotonHdrMetadata {
    private const val PROPERTY = "photonHdrNetRatio"
    private const val CONTRACT_PROPERTY = "photonHdrNetRatioContract"
    private const val CURRENT_CONTRACT = "scene_exposure_ratio"
    private const val SHORT_GAIN_PROPERTY = "photonHdrNetSourceToShortGain"
    private const val SHORT_GAIN_CONTRACT_PROPERTY = "photonHdrNetSourceToShortGainContract"
    private const val CURRENT_SHORT_GAIN_CONTRACT = "scene_exposure_source_to_short"
    private const val LEGACY_SHORT_GAIN_CONTRACT = "mgc_fast_moments_v25_final_short_v1"
    private const val SOLVER = "classic_histogram"
    private const val SOLVER_FIELD = "sceneExposureSolver"
    private const val SUMMARY_HEADER = "PhotonCamera RAW AE SummaryText v1"

    fun read(properties: Map<String, String>): Float? = properties[PROPERTY]
        ?.toFloatOrNull()
        ?.takeIf { it.isFinite() && it >= 1f }

    fun readFinalShortGain(properties: Map<String, String>): Float? {
        val contract = properties[SHORT_GAIN_CONTRACT_PROPERTY]
        if (contract != CURRENT_SHORT_GAIN_CONTRACT && contract != LEGACY_SHORT_GAIN_CONTRACT) return null
        return properties[SHORT_GAIN_PROPERTY]
            ?.toFloatOrNull()
            ?.takeIf { it.isFinite() && it > 0f }
    }

    fun write(
        properties: Map<String, String>,
        hdrRatio: Float?,
        finalShortGain: Float? = null,
    ): Map<String, String> {
        return write(properties, hdrRatio, finalShortGain, CURRENT_SHORT_GAIN_CONTRACT)
    }

    fun hasCurrentExposure(properties: Map<String, String>): Boolean =
        properties[SHORT_GAIN_CONTRACT_PROPERTY] == CURRENT_SHORT_GAIN_CONTRACT &&
            readFinalShortGain(properties) != null && read(properties) != null

    private fun write(
        properties: Map<String, String>,
        hdrRatio: Float?,
        finalShortGain: Float?,
        shortGainContract: String,
    ): Map<String, String> {
        val validRatio = hdrRatio?.takeIf { it.isFinite() && it >= 1f } ?: return properties
        val validShortGain = finalShortGain?.takeIf { it.isFinite() && it > 0f }
        var result = properties + mapOf(
            PROPERTY to validRatio.toString(),
            CONTRACT_PROPERTY to CURRENT_CONTRACT,
        )
        if (validShortGain != null) {
            result += mapOf(
                SHORT_GAIN_PROPERTY to validShortGain.toString(),
                SHORT_GAIN_CONTRACT_PROPERTY to shortGainContract,
            )
        }
        return result
    }

    fun captureSummary(shortGain: Float, hdrRatio: Float, reference: RawCaptureCfaMeter?): String = buildString {
        appendLine(SUMMARY_HEADER)
        appendLine("hdrNetExposureTarget=GPU_AE")
        appendLine("$SOLVER_FIELD=$SOLVER")
        appendLine("hdrNetFinalShortGain=$shortGain")
        appendLine("hdrNetFinalLongGain=${shortGain * hdrRatio}")
        appendLine("hdrNetFinalHdrRatio=$hdrRatio")
        if (reference != null) {
            appendLine("referenceExposureTimeNs=${reference.metadata.shutterSpeed}")
            appendLine("referenceSensitivityIso=${reference.metadata.iso}")
            appendLine("referenceAperture=${reference.metadata.aperture}")
        }
    }.trimEnd()

    data class SavedExposure(
        val shortGain: Float,
        val hdrRatio: Float,
        val usesCurrentSolver: Boolean,
        val referenceShutterNs: Long?,
        val referenceIso: Int?,
        val referenceAperture: Float?,
    ) {
        fun withReferenceExposure(metadata: RawMetadata): RawMetadata {
            val shutter = referenceShutterNs ?: return metadata
            val iso = referenceIso ?: return metadata
            val aperture = referenceAperture ?: return metadata
            return metadata.copy(shutterSpeed = shutter, iso = iso, aperture = aperture)
        }
    }

    fun readSummary(summary: String?): SavedExposure? {
        if (summary == null || summary.length > 256 * 1024 ||
            summary.lineSequence().firstOrNull()?.trim() != SUMMARY_HEADER
        ) return null
        val fields = mutableMapOf<String, String>()
        for (line in summary.lineSequence()) {
            val separator = line.indexOf('=')
            if (separator <= 0) continue
            val key = line.substring(0, separator).trim()
            if (fields.put(key, line.substring(separator + 1).trim()) != null) return null
        }
        val shortGain = (fields["hdrNetFinalShortGain"] ?: fields["finalShortGain"])
            ?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return null
        val ratio = (fields["hdrNetFinalHdrRatio"] ?: fields["finalHdrRatio"])
            ?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 1f } ?: return null
        return SavedExposure(
            shortGain, ratio, fields[SOLVER_FIELD] == SOLVER,
            fields["referenceExposureTimeNs"]?.toLongOrNull()?.takeIf { it > 0L },
            fields["referenceSensitivityIso"]?.toIntOrNull()?.takeIf { it > 0 },
            fields["referenceAperture"]?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f },
        )
    }

    /** Only called for an imported DNG containing a valid embedded Photon PGTM. */
    fun restoreFromSummary(properties: Map<String, String>, summary: String?): Map<String, String> {
        val saved = readSummary(summary) ?: return properties
        val contract = if (saved.usesCurrentSolver) CURRENT_SHORT_GAIN_CONTRACT else LEGACY_SHORT_GAIN_CONTRACT
        return write(properties, saved.hdrRatio, saved.shortGain, contract)
    }
}
