package com.hinnka.mycamera.raw

data class RawGoogleLtmDehazeOptions(
    val dehazeEnabled: Boolean = true,
    val dhaEnabled: Boolean = true,
) {
    companion object {
        val DEFAULT = RawGoogleLtmDehazeOptions()
    }
}
