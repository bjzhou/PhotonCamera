package com.hinnka.mycamera.lut

import com.hinnka.mycamera.color.TransferCurve
import com.hinnka.mycamera.raw.ColorSpace
import com.hinnka.mycamera.raw.DcpRgbTable
import com.hinnka.mycamera.raw.DcpToneCurve
import com.hinnka.mycamera.raw.RawToneMappingGl
import com.hinnka.mycamera.utils.PLog
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

object XmpLutParser {

    private const val TAG = "XmpLutParser"
    private const val CRS_NS = "http://ns.adobe.com/camera-raw-settings/1.0/"
    private const val RDF_NS = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
    private const val BTT_RGB_TABLE = 1
    private const val RGB_TABLE_VERSION = 1
    private const val MAGIC_PLUT = 0x54554C50 // 'PLUT' in Little Endian
    private const val DEFAULT_BAKED_LUT_SIZE = 33
    private const val MAX_PLUT_SIZE = 65
    private const val CURVE_LUT_SAMPLES = DcpToneCurve.DEFAULT_SAMPLE_COUNT
    private const val MAX_XMP_BYTES = 16 * 1024 * 1024

    private val MEDIUM_CONTRAST_POINTS = floatArrayOf(
        0f / 255f, 0f / 255f,
        32f / 255f, 22f / 255f,
        64f / 255f, 56f / 255f,
        128f / 255f, 128f / 255f,
        192f / 255f, 196f / 255f,
        255f / 255f, 255f / 255f,
    )

    private val STRONG_CONTRAST_POINTS = floatArrayOf(
        0f / 255f, 0f / 255f,
        32f / 255f, 16f / 255f,
        64f / 255f, 50f / 255f,
        128f / 255f, 128f / 255f,
        192f / 255f, 202f / 255f,
        255f / 255f, 255f / 255f,
    )

    private val DECODE_TABLE = IntArray(256) { -1 }.apply {
        val encodeTable = "0123456789" +
                "abcdefghij" +
                "klmnopqrst" +
                "uvwxyzABCD" +
                "EFGHIJKLMN" +
                "OPQRSTUVWX" +
                "YZ.-:+=^!/" +
                "*?`'|()[]{" +
                "}@%$#"
        for (i in encodeTable.indices) {
            this[encodeTable[i].code] = i
        }
    }

    private data class DecodedRgbTable(
        val dimensions: Int,
        val divisions: Int,
        val samples: ShortArray,
        val primaries: Int = DcpRgbTable.PRIMARIES_SRGB,
        val gamma: Int = DcpRgbTable.GAMMA_SRGB,
    )

