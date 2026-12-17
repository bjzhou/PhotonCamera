package com.hinnka.mycamera.raw

import com.hinnka.mycamera.utils.PLog
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Parses Adobe Camera Raw XMP Look Profiles (`crs:PresetType="Look"` or XMP containing
 * `dng_look_table` / `dng_rgb_table` / `ToneCurvePV2012` / `ConvertToGrayscale`) according to
 * `dng_sdk` big-table and tone-curve specifications.
 */
internal object XmpProfileParser {
    private const val TAG = "XmpProfileParser"
    private const val CRS_NS = "http://ns.adobe.com/camera-raw-settings/1.0/"
    private const val RDF_NS = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
    private const val MAX_XMP_FILE_BYTES = 8L * 1024L * 1024L

    fun isXmpFileName(pathOrName: String?): Boolean {
        return pathOrName?.endsWith(".xmp", ignoreCase = true) == true
    }

    fun isXmpBytes(bytes: ByteArray): Boolean {
        var index = 0
        // Skip UTF-8 BOM if present
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            index = 3
        }
        while (index < bytes.size && bytes[index].toInt().toChar().isWhitespace()) {
            index++
        }
        if (index >= bytes.size || bytes[index].toInt().toChar() != '<') {
            return false
        }
        val header = String(bytes, index, minOf(bytes.size - index, 512), Charsets.UTF_8)
        return header.contains("xmpmeta", ignoreCase = true) ||
            header.contains("rdf:RDF", ignoreCase = true)
    }

    fun parseName(file: File): String? {
        val doc = parseDocument(file) ?: return null
        val descriptions = extractDescriptions(doc)
        return resolveName(doc, descriptions)
    }

    fun parse(filePath: String): DcpProfile? {
        val file = File(filePath)
        val doc = parseDocument(file) ?: return null
        val descriptions = extractDescriptions(doc)
        if (descriptions.isEmpty()) {
            PLog.w(TAG, "No rdf:Description found in XMP profile: $filePath")
            return null
        }

        val profileName = resolveName(doc, descriptions)
            ?: file.nameWithoutExtension

        val lookTableId = findCrsAttribute(descriptions, "LookTable")?.trim()?.takeIf { it.isNotEmpty() }
        val rgbTableId = findCrsAttribute(descriptions, "RGBTable")?.trim()?.takeIf { it.isNotEmpty() }

        var lookTable: DcpHueSatMap? = null
        var lookTableMonochrome = false
        var rgbTable: DcpRgbTable? = null
        var rgbTableMonochrome = false

        if (lookTableId != null) {
            val encoded = findCrsAttribute(descriptions, "Table_$lookTableId")
                ?: findTableAttributeById(descriptions, lookTableId)
            if (encoded != null) {
                val decoded = decodeBigTable(encoded)
                if (decoded is DecodedBigTable.Look) {
                    lookTable = decoded.map
                    lookTableMonochrome = decoded.monochrome
                } else {
                    PLog.w(TAG, "crs:LookTable '$lookTableId' did not decode as dng_look_table in $filePath")
                }
            } else {
                PLog.w(TAG, "Missing crs:Table_$lookTableId data in $filePath")
            }
        }

        if (rgbTableId != null) {
            val encoded = findCrsAttribute(descriptions, "Table_$rgbTableId")
                ?: findTableAttributeById(descriptions, rgbTableId)
            if (encoded != null) {
                val decoded = decodeBigTable(encoded)
                if (decoded is DecodedBigTable.Rgb) {
                    rgbTable = decoded.table
                    rgbTableMonochrome = decoded.monochrome
                } else {
                    PLog.w(TAG, "crs:RGBTable '$rgbTableId' did not decode as dng_rgb_table in $filePath")
                }
            } else {
                PLog.w(TAG, "Missing crs:Table_$rgbTableId data in $filePath")
            }
        }

        // Handle XMP profiles carrying crs:RGBTables (sequence of table IDs) when single crs:RGBTable is absent.
        if (rgbTable == null) {
            val rgbTableIds = parseCrsSeqValues(doc, "RGBTables")
            for (tableId in rgbTableIds) {
                val encoded = findCrsAttribute(descriptions, "Table_$tableId")
                    ?: findTableAttributeById(descriptions, tableId)
                    ?: continue
                val decoded = decodeBigTable(encoded)
                if (decoded is DecodedBigTable.Rgb) {
                    rgbTable = decoded.table
                    rgbTableMonochrome = decoded.monochrome
                    break
                }
            }
        }

        val toneCurvePv2012 = parseToneCurvePv2012(doc, "ToneCurvePV2012")
        val toneCurvePv2012Red = parseToneCurvePv2012(doc, "ToneCurvePV2012Red")
        val toneCurvePv2012Green = parseToneCurvePv2012(doc, "ToneCurvePV2012Green")
        val toneCurvePv2012Blue = parseToneCurvePv2012(doc, "ToneCurvePV2012Blue")

        val convertToGrayscale =
            findCrsAttribute(descriptions, "ConvertToGrayscale").equals("true", ignoreCase = true) ||
                lookTableMonochrome ||
                rgbTableMonochrome

        val hasAnyDngSdkProfileOperation =
            lookTable != null ||
                rgbTable != null ||
                toneCurvePv2012 != null ||
                toneCurvePv2012Red != null ||
                toneCurvePv2012Green != null ||
                toneCurvePv2012Blue != null ||
                convertToGrayscale ||
                findCrsAttribute(descriptions, "PresetType").equals("Look", ignoreCase = true)

        if (!hasAnyDngSdkProfileOperation) {
            PLog.w(TAG, "XMP file contains no supported DNG Look profile data: $filePath")
            return null
        }

        return DcpProfile(
            profileName = profileName,
            calibrationIlluminant1 = 0,
            calibrationIlluminant2 = 0,
            baselineExposureOffset = 0f,
            defaultBlackRender = DcpDefaultBlackRender.Auto,
            supportsOverrange = false,
            colorMatrix1 = null,
            colorMatrix2 = null,
            forwardMatrix1 = null,
            forwardMatrix2 = null,
            hueSatDeltas1 = null,
            hueSatDeltas2 = null,
            lookTable = lookTable,
            toneCurve = null,
            rgbTable = rgbTable,
            toneCurvePv2012 = toneCurvePv2012,
            toneCurvePv2012Red = toneCurvePv2012Red,
            toneCurvePv2012Green = toneCurvePv2012Green,
            toneCurvePv2012Blue = toneCurvePv2012Blue,
            convertToGrayscale = convertToGrayscale,
        )
    }

    private sealed interface DecodedBigTable {
        data class Look(val map: DcpHueSatMap, val monochrome: Boolean) : DecodedBigTable
        data class Rgb(val table: DcpRgbTable, val monochrome: Boolean) : DecodedBigTable
    }

    private fun decodeBigTable(encoded: String): DecodedBigTable? {
        return runCatching {
            val json = DcpNativeBridge.decodeBigTableToJson(encoded)
            val root = JSONObject(json)
            when (root.optString("type")) {
                "lookTable" -> {
                    val values = root.optJSONArray("values")?.toFloatArray() ?: return null
                    val map = DcpHueSatMap(
                        hueDivisions = root.optInt("hueDivisions"),
                        satDivisions = root.optInt("satDivisions"),
                        valueDivisions = root.optInt("valueDivisions"),
                        values = values,
                        encoding = root.optInt("encoding", DcpHueSatMap.ENCODING_LINEAR),
                    )
                    if (!map.isValid) return null
                    DecodedBigTable.Look(
                        map = map,
                        monochrome = root.optBoolean("monochrome", false),
                    )
                }
                "rgbTable" -> {
                    val samplesArray = root.optJSONArray("samples") ?: return null
                    val samples = FloatArray(samplesArray.length()) { index ->
                        (samplesArray.optInt(index, 0) / 65535f).coerceIn(0f, 1f)
                    }
                    val table = DcpRgbTable(
                        dimensions = root.optInt("dimensions"),
                        divisions = root.optInt("divisions"),
                        primaries = root.optInt("primaries", DcpRgbTable.PRIMARIES_SRGB),
                        gamma = root.optInt("gamma", DcpRgbTable.GAMMA_SRGB),
                        gamut = root.optInt("gamut", DcpRgbTable.GAMUT_CLIP),
                        samples = samples,
                        monochrome = root.optBoolean("monochrome", false),
                    )
                    if (!table.isValid) return null
                    DecodedBigTable.Rgb(
                        table = table,
                        monochrome = table.monochrome,
                    )
                }
                else -> null
            }
        }.onFailure { error ->
            PLog.e(TAG, "Failed to decode DNG big table via dng_sdk", error)
        }.getOrNull()
    }

    private fun parseDocument(file: File): Document? {
        if (!file.exists() || !file.canRead()) {
            PLog.e(TAG, "XMP profile file not readable: ${file.absolutePath}")
            return null
        }
        if (file.length() <= 0L || file.length() > MAX_XMP_FILE_BYTES) {
            PLog.e(TAG, "XMP profile file size out of bounds (${file.length()}): ${file.absolutePath}")
            return null
        }
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrElse {
            PLog.e(TAG, "Failed to read XMP profile: ${file.absolutePath}", it)
            return null
        }
        if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) {
            PLog.w(TAG, "Rejected XMP containing DOCTYPE/ENTITY: ${file.absolutePath}")
            return null
        }
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
            }
            val builder = factory.newDocumentBuilder().apply {
                setEntityResolver { _, _ -> InputSource(StringReader("")) }
            }
            builder.parse(InputSource(StringReader(text)))
        }.onFailure { error ->
            PLog.e(TAG, "Failed to parse XMP XML: ${file.absolutePath}", error)
        }.getOrNull()
    }

    private fun extractDescriptions(doc: Document): List<Element> {
        val nodes = doc.getElementsByTagNameNS(RDF_NS, "Description")
        return buildList(nodes.length) {
            for (index in 0 until nodes.length) {
                (nodes.item(index) as? Element)?.let(::add)
            }
        }
    }

    private fun resolveName(doc: Document, descriptions: List<Element>): String? {
        for (desc in descriptions) {
            for (attr in listOf("Name", "LookName")) {
                val value = getCrsAttribute(desc, attr)?.trim()
                if (!value.isNullOrEmpty()) return value
            }
        }
        val nameElements = doc.getElementsByTagNameNS(CRS_NS, "Name")
        for (index in 0 until nameElements.length) {
            val element = nameElements.item(index) as? Element ?: continue
            val liNodes = element.getElementsByTagNameNS(RDF_NS, "li")
            if (liNodes.length > 0) {
                for (liIndex in 0 until liNodes.length) {
                    val liText = liNodes.item(liIndex).textContent?.trim()
                    if (!liText.isNullOrEmpty()) return liText
                }
            }
            val directText = element.textContent?.trim()
            if (!directText.isNullOrEmpty()) return directText
        }
        return null
    }

    private fun findCrsAttribute(descriptions: List<Element>, localName: String): String? {
        for (desc in descriptions) {
            val value = getCrsAttribute(desc, localName)
            if (value != null) return value
        }
        return null
    }

    private fun getCrsAttribute(element: Element, localName: String): String? {
        if (element.hasAttributeNS(CRS_NS, localName)) {
            return element.getAttributeNS(CRS_NS, localName)
        }
        if (element.hasAttribute("crs:$localName")) {
            return element.getAttribute("crs:$localName")
        }
        return null
    }

    private fun findTableAttributeById(descriptions: List<Element>, tableId: String): String? {
        val target = "Table_$tableId"
        for (desc in descriptions) {
            val attrs = desc.attributes
            for (index in 0 until attrs.length) {
                val attr = attrs.item(index)
                if (attr.localName.equals(target, ignoreCase = true) ||
                    attr.nodeName.equals("crs:$target", ignoreCase = true)
                ) {
                    return attr.nodeValue
                }
            }
        }
        return null
    }

    private fun parseCrsSeqValues(doc: Document, localName: String): List<String> {
        val elements = doc.getElementsByTagNameNS(CRS_NS, localName)
        if (elements.length == 0) return emptyList()
        val element = elements.item(0) as? Element ?: return emptyList()
        val items = element.getElementsByTagNameNS(RDF_NS, "li")
        return buildList(items.length) {
            for (index in 0 until items.length) {
                val value = items.item(index).textContent?.trim()
                if (!value.isNullOrEmpty()) add(value)
            }
        }
    }

    private fun parseToneCurvePv2012(doc: Document, localName: String): DcpToneCurve? {
        val rawItems = parseCrsSeqValues(doc, localName)
        if (rawItems.size < 2) return null
        val coords = ArrayList<Float>(rawItems.size * 2)
        for (item in rawItems) {
            val parts = item.split(',')
            if (parts.size != 2) return null
            val x = parts[0].trim().toFloatOrNull() ?: return null
            val y = parts[1].trim().toFloatOrNull() ?: return null
            coords.add((x / 255f).coerceIn(0f, 1f))
            coords.add((y / 255f).coerceIn(0f, 1f))
        }
        val curve = DcpToneCurve(coords.toFloatArray())
        return curve.takeIf { it.isValid && !it.isIdentity }
    }

    private fun JSONArray.toFloatArray(): FloatArray {
        return FloatArray(length()) { index -> optDouble(index).toFloat() }
    }
}
