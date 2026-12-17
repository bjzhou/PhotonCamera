package com.hinnka.mycamera.raw

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

enum class DcpRole(val persistedValue: String) {
    /** Camera sensor color calibration profile (e.g. Adobe Standard, ColorChecker DCP). */
    CAMERA_CALIBRATION("camera_calibration"),

    /** Rendering look / creative profile (built-in standard profiles, XMP look profiles, or stylized camera DCPs). */
    PROFILE("profile");

    companion object {
        fun fromPersistedValue(value: String?): DcpRole? =
            entries.firstOrNull { it.persistedValue == value }
    }
}

data class DcpClassification(
    val role: DcpRole,
    val takesOverCameraCalibration: Boolean,
)

/**
 * Classifies DCP/XMP profiles strictly by their actual DNG SDK data payload rather than file names:
 * - No camera calibration matrices (ColorMatrix / ForwardMatrix) -> [DcpRole.PROFILE] (e.g. XMP Look).
 * - Has camera calibration matrices AND no stylized appearance (no non-identity tone curve,
 *   no stylized LookTable with value sculpting or saturation boost, no non-zero BaselineExposureOffset,
 *   no DefaultBlackRender=None, no PGTM/RGBTable/Grayscale) -> [DcpRole.CAMERA_CALIBRATION].
 *   Note: Adobe Standard DCPs carry a constant-value hue-twist protection LookTable
 *   (`valScale == 1.0`, `satScale <= 1.0`), which is treated as neutral calibration protection rather
 *   than creative styling.
 * - Has camera calibration matrices AND stylized appearance -> [DcpRole.PROFILE] with
 *   `takesOverCameraCalibration = true`.
 */
internal object DcpRoleClassifier {
    private const val LOOK_VAL_SCALE_TOLERANCE = 0.02f
    private const val LOOK_SAT_BOOST_THRESHOLD = 1.05f
    private const val TONE_CURVE_IDENTITY_TOLERANCE = 1e-3f
    private const val BASELINE_EXPOSURE_TOLERANCE = 1e-3f

    private const val TAG_COLOR_MATRIX1 = 50721
    private const val TAG_COLOR_MATRIX2 = 50722
    private const val TAG_FORWARD_MATRIX1 = 50964
    private const val TAG_FORWARD_MATRIX2 = 50965
    private const val TAG_PROFILE_TONE_CURVE = 50940
    private const val TAG_PROFILE_LOOK_TABLE_DATA = 50982
    private const val TAG_BASELINE_EXPOSURE_OFFSET = 51109
    private const val TAG_DEFAULT_BLACK_RENDER = 51110
    private const val TAG_PROFILE_GAIN_TABLE_MAP = 52525

    fun classify(profile: DcpProfile): DcpClassification {
        if (!profile.hasCameraCalibration) {
            return DcpClassification(
                role = DcpRole.PROFILE,
                takesOverCameraCalibration = false,
            )
        }
        val hasCustomToneCurve =
            profile.prebuiltToneCurveLut != null ||
                (profile.toneCurve != null && profile.toneCurve.isValid && !profile.toneCurve.isIdentity) ||
                (profile.toneCurvePv2012 != null && profile.toneCurvePv2012.isValid && !profile.toneCurvePv2012.isIdentity) ||
                (profile.toneCurvePv2012Red != null && profile.toneCurvePv2012Red.isValid && !profile.toneCurvePv2012Red.isIdentity) ||
                (profile.toneCurvePv2012Green != null && profile.toneCurvePv2012Green.isValid && !profile.toneCurvePv2012Green.isIdentity) ||
                (profile.toneCurvePv2012Blue != null && profile.toneCurvePv2012Blue.isValid && !profile.toneCurvePv2012Blue.isIdentity)

        val hasStylizedLookTable = isStylizedLookTable(profile.lookTable)
        val hasStylizedAppearance =
            hasCustomToneCurve ||
                hasStylizedLookTable ||
                profile.rgbTable?.isValid == true ||
                profile.convertToGrayscale ||
                profile.profileGainTableMap?.isValid == true ||
                abs(profile.baselineExposureOffset) > BASELINE_EXPOSURE_TOLERANCE ||
                profile.defaultBlackRender != DcpDefaultBlackRender.Auto

        return if (hasStylizedAppearance) {
            DcpClassification(
                role = DcpRole.PROFILE,
                takesOverCameraCalibration = true,
            )
        } else {
            DcpClassification(
                role = DcpRole.CAMERA_CALIBRATION,
                takesOverCameraCalibration = false,
            )
        }
    }

    fun isStylizedLookTable(lookTable: DcpHueSatMap?): Boolean {
        if (lookTable == null || !lookTable.isValid) return false
        val values = lookTable.values
        var index = 0
        while (index + 2 < values.size) {
            val satScale = values[index + 1]
            val valScale = values[index + 2]
            if (abs(valScale - 1.0f) > LOOK_VAL_SCALE_TOLERANCE || satScale > LOOK_SAT_BOOST_THRESHOLD) {
                return true
            }
            index += 3
        }
        return false
    }

