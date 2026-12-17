package com.hinnka.mycamera.raw

/**
 * Identifies the semantic owner of the scene-linear local gain map bound during RAW development.
 *
 * Per DNG SDK (`dng_render.cpp`), `ProfileGainTableMap` (PGTM) belongs to a DNG Profile and runs
 * after `HueSatMap` in the `Standard` engine. Dynamic Range Optimization (DRO: Google LTM,
 * Qualcomm ADRC, HDRNet) is an independent, engine-agnostic local tone stage that runs before
 * Profile color transforms and automatically yields when a selected Profile carries its own PGTM.
 */
internal enum class RawGainStageOwner {
    NONE,
    DRO_LOCAL_TONE,
    PROFILE_PGTM,
}

internal data class RawActiveGainMap(
    val owner: RawGainStageOwner,
    val map: DngProfileGainTableMap?,
    val replayedPhotonProfile: Boolean = false,
) {
    val isActive: Boolean
        get() = owner != RawGainStageOwner.NONE && map?.isValid == true

    val isDro: Boolean
        get() = owner == RawGainStageOwner.DRO_LOCAL_TONE && map?.isValid == true

    val isProfilePgtm: Boolean
        get() = owner == RawGainStageOwner.PROFILE_PGTM && map?.isValid == true

    companion object {
        val NONE = RawActiveGainMap(RawGainStageOwner.NONE, null)
    }
}
