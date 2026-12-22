package com.hinnka.mycamera.frame

import android.location.Address
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 反向地理编码得到的结构化地点信息。
 */
data class LocationAddress(
    val country: String? = null,
    val province: String? = null,
    val city: String? = null,
    val district: String? = null,
    val commune: String? = null,
    val fallbackAddressLine: String? = null,
) {
    fun fieldValue(field: LocationPlaceField): String? = when (field) {
        LocationPlaceField.COUNTRY -> country
        LocationPlaceField.PROVINCE -> province
        LocationPlaceField.CITY -> city
        LocationPlaceField.DISTRICT -> district
        LocationPlaceField.COMMUNE -> commune
    }

    fun hasAnyField(): Boolean =
        country != null || province != null || city != null || district != null || commune != null || fallbackAddressLine != null

    companion object {
        fun fromAddress(address: Address): LocationAddress {
            val country = address.countryName.cleanPart()
            val province = address.adminArea.cleanPart()
            val locality = address.locality.cleanPart()
            val subAdminArea = address.subAdminArea.cleanPart()
            val subLocality = address.subLocality.cleanPart()
            val thoroughfare = address.thoroughfare.cleanPart()
            val addressLine = address.getAddressLine(0).cleanPart()

            val city = locality ?: subAdminArea
            val hasDistinctSubAdmin = subAdminArea != null &&
                !subAdminArea.equals(city, ignoreCase = true) &&
                !subAdminArea.equals(province, ignoreCase = true)

            val district: String?
            val commune: String?
            if (hasDistinctSubAdmin) {
                district = subAdminArea
                commune = subLocality ?: thoroughfare
            } else {
                district = subLocality
                commune = thoroughfare
            }

            return LocationAddress(
                country = country,
                province = province,
                city = city,
                district = district,
                commune = commune,
                fallbackAddressLine = addressLine,
            )
        }

        fun sample(locale: Locale = Locale.getDefault()): LocationAddress {
            return if (locale.language == Locale.CHINESE.language) {
                LocationAddress(
                    country = "中国",
                    province = "上海市",
                    city = "上海市",
                    district = "黄浦区",
                    commune = "外滩街道",
                )
            } else {
                LocationAddress(
                    country = "China",
                    province = "Shanghai",
                    city = "Shanghai",
                    district = "Huangpu",
                    commune = "Waitan",
                )
            }
        }

        private fun String?.cleanPart(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
    }
}

enum class LocationDisplayMode {
    PLACE_NAME,
    DMS_COORDINATES,
    DECIMAL_COORDINATES,
}

enum class LocationPlaceField(val serializedKey: String) {
    COUNTRY("country"),
    PROVINCE("province"),
    CITY("city"),
    DISTRICT("district"),
    COMMUNE("commune");

    companion object {
        val ALL_ORDERED: List<LocationPlaceField> = listOf(
            COUNTRY,
            PROVINCE,
            CITY,
            DISTRICT,
            COMMUNE,
        )

        val DEFAULT_FIELDS: Set<LocationPlaceField> = linkedSetOf(
            COUNTRY,
            PROVINCE,
            CITY,
            DISTRICT,
        )

        fun fromKey(key: String): LocationPlaceField? {
            val normalized = key.trim().lowercase(Locale.ROOT)
            return entries.firstOrNull { it.serializedKey == normalized }
        }
    }
}

sealed class LocationFormatSpec {
    abstract val mode: LocationDisplayMode
    abstract fun serialize(): String?

    data object DmsCoordinates : LocationFormatSpec() {
        override val mode: LocationDisplayMode = LocationDisplayMode.DMS_COORDINATES
        override fun serialize(): String = FrameLocationFormat.FORMAT_DMS
    }

    data object DecimalCoordinates : LocationFormatSpec() {
        override val mode: LocationDisplayMode = LocationDisplayMode.DECIMAL_COORDINATES
        override fun serialize(): String = FrameLocationFormat.FORMAT_DECIMAL
    }

    data class PlaceName(
        val fields: Set<LocationPlaceField> = LocationPlaceField.DEFAULT_FIELDS,
    ) : LocationFormatSpec() {
        override val mode: LocationDisplayMode = LocationDisplayMode.PLACE_NAME

        val normalizedFields: List<LocationPlaceField>
            get() = LocationPlaceField.ALL_ORDERED.filter { it in fields }

        override fun serialize(): String {
            val selected = normalizedFields.ifEmpty {
                LocationPlaceField.ALL_ORDERED.filter { it in LocationPlaceField.DEFAULT_FIELDS }
            }
            return FrameLocationFormat.FORMAT_PLACE_PREFIX +
                selected.joinToString(",") { it.serializedKey }
        }
    }
}

/**
 * 边框地点文本的格式解析与渲染格式化工具。
 *
 * 支持：
 * - [LocationFormatSpec.DmsCoordinates]：度分秒坐标，如 `11°33'43.6"N 104°55'41.5"E`
 * - [LocationFormatSpec.DecimalCoordinates]：完整十进制度坐标，如 `11.5621° N, 104.9282° E`
 * - [LocationFormatSpec.PlaceName]：可自由组合行政层级字段的地名
 */
object FrameLocationFormat {
    const val FORMAT_DMS = "dms"
    const val FORMAT_DECIMAL = "decimal"
    const val FORMAT_PLACE_PREFIX = "place:"

    private const val DECIMAL_PRECISION = 4
    private val EAST_ASIAN_LANGUAGES = setOf("zh", "ja", "ko")

    fun parse(rawFormat: String?): LocationFormatSpec {
        val trimmed = rawFormat?.trim()?.takeIf { it.isNotEmpty() }
            ?: return LocationFormatSpec.PlaceName()
        return when {
            trimmed.equals(FORMAT_DMS, ignoreCase = true) -> LocationFormatSpec.DmsCoordinates
            trimmed.equals(FORMAT_DECIMAL, ignoreCase = true) -> LocationFormatSpec.DecimalCoordinates
            trimmed.startsWith(FORMAT_PLACE_PREFIX, ignoreCase = true) -> {
                val parsedFields = trimmed
                    .substring(FORMAT_PLACE_PREFIX.length)
                    .split(',')
                    .mapNotNull { LocationPlaceField.fromKey(it) }
                    .toSet()
                if (parsedFields.isNotEmpty()) {
                    LocationFormatSpec.PlaceName(parsedFields)
                } else {
                    LocationFormatSpec.PlaceName()
                }
            }
            else -> LocationFormatSpec.PlaceName()
        }
    }

    fun requiresPlaceName(rawFormat: String?): Boolean =
        parse(rawFormat) is LocationFormatSpec.PlaceName

    fun format(
        rawFormat: String?,
        latitude: Double?,
        longitude: Double?,
        address: LocationAddress?,
        legacyLocation: String?,
        locale: Locale = Locale.getDefault(),
    ): String? {
        return format(
            spec = parse(rawFormat),
            latitude = latitude,
            longitude = longitude,
            address = address,
            legacyLocation = legacyLocation,
            locale = locale,
        )
    }

    fun format(
        spec: LocationFormatSpec,
        latitude: Double?,
        longitude: Double?,
        address: LocationAddress?,
        legacyLocation: String?,
        locale: Locale = Locale.getDefault(),
    ): String? {
        val validLat = latitude?.takeIf { it.isFinite() && it in -90.0..90.0 }
        val validLon = longitude?.takeIf { it.isFinite() && it in -180.0..180.0 }
        val fallbackLegacy = legacyLocation?.trim()?.takeIf { it.isNotEmpty() }

        return when (spec) {
            LocationFormatSpec.DmsCoordinates -> {
                if (validLat != null && validLon != null) {
                    formatDms(validLat, validLon)
                } else {
                    fallbackLegacy
                }
            }

            LocationFormatSpec.DecimalCoordinates -> {
                if (validLat != null && validLon != null) {
                    formatDecimal(validLat, validLon)
                } else {
                    fallbackLegacy
                }
            }

            is LocationFormatSpec.PlaceName -> {
                val formattedPlace = address?.let { formatPlaceName(it, spec.fields, locale) }
                formattedPlace
                    ?: fallbackLegacy
                    ?: if (validLat != null && validLon != null) {
                        formatDecimal(validLat, validLon)
                    } else {
                        null
                    }
            }
        }
    }

    fun formatDms(latitude: Double, longitude: Double): String {
        val latDms = formatSingleDms(latitude, positiveDir = "N", negativeDir = "S")
        val lonDms = formatSingleDms(longitude, positiveDir = "E", negativeDir = "W")
        return "$latDms $lonDms"
    }

    fun formatDecimal(latitude: Double, longitude: Double): String {
        val latDir = if (latitude >= 0.0) "N" else "S"
        val lonDir = if (longitude >= 0.0) "E" else "W"
        return String.format(
            Locale.US,
            "%.${DECIMAL_PRECISION}f\u00B0 %s, %.${DECIMAL_PRECISION}f\u00B0 %s",
            abs(latitude),
            latDir,
            abs(longitude),
            lonDir,
        )
    }

    private fun formatSingleDms(
        coordinate: Double,
        positiveDir: String,
        negativeDir: String,
    ): String {
        val direction = if (coordinate >= 0.0) positiveDir else negativeDir
        val totalTenthSeconds = (abs(coordinate) * 36000.0).roundToLong()
        val degrees = totalTenthSeconds / 36000L
        val minutes = (totalTenthSeconds % 36000L) / 600L
        val seconds = (totalTenthSeconds % 600L) / 10.0
        return String.format(
            Locale.US,
            "%d\u00B0%02d'%04.1f\"%s",
            degrees,
            minutes,
            seconds,
            direction,
        )
    }

    private fun formatPlaceName(
        address: LocationAddress,
        selectedFields: Set<LocationPlaceField>,
        locale: Locale,
    ): String? {
        val orderedFields = orderedFieldsForLocale(selectedFields, locale)
        val selectedText = joinDistinctParts(
            parts = orderedFields.mapNotNull { address.fieldValue(it) },
            locale = locale,
        )
        if (selectedText != null) return selectedText

        val fallbackFields = orderedFieldsForLocale(LocationPlaceField.DEFAULT_FIELDS, locale)
        val fallbackText = joinDistinctParts(
            parts = fallbackFields.mapNotNull { address.fieldValue(it) },
            locale = locale,
        )
        return fallbackText ?: address.fallbackAddressLine
    }

    private fun orderedFieldsForLocale(
        fields: Set<LocationPlaceField>,
        locale: Locale,
    ): List<LocationPlaceField> {
        val isEastAsian = locale.language in EAST_ASIAN_LANGUAGES
        val baseOrder = if (isEastAsian) {
            LocationPlaceField.ALL_ORDERED
        } else {
            LocationPlaceField.ALL_ORDERED.asReversed()
        }
        return baseOrder.filter { it in fields }
    }

    private fun joinDistinctParts(parts: List<String>, locale: Locale): String? {
        val distinct = parts
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(locale) }
        if (distinct.isEmpty()) return null
        val separator = if (locale.language in EAST_ASIAN_LANGUAGES) " " else ", "
        return distinct.joinToString(separator)
    }
}