    /**
     * Fast pure-Kotlin binary DCP header classifier used during startup enumeration so assets
     * never incur full JNI + JSON parsing on app launch. Mathematically matches [classify].
     */
    fun classifyDcpBytes(bytes: ByteArray): DcpClassification {
        if (XmpProfileParser.isXmpBytes(bytes) || bytes.size < 16) {
            return DcpClassification(role = DcpRole.PROFILE, takesOverCameraCalibration = false)
        }
        val order = when {
            bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return DcpClassification(role = DcpRole.PROFILE, takesOverCameraCalibration = false)
        }
        val buf = ByteBuffer.wrap(bytes).order(order)
        val magic = buf.getShort(2).toInt() and 0xFFFF
        // DCP uses TIFF/DNG magic 0x4352 ("CR") or standard TIFF 42
        if (magic != 0x4352 && magic != 42) {
            return DcpClassification(role = DcpRole.PROFILE, takesOverCameraCalibration = false)
        }
        val ifdOffset = buf.getInt(4)
        if (ifdOffset < 8 || ifdOffset + 2 > bytes.size) {
            return DcpClassification(role = DcpRole.PROFILE, takesOverCameraCalibration = false)
        }
        val entryCount = buf.getShort(ifdOffset).toInt() and 0xFFFF
        var hasCameraCalibration = false
        var hasStylizedAppearance = false

        for (i in 0 until entryCount) {
            val entryOffset = ifdOffset + 2 + i * 12
            if (entryOffset + 12 > bytes.size) break
            val tag = buf.getShort(entryOffset).toInt() and 0xFFFF
            val type = buf.getShort(entryOffset + 2).toInt() and 0xFFFF
            val count = buf.getInt(entryOffset + 4)
            val valueOrOffset = buf.getInt(entryOffset + 8)

            when (tag) {
                TAG_COLOR_MATRIX1,
                TAG_COLOR_MATRIX2,
                TAG_FORWARD_MATRIX1,
                TAG_FORWARD_MATRIX2 -> {
                    if (count >= 9) hasCameraCalibration = true
                }
                TAG_PROFILE_GAIN_TABLE_MAP -> {
                    if (count > 0) hasStylizedAppearance = true
                }
                TAG_DEFAULT_BLACK_RENDER -> {
                    val value = readInlineUInt(buf, entryOffset + 8, type)
                    if (value != DcpDefaultBlackRender.Auto.tagValue) {
                        hasStylizedAppearance = true
                    }
                }
                TAG_BASELINE_EXPOSURE_OFFSET -> {
                    if (type == 10 && count >= 1 && valueOrOffset >= 0 && valueOrOffset + 8 <= bytes.size) {
                        val num = buf.getInt(valueOrOffset)
                        val den = buf.getInt(valueOrOffset + 4)
                        val offset = if (den != 0) num.toFloat() / den.toFloat() else 0f
                        if (abs(offset) > BASELINE_EXPOSURE_TOLERANCE) {
                            hasStylizedAppearance = true
                        }
                    }
                }
                TAG_PROFILE_TONE_CURVE -> {
                    if (type == 11 && count >= 4 && count % 2 == 0) {
                        val byteLen = count.toLong() * 4L
                        if (valueOrOffset >= 0 && valueOrOffset.toLong() + byteLen <= bytes.size.toLong()) {
                            var idx = 0
                            while (idx < count) {
                                val x = buf.getFloat(valueOrOffset + idx * 4)
                                val y = buf.getFloat(valueOrOffset + (idx + 1) * 4)
                                if (abs(x - y) > TONE_CURVE_IDENTITY_TOLERANCE) {
                                    hasStylizedAppearance = true
                                    break
                                }
                                idx += 2
                            }
                        }
                    }
                }
                TAG_PROFILE_LOOK_TABLE_DATA -> {
                    if (type == 11 && count >= 3 && count % 3 == 0) {
                        val byteLen = count.toLong() * 4L
                        if (valueOrOffset >= 0 && valueOrOffset.toLong() + byteLen <= bytes.size.toLong()) {
                            var idx = 0
                            while (idx + 2 < count) {
                                val satScale = buf.getFloat(valueOrOffset + (idx + 1) * 4)
                                val valScale = buf.getFloat(valueOrOffset + (idx + 2) * 4)
                                if (abs(valScale - 1.0f) > LOOK_VAL_SCALE_TOLERANCE ||
                                    satScale > LOOK_SAT_BOOST_THRESHOLD
                                ) {
                                    hasStylizedAppearance = true
                                    break
                                }
                                idx += 3
                            }
                        }
                    }
                }
            }
        }

        if (!hasCameraCalibration) {
            return DcpClassification(role = DcpRole.PROFILE, takesOverCameraCalibration = false)
        }
        return if (hasStylizedAppearance) {
            DcpClassification(role = DcpRole.PROFILE, takesOverCameraCalibration = true)
        } else {
            DcpClassification(role = DcpRole.CAMERA_CALIBRATION, takesOverCameraCalibration = false)
        }
    }

    private fun readInlineUInt(buf: ByteBuffer, offset: Int, type: Int): Int {
        return when (type) {
            3 -> buf.getShort(offset).toInt() and 0xFFFF
            4 -> buf.getInt(offset)
            else -> buf.getInt(offset)
        }
    }
}
