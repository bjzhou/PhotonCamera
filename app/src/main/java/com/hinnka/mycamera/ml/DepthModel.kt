package com.hinnka.mycamera.ml

/** The depth models that can be selected for lens blur. */
enum class DepthModel(
    val persistedName: String,
    internal val sizeBytes: Long,
    internal val sha256: String,
) {
    DEPTH_ANYTHING_V3(
        "DEPTH_ANYTHING_V3",
        55_035_456L,
        "e170369a72ba1bba7486a4d2de555639fccd0595a9bb5b5349f7733ed4aebd1f",
    ),
    APPLE_DEPTH_PRO_2(
        "APPLE_DEPTH_PRO_2",
        194_392_512L,
        "e911b112536ab55e6e53ed5c35cef8247907f578397cf66dfc0077fa81249441",
    );

    val modelId: Long = sha256.substring(0, 16).toULong(16).toLong()

    companion object {
        fun fromPersistedName(value: String?): DepthModel =
            entries.firstOrNull { it.persistedName == value } ?: DEPTH_ANYTHING_V3
    }
}
