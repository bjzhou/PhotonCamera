#include <algorithm>
#include <jni.h>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

#include "dng_big_table.h"
#include "dng_camera_profile.h"
#include "dng_file_stream.h"
#include "dng_gain_map.h"
#include "dng_host.h"
#include "dng_spline.h"
#include "dng_tone_curve.h"

namespace {

std::string escapeJson(const char *text) {
    if (text == nullptr) {
        return "";
    }
    std::ostringstream out;
    while (*text != '\0') {
        switch (*text) {
            case '\\': out << "\\\\"; break;
            case '"': out << "\\\""; break;
            case '\n': out << "\\n"; break;
            case '\r': out << "\\r"; break;
            case '\t': out << "\\t"; break;
            default: out << *text; break;
        }
        ++text;
    }
    return out.str();
}

void appendMatrix(std::ostringstream &out, const char *name, const dng_matrix &matrix) {
    out << "\"" << name << "\":";
    if (matrix.Rows() != 3 || matrix.Cols() != 3) {
        out << "null";
        return;
    }
    out << "[";
    bool first = true;
    for (uint32 row = 0; row < matrix.Rows(); ++row) {
        for (uint32 col = 0; col < matrix.Cols(); ++col) {
            if (!first) out << ",";
            out << static_cast<double>(matrix[row][col]);
            first = false;
        }
    }
    out << "]";
}

void appendHueSatMap(std::ostringstream &out, const char *name, const dng_hue_sat_map &map) {
    out << "\"" << name << "\":";
    if (!map.IsValid()) {
        out << "null";
        return;
    }

    uint32 hueDivisions = 0;
    uint32 satDivisions = 0;
    uint32 valueDivisions = 0;
    map.GetDivisions(hueDivisions, satDivisions, valueDivisions);

    out << "{";
    out << "\"hueDivisions\":" << hueDivisions << ",";
    out << "\"satDivisions\":" << satDivisions << ",";
    out << "\"valueDivisions\":" << valueDivisions << ",";
    out << "\"values\":[";

    const auto *values = map.GetConstDeltas();
    const uint32 count = map.DeltasCount();
    for (uint32 index = 0; index < count; ++index) {
        if (index > 0) out << ",";
        out << static_cast<double>(values[index].fHueShift) << ","
            << static_cast<double>(values[index].fSatScale) << ","
            << static_cast<double>(values[index].fValScale);
    }
    out << "]}";
}

void appendToneCurve(std::ostringstream &out, const dng_tone_curve &toneCurve) {
    out << "\"toneCurve\":";
    if (!toneCurve.IsValid() || toneCurve.fCoord.empty()) {
        out << "null";
        return;
    }

    out << "[";
    for (size_t index = 0; index < toneCurve.fCoord.size(); ++index) {
        if (index > 0) out << ",";
        out << static_cast<double>(toneCurve.fCoord[index].h) << ","
            << static_cast<double>(toneCurve.fCoord[index].v);
    }
    out << "]";
}

void appendProfileGainTableMap(std::ostringstream &out, const dng_camera_profile &profile) {
    out << "\"profileGainTableMap\":";
    if (!profile.HasProfileGainTableMap()) {
        out << "null";
        return;
    }
    const auto pgtm = profile.ShareProfileGainTableMap();
    if (!pgtm || pgtm->Points().v <= 0 || pgtm->Points().h <= 0 || pgtm->NumTablePoints() == 0) {
        out << "null";
        return;
    }
    const auto points = pgtm->Points();
    const auto spacing = pgtm->Spacing();
    const auto origin = pgtm->Origin();
    const real32 *weights = pgtm->MapInputWeights();
    const uint32 numTablePoints = pgtm->NumTablePoints();

    out << "{";
    out << "\"mapPointsV\":" << points.v << ",";
    out << "\"mapPointsH\":" << points.h << ",";
    out << "\"mapSpacingV\":" << static_cast<double>(spacing.v) << ",";
    out << "\"mapSpacingH\":" << static_cast<double>(spacing.h) << ",";
    out << "\"mapOriginV\":" << static_cast<double>(origin.v) << ",";
    out << "\"mapOriginH\":" << static_cast<double>(origin.h) << ",";
    out << "\"mapPointsN\":" << numTablePoints << ",";
    out << "\"gamma\":" << static_cast<double>(pgtm->Gamma()) << ",";
    out << "\"mapInputWeights\":["
        << static_cast<double>(weights[0]) << ","
        << static_cast<double>(weights[1]) << ","
        << static_cast<double>(weights[2]) << ","
        << static_cast<double>(weights[3]) << ","
        << static_cast<double>(weights[4]) << "],";
    out << "\"gains\":[";
    bool first = true;
    for (int32 row = 0; row < points.v; ++row) {
        for (int32 col = 0; col < points.h; ++col) {
            for (uint32 n = 0; n < numTablePoints; ++n) {
                if (!first) out << ",";
                out << static_cast<double>(pgtm->Entry(
                    static_cast<uint32>(row),
                    static_cast<uint32>(col),
                    n
                ));
                first = false;
            }
        }
    }
    out << "]}";
}

void appendRgbTableContent(std::ostringstream &out, const dng_rgb_table &table) {
    const uint32 dims = table.Dimensions();
    const uint32 divs = table.Divisions();
    const uint64 totalEntries = dims == 1
        ? static_cast<uint64>(divs)
        : static_cast<uint64>(divs) * divs * divs;
    const uint16 *samples = table.Samples();

    out << "{";
    out << "\"type\":\"rgbTable\",";
    out << "\"dimensions\":" << dims << ",";
    out << "\"divisions\":" << divs << ",";
    out << "\"primaries\":" << static_cast<uint32>(table.Primaries()) << ",";
    out << "\"gamma\":" << static_cast<uint32>(table.Gamma()) << ",";
    out << "\"gamut\":" << static_cast<uint32>(table.Gamut()) << ",";
    out << "\"minAmount\":" << static_cast<double>(table.MinAmount()) << ",";
    out << "\"maxAmount\":" << static_cast<double>(table.MaxAmount()) << ",";
    out << "\"monochrome\":" << (table.Monochrome() ? "true" : "false") << ",";
    out << "\"samples\":[";
    for (uint64 index = 0; index < totalEntries; ++index) {
        if (index > 0) out << ",";
        const uint16 *entry = samples + index * 4;
        out << entry[0] << "," << entry[1] << "," << entry[2];
    }
    out << "]}";
}

std::string decodeBigTableToJson(const std::string &encodedTable) {
    dng_host host;
    dng_string encoded;
    encoded.Set(encodedTable.c_str());

    dng_look_table lookTable;
    if (lookTable.DecodeFromString(host, encoded) && lookTable.IsValid()) {
        const dng_hue_sat_map &map = lookTable.Map();
        uint32 hueDivisions = 0;
        uint32 satDivisions = 0;
        uint32 valueDivisions = 0;
        map.GetDivisions(hueDivisions, satDivisions, valueDivisions);

        std::ostringstream out;
        out << "{";
        out << "\"type\":\"lookTable\",";
        out << "\"encoding\":" << lookTable.Encoding() << ",";
        out << "\"minAmount\":" << static_cast<double>(lookTable.MinAmount()) << ",";
        out << "\"maxAmount\":" << static_cast<double>(lookTable.MaxAmount()) << ",";
        out << "\"monochrome\":" << (lookTable.Monochrome() ? "true" : "false") << ",";
        out << "\"hueDivisions\":" << hueDivisions << ",";
        out << "\"satDivisions\":" << satDivisions << ",";
        out << "\"valueDivisions\":" << valueDivisions << ",";
        out << "\"values\":[";
        const auto *values = map.GetConstDeltas();
        const uint32 count = map.DeltasCount();
        for (uint32 index = 0; index < count; ++index) {
            if (index > 0) out << ",";
            out << static_cast<double>(values[index].fHueShift) << ","
                << static_cast<double>(values[index].fSatScale) << ","
                << static_cast<double>(values[index].fValScale);
        }
        out << "]}";
        return out.str();
    }

    dng_rgb_table rgbTable;
    if (rgbTable.DecodeFromString(host, encoded) && rgbTable.IsValid()) {
        std::ostringstream out;
        appendRgbTableContent(out, rgbTable);
        return out.str();
    }

    throw std::runtime_error("Unsupported or invalid DNG big table");
}

std::string parseDcpToJson(const std::string &filePath) {
    dng_file_stream stream(filePath.c_str());
    dng_camera_profile profile;
    profile.ParseExtended(stream);

    std::ostringstream out;
    out << "{";
    out << "\"profileName\":\"" << escapeJson(profile.Name().Get()) << "\",";
    out << "\"calibrationIlluminant1\":" << profile.CalibrationIlluminant1() << ",";
    out << "\"calibrationIlluminant2\":" << profile.CalibrationIlluminant2() << ",";
    out << "\"baselineExposureOffset\":" << profile.BaselineExposureOffset().As_real64() << ",";
    out << "\"defaultBlackRender\":" << profile.DefaultBlackRender() << ",";
    out << "\"supportsOverrange\":" << (profile.IsHDR() ? "true" : "false") << ",";
    appendMatrix(out, "colorMatrix1", profile.ColorMatrix1());
    out << ",";
    appendMatrix(out, "colorMatrix2", profile.ColorMatrix2());
    out << ",";
    appendMatrix(out, "forwardMatrix1", profile.ForwardMatrix1());
    out << ",";
    appendMatrix(out, "forwardMatrix2", profile.ForwardMatrix2());
    out << ",";
    out << "\"hueSatMapEncoding\":" << profile.HueSatMapEncoding() << ",";
    out << "\"lookTableEncoding\":" << profile.LookTableEncoding() << ",";
    appendHueSatMap(out, "hueSatDeltas1", profile.HueSatDeltas1());
    out << ",";
    appendHueSatMap(out, "hueSatDeltas2", profile.HueSatDeltas2());
    out << ",";
    appendHueSatMap(out, "lookTable", profile.LookTable());
    out << ",";
    appendToneCurve(out, profile.ToneCurve());
    out << ",";
    appendProfileGainTableMap(out, profile);
    out << "}";
    return out.str();
}

void throwRuntimeException(JNIEnv *env, const std::string &message) {
    jclass exceptionClass = env->FindClass("java/lang/RuntimeException");
    if (exceptionClass != nullptr) {
        env->ThrowNew(exceptionClass, message.c_str());
    }
}

}  // namespace