    private data class ParametricToneCurve(
        val shadows: Float,
        val darks: Float,
        val lights: Float,
        val highlights: Float,
        val shadowSplit: Float,
        val midtoneSplit: Float,
        val highlightSplit: Float,
    ) {
        val isIdentity: Boolean
            get() = abs(shadows) < 1e-4f &&
                abs(darks) < 1e-4f &&
                abs(lights) < 1e-4f &&
                abs(highlights) < 1e-4f

        fun evaluate(x: Float): Float {
            val v = x.coerceIn(0f, 1f)
            if (isIdentity) return v

            val t1 = (shadowSplit / 100f).coerceIn(0.05f, 0.70f)
            val t2 = (midtoneSplit / 100f).coerceIn(max(t1 + 0.05f, 0.15f), 0.85f)
            val t3 = (highlightSplit / 100f).coerceIn(max(t2 + 0.05f, 0.30f), 0.95f)

            val delta =
                (shadows / 100f) * 0.15f * bellWeight(v, 0f, t1 * 0.5f, t2) +
                (darks / 100f) * 0.20f * bellWeight(v, 0f, (t1 + t2) * 0.5f, t3) +
                (lights / 100f) * 0.20f * bellWeight(v, t1, (t2 + t3) * 0.5f, 1f) +
                (highlights / 100f) * 0.15f * bellWeight(v, t2, (t3 + 1f) * 0.5f, 1f)

            return (v + delta).coerceIn(0f, 1f)
        }

        private fun bellWeight(x: Float, low: Float, peak: Float, high: Float): Float {
            if (x <= low || x >= high) return 0f
            val t = if (x <= peak) {
                val denom = peak - low
                if (denom <= 1e-6f) 0f else (x - low) / denom
            } else {
                val denom = high - peak
                if (denom <= 1e-6f) 0f else (high - x) / denom
            }.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
    }

    private data class ParsedToneCurves(
        val masterSrgbLut: FloatArray?,
        val redLut: FloatArray?,
        val greenLut: FloatArray?,
        val blueLut: FloatArray?,
    ) {
        val hasAny: Boolean
            get() = masterSrgbLut != null || redLut != null || greenLut != null || blueLut != null
    }

    fun parseName(inputStream: InputStream): String? {
        return try {
            val doc = parseDocument(inputStream) ?: return null
            val descriptions = extractDescriptions(doc)

            for (desc in descriptions) {
                for (attr in listOf("Name", "LookName")) {
                    val value = getCrsAttribute(desc, attr)?.trim()
                        ?: desc.getAttribute(attr).takeIf { desc.hasAttribute(attr) }?.trim()
                    if (!value.isNullOrEmpty()) {
                        return value
                    }
                }
            }

            resolveElementText(doc, "Name")
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to parse Name from XMP", e)
            null
        }
    }

    fun parse(
        inputStream: InputStream,
        outputStream: OutputStream,
        colorSpace: ColorSpace = ColorSpace.SRGB,
        curve: TransferCurve = TransferCurve.SRGB
    ): Boolean {
        val doc = parseDocument(inputStream) ?: return false
        val descriptions = extractDescriptions(doc)
        if (descriptions.isEmpty()) {
            return false
        }

        val rgbTable = parseRgbTableFromDocument(doc, descriptions)
        val toneCurves = parseToneCurves(doc, descriptions)
        val convertToGrayscale = findCrsAttribute(descriptions, "ConvertToGrayscale")
            .equals("true", ignoreCase = true)

        if (rgbTable == null && !toneCurves.hasAny && !convertToGrayscale) {
            return false
        }

        val applyTableColorAdaptation = colorSpace == ColorSpace.SRGB && curve == TransferCurve.SRGB
        val needsColorAdaptation = rgbTable != null &&
            applyTableColorAdaptation &&
            (rgbTable.primaries != DcpRgbTable.PRIMARIES_SRGB || rgbTable.gamma != DcpRgbTable.GAMMA_SRGB)

        val lutData = if (
            rgbTable != null &&
            rgbTable.dimensions == 3 &&
            !toneCurves.hasAny &&
            !convertToGrayscale &&
            !needsColorAdaptation
        ) {
            val raw3d = LutData(rgbTable.divisions, rgbTable.samples)
            if (raw3d.divisions > MAX_PLUT_SIZE) {
                resampleSize(raw3d, DEFAULT_BAKED_LUT_SIZE)
            } else {
                raw3d
            }
        } else {
            val targetSize = when {
                rgbTable == null || rgbTable.dimensions != 3 -> DEFAULT_BAKED_LUT_SIZE
                rgbTable.divisions > MAX_PLUT_SIZE -> DEFAULT_BAKED_LUT_SIZE
                toneCurves.hasAny -> max(rgbTable.divisions, DEFAULT_BAKED_LUT_SIZE)
                else -> rgbTable.divisions
            }
            bakeLut(
                targetSize = targetSize,
                rgbTable = rgbTable,
                toneCurves = toneCurves,
                convertToGrayscale = convertToGrayscale,
                applyTableColorAdaptation = applyTableColorAdaptation,
            )
        }

        return writePlutFile(outputStream, lutData, colorSpace, curve)
    }

    private fun parseDocument(inputStream: InputStream): Document? {
        val bytes = readBoundedBytes(inputStream) ?: return null
        if (bytes.isEmpty()) return null

        val text = String(bytes, Charsets.UTF_8)
        if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) {
            PLog.w(TAG, "Rejected XMP containing DOCTYPE/ENTITY")
            return null
        }

        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
        }
        val builder = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> InputSource(StringReader("")) }
        }
        return builder.parse(InputSource(StringReader(text)))
    }

    private fun readBoundedBytes(inputStream: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = inputStream.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_XMP_BYTES) {
                PLog.w(TAG, "XMP file exceeds maximum supported size ($MAX_XMP_BYTES bytes)")
                return null
            }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun extractDescriptions(doc: Document): List<Element> {
        val nodes = doc.getElementsByTagNameNS(RDF_NS, "Description")
        return buildList(nodes.length) {
            for (i in 0 until nodes.length) {
                (nodes.item(i) as? Element)?.let(::add)
            }
        }
    }

    private fun resolveElementText(doc: Document, localName: String): String? {
        val elements = findCrsElements(doc, localName)
        for (element in elements) {
            val liNodes = element.getElementsByTagNameNS(RDF_NS, "li")
            for (liIndex in 0 until liNodes.length) {
                val liText = liNodes.item(liIndex).textContent?.trim()
                if (!liText.isNullOrEmpty()) return liText
            }
            val directText = element.textContent?.trim()
            if (!directText.isNullOrEmpty()) return directText
        }
        return null
    }

    private fun findCrsElements(doc: Document, localName: String): List<Element> {
        val nsNodes = doc.getElementsByTagNameNS(CRS_NS, localName)
        if (nsNodes.length > 0) {
            return buildList(nsNodes.length) {
                for (i in 0 until nsNodes.length) {
                    (nsNodes.item(i) as? Element)?.let(::add)
                }
            }
        }
        val prefixedNodes = doc.getElementsByTagName("crs:$localName")
        return buildList(prefixedNodes.length) {
            for (i in 0 until prefixedNodes.length) {
                (prefixedNodes.item(i) as? Element)?.let(::add)
            }
        }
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
            val direct = getCrsAttribute(desc, target)
            if (!direct.isNullOrBlank()) return direct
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

    private fun parseRgbTableFromDocument(doc: Document, descriptions: List<Element>): DecodedRgbTable? {
        // 1. Explicit crs:RGBTable attribute
        val rgbTableId = findCrsAttribute(descriptions, "RGBTable")?.trim()?.takeIf { it.isNotEmpty() }
        if (rgbTableId != null) {
            val encoded = findTableAttributeById(descriptions, rgbTableId)
            if (encoded != null) {
                decodeRgbTable(encoded)?.let { return it }
            }
        }

        // 2. crs:RGBTables sequence
        for (element in findCrsElements(doc, "RGBTables")) {
            val items = extractSeqItems(element)
            for (tableId in items) {
                val encoded = findTableAttributeById(descriptions, tableId) ?: continue
                decodeRgbTable(encoded)?.let { return it }
            }
        }

        // 3. Fallback: scan crs:Table_* attributes and accept only valid RGB tables (skip LookTables)
        for (desc in descriptions) {
            val attrs = desc.attributes
            for (j in 0 until attrs.length) {
                val attr = attrs.item(j)
                val isTableAttr = attr.localName?.startsWith("Table_") == true ||
                    attr.nodeName.startsWith("crs:Table_")
                if (isTableAttr) {
                    decodeRgbTable(attr.nodeValue)?.let { return it }
                }
            }
        }
        return null
    }

    private fun decodeRgbTable(encoded: String): DecodedRgbTable? {
        return try {
            val decodedData = decodeBase85(encoded)
            if (decodedData.size < 8) return null
            val decompressedData = decompress(decodedData)
            parseRgbTableData(decompressedData)
        } catch (e: Exception) {
            PLog.w(TAG, "Skipping non-RGB or unreadable XMP table: ${e.message}")
            null
        }
    }

    private fun parseToneCurves(doc: Document, descriptions: List<Element>): ParsedToneCurves {
        val parametric = parseParametricToneCurve(descriptions)

        var masterPointCurves = parsePointCurves(doc, "ToneCurvePV2012")
        if (masterPointCurves.isEmpty()) {
            masterPointCurves = parsePointCurves(doc, "ToneCurve")
        }
        if (masterPointCurves.isEmpty()) {
            val namedCurve = parseNamedToneCurve(descriptions)
            if (namedCurve != null) {
                masterPointCurves = listOf(namedCurve)
            }
        }

        val masterSrgbLut = composeMasterSrgbLut(parametric, masterPointCurves)
        val redLut = composeChannelLut(parsePointCurves(doc, "ToneCurvePV2012Red"))
        val greenLut = composeChannelLut(parsePointCurves(doc, "ToneCurvePV2012Green"))
        val blueLut = composeChannelLut(parsePointCurves(doc, "ToneCurvePV2012Blue"))

        return ParsedToneCurves(
            masterSrgbLut = masterSrgbLut,
            redLut = redLut,
            greenLut = greenLut,
            blueLut = blueLut,
        )
    }

    private fun parseParametricToneCurve(descriptions: List<Element>): ParametricToneCurve? {
        val shadows = findCrsAttribute(descriptions, "ParametricShadows")?.trim()?.toFloatOrNull() ?: 0f
        val darks = findCrsAttribute(descriptions, "ParametricDarks")?.trim()?.toFloatOrNull() ?: 0f
        val lights = findCrsAttribute(descriptions, "ParametricLights")?.trim()?.toFloatOrNull() ?: 0f
        val highlights = findCrsAttribute(descriptions, "ParametricHighlights")?.trim()?.toFloatOrNull() ?: 0f

        val curve = ParametricToneCurve(
            shadows = shadows.coerceIn(-100f, 100f),
            darks = darks.coerceIn(-100f, 100f),
            lights = lights.coerceIn(-100f, 100f),
            highlights = highlights.coerceIn(-100f, 100f),
            shadowSplit = findCrsAttribute(descriptions, "ParametricShadowSplit")?.trim()?.toFloatOrNull() ?: 25f,
            midtoneSplit = findCrsAttribute(descriptions, "ParametricMidtoneSplit")?.trim()?.toFloatOrNull() ?: 50f,
            highlightSplit = findCrsAttribute(descriptions, "ParametricHighlightSplit")?.trim()?.toFloatOrNull() ?: 75f,
        )
        return curve.takeIf { !it.isIdentity }
    }

    private fun parseNamedToneCurve(descriptions: List<Element>): DcpToneCurve? {
        val curveName = findCrsAttribute(descriptions, "ToneCurveName2012")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: findCrsAttribute(descriptions, "ToneCurveName")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        return when {
            curveName.equals("Medium Contrast", ignoreCase = true) -> DcpToneCurve(MEDIUM_CONTRAST_POINTS)
            curveName.equals("Strong Contrast", ignoreCase = true) -> DcpToneCurve(STRONG_CONTRAST_POINTS)
            else -> null
        }
    }

    private fun parsePointCurves(doc: Document, localName: String): List<DcpToneCurve> {
        val elements = findCrsElements(doc, localName)
        if (elements.isEmpty()) return emptyList()
        // If an XMP preset embeds a <crs:Look> profile with its own tone curve, apply the Look
        // curve before the outer preset curve.
        val orderedElements = if (elements.size > 1) {
            elements.sortedBy { if (isInsideLookElement(it)) 0 else 1 }
        } else {
            elements
        }
        return buildList {
            for (element in orderedElements) {
                parsePointCurveElement(element)?.let(::add)
            }
        }
    }

    private fun isInsideLookElement(element: Element): Boolean {
        var current = element.parentNode
        while (current != null) {
            if (current is Element &&
                (current.localName == "Look" || current.nodeName == "crs:Look")
            ) {
                return true
            }
            current = current.parentNode
        }
        return false
    }

    private fun parsePointCurveElement(element: Element): DcpToneCurve? {
        val rawItems = extractSeqItems(element)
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

    private fun extractSeqItems(element: Element): List<String> {
        val nsItems = element.getElementsByTagNameNS(RDF_NS, "li")
        val items = if (nsItems.length > 0) nsItems else element.getElementsByTagName("rdf:li")
        return buildList(items.length) {
            for (index in 0 until items.length) {
                val value = items.item(index).textContent?.trim()
                if (!value.isNullOrEmpty()) add(value)
            }
        }
    }

    private fun composeMasterSrgbLut(
        parametric: ParametricToneCurve?,
        pointCurves: List<DcpToneCurve>,
    ): FloatArray? {
        if (parametric == null && pointCurves.isEmpty()) return null
        val pointLuts = pointCurves.map { it.toLut(CURVE_LUT_SAMPLES) }
        val denom = (CURVE_LUT_SAMPLES - 1).toFloat()
        return FloatArray(CURVE_LUT_SAMPLES) { index ->
            var v = index / denom
            if (parametric != null) {
                v = parametric.evaluate(v)
            }
            for (pointLut in pointLuts) {
                v = sample1DLut(pointLut, v)
            }
            v.coerceIn(0f, 1f)
        }
    }

    private fun composeChannelLut(pointCurves: List<DcpToneCurve>): FloatArray? {
        if (pointCurves.isEmpty()) return null
        if (pointCurves.size == 1) {
            return pointCurves[0].toLut(CURVE_LUT_SAMPLES)
        }
        val pointLuts = pointCurves.map { it.toLut(CURVE_LUT_SAMPLES) }
        val denom = (CURVE_LUT_SAMPLES - 1).toFloat()
        return FloatArray(CURVE_LUT_SAMPLES) { index ->
            var v = index / denom
            for (pointLut in pointLuts) {
                v = sample1DLut(pointLut, v)
            }
            v.coerceIn(0f, 1f)
        }
    }

    private fun bakeLut(
        targetSize: Int,
        rgbTable: DecodedRgbTable?,
        toneCurves: ParsedToneCurves,
        convertToGrayscale: Boolean,
        applyTableColorAdaptation: Boolean,
    ): LutData {
        val samples = ShortArray(targetSize * targetSize * targetSize * 3)
        val step = 1.0f / (targetSize - 1)

        val masterLut = toneCurves.masterSrgbLut
        val redLut = toneCurves.redLut
        val greenLut = toneCurves.greenLut
        val blueLut = toneCurves.blueLut

        val adaptTableSpace = rgbTable != null &&
            applyTableColorAdaptation &&
            (rgbTable.primaries != DcpRgbTable.PRIMARIES_SRGB || rgbTable.gamma != DcpRgbTable.GAMMA_SRGB)
        val inMatrix = if (adaptTableSpace) srgbToTableMatrix(rgbTable.primaries) else null
        val outMatrix = if (adaptTableSpace) tableToSrgbMatrix(rgbTable.primaries) else null
        val tableGamma = if (adaptTableSpace) rgbTable.gamma else DcpRgbTable.GAMMA_SRGB

        val rgb = FloatArray(3)
        for (bIdx in 0 until targetSize) {
            val bIn = bIdx * step
            for (gIdx in 0 until targetSize) {
                val gIn = gIdx * step
                for (rIdx in 0 until targetSize) {
                    rgb[0] = rIdx * step
                    rgb[1] = gIn
                    rgb[2] = bIn

                    // 1. Master tone curve (Parametric + ToneCurvePV2012/ToneCurve), hue-preserving in linear domain
                    if (masterLut != null) {
                        applyMasterToneCurveHuePreserving(rgb, masterLut)
                    }

                    // 2. Per-channel RGB point curves (ToneCurvePV2012Red/Green/Blue) in sRGB domain
                    if (redLut != null) rgb[0] = sample1DLut(redLut, rgb[0])
                    if (greenLut != null) rgb[1] = sample1DLut(greenLut, rgb[1])
                    if (blueLut != null) rgb[2] = sample1DLut(blueLut, rgb[2])

                    // 3. RGBTable (1D or 3D)
                    if (rgbTable != null) {
                        applyRgbTable(rgb, rgbTable, adaptTableSpace, inMatrix, outMatrix, tableGamma)
                    }

                    // 4. ConvertToGrayscale (Rec.709 linear luminance)
                    if (convertToGrayscale) {
                        val rLin = srgbToLinear(rgb[0])
                        val gLin = srgbToLinear(rgb[1])
                        val bLin = srgbToLinear(rgb[2])
                        val graySrgb = linearToSrgb(max(0.2126f * rLin + 0.7152f * gLin + 0.0722f * bLin, 0f))
                        rgb[0] = graySrgb
                        rgb[1] = graySrgb
                        rgb[2] = graySrgb
                    }

                    val index = ((bIdx * targetSize + gIdx) * targetSize + rIdx) * 3
                    samples[index] = floatToUint16Short(rgb[0])
                    samples[index + 1] = floatToUint16Short(rgb[1])
                    samples[index + 2] = floatToUint16Short(rgb[2])
                }
            }
        }
        return LutData(targetSize, samples)
    }

    /**
     * Applies an sRGB-encoded master tone curve using Adobe's hue-preserving RGB tone mapping
     * (max and min channels are mapped through the curve in linear space; the middle channel
     * preserves its relative linear position between min and max).
     */
    private fun applyMasterToneCurveHuePreserving(rgb: FloatArray, masterSrgbLut: FloatArray) {
        val rLin = srgbToLinear(rgb[0])
        val gLin = srgbToLinear(rgb[1])
        val bLin = srgbToLinear(rgb[2])

        val rOut: Float
        val gOut: Float
        val bOut: Float

        if (rLin >= gLin) {
            if (gLin >= bLin) {
                val maxOut = evalMasterLinear(rLin, masterSrgbLut)
                val minOut = evalMasterLinear(bLin, masterSrgbLut)
                rOut = maxOut
                gOut = interpolateMid(gLin, rLin, bLin, maxOut, minOut)
                bOut = minOut
            } else if (bLin > rLin) {
                val maxOut = evalMasterLinear(bLin, masterSrgbLut)
                val minOut = evalMasterLinear(gLin, masterSrgbLut)
                bOut = maxOut
                rOut = interpolateMid(rLin, bLin, gLin, maxOut, minOut)
                gOut = minOut
            } else {
                val maxOut = evalMasterLinear(rLin, masterSrgbLut)
                val minOut = evalMasterLinear(gLin, masterSrgbLut)
                rOut = maxOut
                bOut = interpolateMid(bLin, rLin, gLin, maxOut, minOut)
                gOut = minOut
            }
        } else {
            if (rLin >= bLin) {
                val maxOut = evalMasterLinear(gLin, masterSrgbLut)
                val minOut = evalMasterLinear(bLin, masterSrgbLut)
                gOut = maxOut
                rOut = interpolateMid(rLin, gLin, bLin, maxOut, minOut)
                bOut = minOut
            } else if (bLin > gLin) {
                val maxOut = evalMasterLinear(bLin, masterSrgbLut)
                val minOut = evalMasterLinear(rLin, masterSrgbLut)
                bOut = maxOut
                gOut = interpolateMid(gLin, bLin, rLin, maxOut, minOut)
                rOut = minOut
            } else {
                val maxOut = evalMasterLinear(gLin, masterSrgbLut)
                val minOut = evalMasterLinear(rLin, masterSrgbLut)
                gOut = maxOut
                bOut = interpolateMid(bLin, gLin, rLin, maxOut, minOut)
                rOut = minOut
            }
        }

        rgb[0] = linearToSrgb(rOut)
        rgb[1] = linearToSrgb(gOut)
        rgb[2] = linearToSrgb(bOut)
    }

    private fun evalMasterLinear(linearValue: Float, masterSrgbLut: FloatArray): Float {
        val srgb = linearToSrgb(linearValue)
        val curvedSrgb = sample1DLut(masterSrgbLut, srgb)
        return srgbToLinear(curvedSrgb)
    }

    private fun interpolateMid(
        oldMid: Float,
        oldMax: Float,
        oldMin: Float,
        newMax: Float,
        newMin: Float,
    ): Float {
        val span = oldMax - oldMin
        return if (abs(span) < 1e-6f) {
            newMin
        } else {
            (newMin + (newMax - newMin) * ((oldMid - oldMin) / span)).coerceIn(0f, 1f)
        }
    }

    private fun applyRgbTable(
        rgb: FloatArray,
        table: DecodedRgbTable,
        adaptTableSpace: Boolean,
        inMatrix: FloatArray?,
        outMatrix: FloatArray?,
        tableGamma: Int,
    ) {
        if (adaptTableSpace) {
            var rLin = srgbToLinear(rgb[0])
            var gLin = srgbToLinear(rgb[1])
            var bLin = srgbToLinear(rgb[2])
            if (inMatrix != null) {
                val tr = inMatrix[0] * rLin + inMatrix[1] * gLin + inMatrix[2] * bLin
                val tg = inMatrix[3] * rLin + inMatrix[4] * gLin + inMatrix[5] * bLin
                val tb = inMatrix[6] * rLin + inMatrix[7] * gLin + inMatrix[8] * bLin
                rLin = tr
                gLin = tg
                bLin = tb
            }
            rgb[0] = encodeRgbTableGamma(rLin, tableGamma)
            rgb[1] = encodeRgbTableGamma(gLin, tableGamma)
            rgb[2] = encodeRgbTableGamma(bLin, tableGamma)
        }

        if (table.dimensions == 1) {
            sample1DRgbTable(table, rgb)
        } else {
            trilinearSampleFloat(table.divisions, table.samples, rgb)
        }

        if (adaptTableSpace) {
            var rLin = decodeRgbTableGamma(rgb[0], tableGamma)
            var gLin = decodeRgbTableGamma(rgb[1], tableGamma)
            var bLin = decodeRgbTableGamma(rgb[2], tableGamma)
            if (outMatrix != null) {
                val sr = outMatrix[0] * rLin + outMatrix[1] * gLin + outMatrix[2] * bLin
                val sg = outMatrix[3] * rLin + outMatrix[4] * gLin + outMatrix[5] * bLin
                val sb = outMatrix[6] * rLin + outMatrix[7] * gLin + outMatrix[8] * bLin
                rLin = sr
                gLin = sg
                bLin = sb
            }
            rgb[0] = linearToSrgb(rLin)
            rgb[1] = linearToSrgb(gLin)
            rgb[2] = linearToSrgb(bLin)
        }
    }

    private fun sample1DRgbTable(table: DecodedRgbTable, rgb: FloatArray) {
        val size = table.divisions
        val data = table.samples
        for (c in 0..2) {
            val pos = rgb[c].coerceIn(0f, 1f) * (size - 1)
            val i0 = pos.toInt().coerceIn(0, size - 1)
            val i1 = (i0 + 1).coerceAtMost(size - 1)
            val frac = pos - i0
            val v0 = (data[i0 * 3 + c].toInt() and 0xFFFF) / 65535f
            val v1 = (data[i1 * 3 + c].toInt() and 0xFFFF) / 65535f
            rgb[c] = (v0 + (v1 - v0) * frac).coerceIn(0f, 1f)
        }
    }

    private fun trilinearSampleFloat(size: Int, data: ShortArray, rgb: FloatArray) {
        val x = (rgb[0].coerceIn(0f, 1f) * (size - 1)).coerceIn(0f, size - 1f)
        val y = (rgb[1].coerceIn(0f, 1f) * (size - 1)).coerceIn(0f, size - 1f)
        val z = (rgb[2].coerceIn(0f, 1f) * (size - 1)).coerceIn(0f, size - 1f)

        val x0 = x.toInt().coerceIn(0, size - 2)
        val x1 = x0 + 1
        val y0 = y.toInt().coerceIn(0, size - 2)
        val y1 = y0 + 1
        val z0 = z.toInt().coerceIn(0, size - 2)
        val z1 = z0 + 1

        val dx = x - x0
        val dy = y - y0
        val dz = z - z0

        val base000 = ((z0 * size + y0) * size + x0) * 3
        val base100 = ((z0 * size + y0) * size + x1) * 3
        val base010 = ((z0 * size + y1) * size + x0) * 3
        val base110 = ((z0 * size + y1) * size + x1) * 3
        val base001 = ((z1 * size + y0) * size + x0) * 3
        val base101 = ((z1 * size + y0) * size + x1) * 3
        val base011 = ((z1 * size + y1) * size + x0) * 3
        val base111 = ((z1 * size + y1) * size + x1) * 3

        val invDx = 1f - dx
        val invDy = 1f - dy
        val invDz = 1f - dz

        for (c in 0..2) {
            val v000 = data[base000 + c].toInt() and 0xFFFF
            val v100 = data[base100 + c].toInt() and 0xFFFF
            val v010 = data[base010 + c].toInt() and 0xFFFF
            val v110 = data[base110 + c].toInt() and 0xFFFF
            val v001 = data[base001 + c].toInt() and 0xFFFF
            val v101 = data[base101 + c].toInt() and 0xFFFF
            val v011 = data[base011 + c].toInt() and 0xFFFF
            val v111 = data[base111 + c].toInt() and 0xFFFF

            val v00 = v000 * invDx + v100 * dx
            val v10 = v010 * invDx + v110 * dx
            val v01 = v001 * invDx + v101 * dx
            val v11 = v011 * invDx + v111 * dx

            val v0 = v00 * invDy + v10 * dy
            val v1 = v01 * invDy + v11 * dy

            val v = v0 * invDz + v1 * dz
            rgb[c] = (v / 65535f).coerceIn(0f, 1f)
        }
    }

    private fun sample1DLut(lut: FloatArray, x: Float): Float {
        if (lut.isEmpty()) return x.coerceIn(0f, 1f)
        val pos = x.coerceIn(0f, 1f) * (lut.size - 1)
        val i0 = pos.toInt().coerceIn(0, lut.size - 1)
        val i1 = (i0 + 1).coerceAtMost(lut.size - 1)
        val frac = pos - i0
        return (lut[i0] + (lut[i1] - lut[i0]) * frac).coerceIn(0f, 1f)
    }

    private fun srgbToTableMatrix(primaries: Int): FloatArray? = when (primaries) {
        DcpRgbTable.PRIMARIES_SRGB -> null
        DcpRgbTable.PRIMARIES_PROPHOTO ->
            RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.SRGB, ColorSpace.ProPhoto)
        DcpRgbTable.PRIMARIES_P3 ->
            RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.SRGB, ColorSpace.DisplayP3)
        DcpRgbTable.PRIMARIES_REC2020 ->
            RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.SRGB, ColorSpace.BT2020)
        DcpRgbTable.PRIMARIES_ADOBE -> {
            val srgbToProPhoto = RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.SRGB, ColorSpace.ProPhoto)
            val proPhotoToAdobe = DcpRgbTable(
                dimensions = 1,
                divisions = 2,
                primaries = DcpRgbTable.PRIMARIES_ADOBE,
                samples = FloatArray(6),
            ).proPhotoToTableMatrix()
            multiply3x3(proPhotoToAdobe, srgbToProPhoto)
        }
        else -> null
    }

    private fun tableToSrgbMatrix(primaries: Int): FloatArray? = when (primaries) {
        DcpRgbTable.PRIMARIES_SRGB -> null
        DcpRgbTable.PRIMARIES_PROPHOTO ->
            RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.SRGB)
        DcpRgbTable.PRIMARIES_P3 ->
            RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.DisplayP3, ColorSpace.SRGB)
        DcpRgbTable.PRIMARIES_REC2020 ->
            RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.BT2020, ColorSpace.SRGB)
        DcpRgbTable.PRIMARIES_ADOBE -> {
            val adobeToProPhoto = DcpRgbTable(
                dimensions = 1,
                divisions = 2,
                primaries = DcpRgbTable.PRIMARIES_ADOBE,
                samples = FloatArray(6),
            ).tableToProPhotoMatrix()
            val proPhotoToSrgb = RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.ProPhoto, ColorSpace.SRGB)
            multiply3x3(proPhotoToSrgb, adobeToProPhoto)
        }
        else -> null
    }

    private fun multiply3x3(a: FloatArray, b: FloatArray): FloatArray {
        val result = FloatArray(9)
        for (row in 0..2) {
            for (col in 0..2) {
                result[row * 3 + col] =
                    a[row * 3] * b[col] +
                    a[row * 3 + 1] * b[3 + col] +
                    a[row * 3 + 2] * b[6 + col]
            }
        }
        return result
    }

    private fun encodeRgbTableGamma(value: Float, gammaMode: Int): Float {
        val v = value.coerceIn(0f, 1f)
        return when (gammaMode) {
            DcpRgbTable.GAMMA_SRGB -> linearToSrgb(v)
            DcpRgbTable.GAMMA_1_8 -> v.pow(1f / 1.8f)
            DcpRgbTable.GAMMA_2_2 -> v.pow(1f / 2.2f)
            DcpRgbTable.GAMMA_REC2020 -> if (v < 0.0180539685f) {
                4.5f * v
            } else {
                1.0992968f * v.pow(0.45f) - 0.09929682f
            }
            else -> v
        }
    }

    private fun decodeRgbTableGamma(value: Float, gammaMode: Int): Float {
        val v = value.coerceIn(0f, 1f)
        return when (gammaMode) {
            DcpRgbTable.GAMMA_SRGB -> srgbToLinear(v)
            DcpRgbTable.GAMMA_1_8 -> v.pow(1.8f)
            DcpRgbTable.GAMMA_2_2 -> v.pow(2.2f)
            DcpRgbTable.GAMMA_REC2020 -> if (v < 0.08124286f) {
                v / 4.5f
            } else {
                ((v + 0.09929682f) / 1.0992968f).pow(1f / 0.45f)
            }
            else -> v
        }
    }

    private fun linearToSrgb(value: Float): Float {
        val v = value.coerceIn(0f, 1f)
        return if (v <= 0.0031308f) {
            v * 12.92f
        } else {
            1.055f * v.pow(1f / 2.4f) - 0.055f
        }
    }

    private fun srgbToLinear(value: Float): Float {
        val v = value.coerceIn(0f, 1f)
        return if (v <= 0.04045f) {
            v / 12.92f
        } else {
            ((v + 0.055f) / 1.055f).pow(2.4f)
        }
    }

    private fun floatToUint16Short(value: Float): Short {
        return (value.coerceIn(0f, 1f) * 65535f + 0.5f).toInt().coerceIn(0, 65535).toShort()
    }

    private fun resampleSize(lutData: LutData, targetSize: Int): LutData {
        val nativeData = try {
            LutProcessor.resampleSizeNative(lutData.samples, lutData.divisions, targetSize)
        } catch (e: Throwable) {
            null
        }

        if (nativeData != null) {
            return LutData(targetSize, nativeData)
        }

        val newData = ShortArray(targetSize * targetSize * targetSize * 3)
        val step = 1.0f / (targetSize - 1)
        val rgb = FloatArray(3)

        for (bIdx in 0 until targetSize) {
            val b = bIdx * step
            for (gIdx in 0 until targetSize) {
                val g = gIdx * step
                for (rIdx in 0 until targetSize) {
                    rgb[0] = rIdx * step
                    rgb[1] = g
                    rgb[2] = b
                    trilinearSampleFloat(lutData.divisions, lutData.samples, rgb)

                    val index = ((bIdx * targetSize + gIdx) * targetSize + rIdx) * 3
                    newData[index] = floatToUint16Short(rgb[0])
                    newData[index + 1] = floatToUint16Short(rgb[1])
                    newData[index + 2] = floatToUint16Short(rgb[2])
                }
            }
        }
        return LutData(targetSize, newData)
    }

    private fun decodeBase85(input: String): ByteArray {
        val out = ByteArrayOutputStream()
        var phase = 0
        var value = 0L

        for (c in input) {
            if (c.code > 255) continue
            val d = DECODE_TABLE[c.code]
            if (d == -1) continue

            phase++
            when (phase) {
                1 -> value = d.toLong()
                2 -> value += d.toLong() * 85
                3 -> value += d.toLong() * 85 * 85
                4 -> value += d.toLong() * 85 * 85 * 85
                5 -> {
                    value += d.toLong() * 85 * 85 * 85 * 85
                    out.write((value and 0xFF).toInt())
                    out.write(((value shr 8) and 0xFF).toInt())
                    out.write(((value shr 16) and 0xFF).toInt())
                    out.write(((value shr 24) and 0xFF).toInt())
                    phase = 0
                }
            }
        }

        if (phase > 1) {
            out.write((value and 0xFF).toInt())
            if (phase > 2) {
                out.write(((value shr 8) and 0xFF).toInt())
                if (phase > 3) {
                    out.write(((value shr 16) and 0xFF).toInt())
                }
            }
        }

        return out.toByteArray()
    }

    private fun decompress(data: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val uncompressedSize = buffer.int
        if (uncompressedSize <= 0 || uncompressedSize > 64 * 1024 * 1024) {
            throw IllegalArgumentException("Invalid uncompressed size: $uncompressedSize")
        }

        val inflater = Inflater()
        inflater.setInput(data, 4, data.size - 4)

        val result = ByteArray(uncompressedSize)
        val count = inflater.inflate(result)
        inflater.end()

        if (count != uncompressedSize) {
            PLog.w(TAG, "Decompress size mismatch: expected $uncompressedSize, got $count")
        }

        return result
    }

    private fun parseRgbTableData(data: ByteArray): DecodedRgbTable? {
        if (data.size < 16) return null
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

        val btt = buffer.int
        if (btt != BTT_RGB_TABLE) {
            return null
        }

        val version = buffer.int
        if (version != RGB_TABLE_VERSION) {
            PLog.w(TAG, "Unsupported RGB table version: $version")
            return null
        }

        val dimensions = buffer.int
        val divisions = buffer.int

        if (dimensions != 1 && dimensions != 3) {
            PLog.w(TAG, "Unsupported RGB table dimensions: $dimensions")
            return null
        }
        if (divisions < 2) {
            return null
        }
        if (dimensions == 1 && divisions > 4096) {
            return null
        }
        if (dimensions == 3 && divisions > 129) {
            return null
        }

        val entryCount = if (dimensions == 1) {
            divisions.toLong()
        } else {
            divisions.toLong() * divisions.toLong() * divisions.toLong()
        }
        val sampleBytes = entryCount * 3L * 2L
        if (buffer.remaining().toLong() < sampleBytes) {
            return null
        }

        val nopValue = IntArray(divisions)
        for (i in 0 until divisions) {
            nopValue[i] = (i * 0x0FFFF + (divisions shr 1)) / (divisions - 1)
        }

        val samples = ShortArray((entryCount * 3L).toInt())

        if (dimensions == 1) {
            for (i in 0 until divisions) {
                val rfRes = buffer.short.toInt() and 0xFFFF
                val gfRes = buffer.short.toInt() and 0xFFFF
                val bfRes = buffer.short.toInt() and 0xFFFF

                val rf = (rfRes + nopValue[i]) and 0xFFFF
                val gf = (gfRes + nopValue[i]) and 0xFFFF
                val bf = (bfRes + nopValue[i]) and 0xFFFF

                val index = i * 3
                samples[index] = rf.toShort()
                samples[index + 1] = gf.toShort()
                samples[index + 2] = bf.toShort()
            }
        } else {
            for (rd in 0 until divisions) {
                for (gd in 0 until divisions) {
                    for (bd in 0 until divisions) {
                        // Read as unsigned 16-bit, matching Adobe SDK's Get_uint16()
                        val rfRes = buffer.short.toInt() and 0xFFFF
                        val gfRes = buffer.short.toInt() and 0xFFFF
                        val bfRes = buffer.short.toInt() and 0xFFFF

                        // Add nopValue and wrap to uint16 range (modular arithmetic),
                        // matching Adobe SDK's uint16 assignment truncation behavior.
                        // Do NOT use coerceIn/clamp - that produces wrong results for
                        // LUTs with large color shifts (e.g. black & white).
                        val rf = (rfRes + nopValue[rd]) and 0xFFFF
                        val gf = (gfRes + nopValue[gd]) and 0xFFFF
                        val bf = (bfRes + nopValue[bd]) and 0xFFFF

                        val index = ((bd * divisions + gd) * divisions + rd) * 3
                        samples[index] = rf.toShort()
                        samples[index + 1] = gf.toShort()
                        samples[index + 2] = bf.toShort()
                    }
                }
            }
        }

        val primaries = if (buffer.remaining() >= 4) {
            val value = buffer.int
            if (value in DcpRgbTable.PRIMARIES_SRGB..DcpRgbTable.PRIMARIES_REC2020) value else DcpRgbTable.PRIMARIES_SRGB
        } else {
            DcpRgbTable.PRIMARIES_SRGB
        }

        val gamma = if (buffer.remaining() >= 4) {
            val value = buffer.int
            if (value in DcpRgbTable.GAMMA_LINEAR..DcpRgbTable.GAMMA_REC2020) value else DcpRgbTable.GAMMA_SRGB
        } else {
            DcpRgbTable.GAMMA_SRGB
        }

        return DecodedRgbTable(
            dimensions = dimensions,
            divisions = divisions,
            samples = samples,
            primaries = primaries,
            gamma = gamma,
        )
    }

    private fun writePlutFile(
        outputStream: OutputStream,
        lut: LutData,
        colorSpace: ColorSpace,
        curve: TransferCurve
    ): Boolean {
        val size = lut.divisions
        val count = size * size * size * 3
        val expectedSizeInBytes = count * 2 // 16-bit
        val buffer = ByteBuffer.allocate(24 + expectedSizeInBytes).order(ByteOrder.LITTLE_ENDIAN)

        buffer.putInt(MAGIC_PLUT)
        buffer.putInt(3) // version
        buffer.putInt(size)
        buffer.putInt(1) // dataType: 1 = UINT16
        buffer.putInt(curve.storageId)
        buffer.putInt(colorSpace.ordinal)

        for (s in lut.samples) {
            buffer.putShort(s)
        }

        outputStream.write(buffer.array())
        outputStream.flush()
        return true
    }

    class LutData(val divisions: Int, val samples: ShortArray)
}
