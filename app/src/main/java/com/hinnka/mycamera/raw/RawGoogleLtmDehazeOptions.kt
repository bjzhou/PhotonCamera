package com.hinnka.mycamera.raw

data class RawGoogleLtmDehazeOptions(
    val dehazeEnabled: Boolean = false,
    val dhaEnabled: Boolean = false,
) {
    companion object {
        val DEFAULT = RawGoogleLtmDehazeOptions()
    }
}
