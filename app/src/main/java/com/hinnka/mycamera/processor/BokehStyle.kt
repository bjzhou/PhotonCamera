package com.hinnka.mycamera.processor

enum class BokehStyle(
    val persistedName: String,
) {
    DEFAULT("DEFAULT"),
    NATURAL("BUBBLE"),
    BUBBLE("SOAP_BUBBLE");

    companion object {
        fun fromPersistedName(value: String?): BokehStyle =
            entries.firstOrNull { it.persistedName.equals(value, ignoreCase = true) }
                ?: DEFAULT
    }
}
