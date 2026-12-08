package com.hinnka.mycamera.ml

import java.security.MessageDigest

enum class DepthOutputType(internal val persistedName: String) {
    DEPTH("depth"),
    INVERSE_DEPTH("inverse_depth"),
}

/** The sources of subject separation that can be selected for lens blur. */
sealed class DepthModel {
    abstract val persistedName: String
    abstract val modelId: Long

    object PORTRAIT_MATTE : DepthModel() {
        override val persistedName = "PORTRAIT_MATTE"
        override val modelId = 0L

        override fun toString(): String = persistedName
    }

    sealed class Estimator : DepthModel() {
        abstract val outputType: DepthOutputType
        internal abstract val sha256: String
    }

    sealed class BuiltIn(
        override val persistedName: String,
        internal val sizeBytes: Long,
        override val sha256: String,
        override val outputType: DepthOutputType,
    ) : Estimator() {
        override val modelId: Long = sha256.substring(0, 16).toULong(16).toLong()

        override fun toString(): String = persistedName
    }

    object DEPTH_ANYTHING_V3 : BuiltIn(
        "DEPTH_ANYTHING_V3",
        55_035_456L,
        "e170369a72ba1bba7486a4d2de555639fccd0595a9bb5b5349f7733ed4aebd1f",
        DepthOutputType.DEPTH,
    )

    object APPLE_DEPTH_PRO_2 : BuiltIn(
        "APPLE_DEPTH_PRO_2",
        194_392_512L,
        "e911b112536ab55e6e53ed5c35cef8247907f578397cf66dfc0077fa81249441",
        DepthOutputType.INVERSE_DEPTH,
    )

    class Imported internal constructor(
        override val sha256: String,
        override val outputType: DepthOutputType,
        val displayName: String,
    ) : Estimator() {
        init {
            require(SHA256_PATTERN.matches(sha256) && displayName.isNotBlank())
        }

        val cacheKey = "$sha256-${outputType.persistedName}"
        override val persistedName = "$IMPORTED_PREFIX:${outputType.persistedName}:$sha256:$displayName"
        override val modelId: Long = MessageDigest.getInstance("SHA-256")
            .digest(cacheKey.toByteArray(Charsets.US_ASCII))
            .take(Long.SIZE_BYTES)
            .fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 0xff) }

        override fun equals(other: Any?): Boolean = other is Imported && cacheKey == other.cacheKey
        override fun hashCode(): Int = cacheKey.hashCode()
        override fun toString(): String = cacheKey
    }

    companion object {
        private const val IMPORTED_PREFIX = "imported"
        private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
        val builtIns: List<BuiltIn> by lazy { listOf(DEPTH_ANYTHING_V3, APPLE_DEPTH_PRO_2) }

        fun fromPersistedName(value: String?): DepthModel =
            if (value == PORTRAIT_MATTE.persistedName) PORTRAIT_MATTE
            else builtIns.firstOrNull { it.persistedName == value }
                ?: value?.let(::parseImported)
                ?: DEPTH_ANYTHING_V3

        internal fun parseImported(value: String): Imported? {
            if (!value.startsWith("$IMPORTED_PREFIX:")) return null
            val fields = value.split(':', limit = 4)
            if (fields.size != 4 || !SHA256_PATTERN.matches(fields[2]) || fields[3].isBlank()) return null
            val outputType = DepthOutputType.entries.firstOrNull { it.persistedName == fields[1] } ?: return null
            return Imported(fields[2], outputType, fields[3])
        }
    }
}