extern "C"
JNIEXPORT jstring JNICALL
Java_com_hinnka_mycamera_raw_DcpNativeBridge_parseDcpToJson(
    JNIEnv *env,
    jobject /* this */,
    jstring filePath
) {
    const char *pathChars = env->GetStringUTFChars(filePath, nullptr);
    std::string path = pathChars != nullptr ? pathChars : "";
    if (pathChars != nullptr) {
        env->ReleaseStringUTFChars(filePath, pathChars);
    }

    try {
        const std::string json = parseDcpToJson(path);
        return env->NewStringUTF(json.c_str());
    } catch (const std::exception &error) {
        throwRuntimeException(env, error.what());
    } catch (...) {
        throwRuntimeException(env, "Failed to parse DCP");
    }
    return nullptr;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_hinnka_mycamera_raw_DcpNativeBridge_decodeBigTableToJson(
    JNIEnv *env,
    jobject /* this */,
    jstring encodedTable
) {
    const char *chars = env->GetStringUTFChars(encodedTable, nullptr);
    std::string encoded = chars != nullptr ? chars : "";
    if (chars != nullptr) {
        env->ReleaseStringUTFChars(encodedTable, chars);
    }

    try {
        const std::string json = decodeBigTableToJson(encoded);
        return env->NewStringUTF(json.c_str());
    } catch (const std::exception &error) {
        throwRuntimeException(env, error.what());
    } catch (...) {
        throwRuntimeException(env, "Failed to decode DNG big table");
    }
    return nullptr;
}

extern "C"
JNIEXPORT jfloatArray JNICALL
Java_com_hinnka_mycamera_raw_DcpNativeBridge_solveToneCurve(
    JNIEnv *env,
    jobject /* this */,
    jfloatArray pointsArray,
    jint sampleCount
) {
    if (pointsArray == nullptr || sampleCount < 2) {
        throwRuntimeException(env, "Invalid tone curve arguments");
        return nullptr;
    }
    const jsize length = env->GetArrayLength(pointsArray);
    if (length < 4 || (length % 2) != 0) {
        throwRuntimeException(env, "Tone curve requires at least two (x, y) pairs");
        return nullptr;
    }

    std::vector<jfloat> rawPoints(static_cast<size_t>(length));
    env->GetFloatArrayRegion(pointsArray, 0, length, rawPoints.data());

    try {
        dng_tone_curve curve;
        curve.fCoord.clear();
        curve.fCoord.reserve(static_cast<size_t>(length / 2));
        for (jsize i = 0; i < length; i += 2) {
            curve.fCoord.push_back(dng_point_real64(
                static_cast<real64>(rawPoints[static_cast<size_t>(i + 1)]),
                static_cast<real64>(rawPoints[static_cast<size_t>(i)])
            ));
        }
        if (!curve.IsValid()) {
            throw std::runtime_error("Invalid DNG tone curve coordinates");
        }
        dng_spline_solver solver;
        curve.Solve(solver);

        std::vector<jfloat> lut(static_cast<size_t>(sampleCount));
        const double denom = static_cast<double>(sampleCount - 1);
        for (jint index = 0; index < sampleCount; ++index) {
            const double x = static_cast<double>(index) / denom;
            const double y = std::clamp(solver.Evaluate(x), 0.0, 1.0);
            lut[static_cast<size_t>(index)] = static_cast<jfloat>(y);
        }

        jfloatArray result = env->NewFloatArray(sampleCount);
        if (result == nullptr) {
            return nullptr;
        }
        env->SetFloatArrayRegion(result, 0, sampleCount, lut.data());
        return result;
    } catch (const std::exception &error) {
        throwRuntimeException(env, error.what());
    } catch (...) {
        throwRuntimeException(env, "Failed to solve DNG tone curve");
    }
    return nullptr;
}
