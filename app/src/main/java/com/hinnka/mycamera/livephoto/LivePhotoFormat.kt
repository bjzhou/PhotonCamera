package com.hinnka.mycamera.livephoto

import android.os.Build

enum class LivePhotoFormat {
    AUTO,
    GOOGLE;

    companion object {
        fun isSelectionSupported(manufacturer: String = Build.MANUFACTURER): Boolean =
            manufacturer.contains("vivo", ignoreCase = true) ||
                manufacturer.contains("huawei", ignoreCase = true) ||
                manufacturer.contains("honor", ignoreCase = true)
    }
}
